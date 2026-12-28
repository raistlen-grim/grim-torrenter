# 0107 - A qBittorrent-compatible API for Sonarr, Radarr and Scryer

Status: Accepted (2026-12-09). Open questions 1-4 were decided with the user the same day, all as
proposed (see "Resolved questions"). Revised 2026-12-10 after checking Sonarr's, Radarr's and Scryer's source (see
"Changes from the source check"). The two questions the Scryer check raised were decided with the
user on 2026-12-10, both as proposed (see "Resolved questions"). Builds on
[[0061-authentication]], [[0077-labels]], [[0054-seeding-limits]], [[0070-pending-magnet-as-first-class-torrent]],
[[0093-cross-site-protection-and-failure-isolation]] and [[0090-untrusted-input-bounds]]. Applies
[[0051-stability-as-a-standing-consideration]] and [[0071-thin-frontend-as-a-standing-consideration]].

## Context

The user wants Sonarr, Radarr and Scryer to be able to use GrimTorrenter as a download client.
The request was for an "NZBGet-like API". That turned out to be the wrong model:

- **NZBGet is a Usenet client.** An *arr app only sends an NZBGet-type client `.nzb` files from
  Usenet indexers. It never sends one a torrent.
- **The *arr apps reach torrent clients through per-client integrations.** The most widely
  used is **qBittorrent's WebUI API** (`/api/v2`). Third-party tools that want torrents from the
  *arr apps (rdt-client, Decypharr and other debrid bridges) present themselves as qBittorrent.
- **Weaver** (scryer-media, the same team as Scryer) is the closest example. It's a Usenet
  downloader that added torrents in 0.17, and it exposes two APIs: NZBGet-compatible
  (`/jsonrpc`, `/xmlrpc`) for Usenet jobs and qBittorrent-compatible (`/api/v2`) for torrents.
  Each API lists only its own kind of job. That's where "NZBGet-like" comes from; only the
  qBittorrent half applies to a torrent client.

The *arr apps already have a no-code option, **Torrent Blackhole**. They drop `.torrent` files
into a folder, which the watch folder ([[0056-watch-folder]]) picks up. But they can't see
progress, can't remove a finished torrent, and have to guess when a download is done. A real
download-client integration gives them all three.

## Decision

**Add a qBittorrent-compatible API under `/api/v2`, implementing only the subset the *arr apps
(and close relatives such as Prowlarr and nzb360) use.** It's a translation layer over the
existing engine: no new torrent model, and nothing new for the web UI to track.

It lives in its own package (`com.grimtorrenter.app.qbt`) and calls `TorrentEngine`,
`LabelRegistry` and `SettingsStore` directly, the same way `TorrentResource` does. Its request and
response shapes are qBittorrent's (form-encoded requests, plain `Ok.`/`Fails.` replies, qBittorrent
field names), not this app's REST contract ([[0100-app-shared-beans-and-rest-contract]]), so its
exception mapping is scoped to the package. The native error shape doesn't leak into it, and its
plain-text errors don't leak into the native API.

### Checked against the clients' source (2026-12-10)

The endpoint list, fields, states and auth behavior below were checked against:
- **Sonarr** `develop` at `5c6c271fda` (2026-12-07), `src/NzbDrone.Core/Download/Clients/QBittorrent/`.
- **Radarr** `develop` at `141086f347` (2026-12-09), the same directory. It's Sonarr's code minus
  two features, so it calls a **strict subset** of Sonarr's endpoints: no `addTags` (no "add
  tags" option), and no inactive seed-time type (it always sends `seedingTimeLimit`). It has the
  same API Key mode, the same 403/401 behavior, the same state handling and the same removal
  check. The only difference in outcome: a 409 on add is a "rejected release" rather than a
  "duplicate release". Nothing below needs a Radarr-specific rule.
- **Scryer**, whose torrent clients are WASM plugins: `scryer-media/scryer-plugins` at
  `0812a1e2d3` (2026-12-09), `download_clients/qbittorrent/src/lib.rs`, plus Scryer core's
  `crates/scryer-plugins/src/download_client_adapter.rs` at `dcfbc6c723` for how sources reach
  the plugin. It's an independent implementation with a different call pattern from Sonarr's. It
  lists everything and filters client-side, never calls `webapiVersion` or `properties`, pauses and
  resumes, uses tags, and sends `Origin` on every request. Where it changes a rule, the rule below
  says so.

Checking against the source changed several parts of the 2026-12-09 draft, recorded at the end
of this doc under "Changes from the source check".

### Which version it reports

`app/webapiVersion` replies **`2.11.2`** (qBittorrent 5.0's). Sonarr changes its behavior at
four API versions, and 2.11.2 is the lowest that turns on all four:
- ≥ 2.8.1: share limits are sent with the add, so there's no separate `setShareLimits` call.
- ≥ 2.9.2: `inactiveSeedingTimeLimit` is allowed.
- ≥ 2.11.0: the add parameter is called `stopped`, not `paused`.
- ≥ 2.11.2: `root_path` is used for the import path.

`app/version` replies `v5.0.0`. Sonarr never calls it, but **Scryer depends on it**: it calls it
on every status check, connection test and pause/resume, and uses `stop`/`start` when the major
version is ≥ 5 (`pause`/`resume` below that). As decided, input
also accepts the 4.x names (`paused`), and states go out in the 5.x form (`stoppedDL`/`stoppedUP`).
Sonarr reads both forms.

### Endpoint subset

These are exactly the endpoints Sonarr, Radarr (a subset of Sonarr's) and Scryer call. Anything
else replies **404**.

| Endpoint | Who calls it, and when | Behavior |
|---|---|---|
| `GET app/version` | Scryer: every status check, Test, and before pause/resume | `v5.0.0`. |
| `GET app/webapiVersion` | First request, sent **without credentials** (`IsApiSupported`), and again to read the version | `2.11.2`. Without credentials, when auth is on: **403** (see Authentication). |
| `POST auth/login` | Sonarr/Radarr/Scryer, only when Username and Password are both set and no API Key | See Authentication. |
| `GET app/preferences` | Sonarr: every poll and Test. Scryer: status checks, and listings with a torrent inheriting a global limit | See "Preferences". |
| `GET torrents/info` | Sonarr: every poll, with `?category=`. Scryer: every listing, with `?filter=all&sort=added_on&reverse=true` (or `completion_on`), filtering by category client-side; also `?hashes=<one>` | See "Torrent fields" and "State mapping". Parameters: `category`, `hashes`, `filter` (`all`, plus the common qBittorrent values), `sort` (`added_on`, `completion_on`; others fall back to `added_on`), `reverse`. |
| `GET torrents/properties?hash=` | Sonarr: right after an add, polling up to 10 × 100 ms to see whether the torrent is loaded (`WaitForTorrent`); also for `seeding_time`/`save_path` | `save_path`, `seeding_time` (seconds), `hash`. **404 for an unknown hash** (that's how "not loaded yet" shows), **200 for a pending magnet**. |
| `GET torrents/files?hash=` | Sonarr: listing a download's files | `[{name}]`, the `/`-separated path inside the torrent, from the existing files data. |
| `POST torrents/add` | All three: every grab | See "Adding". |
| `POST torrents/delete` | All three: remove from client | `hashes` (one), `deleteFiles` `true`/`false` → `removeTorrent`. |
| `POST torrents/stop`, `torrents/start` (and `pause`/`resume` for 4.x clients) | Scryer: its pause and resume controls | `hashes` (one) → the engine's pause and resume. |
| `POST torrents/setShareLimits` | Sonarr/Radarr: after an add, only if the add couldn't carry the limits; never with 2.11.2 | See "Seeding limits". Kept for other clients. |
| `POST torrents/setCategory` | Sonarr/Radarr: post-import category. Scryer: post-import isolation, in category mode | See "Categories". |
| `GET torrents/categories` | All three: Test, and status checks | See "Categories". |
| `POST torrents/createCategory` | Sonarr/Radarr: Test, if the category is missing. Scryer never calls it; it relies on the add creating the category | See "Categories". |
| `POST torrents/topPrio` | Sonarr/Radarr, only with priority "First" set | **409**: qBittorrent's answer when queueing is off. Sonarr ignores a 409 silently, and its Test already warns that priority needs queueing, because the preferences report `queueing_enabled: false`. |
| `POST torrents/setForceStart` | Sonarr/Radarr, only with initial state "Force Started" | `200`, no effect. Without a queue, a started torrent is already as good as force-started. |
| `GET torrents/tags` | Scryer: during listings, throttled to at most once a minute (its legacy-tag cleanup), and before `createTags` | All label names. See "Tags are labels too". |
| `POST torrents/createTags`, `addTags`, `removeTags`, `deleteTags` | Sonarr: `addTags` with "Add Series Tags" on. Scryer: **`createTags` + `addTags` after every import, on by default** ("Tag after import", tag `scryer:imported`), plus static tags and tag routing mode if configured | Mapped to labels. See "Tags are labels too". |
| `POST auth/logout` | Nobody | Drops the session. Trivial session hygiene. |

**Removed from the draft as unused by all three:** `app/buildInfo`, `app/setPreferences`,
`recheck`, `reannounce`, `bottomPrio`. `stop`/`start`/`pause`/`resume` were removed after the
Sonarr check and are back for Scryer.

### Preferences (`app/preferences`)

Sonarr reads exactly these fields; Scryer reads the same set plus `auto_tmm_enabled`:
- `save_path`: the download directory.
- `auto_tmm_enabled: false`.
- `max_ratio_enabled`/`max_ratio` and `max_seeding_time_enabled`/`max_seeding_time` (minutes):
  the global seeding limits ([[0054-seeding-limits]]).
- `max_inactive_seeding_time_enabled: false` and `max_inactive_seeding_time: 0`: there's no
  inactive-time limit (see "Seeding limits").
- `max_ratio_act: 0` ("pause"). Our limit stops the torrent and never removes it. Sonarr's Test
  **fails** if this says remove or delete, because then the client would remove downloads before
  Sonarr imported them.
- `queueing_enabled: false`, **sent explicitly**, because Sonarr's model defaults it to `true`
  when it's missing.
- `dht`: the live DHT setting. Sonarr refuses to send a magnet with no `&tr=` when this is false,
  and shows `metaDL` as a warning instead of queued.

### Torrent fields (`torrents/info`)

Sonarr reads `hash`, `name`, `size`, `progress`, `eta`, `state`, `category` (falling back to
`label`), `save_path`, `root_path`, `content_path`, `ratio`, `ratio_limit`, `seeding_time`,
`seeding_time_limit`, `inactive_seeding_time_limit` and `last_activity`. Scryer reads most of
those (not `root_path`), plus `infohash_v1`, `infohash_v2`, `total_size`, `amount_left`,
`completion_on`, `added_on`, `tags`, `uploaded`, `downloaded`, `upspeed`, `dlspeed` and
`private`. All of them are sent.

- `size` is the **wanted** bytes and `progress` is wanted-completed over wanted. That's what
  `TorrentSession.progress()` already computes. Sonarr works out the remaining bytes as
  `size × (1 − progress)`, so `size` must use the same denominator as `progress`, not the total
  length.
- `total_size` is the torrent's full length, `amount_left` the wanted bytes not yet verified
  (`size × (1 − progress)`, exactly). Scryer shows `total_size`.
- `infohash_v1` = `hash`; `infohash_v2` = `""` (no v2 torrents). Scryer matches an added torrent by
  these.
- `uploaded`/`downloaded`: the same counters the ratio comes from (see "Seeding limits"), so the
  three figures agree with each other. `upspeed`/`dlspeed`: the server's 5 s rates.
- `added_on`/`completion_on`: unix seconds (`completion_on` `-1` if never completed, as in
  qBittorrent). `private`: the torrent's BEP 27 flag. `tags`: all the torrent's labels, see "Tags
  are labels too".
- `eta`: seconds, or `8640000` when there's no estimate (Sonarr treats that value, anything
  negative and anything over a year as "unknown").
- `ratio`, `seeding_time` and `ratio_limit`/`seeding_time_limit`: see "Seeding limits". These
  must be the **same figures the engine's own limit check uses**, or Sonarr's removal check
  disagrees with the engine.
- `inactive_seeding_time_limit`: always `-2`.
- `last_activity`: unix seconds of the last data transferred (only read for the inactive limit,
  which never applies here; sent truthfully anyway).
- **Paths** (corrected in slice 3: the first draft predated [[0065-config-side-per-torrent-storage]],
  under which a single-file torrent sits flat in the download directory). They follow
  qBittorrent's shape, from the torrent's real location:
  - `content_path`: the file itself for a single-file torrent, the torrent's own top-level
    directory for a multi-file one.
  - `save_path`: the directory holding `content_path`. That's the download directory for a
    single file (or its `-2` collision directory), and the torrent's name-based directory for a
    multi-file torrent ([[0024-name-based-download-directories]]).
  - `root_path`: `content_path` for a multi-file torrent, `""` for a single file, exactly as
    qBittorrent reports a single file without a subfolder.

  Sonarr imports from `root_path` when it's set (always different from `save_path` here), and
  from `content_path` (the file, never equal to `save_path`) when it's empty. Scryer imports from
  `content_path`, treating it as a file when it ends in a known media or archive extension. A
  pending magnet reports `content_path` = `save_path` = the download directory and no
  `root_path`, as qBittorrent does for `metaDL`. Both containers must mount the download
  directory at the same path, or the user sets a Remote Path Mapping in Sonarr. The setup docs
  need to say this plainly.

### State mapping

Sonarr decides the status of each item from this string alone. An unknown string is treated as
"downloading" with a warning, so every state must map to a known one.

| GrimTorrenter | qBittorrent state | What Sonarr shows |
|---|---|---|
| `FETCHING_METADATA` (pending magnet) | `metaDL` | Queued, or a warning if `dht` is false |
| `STARTING` | `queuedDL` / `queuedUP` (by completeness) | Queued / Completed |
| `VERIFYING` | `checkingDL` / `checkingUP` | Queued |
| `DOWNLOADING`, download rate > 0 | `downloading` | Downloading |
| `DOWNLOADING`, download rate 0 | `stalledDL` | Warning "stalled" |
| `SEEDING`, upload rate > 0 | `uploading` | Completed |
| `SEEDING`, upload rate 0 | `stalledUP` | Completed |
| `STOPPED`, incomplete | `stoppedDL` | Paused |
| `STOPPED`, complete | `stoppedUP` | Completed, removable (see below) |
| `ERROR` with `missingFiles` | `missingFiles` | Warning |
| `ERROR` otherwise | `error` | Warning (deliberately not "failed" in Sonarr) |

"Stalled" follows qBittorrent's meaning: running with no data moving, judged from the server's
5 s download rate ([[0102-server-side-transfer-rates-eta-and-history]]). The draft's etaStatus-based
rule is replaced, because `UNAVAILABLE` and `CHOKED` can still have data arriving.

Scryer's state handling agrees with every row above, except that it shows `stalledDL` and
`metaDL` as plain "downloading", and `error`/`missingFiles` as warnings rather than failures,
deliberately.

**Removal.** Sonarr removes a completed download (when "Remove Completed" is on) only if the
state is `stoppedUP`/`pausedUP` **and** its own check says the seeding limit is met. That check
uses the torrent's `ratio` against `ratio_limit` (or the global `max_ratio` when `-2`), and
`seeding_time` against `seeding_time_limit` (or `max_seeding_time`). A torrent the user stopped by
hand before its limit stays in Sonarr's list as completed, and isn't removed. That's correct.
Scryer runs the same check (same `-2`/`-1` rules, same 0.001 ratio tolerance), reading
`seeding_time` from `torrents/info` rather than `properties`, so `seeding_time` must be in the
list response. Where no limit applies, Scryer's own seeding profile decides, and it then calls
stop or delete itself.

### Seeding limits

Mapping between qBittorrent's per-torrent limit values and `SeedingLimitOverride`
([[0054-seeding-limits]]):

| qBittorrent | Meaning | `SeedingLimitOverride` |
|---|---|---|
| `-2` | Use the global limit | `< 0` (inherit) |
| `-1` | No limit | `0` (none) |
| `> 0` | That limit | the same value |
| `0` | Stop as soon as complete | **no equivalent** (our `0` means "none"). Treated as "no limit", so the torrent seeds longer than asked, never shorter; logged at INFO. |

Both directions use this mapping: `ratioLimit`/`seedingTimeLimit` on `add` and
`setShareLimits` write the override, and `ratio_limit`/`seeding_time_limit` in `torrents/info`
read it back. Sonarr sends a limit only when the indexer has one, and sends just the limit that's
set; the one it leaves out keeps its current value.

**The reported figures must match the engine's check.** `TorrentEngine.reachedSeedingLimitReason()`
uses `bytesUploaded / bytesDownloaded` (this run's counters) for ratio, and time since
`completedAtEpochMillis` for seeding time. So `ratio` and `seeding_time` are reported from those
same values, **not** the lifetime counters ([[0064-persistent-lifetime-stats]]) the draft proposed.
Otherwise the engine could stop a torrent at its limit while Sonarr's ratio said it hadn't reached
it, and Sonarr would never remove it. Where nothing was downloaded this run, `ratio` is `0`, the
same as the engine's check (which then never fires on ratio).

**`inactiveSeedingTimeLimit` is accepted and ignored.** Sonarr sends it instead of
`seedingTimeLimit` when the user sets the seed-time type to "Inactive". The engine has no
inactive-time limit, so the torrent seeds under the global limits. It's reported back as `-2`, and
the preferences report the inactive limit off, so Sonarr's own check never counts on it.

### Categories are labels

A qBittorrent category is a **label of the same name** ([[0077-labels]]). There's no parallel
"category" concept for the UI to reconcile ([[0071-thin-frontend-as-a-standing-consideration]]).
A user sees Sonarr's `tv` as an ordinary label, and can filter, rename or remove it like any other.

The mismatch: a qBittorrent torrent has **one** category, while a GrimTorrenter torrent has
**any number** of labels. Rules:

- `torrents/info?category=tv` returns every torrent carrying the `tv` label. `?category=` (empty)
  returns torrents with no labels, as qBittorrent's "uncategorized" does. (Sonarr leaves out the
  parameter entirely when no category is configured, which means "all torrents".)
- **A torrent's reported `category` is its first label**, in the torrent's own label order (not
  registry order, as the draft had it). This matters because **Scryer doesn't filter on the
  server**: it lists every torrent and keeps those whose reported `category` matches its own
  (case-insensitively). If a user-added label came first, Scryer would lose sight of the
  torrent. So:
  - The add puts the category label first. `setCategory` replaces the first label with the new
    one, or inserts it first if the torrent has none.
  - **New engine rule:** `setTorrentLabels` (used by the native `PUT …/labels` and by the label
    dialog) keeps the current first label first, if it's still in the new list. The label dialog
    sends ids in its own order, so without this rule an ordinary label edit could change the
    category. The rule is server-side, so every client gets it
    ([[0071-thin-frontend-as-a-standing-consideration]]). Removing the first label in the UI
    makes the next one the category, which is the honest outcome.
  - Sonarr's `?category=tv` filter matches any torrent carrying the label, wherever it sits.
- `setCategory` **swaps the first label for the new one**, leaving the torrent's other labels
  alone, so a post-import category doesn't wipe labels the user added by hand.
  An unknown category gets **409**, as in qBittorrent. Sonarr then warns "Does the label exist?".
  In practice it won't happen, because Sonarr's Test creates the post-import category up front.
- `createCategory` creates the label if it doesn't exist (already existing → 409, as in
  qBittorrent). `torrents/add` with an unknown category creates it, as qBittorrent and Weaver
  both do. Scryer relies on this: it never calls `createCategory`.
- `torrents/categories` replies `{"<name>": {"name": "<name>", "savePath": ""}}`. An empty
  `savePath` is qBittorrent's "default", so Sonarr uses the preferences' `save_path` as the output
  root. `savePath` sent on `createCategory` is accepted and ignored. Per-label save paths are an
  explicit deferral in [[0077-labels]].
- **Case.** Sonarr checks the category with an exact, case-sensitive key lookup. Label names are
  unique case-insensitively, so if a label `TV` exists and Sonarr's category is `tv`,
  `createCategory tv` gets 409, `categories` has only `TV`, and Sonarr's Test fails with
  "couldn't add category". `torrents/info?category=` matching is case-insensitive, so polling would
  still work, and so would Scryer, which compares case-insensitively. Accepted as a known
limitation for Sonarr/Radarr: the setup docs tell the user to use the label's exact
  name. Weakening the registry's case rule for this edge case isn't worth it.
- A category name that breaks the label name rules (over 32 characters, control characters) gets
  `Fails.`/400, the same as the native API.

### Tags are labels too

qBittorrent tags are also labels, so a torrent's labels are its category (the first) plus its
tags. Scryer needs this at its defaults: after every verified import it calls `createTags` and
`addTags` with `scryer:imported`, and it reads that tag back to tell imported torrents from ones
still waiting. Its tag routing mode also filters the listing by tag, client-side.

- **`tags` on `torrents/info` lists all the torrent's labels**, the first one included,
  comma-separated (`", "`, as qBittorrent writes it). Listing the category label among the tags
  too is deliberate. With tags only (no category) on an add, or `addTags` on a torrent with no
  labels, the first tag becomes the first label and so the reported category. If `tags` then left
  out the first label, Scryer's tag routing mode would lose sight of the torrent. Nothing reads
  `tags` to rule a torrent out, so the duplicate is harmless.
- `torrents/tags` lists every label name in the registry.
- `createTags` (comma-separated) creates each label that doesn't exist yet. Existing ones are
  fine (`200`, as in qBittorrent).
- `addTags` (`hashes`, `tags`) appends each named label to each torrent's labels, creating it if
  needed (qBittorrent does too). It never reorders, so the category stays first. A torrent with
  no labels gets the first tag as its category, the same as a label added in the UI.
- `removeTags` removes the named labels from each torrent. Removing the first label makes the next
  one the category, the same rule as in the UI ("Categories are labels").
- `deleteTags` **deletes only labels that no torrent carries**, and skips the rest silently
  (`200`, as qBittorrent's answer is always `200`). That's the sharp edge closed: an API key can't
  strip a label from the user's torrents by deleting it. Scryer's only use is removing its own
  legacy `scryer-title-…`/`scryer-tag-…` tags once they're unused, which this still does.
- `tags` on `torrents/add` (Scryer's static tags, title tags and tag routing mode) appends the
  labels after the category, creating them if needed.
- **Limits.** The existing caps apply: 200 labels, 20 per torrent, and the label name rules. A tag
  that breaks a name rule or would pass a cap is **skipped**, with a line in the log and the event
  log ([[0055-library-events]]), and the rest of the request goes ahead. Failing a whole add over a
  decorative tag would lose the grab. On `addTags`, if every named tag was skipped the reply is
  `409`, so a client finds out nothing happened.
- Sonarr's "Add Series Tags" works too: its `addTags` becomes labels named after the series' tags.

### Adding

`POST torrents/add`. Sonarr and Radarr send **one item per request**, multipart: either one
`torrents` file part (they download the `.torrent` themselves, following redirects) or one magnet
in `urls`. They never send an `http(s)` URL. Scryer also sends one item: a multipart `torrents`
part when it has the file, otherwise a form-encoded `urls` with a magnet **or an `http(s)`
`.torrent` URL**. Scryer core passes the URL through when it hasn't fetched the file itself
(`download_client_adapter.rs`, the `torrent_url` path). Those are **refused with 409** for now
(resolved question 6). Fields sent:

- `torrents` → `addTorrent(bytes)`; `urls` (newline-separated) → `addMagnet` for each `magnet:`
  URI. Other schemes give `Fails.`.
- `category` → labels the new torrent, first in its label order, creating the label if needed
  (see the prerequisite below).
- `tags` (comma-separated; Scryer's static tags and tag routing mode): labels after the category,
  see "Tags are labels too".
- `stopped` (or `paused` from 4.x clients) → added stopped, through the new engine "add stopped"
  path (prerequisite below). It never announces or connects until started. Sonarr sends it only
  when the initial state is "Started" (`false`) or "Stopped" (`true`). Scryer always sends both
  names with the same value. If they ever disagree, `stopped` wins.
- `ratioLimit`, `seedingTimeLimit` / `inactiveSeedingTimeLimit` → see "Seeding limits".
- `sequentialDownload`, `firstLastPiecePrio`, `contentLayout` (`Original`/`Subfolder`), `autoTMM`,
  `skip_checking`/`seedMode` and `forced`: accepted and ignored. The layout is always this app's own
  ([[0024-name-based-download-directories]]), which is what the reported paths describe. Skipping
  the hash check is never honored: data is always verified.
- `savepath` (Scryer, when its routing names a directory): **accepted and ignored**. The torrent
  goes to the download directory, and Scryer imports from the `content_path` it's given, so the
  import still works. It's just not in the folder Scryer asked for. Honoring it needs per-torrent
  save paths, which [[0077-labels]] deferred.
- **Already present** (`alreadyExisted`): `200 Ok.` and the category is applied. qBittorrent 5
  replies 409 here, which Sonarr turns into a "duplicate release" rejection of the grab (Radarr: a
  "rejected release"). Replying `Ok.` instead means Sonarr tracks the torrent that's already there,
  which is the more useful outcome. This is a deliberate difference. Scryer handles either answer
  the same way: it finds the torrent by its info hash.
- **Nothing added** (unparseable torrent, unsafe paths, refused URL, label cap reached): **`409
  Fails.`**, which is qBittorrent 5's own answer (the draft had `200 Fails.`). This matters for
  Scryer: it treats **any** 2xx as "accepted". It then searches the listing for the new torrent,
  and when it has no info hash to go on (a URL add), it takes **any** torrent that wasn't there
  before. A `200 Fails.` while Sonarr adds something at the same moment would make Scryer adopt
  Sonarr's torrent. With 409, Scryer reports "refused to add" and Sonarr/Radarr reject the release,
  both correct. The reason goes to the log and the event log ([[0055-library-events]]), the same as
  a watch-folder failure.
- **The torrent must be visible straight away.** Sonarr computes the info hash itself and then
  polls `torrents/properties?hash=` for at most about a second. Scryer polls `torrents/info` up to
  8 times, 250 ms apart. The synchronous add
  ([[0070-pending-magnet-as-first-class-torrent]]) already gives this, as long as `properties`
  serves pending magnets.
- Info hashes are accepted in either case on input (Sonarr sends lowercase) and always output in
  lowercase hex.

**Prerequisite engine change: labels, and "stopped", at add time** (and the first-label rule
from "Categories are labels"). Today a pending magnet has no labels
(`TorrentView.fromPendingMagnet` returns `labelIds: []`), and labelling at add time is still on the
backlog. The *arr apps add magnets and then poll `torrents/info?category=tv`. A magnet that drops
out of that filtered list until its metadata resolves would look like a vanished download. So the
engine must accept label ids at add time for both kinds of add, keep them on the pending
magnet (persisted with it, [[0070-pending-magnet-as-first-class-torrent]]), and carry them over
when it resolves. This is the "labels at add time" backlog item, and it benefits the native API
and the watch folder too. The same slice adds **"add stopped"**. The
torrent or pending magnet is registered in `STOPPED` and never announces until started. A pending
magnet added stopped stays pending and doesn't fetch metadata until started. qBittorrent behaves
the same way, and the *arr app shows it as `stoppedDL`. Pausing straight after adding was rejected
because one announce can go out first, which a private tracker records. This slice should ship
first on its own, with the native `POST /api/torrents` and `/magnet` gaining optional `labelIds`
and `stopped`. It also adds a per-torrent seeding-limit override at add time, which is how the
indexer's limits from `torrents/add` are applied atomically.

**As built (slice 1, 2026-12-10):**

- **Engine API.** `TorrentEngine.AddOptions(labelIds, stopped, seedingLimitOverride)`, taken by
  new `addTorrent(bytes, options)` and `addMagnet(magnet, options)` overloads. The old
  signatures pass `AddOptions.DEFAULT`. Label ids are validated (they must exist; at most 20)
  **before anything is written**, using the same check `setTorrentLabels` uses, so a refused add
  leaves no record behind. A `null` override leaves the record's own value, which is `INHERIT` for
  a new torrent. The options only apply when the add creates the torrent. Adding something
  already present changes nothing (the qBittorrent layer applies the category itself, slice 3).
- **A `.torrent` add** writes the label, override and state (`STOPPED`) markers before
  `buildSession()` reads them back. So a torrent is never visible unlabelled or running, not
  even briefly. A torrent added stopped is never started. Re-added over existing data, it is
  verified but not auto-started.
- **A pending magnet** carries its labels, `stopped` flag and override. They're persisted in its
  marker (`labelId`, `stopped`, `ratioLimit`/`timeLimitMinutes` lines). An older marker without
  them reads back as before: no labels, running, no override. They're applied to the torrent when
  the metadata resolves, minus any label deleted meanwhile, and `deleteLabel` also strips the id
  from pending magnets.
- **Pausing and resuming a pending magnet now work** (they returned 404 before). Pause stops the
  fetch and the magnet stays pending; resume starts a fresh fetch with a fresh time budget. Each
  fetch is tied to the `fetchAttempt` number of the `PendingMagnet` it started for (process-local,
  never persisted). Every stop or resume takes a fresh number, so an old fetch sees it has been
  superseded between rounds and before adding. A quick stop and resume can never leave two
  fetches running. A label change keeps the number. (Fixed in slice 3: the first version compared
  instances by identity, so deleting a label that a fetching magnet carried swapped in a new
  instance and silently ended its fetch, leaving it pending until a restart.)
  For a pending magnet the map is changed before the marker (the reverse of the session
  setters). A marker written after the magnet resolved would sit next to the torrent's own
  record, and on a later "keep files" removal a restart would bring it back as a pending magnet.
  A failed marker write puts the old record back.
- **The view.** A stopped pending magnet reports state **`METADATA_STOPPED`** (a second
  pseudo-state next to `FETCHING_METADATA`, [[0070-pending-magnet-as-first-class-torrent]]).
  Both report their labels. The qBittorrent layer will map it to `stoppedDL` and
  `FETCHING_METADATA` to `metaDL`.
- **The frontend** shows `METADATA_STOPPED` as "Paused, no metadata yet". It counts as paused
  for Resume, Resume all and the Paused filter. Pause is now offered on a fetching magnet.
  Limits, recheck and the details panel stay off for both pending states, through the
  `isPendingMagnet`/`isPausedState` helpers in `torrent.model.ts`. Nothing in the UI adds stopped
  or labelled torrents yet. (Labels were off too until 2026-12-12. Slice 3 made `PUT …/labels`
  work on a pending magnet, and the row's Labels… item and the selection bar's Label button now
  offer it for both pending states.)
- **Native REST.** `POST /api/torrents` and `POST /api/torrents/magnet` take optional query
  parameters `labelId` (repeatable, in order) and `stopped=true`. Query parameters rather than
  form fields keep them the same on the multipart and the `text/plain` endpoint. An unknown
  label or too many labels gives 400. Pause and resume answer with the pending view for a
  pending magnet. The seeding-limit override at add time stays engine-only, because only
  slice 3 needs it.
- **First-label rule.** `setTorrentLabels` moves the current first label back to the front if
  it's still in the new list (`keepFirstLabelFirst`).
- **Stability.** Nothing new grows without bound: the pending record gains at most 20 label ids
  and two numbers, both already capped. A stopped pending magnet holds no thread, socket or
  fetch slot. Resume starts the same single virtual-thread fetch an add does. No `synchronized`;
  the map's `replace(key, old, new)` is the only coordination.

### Authentication

Sonarr (since 2026-01, "API key support for qBittorrent"), Radarr and Scryer have the same
**three ways** to authenticate, picked by which of their fields are filled in:

1. **API Key field set** (Username and Password must then be empty): sends
   `Authorization: Bearer <key>` on **every** request and never logs in. A 401 or 403 is an
   authentication failure. **This is the recommended setup**, and it maps directly onto the named
   API keys decided here.
2. **Username and Password both set:** logs in with `auth/login` (form `username`, `password`),
   keeps the cookies from the response, and sends them with every request. On a **403** it logs in
   again and retries once. It also attaches the username/password as HTTP Basic credentials, which
   must be ignored rather than rejected.
3. **Either one empty, no API key:** never logs in and sends nothing.

So:
- **Unauthenticated requests get 403, never 401.** In mode 2, 403 is what makes Sonarr log in
  again. On the very first `webapiVersion` request (sent with no credentials), 403 means "API v2 is
  here", while **401 makes Sonarr report the connection as broken**.
- **`auth/login`:** `password` is an API key. Success replies `200 Ok.` with the `SID` cookie;
  Sonarr also accepts an empty body. **The cookie is always set on success, even with
  `authEnabled` off.** Scryer treats a successful login without a `Set-Cookie` as an error.
  Failure replies `200 Fails.`. While throttled, it replies 403 with a `Retry-After` header and the
  body `Your IP address has been banned after too many failed authentication attempts.`. That's
  qBittorrent's own wording, which Scryer recognizes (it looks for "ip" and "banned") and turns into
  a clear "wait, then fix the credentials" message. It's slightly inaccurate, because the throttle
  is global rather than per address, but it's the text clients understand.
  `username` is ignored, but **must be non-empty for mode 2 to log in at all**: the setup docs say
  to enter any username alongside the API key as the password, or (better) to use the API Key field.
- **Mode 1 needs no session at all.** That's the common case, and it costs only a key lookup per
  request.
- **Bearer on any `/api/v2` request** is therefore a requirement (Sonarr's own API key mode), not
  just a convenience for scripts as the draft had it. Native session tokens are **not** accepted
  here, and API keys aren't accepted on the native API.
- **The credential is a named API key, not the app password** (decided): for example "sonarr",
  "radarr", created in Settings → Security. A key is 32 random bytes (`SecureRandom`), shown once,
  and revocable on its own. It's stored in `auth.json` next to the password as a **SHA-256 hash,
  not PBKDF2**. A slow hash protects low-entropy human passwords; a 256-bit random key doesn't need
  one. PBKDF2 would also cost tens of milliseconds on every mode-1 request and would need a check
  against each stored key. With SHA-256 it's one map lookup, with a constant-time comparison.
- **Sessions (mode 2):** `SID` → (key id, expiry) in a `ConcurrentHashMap`, using the same sliding
  TTL as the native tokens. Revoking a key drops its sessions immediately, matching
  [[0094-session-revocation-error-shape-and-api-consistency]]. The cookie is `HttpOnly`,
  `SameSite=Strict` and **`Path=/`** (the draft had `/api/v2`). A reverse proxy serving the app
  under a URL base, which Sonarr supports, would put the API under a different path than the app
  sees, and the browser-side path wouldn't match. Native endpoints ignore cookies, so the wider path
  exposes nothing.
- **When `authEnabled` is false**, every request is allowed and login accepts any password,
  matching the native API's "off means off". There's no qBittorrent-style "bypass for localhost"
  option: [[0061-authentication]] already rejected subnet/IP trust because of the qBittorrent CVE.
- **Filter wiring:** the native `AuthenticationFilter` currently guards all of `/api/*`. It must
  skip `/api/v2/*`, which gets its own filter (bearer key or SID, 403 otherwise). That keeps a
  native token from working on the compat surface and an API key from working on the native one.
- **Cross-site: a different rule from the native API.** The native rule
  ([[0093-cross-site-protection-and-failure-isolation]]: a non-safe method with `Origin` but no
  `X-Requested-With` → 403) **would block Scryer completely**. Scryer sends `Origin` and `Referer`
  (set to the configured base URL) on **every** request, including the login, the way qBittorrent's
  own CSRF check expects. Sonarr and Radarr send no `Origin`. So `/api/v2` uses its own check,
  `QbtCrossSiteFilter`:
  - A request carrying `Authorization: Bearer …` passes. A browser can't attach that header
    cross-site without a CORS preflight, which this app never approves, so it can't be a forged
    request. This is the recommended setup for all three clients.
  - Otherwise (cookie mode, or auth off), a non-safe method with an `Origin` must pass the
    **WebSocket's `OriginPolicy`**: the `Origin` host equals the `Host` host (ports too, if given),
    or the first `X-Forwarded-Host`, or the `Origin` is in `grimtorrenter.allowed-origins`. That's
    the check qBittorrent itself makes. Scryer's `Origin` is the URL it's configured to reach,
    which is the app's own address, so it passes. A page on another site fails.
  - No `Origin` (Sonarr, Radarr, scripts) passes, as on the native API.
  - Requests that pass this filter skip the native `CrossSiteRequestFilter`.

  This matters more here than on the native API: every qBittorrent write is a form POST (a
  "simple" request), and cookie mode means a browser could hold a session. A proxy that rewrites
  `Host` and sends no `X-Forwarded-Host` needs Scryer's base URL listed in
  `GRIMTORRENTER_ALLOWED_ORIGINS`, or Scryer set to API Key mode. The setup docs say so.

**As built (slice 2, 2026-12-10):**

- **Keys.** `ApiKeys`: a key is `gtk_` + 32 `SecureRandom` bytes (base64url). The prefix makes
  a pasted key recognizable and lets a lookup skip anything that can't be a key. Each key has a
  random 9-byte id, a name (1-64 characters, no control characters) and a creation time.
  `auth.json` gains `apiKeys`, each holding the SHA-256 hex of the key and never the key itself.
  An older `auth.json` without the field reads back with no keys, and changing the password keeps
  the keys. Lookup is one hash plus a hash-to-id map that's rebuilt and swapped whole after each
  change, so request threads never lock. At most 32 keys (409 past that).
- **Native REST** (behind the native filter): `GET /api/auth/api-keys` lists id, name and
  `createdAt`. `POST` with `{"name"}` returns the same plus `key`, the only time it's sent; a bad
  name is 400. `DELETE /api/auth/api-keys/{id}` gives 204, or 404 if unknown.
- **Sessions.** `QbtSessions`: `SID` → (key id, sliding expiry, issue order), capped at 16 per key
  and 256 in total, with the oldest evicted. The caps are approximate under concurrent logins,
  and the next login or the hourly sweep trims any excess. A session only counts while its key
  still exists: the filter checks that on every request, and revoking also drops the sessions at
  once. With auth off, login hands out a random `SID` that's **never stored**, so switching auth
  on can't turn a cookie from the open period into a valid session. `QbtSessions` also holds the
  `/api/v2` `LoginThrottle` instance, so the throttle is separate from the web UI's. The throttle
  gained `retryAfterSeconds()` for the `Retry-After` header.
- **Filters.** `QbtPaths.isCompat()` decides what is `/api/v2`.
  - The native `AuthenticationFilter` and `CrossSiteRequestFilter` return early for it.
  - `QbtCrossSiteFilter` (priority `AUTHENTICATION - 100`) and `QbtAuthenticationFilter`
    (`AUTHENTICATION`) apply the rules above.
  - Refusals are `403`, `text/plain` `Forbidden`.
  - `auth/login` is the only path that skips `QbtAuthenticationFilter`, and it still goes through
    the cross-site check (Scryer's login carries its own `Origin`).
- **Endpoints so far:** `auth/login`, `auth/logout`, `app/webapiVersion` (`2.11.2`) and
  `app/version` (`v5.0.0`). The two version endpoints were pulled forward from slice 3 so the
  filter tests could probe real resources: a path that matches no resource can skip the
  pre-matching filters altogether, which would make a made-up probe path useless.
- **UI.** Settings → Security has an "API keys" row (`ApiKeySettings`): create with a name, see
  the key once with Copy, and revoke. It saves immediately, like the password, and shows errors
  inline using the server's own message.
- **Stability.** Keys capped at 32 and sessions at 256, swept hourly. No new threads. The
  `synchronized` blocks are only on key create and revoke (rare, user-driven, never on a request
  path), matching `JsonAuthStore`'s own writes. A request costs one SHA-256 (bearer) or one
  `computeIfPresent` (cookie) plus a map lookup.

### As built (slice 3, 2026-12-11)

- **Classes.** `QbtTorrentResource` (`/api/v2/torrents/*`), with `app/preferences` added to
  `QbtAppResource`. `QbtMapping` holds the pure tables (states, limit values, `filter` groups),
  `QbtTorrentInfo` the `torrents/info` record, `QbtHashes` the `hashes` parsing, and `QbtLabels`
  (a bean) categories and tags as labels. They sit in the app package next to the slice 2
  classes, under a `Qbt` prefix, rather than in a `qbt` subpackage, so they can share the
  package-private auth helpers. Replies are built as `Response`s, never thrown, so the native
  `{"error": …}` mappers never shape a reply here: `Ok.`/`Fails.`/empty `200` in plain text,
  `400 Fails.` for a missing or malformed `hashes` or limit, `404 Not Found` from `properties`
  and `files`.
- **Hashes.** Checked as 40 hex characters and lowercased by `QbtHashes` (the engine's
  `InfoHash` checks neither). At most 1000, one bad entry fails the request. Unknown hashes in a
  valid list are skipped. `all` works everywhere except `delete`, which answers 400.
- **Listing.** `torrents/info` also takes `tag` (same rules as `category`). Sorting by
  `added_on` or `completion_on` breaks ties by hash, so the order is stable between polls.
  `last_activity` is the last sampling tick that moved data, kept by the session in memory only
  (`0` until something moves after a restart). Nothing reads it for a decision.
- **`properties`** sends `save_path`, `seeding_time` and `hash` plus a few of qBittorrent's other
  fields from the same figures (`name`, sizes, dates, ratio, speeds, `eta`). **`files`** names
  each file by its path from `save_path`, as qBittorrent does (`<torrent name>/<path>` for a
  multi-file torrent), so Sonarr's older import-path fallback lands on `content_path` too.
- **Adding.** Two methods on `torrents/add`, one multipart (Sonarr, Radarr, Scryer with a file)
  and one form-encoded (Scryer's URLs). Each file and magnet is added separately. The reply is
  `Ok.` if any of them was added or was already there, and `409 Fails.` if none was. An empty add
  is a 400. The category is resolved (and created) before anything is added, so a category that
  can't be a label adds nothing. Tags are resolved one by one, skipping failures. Labels created
  for an add that then fails stay, as in qBittorrent. Each failure is logged and recorded in the
  event log as an `ERROR` event with no torrent, prefixed `qBittorrent API:`. A refused
  `http(s)` URL is recorded by **scheme and host only**, because a private tracker's download
  URL carries the user's passkey, and a magnet that won't parse isn't quoted for the same reason.
- **Engine changes** needed by this slice:
  - `setTorrentLabels` now also relabels a **pending magnet**, the same way pausing one works
    (map, then marker, rolled back on a failed write). A client can set the category or add tags
    before the metadata arrives, and a re-grab of a magnet still fetching applies its category.
  - A **fix to slice 1**: a fetch was tied to its `PendingMagnet` instance by identity, so
    relabelling a magnet mid-fetch (`deleteLabel` already did, and now `setTorrentLabels` does)
    swapped in a new instance and quietly ended the fetch. The magnet then stayed pending until a
    restart. `PendingMagnet` now carries a process-local `fetchAttempt` number: stop and resume
    take a new one, a label change keeps it, and the fetch compares numbers.
  - `TorrentSession.wantedBytes()` (for `size`), `contentPath()` (from `TorrentStorage`, which
    already worked it out) and `lastActivityMillis()`.
- **Small deviations from qBittorrent, on purpose:**
  - `removeTags` with no tags removes nothing (qBittorrent would remove every tag, which here
    would take the category with it).
  - `setShareLimits` applies to loaded torrents only. A pending magnet keeps the limits it was
    added with (Sonarr never calls it at web API 2.11.2).
  - `setCategory` with an empty category removes the first label, so the next one becomes the
    category.
  - Two requests changing the same torrent's labels at the same moment can lose one change
    (read, then `setTorrentLabels`). The *arr apps change a torrent one request at a time.
- **Stability.** No new threads, maps or files. A listing is the same O(torrents) walk as a
  snapshot, plus a sort. The `hashes` filter is a set, so 1000 hashes don't make it quadratic.
  An add holds at most 100 `.torrent` files in memory, within Quarkus's request body limit, and
  Quarkus deletes the multipart temp files. The new session field is one `volatile long` written
  by the 1 s sampling tick only when bytes moved. `fetchAttempt` comes from one `AtomicLong`.

## Stability ([[0051-stability-as-a-standing-consideration]])

- **Unbounded growth.** Sessions are capped per key (proposed 16) and in total (proposed 256);
  past the cap, the oldest session for that key is evicted. Expired sessions are swept on the
  existing `maintenanceScheduler`. API keys are capped (proposed 32). Category auto-creation uses
  the existing 200-label and 20-per-torrent caps, so a misbehaving client gets `Fails.` once the
  cap is reached, and nothing grows without limit.
- **Hostile or misconfigured client.** A Sonarr instance retrying a wrong key every minute
  forever is a realistic case. Failed `/api/v2` logins use **their own `LoginThrottle` instance**,
  not the web UI's ([[0094-session-revocation-error-shape-and-api-consistency]]). That throttle is
  global, so sharing it would let a misconfigured *arr app lock the user out of the web UI.
- **Input bounds** ([[0090-untrusted-input-bounds]]). `torrents/add`: at most 100 URLs and 100 file
  parts per request, with each `.torrent` held to the native upload's size limit. `hashes`
  lists: at most 1000 entries, each validated as a 40-character hex info hash; anything malformed
  rejects the whole request. `delete` with `hashes=all` is **refused**: a leaked key
  shouldn't be able to delete everything in one request, and the *arr apps always name hashes.
  `.torrent` bytes go through the existing `MetainfoParser` path checks, so nothing new can be
  written outside the download directory.
- **Scryer's listings.** Scryer fetches the whole `filter=all` list on every queue, history and
  add (twice per add, plus up to 8 retries). It's the same O(torrents) in-memory walk as a Sonarr
  poll, so there's no new cost class. Sorting is an O(n log n) sort of a list that's already
  being built.
- **Bearer-key cost.** In Sonarr's API-key mode every request carries the key, so each request
  costs a SHA-256 and one map lookup. Nothing is retained per request.
- **Polling cost.** Each *arr app polls `torrents/info` about once a minute. It reads the same
  sessions the 2 s WebSocket snapshot already walks, with no disk or locks, so it's
  O(torrents) per poll with nothing retained afterwards.
- **Concurrency.** Session and key maps are `ConcurrentHashMap` with atomic expiry updates. No
  `synchronized` anywhere, and nothing on a peer or piece hot path ([[0007-concurrency-model]]).
- **Cleanup on every exit path.** No new threads, sockets or file handles. Multipart temp files are
  Quarkus's, deleted at the end of the request. A failed add releases nothing it didn't take,
  because it goes through the same engine calls as the native API.

## Frontend

Small, and only for setup. The Settings → Security group gets an "API keys" list (create with a
name, show the key once, revoke), backed by `GET/POST/DELETE /api/auth/api-keys`. Nothing changes
in the torrent list: an *arr app's torrents and categories show up as ordinary torrents and labels.

## Alternatives considered

- **NZBGet-compatible API.** It doesn't fit: the *arr apps send it only NZBs (see Context).
- **Transmission RPC.** A single JSON-RPC endpoint, well supported. Rejected as the first target:
  it has no categories, so the *arr apps fall back to a per-app download directory, which this
  app's single download directory can't honor without per-torrent save paths. It's also less
  common among the bridge tools users compare against. It could be added later in its own
  package, reusing the same mapping layer.
- **Torrent Blackhole only.** No code, and it works now, but it gives no progress, no removal and
  no reliable completion signal. Worth documenting in the README anyway as the zero-setup option.
- **A separate "category" model alongside labels.** It would match qBittorrent's
  one-category-per-torrent rule exactly, but it's a second grouping concept for the UI to show,
  filter and keep in step with labels. That's what [[0071-thin-frontend-as-a-standing-consideration]]
  argues against.
- **Reusing native bearer tokens on `/api/v2`.** They expire and are issued by a password login,
  which the *arr apps can't do. A long-lived, separately revocable API key is the right credential
  for an integration.

## Resolved questions (2026-12-09, with the user)

1. **Reported version:** qBittorrent 5.x, accepting both the 4.x and 5.x verb names on input.
   Scryer's client was checked on 2026-12-10 and needs `app/version` to report 5.x.
2. **Credentials:** named API keys, not the app password.
3. **`stopped=true` on add:** a real "add stopped" in the engine, built with labels at add time.
   Not a pause straight after adding, and not refused.
4. **`http(s)` URL adds:** refused in this slice (SSRF). Revisit, as its own decision, only if a
   target client turns out to need them (Prowlarr's "push release to client" is the likeliest).

From the Scryer check (2026-12-10, with the user, both as proposed):

5. **Tags:** tags are labels too (option A below). See "Tags are labels too", with `deleteTags`
   limited to labels no torrent carries.
6. **`http(s)` URL adds for Scryer:** still refused, now with 409, until the manual check with a
   real Scryer setup (slice 5) shows such grabs happen. If they do, a bounded server-side fetch
   (sketched below) gets its own design doc.

The options as they were weighed:

1. **Tags.** Scryer **tags every torrent after import by default** (`createTags` + `addTags` with
   `scryer:imported`). It can also add static tags on every add, and route by tag instead of
   category. Sonarr adds tags only with "Add Series Tags" on.
   - **A: tags are labels too.** The first label is the category and the rest are tags.
     - `tags` on `torrents/info` lists the other labels.
     - `createTags` creates labels, and `addTags`/`removeTags` add or remove labels on a torrent
       (never the first one).
     - `torrents/tags` lists all label names.
     - `deleteTags` deletes labels by name. That's the one sharp edge: an API key could delete a
       user's labels. Scryer's only use is cleaning up its own legacy `scryer-title-…`/`scryer-tag-…`
       tags.
     - Everything works at Scryer's defaults, and the user sees `scryer:imported` as an ordinary
       label.
   - **B: no tags.** `torrents/tags` returns `[]`, the other tag endpoints 404, and `tags` on add is
     ignored.
     - Scryer's default "Tag after import" then fails on every import. The import itself has
       already happened, so the failure is only an error in Scryer's log, but it repeats. The setup
       docs would tell Scryer users to turn that option off, and tag routing mode wouldn't work.
     - Sonarr's "Add Series Tags" just logs a warning.

   Chose **A**: it uses the model that already exists, stays thin, and makes Scryer work at its
   defaults. `deleteTags` is limited to labels that aren't on any torrent, which still covers
   Scryer's cleanup. (Decided after this sketch: `tags` lists all labels, the first included; see
   "Tags are labels too".)
2. **`http(s)` `.torrent` URLs, for Scryer.** Accepted 2026-12-09 as refused for this slice, on
   the condition "revisit if a target client needs them". Sonarr and Radarr never send them.
   Scryer does when its core hasn't fetched the file itself. The source doesn't show how often
   that happens; it depends on whether the grab pipeline already resolved the release.
   - **Keep refusing** (now with 409): such a grab fails visibly in Scryer.
   - **Fetch the URL server-side, with bounds:**
     - `http`/`https` only.
     - At most 5 redirects, any of which may resolve to a magnet.
     - A 10 MiB body cap and a 30 s total deadline.
     - Loopback, link-local and private address ranges are refused unless allowed by setting.
     - The configured SOCKS5 proxy is used if on ([[0079-socks5-proxy]]); with the proxy's "block
       anything that can't use the proxy" switch on, no direct fetch is made.
     - One fetch at a time per client.

     This would be its own design doc (it adds an outbound request path).

   Chose **keep refusing** until a real Scryer setup shows these grabs happening. Fetching URLs
   is a server-side request forgery surface, and the decision on 2026-12-09 was exactly to wait for
   evidence. A manual check with Scryer (slice 5) is that evidence.

## Deferred

- **Per-torrent save paths**, which would let Scryer's `savepath` be honored.
- **An inactive-seeding-time limit** in the engine, which would let `inactiveSeedingTimeLimit` be
  honored instead of ignored.
- **A "stop immediately" seeding limit** (qBittorrent's `0`), which has no `SeedingLimitOverride`
  equivalent today.

## Changes from the source check (2026-12-10)

What checking against Sonarr's source changed in the 2026-12-09 draft:

- **Auth:** Sonarr has a native **API Key** mode (bearer header on every request, no login), now
  the recommended setup. Unauthenticated requests must get **403, not 401**: 403 makes Sonarr
  log in again, 401 makes it report the connection as broken. Cookie login only happens when
  Username *and* Password are both set. HTTP Basic credentials come along with cookie-mode
  requests and must be ignored. Cookie path changed from `/api/v2` to `/`.
- **Version:** pinned at webapi `2.11.2`, the lowest that enables everything Sonarr branches on.
- **Endpoints:** removed `app/buildInfo`, `app/setPreferences`, `stop/pause/start/resume`,
  `recheck`, `reannounce` and `bottomPrio` (unused). `topPrio` now replies **409**, not `Ok.`
  (qBittorrent's answer when queueing is off, which Sonarr ignores). Added `addTags` as an
  explicit 404 (later mapped to labels, after the Scryer check). `properties` must serve pending magnets, and must 404 unknown hashes.
- **Preferences:** added the inactive-seeding fields, `dht`, and the requirement that
  `queueing_enabled: false` is sent explicitly and `max_ratio_act` is `0`.
- **Fields:** `size` is wanted bytes, to match `progress`. `root_path` is added (Sonarr imports
  from it). `ratio` and `seeding_time` now come from the same values as the engine's own limit
  check, not the lifetime counters, so Sonarr's removal check agrees with the engine.
- **States:** "stalled" is now judged by the download rate, not etaStatus.
- **Seeding limits:** the qBittorrent ↔ override value mapping is spelled out, including `0`.
  `inactiveSeedingTimeLimit` is accepted and ignored.
- **Categories:** `categories` reports an empty `savePath`. `setCategory`/`createCategory` give 409
  where qBittorrent does. The case-sensitivity mismatch is recorded as a known limitation.
- **Adding:** confirmed Sonarr never sends `http(s)` URLs. An already-present torrent replies `Ok.`
  where qBittorrent 5 replies 409, on purpose.

What checking Radarr and Scryer changed afterwards:

- **Radarr:** nothing. It's a subset of Sonarr's calls.
- **Cross-site:** `/api/v2` gets its own filter (bearer passes; otherwise an `OriginPolicy` check),
  because the native marker-header rule would refuse every Scryer write.
- **Endpoints:** `app/version` is now required, `stop`/`start`/`pause`/`resume` are back, and
  `torrents/info` gains `filter`, `sort` and `reverse`. The tag endpoints map to labels.
- **Fields:** added `infohash_v1/v2`, `total_size`, `amount_left`, `completion_on`, `added_on`,
  `tags`, `uploaded`/`downloaded`, `upspeed`/`dlspeed` and `private`.
- **Categories:** the reported category is the torrent's **first label**, not the first in
  registry order, and a new engine rule keeps the first label first across label edits. Scryer
  filters by the reported category client-side.
- **Adding:** a failed add replies **409**, not `200 Fails.`, so Scryer can't adopt someone else's
  torrent. `savepath`, `autoTMM`, `skip_checking`/`seedMode` and `forced` are ignored. Scryer can
  send `http(s)` URLs; they stay refused for now.
- **Login:** always sets the cookie on success, even with auth off. The throttle's 403 uses
  qBittorrent's "banned" wording and `Retry-After`.

## Delivery slices

1. **Built and tested 2026-12-10** (see "As built" under "Adding"). Engine: labels, "stopped" and a
   seeding-limit override at add time, for files and pending magnets, and the
   first-label-stays-first rule in `setTorrentLabels`. Native REST gains the optional
   `labelId`/`stopped` on add.
2. **Built and tested 2026-12-10** (see "As built" under "Authentication"). App: API keys (store, REST,
   Security settings UI), the `/api/v2` auth filter and SID sessions, and the cross-site filter
   covering `/api/v2`.
3. **Built and tested 2026-12-12** (see "As built (slice 3)"). App: the `/api/v2` endpoints and state/field
   mapping, with resource tests driving them the way Sonarr and Scryer do. For Sonarr: the unauthenticated `webapiVersion` probe (403), both auth modes, Test's
   category create and check, add with category and limits, the properties poll right after the
   add, `info` polling through each state, and remove once `stoppedUP` at the limit. For Scryer:
   cookie login with `Origin` set to the app's own address (and refused from another origin),
   `app/version`, a `filter=all` listing before and after an add, a failed add answering 409,
   stop/start, post-import `setCategory`, `createTags` + `addTags` after import (and the tag
   showing in `tags`), and `deleteTags` leaving a label that's still in use.
4. **Written 2026-12-12**: the README's "Using it with Sonarr, Radarr or Scryer" section. README: setup for Sonarr, Radarr and Scryer (client type qBittorrent, host/port, the API key in
   the **API Key** field with Username and Password left empty, category with the exact label case,
   path mapping), plus Torrent Blackhole as the alternative. For Scryer: its routing directory isn't
   honored, and `http(s)` torrent URLs are refused for now.
5. **Listed in TODO.md's "Beta readiness" 2026-12-12.** Manual check against a real Sonarr, Radarr and Scryer instance, including how often Scryer
   sends `http(s)` URLs, which decides whether the fetch gets its own design doc (add to TODO.md's
   "Beta readiness" list).
