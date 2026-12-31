# GrimTorrenter — Progress

Snapshot of what's built and what's left. Rationale for any decision
mentioned here lives in `design_docs/` (one file per decision, linked
below) — this file is a status/TODO list, not a source of truth for *why*.

## Current state

**Paths you can use, whatever the app runs in (2026-12-31, released as 0.16.0).**
([[0118-shown-paths-and-the-downloads-folder-name]]; raised by the user on the deployed 0.15.1,
where the path shown was the one inside the container.)
- A torrent's page and the Inbox's finished card say where the files are relative to the
  downloads folder: "Files are in the downloads folder, under `Some Torrent`".
- Settings, Appearance has "Downloads folder, as you see it". With a host path saved there,
  both places show the whole path. Display only: the value is never opened or written to. It
  takes effect within a few seconds, with no restart.
- The torrent data gains `shownPath` and `shownPathInDownloadsFolder`; `contentPath` stays as
  the process's own path. The finished item's `path` is now the shown path, with
  `pathInDownloadsFolder` beside it. The qBittorrent-compatible API is unchanged.
- Still to check by hand on a running instance: see `TODO.md` (shown paths, and what is left
  from 0.15.1).

**Missing files get something to do about them, and a torrent says where its files are
(2026-12-31, released as 0.15.1).**
- The Inbox card for a torrent whose files are gone has two buttons: "Remove from the
  library" (the torrent only, nothing on disk is touched) and "Check the files again"
  ([[0110-server-decided-attention-list]], 2026-12-31 addendum). Moving a finished download
  somewhere else is the likely cause, so removing is offered beside rechecking.
- A torrent's page offers the same two buttons in place of Pause and Resume while its files
  are missing, with a line saying which to pick.
- A torrent's page says where its files are. The torrent data carries three more fields:
  `contentPath`, `fileCount` and `missingFileCount`
  ([[0088-missing-files-are-reported]], 2026-12-31 addendum).
- The missing-files sentence says how many: "The file is missing from disk.", "3 of 5 files
  are missing from disk.", or "Files are missing from disk." when all are gone.
- Still to check by hand on a running instance: see `TODO.md` (the two buttons on the card
  and on the page, the path line, the counted sentence).

**Rarest-first piece selection, label management, and "Add paused" (2026-12-31, released as
0.15.0).**
- Downloads ask for the piece the fewest connected peers hold, not the lowest-numbered one
  ([[0117-rarest-first-piece-selection]]). File priority still comes first, a piece already
  started is finished before a new one is opened, and ties are broken at random. Until four
  pieces are complete the choice is random. The counts are kept only while a torrent is
  downloading. No setting, no API change.
- Settings has a Labels group: create, rename and delete labels, each showing how many
  torrents carry it ([[0077-labels]], 2026-12-30 addendum).
- The Add page has "Add paused", and sends it and the chosen label in the add request itself
  ([[0108-ui-rebuild-structure-identity-and-component-library]], 2026-12-31 addendum).
- The README has a "Using it" section for the rebuilt UI, and `TODO.md` has a rewritten
  beta-readiness checklist and the feature gap review of 2026-12-30.
- Still to check by hand on a running instance: see `TODO.md` (the pieces strip filling in
  scattered cells, labels, adding paused).

**The Inbox tells you when something you added never arrived (2026-12-29, released as
0.14.0).** The attention list's third slice ([[0116-added-and-never-arrived]]).
- A magnet link that gave up, or a watch-folder file that could not be added, is an item in
  the Inbox: counted with the problems, and dismissible, one at a time or all at once. It goes
  on its own after 7 days, or when the same magnet is added again.
- A watch-folder failure has its own event type and reads "Watch folder file not added" in
  Activity, instead of a generic error.
- A finished item says "Starting." in the moments between the file check and seeding
  ([[0115-attention-list-second-slice]]).
- The frontend uses Angular 22's default `fetch` HTTP backend; `withXhr()` is gone
  ([[0114-angular-22]]).
- Still to check by hand on a running instance: see `TODO.md`.

**Finished notices, tidied after the first real one (2026-12-29, released as 0.13.2).**
([[0115-attention-list-second-slice]], "After 0.13.1".)
- A finished item shows the full path to its files, not one relative to the app's working
  directory.
- While a torrent's files are being checked (as after every restart) its finished item says
  "Checking its files." instead of "Not seeding.".
- Fixed: a dismissed notice for an old torrent seeding with no limit could come back after a
  restart.

**Fixes found on the deployed 0.13.0 (2026-12-29, released as 0.13.1).**
- A torrent that was removed and re-added, and downloaded again, kept its old completion time
  and so raised no "Finished" item. A torrent with data still to fetch no longer keeps one;
  its seed-time limit now counts from the new completion
  ([[0064-persistent-lifetime-stats]], 2026-12-29 addendum).
- "Finished downloading" was never recorded in Activity for a real download
  ([[0055-library-events]], 2026-12-29 addendum).
- The pieces strip on a torrent's page drew its last row with wider cells when it wrapped,
  which read as a second bar. Every cell is now the same width.
- Still to check by hand on a running instance: see `TODO.md`.

**The Inbox also tells you what has finished, and when the engine is cut off (2026-12-29,
released as 0.13.0).** The attention list's second slice ([[0115-attention-list-second-slice]]).
- Items are now problems or notices, counted apart beside "Inbox".
- A finished download is a notice under "Finished": when it finished, whether it is seeding
  and until what limit, how much it has uploaded and where the files are. From there: stop
  seeding, keep seeding with no limit, open, remove (keeping the files) or dismiss. Dismissals
  are stored on the server (`attention.json`), so they are the same in every browser and
  survive a restart. A notice goes after 7 days, except a torrent still seeding with no limit.
  Nothing that finished before the upgrade is listed.
- "GrimTorrenter can't reach the network" is raised when every tracker in use has failed and
  no peer has been connected for 10 minutes, and says when name lookups are what is failing.
- Each torrent records how it was added. A setting, off by default, leaves finished downloads
  that another app added through the qBittorrent-compatible API out of the Inbox.
- The README's gluetun example restarts GrimTorrenter when gluetun is restarted
  ([[0104-vpn-container-as-the-recommended-vpn-setup]]).
- Fixed: opening a page's address directly, or refreshing on one, was a 404 since 0.12.0
  ([[0068-spa-fallback-routing]], 2026-12-29 addendum).
- Still to check by hand on a running instance: see `TODO.md`.

**Framework upgrades and shutdown fixes (2026-12-29, released as 0.12.0).**
No new features; the platform underneath moved.
- Backend on Quarkus 4 with Jackson 3 ([[0113-quarkus-4-and-jackson-3]]). An existing
  `settings.json` and `auth.json` load unchanged.
- Frontend on Angular 22 and TypeScript 6, with vitest 5, jsdom 31 and ng-icons 36
  ([[0114-angular-22]]). CI and the image's frontend build stage are on Node 24; the backend
  build stage is back on JDK 25 ([[0105-dependency-updates-and-scanning]]).
- Tests now run on every pull request and push to `main` ([[0111-tests-on-pull-requests]]).
- Shutdown no longer races its own background work: the DHT routing-table save cannot land
  after shutdown, a query cancelled by closing the DHT node fails as an ordinary unanswered
  query ([[0028-magnet-links-and-dht]], 2026-12-29 addendum), and shutdown waits for a
  maintenance tick already running ([[0112-shutdown-waits-for-the-maintenance-tick]]).

**The web UI was rebuilt from scratch (2026-12-28, released as 0.11.0).**
PrimeNG is gone; the UI is Angular (21 then, 22 since 0.12.0) on spartan/ui and Tailwind, with its own identity, light
and dark themes, and a layout that works on a phone. Its places are the Inbox (what needs you,
decided by the server), the Library, a page per torrent, Add, Engine (health, throughput,
headroom), Activity and Settings. Structure, principles and the stage-by-stage build log are in
[[0108-ui-rebuild-structure-identity-and-component-library]]; tokens, fonts and theming in
[[0109-design-tokens-and-theming-for-the-rebuilt-ui]]; the server's attention list
(`GET /api/attention`, the one backend change) in [[0110-server-decided-attention-list]].
Entries below that describe screens (the torrent list, details panel, sidebar, footer, style
guide passes) are the history of the old UI; the engine and API entries still hold. What is
left is in `TODO.md` ("UI rebuild: left over").

**Phase 1 (MVP) and Phase 2 (usable day to day) are functionally
complete**, per the phased scope in [[0009-phased-scope]]:

- Full engine: bencode, metainfo parsing, HTTP + UDP tracker announce —
  concurrent to every configured tracker, aggregating whatever succeeds
  ([[0022-multi-tracker-fallback]], including its own 2026-09-06 revision
  away from BEP 12 tier fallback) — peer wire protocol, piece/block
  management with SHA-1 verification, disk I/O (single + multi-file
  torrents), sequential piece selection, real seeding (choking algorithm,
  block serving).
- Resume state persists across restarts — a restart re-verifies on-disk
  data in the background and picks torrents back up in whatever
  running/paused state they were left in ([[0026-resume-state-persistence]]).
- Magnet link support is fully usable end-to-end via embedded trackers —
  BEP 10 extension protocol, BEP 9 `ut_metadata` fetch, wired into the
  same `addTorrent` pipeline every `.torrent` upload uses
  ([[0028-magnet-links-and-dht]]).
- Web UI: upload a `.torrent` file or paste a magnet link, live
  progress/rate/peer-count/upload display, pause/resume/remove (with an
  optional "delete downloaded files too"), optimistic "Processing" row
  and an explicit "already added" signal on upload
  ([[0029-optimistic-upload-feedback]]).
- **Mainline DHT (BEP 5)** — node ID, k-bucket routing table, KRPC over
  UDP (ping/find_node/get_peers/announce_peer), bootstrap, iterative node
  lookup ([[0028-magnet-links-and-dht]]). Wired into `TorrentSession` as a
  routine, periodic, concurrent peer source (live-tunable interval,
  default 300s) for **any non-private torrent DHT is eligible for** —
  tracker-bearing or not, regardless of tracker health, not just a
  trackerless-only mechanism or a last-resort backstop for total tracker
  failure ([[0036-dht-backstop-for-tracker-bearing-torrents]], including
  its own 2026-09-06 revision). BEP 27's "private" flag is parsed and
  gates both DHT and PEX. A `GET /api/dht/status` endpoint exposes node
  count.
- Full per-torrent detail view: tabbed Pieces/Files/Peers/Trackers, each
  a self-contained on-demand endpoint
  ([[0031-torrent-detail-endpoints]]), plus per-entry pending/error
  feedback on Pause/Resume/Remove ([[0033-per-entry-action-feedback]]).
- **Visual design pass** — done, against a user-supplied style guide
  reconciled with vanilla PrimeNG
  ([[0032-style-guide-and-primeng-theme]], [[0033-per-entry-action-feedback]],
  [[0034-ink-weight-status-display]],
  [[0035-spacing-table-density-and-empty-state]]).
- Re-adding a previously-removed-but-data-kept torrent now reuses and
  re-verifies its existing data in the background instead of silently
  re-downloading it from scratch
  ([[0037-reuse-existing-data-on-readd]]).
- **Incoming peer connections** — a shared `PeerServer` (one per engine, not
  per torrent) accepts connections peers initiate to us and routes them to
  the right torrent by info hash, operator-toggleable like DHT
  ([[0038-incoming-peer-connections]]).
- The detail header shows `dhtBackstopActive` — now purely a tracker-health
  signal (true whenever the tracker's own last announce failed), distinct
  from `usesDht` (whether DHT is actually eligible as a peer source for
  this torrent at all) — the UI-visibility question left open in
  [[0036-dht-backstop-for-tracker-bearing-torrents]]
  ([[0039-dht-backstop-visibility]], reflecting that doc's own 2026-09-06
  revision).
- **Peer Exchange (BEP 11)** — connected peers gossip who else they're
  connected to (IPv4 `added`/`dropped` only, session-wide delta every 60s),
  supplementing tracker/DHT discovery ([[0040-peer-exchange]]). First
  Phase 3 item done.
- **Live settings store** — a JSON-backed `SettingsStore`
  (`grimtorrenter.config-directory`, independently mountable from
  `download-directory`) for user-editable settings that persist and take
  effect without a restart. `dhtEnabled`/`acceptIncomingConnections`
  migrated onto it as the first fields (both still apply on restart only,
  not live - see the doc) ([[0041-live-settings-store]]).
- **Upload/download rate limiting** — a global (not per-torrent) shared
  token bucket per direction, genuinely live via the settings store above;
  `PeerConnection` blocks on it before sending/after receiving real piece
  data ([[0042-rate-limiting]]). No REST endpoint or UI to set it yet -
  `settings.json` only, for now.
- **App shell** — a persistent header (aggregate ↓/↑ rate, a DHT status
  pill, a settings link), a left sidebar with a status filter nav
  (All/Downloading/Seeding/Paused/Error/**Harvest**, each with a live
  count), and a footer (torrent count, aggregate rate, ratio, disk free
  space via a new `GET /api/system/disk-usage` endpoint)
  ([[0043-app-shell-and-filtering]]).
- **Torrent list**: a name-search box composing with the sidebar's status
  filter, sortable columns (Name/Size/Status/Progress), a per-row
  right-click context menu (Pause/Resume, copy magnet link, remove), and
  global Pause all/Resume all toolbar actions ([[0043-app-shell-and-filtering]]).
- **Torrent detail is now a non-modal slide-out drawer**, not a full-page
  navigation — still routed at `/torrents/:infoHash` (bookmarkable, closes
  on back-button, survives a refresh) but as a *child* of the list route,
  so the list stays mounted and fully interactive behind it. The four
  detail tabs (Piece map/Files/Peers/Trackers) were reworked from wide
  tables to stacked cards to actually fit the drawer's ~430px width
  ([[0044-torrent-detail-drawer]]).
- **A real `/settings` page** — a `GET`/`PUT /api/settings` REST endpoint
  over the live settings store, and a frontend form grouped by topic
  (Network: DHT/incoming connections, restart-required; Rate limiting:
  upload/download caps in KiB/s, live). Built so a future settings group
  is a self-contained addition rather than a rework — each group is its
  own component/form-builder pair, saved together in one atomic `PUT`
  ([[0045-settings-page]]). The rate-limit fields use a paired
  "Unlimited" checkbox that disables the number field, rather than
  relying on a "0 = unlimited" hint text.
- **A daily off-hours rate-limit schedule** — a single time window (can
  cross midnight), the same every day, with its own upload/download
  limit pair (either direction, not required to be higher than the base
  limit) that takes over while it's active. Lives inline in the Rate
  limiting settings group; resolved live via the same
  `ToLongFunction<Settings>` seam `RateLimiter` already reads its base
  limit through, so no new polling/background component was needed
  ([[0046-rate-limit-schedule]]).
- **Message Stream Encryption (MSE)** — hand-rolled RC4 + Diffie-Hellman (no new dependency;
  `grimtorrenter-engine` still has zero production dependencies), a global
  `DISABLED`/`PREFERRED`/`REQUIRED` mode (default `PREFERRED`, live — takes effect on the next
  connection, no restart), wired into both outbound `PeerConnection.connect()` (with a
  fresh-connection fallback to plaintext in `PREFERRED` mode) and inbound `PeerServer`
  (peek-and-branch detection, SKEY matching to recover which torrent an obfuscated incoming
  connection is for). Last item from the original Phase 3 list
  ([[0052-message-stream-encryption]]). Last Phase 3 item done.
- **Rate-limit burst allowance** — a configurable `rateLimitBurstSeconds` widens
  `RateLimiter`'s token-bucket capacity beyond the previous hardcoded "one second's worth of
  the current limit," so bursty traffic can spend saved-up bandwidth faster than the
  steady-state rate alone would allow. One shared value for both directions and both the base
  and scheduled limit, live like the rate limits themselves; 0 (the default, and what any
  pre-existing `settings.json` resolves to) means the original 1-second behavior, not "no
  burst" ([[0053-rate-limit-burst-allowance]]).
- **Seeding limits** — stop a torrent from seeding once it crosses a ratio and/or time limit,
  whichever first. A global default (both disabled by default), **with a per-torrent
  override** — the first per-torrent-override mechanism in this codebase, via a new
  `key=value` marker file per torrent directory (`.grimtorrenter-seeding-limit-override`) and
  `GET`/`PUT /api/torrents/{infoHash}/seeding-limits`. Checked by a new engine-wide scheduled
  task that reuses `pauseTorrent()` for the actual stop, so persistence stays correct for
  free. Set from a new "Seeding limits…" row context-menu item opening a `p-dialog` — the
  first modal form in this frontend — with a 3-state "use default / custom / no limit"
  control per metric. Neither metric survives a process restart, matching the existing
  (already non-persisted) upload/download byte counters they're computed from
  ([[0054-seeding-limits]]).
- Along the way: fixed a pre-existing bug in the per-row right-click context menu
  ([[0043-app-shell-and-filtering]]) — wrong popup position (the table's own scrollable
  wrapper was clipping/mispositioning it) and a previously-open row's menu not closing when a
  different row was right-clicked (a right-click fires no `click` event, so PrimeNG's own
  "click outside closes it" logic never saw it). Both surfaced while testing the seeding-limits
  context-menu item, fixed alongside it ([[0054-seeding-limits]]).
- **Library events** (picked from `TODO.md`, 2026-08-26) — a curated feed for managing the
  library (torrent added/completed/errored/removed, auto-paused by a reached seeding limit),
  deliberately not a raw debug log. New engine-side `EventStore`/`LibraryEvent`/`EventType`
  (`grimtorrenter-engine`, `events` package), backed by `JsonLinesEventStore`
  (`grimtorrenter-app`) — one JSON-Lines file per calendar day under
  `{config-directory}/events/`, pruned hourly (and once at startup) against a new live, **never
  unlimited** `Settings.eventLogRetentionDays` (default 30; 0/negative is silently normalized
  to 30 by `Settings`' own compact constructor, not rejected — an unbounded event log is exactly
  what this field exists to prevent). Delivered over the existing `/ws/torrents` WebSocket (a
  new `"event"` message type) for live push, plus `GET /api/events` (optional `?infoHash=`
  filter) for scrollback. A new **Events** sidebar page (not a torrent-detail-drawer tab, since
  most of these are things a user wasn't watching when they happened) and a new **Event log**
  settings group. ([[0055-library-events]])
  - **Deferred from this pass**: `TRACKER_UNREACHABLE`/`TRACKER_RECOVERED` (no
    listener/callback seam exists yet on `TrackedTrackerClient`/`TrackerStatus` — only a
    poll-on-demand REST read — designing that seam is a real decision, not just plumbing) and a
    distinctly-labeled `MAGNET_RESOLVED` (a resolved magnet already produces an `ADDED` event
    via the shared `addTorrent()` pipeline, just not one that says "via magnet"). See
    [[0055-library-events]]'s own "Deferred from this pass" section.
  - **Real bug found in production and fixed (2026-08-26)**: the same already-long-since-
    complete torrent recorded a fresh `COMPLETED` event on every server restart, forever —
    `DOWNLOADING` → `SEEDING` alone turned out not to mean "just completed": restoring an
    already-complete torrent replays that exact transition on every restart too (`
    enterDownloading()` unconditionally re-checks completion on every `start()`). Fixed with a
    new `TorrentSession.wasCompleteOnRestore()` flag, set once during restore-time
    re-verification; `TorrentEventListener` now also requires `completedAtEpochMillis() == 0`
    and `!wasCompleteOnRestore()` before recording `COMPLETED`. New regression coverage:
    `TorrentEventListenerTest` (`grimtorrenter-app`) and three new `TorrentSessionTest` cases
    (`grimtorrenter-engine`). See [[0055-library-events]]'s own dated correction.
  - **Remaining known test gap**: `TorrentEventListener`'s `ERROR` mapping still has no
    dedicated test — no cheap, deterministic way to drive a real `TorrentSession` into `ERROR`
    the way seeding limits' degenerate-zero trick covers `SEEDING`/`STOPPED`.
  - **`SERVER_STARTED` added (2026-08-26, user request)** — the first genuinely engine-wide
    library event (`infoHash`/`torrentName` both null), recorded once at the end of
    `TorrentEngine`'s constructor (equivalent to "the app started," since exactly one engine
    exists per running process in production). Lets a timeline of events be correlated against
    process restarts — the motivating case was an auto-updater like Watchtower recreating the
    container unattended.
- **Watch folder** (picked as the explicit next thing to build, 2026-08-26, ahead of everything
  else on the list at the time) — drop a `.torrent` file into a new configurable
  `grimtorrenter.watch-directory` and it's auto-added, no manual upload needed. Polled every 30
  seconds (not `WatchService`/native filesystem events — unreliable through Docker bind mounts
  on macOS/Windows) on the same shared daemon thread `checkSeedingLimits()` already used,
  generalized from `seedingLimitScheduler` into a `maintenanceScheduler` both now run on. A file
  is only ever read once its size/mtime is unchanged across two consecutive ticks (a partial-
  write guard). Successes move to `watch-directory/added/`, failures to `watch-directory/failed/`
  (both cleaned up on a new live, **never-unlimited** `Settings.watchFolderRetentionDays`,
  default 7 days — same silent-normalize-anything-below-1 treatment as `eventLogRetentionDays`),
  with each move guarded by recreating the destination directory immediately beforehand in case
  either was deleted since the last tick. `addTorrent()` gained an internal, engine-only *source*
  concept so a watch-folder-triggered `ADDED` event's message reads "Added via watch folder,"
  distinguishing it from a direct upload; a failed add records a new `ERROR` event naming the
  file and reason. A new **Watch folder** settings group (enable toggle + retention field).
  ([[0056-watch-folder]])
  - **Deferred**: magnet-link files (e.g. a `.magnet` text-file convention) and a configurable
    poll interval — `.torrent` files only and a fixed 30-second cadence for this first pass.
- **Service status** (picked from `TODO.md`, 2026-08-30) — DHT and the inbound peer server
  failing to bind at startup previously only logged a `WARNING`, with no way for a user to know
  short of reading server logs. A new **Services** sidebar page lists both as a fixed
  RUNNING/DISABLED/FAILED checklist (`GET /api/system/services`, backed by a new
  `TorrentEngine.serviceStatuses()`), scoped deliberately to engine-wide singleton subsystems
  only — per-torrent status stays on the torrent itself. The same bind-failure catch block that
  drives this also records a normal library event (`DHT_UNAVAILABLE`/
  `PEER_SERVER_UNAVAILABLE`), so the same failure shows up with a timestamp in the Events tab.
  A sidebar nav badge shows the live failed-service count (hidden when zero); once loaded and
  all-clear, both the nav item and each `RUNNING` row on the Services page show an explicit
  accent-colored checkmark, not a literal green — this app's style guide deliberately avoids a
  red/green severity palette in favor of one reserved alarm color plus ink weight
  ([[0032-style-guide-and-primeng-theme]]), flagged and confirmed with the user before
  building it that way. DHT/peer server only ever bind once at construction (no retry), so
  "failed" is stable for the process lifetime — no live health-polling loop or
  begin/end event pairing was needed. ([[0059-service-status]])
  - Same pass, ahead of Services: a **JVM heap/CPU footer widget** — `GET
    /api/system/resource-usage` (`com.sun.management.OperatingSystemMXBean`, no new
    dependency) polled into the existing footer alongside disk free space, each stat behind
    its own icon (`pi-database`/`pi-server`/`pi-microchip`) once three numbers made the plain
    text ambiguous. Numbers only, not a graph — the endpoint is a stateless snapshot with
    nothing retained server-side, so a time series would mean either a client-side rolling
    buffer or new backend storage, deferred as a separate decision. ([[0043-app-shell-and-filtering]]'s
    own addendum)
  - **Known gap**: no cheap, deterministic way to force a real DHT/peer-server bind failure in
    a unit test today, so `serviceStatuses()`'s `FAILED` branch and the event recording it
    triggers have no automated coverage yet — same shape as the existing
    `TorrentEventListener` `ERROR`-mapping gap noted above.
- **Row selected highlight** (picked from `TODO.md`, 2026-08-30) — the row whose torrent the
  detail drawer currently has open now gets the style guide's full "Selected row" token (a 2px
  accent left edge plus an 8% accent wash, never a fully filled row), driven from the same
  `route.firstChild`/`NavigationEnd` pattern `TorrentList`'s existing `isDetailOpen` signal
  already uses, so it can't drift from the drawer's real open/closed state. The wash alone
  (the first cut, taken from `TODO.md`'s shorter paraphrase rather than the full
  `STYLE_GUIDE_NOTES.md` token) read ambiguously close to an in-progress torrent's own
  similarly-accent-washed progress underlay — the left edge, added once the user flagged it
  live, is what actually disambiguates the two. ([[0043-app-shell-and-filtering]]'s own
  addendum)
- **Magnet-add reliability, feedback, and a real MSE bug — a single long debugging session
  (2026-08-30)**, started from a user report that adding a magnet did nothing. Three real
  fixes came out of it, in the order they were found:
  1. **`MetadataFetcher` never actually respected the configured `EncryptionMode`** — it went
     through a `PeerConnection.connect()` convenience overload that silently hardcoded
     `EncryptionMode.DISABLED`, so every magnet metadata fetch connected in plaintext even
     with the default `PREFERRED` mode. Genuinely unrelated to the user's actual symptom (the
     block turned out to be connect-level, before any payload — encrypted or not — was ever
     sent), but a real, independently-worth-fixing gap; found and fixed along the way.
     ([[0052-message-stream-encryption]]'s own addendum)
  2. **Total silence on failure.** `TorrentEngine.addMagnet()` returns as soon as a background
     metadata fetch *starts*, not once it succeeds — a total failure (no reachable peer) was
     only ever logged server-side. Added a new `EventType.MAGNET_ADD_FAILED` library event,
     recorded at every failure point, plus a transient pending row in the torrent list
     (extending [[0029-optimistic-upload-feedback]]'s existing mechanism to magnets, which had
     never picked it up) that resolves — success or a toast naming the failure — once the real
     outcome is known, instead of the field just silently clearing either way.
     ([[0060-magnet-add-failure-feedback]])
  3. **The actual root cause, found via a live side-by-side with qBittorrent's own peer list**:
     GrimTorrenter was trying far too few peers to reliably beat ordinary swarm churn (most
     candidates in any real swarm are routinely unreachable at any given moment) — not a
     network-level block, the leading theory for most of the session until qBittorrent's own
     ~76-peer list (several on port 6881 itself) ruled that out directly. Reworked into a
     concurrent, retried, live-tunable design: candidates within a round now race via
     `ExecutorService.invokeAny()` instead of trying sequentially; `fetchMagnetMetadataViaTracker
     ThenAdd()`/`ViaDhtThenAdd()` are now bounded retry loops (re-announcing/re-querying DHT for
     fresh candidates) across an overall time budget, not a single batch; and all three tuning
     numbers (time budget, candidates per round, concurrency ceiling) are now live `Settings`
     fields (a new `LiveResizableSemaphore` makes even the concurrency cap resizable without a
     restart), editable from a new Magnet fetching settings group — confirmed live: the user's
     stalled magnet started downloading once rebuilt. ([[0028-magnet-links-and-dht]]'s own
     2026-08-30 addendum)
  - Also surfaced and fixed a real, unrelated flake in `ManyTorrentsRestoreLoadTest`'s own
    `PeakTrackingSemaphore` while running the full suite — see its own entry above.
  - **Two follow-on gaps identified**, both noticed via the same qBittorrent comparison: ongoing
    DHT peer discovery for an active torrent was one-shot, not periodic (unlike tracker
    reannounce) — **now fixed, see the periodic DHT re-query entry below** — and GrimTorrenter
    has no LSD (BEP 14) at all, still open, logged to `TODO.md`.
- **Periodic DHT re-query for genuinely trackerless torrents (2026-08-30)** — closes the
  one-shot-DHT-lookup gap surfaced above. Previously, a trackerless torrent's peer discovery
  was: one `dhtNode.findPeers(...)` call at add-time (`TorrentEngine.seedFromDhtIfTrackerless()`,
  now removed), then nothing further — the `NoOpTrackerClient` standing in for "no tracker"
  reported a deliberately huge (365-day) interval specifically so `reannounce()`'s own
  scheduling was a no-op for it. `TorrentSession` already had the machinery to do this properly
  for a *related* case — `startViaDhtBackstop()`/`reannounceViaDhtBackstop()`
  ([[0036-dht-backstop-for-tracker-bearing-torrents]]), built for a tracker-bearing torrent
  whose tracker is currently down — just never wired up for genuinely trackerless torrents.
  Added parallel `startViaDht()`/`reannounceViaDht()` methods (same shape, different failure
  semantics: no prior tracker success to consider "failed"), driven by a new live
  `Settings.trackerlessDhtReannounceIntervalSeconds` field (default 300s/5 minutes, exposed in
  the existing Network settings group) instead of reusing the fixed 1800s backstop interval —
  the user's own call, given how much faster qBittorrent's peer count grows; 300s balances that
  against DHT query-etiquette (re-querying the same info hash too often is poor citizenship, and
  the real qBittorrent-speed gap is mostly explained by a much richer routing table, not query
  frequency — see the DHT-sparseness item above). `dhtBackstopActive` is deliberately left
  untouched by the new path — a trackerless torrent doing DHT lookups is its normal operating
  mode, not a degradation. ([[0036-dht-backstop-for-tracker-bearing-torrents]]'s own 2026-08-30
  addendum)
- **DHT routing-table health: periodic bucket refresh + a real replacement policy (2026-08-30)**
  — closes the 21-vs-379-node gap identified in the same qBittorrent comparison. Checked
  directly against libtorrent-rasterbar's own `routing_table.cpp` rather than guessing from the
  BEP 5 spec alone. Two structural gaps this doc's own k-bucket section had already flagged as
  deliberately deferred: bootstrap's one self-lookup only ever explores the neighborhood near
  our own node id, and a full bucket never evicted a stale contact for a better one (the
  ping-then-evict contract existed and was tested, just never wired up). Turned both on:
  `DhtNode.seen()` now actually pings a full bucket's stale contact (off the receive-loop
  thread) and evicts it if unreachable; a new `RoutingTable.mostOverdueBucket()`/
  `randomIdInBucket()` pair drives a periodic `DhtNode.refreshRoutingTable()` tick — reusing
  `NodeLookup` exactly as this doc's own bootstrap section anticipated — on a new live
  `Settings.dhtRefreshIntervalSeconds` field (default 300s, engine-wide via
  `maintenanceScheduler`, a new row in the Network settings group). Persistence across restarts
  deliberately deferred to `TODO.md` — this fixes "stays sparse while running," not cold-start
  speed.
  - **Follow-up fix #1, same day**: the very next real run regressed to 1 DHT node — traced not
    to the replacement policy (initially suspected) but to a gap the fix itself didn't cover:
    this network's reachability to two of the three well-known bootstrap hosts is impaired,
    leaving bootstrap with only one contact, and `refreshRoutingTable()`'s per-bucket refresh
    can't recover from that — `NodeLookup` always seeds itself from what's already known, so it
    just re-queries the same starved handful forever. Fixed: below `MIN_HEALTHY_NODE_COUNT` (8)
    known nodes, `refreshRoutingTable()` now re-runs full bootstrap instead of a narrow bucket
    refresh, giving a poor first attempt a real repeated second chance every
    `dhtRefreshIntervalSeconds` — confirmed helping (1 → 2 nodes), just slowly.
  - **Follow-up fix #2, same day**: a second DEBUG capture showed the *identical* two hosts
    failing again — not flaky, a deterministic, persistent gap for this network, confirmed a
    third time via a direct manual KRPC ping test. Retrying the same 3 hosts could only ever get
    1 real vote. Added two more hosts to `Bootstrap.DEFAULT_HOSTS` (now 5, was 3):
    `dht.libtorrent.org` (a different port, 25401 — real bootstrap hosts don't agree on one;
    confirmed reachable, libtorrent's own host, likely why qBittorrent had hundreds of nodes on
    this same network) and `dht.aelitis.com` (from the actual list libtorrent/qBittorrent
    configures, supplied by the user — didn't respond from this network either, kept anyway for
    the same "may work elsewhere, never hurts" reasoning already applied to the two already-
    struggling defaults). `router.bitcomet.com`, also from that list, no longer resolves at all
    — confirmed independently by the user too, left out as permanently-dead weight.
  - **Follow-up fix #3, same day**: both fixes above still depend on the same handful of
    hardcoded hosts being reachable *right now*, every restart. Raised by the user directly,
    and already logged as a deliberately-deferred item — built the same day instead of waiting.
    Routing-table contacts now persist to a new `.grimtorrenter-dht-nodes` marker file (plain
    `ip,port` lines, no id — the real one always comes back fresh in the verification ping),
    loaded as a warm-start on `createDhtNode()` and saved on the periodic refresh tick plus on
    shutdown. Staleness is resolved for free: a persisted contact is only trusted once it
    actually answers a real ping, exactly like any hardcoded bootstrap host already is — no
    separate verification pass needed. Pinged **concurrently** (`DhtNode.bootstrap(List)`, a
    new overload), unlike `Bootstrap.seedFrom()`'s own sequential loop over the 5 hardcoded
    hosts — a persisted list could be far larger, so a warm start costs roughly one timeout
    regardless of how many contacts were saved, not time scaling with the count.
  - **Follow-up fix #4, same day**: the two DHT marker files (node id, and now the persisted
    routing table) sat directly at the download directory's root — visible clutter next to a
    user's actual torrent folders, unlike every per-torrent marker which correctly lives inside
    that torrent's own subdirectory. Raised by the user directly. Moved into the existing
    `grimtorrenter.config-directory` (already used by `settings.json`/`events/`) — `TorrentEngine`
    gained a new `configDirectory` constructor parameter, added the same way `watchDirectory`
    was ([[0056-watch-folder]]'s own precedent): a new widest constructor, the previous one
    delegating with `configDirectory` defaulted to `baseDownloadDirectory` so every existing
    caller/test is unaffected.
  ([[0028-magnet-links-and-dht]]'s own 2026-08-30 addendum)
- **DHT service status now distinguishes "healthy" from "bootstrapped but sparse"
  (2026-09-01)** — picked from `TODO.md`'s DEGRADED-state item, the one piece the DHT-health
  work above deliberately left open. `TorrentEngine.serviceStatuses()`'s DHT row now reports a
  new `DEGRADED` state (live, re-checked every call, not fixed at construction like
  `RUNNING`/`FAILED`/`DISABLED` still are) whenever `DhtNode.isDegraded()` — the routing table
  has fewer than `MIN_HEALTHY_NODE_COUNT` (8) known nodes, reusing the exact threshold
  `refreshRoutingTable()` already uses. Confirmed with the user: DEGRADED doesn't count toward
  the Services nav badge's failed-service count (it's running and self-healing, not a
  problem); no startup grace period (a flat live threshold check — a fresh DHT node
  genuinely is sparse until bootstrap/refresh catches up); and `GET /api/dht/status` (the
  header pill) stays unchanged, still just the raw node count — the Services page is the one
  place that interprets it qualitatively. Frontend reuses the existing `'dim'` `StatusTone`
  rather than adding a 4th tone (also confirmed — the style guide deliberately caps at 3), with
  its own explicit "Sparse routing table" text on the row so it doesn't read identically to
  `DISABLED`, the same "don't rely on tone alone" precedent `RUNNING`'s own checkmark already
  set. ([[0059-service-status]]'s own 2026-09-01 addendum)
- **Migrated off `@primeng/themes` onto `@primeuix/themes` entirely (2026-09-03)** — the last
  piece still coming from the deprecated package was the `Aura` preset object itself
  (`definePreset`/`@primeuix/themes` were already in use, see [[0032-style-guide-and-primeng-theme]]'s
  original "the preset" section). Diffed the two packages' shipped `Aura` exports directly
  before switching — structurally identical component-token maps, `@primeuix/themes`'s version
  just also bundles Aura's own base CSS (unused here either way). `package.json`'s
  `@primeng/themes` dependency dropped entirely; `npm install` (to catch the lockfile up) left
  for the user per this project's "builds run manually" convention. ([[0032-style-guide-and-primeng-theme]]'s
  own 2026-09-03 addendum)
- **Fixed: adding a `.torrent` file threw `crypto.randomUUID is not a function` in the Docker
  container specifically, not local dev (2026-09-06)** — `torrent-list.ts`'s `uploadFile()`/
  `submitMagnet()`/`submitMultipleMagnets()` used `crypto.randomUUID()` purely to key a pending-
  upload row locally in the UI (never sent to the backend). `Crypto.randomUUID()` is only
  defined in secure contexts (HTTPS, or `http://localhost`) - a self-hosted deployment reached
  over plain HTTP on a LAN IP/hostname (the ordinary way to reach the Docker container) isn't
  one, so the method is simply undefined there, while `ng serve` on `localhost` during local dev
  gets a browser secure-context exception and never hits it. Replaced with a new
  `generateLocalId()` helper (`shared/local-id.ts`, `Date.now()` + `Math.random()`) at all three
  call sites - no cryptographic randomness was ever needed for a client-local, ephemeral id.
  Prompted a sweep for the same class of bug: **"Copy magnet link" (torrent row context menu and
  the detail drawer) had the identical issue** - `navigator.clipboard` itself (not just
  `randomUUID`) is only defined in a secure context, so `navigator.clipboard.writeText(...)`
  throws synchronously in the Docker deployment, before either `.then()`/error handler ever runs
  - worse than the upload case, since it meant no error toast either, just a silent failure.
  Fixed with a new `copyToClipboard()` helper (`shared/clipboard.ts`) that falls back to the
  legacy `document.execCommand('copy')` (a hidden textarea, select, execCommand) when
  `navigator.clipboard` is unavailable - used at both call sites. A repo-wide grep for every
  other secure-context-gated API (service worker, geolocation, media devices, WebAuthn, share,
  Bluetooth/USB/HID, wake lock, `crypto.subtle`/`getRandomValues`) turned up nothing else.
- **`TRACKER_UNREACHABLE`/`TRACKER_RECOVERED` library events (2026-09-06)** — picked from
  `PROGRESS.md`'s own "Known gaps" list, the tracker-events half of [[0055-library-events]]'s
  originally-deferred pair. A new engine-only `TrackerStatusListener` callback on
  `TrackedTrackerClient` (the one place with a genuine before/after view of a single tracker's
  own status — `MultiTrackerClient` only aggregates), debounced against flapping:
  `TRACKER_UNREACHABLE` fires only after 2 consecutive failed reannounce cycles with no
  intervening success, `TRACKER_RECOVERED` fires on the very next success once unreachability was
  actually reported — asymmetric on purpose, confirmed with the user. Wired only for a torrent's
  own persistent tracker client (`addTorrent()`/`restoreOne()`), deliberately not the throwaway
  tracker client used to probe candidates during magnet metadata resolution.
  ([[0055-library-events]]'s own 2026-09-06 addendum)
- **`MAGNET_RESOLVED` (2026-09-06)** — the other half of that originally-deferred pair, now also
  closed. Resolved as reusing the existing `ADDED` event with a source-driven message (`"Added
  via magnet"`) rather than a new `EventType` - the same mechanism [[0056-watch-folder]] already
  built for `"Added via watch folder"`, just a second source value, avoiding a redundant second
  event per resolved magnet. `TorrentEngine.addFetchedTorrent()` (the single method both the
  tracker-based and DHT-based magnet metadata-fetch paths already funnel through) now passes
  `MAGNET_SOURCE` through the existing mechanism. ([[0055-library-events]]'s own 2026-09-06
  addendum)
- **Watch folder's two deferred items, both closed (2026-09-06)** — a configurable poll interval
  (a new live `watchFolderPollIntervalSeconds` `Settings` field, same "engine-wide scheduled
  task, takes effect on the backend's next restart" shape as `dhtRefreshIntervalSeconds`,
  replacing the previous fixed 30s constant) and `.magnet` file support (a dropped file is just a
  bare magnet URI as its whole text content; `addMagnet()` gained the same `source`-threading
  mechanism `addTorrent()` already had, so a watch-folder-dropped magnet's eventual `ADDED`
  event also reads "Added via watch folder" rather than the generic "Added via magnet"). A
  magnet add is fundamentally asynchronous (a background peer metadata fetch, not a synchronous
  outcome like a `.torrent` file) - "added" for a `.magnet` file means the fetch attempt was
  *accepted*, not that it actually resolved; a real background failure still surfaces as its own
  `MAGNET_ADD_FAILED` event rather than by the file's on-disk location, the same "success at
  request time isn't the same as success" shape already established for the REST magnet-add
  endpoint. ([[0056-watch-folder]]'s own 2026-09-06 addendum)
- **Settings page restyled: vertical section nav + one consistent row shell (2026-09-04/05)** —
  the 7 groups moved from a stacked single page (each its own `<fieldset>`, its own slightly
  different row CSS — cataloged in `SETTINGS_LAYOUT_PATTERNS.md`, 21 rows, 7 different control
  implementations for 4 conceptual types) to a `.blueprint`-framed two-column layout: a vertical
  nav on the left (matching the torrent list's own selected-row treatment), the active group's
  heading/hint/rows on the right, all sharing one global row shell and 4 control shapes (toggle,
  native select, number+unit, number+unit+enable-toggle) instead of per-group CSS. Built from a
  Claude Design handoff (`SETTINGS_PAGE.md` + a `.dc.html` prototype export), with several
  deliberate deviations from it — PrimeIcons kept over the handoff's Lucide icons, restart/live-
  timing caveats kept in row descriptions rather than dropped, `p-toggleswitch` kept (re-themed)
  rather than hand-rolled, and a real unit-label error in the handoff itself caught and fixed
  (Burst allowance mislabeled "KB/s", actually a duration) — all confirmed with the user rather
  than assumed. Rate limiting's `xUnlimited` fields renamed/inverted to `xEnabled` so its
  enable-toggle means the same thing as every other toggle on the page. Registration-mark corner
  decorations, previously exempted app-wide as not worth the maintenance cost
  ([[0032-style-guide-and-primeng-theme]]), turned out to need no PrimeNG-fighting at all once
  actually costed out — added to Settings' own frame specifically, with the wider rollout logged
  to `TODO.md` rather than done everywhere at once. Three real Aura/PrimeNG base-CSS conflicts
  found via live devtools verification, not guessed at — `p-toggleswitch` clipping under flex-
  shrink, `p-inputgroup`'s own `width: 100%`/`flex: 1 1 auto` fighting a fixed-width numeric
  field, and an equal-specificity cascade-order loss on the first fix attempt — all documented
  with the actual computed-box evidence in [[0045-settings-page]]'s own 2026-09-05 addendum.
- **Peer/seed-count investigation and fixes (2026-09-06)** — a real user report ("GrimTorrenter
  shows 1-2 peers for a torrent qBittorrent finds dozens of peers/hundreds of known peers for on
  the same system") root-caused and fixed end to end, verified against the user's own real
  torrent throughout, not just in tests. Three real, distinct root causes, found in sequence as
  each fix exposed the next bottleneck - see `TODO.md`'s own matching Performance entry for the
  full investigation trail (qBittorrent side-by-sides, DEBUG logging added along the way, exact
  before/after numbers):
  1. **DHT was only a last-resort backstop, never a concurrent peer source, for a tracker-bearing
     torrent** - fixed by making `TorrentSession.discoverPeersViaDht()` (new) a routine, periodic,
     independent task for any non-private torrent DHT is eligible for, regardless of tracker
     health, replacing the old backstop-only/trackerless-only special-casing
     ([[0036-dht-backstop-for-tracker-bearing-torrents]]'s own 2026-09-06 revision). Surfaced a
     real prerequisite gap along the way: BEP 27's "private" flag had never been parsed anywhere
     in this codebase - now parsed (`TorrentMetadata.isPrivate()`) and gates both DHT and PEX,
     closing what would otherwise have been a live private-tracker privacy leak once DHT became
     routine.
  2. **`fillConnections()` was a one-shot burst, not a continuously-replenishing pool** - fixed by
     having `attemptConnect()`'s failure path and `PeerListener.onDisconnected()` both trigger a
     fresh refill instead of waiting for the next external tracker/DHT/PEX batch
     ([[0017-torrent-session]]'s own 2026-09-06 revision). This fix shipped with two real,
     sequential production bugs of its own, both found and fixed the same night: an
     `OutOfMemoryError` (an uncontrolled concurrent-attempt cascade - fixed with a `Semaphore`
     bounding total in-flight-or-established connections atomically) and, once that was deployed,
     the same address being attempted a dozen-plus times within milliseconds instead of spreading
     across the known pool (fixed with a second atomically-claimed set, `inFlightAddresses`).
     Both have dedicated regression tests.
  3. **`MultiTrackerClient` implemented strict BEP 12 tier fallback** (stop at the first working
     tracker, never touch the rest) - fixed by announcing to every configured tracker concurrently
     on every call instead, aggregating a deduplicated union of peers and the minimum interval
     among the successes ([[0022-multi-tracker-fallback]]'s own 2026-09-06 revision). A qBittorrent
     screenshot of the same real torrent was the deciding evidence: several different tiers were
     independently "Working" with distinct, non-duplicate seed/peer/leech counts, proving real
     clients don't limit themselves to one tracker's slice of the swarm. Deliberately kept a
     shared single-announce-cycle model rather than per-tracker independent scheduling (the more
     correct, substantially bigger alternative) - confirmed with the user as the right scope for
     one night's work; logged as a follow-up in `TODO.md` if the shared-cycle model's soft
     politeness cost ever turns out to matter.

  **Verified end to end on the user's real system**: the same torrent went from 0-1 connected
  peers and 1 working tracker to 20 connected peers, 9 working trackers, multiple peers actually
  unchoking and sending real data, and genuine sustained throughput (96.0 KB/s at 2% and
  climbing) - deployed for a 24-hour stability test.
- **Authentication for the REST API/UI, built and test-verified (2026-09-07)** -
  picked from `TODO.md`, raised by the user: the REST API is one of this implementation's real
  strengths, but that's moot if it can't be safely exposed beyond localhost/LAN. A single
  shared password (no username - one torrent list per deployment, not one per account),
  persisted in its own `auth.json` (deliberately separate from `settings.json`, which
  `GET /api/settings` echoes back verbatim) and genuinely live-changeable via a new
  `PUT /api/auth/password` while the app keeps running - revised away from an original
  deploy-time-only credential once the user pointed out that can't support changing the
  password live. Bearer-token sessions (`POST /api/auth/login`/`logout`), a
  `AuthenticationFilter` gating every `/api/*` request once a new live `Settings.authEnabled`
  is true (default false; rejected by `SettingsResource` unless a password already exists, so
  it can never end up true with nothing to log in with), and a token passed as a WebSocket
  subprotocol (`Sec-WebSocket-Protocol: bearer, <token>`) rather than a URL query param -
  revised after an automated security review flagged that a reverse-proxy access log would
  otherwise capture the token in plain sight. Session length (`Settings.authTokenTtlDays`,
  sliding, default 30) is itself a live setting too, at the user's request. A global
  failed-login lockout with exponential
  backoff; deliberately no IP-allowlist/LAN-bypass feature (the exact mechanism behind a real
  qBittorrent CVE). Frontend: `AuthService`/`authInterceptor`/`authGuard`, a standalone
  `/login` route rendered outside the app shell entirely, and a new Security settings group.
  Explicitly **not** a substitute for TLS - a bearer token sent over plain HTTP is just as
  interceptable as any other credential; confirmed with the user that GrimTorrenter won't
  terminate TLS itself and operators are expected to front it with a reverse proxy before
  exposing it to the internet. The full `mvn test` reactor (364 tests) passes; getting there
  found and fixed four real bugs (a test StackOverflow from an overzealous find/replace, a
  Quarkus/SmallRye gotcha where a `String`-typed `@ConfigProperty` with an empty-string
  `defaultValue` isn't actually treated as having one - fixed via `Optional<String>` instead -
  a login-lockout policy that penalized a single honest typo, and a stale test assertion missing
  a bearer token). One real bug also came from an automated security review, not a test run: the
  WebSocket token originally rode as a `?token=` URL query param, which a fronting reverse proxy
  (recommended above, for TLS) would commonly capture in its own access log - moved to the
  `Sec-WebSocket-Protocol` header instead. A real UX issue surfaced by the user manually
  exercising the Settings page, also fixed same-day: the "Require a password" toggle was
  originally disabled until a password existed, sitting *above* the password field - a
  confusing, easy-to-miss precondition. Reordered (password field first) and, at the user's own
  suggestion, changed from a disabled control to a validity-based one - the toggle is always
  clickable, but toggling it on with no password set marks it invalid, disabling the page's own
  Save button (the same mechanism every other group's validation already uses) with a specific
  visible reason shown right at the toggle, rather than a disabled control or a generic
  post-Save error. ([[0061-authentication]])
- **Local Service Discovery, BEP 14 (2026-09-09)** — picked from `TODO.md`, the last
  remaining item of this engine's original peer-discovery backlog (DHT-as-a-concurrent-source,
  PEX, and concurrent multi-tracker announce were all already done). A new engine-wide
  `LsdService` announces every active, non-private torrent to the LAN over IPv4 multicast
  (`239.192.152.143:6771`) and listens for the same from other clients, feeding discovered
  peers into the existing `addKnownPeers()` path — architecturally the same shape as
  `DhtNode`/`PeerServer` (one shared socket per engine, not per torrent). Self-suppression via
  a random per-instance cookie rather than relying on platform-specific multicast-loopback
  socket options; BEP 27 privacy gating mirrors DHT/PEX exactly (a private torrent's info hash
  is never announced, and an incoming announcement for one is never trusted regardless of what
  the sender claims). Surfaces a real per-torrent `usesLsd` field via a new
  `TorrentSession.lsdActive` construction-time snapshot rather than a live engine lookup —
  `TorrentEventListener` deliberately has no `TorrentEngine` reference (avoids a circular CDI
  dependency with `TorrentEngineProducer`), so the natural "just ask the engine" approach
  wasn't reachable from the one call site that matters most (every live WebSocket
  state-change broadcast). New `lsdEnabled`/`lsdAnnounceIntervalSeconds` settings (restart-
  required, same shape as `dhtEnabled`/`dhtRefreshIntervalSeconds`), a third Services-page row,
  and the Trackers tab's peer-sources line now reads the guide's full `[DHT] · [PeX] · [LSD]`
  ([[0032-style-guide-and-primeng-theme]] had originally dropped `[LSD]` specifically because
  it didn't exist yet). `TorrentEngine`'s new `enableLsd` constructor flag deliberately defaults
  to false in every backward-compat overload (unlike `enableDht`/`acceptIncomingConnections`,
  threaded through every overload from the start) - defaulting a new real-socket feature to on
  would have silently started binding a real multicast socket in 50+ pre-existing test call
  sites. **Same-day fix, caught in review**: the periodic engine-wide announce sweep alone
  repeated a real mistake DHT already hit and fixed (design_docs/0036's own zero-initial-delay
  addendum) - a freshly-activated torrent could wait up to 5 minutes for its first LSD
  announce. Fixed with a `TorrentSessionListener` decorator that fires an immediate,
  single-torrent announce on activation, reaching all five real activation paths (including
  the ones `TorrentEngine` doesn't directly drive, like every torrent restored at startup on a
  container restart) rather than just the two `TorrentEngine`'s own call sites would have
  covered. ([[0062-local-service-discovery]])
- **Persistent lifetime stats (2026-09-10)** — closes a gap [[0054-seeding-limits]] explicitly
  deferred at the time: lifetime uploaded bytes, cumulative active time, and completed-on
  timestamp now all survive an engine restart (lifetime *downloaded* bytes needed no new work —
  completed pieces already persist on disk across restarts on their own). `TorrentSession` gains
  `lifetimeUploadedBytes()` (a baseline plus `bytesUploaded()`, not an overload of it -
  `bytesUploaded()` stays session-scoped since BEP 3's announce field and the seeding-limit
  ratio check both depend on that meaning) and `timeActiveMillis()` (a genuinely new
  `AtomicLong` accumulator, "active" meaning DOWNLOADING/VERIFYING/SEEDING, hooked into
  `setState()`'s existing single choke point) - both user-confirmed decisions. One new marker
  file per torrent, `.grimtorrenter-lifetime-stats` (`key=value` lines, written atomically),
  flushed on the existing 30s `maintenanceScheduler` tick plus on pause/keep-files-remove/
  shutdown; carries forward across a "remove but keep files" re-add, same precedent
  `SeedingLimitOverride` already set. Fixed a real restore-time bug for free: `completedAtEpochMillis`
  previously always started at in-memory `0` on restore, so an already-complete torrent got
  silently re-stamped "completed" on every restart - the constructor now takes the persisted
  value directly. New fields ride the existing always-broadcast `TorrentView`; frontend shows
  Time Active (a new shared `humanizeDuration()` helper extracted from `FormatEtaPipe`, plus a
  new `FormatDurationPipe`), Completed On, and a lifetime Share Ratio in the detail header's
  fact grid, growing it from 8 to 9 cells ([[0032-style-guide-and-primeng-theme]]'s own
  2026-09-10 addendum, confirmed with the user as a deliberate guide revision).
  ([[0064-persistent-lifetime-stats]])
  - **Own addendum, 2026-09-11**: a real (if rare) test flake in the seeding-limits stop check
    traced to a memory-visibility gap - `completedAtEpochMillis` was stamped *after* the
    `volatile state` write inside the same `synchronized` block, so a reader thread on another
    thread could observe `state() == SEEDING` without yet seeing the completion timestamp, since
    only the state write's own happens-before edge was guaranteed. Fixed by stamping the
    timestamp *before* the state flip, still under the same lock. ([[0054-seeding-limits]]'s
    own 2026-09-11 correction)
- **Config-side per-torrent storage, and a single-file wrapper-folder fix (2026-09-10)** —
  raised by the user while scoping the lifetime-stats work above: the download folder didn't
  look like what other BitTorrent clients produce. Every per-torrent marker (torrent file,
  state, seeding-limit override, added-at, and 0064's new lifetime-stats marker) moves out of
  the download directory entirely, into `configDirectory/torrents/<infoHash-hex>/` - the
  download folder now holds nothing but real content. `.grimtorrenter-infohash` is retired
  outright (no longer needed once the config folder is itself keyed by info hash); a new
  `.grimtorrenter-download-path` marker becomes the sole source of truth for where a torrent's
  content actually lives, inverting [[0026-resume-state-persistence]]'s original "the
  directory's existence is the record" property - accepted, not engineered around, since a
  manually-deleted download path already self-heals via `TorrentStorage.create()`'s existing
  unconditional preallocate-and-reverify behavior (a silent full re-download, no crash). Also
  fixes single-file torrents getting a redundant wrapper folder
  (`downloads/movie.mkv/movie.mkv` → `downloads/movie.mkv`) - a "known minor cosmetic quirk"
  flagged and deferred back in [[0024-name-based-download-directories]], fixed here as the same
  underlying `resolveDownloadDirectory` rewrite touches both issues together. No migration -
  confirmed with the user: this app hasn't shipped yet, so the old layout is replaced outright.
  ([[0065-config-side-per-torrent-storage]])
- **Peer diagnostics: connection direction, peer-source attribution, wasted bytes (2026-09-10)**
  — the last three High-value qBittorrent-parity items. `PeerConnection` gains a `boolean
  incoming` field, hardcoded from its two existing factory families (`connect()` always
  outbound, `accept()` always inbound) rather than threaded through as new caller-supplied data.
  `TorrentSession.knownAddresses` becomes `Map<PeerAddress, PeerSource>` (`TRACKER`/`DHT`/`PEX`/
  `LSD`/`UNKNOWN`, a new `peer`-package enum) - first-source-wins (`putIfAbsent`, confirmed with
  the user: answers "how did we originally learn of this peer," not "what's vouching for it
  right now"), tagged at every `knownAddresses`-adding call site. Direction and source are
  deliberately separate fields, not one combined enum - an incoming connection's source is
  always `UNKNOWN`, since "how a peer found our address" isn't answerable from our side of an
  inbound connection. Wasted bytes: a new counter incremented by exactly the piece length
  whenever a live-download hash check fails (not restore-time re-verification - a meaningfully
  different thing) - persisted as a fourth field joining `PersistedLifetimeStats` rather than
  new infrastructure ([[0064-persistent-lifetime-stats]]'s marker/flush machinery, confirmed
  with the user). Peers tab gets a compact icon pair (direction arrow, source letter, both
  tooltipped) rather than new columns - no room in the drawer's 430px width; the detail header's
  fact grid grows to 10 cells for `Wasted`, a same-day extension of
  [[0032-style-guide-and-primeng-theme]]'s addendum above. ([[0066-peer-diagnostics]])
- **Per-peer progress/relevance, lifetime average speed, tracker peer count, re-announce
  countdown (2026-09-10)** — the remaining plain-metric Medium-value items (per-torrent
  bandwidth/connection limits, the fifth, is a control not a metric and stays a separate future
  decision). `TorrentSession.peers()` now computes `percentAvailable` (pieces the peer has /
  total) and `relevance` (pieces the peer has that we still need / pieces we still need - what
  actually explains "why is this peer not helping me") by iterating `peerHasPiece()` across
  every piece per connection per 3s poll. Both ride the Peers tab's existing `Done` column slot
  (already reserved in the README spec, never filled until now) rather than a new column;
  relevance rides a tooltip on it. Average lifetime download/upload speed is a pure frontend
  derivation (`lifetimeUploadedBytes`/`bytesDownloaded` over `timeActiveMillis`, both already on
  `Torrent` since the two bullets above) shown as a tooltip on the existing Down/Up fact cells,
  not new cells. `TrackerStatus`/`TrackerView` gain a `peers` field (`response.peers().size()`
  from a successful announce, survives a subsequent failure like `seeders`/`leechers` already
  do) shown in the existing non-working-tracker tooltip. Tracker re-announce countdown replaces
  the tooltip's absolute `Next: <date>` with a relative, humanized countdown (`Re-announces in
  4m 12s`, via the same shared `humanizeDuration()` helper).
  ([[0067-per-peer-progress-and-tracker-metrics]])
- **SPA fallback routing for direct navigation/refresh (2026-09-11)** — closes a long-standing
  `TODO.md` item: refreshing (or directly navigating to) a client-side route like
  `/torrents/<infoHash>` 404'd, since static-resource serving has no notion of Angular's own
  router. **Not** a JAX-RS catch-all resource - traced through `AuthenticationFilter`
  ([[0061-authentication]]) and found that a `@PreMatching` filter runs before resource matching
  even happens, so a plain unauthenticated page refresh with `authEnabled` on would get a 401
  instead of the intended fallback, worse than the bug being fixed. Registered directly on the
  Vert.x `Router` instead (`SpaFallbackRoute`, `@Observes`-on-`Router`-at-startup, same idiom
  `TorrentEngineLifecycle` already uses), entirely outside RESTEasy Reactive's dispatch pipeline
  - the same way the built-in static-file handler already bypasses auth. `.last()` so it only
  ever fires for a GET nothing else claimed; `/api`/`/ws` explicitly excluded inside the handler
  too, defensively. `index.html`'s bytes are read once at Router-registration time, not per
  request; if absent (a plain local `mvn test`/`quarkus:dev` run with no Docker-built frontend
  bundle), the fallback route is simply never registered rather than failing startup.
  ([[0068-spa-fallback-routing]])
- **Persist a torrent's existence before starting it, not after (2026-09-11)** — raised by the
  user while looking at the SPA-fallback bug above: `TorrentEngine.addTorrent()` used to run the
  initial synchronous tracker announce *before* writing the torrent-file/state/added-at markers
  `restore()`'s entire discovery mechanism depends on, so a crash in that window left a torrent
  genuinely running (possibly already writing real piece data to disk) with nothing on disk
  saying it had ever been added - the next `restore()` would never find it. Fixed by writing
  every config marker before constructing or starting the session at all. Confirmed with the
  user as the intended behavior generally, not just a crash-safety nitpick: "added, but not
  currently able to start" is a real, valid state, the same way a tracker/DHT failure already
  leaves a torrent visible in `ERROR` rather than silently un-adding it
  ([[0036-dht-backstop-for-tracker-bearing-torrents]]). Metadata parsing and download-path
  resolution still come first, deliberately unchanged - a torrent that never successfully
  parsed was never really "added." ([[0069-persist-before-starting]])
- **Pending magnets as a first-class, restart-durable, REST-visible state (2026-09-11)** —
  closes a real gap raised by the user: a magnet's metadata-fetch was entirely transient
  (nothing on disk, nothing in any REST response said it was happening), so a page refresh lost
  the client's only record of it and an engine restart lost it even harder. Modeled as a state,
  not a separate entity: a new lightweight `TorrentEngine`-owned `Map<InfoHash, PendingMagnet>`
  registry, rendered through the exact same `TorrentView` DTO shape every real torrent already
  uses via a new `TorrentView.fromPendingMagnet(...)` factory - `state = "FETCHING_METADATA"` (a
  literal string, not a new `TorrentState` enum value; that enum stays reserved for real
  `TorrentSession` transitions). Persisted via a new `.grimtorrenter-magnet-pending` marker
  written before the background fetch thread even starts (same declare-before-acting principle
  as the bullet above), deleted the moment the attempt concludes by whatever path concludes it;
  a crash mid-fetch leaves the marker in place and `restore()` re-drives the fetch with a fresh
  time budget, not resumed elapsed time. `POST /api/torrents/magnet` now returns the pending
  entry's `TorrentView` synchronously instead of an empty 200 - mirrors the file-upload
  endpoint's existing shape and is what let the frontend drop its bespoke
  placeholder-reconciliation logic entirely (`PendingUpload.infoHash`, `pendingInfoHashEffect`,
  `magnetDisplayName()`'s placeholder use, all removed). `GET /api/torrents` (list and single),
  and the periodic WebSocket snapshot, all merge pending magnets in alongside real sessions with
  no bespoke per-consumer handling needed. Cancellation checks the pending registry first in
  `removeTorrent()`, falling through to real-session removal - bounded, not instant (the
  in-flight fetch loop checks "am I still pending" once per retry round, not
  mid-network-call). ([[0070-pending-magnet-as-first-class-torrent]])
- **Thin frontend as a standing consideration for every decision (2026-09-11)** — stated
  directly by the user while scoping the pending-magnets work above, promoted to a standing
  consideration alongside [[0051-stability-as-a-standing-consideration]], not a one-off
  preference: a different client built against the REST API alone should have to recreate as
  little UI-side logic as possible. Concretely, when a decision touches both layers: prefer
  modeling new behavior as a state/field on an existing generic resource shape over a parallel
  frontend-only concept to merge/reconcile; prefer a synchronous REST response carrying the real
  resource over an acknowledgement the client polls/reconstructs state around; treat existing
  frontend-only reconciliation logic as a signal worth checking against this principle. Doesn't
  rule out genuine input-validation/preview logic or per-viewer ergonomics (remembered UI state)
  - only logic that stands in for durable backend state.
  ([[0071-thin-frontend-as-a-standing-consideration]])
- **Per-torrent bandwidth and connection limits (2026-09-12)** — picked from `TODO.md`, the
  "deserves its own decision" item flagged when the qBittorrent-parity metrics work landed. One
  combined feature, one `TorrentLimitOverride` record (upload/download/max-connections), one
  marker file (`.grimtorrenter-torrent-limit-override`, config-side per
  [[0065-config-side-per-torrent-storage]]), one context-menu dialog - structurally the same
  shape [[0054-seeding-limits]] already established, reusing that dialog's `LimitMode`/
  `modeFor`/`sentinelFor`/`modeOptions` helpers (extracted to a shared `limit-mode.ts`) for a
  third row rather than inventing a new UI paradigm. Two real, deliberate asymmetries from
  seeding limits' own precedent, both confirmed with the user:
  - **A per-torrent bandwidth override *replaces* the global cap for that torrent, rather than
    nesting under it** - a departure from [[0042-rate-limiting]]'s original "one global cap over
    combined traffic" framing. `RateLimiters` (previously a bare record) became a small class
    backed by a `Supplier<RateLimiter>` per direction so `forTorrent()` can pick, live on every
    call, between the literal shared global `RateLimiter` (inherit) or a dedicated per-torrent
    one (override) - zero changes needed at either real call site
    (`PeerConnection.java:369,508`). Accepted tradeoff, stated plainly: an overridden torrent's
    traffic is no longer bounded by the global cap at all, so total engine bandwidth can exceed
    the configured limit once any torrent is overridden.
  - **The connections override is resolved once, at construction/restore time only - not live**,
    unlike bandwidth. A `Semaphore`'s permit count can't be live-resized the way a
    `RateLimiter`'s limit can; building that resizing was judged disproportionate effort for
    this feature. Precisely: `pauseTorrent()`/`resumeTorrent()` reuse the same `TorrentSession`
    object, so a change only takes effect on a full app restart or a remove-and-re-add of that
    torrent, never on a plain pause/resume - both the Settings-page row and the dialog's own
    copy say this exactly, not a vaguer "restart required." `MAX_CONNECTIONS` (a hardcoded
    constant, never previously user-facing) became `DEFAULT_MAX_CONNECTIONS` plus a real
    `Settings.maxConnectionsPerTorrent` field and per-session instance field. Explicit-`0`-for-
    connections resolves to `Integer.MAX_VALUE`, the same "unbounded" convention
    `pieceVerificationLimiter`'s own lower-arity overload already uses.
  New `GET`/`PUT /api/torrents/{infoHash}/limits`, exact mirror of the seeding-limits REST pair.
  ([[0072-per-torrent-limits]])
- **Tracker and peer-source details dialog (2026-09-12)** — picked from `PROGRESS.md`'s own
  suggested-next-steps list / `TODO.md`'s 2026-09-06 "UI idea, still open." Turned out to be a
  pure display gap, zero backend/REST changes: `TrackerView`/`Tracker` already carried
  seeders/leechers/peers for every tracker (just never shown for a *working* one - only hidden
  in a tooltip on non-working ones), and per-peer `source`/`percentAvailable`
  ([[0066-peer-diagnostics]]/[[0067-per-peer-progress-and-tracker-metrics]]) were already fully
  delivered by the existing `/peers` endpoint. New `TrackerDetailsDialog`, fully self-sufficient
  (fetches both trackers and peers itself, each via its own small visibility-gated poll -
  `pollWhileInput`, the existing shared helper, is keyed to a string and can't gate on a plain
  boolean), opened identically from a small trigger at the top of *both* the Trackers tab and
  the Peers tab (a plain styled `<button>`, not `p-button` - no existing small-link precedent
  elsewhere in the app to match instead, and duplicated per-component since styles are scoped
  that way here). One combined dialog, not two - the peer-source breakdown already treats
  "Tracker" as one of its own rows, so splitting it would either duplicate tracker info or
  arbitrarily drop that row depending on entry point; mirrors qBittorrent's own layout (the
  original inspiration), which shows DHT/PeX/LSD inside its trackers view rather than
  separately. Both main tabs are otherwise completely unchanged, keeping the style guide's
  deliberate "N trackers working" collapse rather than reopening it. Two halves inside the
  dialog: a full per-tracker table (every tracker, not just non-working), and a peer-source
  connected/seeding breakdown (Tracker/DHT/PeX/LSD/"Other (incoming)", always all five rows) -
  the latter computed entirely client-side from the `/peers` response, the
  [[0071-thin-frontend-as-a-standing-consideration]]-aligned choice here specifically because
  nothing outside this on-demand dialog needs the aggregate (unlike `usesDht`/`usesLsd`, which
  ride the always-broadcast `TorrentView` because the main tab view needs them too). Introduces
  a new "counts as seeding" convention (`percentAvailable >= 1`) that didn't exist anywhere in
  the frontend before. ([[0073-tracker-and-peer-source-details]], including its own same-day
  addendum)
- **µTP (BEP 29) transport, slice 1 of 5: wire codec + standalone reliable-delivery state
  machine (2026-09-13)** — picked from `TODO.md`, full commitment confirmed with the user after
  an explicit cost/benefit review (the peer connection layer has been TCP-only since
  [[0015-peer-connection]], never a deliberate decision; the review weighed that against real
  costs - this being comparable in scope to [[0028-magnet-links-and-dht]], a genuinely new
  per-connection resource-timing shape [[0007-concurrency-model]] didn't cover, and a benefit
  this project's own peer/seed-count investigation suggests is real but secondary to the
  connection-management fixes already shipped). New `utp` package: `UtpPacketType`/`UtpPacket`/
  `UtpPacketCodec` (the 20-byte BEP 29 header, styled after `dht/KrpcCodec.java`) and `UtpSocket`
  (handshake, wraparound-safe seq/ack tracking, Jacobson/Karels RTO estimation with Karn's
  algorithm, per-packet retransmission with no selective-ack yet, a fixed non-LEDBAT interim
  congestion window) - entirely standalone, not wired into `PeerConnection`/`TorrentSession`/
  `DhtNode` (slices 2-4) or replaced with real LEDBAT (slice 5) yet. Two real bugs caught by the
  test suite and fixed same-day: the initiator's own connection-ID assignment was backwards
  (every post-handshake packet carried the wrong ID and was silently rejected by the acceptor,
  hanging every data-transfer test), and `UtpPacket`'s generated `equals()` compared its
  `byte[]` payload field by reference identity rather than content (a well-known Java records
  gotcha). See [[0074-utp-transport]]'s own slice 1 implementation notes for both.
- **µTP (BEP 29) transport, slice 2 of 5: `PeerConnection` transport facade (2026-09-13)** — new
  `PeerTransport` interface (`peer` package - `getInetAddress`/`getPort`/`setSoTimeout`/`close`,
  the four `Socket`-specific operations `PeerConnection` needs beyond the `InputStream`/
  `OutputStream` pair it already treats independently) plus `SocketPeerTransport`/
  `UtpPeerTransport` adapters, so `PeerConnection` can sit on either transport. The dependency
  runs one way (`peer` → `utp`) - `UtpSocket` itself never references `PeerTransport`, gaining
  only new, transport-agnostic public methods (`getInputStream()`/`getOutputStream()` via new
  `UtpInputStream`/`UtpOutputStream`, mirroring `mse`'s own `Rc4InputStream`/`Rc4OutputStream`;
  `remoteAddress()`; `setReceiveTimeoutMillis()`, closing a real gap - without it a silently-dead
  µTP peer would hang `PeerConnection`'s read loop forever, since µTP has no equivalent of a TCP
  socket's own "peer is gone" read failure). **Every existing `PeerConnection` call site and
  test is completely unchanged** - the only diff is internal (`Socket` field → `PeerTransport`).
  New package-private `connectViaUtp()`/`acceptViaUtp()` (not a production entry point yet -
  slices 3-4 decide that) exist purely so a new test could prove the facade carries a genuinely
  real BT handshake and message over a real `UtpSocket` pair, not just compile. One real bug
  caught in review (a cleanup-robustness regression in the refactor) and one real test flake
  caught by the actual `mvn test` run (both real sides in the new test advertise BEP 10
  extension-protocol support, unlike every existing `PeerConnectionTest` fake peer, so both
  auto-fire an extended handshake message that raced the test's own explicit message) - both
  fixed same-day, see [[0074-utp-transport]]'s own slice 2 implementation notes.
- **µTP (BEP 29) transport, slice 3 of 5: inbound wiring (2026-09-13)** — `DhtNode` now demuxes
  µTP from KRPC on its own shared UDP socket/port (a new `utp.UtpAcceptor` registry, keyed by
  remote address + connection id, that's the only thing allowed to call `socket.receive()`) and
  routes an accepted connection into `TorrentSession` by info hash, mirroring `PeerServer`'s own
  TCP path end to end via three new siblings (`peer.UtpIncomingConnectionHandler`/
  `peer.UtpPeerAcceptor`/`TorrentSession.acceptIncomingUtpConnection`) rather than force-fitting
  the existing `Socket`-typed `IncomingConnectionHandler` a µTP connection has no real socket
  for. `UtpSocket` itself gained a second, shared-socket mode (`acceptShared()`/
  `deliverIncoming()`/`setOnClosed()`) alongside its original self-contained one - the "many
  connections sharing `DhtNode`'s one socket" design work slice 1 explicitly deferred. Gated
  behind new `Settings.utpEnabled` (default off, restart-required, exposed in the Network
  settings group) - introduced in this slice rather than deferred to slice 4 as originally
  scoped, since the interim congestion window's "not yet a polite citizen" risk applies to
  accepting an inbound connection just as much as initiating an outbound one, and real clients
  already attempt inbound µTP against any reachable peer regardless of this codebase's own
  outbound support. Test-verified end to end, including a real `UtpSocket` connecting against
  `DhtNode` while ordinary DHT `ping()` traffic flows through the very same socket
  (`DhtNodeUtpTest`) - `mvn test` passed cleanly on the first run, no bugs found. See
  [[0074-utp-transport]]'s own slice 3 implementation notes.
- **µTP (BEP 29) transport, slice 4 of 5: outbound wiring (2026-09-14)** — `TorrentSession.
  attemptConnect()` now tries µTP first, falling back to plain TCP on failure (confirmed with the
  user - not a race), gated on the same `Settings.utpEnabled` slice 3 introduced; no MSE over
  µTP, mirroring slice 3's inbound precedent. Per a mid-slice user request, the µTP leg's own
  connect timeout is a new, genuinely live `Settings.utpConnectTimeoutSeconds` (default 2s, user-
  configurable in the Network settings group) rather than a hardcoded constant - `UtpSocket`'s
  existing general-purpose handshake budget is ~5-6 seconds worst case, which would otherwise add
  that much latency to every connection attempt against the many peers that aren't µTP-capable.
  `UtpSocket` gained a new `Duration`-bounded `connect()` overload for this (retry *count* derived
  from the timeout at the existing fixed retry interval), used only by this fallback path - the
  general-purpose 2-arg `connect()` and the wraparound-test seam are both unchanged.
  `utpEnabled` itself stayed a plain, once-captured boolean rather than a `Supplier` (unlike
  `utpConnectTimeoutSeconds`) - deliberately, so this one setting's liveness semantics stay
  uniform between its inbound (structurally restart-required) and outbound (no such requirement
  of its own) uses. Test-verified end to end (a real µTP-speaking fake peer, and a TCP-only one
  proving the fallback path itself works, both reached via `TorrentSession.addKnownPeers()`) -
  `mvn test` passed cleanly on the first run, no bugs found. See [[0074-utp-transport]]'s own
  slice 4 implementation notes.
- **µTP (BEP 29) transport, slice 5 of 5: real LEDBAT (2026-09-14)** — a new, standalone
  `LedbatCongestionControl` (RFC 6817 section 3.3's control law verbatim - base-delay tracking
  over a 2-minute sliding window, 100ms target queuing delay, `cwnd += gain * off_target *
  bytes_newly_acked * MSS / cwnd`) replaces `UtpSocket`'s interim fixed 64KB send-window cap.
  Loss reaction piggybacks on the one signal this implementation has - an RTO firing - with a
  straightforward per-event halving, floored at one MSS; selective-ack-driven loss detection and
  any distinguished slow-start ramp stay deliberately deferred, matching the doc's own "not a
  hard requirement for parity" call on extras. Small correctness addition alongside the main
  work: `UtpSocket` now also honors the *peer's* advertised receive window (BEP 29's `wnd_size`,
  decoded since slice 1 but never consulted before now) as an additional cap alongside the local
  congestion window. **Confirmed with the user: `Settings.defaults()` now sets `utpEnabled=true`**
  for genuinely new installs, closing out this doc's own long-standing "the point at which
  utpEnabled becomes reasonable to default on" framing - a primitive `boolean` (unlike
  `lsdEnabled`'s boxed one) has no absent-vs-explicit-false distinction for Jackson to exploit at
  the settings.json boundary, so this had to be done at `defaults()` itself rather than via the
  usual compact-constructor normalization; the practical effect is still new-installs-only, since
  every existing install's already-persisted file reads back `false` either way. Test-verified
  (a new `LedbatCongestionControlTest` unit-tests the control law itself against synthetic delay
  samples/timestamps; a new `UtpSocketTest` case proves a transfer past the old fixed 64KB cap
  still completes correctly over a real loopback pair) - `mvn test` passed cleanly on the first
  run, no bugs found. See [[0074-utp-transport]]'s own slice 5 implementation notes. **This
  closes out `design_docs/0074`'s original 5-slice plan in full.**
- **Peers tab "Connection type" (TCP/µTP) column (2026-09-14)** — the follow-up [[0074-utp-transport]]
  left open, picked up immediately once µTP's own 5 slices landed (the user's own stated reason:
  makes manual verification of real µTP connections possible from the UI, not just logs/tests).
  See [[0066-peer-diagnostics]]'s own addendum: a third fact about a connection, orthogonal to
  source/direction, using the identical shape - a new `PeerTransportType` (`TCP`/`UTP`) enum,
  `PeerConnection.transportType()` derived from the concrete `PeerTransport` already held (no
  separately-stored field to keep in sync), flowing through `PeerSnapshot`/`PeerView`/the
  frontend `Peer` model the same way `source` already does. Rendered as a small "µ" badge next to
  the existing source badge, shown only for `UTP` - TCP (still the common case) stays unbadged,
  the same "hide the uninteresting/default case" convention `UNKNOWN` source already established,
  since the drawer's 430px width still has no room for a literal extra table column. Two existing
  `TorrentSessionTest` µTP cases extended to also assert the reported transport type matches which
  one actually got used - `mvn test` passed cleanly on the first run, no bugs found.
- **Post-ship bug fix: DHT receive loop could die silently (2026-09-15)** — found via real-world
  use (the new µ badge made it possible to confirm the stalled peers were plain TCP, not µTP,
  which was the key clue), not by `mvn test`: user-reported stalled/intermittent downloading,
  ~10 minutes to start, well below qBittorrent's speed on the same torrents - reproducing even
  with `Settings.utpEnabled` off. Root cause: `DhtNode.handlePacket()`'s long-standing "a single
  malformed packet must never kill the one receive-loop thread serving DHT for every torrent"
  invariant was broken by slice 3's own µTP-demuxing branch, which called
  `UtpAcceptor.handlePacket()` outside `handlePacket()`'s own try/catch - and `UtpAcceptor.
  handlePacket()` itself didn't actually back up its own "never throws" Javadoc claim beyond the
  initial packet decode. Since the demux check runs unconditionally (only *routing* an accepted
  connection is gated by `utpEnabled`), any µTP-shaped datagram landing on the shared DHT socket -
  ordinary internet background noise on an open UDP port, not necessarily an attack - had a real
  chance of silently killing DHT for the rest of the process, degrading swarm quality/speed for
  every torrent, matching every reported symptom. Fixed at both points (see
  [[0074-utp-transport]]'s own dated addendum) plus a new regression test reproducing the exact
  failure. User-confirmed after the fix: throughput now comparable to qBittorrent.
- **Peers tab row layout fix (2026-09-15)** — also found via the same real-use session: the new
  transport badge tipped an already-tight single-line peer row over the edge, and at the user's
  actual panel width, the row's own `overflow: hidden; text-overflow: ellipsis` truncation was
  clipping the choke/direction/source/transport badges (rendered last) before the address text
  even finished - sometimes the port too. See [[0066-peer-diagnostics]]'s own addendum: `.peer-row`
  moved from one line to two (address + badges spanning the full width on their own row, Done/
  Down/Up explicitly re-aligned under their header columns on the row below) rather than widening
  the side panel itself, which is a deliberate constraint driving the compact-badge design and
  whose effects on other tabs were never verified. Within that line, address text and badges now
  sit in separate flex regions (`justify-content: space-between`) so only the address truncates
  under pressure and the badges are always fully visible, pinned to the right edge per the user's
  own follow-up request.

- **Per-file download priorities / selective download (2026-09-19)** — picked after a review of
  missing-feature gaps (the Files tab previously had no way to skip files in a multi-file torrent).
  Each file is `SKIP`/`LOW`/`MEDIUM` (default)/`HIGH`; `SKIP` is a distinct concept from `LOW` (user's
  call - low still gets fetched eventually, skip may never start), chosen after adding via the Files
  tab, data already on disk for a newly skipped file is kept. Completion is now "every *wanted* piece
  verified" (`PieceManager.isWantedComplete()`), so a partial selection reaches `SEEDING`;
  `progress()`/`bytesRemaining()`/per-peer relevance are measured against the wanted set, and a piece's
  tier is the highest priority among the files it overlaps (a boundary piece shared with a skipped file
  is still downloaded). New `SEEDING` -> `DOWNLOADING` transition when a file is un-skipped on a
  completed torrent. Persisted in a new `.grimtorrenter-file-priorities` config-side marker (sparse
  `index=PRIORITY` lines), threaded into `create()`/`restoreAsync()` via new widest overloads rather than
  a setter so `wasCompleteOnRestore` sees the right wanted set. `PUT /api/torrents/{h}/files/priorities`
  takes the whole priority array and returns the updated file list; `GET .../files` gains `priority`.
  Files tab gets a native per-row priority select (skipped rows dimmed). Setting every file to `SKIP`
  is rejected (400). Test-verified (`mvn test` and the frontend build pass, 2026-09-19): `PieceManagerFilePrioritiesTest` (tiers,
  selection order, shared pieces, wanted-complete), new `TorrentSessionTest` cases (partial seed via
  restore, `SEEDING` <-> `DOWNLOADING` on un-skip/re-skip, validation), new `TorrentEngineTest` cases
  (marker sparse format, restart survival, tolerant/malformed/all-skipped marker read, validation),
  and new `TorrentResourceTest` cases (default `MEDIUM`, `PUT` round trip, 400s, 404). No frontend
  test for the Files tab select. Deferred: choosing files at add time (needs "add paused"), showing wanted-vs-total
  size in the list/header. ([[0075-file-priorities]])

- **Peer `activity` field (2026-09-19)** — groundwork for a compact Peers-tab redesign (one line
  per peer, a single health marker in place of the four choke/interest icons, active peers sorted
  first, per-peer detail moved into the tracker/peer-source dialog); the field has value to any
  client regardless of the UI chosen. `PeerView.activity` is `ACTIVE` (a block moved either way
  within the last 10s), `WAITING` (nothing moving, but we're interested in them) or `IDLE`,
  derived by the backend from a new last-transfer timestamp on `PeerConnection` so a client never
  has to recompute it. New `PeerConnectionTest` case covers IDLE -> WAITING -> ACTIVE -> back to
  WAITING past the window. Test-verified (`mvn test` passes, 2026-09-19). ([[0076-peer-activity]])
- **Peers tab redesign: one line per peer (2026-09-19)** — built on the `activity` field above.
  Each row is now `[activity marker] address [in/source/µ badges] [↓/↑ speeds while moving]` in a fixed-column grid (badges and speeds align on every row; both speeds stack inside their column rather than widening it);
  the header row, Done column and four choke/interest icons are gone. Rows sort active-first, then
  by lifetime bytes moved. The tracker/peer-source dialog gained a per-peer table (status,
  address, done, relevance, downloaded/uploaded totals, source, connection type) carrying the
  detail the row no longer shows; choke/interest wording lives in the marker's tooltip
  (`shared/peer-activity.ts`). Confirmed in the browser by the user (including the fixed-column
  layout fix after the first look). ([[0066-peer-diagnostics]]'s own 2026-09-19 addendum)

- **Labels (2026-09-19)** — picked from a missing-feature review. A managed, engine-wide list of
  labels, each with an immutable UUID `id` and a mutable display `name` (the user's own design: a
  torrent stores ids, so a rename touches no torrent); torrents carry any number of them. New
  engine `label` package (`Label`, `LabelRegistry` - one plain-text `.grimtorrenter-labels` file,
  atomic writes, tolerant load, names 1-32 chars/no control characters/case-insensitively unique,
  caps of 200 labels and 20 per torrent), a per-torrent `.grimtorrenter-label-ids` marker, and
  `TorrentEngine.setTorrentLabels()`/`deleteLabel()` (delete cascades to every loaded torrent;
  dead ids in unloaded markers are dropped on read). REST: `GET/POST /api/labels`, `PUT/DELETE
  /api/labels/{id}` (400 invalid, 409 duplicate, 404 unknown), `PUT /api/torrents/{h}/labels`,
  `TorrentView.labelIds`; the label list rides the 2s snapshot tick as a `"labels"` WebSocket
  message so a second browser sees changes. Frontend: a sidebar "Labels" group (filter with
  counts, manage button), a manage dialog (create/rename/delete, inline delete confirm), a row
  context-menu "Labels…" dialog (checkboxes plus create-and-tick), up to two label chips (+N) after
  the name in the row (also while the details panel is docked), and search matching label names.
  Assigning at add time / from the watch folder, colors, per-label behavior and bulk assignment are
  deferred. Follow-up after first use (2026-09-19): an active-filters chips strip (status + labels,
  each removable, plus Clear) and multi-label filtering (click toggles; Any/All match switch appears
  with two or more selected), then moved inline onto the toolbar row so selecting a filter never
  pushes the list down. Test-verified (`mvn test`, the frontend build) and confirmed in the browser
  by the user, including the docked-panel chips and the spacing fix. ([[0077-labels]])

- **IP blocklist (2026-09-20)** — first of two slices picked from the missing-feature review (proxy
  support is the second, still to design; established clients - libtorrent/qBittorrent/Transmission -
  were surveyed for that one first). New engine `blocklist` package: `IpRangeSet` (sorted, merged
  IPv4 ranges in two `long[]`, binary search, lock-free volatile swap on reload), `BlocklistParser`
  (auto-detects PeerGuardian .p2p, eMule .dat, plain ranges, CIDR and single IPs, transparent gzip,
  comments/garbage lines skipped and counted; refuses a list past 1,000,000 entries or 64 MB
  decompressed rather than truncating), and `Blocklist` (one source field - a file path or an
  `http(s)://` URL, weekly refresh by default, download capped at 32 MB with connect/header/
  transfer deadlines, last good download cached so a restart or being offline stays protected, a
  failed refresh keeps the previous list, retries gated 15 min). Enforced at every entry point:
  `TorrentSession.recordKnownPeers()` (tracker/DHT/PEX/LSD), `fillConnections()`, both inbound
  accept methods, `PeerServer` (before a byte is read, so no MSE cost), and magnet metadata
  candidate rounds; on a reload every session drops now-blocked known addresses and closes live
  connections to them. New live `Settings` fields `blocklistEnabled`/`blocklistSource`/
  `blocklistRefreshHours` (boxed so an absent field takes the default while an explicit 0 means
  "never refresh"), `GET /api/blocklist` + `POST /api/blocklist/reload`, events
  `BLOCKLIST_UPDATED`/`BLOCKLIST_FAILED`, and a new Settings "Blocklist" group (toggle, source,
  refresh, live status and a Reload button). A range-set bug (addresses from 128.0.0.0 up sorted
  before lower ones because of the sign bit) was caught in review and has a regression test.
  Test-verified (`mvn test` and the frontend build pass, 2026-09-20) and the Settings group and
  the Events entries confirmed in the browser by the user. Deferred: filtering DHT nodes, IPv6,
  per-range hit stats. (Fetching the list through a proxy is now done - see the proxy entry below.)
  ([[0078-ip-blocklist]])

- **SOCKS5 proxy (2026-09-20)** — second slice of the proxy/blocklist item; established clients
  (libtorrent/qBittorrent/Transmission) were surveyed first, which turned up one change to the
  original plan: most public torrents announce mainly to UDP trackers, so a TCP-only proxy would
  leave them with almost no peers - UDP trackers therefore go through SOCKS5 UDP ASSOCIATE. New
  engine `proxy` package: `Socks5` (a hand-written client - CONNECT, username/password auth, UDP
  relay, and a `test()` for the settings page; hostnames always go to the proxy unresolved, no
  local DNS leak, and it never falls back to a direct connection), `MiniHttp` (HTTP/1.0 GET over the
  tunnel with TLS + hostname verification, bounded body/redirects, an overall deadline - needed
  because the JDK's HTTP client can't use SOCKS), and `ProxyConfig` (live host/port/username from
  `Settings`; the **password is not a settings field** - its own owner-only file, write-only over the
  API, never echoed). Routed through: outbound peer connections (`PeerConnection.connect`, incl. the
  MSE retry and magnet metadata fetches), `HttpTrackerClient`, `UdpTrackerClient` (refactored onto a
  small datagram-transport interface), and the blocklist download. **"Block anything that can't use
  the proxy" defaults on** (confirmed with the user): with a proxy active it keeps DHT, µTP, LSD and
  the inbound peer server from starting at all - restart-required, so `GET /api/proxy` reports
  `restartRequired` and the UI says plainly that until a restart those still use the real address;
  the Services page shows them disabled with the reason. New settings `proxyEnabled`/`proxyHost`/
  `proxyPort`/`proxyUsername`/`proxyBlockUnsupported` (boxed so an absent field defaults to
  blocking), `GET /api/proxy`, `PUT/DELETE /api/proxy/password`, `POST /api/proxy/test`, and a
  Settings "Proxy" group (with a separate immediate password save and a Test button). Test-verified
  (`mvn test` and the frontend build pass, 2026-09-20; the tests caught one real bug - the SOCKS5
  request buffer was a byte too long, so every proxied connection would have started with a stray
  zero byte - fixed): a real fake SOCKS5 proxy (`FakeSocks5Proxy`, TCP + UDP relay + auth)
  drives `Socks5Test`/`MiniHttpTest`, proxied announces for both tracker clients, proxied peer
  connections (and that a dead proxy never falls back to direct), engine flags/status, and the REST
  resource. Not yet tried against a real proxy or in the browser. Deferred: SOCKS4/HTTP proxies,
  DHT/µTP over the relay, applying the block switch without a restart. ([[0079-socks5-proxy]])

- **Fixes found in real use while building the above (2026-09-19/20)**, each documented where it
  belongs: the row's modal dialogs (Seeding limits, Torrent limits, and the new Labels dialog) were
  mounted in the actions cell, which the docked details panel hides with `display: none`, so they
  silently did nothing while the panel was open - moved to the always-visible first cell
  ([[0054-seeding-limits]]/[[0072-per-torrent-limits]] addenda); `TorrentList.selectedInfoHash` threw
  when the page was loaded or refreshed directly on `/torrents/:infoHash` (the child route's
  `snapshot` isn't populated yet) ([[0043-app-shell-and-filtering]]'s addendum); the search field was
  declared 210px wide but painted ~25px wider, spilling over the filter chips placed next to it
  ([[0077-labels]]); and a range-set sign-bit ordering bug (blocklist) and a SOCKS5 request buffer
  one byte too long (proxy) were both caught by their own tests before shipping.

- **Failed first announce now retries by itself; error text tamed (2026-09-20)** — found by the user
  while trying the proxy: bad proxy credentials plus a restart put every torrent in `ERROR` (DHT is off
  under the proxy's block switch, so there was no fallback), and switching the proxy off again did
  nothing - `ERROR` from a failed first announce was terminal, even for a fully downloaded seeder.
  The session now retries that specific failure in the background (30s doubling to 15 min, live
  settings re-read each time, cancelled by pause/remove, one thread per session) and clears the stale
  `lastError` on recovery; `HttpTrackerClient` error messages no longer include the info-hash query;
  the row's error text now wraps, is capped at two lines and carries the full text in its tooltip.
  Changing the proxy host/port/username/enabled flag (via settings) or its password wakes the retry
  immediately instead of waiting out the backoff (`retryStartNow()`/`retryFailedStarts()`). New
  `TorrentSessionTest` cases cover recovery, the immediate wake-up and cancel-on-pause. Test-verified
  (the unit tests pass, 2026-10-01); not yet seen in the browser. ([[0036-dht-backstop-for-tracker-bearing-torrents]]'s 2026-09-20 addendum)

- **Cross-peer request coordination, adaptive request pipeline, endgame mode (2026-09-21)** — from a
  real report: a magnet with dozens of seeders downloaded from one peer at ~18 kB/s while qBittorrent
  pulled ~3 MB/s. Three causes in the request path: every peer was asked for the same blocks, the
  per-peer pipeline was fixed at 5 blocks, and pending requests were never forgotten on choke. Fixed
  with a per-session `InFlightBlocks` claim map (a block is requested from one peer at a time, a claim
  older than 30 s can be taken over by another peer), a pipeline depth that scales with the peer's
  measured rate (5 to 128 blocks), clearing `pendingRequests` on Choke, and an endgame mode that
  duplicates the last blocks across up to 3 peers and cancels on arrival. Engine-internal, no
  frontend change. **Confirmed by the user in real use (2026-10-01)**: torrents with active peers
  download at speeds comparable to qBittorrent. ([[0080-cross-peer-request-coordination]])

- **A failed tracker announce no longer aborts a magnet fetch (2026-09-21)** — from a real report: a
  magnet whose trackers all failed DNS resolution once (a transient `EAI_AGAIN` resolver blip inside
  the container) was abandoned immediately with "Could not announce to any tracker", while
  qBittorrent added the same magnet fine. `fetchMagnetMetadataViaTrackerThenAdd()` now treats a
  failed announce like an empty round: it falls back to a DHT lookup when DHT is running, otherwise
  waits `EMPTY_ROUND_RETRY_DELAY` and re-announces, all within the existing
  `magnetFetchTimeBudgetSeconds` deadline. It only gives up at the deadline.
  ([[0028-magnet-links-and-dht]]'s 2026-09-21 addendum)

- **Tracker events: time-window debounce, one event pair per tracker URL (2026-09-21)** — a
  long-running instance's feed had filled with `TRACKER_UNREACHABLE`/`TRACKER_RECOVERED` pairs: the
  debounce counted announce cycles, so a flapping tracker produced a pair every third cycle, and
  events were per torrent x tracker, so N torrents on one flaky tracker logged N pairs.
  `TrackedTrackerClient` now requires announces to have failed continuously for 30 minutes (still at
  least 2 failures) before reporting unreachable, and to have succeeded continuously for 30 minutes
  before reporting recovered - this replaces the original "asymmetric on purpose" immediate recovery.
  A new engine-wide `TrackerReachability` collapses reports across torrents, so both events are now
  engine-wide (null `infoHash`/`torrentName`, tracker URL in the message). Accepted trade-offs: the
  events no longer say which torrents were affected, and the in-memory state resets on restart.
  `TrackedTrackerClientTest` rewritten with an injected clock, new `TrackerReachabilityTest`, and the
  `TorrentEngineTest` adapter case updated. ([[0055-library-events]]'s 2026-09-21 revision)

- **Magnet failure toast restored (2026-09-21)** — [[0070-pending-magnet-as-first-class-torrent]]
  removed the frontend's `pendingInfoHashEffect`, so a failed metadata fetch silently dropped the row
  and left only the Events-page entry. `TorrentList` now toasts every live `MAGNET_ADD_FAILED`
  event's message, with a timestamp cursor so old failures aren't replayed when the component is
  re-created. Toasts only show while the torrent list is mounted.
  ([[0060-magnet-add-failure-feedback]]'s 2026-09-21 addendum)

- **Details-panel pending state, shared action service, WebSocket subprotocol fix (2026-10-01)** —
  three fixes from one session. (1) With the details panel open only one torrent could be
  paused/resumed at a time: the panel kept a single pending flag while its component instance is
  reused across torrents. Pending state now lives in a root `TorrentActionsService`, keyed by info
  hash, read by the row, the panel and Pause all/Resume all alike, so each shows an action the
  other started ([[0033-per-entry-action-feedback]]'s addenda). (2) Live updates stalled in the
  Angular dev server with the socket opening and closing every few seconds: a browser holding a
  token from an earlier login kept offering `["bearer", <token>]`, and the server selected no
  subprotocol, which makes a browser drop the connection. The server now selects `bearer`
  (`quarkus.websockets-next.server.supported-subprotocols`, confirmed with a `curl` handshake),
  and the frontend no longer offers the token while auth is off ([[0061-authentication]]'s
  correction). This also fixes live updates for every logged-in browser with auth on, which had
  never been checked in a browser. (3) A dev-mode live reload took ~10s and
  briefly returned 503s because shutdown waited on each torrent's `STOPPED` announce in turn - the
  same wait that made a pause slow. `stop()` now sends that announce in the background, `start()`
  waits for a pending one so the tracker sees them in order, and shutdown gives all of them one
  shared 3 s window ([[0081-background-stopped-announce]]). Verification: (1) seen working by the
  user; (2) confirmed at the handshake level only; (3) confirmed by the user in dev (pause is instant, a
  restart no longer stalls); and the build and full unit-test run pass (2026-10-01),
  including its two new and two updated `TorrentSessionTest` cases.

- **Force recheck and force reannounce (2026-10-01)** — picked from the missing-feature review.
  Recheck stops the torrent's networking, forgets what it believed complete, re-verifies every
  piece through the same pass (and the same engine-wide limiter) a restart uses, then goes back to
  running unless it was paused. It reuses the `VERIFYING` state, so no client needs a new concept.
  Reannounce runs one ordinary tracker announce plus a DHT lookup now, in the background, for a
  downloading or seeding torrent. `POST /api/torrents/{h}/recheck` returns the torrent itself;
  `POST .../reannounce` returns once the announce has started. Both are context-menu items on the
  row and in the details panel. Known limits (pausing mid-recheck through the API, a deleted file
  ending in `ERROR`) are listed in the doc. Test-verified (the build and all unit tests pass, 2026-10-02) and
  both actions confirmed in the browser by the user.
  ([[0082-force-recheck-and-reannounce]])

- **Multi-select on the torrent list (2026-10-02)** — picked from `TODO.md`; the part of the style
  guide's list spec the restyle pass had left out. A checkbox column, Ctrl/Cmd-click and
  Shift-click build a selection set; while anything is selected a selection bar replaces the
  toolbar in place with Pause, Resume, Remove… and Clear. Bulk actions loop the per-torrent
  endpoints through `TorrentActionsService`, so each row shows its own pending state. Bulk remove
  uses the guide's single dialog with an "Also delete N of data" checkbox. Esc clears the filter,
  then closes the panel, then clears the selection. Frontend only. Confirmed deviations from the
  guide: the selection is separate from the details panel (a plain click still opens the panel, no
  aggregate panel for 2+), no bulk Label button at first, and only Esc of the keyboard shortcuts.
  Confirmed in the browser by the user (2026-10-02). A bulk Label action was added afterwards the
  same day: a `Label` button in the selection bar opening a dialog with three-state checkboxes
  (all / some / none of the selection have the label) to add or remove labels across the
  selection, through the existing per-torrent endpoint - also confirmed in the browser by the user. Then a
  selection summary panel (combined size, progress, rates, ratio, peers, count by state and the
  selected torrents), opened from a `Details` toggle in the selection bar rather than
  automatically - also confirmed in the browser by the user. Last, the remaining list shortcuts:
  Space (tick/untick the current row), Enter (pause/resume), Delete (remove dialog), Up/Down (move row focus, the open panel follows),
  `/` (focus the filter) and `I` (details), acting on the ticked rows or else the current row -
  confirmed in the browser by the user.
  ([[0083-multi-select]])

- **Client identification from one source (2026-10-02)** — first step of preparing the app for
  outside testers. A new engine `ClientIdentity` takes the version from the Maven build (resource
  filtering) and everything else derives from it: the peer id prefix (`-GT0100-` then, `-GM` since 2026-10-10), the User-Agent
  for trackers, proxied fetches and the blocklist, and a new `v` field in the BEP 10 extended
  handshake so other clients can name this one. `GET /api/system/version` reports the build and
  the UI footer shows it. The client code was checked on 2026-10-10: `GT` turned out to be the
  default of the Go library `anacrolix/torrent`, so it is now `GM`, from 0.9.1 on; the build and
  all unit tests pass (2026-10-13). Test-verified (the build and all unit tests pass, 2026-10-02);
  the footer version confirmed in the browser by the user on the published 0.9.0 image (2026-10-10). ([[0084-client-identification]])

- **Container fixes for outside testers (2026-10-02)** — three things a first run would trip on.
  The built image listened on 7881 (a dev-network workaround in `application.properties`) while
  the Dockerfile and compose file used 6881; the override is now dev-mode only. `docker-compose.yml`
  no longer holds one machine's paths: everything is a variable with a default, documented in
  `.env.example`, with personal values in a git-ignored `.env`. And the container no longer runs
  as root: a `PUID`/`PGID` entrypoint (default 1000:1000, `0:0` for the old behaviour) drops
  privileges, takes ownership of the config directory only, and warns if downloads or watch
  aren't writable instead of re-owning them. Run for real on the published 0.9.0 image
  (2026-10-10): health `OK`, running as uid 1000, downloads and config writable, incoming
  connections arriving on the mapped port. Not tried: the warning for an unwritable folder, and
  `PUID=0`/`PGID=0`.
  ([[0085-container-user-and-portable-compose]])

- **Health page and container health check (2026-10-02)** — the Services page grows into a
  Health page so setup problems show in the UI instead of only in container logs. One grouped
  report (`GET /api/system/health`) from a new app-layer `HealthService`: the three network
  services as before; storage (downloads/config/watch writable, low free space); connectivity
  (whether any incoming connection has been received, whether the proxy answers); protection
  (blocklist state, password on or off - off is information, not a warning, the user's call); and
  the build (version, uptime, the uid/gid it runs as). The backend writes each row's message; the
  frontend only maps names to labels. The sidebar badge counts failed checks across all groups,
  and a storage failure also records a new `STORAGE_UNWRITABLE` event. The proxy test runs in the
  background and is cached, so the report never waits on the network. `GET /api/system/healthz`
  (no login needed, UP/DOWN only) backs a Dockerfile `HEALTHCHECK`, down only when config or
  downloads is unusable. Test-verified (the build and all unit tests pass, 2026-10-02); the page
  confirmed in the browser by the user; an actually unwritable folder and the Docker image not yet
  tried. ([[0086-health-page-and-healthcheck]])

- **README for testers (2026-10-02)** — replaces the one-line placeholder: what the app does,
  a compose quick start with the `.env` settings, first-start steps (Health page, port forwarding,
  password), folder permissions, the keyboard shortcuts, known limitations, how to report a
  problem, upgrading and a short development section. A draft: the licence section says none has
  been chosen yet, and the commands in it have not been run as written.

- **Licence: AGPL-3.0 (2026-10-02)** — chosen by the user from AGPL-3.0, GPL-3.0, Apache-2.0 and
  MIT, for a self-hosted web app whose modified versions, when run for others, should stay open.
  Version 3 only, not "or any later version". Added: `LICENSE` (the official text, taken from the
  SPDX licence list), licence metadata in the parent `pom.xml` and `frontend/package.json`, the
  README's licence section, and a *Source* link in the UI footer so a network user can get the
  code (the licence's section 13). No per-file headers. The footer link confirmed in the browser by the user on the published
  0.9.0 image (2026-10-10): it opens the repository.

- **Incoming connections: three numbers and debug logging (2026-10-03)** — with the port
  forwarded, the Health row read tens of thousands "since start" while about nine inbound peers
  were connected. The row now says how many are connected now, how many were received and how
  many a torrent accepted; the backend still writes the message, so the frontend is unchanged.
  `PeerServer` and `TorrentSession` log each refused inbound connection and why at DEBUG (off by
  default; two commented lines in `application.properties`). Not yet built or run. Open: why
  roughly four inbound connections a second arrive and so few stay - needs that log from the
  container. ([[0086-health-page-and-healthcheck]]'s 2026-10-03 addendum)

- **Published image on ghcr.io (2026-10-10)** — so another machine can pull the app instead of
  cloning and building it. `docker-compose.yml` now names
  `ghcr.io/raistlen-grim/grim-torrenter:${GRIMTORRENTER_TAG:-latest}` and no longer builds;
  building from source is a second file, `docker-compose.build.yml` (or `COMPOSE_FILE` in
  `.env`). The README's quick start, upgrade and development sections follow. Publishing is by
  hand for now, one architecture. `0.9.0` and `latest` are pushed (linux/amd64) and the package
  is public; an anonymous request to the registry returns both. The README's quick start now
  shows a `docker run` example and a compose example inline, with a table of what to change
  and why, rather than fetching a file. Not yet pulled and started on a second machine. ([[0087-published-image-on-ghcr]])

- **VPN wording (2026-10-10)** — the Health page's "no incoming connections" hint now names a
  VPN that doesn't forward ports alongside an unforwarded port, and the README says the same in
  its first-start steps and known limitations. Wording only; not yet built or seen.

- **Missing files are reported, not downloaded again (2026-10-10)** — found on the first
  published build: two torrents whose data had been deleted from the command line came back
  after a restart and quietly started downloading again, because the config folder is the
  record of which torrents exist. A torrent restored with files it wants gone from disk now
  comes back in `ERROR` saying so (`TorrentView.missingFiles`), with nothing recreated or
  downloaded; *Force recheck* is the go-ahead to download again, Resume is deliberately not. A
  recheck that finds a file deleted ends in the same state instead of a raw I/O error. Skipped
  files don't count. Backend only; the UI shows it through the existing error text.
  Test-verified (the build and all unit tests pass, 2026-10-13) and deployed as 0.9.2. Seen
  working there for the recheck path (2026-10-13): a torrent whose folder was deleted, then
  rechecked, went to `ERROR` with the message and `missingFiles` true, an `ERROR` event was
  recorded, and nothing was recreated on disk (checked by the user). The check at startup was then
  confirmed by restarting the container: the same torrent came back in `ERROR` with the flag
  set and no folder recreated (checked by the user). A second recheck then cleared the state and
  left the torrent paused at 0 pieces, as it had been paused before, with its folder recreated;
  resuming it then downloaded normally (both checked by the user). ([[0088-missing-files-are-reported]])

- **Behind a VPN on the Docker host: tracker error reasons, a Health trackers check, README
  (2026-10-15)** — found by testing with NordVPN connected on the server: the container on
  Docker's bridge network could reach nothing, yet Health read `OK` and tracker errors said only
  "failed". Host networking fixed the deployment (the Ubuntu ISO then reached 24 peers, all
  outbound). In the app: tracker errors now say why (timed out, connection reset, could not
  resolve, TLS failed...); Health's connectivity group gains a `trackers` row that warns when
  every one of two or more trackers in use is failing; the incoming row no longer promises that
  downloads still work; and the README has a "Running behind a VPN" section with the
  host-networking fix. Test-verified (the build and all unit tests pass, 2026-10-16); not yet
  deployed. The same run turned up a flaky `PeerServerTest` (the plaintext handshake written in
  pieces could hit the socket the server had already closed); the test now writes it in one
  piece and accepts a reset as a rejection. ([[0089-tracker-error-reasons-and-connectivity-check]])

**Not yet built** (the rest of Phase 3):

- Multiple/day-of-week-specific rate-limit schedule rules — the one remaining natural addition
  to the rate-limiting settings group ([[0045-settings-page]], [[0046-rate-limit-schedule]]).
  **Deliberately pushed to the back of the backlog** (2026-08-25 user decision) — a narrow edge
  case the existing single daily window already mostly covers, lower priority than seeding
  limits/per-torrent limits (both now built), which reflected more common real-world needs.
  Per-torrent rate limit overrides, originally bundled with this item, are now built - see
  [[0072-per-torrent-limits]] below.
- The "multi-torrent global bandwidth budget" item from [[0009-phased-scope]]'s original list
  is now considered **retired as its own item** — it predates [[0042-rate-limiting]] (the global
  cap) and [[0072-per-torrent-limits]] (per-torrent overrides, including the "fair allocation
  when the global cap is saturated" case this item's more specific reading would have meant),
  both of which already deliver what it was asking for.

### Engine stability/scale

A resource-usage audit (prompted by wanting the engine solid and stable under many
simultaneous torrents, since it's built to eventually stand as its own product) found the
concurrency model itself sound — virtual-thread-per-connection matches
[[0007-concurrency-model]], per-torrent connection caps and socket timeouts already exist,
cleanup on error is solid — but no bound at all on total open file descriptors: every
torrent's files were opened once and held open for its whole lifetime, even while paused.

- **Fixed**: a shared, bounded, LRU `FileHandlePool` — every read/write now borrows a
  channel from an engine-wide cache (configurable size, default 256) instead of holding one
  open forever. Bounds total fd usage regardless of torrent count or paused/running state,
  and structurally can't reintroduce [[0030-pause-resume-storage-lifecycle]]'s old
  ClosedChannelException bug, since every access is now a transparent reopen-on-demand
  rather than a one-way close ([[0047-bounded-file-handle-pool]]).
- **Fixed**: piece verification (a full-piece read plus a SHA-1 hash, both on restart
  re-verify and on normal completion) now goes through a shared, engine-wide `Semaphore` —
  bounds how many pieces can be mid-verification at once regardless of how many torrents are
  restoring or completing pieces simultaneously, instead of every restoring torrent's own
  unthrottled virtual thread piling on all at once. Defaults to the available processor
  count (configurable) since hashing is CPU-bound and parallelizing past that buys nothing
  but more buffers in memory ([[0048-piece-verification-throttling]]).
- **Fixed**: `ManyTorrentsRestoreLoadTest` restores 40 real torrents concurrently against a
  deliberately undersized shared pool (5 file slots) and verification limiter (4 permits),
  proving both hold their bounds and every torrent still verifies correctly under real,
  adversarial concurrent load — not just the individual scenarios each mechanism's own unit
  tests construct ([[0049-many-torrents-load-test]]).
- **Fixed**: `PieceManager`'s bookkeeping methods now use a `ReentrantLock` instead of
  `synchronized` - not a fix for a live bug (the audit found none: nothing blocking ever ran
  while the monitor was held), but it closed the doc/reality gap against
  [[0007-concurrency-model]]'s "avoid `synchronized` in the hot path" guidance outright,
  rather than leaving an explained exception to it. Reentrancy (`selectNextPiece()` calling
  back into `stateOf()`) is preserved - `ReentrantLock` supports it the same way
  `synchronized` did ([[0050-piece-manager-reentrant-lock]]).
- All four findings from the original stability/scale audit - unbounded file descriptors,
  unbounded verification bursts, no load test to prove either, and this `synchronized` usage
  - are now fully addressed. Remaining engine-level work is [[0009-phased-scope]]'s ordinary
  Phase 3 backlog below, not a stability gap.
- **Stability promoted to a standing consideration for every future decision**, not just a
  one-time audit - every new/revised `design_docs/` entry should now say something about
  resource/failure behavior, even briefly ([[0051-stability-as-a-standing-consideration]]).
  Also recorded in `CLAUDE.md`. See `STABILITY.md` for the full narrative this grew out of.
- **Fixed a real flake in `ManyTorrentsRestoreLoadTest`** ([[0049-many-torrents-load-test]]),
  found while working on seeding limits and confirmed to fail consistently right after
  `mvn clean`: its 40 `restoreAsync()` calls ran sequentially on the main thread, and with only
  4 tiny pieces per torrent, verification could finish and release its semaphore permit before
  the next torrent's call even started - so peak observed concurrency never rose above 1, not
  because nothing was bounding it, but because nothing had asked for more than one permit at a
  time. Fixed by launching all 40 `restoreAsync()` calls from their own threads behind a shared
  start gate, so they genuinely race for the shared pool/semaphore at once
  ([[0054-seeding-limits]]).
- **Fixed a second, different flake in the same test's `PeakTrackingSemaphore`** (2026-08-30,
  found as a spurious failure during unrelated magnet-fetch work) - its peak-tracking
  increment lived inside an `AtomicInteger.updateAndGet()` lambda, which can be re-invoked
  under real CAS contention; a side-effecting increment there could fire more than once per
  actual `acquire()`, inflating the observed peak above what the real `Semaphore` ever
  permitted. The bound itself was never actually violated - only miscounted. Fixed by
  incrementing once outside the lambda ([[0049-many-torrents-load-test]]'s own addendum).
- **Fixed a real, if narrow, duplicate-connection-attempt race in `TorrentSession`'s connection
  refill (2026-09-10)**, found by `TorrentSessionTest.neverDuplicatesOrExceedsMaxConnectionsEvenUnderABurstOfFailures`
  failing intermittently in a real `mvn test` run - unrelated to the same day's LSD work, a
  latent bug in the original 2026-09-06 `inFlightAddresses` fix. `attemptConnect()`'s failure
  path wrote to `failedAddresses` then released the `inFlightAddresses` claim as two separate,
  non-atomically-observed writes; a concurrent `fillConnections()` call could read the first as
  stale ("not failed yet") and the second as current ("no longer in flight"), re-claiming and
  re-attempting an address already known dead. Fixed by no longer releasing the
  `inFlightAddresses` claim on failure at all - `failedAddresses` already excludes it from every
  future candidate snapshot permanently, so there was never a correctness need to free that slot
  too. See [[0017-torrent-session]]'s own third dated correction.
- **Fixed dead connections piling up in a session's connection set (2026-10-03)**, found on the
  real container: a seeding torrent showed 80 connected peers against a cap of 30, nearly all of
  them never having sent anything. A peer that closed straight after its handshake was reported
  as disconnected before the session had registered it, then registered anyway and never
  removed. Real sockets stayed within the cap; the count, the Peers tab and memory did not.
  `TorrentSession.adopt()` now drops a connection that is already closed. Test-verified (the
  build and all unit tests pass, 2026-10-03); on the container, two hours of seeding left 2, 5 and 5 peers
  listed with no dead entries, where the old build gained several an hour. See [[0017-torrent-session]]'s fourth dated correction.
- **Inbound peers were being refused by a session's own outbound dials (2026-10-05)** — found
  from the new inbound debug log on the real container: about 1,500 inbound connections, 3 kept,
  286 refused as "at the connection limit of 30" while the torrents held 1-11 peers. Outbound
  attempts held connection slots while dialling, mostly to dead addresses. Slots now count
  established connections only; attempts have their own bound of 16. Connections to our own
  address are also dropped at both ends. Test-verified (the build and all unit tests pass,
  2026-10-05, after giving `TorrentSessionTest`'s sessions a peer id distinct from their fake
  peers'); on the container, 2,033 of 2,410 inbound connections were accepted in the first ten
  minutes, against 3 of about 1,500 before. Open: only 24 were connected at that moment, so
  accepted peers leave within seconds - not yet known why. See
  [[0017-torrent-session]]'s 2026-10-05 revision.
- **Protocol encryption never worked with other clients; fixed (2026-10-05)** — the
  Diffie-Hellman prime was RFC 2409 Oakley Group 1's, not MSE's own, which differs in its last
  68 bits. Self-consistent, so every unit test and GrimTorrenter-to-GrimTorrenter connection
  worked, while every encrypted handshake with a real peer failed (415 inbound failures in a
  ten-minute container log; outbound attempts always fell back to plaintext). Constant corrected
  against libtorrent's source and its tail pinned in `DiffieHellmanTest`. Test-verified (the
  build and all unit tests pass, 2026-10-06); on the container an independent initiator using the
  correct prime completes the encrypted handshake and gets a BitTorrent handshake back, where it
  failed against the previous build, and the container log shows 181 inbound encrypted handshakes
  from real peers reaching a torrent (against 4, all self-connections, before). ([[0052-message-stream-encryption]]'s 2026-10-05 correction)
- **Two small inbound fixes from the same log (2026-10-06)** — `PeerServer` told plaintext from
  encrypted by the first byte alone, so the one encrypted handshake in 256 whose random key
  starts with 19 was read as plaintext and failed; it now compares all 20 bytes of the plaintext
  prefix. And `PeerWireCodec`'s "unexpected protocol name" error put the peer's raw bytes into
  the log; it now reports them as hex. Test-verified (the build and all unit tests pass,
  2026-10-06); on the container an encrypted handshake whose key starts with byte 19 now
  completes.
- **Trackers asked for 200 peers, not 50 (2026-10-06)** — two new torrents with about 2,300
  seeders each sat at 1 and 9 connected peers. Probing one swarm directly showed why: 12 of 691
  tracker-supplied addresses completed a TCP handshake (under 2%; the rest are behind NAT), so 50
  per tracker left two to four usable peers and the list then ran dry. `NUM_WANT` is now 200,
  which the same trackers return when asked. Protocol encryption was suspected first and ruled
  out. Run locally in dev mode only (1 peer each before, 7 and 10 after); not yet deployed. The
  bigger cause that day was the network, not the app: the container's host was connected to a
  VPN, so no incoming connection could reach the forwarded port. With the VPN off, incoming
  connections resumed within a minute and both torrents reached 26-29 peers and several MB/s.
  The minute-long "stalls" seen meanwhile were gaps with no connected peer unchoking us (a
  thread dump during one showed every peer read loop idle, nothing blocked), not a request-path
  fault.
  ([[0017-torrent-session]]'s 2026-10-06 revision)
- **Usable without incoming connections: faster dialling, failed addresses retried
  (2026-10-06)** — follows from the VPN finding above; a VPN with no port forwarding leaves a
  client outbound-only for good. A downloading session now runs up to 64 connection attempts at
  once (16 before, and 16 still while seeding) and starts four per free slot, so it gets through
  about 320 addresses a minute instead of 80. A failed address is no longer excluded for the
  whole session: it is retried after 5 minutes, doubling to 2 hours, after any untried
  candidates (new `FailedAddresses`, with its own unit tests). The duplicate-attempt race the
  old permanent exclusion guarded against is closed by recording an attempt's outcome before
  releasing its claim and re-checking after winning one. No engine-wide bound on attempts -
  stated in the doc. Test-verified (the build and all unit tests pass, 2026-10-10); not yet run
  on the container. ([[0017-torrent-session]]'s second
  2026-10-06 revision)

## Known gaps / TODO

- ~~**Upload latency (a `.torrent` file's initial synchronous tracker announce) has no deeper
  fix, only better feedback and crash-safety.**~~ **Fixed 2026-10-17 by [[0098-background-start-and-starting-state]].** `TorrentSession.start()`'s initial tracker
  announce is still fully synchronous within the add request; 0029's optimistic "Processing"
  row covers the *feedback* gap, [[0069-persist-before-starting]] covers the *crash-safety* gap
  (a failure after this point now leaves a recoverable, `restore()`-visible record), but neither
  touches the underlying latency itself. Revisit if it proves to matter in practice — would mean
  loosening `start()`'s synchronous contract, a bigger change than it looks given how much else
  assumes it. (Magnet adds don't share this gap the same way any more — [[0070-pending-magnet-as-first-class-torrent]]
  made a magnet's own slow metadata-fetch a first-class, durable, immediately-visible state.)
- ~~**A per-row pending action (Pause/Resume/Remove) clears its spinner on
  response, but the row's displayed state still only catches up on the
  next ~2s WebSocket snapshot**~~ **Fixed 2026-10-17 by [[0097-pause-resume-return-the-torrent]].** — a brief window where the row looks
  normal again but hasn't visually caught up yet. Flagged by the user as
  worth revisiting with an optimistic local update if it feels
  unresponsive in practice; see [[0033-per-entry-action-feedback]]'s
  Future work section.

## Suggested next steps, in rough priority order

Phase 2 is fully complete; Phase 3 has Peer Exchange, rate limiting (with a daily off-hours
schedule and a burst allowance), a real settings page, and MSE done — every item from the
original Phase 3 list is now built; the engine stability/scale audit is fully closed out;
seeding limits, library events, the watch folder, service status, the row-selected highlight,
magnet-add reliability/feedback, periodic DHT re-query for trackerless torrents, DHT
routing-table health, DHT routing-table persistence across restarts, the DHT healthy-vs-sparse
`DEGRADED` service state, the `@primeng/themes` → `@primeuix/themes` migration, the
peer/seed-count investigation (DHT as a concurrent source, BEP 27 private-torrent gating,
continuous connection refill, concurrent multi-tracker announce - all picked from `TODO.md`),
REST/WebSocket authentication (picked from `TODO.md`, built and test-verified), and Local
Service Discovery (BEP 14, picked from `TODO.md`, the last peer-discovery backlog item) are
done. Since then, the full qBittorrent-parity backlog scoped into `TODO.md` on 2026-09-10 is
also done — persistent lifetime stats, config-side per-torrent storage (plus the single-file
wrapper-folder fix), peer diagnostics (connection direction, peer-source attribution, wasted
bytes), and the remaining per-peer/tracker metrics (progress %, relevance, average lifetime
speed, tracker peer count, re-announce countdown) — along with two user-raised fixes found while
working nearby (SPA fallback routing for direct navigation/refresh, and persisting a torrent's
existence before starting it rather than after) and a genuinely new feature shape, pending
magnets as a first-class REST-visible/restart-durable state, which also produced a new standing
design consideration (thin frontend) alongside the existing stability one. Per-torrent
bandwidth/connection limits and the tracker/peer-source details dialog (both picked from
`TODO.md`, 2026-09-12) are also now done. So is the whole µTP (BEP 29) transport (five slices plus
the Peers-tab connection-type badge) and, from a missing-feature review on 2026-09-19/20: per-file
download priorities/selective download ([[0075-file-priorities]]), a backend-computed peer
`activity` field and the one-line-per-peer Peers tab built on it ([[0076-peer-activity]]), labels
with stable ids and multi-label Any/All filtering ([[0077-labels]]), an IP blocklist
([[0078-ip-blocklist]]) and SOCKS5 proxy support ([[0079-socks5-proxy]]). What's left:

1. **Per-tracker independent announce scheduling** — the more-correct alternative to the current
   shared-cycle concurrent-announce model ([[0022-multi-tracker-fallback]]), deferred as
   substantially bigger scope (`MultiTrackerClient` would need to own scheduling and push peers
   back asynchronously). Worth revisiting if the shared model's soft politeness cost (some
   trackers polled more often than their own stated interval) turns out to matter in practice.
2. **Working behind a VPN** — faster dialling and retrying failed addresses are done
   (2026-10-06) and so is the Health-page/README wording (2026-10-10); left are using a VPN's
   forwarded port, and hole punching. See `TODO.md`'s "Working behind a VPN".
3. Smaller/unscoped `TODO.md` items: a notification service, running a user-configured script
   automatically on torrent completion, and UI themes.
4. The pending-action-vs-2s-snapshot-lag gap noted above, if it proves to matter in practice.
5. The rate-limiting settings group's one remaining natural addition (a multi-rule schedule,
   per-torrent overrides now done via [[0072-per-torrent-limits]]) — pushed to the back of the
   backlog (2026-08-25), marginal real-world value relative to the items above.
6. **Remaining items from the 2026-09-19 missing-feature review** (all unscoped, see `TODO.md`):
   choosing files (and labels) at add time - which needs an "add paused"
   flow and, for a magnet, resolved metadata first - and having the watch folder assign a label from
   its subfolder name; RSS auto-download; moving a torrent's download location.
7. **Per-torrent priority / download queueing** — parked as "if we need it" (2026-09-19); the agreed
   sketch is recorded in `TODO.md` so it can be picked up without redoing the analysis.
8. **Proxy/blocklist follow-ups**: SOCKS4/HTTP proxies, DHT and µTP over the SOCKS5 UDP relay, applying
   the proxy's block switch without a restart, IPv6 ranges and DHT-node filtering for the blocklist.
