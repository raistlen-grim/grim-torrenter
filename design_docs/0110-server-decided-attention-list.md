# 0110 - A server-decided "needs attention" list

Status: Accepted (2026-12-28). First slice built and run by the user. Extended by
[[0115-attention-list-second-slice]] (levels, two counts, `CUT_OFF`, finished downloads). Implements the Inbox
of [[0108-ui-rebuild-structure-identity-and-component-library]] and that doc's principles 1, 2
and 4. Builds on [[0086-health-page-and-healthcheck]] and
[[0102-server-side-transfer-rates-eta-and-history]].

## Decision

1. **The server decides what needs the user's attention and sends it as a list of items.**
   `GET /api/attention` returns the list; the same list is pushed as an `attention` WebSocket
   message on every snapshot tick, so a badge in the header is live. Any client gets the same
   list and none has to reconstruct the judgement ([[0071-thin-frontend-as-a-standing-consideration]]).
2. **An item is a kind and fields, not a sentence.** The client chooses the words, as it does
   for a torrent's status sentence (0108, principle 4). The two exceptions are text the server
   already writes elsewhere and that is the fact itself: a torrent's error message, and a
   health check's message (0086).
3. **An item is raised only when an outcome is at risk, never for a cause on its own** (0108,
   principle 1). The first slice raises three kinds:

   | Kind | Raised when | Fields |
   |---|---|---|
   | `TORRENT_ERROR` | a torrent is in the ERROR state | info hash, name, the error message, `missingFiles`, since |
   | `NOT_PROGRESSING` | a torrent has been DOWNLOADING for 30 minutes without one more piece being verified | info hash, name, `reason` (the ETA status: NO_PEERS, UNAVAILABLE, CHOKED or STALLED), `unavailablePieces`, `connectedPeers`, since |
   | `HEALTH` | a health check is FAILED, or free space is at WARNING | the check's name and message |

   A failing tracker, a sparse DHT table and "no incoming connections seen" raise nothing. They
   appear, if at all, as the `reason` inside a `NOT_PROGRESSING` item, or on the Engine page.
4. **"Since" is observed, not stored.** `AttentionService` looks at every torrent every 30
   seconds and remembers, per info hash, when its state last changed and when its verified
   piece count last rose. `NOT_PROGRESSING` is measured from the later of the two, so a torrent
   resumed after a week paused starts a fresh 30 minutes. The record is in memory only: after a
   restart every torrent starts a fresh 30 minutes, which can delay an item but never invents
   one.
5. **The list is ordered by the server**: errors, then health, then not progressing; within a
   kind, the longest-standing first. Each item has a stable `id` (kind plus info hash or check
   name) so a client can keep its place across updates.
6. **30 minutes is a constant**, not a setting. It becomes a setting only if real use shows one
   value doesn't fit.

## Not in this slice

These need a stored acknowledgement, which is its own decision (where it is kept, when it
clears). They stay in `TODO.md`:

- **"No incoming connections" as an item**, raised on evidence over a long window and
  demotable with "this is expected here" for a VPN without port forwarding (0108, principle 2).
  Until then that condition raises nothing and is shown on the Engine page as today.
- **Things that were added and did not arrive**: a magnet link that gave up, a watch-folder file
  that could not be read. These are events, not states, so an item needs dismissing.
- **Per-torrent "since" for other states** in the torrent view itself ("paused since"), for the
  Library's sentences.

## Stability

- **Memory:** one small record per torrent, in a `ConcurrentHashMap`, pruned on every
  observation to the torrents that still exist. It cannot outgrow the library.
- **Cost:** the 30 second observation reads each torrent's state and piece count, both cheap.
  Building the list computes an ETA (BitSet work over peers and pieces) only for torrents
  already past the 30 minutes, which is normally few. The health report touches the
  filesystem, so the list reuses one report for 15 seconds instead of asking on every 2 second
  tick.
- **Concurrency:** no `synchronized` ([[0007-concurrency-model]]). The observation and the
  report run on scheduler and request threads; they share only the concurrent map and one
  volatile cached report. A race between them at worst shows a "since" one observation old.
- **Failure:** the observation and the push are separate from the torrent snapshot; if building
  the list throws, the snapshot for that tick has already been sent.
- **Hostile peers:** a peer cannot raise or clear an item except by what it already controls,
  which is whether a torrent makes progress.

## Thin frontend

The client maps `kind` and `reason` to a sentence and to the actions it offers (open the
torrent, check the files again when `missingFiles` is set). It applies no thresholds and keeps
no timers; "for 3 hours" is formatted from `sinceEpochMillis`.

**Addendum (2026-12-31): the missing-files card also offers "Remove from the library".** The
likeliest way to reach that card is moving a finished download somewhere else, and for that
"check the files again" (download it all again) is the wrong offer. The card now has both
buttons at equal weight, because the server cannot tell files moved on purpose from files lost.
Remove is the existing one that keeps files, with no confirmation, as on the Finished items
([[0115-attention-list-second-slice]]): the only thing lost is the Library entry, and whatever
is still on disk stays. `missingFiles` is per torrent, not per file, so a torrent missing only
some files gets the same card. No server change; no stability implication.

The torrent's own page does the same (same day): while the torrent view's `missingFiles` is set
it shows those two buttons in place of Pause/Resume, which only record an intent in that state
([[0088-missing-files-are-reported]]). The sentence there and on the Library row
is "Files are missing from disk." whatever state the torrent sits in, replacing the server's
message with its "force a recheck" wording. Both read a flag the server already sent; the
client decides nothing.

## Alternatives considered

- **Derive the inbox in the browser from the torrent list and health report.** Rejected: every
  client would re-implement the thresholds, and "for how long" cannot be known by a client
  that was not open at the time.
- **Persist the per-torrent observations.** Deferred: it only improves the first 30 minutes
  after a restart, and adds a file to keep consistent.
- **Server-written sentences.** Rejected in 0108 (principle 4): a table view or another client
  would have to parse prose.
- **Add `stalledSince` to the torrent view instead.** It would serve the Library's sentence but
  not the engine-level items; the list is needed either way. Left for the follow-up above.
