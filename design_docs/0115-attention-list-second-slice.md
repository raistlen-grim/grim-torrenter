# 0115 - Attention list, second slice: finished downloads and "the engine is cut off"

Status: Accepted (2026-12-29, decisions at the end). All three steps build and pass their tests;
the checks by hand in `TODO.md` are still to do (see "Build progress"). Extends
[[0110-server-decided-attention-list]] and revises principle 1 of
[[0108-ui-rebuild-structure-identity-and-component-library]].

## Why

Two things the Inbox does not do today, both met in use:

- **Someone waiting for a download has to go to the Library to see whether it is done.** The
  Inbox only reports what is wrong.
- **When the engine lost its network (gluetun restarted, 2026-12-29), the only sign was a
  "Worth a look" on the Engine page.** No torrent was downloading, so nothing reached the Inbox.

## Proposal in short

1. Items get a **level**: `PROBLEM` (something is wrong) or `NOTICE` (something you were
   waiting for has happened). Everything in the first slice is `PROBLEM`. The names say what
   the item is, not whether you will act on it: a notice can prompt action too (copy the file
   somewhere, remove the torrent), and for many people that is the main use of the app.
2. A new `NOTICE` kind, **`FINISHED`**, for a download that completed. It is dismissible, expires
   after 7 days, and is counted separately from problems.
3. A new `PROBLEM` kind, **`CUT_OFF`**, raised once for the whole engine when nothing can be
   reached. It clears by itself.
4. A small **stored acknowledgement** (`attention.json`), which is what makes dismissal survive a
   restart and be the same in every browser.

## 1. Levels, and two counts

Principle 1 of 0108 becomes: *the Inbox raises an outcome that is at risk, or one you were
waiting for that has arrived. Never a cause on its own.* Still no item for a torrent starting,
a tracker answering or a peer connecting.

- The server adds `level` and `dismissible` to each item, and sends `problemCount` and
  `noticeCount` with the list. The client infers none of them (the notice count includes the
  ones past the cap, which the client cannot see).
- **"Inbox" shows two counts, kept apart.** Problems in the attention colour, as now. Notices
  as a second, calmer number beside it, with its own accessible name ("2 problems, 3
  finished"). Neither is folded into the other: a number that rises when things go right and
  when things go wrong tells you nothing.
- On the page, problems come first as now. Notices sit below under "Finished", in the calm
  colour, never amber, with "Dismiss all" on the group's heading.

## 2. `FINISHED`

**What it is for.** Partly "the thing you were waiting for is here". Mostly so that nobody
leaves a torrent seeding without knowing: a finished download keeps uploading, and on a metered
or slow connection that costs. Seeding limits already cover this for someone who has set them
up; the notice is for everyone who has not. That purpose shapes three rules below: what the
item says, the "Stop seeding" action, and when it expires.

**Raised when** a torrent's persisted completion time (`completedAtEpochMillis`, already kept
in its lifetime stats, 0064) is within the last 7 days, the torrent still exists, and the item
has not been dismissed.

- **Derived, not queued.** The list is worked out from the torrents that exist plus the
  acknowledgement file. There is no second record of "things that finished" to keep in step
  with the library, and removing a torrent removes its item.
- **A torrent added already complete counts too.** *Changed while building (2026-12-29).* The
  proposal said only a real download should raise an item. The engine cannot tell the two
  apart from what it keeps: `completedAtEpochMillis` is stamped the first time a torrent is
  found complete, whether it was downloaded or added with its data already there, and
  `bytesDownloaded` is verified bytes, not bytes fetched. Telling them apart needs a new
  persisted fact. It was left out because the notice's main purpose is that nobody seeds
  without knowing, and a torrent added for seeding is seeding. If "Finished" reads wrongly for
  those in use, the fix is a persisted "downloaded here" figure in the lifetime stats (0064).
- **Nothing from before the feature existed is raised.** `attention.json` is created with
  "seen through" set to that moment, so the first start after an upgrade does not list every
  torrent the library has ever finished.
- **Fields:** info hash, name, `sinceEpochMillis` (when it finished), size, and what happens
  next: the effective seeding limit (`seedRatioLimit`, `seedTimeLimitMinutes`, either null for
  none) and whether it is still seeding. The client turns that into "Seeding until ratio 2.0"
  or "Seeding with no limit". **"With no limit" is the case the notice exists for**, so the
  client gives it more weight than the limited case. The item also carries how much has been
  uploaded over the torrent's life (`uploadedBytes`); "since it finished" was the proposal, but
  no baseline is kept at completion, and for a download the two are close.
- **Where the files are:** the item carries the torrent's download path, shown on the item, so
  "it finished, now go and get it" needs no trip to the torrent's page.
- **Actions**, all existing endpoints plus dismiss:
  - *Open* the torrent.
  - *Dismiss*.
  - *Stop seeding* - the existing pause. Shown while the torrent is seeding.
  - *Remove from the library* - the existing remove that keeps the files. For the person who
    downloads something, takes the file and is done with the torrent.
  - *Keep seeding* - shown only when a limit applies. Sets the torrent's seeding-limit override
    to unlimited (`PUT /api/torrents/{hash}/seeding-limits`, 0054) and dismisses the item.
- **A torrent still seeding with no limit does not expire.** It stays until it is dismissed,
  stopped, given a limit or removed. Dropping it silently after a week would hide exactly what
  the notice is for. Everything else expires as below.
- **Bounds:** 7 days, and the newest 50. Past 50 the server sends a count of the rest
  (`moreFinished`), and the page links to Activity, which already has every completion.
- **The page says so**: "Finished downloads stay here for 7 days", under the group's heading.
  The server sends the number (`noticeRetentionDays`) with the list, so the sentence is never
  a second copy of a constant and nothing in the client changes if it later becomes a setting.
- **Downloads another app asked for are shown like any other.** Being added by Sonarr or
  Radarr does not make a torrent uninteresting, and it uploads just the same. Someone whose
  setup removes torrents when they are done loses the notice at that moment anyway, because
  the item goes when the torrent does.
- **A setting to leave out downloads other apps asked for**, off by default, for the setup
  where that is still too much. With it on, a
  torrent added through the qBittorrent-compatible API (Sonarr, Radarr, Scryer; 0107) raises
  no `FINISHED` item; ones added in the UI, through the REST API or by the watch folder still
  do. This needs each torrent to record how it was added (`addedVia`), a new per-torrent
  marker written at add time. Torrents that predate the marker count as added by you. The
  setting lives in `Settings` beside the theme preference.
- **Many at once** (Sonarr, a watch folder): one item each, no server-side grouping. The page
  shows the newest five and "12 more finished" to expand. Grouping is how a client draws it,
  not a fact about the library.

## 3. `CUT_OFF`

**Raised when**, for 10 minutes without a break:

- the Trackers health check is at its "none answering" level (two or more trackers in use by
  running torrents, every one failing - the existing rule in 0089), **and**
- no running torrent has a connected peer.

The second condition is what separates "cut off" from "these trackers are dead but DHT is
finding peers", which is normal and stays quiet. Ten minutes lets a VPN reconnect pass
unreported; it is a constant, like the 30 minutes in 0110.

- **Observed in `AttentionService`, not by changing the health check.** The service already
  looks every 30 seconds and remembers "since when" in memory. The Trackers check stays
  stateless and stays a warning on the Engine page. (An earlier suggestion was to escalate the
  check to FAILED; that would have put a timer inside the health report.)
- **One item for the engine.** While it is raised, per-torrent `NOT_PROGRESSING` items are
  still listed below it: they are true, and they clear with it.
- **Fields:** `sinceEpochMillis`, `trackersInUse`, and `namesNotResolving` (true when every
  failing tracker's latest failure is a name lookup). The client says "GrimTorrenter can't
  reach the network", and when `namesNotResolving` is set adds that the container may have
  lost its network and needs restarting - the gluetun case. The engine exposed a tracker
  failure's reason only as text (0089), and matching on message text is not acceptable, so
  `TrackerStatus` gained `lastErrorKind` (`NAME_RESOLUTION` or `OTHER`, null with no error),
  found by walking the exception's cause chain as `TrackerErrors.reason()` already does. It
  appears in the tracker list of the REST API as one more field.
- **Not dismissible.** It is a state and clears when a tracker answers or a peer connects.
- After a restart the 10 minutes start again, as with `NOT_PROGRESSING`: it can be late, never
  invented.

## 4. The stored acknowledgement

`attention.json` in the config directory, written through `AtomicJsonFile` like
`settings.json`:

```json
{ "finishedSeenThrough": 1798502400000, "dismissed": { "FINISHED:ab12...": 1798502400000 } }
```

- **Dismiss all** sets `finishedSeenThrough` to now: one number, however many items.
- **Dismiss one** adds its id to `dismissed`.
- An entry is dropped as soon as its item would no longer be raised (older than 7 days, or the
  torrent is gone), so the file cannot outgrow the library.
- **Endpoints:** `POST /api/attention/{id}/dismiss` and `POST /api/attention/dismiss-notices`.
  Both return the new list, and the next WebSocket tick carries it to every browser.
- A missing or unreadable file starts afresh from "everything up to now has been seen". Unlike
  `settings.json` it must not stop startup, and it must not flood the Inbox either; the worst
  case is that notices already showing are lost.
- A dismissal is only stored for an id that names a notice that could be showing; anything
  else is a 404. So nothing a client sends can grow the file. Repeating a dismissal is
  harmless.
- A dismissal less than a minute old is never pruned, so the 30 second pruning pass cannot
  undo one made while it was running.

## Not in this slice

- **"Added and never arrived"** - *now built: [[0116-added-and-never-arrived]].*
  (A magnet that gave up, a watch-folder file that failed.) It
  fits this mechanism exactly - an event-backed, dismissible item - and is the natural next
  kind. Left out only to keep this slice small; see question 5.
- **"No incoming connections" with an "expected here" acknowledgement.** A different kind of
  acknowledgement (it demotes a standing condition and is cleared by evidence), so it gets its
  own doc.
- **A notice when a torrent stops at its seeding limit.** Arguably an arrived outcome too.
  Wait and see whether `FINISHED` is welcome before adding a second kind of notice.
- **Browser or push notifications.** The Inbox is the notification surface for now.

## Stability

- **Memory:** one more in-memory record (when "cut off" began). `FINISHED` adds none.
- **Disk:** one small file, bounded by the library, rewritten only on a dismissal or when an
  entry is pruned - never on a timer. Atomic write; unreadable is tolerated.
- **Cost:** `FINISHED` reads fields each torrent already holds. `CUT_OFF` reuses the health
  report the service already caches for 15 seconds and the peer counts it already reads.
- **Concurrency:** dismissals are rare and user-driven; the store swaps an immutable value, as
  `JsonSettingsStore` does. No `synchronized` on a hot path (0007).
- **Hostile peers and trackers:** a tracker that answers clears `CUT_OFF` for everyone using
  it, which is correct. A peer cannot forge a completion: `FINISHED` follows verified pieces.

## Thin frontend

The client maps kinds to words and draws two groups. It applies no thresholds, keeps no
timers and stores nothing: the level, whether an item can be dismissed, the count that
matters and what is dismissed all come from the server, so a second client shows the same
Inbox with the same items already dismissed.

## Alternatives considered

- **A mark on the Engine menu item** for engine trouble. A second notification system beside
  the Inbox count, with its own rules for when it lights.
- **Keep dismissals in the browser** (localStorage). No server change, but every browser and
  the phone would each show the same finished download again.
- **A queue of notification records.** Needs its own retention and its own consistency with
  the library. Deriving from torrents plus one small file avoids both.
- **One count for both.** A number that goes up when things go right and when things go wrong
  teaches people to ignore it.
- **A dot, not a number, for notices.** First proposed; dropped because "3 finished" is worth
  knowing at a glance.

## Build order

1. `level`/`dismissible`, the two counts and `CUT_OFF` - no storage, useful on its own. Server
   and Inbox page together.
2. The acknowledgement store, the two endpoints and `FINISHED`, with its group on the page.
3. `addedVia` and the "leave out downloads other apps asked for" setting.

## Decisions (2026-12-29)

1. **Two counts, kept apart**, problems and notices. A notice is not "no action needed": it
   can be the cue to copy a file or remove a torrent. Hence `PROBLEM`/`NOTICE`, not
   `ACTION`/`NOTICE`, and the "Remove from the library" action and the path on the item.
2. **7 days and the newest 50**, stated on the page; may become a setting later.
3. **Downloads grabbed by other apps are shown by default**; a setting, off by default, leaves
   them out. The notice exists so that nobody seeds without knowing, and that applies however
   the torrent was added. Power-user setups are not the common case and must not set the
   default.
4. **Cut-off rule as proposed:** 10 minutes, every tracker failing, no connected peer.
5. **"Added and never arrived" is the next slice.**

## Build progress

**Step 1 (2026-12-29): builds and passes its tests.**

- Engine: `TrackerStatus.lastErrorKind`, set in `TrackedTrackerClient.recordFailure()` from
  `TrackerErrors.kind()`.
- App: `AttentionView` carries `problemCount`/`noticeCount`; each `Item` carries `level`,
  `dismissible`, `trackersInUse`, `namesNotResolving`. `AttentionService` keeps one `CutOff`
  record, advanced by the pure `CutOff.next()` on the existing 30 second observation, and
  `evaluate()` raises `CUT_OFF` first once it has stood for `CUT_OFF_AFTER_MILLIS`.
  `HealthService.trackerSummary()` is the one definition of "none answering", shared with the
  Trackers check.
- Frontend: the model and message check take the new fields; the events service exposes the
  server's counts; the shell shows two badges beside "Inbox" (the second appears only when
  there are notices, so not yet); `attentionCard()` words `CUT_OFF`.
- Tests: `AttentionServiceTest` (the run starting, ending, the limit, ordering, the counts),
  `HealthServiceTest` (the summary), `TrackerErrorsTest` (the kind), `attention-card.spec.ts`.

**Step 2 (2026-12-29): builds and passes its tests.**

- App: `AttentionAcknowledgements` (the store), `Kind.FINISHED` with its fields on `Item`,
  `AttentionView` now also carrying `noticeRetentionDays` and `moreFinished` and capping the
  notices it sends, `AttentionService.finished()` as the pure rule, and
  `POST /api/attention/{id}/dismiss` and `POST /api/attention/dismiss-notices`.
- Frontend: `finishedCard()` words an item; the Inbox page has the "Finished" group with the
  retention sentence, "Dismiss all", the first five and "N more finished", and the actions
  Stop seeding, Keep seeding with no limit, Open the torrent, Remove (keep the files) and
  Dismiss. A dismissal's reply is applied at once instead of waiting for the next push.
- Tests: `AttentionAcknowledgementsTest`, more of `AttentionServiceTest`,
  `finished-card.spec.ts`.
- To see it: let a download finish. It should appear under "Finished" with the second, calmer
  count beside "Inbox"; dismiss it in one browser and it should go from another within a
  couple of seconds, and stay gone after a restart.

**Step 3 (2026-12-29): builds and passes its tests.**

- **The fact.** Engine: `AddedVia` (`REST_API`, `QBITTORRENT_API`, `WATCH_FOLDER`), a fourth
  component of `AddOptions`, stored as a `.grimtorrenter-added-via` marker in the torrent's
  record and read back onto the session (`TorrentSession.addedVia()`). The two REST resources
  say which they are; the watch folder is recognised from its existing source. It is a fact
  about the torrent with no behaviour in the engine.
- **Magnets.** A magnet's marker is written when the magnet is added, in the same directory as
  its pending record, so it is still there when the metadata arrives, including after a
  restart. The add that follows resolution says nothing, and "says nothing" leaves the marker
  alone. This avoided adding the value to `PendingMagnet` and its persisted record.
- **Unknown stays unknown.** A torrent added before this existed has no marker and is never
  treated as another app's, so turning the setting on hides nothing already in the library
  unless it was added after this release through the compatible API. No backfill.
- **A stale marker is possible but harmless.** A magnet that fails, or a torrent removed with
  its record kept, leaves the marker behind; any later add through either API or the watch
  folder overwrites it. One small file per record directory, so no growth beyond what the
  record already is.
- **The setting.** `Settings.finishedNoticesSkipOtherApps`, a plain boolean, false by default
  and false for a `settings.json` from before it existed. `AttentionService` reads it on every
  evaluation, so it takes effect at once and nothing is discarded while it is on: switching it
  off brings the notices back, subject to the usual expiry. It applies to `FINISHED` only; a
  problem with another app's download is always raised.
- **Not done:** `addedVia` is not on the torrent resource (`TorrentView`). Nothing in the UI
  needs it yet, and the filtering is the server's. Adding it later is one field.
- Frontend: one entry in the settings page's declarations, under a new "Inbox" group.
- Tests: `TorrentEngineTest` (kept across a restart; a magnet keeps it when it resolves),
  `WatchFolderTest`, and `AttentionServiceTest` for the setting.
- To see it: add a torrent through the compatible API (or let Sonarr or Radarr do it), let it
  finish, and it is listed; switch "Leave out downloads other apps asked for" on in Settings,
  Inbox and it goes within a couple of seconds; switch it off and it comes back.

**After 0.13.1 (2026-12-29), from the first real notice on the deployment.** Builds and
passes its tests; released as 0.13.2.

- `path` is absolute. The engine can hold the content path relative to its working directory
  (`downloads/...` in the container), which says nothing to someone looking for the files.
  (Revised 2026-12-31 by [[0118-shown-paths-and-the-downloads-folder-name]]: an absolute path
  inside a container says no more. `path` is now relative to the downloads folder, or whole
  once a setting names that folder, and `pathInDownloadsFolder` says which.)
- `checking` on a `FINISHED` item: the torrent's files are being checked now, as every
  torrent's are after a restart. The client says "Checking its files." where it would have said
  "Not seeding.", and offers no seeding action meanwhile.
- A torrent being checked counts with one that is seeding for the "no limit never expires"
  rule. Without this an old notice for a torrent seeding with no limit dropped out for the
  length of the check after every restart; and if it had been dismissed, the pruning pass could
  forget the dismissal in that window, so the notice came back afterwards.

**After 0.13.2 (2026-12-29).** Written, not yet built or run. `starting` on a `FINISHED` item,
for the few seconds between the check and seeding while trackers are contacted (the STARTING
state): the client says "Starting." instead of "Not seeding.", and it counts with seeding and
checking for the "no limit never expires" rule.

**Not verifiable by a unit test:** the real thing. To see it, cut the container's network
(restart gluetun without restarting GrimTorrenter) and wait ten minutes; the Inbox should show
"GrimTorrenter can't reach the network" with the restart advice.

