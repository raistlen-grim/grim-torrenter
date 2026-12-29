# 0116 - Attention list, third slice: added and never arrived

Status: Accepted (2026-12-29). Builds and passes its tests; the checks by hand in `TODO.md`
are still to do. Extends
[[0110-server-decided-attention-list]] and [[0115-attention-list-second-slice]].

## The problem

Two things a user adds can fail without leaving anything in the library to show for it:

- **A magnet link that gave up.** Its row is a real torrent while the details are fetched
  ([[0070-pending-magnet-as-first-class-torrent]]); when the fetch gives up the row is simply
  gone. The only trace is a `MAGNET_ADD_FAILED` event ([[0060-magnet-add-failure-feedback]]) and a
  toast in whichever browser happened to be open.
- **A watch-folder file that could not be added.** It is moved to the folder's `failed`
  subfolder ([[0056-watch-folder]]) and an event is recorded. Nobody was looking.

Both are outcomes ("something you added did not arrive"), which is what the Inbox is for
(0108, principle 1). 0110 and 0115 both left them for later.

## Decisions

**A new kind, `ADD_FAILED`, at level `PROBLEM`, and dismissible.** Something went wrong, so it
counts with the problems beside "Inbox". But it is an event, not a state: nothing will clear
it, so the user can dismiss it. `dismissible` on an item was already sent for this reason
(0115); the client now shows "Dismiss" on any problem that has it, without knowing the kind.

**What an item carries.** `reason` is `MAGNET` or `WATCH_FOLDER`; `message` is the event's own
message, which already names the file or says why the magnet gave up; `sinceEpochMillis` is
when it failed; `infoHash` is the magnet's. The client chooses the words around them
([[0071-thin-frontend-as-a-standing-consideration]]). There is no torrent to open, so the
client offers "See it in Activity" and "Dismiss".

**No "try again".** The event does not keep the magnet's trackers or a failed file's contents,
so a retry from here would be a different, weaker add. The file is in `failed`; the magnet can
be pasted again.

**Sourced from the event log, held in memory.** The attention list is worked out on every
snapshot tick, so it must not read the log each time. `JsonLinesEventStore` keeps the newest
20 failed adds in memory: appended as they are recorded, and read back from the log once at
startup, so the list survives a restart with no new file.

**When one goes without being dismissed:**

- after 7 days, the same retention as a finished notice;
- when a magnet's torrent is in the library (it arrived after all, added again or by another
  route), or is being fetched again;
- when a newer failure of the same magnet exists (only the newest is shown);
- when more than 20 newer ones have happened.

**Dismissal reuses 0115's store, kept apart from notices.** `attention.json` gains
`failedAddsSeenThroughMillis`. `POST /api/attention/{id}/dismiss` accepts a failed add's id;
`POST /api/attention/dismiss-failed-adds` dismisses them all as one timestamp. "Dismiss all"
for finished notices does not touch failed adds, and the reverse: one is tidying, the other is
acknowledging failures. A file written before this existed has no such time; it reads as the
notices' own, which is no earlier than when the file was created, so an upgrade does not list
old failures from the event log.

**A watch-folder failure gets its own event type, `WATCH_FOLDER_ADD_FAILED`.** It used to be an
`ERROR` with no info hash, which could only be told from any other error by reading its
message. The message is unchanged. Events already in the log keep their old type and are not
raised; Activity shows both.

**Not affected by "leave out downloads other apps asked for".** That setting is about finished
notices. A failed event does not say how the magnet was added, and a download another app
wanted that never arrived is a problem either way.

## Known rough edges

- A magnet file in the watch folder that fails at once (no tracker, and DHT off) records both
  event types, as it always has, so it shows as two items. Rare; left alone.
- The existing toast for a magnet that gives up stays. It is immediate and only in an open
  browser; the item is what remains.
- The item id includes a digest of the event, so it is stable across restarts as long as the
  event is in the log.

## Stability ([[0051-stability-as-a-standing-consideration]])

- **Bounded:** at most 20 events in memory, replaced as an immutable list under the event
  store's existing `record()` lock. `attention.json` grows by one number, plus at most 20
  single dismissals, pruned by the existing pass when their item can no longer be raised.
- **No I/O on the hot path:** the log is read once at startup (it was already read there to
  prune). Each evaluation is a pass over at most 20 events and one lookup per magnet.
- **Hostile input:** a flood of bad magnets or bad watch-folder files can only push older
  failures out of the 20; it cannot grow anything. A dismissal is still only stored for an id
  that names an item that could be showing.
- **Failure paths:** an event that could not be written to disk is still remembered in memory,
  so the user is told; it is then lost on restart, as the event itself is.

## Thin frontend

A kind and fields on the existing list, one more endpoint of the existing shape, and a generic
"dismissible" the client already had. A different client needs no new concept.

## Tests

`AttentionServiceTest` (the rules), `AttentionAcknowledgementsTest` (the two kinds apart, and an
older file), `JsonLinesEventStoreTest` (memory, bound, restart), `WatchFolderTest` (the new
event type), `attention-card.spec.ts` (wording).

**To see it:** drop a file that is not a torrent, named `x.torrent`, into the watch folder; or
add a magnet for an info hash nobody has and wait out the time budget (Settings, Magnet
links). The item appears with the amber count; Dismiss removes it in every browser.
