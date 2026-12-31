# 0108 - UI rebuild: structure, identity and component library

Status: Accepted (2026-12-28), including the component library. Nothing is built. Supersedes the frontend design in
[[0020-frontend-torrent-dashboard]], [[0032-style-guide-and-primeng-theme]],
[[0043-app-shell-and-filtering]] and [[0044-torrent-detail-drawer]] once built; revises
[[0106-stay-on-angular-21-and-primeng-21]]. Applies
[[0071-thin-frontend-as-a-standing-consideration]] and
[[0051-stability-as-a-standing-consideration]].

## Problem

- PrimeNG is commercially licensed from v22 (0106), which doesn't fit an AGPL project, and staying
  on v21 pins Angular at 21.
- The user doesn't like the current UI: its palette and overall design, and that it starts from
  the look of a conventional torrent client (a multi-column table with a detail panel).
- It should work on a phone eventually. The current table-and-drawer layout doesn't.

## Decision

The frontend is rebuilt. Angular stays. The backend and its REST/WebSocket surface stay, with the
additions listed under "What the server has to add".

Mocks of every screen, desktop and phone, are on a design canvas:
https://claude.ai/artifact/QuoPWSha7Y9zTYBwUjj6XH (private to the user). They use invented sample
data and are the reference for layout and wording, not for exact figures.

### Structure

| Place | Job |
|---|---|
| Inbox (home) | What needs the user, what finished today, and a one-line summary of everything healthy |
| Library | Every torrent: search, sort, state and label filters, bulk actions |
| Torrent page | One torrent: its state, the reason, the actions, then detail |
| Engine | Throughput over time, service health, peer sources, resource headroom |
| Activity | The library event log ([[0055-library-events]]), grouped by day |
| Settings | The current sections regrouped: Speed, Seeding, Connection, Privacy, Adding torrents, Access, Activity log, Appearance |

"Add torrent" is reachable from every page and takes several files and magnets at once, with a
label and "add paused" ([[0107-qbittorrent-compatible-api]] slice 1 already built both on the
native API).

On a phone the navigation is a bottom bar (Inbox, Library, Engine, More), and the torrent page
splits its detail (peer sources, files, peers, speed) into sub-screens instead of one long page.

### Principles

1. **The inbox raises outcomes, never causes.** An item appears only when an outcome is at risk: a
   torrent isn't progressing, can't seed, its data is missing, or something added didn't arrive.
   A failing tracker is normal and never raises an item on its own; it appears as the reason
   inside an item that exists for another reason, and on the torrent and Engine pages.
2. **An environment condition is reported once, not per torrent.** "No peer has connected in" (a
   VPN without port forwarding) is one engine-level item, not an error on every seeding torrent.
   The user can mark it "expected here", which demotes it to a line on the Engine page. A seedbox
   owner doesn't, so for them it stays in the inbox. No "seedbox mode" setting.
3. **One status sentence per torrent in the Library**, not columns ("Downloading at 6.2 MiB/s from
   22 peers. 12 minutes left."). Sorting does the job that scanning a column did.
4. **The server sends the judgement as data; the client chooses the words.** State, a single
   reason from a closed documented set (as `etaStatus` already is, [[0102-server-side-transfer-rates-eta-and-history]]),
   since-when and the numbers come from the server. The client maps them to a sentence, a table
   row or a badge, with no thresholds or timers of its own. A conventional table view later is
   then a UI concern only. Health messages stay server-written text ([[0086-health-page-and-healthcheck]]):
   they are open-ended diagnostics only ever shown as text.
5. **The torrent has a full page with a real URL, not a drawer.** It is the only form that works
   on a phone. The list is no longer visible beside it on a wide screen.

### Visual identity: "Night watch"

- Dark by default, with a light counterpart (mocked for the Inbox, Engine and Torrent pages and
  the phone Inbox): cool pale ground, white surfaces, a darker blue for actions, dark amber for
  things that need the user, dark green for healthy states and upload.
- Blue for anything pressable and for download. Amber only for things that need the user. A soft
  mint for healthy states and upload.
- Sans-serif throughout: Bricolage Grotesque for headlines and the wordmark, Instrument Sans for
  text, JetBrains Mono for figures.
- Medium rounded corners, plain cards, no decoration.
- Mark: a skull, as a nod to the name. The skull with a scythe at large sizes (login, README), the
  plain skull at small sizes (header, favicon).

Exact colour values are in the mocks. They become design tokens when the build starts.

### Component library: spartan/ui

Brain (`@spartan-ng/brain`, npm) supplies unstyled accessible behaviour; Helm, the styled layer,
is copied into this repo by its CLI and edited here.

- The visible layer is this project's own source, so there is no vendor theme to fight (the
  recurring cost in 0032) and a licence change upstream can't take it away.
- Checked 2026-12-28 against the repository: MIT; `@spartan-ng/brain` 1.11.3 peers on
  `@angular/core`, `common`, `forms` and `cdk` `>=21.0.0 <23.0.0`, and on `tailwindcss` `>=4.0.0`.
  So it works on Angular 21 now and allows the move to 22.
- Costs: Tailwind replaces the SCSS approach; the library reached 1.0 only in June 2026, and
  Thoughtworks' November 2026 radar notes rough edges updating copied components through the CLI.

Confirmed by the user (2026-12-28). Fallback if it disappoints once real screens are built:
Angular Material with the CDK, restyled as far as its tokens allow.

### Replacing the old UI

The new frontend replaces the current one in a single step; the two do not ship side by side.
There are no users yet, so nothing needs a migration path or a way back. The PrimeNG frontend is
retired with it.

## Build progress

- **Stage 1, foundation (2026-12-28):** Tailwind, spartan/ui, tokens, marks, the old UI removed.
  See [[0109-design-tokens-and-theming-for-the-rebuilt-ui]]. Built and run by the user.
- **Stage 2, shell (2026-12-28, built and run by the user):** `Shell` is the parent route of every
  place and draws the header and, below the `md` width, a bottom bar in place of the header's
  navigation; the login page is a sibling route, so it renders without it. `authGuard` runs on
  entering the shell and on every move between its children (`canActivateChild`), as it did per
  route before. The current place is marked with `aria-current="page"` and styled from that, so
  the visual state and the accessible state can't disagree. Places not built yet show a
  placeholder page. The Library is the home page and the Inbox is absent from the navigation
  until it exists. Logging out lives in a small `SessionService` used by the header and the
  phone's More page.
- **Stage 3, Library (2026-12-28, built and run by the user):**
  - `shared/torrent-sentence.ts` maps a torrent to its one sentence and a tone. It is wording
    only: a switch over the server's `state` and `etaStatus` and the server's numbers, with no
    thresholds, timers or inferred states. Sentences are limited to what the API sends today, so
    "stalled for 3 hours" waits on the since-when field in `TODO.md`.
  - Search, state group, label and sort run in the browser over the list the WebSocket already
    keeps current (`library/library-filter.ts`), as the old UI did. The groups are the server's
    states; every state falls in exactly one. There is no "needs you" group, because that
    judgement is the server's to make and it does not send it yet. "Errors" (the ERROR state)
    stands in until it does.
  - Sort orders each read in their natural direction (newest, A to Z, largest, fastest); there
    is no direction toggle. Ties fall back to name, so idle rows do not shuffle on each update.
  - What the Library shows (`LibraryView`) lives in a root service so it survives opening a
    torrent and coming back. It is in memory only and resets on reload.
  - Not in this stage: selecting rows and bulk actions (pause, resume, remove, label). They
    will use the command layer stage 4 added.
  - Stability: the list is rendered in full, with `content-visibility: auto` on each row so the
    browser skips layout and paint for rows off screen. That keeps thousands of rows cheap
    without a virtual scroller, which needs fixed row heights these rows don't have. The row
    count in the DOM still grows with the library; server-side paging stays parked in `TODO.md`.
    Each row's sentence is worked out once per list change in a `computed`, not per render.
- **Stage 4, Torrent page (2026-12-28, built and run by the user):**
  - `/torrents/:infoHash` is a full page. The torrent comes from the list the WebSocket already
    keeps current, so the heading, sentence and figures need no request of their own. Trackers,
    files and peers are fetched by their own sections and polled only while the page is open
    (as in [[0031-torrent-detail-endpoints]]); leaving the page ends the polls.
  - `services/torrent-commands.ts` (root) is the one command layer: each action with the message
    it shows on failure. It replaces the old list-scoped `TorrentCommands`, which needed
    PrimeNG's message and confirmation services. The in-flight record stays in
    `TorrentActionsService`. Which actions are offered follows the same rules as the old menu.
  - Messages use one toaster in the root component, told the resolved theme by `ThemeService`.
  - Removing with the files asks first, in an alert dialog; removing and keeping the files does
    not, as before.
  - "Where peers come from" lists trackers with DHT and local discovery. A tracker that is not
    answering is shown muted, never amber (principle 1).
  - Peers and files each show a handful with "Show all", so a torrent with hundreds of peers or
    thousands of files does not draw them all by default. The lists are still fetched whole.
  - Second part:
    - Labels are changed in place: each toggle saves at once, with the whole label list in the
      request and the updated torrent in the response ([[0077-labels]]).
    - The torrent's speed, connection and seeding limits are one form, closed until asked for
      so a visit costs no request for limits it never looks at. Both overrides save together.
    - The piece map groups pieces into at most 240 cells, so its size is fixed whatever the
      torrent. It is shown, and polled, only while the torrent is incomplete.
    - `shared/transfer-chart` draws download and upload over time; upload is dashed so the two
      differ by more than colour. Pointing at it, or focusing it and using the arrow
      keys, reads one interval's figures; "Show as a table" lists them all (added with the
      loose ends, below).
    - The Library has a checkbox per row and a bar of bulk actions (pause, resume, remove). A
      bulk action applies only to ticked rows that are on screen, and sends its requests four
      at a time with one message for any failures, so selecting a whole library neither opens
      hundreds of connections nor stacks hundreds of messages.
    - Not rebuilt: the old tracker details dialog (bulk labelling was added with the loose
      ends, below).
- **Stage 5, Add torrents (2026-12-28, built and run by the user):**
  - `/add` is a page, not a field in a toolbar: any number of `.torrent` files (chosen or
    dropped anywhere on the page) and any number of magnet links, one per line, listed under
    "Ready to add" before anything is sent.
  - The list previews the input, not the torrents. A file shows its name only: reading its
    size and contents would put a second copy of the server's parser in the browser (0071).
    Magnet lines are classified in `add-page/magnet-lines.ts` (to add, already in the library,
    repeated, not a magnet), which is input checking; the server still decides validity.
  - The mock's "Add paused" and "Needs 9.4 GiB, 412 GB is free" are left out: the add endpoints
    take no options and return nothing before adding. A label is applied with a second request
    per new torrent. Server support for these is in `TODO.md`.
  - **Addendum (2026-12-31): "Add paused" is built, and the label goes in the add request.**
    The add endpoints have taken `labelId` and `stopped` since [[0107-qbittorrent-compatible-api]]
    (slice 1); the page now sends both and the second request is gone. A new torrent is never
    visible without its label or started when it was meant to wait, and another client gets
    the same result from one call (0071). One behaviour change: a label deleted elsewhere
    between opening the page and pressing Add used to leave the torrent added without it; now
    the server refuses that add and the row shows its reason. No server change. No stability
    implication: one request per torrent where there were two. The size and free-space line
    is still left out.
  - Requests go out three at a time. Full success returns to the Library; anything refused
    stays listed with the server's reason.
  - `MagnetFailureNotifier`, started by the Shell, reports a magnet that gives up later, on
    whatever page the user is on. It replaces the same logic in the old add controller.
  - Dropped from the old UI: pasting anywhere on the list page, and the single paste field
    with its echo strip (`add-state.ts`, deleted). The header's Add torrent button is the way in.
  - Stability: staged files are held as browser `File` references, not read into memory, until
    each is uploaded.
- **Stage 6, Engine (2026-12-28, built and run by the user):**
  - `/engine` opens with one sentence from the health report's overall status, then live
    figures, throughput over time, every health check, headroom and recent events.
  - The health checks are the server's report as it stands ([[0086-health-page-and-healthcheck]]): its
    states and its messages, grouped as it groups them. The browser only names groups and
    checks (`engine-page/health-labels.ts`). WARNING is amber, FAILED red, INFO has no state
    word. Incoming connections stay as the server reports them, which is INFO when none have
    been seen, so a VPN without port forwarding does not turn the page amber.
  - Live rates and limits come from the "transfer" WebSocket message; a tile is amber only
    while a limit is holding traffic back.
  - Left out because nothing reports them yet: engine-wide peer count and where peers came
    from, open files, uTP share. These stay in `TODO.md`. Summing peers over the torrent list
    in the browser was not done, since that is the server's figure to give.
  - "What happened recently" shows events delivered over the WebSocket since the tab opened;
    the stored history is the Activity page's (stage 7).
  - Stability: four polls (health 15 s, usage 5 s, disk 30 s, history by window), all stopped
    on leaving the page, each skipping a failed tick.
- **Stage 7, Activity and Settings (2026-12-28, built and run by the user):**
  - Activity loads the stored history once and merges in events pushed over the WebSocket, each
    shown once, so it stays current without polling. Events are grouped by the viewer's local
    day and filtered by kind (`activity-page/activity-days.ts`). A failing tracker is not a
    "problem" (principle 1). Only the newest 100 are drawn until more are asked for.
  - Settings is generated from one declarative list (`settings-page/settings-fields.ts`): a new
    setting is one entry. The form's values are laid over the last settings the server sent
    and the whole object is saved, so a setting the page does not declare is sent back
    unchanged, never dropped. The server stays the authority on ranges; the page checks
    minimums and three rules whose fix is on the page (blocklist source, proxy host and port,
    a password before requiring one).
  - One Save for every group, in a bar that says when there are unsaved changes. Leaving with
    unsaved changes asks first. The theme previews as chosen and is put back if not saved.
  - Things that act at once sit apart from Save and say so: the app password and API keys, the
    proxy password and test, the blocklist reload. Their status polls run only while their
    group is open.
  - The on/off switch is a native checkbox with `role="switch"`, styled in `styles.css`, not
    the Helm switch: it is a larger target and keeps the browser's form behaviour.
  - With this stage every place has its real page; the placeholder page is deleted.
- **Stage 8, Inbox (2026-12-28, built and run by the user):**
  - The server now decides what needs attention; see
    [[0110-server-decided-attention-list]] for the rules, the API and what is deferred.
  - `/inbox` is the home page. It words each of the server's items and offers the action that
    fits; it applies no thresholds and keeps no timers. The list arrives as the `attention`
    WebSocket message, so the page and the count beside "Inbox" in the header and phone bar
    are live with no request of their own.
  - The phone bar is now Inbox, Library, Engine, More, as designed.
  - The Library's "Errors" group stays as it is: it is the server's ERROR state, not the
    attention list.
- **Loose ends (2026-12-28, built and run by the user):**
  - A footer on every page carries the version and the source link the licence requires
    (`SOURCE_URL` in `shell/shell.ts`). The old footer's rates are in the header and its
    free space and memory are on the Engine page.
  - Fonts are bundled and `favicon.ico` is the new mark ([[0109-design-tokens-and-theming-for-the-rebuilt-ui]]).
  - The Library's action bar has "Labels": each label is a toggle that is on, off or "some"
    for the selection, and one press puts it on, or takes it off, every selected torrent.
    Requests go four at a time like the other bulk actions.
  - The speed graph has its pointer and keyboard readout and a table of every value.
  - Trackers and peers as dense tables (2026-12-28, built and checked by the user on a wide
    screen and a phone; decided with the
    user after a first version with a "Details" button per tracker made the section very
    long). These two sections are for someone who already knows what a tracker and a peer
    are, so they are the exception to "a sentence, not a grid": one line per tracker (source,
    status, where "Not answering" opens the server's reason on a line below, seeders, downloaders, peers given, last asked, asks again, tier)
    and one per peer (address and port, status, rates, how much it has and how much of what
    you need, totals, how it was found, transport). The peers table shows 10 before "Show
    all". On a narrow screen each table scrolls sideways inside its card. Everything else on
    the torrent page keeps the plain wording. Wording is in `torrent-page/tracker-facts.ts`.
  - Removed: the `/foundation` check page, and helpers nothing used any more (`shared/cap`,
    `shared/file-name`, `shared/format-eta.pipe`, `services/dht.service`).

## What the server has to add

Parked in `TODO.md` ("UI rebuild: backend support..."), each needing its own design doc:

- A server-decided list of attention items, sent as a kind plus fields.
- Since-when for a torrent's current state; peers currently uploaded to; the seeding limit that
  will stop a torrent and progress towards it.
- A persisted "last incoming connection" time, the evidence-based "no incoming connections" item,
  and the stored "expected here" acknowledgement.
- Seeding effectiveness for the Engine page (upload over 7 days, torrents that uploaded nothing).
- Possibly: open file handles, uTP connection count, engine-wide peer-source totals, a pre-add
  preview (size, already present), the source of an event (which API key, the user, the watch
  folder), and server-side paging and filtering for the Library.

## Alternatives considered

- **Optimus UI, the MIT fork of PrimeNG** (0106's plan) - keeps the imports nearly as they are, but
  also keeps the look and the styling fights, and the user wants a different design.
- **No component library, Angular CDK or Angular Aria only** - full control, but form controls,
  dialogs and toasts would be written here. Rejected by the user: a library should supply the
  plumbing.
- **Angular Material or NG-ZORRO** - mature and MIT, but each brings a strong look of its own to
  override. Material is kept as the fallback.
- **Leaving Angular for Svelte or Solid** - viable because the frontend is thin, but rewrites the
  services, auth handling and tests that aren't the problem. The user knows Angular and keeps it.
- **An engine console as the home page** - mocked alongside the inbox. Kept as the Engine page: the
  inbox answers "do I need to do anything" first and stacks naturally on a phone.
- **Server-written status sentences** - first proposed, then dropped for principle 4.
- **Identity options "Ledger" (light, serif) and "Signal" (light, rounded, green)** - mocked; the
  user chose Night watch.

## Stability ([[0051-stability-as-a-standing-consideration]])

- The Library loads as the user scrolls instead of rendering every torrent. Until the server pages
  and filters, the client still holds the full list in memory as it does today, so this bounds
  DOM size, not memory.
- Attention items and acknowledgements are small server-side state; their bounds, persistence and
  cleanup belong to their own design docs.
- Sentence mapping is a pure function of fields the client already has: no timers, polling or
  retained history are added on the client.
- The library choice has no runtime resource implication. Copied Helm components are a
  maintenance cost: upstream fixes are pulled in by hand.

## Thin frontend ([[0071-thin-frontend-as-a-standing-consideration]])

Principle 4 sets the line. What a second client would have to recreate is a wording table over
closed sets of states and reasons, and layout. What it must not have to recreate is deciding that
a torrent is stalled, why, for how long, or whether that deserves attention.

## Not decided yet

- Screens listed in the mocks but not drawn (the phone label filter and torrent sub-screens, the
  Settings sections other than Speed and Seeding) follow the pattern of the drawn ones and are
  iterated on as they are built.
- The login screen. One exists today for the optional single password
  ([[0061-authentication]]); its redesign, and any move to user accounts, is left for later.
- When to move to Angular 22 (0106): possible once PrimeNG is gone, which also removes the
  `undici` override.
