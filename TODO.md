# GrimTorrenter — TODO

Running list of ideas/requests to come back to later. Not commitments, not scoped, not
scheduled - just a place to jot something down before it's forgotten. Add items freely;
nothing here gets acted on until it's explicitly picked up.

## Beta readiness (rewritten 2026-12-29 for the rebuilt UI, 0.14.0)

What stands between the current build and calling it a beta: things that are built and
unit-tested but have never been seen working in a browser. This is the one place for hand
checks; other sections of this file point here instead of keeping their own. Items marked
post-beta elsewhere (automatic port mapping, BEP 55 hole punching) are not listed.

The first version of this list (2026-10-17) was written against the PrimeNG UI. It was rewritten
after the rebuild (`design_docs/0108`): checks that were already confirmed are gone, checks of
backend behaviour are restated for the new pages, and checks of things the new UI does not have
are listed under "Dropped" at the end.

Tick a line by striking it through with the date, as before.

### On the deployment, as it runs

**Inbox** (`design_docs/0110`, `0115`, `0116`)
- A download that finishes shows under "Finished", and as "Finished downloading" in Activity.
  Seen once for the Inbox (0.13.1); not yet for Activity, and not for a torrent that was
  removed and added again.
- While a finished torrent is being checked or started, its notice reads "Checking its files."
  or "Starting.", not "Not seeding.".
- Keep seeding with no limit: the notice goes, and the torrent's page shows no ratio or time
  limit.
- Dismiss one finished notice, and "Dismiss all": both hold in a second browser and after a
  restart of the container.
- With two or more failed adds, "Dismiss all N that could not be added" clears them and holds
  in a second browser and after a restart.
- Add again a magnet that has a "could not be added" item: the item goes by itself.
- Watch folder on, a file that is not a torrent named `x.torrent` dropped in: an item appears,
  and "See it in Activity" shows "Watch folder file not added".
- Settings, Inbox, "Leave out downloads other apps asked for": with a torrent added through the
  qBittorrent-compatible API, switching it on hides that torrent's finished notice and
  switching it off shows it again.
- The two counts beside "Inbox" (amber for problems, grey for finished) match the page, on a
  wide screen and in the phone bottom bar.

**Opening a page directly** (`design_docs/0068` addendum)
- Reload the browser on `/library`, on a torrent's page and on `/settings`: each comes back to
  the same page. (`/engine` confirmed on 0.13.0.)

**Add page** (`design_docs/0108` stage 5; also the first use of Angular's `fetch` backend,
`design_docs/0114`)
- Choose files with one `.torrent`: it appears under "Ready to add" and is added.
- Drop several `.torrent` files anywhere on the page; "Leave out" removes one before adding.
- Several magnet links, one per line, added at once.
- A torrent or magnet already in the library is reported as "already in your library", not as
  an error.
- A file that is not a torrent, and a malformed magnet line, each show the server's message and
  the rest are still added.
- A label chosen on the page is on the torrent afterwards.
- A magnet that gives up in the background shows one toast, and not again after moving to
  another page and back.
- A magnet with trackers resolves; so does one without. While waiting it reads "Waiting for a
  peer to send the torrent details."

**Library and a torrent's page**
- A torrent added with a dead tracker reads "Starting." at once, then "Stopped: ..." when the
  announce times out; Pause while it is starting leaves it paused (`design_docs/0098`).
- Pause and Resume on a torrent's page change the sentence at once, with no wait for the next
  update (`design_docs/0097`).
- Select several in the Library: Pause, Resume, Labels (including "(some)") and Remove… each
  act on all of them.
- The same torrent open in two tabs, "Remove and delete the files…" left open in one, removed
  in the other, then confirmed in the first: no error (`design_docs/0094`).
- Sentences while downloading match what is happening: "Looking for peers.", "Waiting for
  peers to start sending.", "Can't finish yet. N pieces are not held by any connected peer.",
  "Stalled. Nothing has arrived in the last minute.", and a time left when data is arriving
  (`design_docs/0102`).
- Rates show as soon as a page loads and agree between two tabs, and between the header, the
  Library row's sentence and the torrent's page. A paused torrent's rates drop to zero at once.
- Files and peers of a large torrent show the right progress; per-peer speeds are there on the
  first load (`design_docs/0099`, `0102`).
- The pieces strip in a narrow window: the last row's cells are the same size as the others.
- Speed on a torrent's page: "Last minute" and "Last hour" both draw.

**Labels** (`design_docs/0077`, 2026-12-30 addendum; builds and passes its tests)
- Settings, Labels: a rename shows at once in the Library's filters and on a torrent's page,
  and in a second browser within a few seconds. (Rename checked by the user on the deployed
  0.15.1, 2026-12-31, on a label alone and on one a torrent carries; the second browser not
  reported.)
- A name another label already has (in any capitals) is refused with the server's message.
- Delete: the question repeats how many torrents carry it; afterwards the label is gone from
  those torrents' pages and from the filters, and the torrents remain. (Delete checked by the
  user on the deployed 0.15.1, 2026-12-31.)

**Speed limits** (`design_docs/0102`)
- A low global download limit: a downloading torrent's sentence ends "At its download limit.",
  its page shows "Download limit ... From the global limit, holding it back now", and the
  Engine page's Down tile reads "At the limit of ..., from the global limit".
- The same with a limit set on the torrent ("this torrent's own limit") and with the set-hours
  schedule ("the off-hours schedule").

**Engine page**
- Throughput: "Last minute", "Last 2 hours" and "Last 7 days" all draw, with limit lines when a
  limit is set. Pointing at the chart shows one interval's time and rates; so does Tab to the
  chart and the arrow keys, Home and End. "Show as a table" lists the same figures.
- After a restart of the container, "Last 7 days" keeps its history and shows the downtime as
  a gap.
- Storage checks and free space match the mounted directories (`design_docs/0100`).
- Both themes, on this page and on a torrent's page: nothing unreadable.

**Live updates and sessions** (`design_docs/0100`, `0061`)
- Two browsers at once both update; closing one does not stop the other.
- Log in, switch authentication off in Settings, reload: live updates keep working (the browser
  must not offer its old token).
- With authentication on: a wrong password on the login page shows the error; a session that
  has ended sends the next request to the login page. Both now go through `fetch`.

**After a restart of the container**
- A mix of running, paused and labelled torrents, with file priorities and limits set, all come
  back as they were (`design_docs/0099`).
- The lifetime ratio on the Engine page and a torrent's ratio are unchanged (`design_docs/0064`).

**gluetun** (`design_docs/0104`; background under "Deployed instance" below)
- `docker compose restart gluetun`: GrimTorrenter is restarted too and trackers answer again.
  While it is cut off for ten minutes or more, "The engine is cut off" shows in the Inbox, and
  it clears by itself.
- `docker restart gluetun` (expected not to be covered), and the automatic updater replacing
  gluetun (not known). These two decide whether a watchdog or an exit-when-cut-off is needed.

### Needs something set up first

- **Failed first announce retries by itself** (`design_docs/0036`, 2026-09-20 addendum): a bad
  proxy with "block without the proxy" on, then a restart; fix the proxy and the torrents leave
  "Stopped: ..." without being touched. Pausing one cancels its retry.
- **SOCKS5 proxy** (`design_docs/0079`): never tried against a real proxy.
- **Behind a reverse proxy** (`design_docs/0093`): live updates connect, or setting
  `GRIMTORRENTER_ALLOWED_ORIGINS` makes them.
- **Sonarr, Radarr and Scryer** (`design_docs/0107`, slice 5), following the README's steps
  against real instances:
  - Sonarr and Radarr in API Key mode: Test passes (the category is created), a grab arrives
    under its category with the indexer's limits, progress shows, the import works through the
    path mapping, and Remove Completed removes it once stopped at its limit.
  - Sonarr in username/password mode (any username, the key as the password).
  - Scryer: Test, a grab, stop/start, the post-import category and the `scryer:imported` tag.
    Note how often it sends `http(s)` `.torrent` URLs (refused for now): that decides whether a
    server-side fetch gets its own design doc.
  - A magnet grab shows as queued while its details arrive and keeps its category.

### Dropped with the old UI

Checks from the 2026-10-17 list that have nothing to check any more. Say so if any of these
should come back as a feature.

- The restyle copy pass (`design_docs/0032`, task 9): those screens are gone.
- Pasting a magnet anywhere on the list, the placeholder row, and Esc clearing the add field:
  adding is its own page now.
- A duplicate magnet's "Show existing" link: the Add page says "already in your library"
  instead.
- The details panel, its "⋯" menu and its tab strip: a torrent has its own page.
- "Pause all" and "Resume all": replaced by selecting rows in the Library.
- The footer's totals and ratio: the header carries the rates, the Engine page the ratio.
- The Down sparkline on hovering a row, and the gauge beside a capped rate: the sentence and
  the torrent's page say it in words.
- The Transfer page as its own place: its chart is on the Engine page.

### Decided, or built, since the first list

- Peer id client code changed from `GT` to `GM` (`design_docs/0084`).
- Server-side rates, ETA with a reason, limits shown and transfer history (`design_docs/0102`).
- gluetun works unmodified as the alternative to `network_mode: host` (`design_docs/0104`).
- Add and resume start in the background, with a Starting state (`design_docs/0098`).
- Pause and resume return the torrent, so the UI applies it at once (`design_docs/0097`).

## UI rebuild: backend support for a server-decided "needs attention" list (2026-12-28)

From the UI rebuild discussion (a triage inbox as the home page, an engine console beside it);
the rebuild itself is recorded in `design_docs/0108`.
Parked until the UI structure is settled; all of it wants a design doc before any code. The rule
agreed for the inbox: something appears only when an outcome is at risk (a torrent isn't
progressing, can't seed, data is missing, something added didn't arrive). Causes such as a failing
tracker never raise an item on their own; they appear as the reason inside one.

- **The server sends the judgement as data; the client chooses the words** (agreed 2026-12-28).
  The new list shows one status sentence per torrent ("Stalled for 3 hours. 37 pieces are not held
  by any connected peer."). The server supplies state, a single reason from a closed, documented
  set (as `etaStatus` already does), since-when and the numbers; the client maps those to a
  sentence, a table row or a badge. No server-written prose for torrents, so a conventional table
  view later is a UI concern only. Health messages stay server-written (`design_docs/0086`).
- **Fields the status sentences need that the API may not send yet** (not checked): how long a
  torrent has been in its current state (stalled for, paused since), how many peers it is
  uploading to right now, and the seeding limit that will stop it with progress towards it.
- **First slice done (2026-12-28, `design_docs/0110`):** the server's attention list with
  torrents in error, failed health checks and downloads not progressing for 30 minutes, at
  `GET /api/attention` and as the `attention` WebSocket message. The items below are what
  remains.
- **Attention items decided by the server**, not the UI (`design_docs/0071`): one mechanism that
  carries stalled torrents (with how long, and the reason from `etaStatus`), missing files,
  watch-folder failures and long-waiting magnets, so any client gets the same list. Sent as a
  kind and fields, per the item above, not as text.
- ~~**Opening a page's address directly was a 404 on 0.12.0**~~ (found 2026-12-29 on the
  deployment; `design_docs/0068` addendum). **Fixed for 0.13.0 and confirmed on a local image
  build (2026-12-29):** `/engine` opens directly, and on the deployed 0.13.0.
- **"Added and never arrived" in the Inbox: released in 0.14.0, `design_docs/0116`.** Checked
  on the deployment (2026-12-29): a magnet that gave up raised an item, read back from the
  event log after the upgrade, and Dismiss removed it. The remaining hand checks are under
  "Beta readiness", Inbox.
- **A re-added torrent raised no "Finished" item, and no COMPLETED event was ever recorded**
  (found 2026-12-29 on the deployed 0.13.0; `design_docs/0064` and `0055` addenda). Fixed in
  0.13.1, and a finished download has since shown in the Inbox on the deployment. The
  Activity entry and the removed-and-added-again case are under "Beta readiness", Inbox.
- **Finished downloads in the Inbox: written 2026-12-29, see `design_docs/0115`** (all three
  steps; the notes below are the original ask, kept for the reasoning). Still to do:
  - Checked on the deployment (2026-12-29, 0.13.2): a download finishing appears under
    "Finished"; Stop seeding; Remove, keep the files (the item goes with the torrent). The
    remaining hand checks, for step 2 and for step 3's setting, are under "Beta readiness",
    Inbox.
  - A torrent added already complete also gets a "Finished" item, because the engine keeps
    nothing that tells it from a real download. Decide after using it whether that needs a
    persisted "downloaded here" figure.
- **The original ask** (2026-12-28). Someone waiting for a download
  opens the app to see whether it is done, and today has to go to the Library to find out. The
  Inbox should also be where the app tells you what you were waiting for, not only what is
  wrong: a "Finished" item when a torrent completes, shown apart from (and below) the items
  that need action, and in a calm colour, not amber.
  - This widens the rule above from "an outcome is at risk" to "an outcome is at risk, or one
    you were waiting for has arrived". Still outcomes only: no item for a torrent starting, a
    tracker answering or a peer connecting. Wants an update to `design_docs/0110` and to
    principle 1 of `design_docs/0108`.
  - **It needs dismissing**, since "finished" is an event, not a state that clears itself: a
    Dismiss button per item and "Dismiss all". This is the same stored acknowledgement the
    "added and never arrived" items need, so design them together: where it is stored (so it
    survives a restart and is the same in every browser), and when old items expire unasked
    (a week, or the newest N), so the list cannot grow without bound.
  - **Actions on a finished item** to consider: open the torrent, pause it, and something like
    "Keep seeding until I say otherwise", which would set that torrent's ratio and time limits
    to unlimited (`design_docs/0072`) and dismiss the item. Show what will otherwise happen
    ("Seeding until ratio 2.0") so the choice is informed.
  - **The count beside "Inbox"**: decide whether finished items add to it or get a separate,
    quieter mark, so a number there still means "something needs you".
  - Open questions: whether a torrent that arrives already complete (added for seeding, or
    found complete on a recheck) counts as finished; whether a library that finishes dozens
    at once (Sonarr, a watch folder) gets one item each or one grouped item; and whether an
    app that drives this client through the qBittorrent API should suppress them.
- **"The engine is cut off" in the Inbox** (asked for 2026-12-29; design with the finished-downloads
  item above). Prompted by the deployed instance losing its network when gluetun restarted
  (see "Deployed instance: no tracker answering, DNS failing" below): the only sign was a
  "Worth a look" on the Engine page, which nobody opens unprompted.
  - **In the Inbox, not a mark on the Engine menu item.** It would be a second notification
    system beside the Inbox count, with its own rules for when it lights. The Inbox raises
    outcomes; the Engine page explains causes. (An earlier argument here, that the mark would
    be lit permanently behind a VPN, was wrong: "no incoming connections" is reported as INFO,
    not as a warning - checked against the deployed 0.12.0 on 2026-12-29.)
  - **One engine-level item, not one per torrent and not one per tracker.** A failing tracker
    stays quiet, as now. This is the different case where nothing can be reached, so no torrent
    can progress and nothing is being seeded. Today that only shows indirectly, as "not
    progressing" items after 30 minutes, and never on an install that is only seeding.
  - **Raise it on evidence, after a delay:** every tracker in use failing, for long enough that
    a VPN reconnect does not trip it (10 minutes as a starting point), and corroborated by
    something else, such as DHT having no nodes or no peer connected. The simplest route may be
    the Trackers health check escalating from WARNING to FAILED under those conditions, since
    the attention list already raises FAILED checks (`design_docs/0089`, `0110`). How that
    check picks its level today has not been re-read.
  - **Say what to do when the cause is known.** When every name lookup fails as well, the
    sentence can be specific: the container has no working network, and if it shares another
    container's network it needs restarting. Otherwise one plain sentence ("GrimTorrenter can't
    reach the network") with a link to the Engine page. It clears by itself when a tracker
    answers again, so unlike a finished download it needs no dismissal.
- **Persist a "last incoming connection" time.** Today's `incoming` health check
  (`design_docs/0086`) is counted since start and held in memory, so it can't see "it used to work
  and stopped" and reads "none" after every restart.
- **Turn "no incoming connections" into an attention item only on evidence**: none for a long
  window while many torrents were seeding and announcing. The app can't probe its own port from
  outside, so the wording stays "no peer has connected in for N hours", never "unreachable".
- **A stored "this is expected here" acknowledgement** for that item (a VPN without port
  forwarding), which demotes it to a line on the engine page; cleared when incoming connections
  are seen again so a later loss is reported afresh. Avoids a separate "seedbox mode" setting.
- **Seeding effectiveness for the engine page**: upload over the last 7 days and how many seeding
  torrents uploaded nothing in that time, derived from the existing transfer history
  (`design_docs/0102`). Information only, never an attention item.
- **Figures the console mock shows that may have no endpoint yet** (not checked): open file
  handles against the pool limit, uTP connection count, engine-wide peer-source totals.
- **Options when adding a torrent.** The Add page's mock offers "Add paused", a label, and
  "Needs 9.4 GiB, 412 GB is free" before adding. Add paused and the label now go in the add
  request itself (2026-12-31, `design_docs/0108` addendum). Still wanted: a way to learn a
  `.torrent` file's size and file list, with free disk space, before committing.
- **Server-side search, filter, sort and paging for the torrent list.** The rebuilt Library still
  receives the whole list over the WebSocket and filters and sorts it in the browser, as the old
  UI did (`design_docs/0108`, stage 3). Fine at hundreds to low thousands of torrents; beyond
  that the snapshot size and the row count both grow with the library. Not needed yet.

## Angular 22: left over (2026-12-29)

Upgraded (`design_docs/0114`). Two things were left as they were:

- ~~`provideHttpClient(withXhr(), ...)`~~ **Removed 2026-12-29** (`design_docs/0114`); the app
  now uses Angular 22's default `fetch` backend. The browser checks (login, a wrong password,
  an ended session, adding a file and a magnet) are under "Beta readiness".
- `vitest` 5. `@angular/build` 22 accepts it; Dependabot is no longer told to ignore it.

## Feature gap review (2026-12-30): to discuss

From comparing what the engine implements, what the REST API offers, what the UI uses, and
this file and `TECH_DEBT.md`. A code survey; nothing was run. Each is an item to talk through,
not a commitment. Gaps already parked elsewhere in this file (IPv6, BitTorrent v2, automatic
port mapping, HTTPS, queueing, RSS) are not repeated.

**Looked at first:**
- [ ] **Rarest-first piece selection.** Pieces are requested in index order, which loses
  single-holder pieces and makes us a poor peer while downloading. **Accepted 2026-12-31 as
  `design_docs/0117`** (no "download in order" setting, random first four pieces kept).
  Being built in the doc's four steps:
  - [x] 1. `PieceAvailability` and its tests.
  - [x] 2. `RarestFirstPieceSelectionStrategy`, the strategy interface change, `wantsAnyOf`.
  - [x] 3. Wiring in `TorrentSession`; downloads now use rarest-first.
  - [x] 4. Two-peer session test.
  - [x] By hand on a running instance: a download's pieces strip fills in scattered cells, not
    left to right. Seen by the user on the deployed 0.15.0, 2026-12-31, on a torrent
    re-downloading after a forced recheck.
  - [ ] That download completes and goes on to seed.
  - [x] On release: delete "Pieces are requested in order, not rarest-first" from the README
    (done in the 0.15.0 preparation).
- [ ] **By hand: "Remove from the library" on the Inbox's missing-files card** (built
  2026-12-31, `design_docs/0110` addendum; raised by the user, not in the review). Delete a
  finished torrent's files, restart or recheck, and the card offers both buttons; Remove takes
  the torrent out of the Library and the card with it. The torrent's own page shows the same
  two buttons in place of Pause/Resume, and its Library row reads "Files are missing from
  disk."
- [ ] **By hand: the path line and the counted sentence** (built 2026-12-31, released as
  0.15.1, `design_docs/0088` addendum).
  - [x] A torrent's page shows "Files are in" with the path inside the container. Checked by
    the user on the deployed 0.15.1, 2026-12-31. The user then pointed out that a container
    path means nothing to them, which led to `design_docs/0118`.
- [ ] **By hand: shown paths** (`design_docs/0118`, built 2026-12-31, released as 0.16.0).
  - [ ] With the setting empty, a torrent's page reads "Files are in the downloads folder,
    under" and the name; a finished card in the Inbox reads the same.
  - [ ] Settings, Appearance, "Downloads folder, as you see it": after saving a host path,
    both places show the whole path within a few seconds, with no restart. Clearing it goes
    back to the relative form.
  - [ ] Delete one file of a multi-file torrent and restart the app: the sentence reads
    "1 of N files are missing from disk." and the line reads "Files were expected in".
- [ ] **Nothing tells you anything unless you open the app.** No outgoing notification
  (webhook, ntfy, email) and no script run when a download finishes; both were one-liners
  further down this file. A webhook posting the items the Inbox raises would reuse the
  attention list (`design_docs/0110`). Needs a choice of channel before any design.
- [ ] **Adding a torrent offers few choices.** Built 2026-12-31: the Add page has "Add paused"
  and sends it and the label in the add request itself (`design_docs/0108` addendum). Still
  open: choosing files on the Add page before it starts (today: add paused, set priorities on
  the torrent's page, resume), and the size / free-space line. See also "Options when adding a
  torrent" above.
  - [x] By hand: add a `.torrent` paused with a label; it appears in the Library as "Paused
    at 0%." with the label, and downloads once resumed. Same for a magnet link ("Paused
    before the torrent details arrived."). Adding paused and adding with a label checked by
    the user on the deployed 0.15.1, 2026-12-31.
- [ ] **No limit on total connections.** Only the per-torrent limit was found, so connections
  grow with the library. Confirm, then decide on a cap; a stability question
  (`design_docs/0051`).

**Everyday use:**
- [ ] **One downloads folder.** No folder per label, and a torrent's data can't be moved
  (`design_docs/0065` makes moving feasible). A folder per category is the common Sonarr and
  Radarr setup.
- [ ] **Trackers can't be edited**: no adding a tracker to a torrent, no removing a dead one.
- [x] **A torrent's page doesn't say where its files are.** Built 2026-12-31: "Files are in"
  under the figures, from a new `contentPath` field (`design_docs/0088` addendum). Original
  note: The Inbox's finished notice shows
  the path; the torrent's page was not found to.
- [ ] **Bulk actions are short.** Library selection has Pause, Resume, Labels and Remove, but
  not "Check the files again" or "Look for more peers".
- [ ] **No web seeds** (BEP 19). Torrents relying on an HTTP source get nothing from it.
- [ ] **Upload slots rotate; they don't reward peers who send to us.** Deliberate
  (`design_docs/0025`), but it costs download speed in busy swarms. In `TECH_DEBT.md`.
- [ ] **Smaller tracker gaps:** non-compact HTTP tracker responses are rejected, tracker tiers
  aren't honoured, no scrape. The first two are in `TECH_DEBT.md`.

**Operating it:**
- [ ] **The REST API is undocumented.** The README calls it a feature; there is no OpenAPI
  description or endpoint list.
- [ ] **Disk space is only reported.** The Engine page checks free space, but adding a torrent
  doesn't compare its size with what is free. What the engine does when the disk actually
  fills has not been traced.
- [ ] **No backup or export.** A torrent's `.torrent` file can't be downloaded back out, and
  backing up or restoring the config folder is not documented.
- [ ] **Not installable on a phone.** No web app manifest, so it can't be added to a home
  screen as an app.

## UI rebuild: left over (2026-12-28)

- Screenshots in the README.

## Peers/Trackers/General detail — qBittorrent-parity backlog (2026-09-10)

Scoped by walking qBittorrent's General/Trackers/Peers screens field-by-field against what
this engine already tracks vs. what's new work - see `design_docs/0031` for the existing
endpoints these all build on. Grouped by actual value for a long-running, power-user-facing
server, not by build effort - a few of qBittorrent's own fields are closer to "because we can"
than something that'd change a decision someone makes.

### High value - real gaps for a long-running server

- ~~**Persistent lifetime stats** - lifetime Downloaded/Uploaded/Share Ratio, Time Active, and
  Completed On, all surviving an engine restart. Today `bytesDownloaded`/`bytesUploaded`/etc.
  reset to zero on every restart (`design_docs/0031`'s own note); `completedAtEpochMillis`
  already exists in `TorrentSession` (built for seeding limits) but isn't persisted or
  exposed. The main open design question is where/how often to persist (new marker file(s)
  per torrent, matching the existing one-marker-per-concern pattern - state/addedAt/
  seeding-limit-override markers already work this way) and whether it survives a
  "remove but keep files, re-add later" the same way the seeding-limit-override marker does.~~
  **Done (2026-09-10)** - see `design_docs/0064` (the three metrics and their marker) and
  `design_docs/0065` (relocated, alongside every other per-torrent marker, out of the download
  directory into config-side storage).
- ~~**Wasted bytes** - data received that failed a piece hash check and got discarded. Real
  diagnostic signal (bad peers, a flaky link, disk corruption), not decoration. New counter,
  not persistence - hooks into wherever `PieceManager` currently discards a failed piece.~~
  **Done (2026-09-10)** - see `design_docs/0066`. Persisted after all, joining
  `PersistedLifetimeStats` as a fourth field once that marker/flush machinery already existed.
- ~~**Connection direction (incoming vs. outgoing)** - not tracked in `PeerConnection` at all
  today. Genuinely diagnostic for a self-hosted box: seeing inbound connections is real
  evidence port-forwarding/reachability is working.~~ **Done (2026-09-10)** - see
  `design_docs/0066`.
- ~~**Peer-source attribution (tracker/DHT/PEX/LSD)** - which source found each connected peer,
  and per-source counts (unlocks qBittorrent's DHT/PeX/LSD pseudo-tracker rows with their own
  seed/peer counts, and the X/H/L-style peer flags). Real new state - `PeerConnection`/
  `PeerSnapshot` has no notion of discovery source today. Tells a power user whether their
  peer-discovery config is actually pulling weight.~~ **Done (2026-09-10)** - see
  `design_docs/0066`. First-source-wins, not per-source counts - a peer-discovery health
  summary (aggregate counts per source) remains unbuilt, see the still-open UI idea below.

### Medium value - useful, secondary

- ~~Per-peer Progress % (iterate `peerHasPiece` across pieces - cheap) and Relevance (pieces
  they have that we still need - moderate composition). Explains *why* a peer is slow.~~
  **Done (2026-09-10)** - see `design_docs/0067`.
- ~~Average lifetime speed - derived once the persistent lifetime stats above exist
  (lifetime bytes / lifetime active time), not a separate thing to build.~~ **Done
  (2026-09-10)** - see `design_docs/0067`.
- ~~Tracker "Peers" column - size of the peer list returned in that announce response
  (`TrackerResponse.peers().size()`, already available, just not recorded) - a rough
  popularity/health signal, cheap to add.~~ **Done (2026-09-10)** - see `design_docs/0067`.
- ~~Tracker "Re-announce In" countdown - `nextAnnounceAt - now`, derivable client-side from
  data the Trackers tab already has.~~ **Done (2026-09-10)** - see `design_docs/0067`.
- ~~Per-torrent bandwidth/connection limits - a control, not a metric (only global + scheduled
  limits exist today, `design_docs/0042`/`0046`). Real feature value for a multi-torrent
  server (stop one torrent starving the others) but a different kind of work from the metrics
  above - deserves its own decision if picked up, not a metrics-bundle add-on.~~ **Done
  (2026-09-12)** - see `design_docs/0072`. A per-torrent bandwidth override replaces the global
  cap for that torrent rather than nesting under it (confirmed with the user, a deliberate
  deviation from `0042`'s original global-only framing); the connections override is
  restart-or-re-add-only, not live, since it sizes a `Semaphore` that can't be resized on the
  fly the way a `RateLimiter`'s limit can.

### Low value - "because we can"

- Client name (BEP 20 peer-id decode) - informational only, doesn't change a decision.
- Comment / Created By / Created On (`.torrent` metadata, not parsed anywhere today) -
  provenance trivia about the file, not about how the download/seed is performing.
- Tracker "Updating..." transient status (a fourth `TrackerStatus.State` value) - cosmetic
  polish on a state that exists for about a second.
- Tracker "Times Downloaded" (BEP 3's optional `downloaded` response field) - many real
  trackers don't populate it; a column that's blank half the time.

### Skip entirely

- GeoIP country flags on the Peers tab - real ongoing cost (a GeoIP database to bundle/
  license/keep current) for zero operational insight.
- Peers tab "Files" column (which files a peer is currently sending/receiving) - real
  composition work (piece-to-file overlap × per-peer requested-piece state) for a niche
  display.
- Info Hash v2 on the General tab - always "N/A", this engine has no BitTorrent v2/hybrid
  support. Not worth a permanently-empty field.
- ~~Peers tab "Connection type" (TCP/µTP) column - excluded when the Peers tab was originally
  scoped since there was exactly one type to show.~~ **Done (2026-09-14)** - see
  `design_docs/0066`'s own addendum. A `PeerTransportType` (`TCP`/`UTP`) enum, same "orthogonal
  fact about a connection" shape as `PeerSource`, flowing through `PeerSnapshot`/`PeerView`/the
  frontend `Peer` model the same way; rendered as a small "µ" badge next to the existing source
  badge, shown only for `UTP` (TCP, the common case, stays unbadged, same convention `UNKNOWN`
  source already uses) - the drawer's 430px width still has no room for a literal extra column.

- ~~**µTP (BEP 29) transport support** - the peer connection layer has been TCP-only
  (`java.net.Socket`) since the very first peer-connection design doc (`design_docs/0015`);
  never a deliberate TCP-vs-µTP decision, just the natural default that was never revisited.
  Two real costs, not just a missing UI column: (1) can't reach/be reached by peers that are
  µTP-only for a given direction, shrinking the effective peer pool somewhat; (2) no LEDBAT
  congestion backoff, so this client is more likely than a µTP-capable one to saturate a
  shared home connection and cause latency spikes for other traffic on it - a real concern
  for a long-running self-hosted box.~~ **Done (2026-09-14)** - picked up 2026-09-13, full
  commitment confirmed after a cost/benefit review, shipped in 5 independently-landable slices;
  see `design_docs/0074` for the complete history. `UtpSocket` (wire codec + reliable-delivery
  state machine), a `PeerTransport` facade so `PeerConnection` sits on either a real `Socket` or
  a `UtpSocket`, `DhtNode` demuxing µTP from KRPC on its shared UDP socket/port for inbound,
  `TorrentSession.attemptConnect()` trying µTP first with TCP fallback for outbound, and finally
  real RFC 6817 LEDBAT congestion control (`LedbatCongestionControl`) replacing the interim fixed
  window - base-delay tracking, target queuing delay, an RTO-triggered backoff. Gated behind
  `Settings.utpEnabled` (restart-required) and a user-configurable `Settings.
  utpConnectTimeoutSeconds` (live, default 2s - how long the outbound µTP-first attempt waits
  before falling back to TCP). `Settings.defaults()` now sets `utpEnabled=true` for genuinely new
  installs (confirmed with the user, now that real LEDBAT makes that reasonable) - any existing
  install's already-persisted settings.json keeps its own value regardless. Every slice was
  test-verified end to end, `mvn test` passing cleanly on the first run for slices 3-5. The
  Peers tab's "Connection type" (TCP/µTP) column follow-up is also now done - see that item
  above.
- ~~**Check that the peer id client code `GT` is not already used by another client** before a
  public release (2026-10-02).~~ **Done (2026-10-10):** it was - the Go library
  `anacrolix/torrent` sends `-GT0003-` by default, though no published table lists it. Changed
  to `GM`. See `design_docs/0084`.
- **Automatic port mapping (UPnP / NAT-PMP / PCP)** (2026-10-03) - there is none, so the listen
  port must be forwarded on the router by hand; found when the Health page showed no incoming
  connections after 13 hours on a correctly configured container. Post-beta, and limited value in
  the default deployment: on Docker's bridge network the router discovery traffic doesn't cross
  the bridge and the container would ask for a forward to its internal address, so this only
  helps with host networking or outside Docker. Listed in the README's known limitations.
- Notification service (emails, or something else yet to be defined)
- Run a user-configured script automatically when a torrent completes
- ~~UI bug: refreshing the page while the torrent-detail side panel is open
  (`/torrents/:infoHash`) shows a "Resource not found" error instead of reloading the app with
  the panel still open.~~ **Done (2026-09-11)** - see `design_docs/0068`. Confirmed root cause:
  no SPA fallback to `index.html` for non-API routes, so a refreshed client-side route 404'd at
  the Quarkus level before ever reaching Angular's router.
- ~~Authentication for the REST API/UI - currently completely unauthed.~~ **Done
  (2026-09-07)** - see `design_docs/0061`. Raised by the user: the REST endpoint is one of
  this implementation's real strengths, but that's undermined if it can't be exposed to the
  internet safely. Manual browser verification of the WebSocket handshake-header check
  (`Sec-WebSocket-Protocol`) is the one remaining open item, per that doc's own notes.
- ~~Migrate off `@primeng/themes` (deprecated upstream, per its own `npm ci` warning) to
  `@primeuix/themes`, the maintained replacement.~~ **Done (2026-09-03)** - see
  `design_docs/0032`'s own addendum. Only `npm install` (to catch up the lockfile) remains,
  left for the user per this project's "builds run manually" convention.

## Missing-feature review (2026-09-19/20)

A review of what an established client has that this one didn't, worked through in this order.

**Done:**
- ~~Selective file download / per-file priorities (Skip/Low/Normal/High)~~ - see `design_docs/0075`.
  Picking files *at add time* is still open (below).
- ~~Multi-label support~~ - labels with stable ids, a managed list, multi-label Any/All filtering and
  an active-filters strip: `design_docs/0077`. Assigning labels *at add time* and from the watch
  folder are still open (below).
- ~~IP blocklist~~ - `design_docs/0078`.
- ~~SOCKS5 proxy~~ (with a "block anything that can't use the proxy" mode, default on) -
  `design_docs/0079`. Also from this review, unrequested but built on the way: a backend-computed
  peer `activity` field and a one-line-per-peer Peers tab - `design_docs/0076`.

**Still open (unscoped):**
- ~~Force recheck and force reannounce (a manual per-torrent action; recheck today only happens
  automatically on restart).~~ **Done (2026-10-01)** - see `design_docs/0082`.
- Choosing files, and labels, at add time - needs an "add paused" flow, and for a magnet, resolved
  metadata first ([[0070-pending-magnet-as-first-class-torrent]]); also a watch-folder subfolder
  becoming a label. **Labels and "add stopped" at add time are built** (engine and native REST
  `?labelId=&stopped=`) as slice 1 of `design_docs/0107` (2026-12-10); no UI sends them yet.
  Choosing files at add time and the watch-folder subfolder label
  are still open.
- **qBittorrent-compatible API for Sonarr/Radarr/Scryer** (2026-12-09) - accepted, being built:
  `design_docs/0107`. Checked against Sonarr's, Radarr's and Scryer's source (2026-12-10). Both
  questions from the Scryer check are decided (tags map to labels; `http(s)` URL adds stay refused
  until the manual check shows Scryer needs them). Slice 1 (engine add-time labels/stopped/limits,
  pausable pending magnets, first-label rule) is built and tested (2026-12-10). Slice 2 (API keys
  with a Settings → Security list, `/api/v2` SID sessions, auth and cross-site filters,
  `auth/login`/`logout`, the two `app/` version endpoints) is built and tested (2026-12-11).
  Slice 3 (the `torrents/*` endpoints, `app/preferences`, state/field mapping, categories and
  tags as labels; also fixes a slice 1 bug where relabelling a fetching magnet ended its fetch)
  is built and tested (2026-12-12). Slice 4 (README setup section, "Using it with Sonarr, Radarr
  or Scryer") is written (2026-12-12). Slice 5, the manual check against real instances, is in
  "Beta readiness".
- RSS auto-download (would build on the watch folder).
- Moving a torrent's download location ([[0065-config-side-per-torrent-storage]] makes it feasible).
- Proxy/blocklist follow-ups: SOCKS4/HTTP proxies, DHT and µTP over the SOCKS5 UDP relay, applying the
  proxy block switch without a restart, IPv6 blocklist ranges, filtering DHT nodes.
- Per-torrent priority / download queueing - parked, see the next section.

## Deferred - "if we need it" (2026-09-19)

- **Per-torrent priority / download queueing** - one feature, not two: a torrent priority only
  means something once torrents compete for slots, and today every added torrent starts at once
  (bandwidth is one shared pool, plus per-torrent overrides from `design_docs/0072`). Sketch
  agreed with the user but not built: High/Normal/Low (ties by added order), a "max active
  downloads" setting (0 = unlimited, the default, so nothing changes until set), a new `QUEUED`
  state distinct from a user pause, re-evaluated on add/complete/pause/remove/priority change/
  limit change with a newly added High torrent preempting the lowest-priority running one, and
  seeding not counting against the limit. Priority would decide which torrents run, not weight
  bandwidth. Open: levels vs. a numbered queue position (move up/down/top/bottom). Parked
  because it's not a felt problem yet - pick up if the number of simultaneous torrents starts to
  hurt.

## Performance: peer/seed count gap vs qBittorrent

Real user report (2026-09-06): the same torrent shows far fewer peers/seeds in
GrimTorrenter than in qBittorrent on the same system, and the Trackers tab only ever
shows one tracker as working — every other declared tracker sits at "Not yet
announced" indefinitely. Working through these one at a time rather than jumping
straight to a libtorrent-rasterbar comparison. Both test torrents are public
(non-private), from a popular torrent site.

**Confirmed root cause #1 (2026-09-06)**: a real side-by-side comparison for one
torrent - qBittorrent showed 29/305 seeds, 7/174 peers connected/known, 122 [sic -
GrimTorrenter's own DHT node count, separately confirmed] vs. qBittorrent's 360 total
DHT nodes; GrimTorrenter showed 0 connected peers after several minutes, one working
tracker (`udp://tracker.opentrackr.org:1337/announce`, self-reporting a healthy
308 seeders/140 leechers via its own announce response - ruling out "the tracker gave
us nothing"). Added temporary DEBUG logging to `TorrentSession.attemptConnect()`
(kept, low-risk, matches the existing DEBUG-tolerance pattern elsewhere in that class)
confirmed the connection attempts themselves are failing the *normal* way (mostly
`SocketTimeoutException`, one `EOFException` after a real TCP handshake succeeded) -
not a Docker networking block, just ordinary swarm churn where most tracker-supplied
addresses are unreachable at any given moment. The real problem: GrimTorrenter's
candidate pool is far too small to absorb that normal attrition, because:
- **DHT is only a backstop for tracker-bearing torrents, never a concurrent peer
  source** (design_docs/0036) - only consulted once *every* tracker fails. Confirmed:
  this torrent's Trackers tab also showed "DHT Disabled" for exactly this reason (the
  UI's `usesDht` label is accurate, not a separate bug - it's `isTrackerless()`, which
  is false here since a tracker exists and works). qBittorrent/libtorrent query
  tracker + DHT + PEX simultaneously for any non-private torrent, giving a
  continuously-growing pool; GrimTorrenter's pool here was ~50 candidates from one
  tracker, refreshed roughly hourly (that tracker's own announce interval).
  **Done (2026-09-06)** - see `design_docs/0036`'s own 2026-09-06 revision:
  `TorrentSession.discoverPeersViaDht()` now runs as an independent periodic task for
  any non-private torrent DHT is eligible for, regardless of tracker health, replacing
  the old backstop-only/trackerless-only special-casing. Included as a prerequisite in
  the same change: BEP 27's "private" flag was never parsed anywhere in this codebase
  before this - now parsed (`TorrentMetadata.isPrivate()`) and gates both DHT
  (`dhtEligible()`) and PEX (`extensionsToAdvertise()`/`sendPexUpdates()`), closing a
  real, previously-live privacy gap for private-tracker torrents.
  **Verified end-to-end (2026-09-06)**, after the two connection-layer bugs below were also
  found and fixed: the same torrent reached 20 connected peers (up from 0-1), multiple peers
  actually unchoking and sending real data (one alone: ~26 MB), and genuine throughput -
  96.0 KB/s at 2% and climbing. The full chain (DHT discovery, continuous connection refill,
  no duplicate/OOM waste, real unchoke/download) confirmed working together on the user's
  real system.

**Confirmed root cause #2 (2026-09-06)**: deployed the DHT-concurrency
fix above and re-tested - DHT peer discovery genuinely works now (`discoverPeersViaDht()`
found 275 peers for the same torrent, confirmed via its own new DEBUG log line), but
connected-peer count still only reached 1. Root cause: `TorrentSession.fillConnections()`
(and its `onDisconnected` counterpart) is a one-shot burst, not a continuously-replenishing
pool:
- `fillConnections()` only ever runs from four external triggers (initial `start()`, a
  successful tracker `reannounce()`, a `discoverPeersViaDht()` tick, a PEX/`addKnownPeers`
  batch) - never in response to an individual `attemptConnect()` failing or a connected peer
  disconnecting. `PeerListener.onDisconnected()` removes the connection from the set and
  updates byte counters, but never calls `fillConnections()` to backfill the freed slot.
  Given most candidates fail within 5-20s (the normal churn confirmed via root cause #1's
  logging), the very first burst of up to `MAX_CONNECTIONS` (30) attempts mostly fails fast,
  and nothing tries a replacement until the next external trigger - up to
  `dhtReannounceIntervalSeconds` (default 300s) away for DHT.
- **Compounds with a second gap**: a failed candidate is never excluded from future rounds -
  `fillConnections()`'s filter only excludes *currently-connected* addresses, not
  previously-attempted-and-failed ones, so a later refill can waste slots re-attempting known-dead
  addresses instead of reaching fresh candidates from the (large) known pool.
- **Net effect**: it doesn't matter how many candidates DHT/tracker/PEX hand over - the
  connection layer only ever actually *uses* about `MAX_CONNECTIONS` per external trigger,
  the rest sit idle in `knownAddresses`. This is why 275 known DHT peers produced 1
  connection, and it would equally undercut the tracker-concurrency item below (more
  candidate addresses hitting the same bottleneck, not more actual connections) - so this
  jumps ahead of that item; confirmed with the user (2026-09-06) as the next thing to fix.
  **Done (2026-09-06)** - `fillConnections()` now excludes a new permanent-for-the-session
  `failedAddresses` set (populated by `attemptConnect()`'s own catch block) alongside
  currently-connected addresses, and both `attemptConnect()`'s failure path and
  `PeerListener.onDisconnected()` call `fillConnections()` again, so a freed slot reaches a
  fresh candidate immediately rather than waiting for the next external batch.
  - **Caused a real production `OutOfMemoryError` within hours of shipping, fixed the same
    day** - see `design_docs/0017`'s own same-day correction. The refill-on-failure trigger
    above combined with `fillConnections()`'s old `connections.size()`-based slot check (which
    never counted in-flight attempts) let a burst of near-simultaneous failures each spawn up
    to `MAX_CONNECTIONS` more attempts independently - an uncontrolled cascade, not the small
    bounded overshoot that check's own comment had accepted. Fixed with a `Semaphore
    connectionSlots`, acquired atomically per attempt (outbound *and* inbound - the latter had
    its own separate, equally unaware size check) and released on failure/disconnect, so the
    total in-flight-or-established count structurally can't exceed `MAX_CONNECTIONS` no matter
    how many threads race to refill at once.
  - **That fix alone wasn't sufficient - a second bug, found the same day on the very next
    real run**: 0 connected peers despite a healthy tracker and DHT genuinely finding peers;
    logs showed the *same* address attempted over a dozen times within 24ms. `connectionSlots`
    bounded the total, but didn't stop several concurrent `fillConnections()` calls from each
    independently picking the *same* untried candidate before any of them had claimed it -
    wasting the budget on one address instead of spreading across the pool. Fixed with a
    second set, `inFlightAddresses`, claimed atomically at selection time via `Set.add()`'s
    own return value. `TorrentSessionTest`'s regression test was renamed
    (`neverDuplicatesOrExceedsMaxConnectionsEvenUnderABurstOfFailures`) and strengthened to
    assert every one of 60 candidates is attempted *exactly* once, not just that the peak
    stays under 30. See `design_docs/0017`'s own second same-day correction.
  - **Retry a failed peer after a cooldown** (**done 2026-10-06**, see the section at the end of
    this file) - raised and deliberately deferred while scoping
    the fix above: `failedAddresses` exclusion is currently permanent for the whole session,
    never retried, confirmed with the user as the simpler option over a
    timestamp-per-address/expiry mechanism. Real swarms do have transient failures (NAT
    timing, a peer briefly offline) that a cooldown-based retry would eventually recover from
    and this doesn't - worth revisiting if evidence shows it actually matters in practice,
    now that DHT/tracker/PEX keep the candidate pool large and continuously refreshed anyway.

**Confirmed root cause #3 (2026-09-06)**: a qBittorrent trackers-tab screenshot for
the same torrent shows tiers 0, 2, 3, 4, 6, 7, 8, and 12 *all* independently
"Working," each with its own distinct, non-duplicate seed/peer/leech count (e.g.
397/230/174 for tracker.renfei.net vs. 200/309/139 for opentrackr) - proving
qBittorrent/libtorrent does not implement strict "stop at the first working tracker"
BEP 12 fallback the way `MultiTrackerClient` (design_docs/0022) does. It announces to
every reachable tracker independently, every cycle, and aggregates - the same
concurrent-sources-not-fallback-chain pattern as the DHT item above, just applied to
trackers. Raises this item's priority: it's not just "maybe diminishing returns" (the
original open question), it's a confirmed real contributor for this torrent
specifically. Sequencing decision (2026-09-06): land the DHT-concurrency work first,
then revisit this as a follow-up rather than bundling both into one change.
  **Done (2026-09-06)** - see `design_docs/0022`'s own 2026-09-06 revision:
  `MultiTrackerClient.announce()` now announces to every configured tracker concurrently
  on every call (virtual-thread-per-task, same pattern `TorrentEngine.raceOneRound()`
  already used for magnet peer racing), aggregating a deduplicated union of peers and the
  minimum interval among the successes - not BEP 12 tier fallback (stop at the first
  success) any more. Considered and explicitly deferred: giving each tracker its own
  independently-timed schedule (the same shape `discoverPeersViaDht()` uses for DHT) -
  correctly bigger scope and risk than confirmed with the user was worth taking on the same
  night as the DHT/connection-layer fixes above; kept the simpler shared-cycle model
  instead. **Verified (2026-09-06)**: the same real torrent (21 declared trackers, 1 working
  before this fix) now shows 9 trackers `WORKING` - the rest are genuinely dead (matching the
  qBittorrent screenshot's own "Host not found"/"timed out"/"Forbidden" trackers), not a
  regression.
  - ~~**UI idea, still open** (2026-09-06, from a qBittorrent screenshot): qBittorrent's own
    trackers tab also lists DHT/PeX/LSD as rows alongside real trackers, each with its own
    peer/seed/leech counts. Worth considering a similar reshape here - a summary panel
    (aggregate counts, mirroring the current collapsed "N trackers working" line) plus a
    new detail view listing every individual tracker's own live seeders/leechers/peers
    (data already captured in `TrackerStatus` - see `design_docs/0031` - just never
    surfaced for a working tracker today, only hidden in a tooltip on non-working ones).
    More trackers now show real WORKING status (not perpetual UNKNOWN) after the fix above,
    so this UI gap is more visible/valuable to close than before.~~ **Done (2026-09-12)** -
    see `design_docs/0073`. A dialog, not a summary panel on the main tab - the main tab
    stays exactly as simple as before; zero backend changes, both halves computed/displayed
    entirely client-side from data already delivered by the existing `/trackers`/`/peers`
    endpoints.
  - **Per-tracker independent scheduling** - the more-correct alternative deferred above.
    Each tracker on its own interval (matching what it actually reports), architecturally
    the same shape as `discoverPeersViaDht()`, but a substantially bigger change:
    `MultiTrackerClient` would own scheduling and push peers back asynchronously instead of
    `TorrentSession` calling a synchronous `announce()`; STARTED/STOPPED/COMPLETED event
    fanout across independently-scheduled trackers needs real design; most of
    `TorrentSessionTest`'s tracker-related coverage (built around one synchronous
    `reannounce()` cycle) would need rethinking, not just renaming. Worth revisiting if the
    shared-cycle model's soft politeness cost (some trackers polled more often than their
    own stated interval) turns out to matter in practice.
- DHT routing-table sparseness — see the existing item below (21 vs. 379 node case).
  Revisit as part of this investigation: a sparse table would compound the item above.
- ~~No LSD implementation — see the existing item below.~~ **Done (2026-09-09)** — see
  `design_docs/0062`.

- **DHT service status doesn't distinguish "healthy" from "bootstrapped but sparse."** —
  **Done (2026-09-01)**, see `design_docs/0059`'s own DEGRADED-state addendum:
  `TorrentEngine.serviceStatuses()` now reports `DEGRADED` (not `RUNNING`) whenever
  `DhtNode.isDegraded()` - the routing table has fewer than `MIN_HEALTHY_NODE_COUNT` (8) known
  nodes, the same threshold `refreshRoutingTable()` already uses to decide "still too sparse."
  Was: `TorrentEngine`'s DHT service status ([[0059-service-status]]) reported `RUNNING` as soon
  as `dhtNode != null` (construction succeeded), with no distinction from "enabled, but the
  routing table has stayed tiny ever since" - a real, now twice-observed state (design_docs/
  0028's "port 6881" debugging trail, and again 2026-08-30: 21 DHT nodes known vs. qBittorrent's
  379 on the same network).
  - **Root cause confirmed for one real case (2026-08-30)**: a dev machine's DHT node stayed at
    0-ish known nodes indefinitely (over a minute post-startup) while running via `mvn quarkus:dev`
    in IntelliJ, blocking every trackerless magnet's metadata fetch (`0 peer(s) tried` - DHT
    lookup had nothing to try). Diagnosed by sending a raw KRPC `ping` directly to two of the
    three hardcoded bootstrap hosts (`Bootstrap.DEFAULT_HOSTS`) on UDP port 6881 - both timed
    out with no response, while plain outbound UDP to unrelated hosts/ports (NTP, DNS) worked
    fine, isolating the block to port 6881 specifically (`DhtNode` reuses `ourListenPort`,
    default 6881, for its UDP socket too). **Confirmed fixed** by setting
    `grimtorrenter.listen-port=7881` in `application.properties` and restarting - DHT reached 16
    nodes and the same magnet found 9 peers. Router/ISP traffic-shaping specifically targeting
    port 6881 (BitTorrent's well-known default) is a plausible, fairly common explanation.
    Worth eventually surfacing as a hint somewhere a user would see it (a Services page tooltip,
    or a note next to the DHT status) when node count stays near zero for a while - "try a
    non-default listen port" is a cheap, high-value troubleshooting step that's currently
    undiscoverable without exactly this kind of manual investigation.
  - **The 21-vs-379 node-count gap itself is now addressed** (2026-08-30): periodic bucket
    refresh plus a real ping-then-evict replacement policy, see
    design_docs/0028's own 2026-08-30 addendum. The `DEGRADED`-state idea above is still open
    (a low count is no longer expected to persist indefinitely, but the status endpoint still
    doesn't distinguish "still filling in" from "genuinely stuck").
- ~~**No LSD (Local Service Discovery, BEP 14)** - noticed via the same 2026-08-30 comparison
  (qBittorrent reports DHT/PEX/LSD all active; GrimTorrenter has no LSD implementation at
  all). Only ever finds same-LAN peers, so it's a minor contributor to peer-count gaps at
  best, not a priority on its own - noted for completeness alongside the DHT item above.~~
  **Done (2026-09-09)** - see `design_docs/0062`. Picked up as the last remaining
  peer-discovery item, ahead of the queued style-guide/usability pass in `style/`.
- ~~Multi-select on the torrent list — checkboxes (or shift/ctrl-click) to select several rows
  at once, then bulk Pause/Resume/Remove across the selection, rather than one row (or the
  existing global Pause all/Resume all) at a time.~~ **Done (2026-10-02)** - see
  `design_docs/0083`. The guide's Label action, selection
  summary panel and remaining shortcuts were all added the same day (see that doc's addenda).
- UI themes — user-selectable themes beyond the current light/dark split. Unscoped: how many,
  whether custom/user-defined, how they interact with the existing manual System/Light/Dark
  switcher (design_docs/0032's addendum).
- ~~Roll the blueprint registration-mark corner treatment out to other panels/cards
  app-wide.~~ **Done for Events/Services (2026-09-05)** — see `design_docs/0045`'s own
  2026-09-05 addendum. Torrent list and torrent-detail deliberately excluded, not deferred:
  the torrent list's full-bleed layout is load-bearing for the docked detail panel
  (`design_docs/0043`), and both are dense multi-column/data views where the guide's own
  "density is respect" principle argues against a narrower framed treatment.

## Retry failed peer addresses after a backoff (2026-09-21)

~~`TorrentSession.failedAddresses` excludes an address for the rest of the session once a connect
attempt fails (`design_docs/0017`, `0036`). That is deliberate - it stops time being spent
re-trying peers that already failed, so the slot goes to a different candidate - and is left
as is. Possible refinement if the candidate pool ever runs dry on a long-lived torrent: allow a
retry after a long, growing backoff (e.g. 30 min+), only when no fresh candidates remain.
Not a commitment; revisit with evidence.~~ **Done (2026-10-06)** - the evidence arrived: a torrent
with 2,300 seeders sat at zero peers behind a VPN once its candidates had each failed once. A
5-minute backoff doubling to 2 hours, untried candidates always first. See `design_docs/0017`'s
2026-10-06 revision.

## Working behind a VPN (2026-10-06)

A VPN without port forwarding (NordVPN, for one) means no incoming connections, ever. Faster
dialling and the retry above make that case workable; still open:

- ~~The Health page's "no incoming connections" hint and the README should mention a VPN, not
  only an unforwarded port.~~ **Done (2026-10-10).**
- Using a forwarded port from a VPN that offers one (Proton VPN, PIA, AirVPN): the port is
  usually assigned by the provider (NAT-PMP or its own API), so the listen port would have to be
  changeable while running. In Docker the common setup is a VPN container such as gluetun that
  obtains the port and hands it over - much smaller than a built-in NAT-PMP client. Overlaps the
  automatic port mapping item above.
- BEP 55 hole punching, so two firewalled peers can connect. Large; post-beta.
- Re-announcing early when a torrent has few peers, within what each tracker allows.
- **A VPN on the Docker host can cut the container off entirely** (found 2026-10-15). With NordVPN
  connected on the server, the container on Docker's default bridge network reached nothing (every
  tracker failed, no peers), while the host itself reached ordinary websites - forwarded traffic
  from the bridge was not getting through the VPN. `network_mode: host` fixed it: the same Ubuntu
  ISO then had 24 peers (21 from DHT, 3 from PEX, all outbound) and 155 MB within about two minutes,
  with the Health page correctly showing no incoming connections. Meanwhile the app's Health page
  read `OK` and tracker errors said only "failed". All three follow-ups done the same day
  (tracker error reasons, a Health trackers check, a README section) - see `design_docs/0089`.
  ~~Still open: whether a VPN container such as gluetun works as the alternative.~~ It does - see below.
- **Investigate gluetun support** (added 2026-10-17). Two parts, the second depending on the first:
  1. ~~*Does it work as-is?*~~ **Done (2026-10-21):** yes, with NordVPN over WireGuard - trackers
     working, DHT, 15 peers, health check and web UI fine; PEX/LSD not checked individually. README
     section and `design_docs/0104`. Original plan: Run GrimTorrenter with `network_mode: "service:gluetun"` behind a
     gluetun container (e.g. with NordVPN). Check trackers, DHT, PEX and LSD (LSD multicast likely
     won't cross the tunnel), the Health page, and how the web UI port is published (on gluetun,
     not on GrimTorrenter). Outcome: a README section with a working `docker-compose.yml`, or a
     documented reason it doesn't work.
  2. *Forwarded port* (Proton VPN, PIA, AirVPN through gluetun's port forwarding). gluetun writes
     the assigned port to a file and/or exposes it on its control server
     (`/v1/openvpn/portforwarded`), and it can change on reconnect. Needs the listen port to be
     changeable while running, which it isn't today (PeerServer, the µTP socket, DHT and every
     tracker announce all take it once at startup). Options: watch gluetun's port file, poll its
     control server, or a setting plus a restart. Write a design doc first; it overlaps the
     automatic port mapping item above. Likely post-beta; part 1 decides what the README says.

## Deployed instance: no tracker answering, DNS failing (reported 2026-12-29)

Seen on the Docker deployment behind gluetun (`design_docs/0104`). The Engine page read "The
engine is running. Something below is worth a look." with the Trackers check at "Worth a look":
none of the 10 trackers in use answering, latest error `Could not resolve UDP tracker host
'tracker.opentrackr.org'`.

**Likely cause (2026-12-29):** gluetun had been restarted while GrimTorrenter kept running, so
the container was left on the old, dead network namespace. Restarting GrimTorrenter fixed it,
which supports this. Nothing was captured from inside the container beforehand, so it is not
proven, but it fits the lookup failure and is the known behaviour of
`network_mode: "service:gluetun"`. The checks below are for confirming it if it happens again;
the follow-ups under "dead-namespace case" are the ones that now matter.

To record the next time it happens, before restarting anything:
- Are torrents still transferring, and does DHT still have nodes (Engine page)? If yes, only
  DNS is broken; if no, the container has no network at all.
- Was the gluetun container restarted or recreated while GrimTorrenter kept running? With
  `network_mode: "service:gluetun"` a container keeps the old, dead network namespace until it
  is restarted too. The README already says to recreate the two together; this would be the
  same thing happening without anyone running a command (a gluetun auto-update or crash).
- `docker exec` into the container and resolve a name; note gluetun's own log around that time.
- Does it clear without a restart, and after how long?

**Compose file fix (2026-12-29): first level done in the README, not yet tested.** The tests
below are also listed, in short, under "Beta readiness", gluetun.
- Done: `restart: true` on GrimTorrenter's `depends_on: gluetun` in the README example, the
  note under it rewritten, and `design_docs/0104` revised. Needs Docker Compose 2.17+.
- Done on the deployment (2026-12-29): `restart: true` added, plus `healthcheck: start_period:
  2m` on gluetun, which it needed because the VPN takes about a minute to connect (now in the
  README too).
- Still to do there: test it the
  way the outage happened - let the automatic updater replace gluetun (or trigger it by hand)
  and see whether GrimTorrenter comes back with trackers answering. `restart: true` only acts
  on restarts Compose performs, so an updater that replaces the container through the Docker
  API may not be covered; that test is what tells us.
- Also test `docker compose restart gluetun` and `docker restart gluetun`. The first should be
  covered, the second is expected not to be.
- If the updater case is not covered, choose between a watchdog container that restarts an
  unhealthy GrimTorrenter (needs the Docker socket) and the app exiting when it has no network
  (needs a design doc). Either needs a healthcheck that can tell a dead network from a live
  one; the image's current one only asks the app's own `/api/system/healthz`.

Depending on the answer:
- If it is the dead-namespace case: nothing in the app can repair it, but the Trackers check
  could say so. When every lookup fails and DHT has no nodes, name it ("this container has no
  working network - if it shares another container's network, restart it") instead of the
  general firewall/VPN hint. A compose `healthcheck` plus a restart policy that follows
  gluetun's health belongs in the README section.
- If only DNS failed while peers kept working: check how long the JVM caches a failed lookup
  and whether the tracker retry ever asks again, and whether the Engine page should separate
  "trackers not answering" from "names not resolving".
- Either way, decide whether this should reach the Inbox. Today it is an Engine-page check
  only; the attention list raises a HEALTH item for FAILED checks, and this one is a WARNING
  (`design_docs/0110`).
