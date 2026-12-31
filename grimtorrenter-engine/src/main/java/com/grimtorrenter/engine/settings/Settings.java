package com.grimtorrenter.engine.settings;

import com.grimtorrenter.engine.mse.EncryptionMode;

/**
 * User-editable, persisted application settings - distinct from deploy-time config
 * (download directory, listen port), which stays in grimtorrenter-app's own
 * application.properties and isn't user-editable at runtime. Always read through
 * SettingsStore.current() - never cached or read independently elsewhere. See
 * design_docs/0041.
 *
 * <p>dhtEnabled/acceptIncomingConnections both save live but only take effect on the next
 * service start - DhtNode/PeerServer are each created once, at TorrentEngine construction,
 * and don't yet support being started or stopped afterward. That's a property of what they
 * control, not a limitation of this store or a violation of "settings are live" - see
 * design_docs/0041 for the explicit call-out.
 *
 * <p>uploadRateLimitBytesPerSec/downloadRateLimitBytesPerSec are global caps shared across
 * every torrent's combined traffic, not per-torrent - genuinely live: RateLimiter reads
 * the current value on every acquire() call, so a change here takes effect on the very
 * next block sent/received, no restart needed. 0 (or negative) means unlimited. See
 * design_docs/0042.
 *
 * <p>rateLimitScheduleEnabled/rateLimitScheduleStart/rateLimitScheduleEnd/
 * scheduledUploadRateLimitBytesPerSec/scheduledDownloadRateLimitBytesPerSec define a single
 * daily off-hours window (the same window every day, "HH:mm" 24h strings parsed via
 * LocalTime.parse) that swaps in a different upload/download limit pair while it's active -
 * evaluated live, same as the base limits (see RateLimitSchedule in grimtorrenter-engine's
 * ratelimit package). A window may cross midnight (start after end); start == end is treated
 * as never active rather than as either always-on or always-off. The scheduled limits follow
 * the same 0-or-negative-means-unlimited rule as the base ones, and aren't required to be
 * higher - a schedule can just as well tighten the cap during a window as loosen it. See
 * design_docs/0046.
 *
 * <p>encryptionMode governs Message Stream Encryption (design_docs/0052) - genuinely live,
 * same as the rate limits: read fresh on every connection attempt/accept, so a change here
 * takes effect on the very next connection, no restart needed. Defaults to PREFERRED (attempt
 * encryption, fall back to plaintext for peers that don't support it) - unlike the rate limits
 * and schedule, which default to "off" as a deliberate opt-in, since MSE's whole benefit
 * (resisting naive ISP traffic-shaping) is one most users would want without having to find
 * the setting first, and PREFERRED never refuses a connection a plaintext-only peer would
 * otherwise have completed.
 *
 * <p>rateLimitBurstSeconds widens RateLimiter's bucket capacity beyond the steady-state
 * "one second's worth of the current limit" default - e.g. 3 lets up to 3 seconds' worth of
 * unused bandwidth accumulate and be spent at once, for a workload that's naturally bursty
 * rather than steady. Applies to whichever limit (base or scheduled) is currently active - one
 * shared knob for both directions and both windows, not a separate value per limit, since the
 * capacity it controls is always derived from whatever limit is in effect at the time. 0 (or
 * negative) means the original default of 1 second, not "no burst" - unlike the rate limits'
 * own 0-means-unlimited convention, since a burst of exactly 0 would make the limiter stricter
 * than it was before this setting existed, which is never what "burst allowance" should mean
 * to someone who hasn't touched the field. See design_docs/0053.
 *
 * <p>seedRatioLimitEnabled/seedRatioLimit and seedTimeLimitEnabled/seedTimeLimitMinutes are the
 * global defaults for automatically stopping a torrent once it's seeded enough - whichever
 * limit is enabled and reached first. Both default disabled (opt-in, like the rate limits -
 * see design_docs/0053's own reasoning; a limit that can silently stop a torrent is a much
 * bigger surprise to default on than encryptionMode's PREFERRED ever was). Neither limit
 * survives a process restart - both are computed from TorrentSession's own upload/download
 * byte counters and a completedAt timestamp, none of which are persisted, consistent with
 * those counters already resetting on every restart today (not a new limitation this feature
 * introduces). A per-torrent SeedingLimitOverride can override either default independently -
 * see that class's own Javadoc for its sentinel convention. See design_docs/0054.
 *
 * <p>eventLogRetentionDays bounds how many days of library events (design_docs/0055) are kept
 * on disk as rolling daily files - live, like the rest of this record, but only takes effect on
 * the next hourly prune tick, not synchronously. Deliberately has **no** "0/negative means
 * unlimited" sentinel despite that being this record's own established idiom elsewhere
 * (uploadRateLimitBytesPerSec, seedRatioLimit, ...) - an event log is exactly the kind of thing
 * that grows without bound if "unlimited" is ever selectable, so 0/negative is instead
 * silently normalized to the default of 30 by the compact constructor below, the same
 * mechanism (and the same call site) that backfills a missing (pre-0055) encryptionMode - both
 * a missing-field-in-old-settings.json case and a defensive minimum in one place. A primitive
 * int can't distinguish "the field was absent" from "the field was explicitly 0," so this is a
 * silent normalization, not a validation error - unlike rateLimitScheduleStart/End, there is no
 * corresponding SettingsResource-level rejection for this field, since by the time that layer
 * sees a deserialized Settings there is no longer an invalid value left to reject.
 *
 * <p>watchFolderEnabled/watchFolderRetentionDays govern the watch-folder auto-add feature
 * (design_docs/0056) - both genuinely live, checked fresh on every scan tick, not just at
 * construction (unlike dhtEnabled/acceptIncomingConnections, there's no socket/resource to
 * tear down or recreate here, just "do nothing this tick" vs. "scan"). Defaults disabled -
 * an opt-in feature that moves/deletes files a user drops somewhere is a bigger surprise to
 * default on than DHT/incoming-connections ever were, matching the rate-limit/seeding-limit
 * precedent of defaulting a potentially-surprising behavior off. watchFolderRetentionDays
 * (default 7) bounds how long a resolved file sits in the watch directory's added/failed
 * subfolders before being deleted - same **no** "0/negative means unlimited" treatment as
 * eventLogRetentionDays, and for the same reason: silently normalized to the default by the
 * compact constructor below, not rejected at the REST boundary.
 *
 * <p>theme is the frontend's light/dark preference (design_docs/0032's "Manual theme switcher" section) - the one field
 * here with no engine/protocol relevance at all, unlike everything else in this record; kept
 * in the same store rather than a separate one anyway, since "the same GET/PUT /api/settings
 * round-trip as every other setting" was the explicit point of storing it server-side instead
 * of in browser localStorage. Defaults to SYSTEM (follow the OS/browser preference) - see
 * ThemePreference's own Javadoc.
 *
 * <p>magnetFetchTimeBudgetSeconds/magnetFetchCandidatesPerRound/magnetFetchConcurrencyLimit
 * tune how hard a magnet add tries to find a peer with the metadata (design_docs/0028's
 * addendum) - genuinely live, read fresh by TorrentEngine at the start of each magnet-add
 * attempt (so, like encryptionMode, a change here takes effect on the *next* attempt, not
 * retroactively mid-flight). Defaults (90s / 50 / 64) are meant to work out of the box;
 * exposed as user-editable mainly so an advanced user - or someone actively diagnosing a
 * connectivity issue - can tune them without a rebuild/restart. Same **no** "0/negative means
 * unlimited" treatment as eventLogRetentionDays/watchFolderRetentionDays and for the same
 * reason: silently normalized back to each real default by the compact constructor below, not
 * rejected at the REST boundary, and not a lever for "never give up" or "no concurrency bound
 * at all."
 *
 * <p>dhtReannounceIntervalSeconds (design_docs/0036's own addendum, broadened by its
 * 2026-09-06 revision) governs how often DHT is re-queried for fresh peers while a torrent is
 * running - for *every* non-private torrent with DHT eligible (see
 * TorrentSession.dhtEligible()), not just a genuinely trackerless one as originally scoped:
 * DHT is now a routine concurrent peer source alongside whatever a tracker itself provides,
 * not just a trackerless-only mechanism or a last-resort backstop for total tracker failure.
 * Mirrors what a real tracker's own announce interval already does, just user-tunable rather
 * than tracker-dictated. Read once per `start()` (same "fixed for this torrent's run, re-read
 * on the next start()" precedent a real tracker's own interval already follows - a
 * live-scheduled task's period can't be changed mid-flight without cancelling and rebuilding
 * it). Default 300s (5 minutes) - deliberately not shortened to "every few seconds": DHT
 * re-querying the same info hash that often is poor DHT citizenship (real clients typically
 * use a multi-minute cadence, similar to tracker announce intervals) and risks well-behaved
 * remote nodes deprioritizing overly-frequent queries; the actual bottleneck this doesn't fix
 * is routing-table richness, a separate concern. Same **no** "0/negative means unlimited"
 * treatment as the fields above, for the same reason.
 *
 * <p>dhtRefreshIntervalSeconds (design_docs/0028's own 2026-08-30 addendum) is the "routing-
 * table richness" fix dhtReannounceIntervalSeconds's own Javadoc above defers to -
 * how often a background tick re-queries whichever DHT routing-table bucket has gone longest
 * without activity, reaching parts of the 160-bit id space a one-time startup bootstrap lookup
 * never touches (that lookup only explores the neighborhood near our own node id). Unlike
 * dhtReannounceIntervalSeconds, this drives an engine-wide scheduled task
 * (TorrentEngine's maintenanceScheduler) rather than a per-torrent one, so a live change here
 * takes effect on the engine's next construction/restart, not retroactively - the same
 * "a ScheduledExecutorService's period can't change mid-flight" limitation, just at engine
 * scope instead of per-torrent scope. Default 300s (5 minutes) - each tick only issues one
 * find_node lookup against a single bucket, much lighter than a full get_peers reannounce, so
 * a shorter-than-libtorrent-typical (~15 minute) default is reasonable DHT etiquette while
 * still visibly filling in the table faster after a fresh start. Same **no** "0/negative means
 * unlimited" treatment as the fields above, for the same reason.
 *
 * <p>watchFolderPollIntervalSeconds (design_docs/0056's own 2026-09-06 addendum, closing that
 * doc's own deferred "configurable poll interval" item) is how often scanWatchFolder() checks
 * the watch directory for new/stabilized files - same "engine-wide scheduled task, takes effect
 * on the engine's next construction/restart, not retroactively" shape as
 * dhtRefreshIntervalSeconds just above, for the same underlying reason. Default 30s, matching
 * the fixed cadence this replaces. Same **no** "0/negative means unlimited" treatment as the
 * fields above - a poll interval of "never" would just mean the feature silently stops working,
 * not a meaningful "unlimited" the way a rate limit or seeding ratio has one.
 *
 * <p>authEnabled (design_docs/0061) gates every /api/* request (and the /ws/torrents
 * WebSocket) behind a bearer token once true - genuinely live, checked fresh on every request
 * by AuthenticationFilter (grimtorrenter-app), no restart needed. Default false, like the rate
 * limits/seeding limits/watch folder - a feature that can lock a user out of their own API if
 * misconfigured is a bigger surprise to default on than DHT/incoming-connections ever were.
 * The actual password lives in grimtorrenter-app's own AuthStore/auth.json, deliberately not a
 * field on this record - GET /api/settings echoes this whole record back verbatim, and a
 * password hash must never be reachable through it. SettingsResource itself refuses to
 * persist authEnabled=true unless a password already exists, so this flag can never end up
 * true with nothing to log in with.
 *
 * <p>authTokenTtlDays (design_docs/0061's own addendum) is how many days of no use before a
 * bearer token issued by AuthResource.login() is treated as expired - sliding, not fixed from
 * issue: SessionTokenStore refreshes it on every validated request, so this is really "how
 * long since you were last seen," not "how often you must re-enter the password." Genuinely
 * live - SessionTokenStore reads it fresh on every issue()/validate() call, so a change here
 * takes effect immediately, including for tokens already issued. Default 30. Same **no**
 * "0/negative means unlimited" treatment as eventLogRetentionDays/watchFolderRetentionDays -
 * silently normalized to the default by the compact constructor below, not rejected at the
 * REST boundary; a session store that can be told to never expire a token is exactly the kind
 * of unbounded-lifetime credential this field exists to prevent.
 *
 * <p>lsdEnabled/lsdAnnounceIntervalSeconds (design_docs/0062) govern BEP 14 Local Service
 * Discovery - an IPv4 multicast announce that finds peers already on the same LAN, the last
 * piece of TODO.md's original peer-discovery backlog. Same restart-required shape as
 * dhtEnabled/dhtRefreshIntervalSeconds above: LsdService is a real socket resource created once
 * at TorrentEngine construction, and lsdAnnounceIntervalSeconds drives a maintenanceScheduler
 * period that can't change mid-flight - a live edit to either takes effect on the engine's next
 * construction/restart, not retroactively. Default true for lsdEnabled (matches
 * dhtEnabled/acceptIncomingConnections both defaulting on); default 300s for
 * lsdAnnounceIntervalSeconds, the same LAN-announce cadence already used for
 * dhtReannounceIntervalSeconds/dhtRefreshIntervalSeconds. Same **no** "0/negative means
 * unlimited" treatment as every other interval field above, for the same reason.
 *
 * <p>lsdEnabled is boxed ({@code Boolean}), not primitive, specifically so the compact
 * constructor below can tell "absent from a pre-0062 settings.json" (deserializes to
 * {@code null}) apart from "explicitly set" - a primitive {@code boolean} would
 * deserialize a missing field to {@code false} with no way to distinguish that from an
 * explicit opt-out, silently disabling LSD for every upgrading user instead of applying
 * the documented true default. Same null-check idiom as encryptionMode/theme above.
 *
 * <p>utpEnabled (design_docs/0074's slice 3) gates real inbound µTP (BEP 29) connections - off
 * by default, unlike dhtEnabled/acceptIncomingConnections/lsdEnabled, since slices 1-4 only ever
 * give this codebase an interim, deliberately unsophisticated congestion window (a fixed send
 * cap, no LEDBAT delay-based backoff yet), not yet a polite citizen on a connection shared with
 * anything else - see design_docs/0074's own cost/benefit section. Same restart-required shape
 * as dhtEnabled/acceptIncomingConnections: DhtNode's µTP acceptor is wired (or not) once, at
 * TorrentEngine construction. Primitive boolean, not boxed like lsdEnabled - false is already
 * the correct value for a pre-0074 settings.json missing this field entirely (no
 * inbound-µTP-support default to preserve, unlike lsdEnabled's true default), so there's no
 * absent-vs-explicitly-false distinction worth making here.
 *
 * <p>utpConnectTimeoutSeconds (design_docs/0074's slice 4) bounds how long TorrentSession's own
 * outbound µTP-first attempt waits for a peer to answer before falling back to plain TCP - a
 * peer that never answers µTP (most peers today) must not add several seconds of latency to
 * every outbound connection attempt. Genuinely live, unlike utpEnabled - read fresh by
 * TorrentSession on every connection attempt (the same Supplier-based pattern encryptionMode/
 * dhtReannounceIntervalSeconds already use), since there's no socket/resource tied to this
 * value's lifetime the way there is for utpEnabled's own DhtNode-side wiring. Same **no**
 * "0/negative means unlimited" treatment as dhtReannounceIntervalSeconds/
 * magnetFetchTimeBudgetSeconds and for the same reason - there's no sensible "unlimited" for a
 * connect timeout, so 0/negative is silently normalized to the default (2s) by the compact
 * constructor below instead.
 *
 * <p>finishedNoticesSkipOtherApps (design_docs/0115) leaves a download that another app asked
 * for through the qBittorrent-compatible API (AddedVia.QBITTORRENT_API) out of the attention
 * list's "finished" notices. Off by default: most people still want to know, and the notice is
 * what stops a torrent seeding unnoticed. Read live, on each evaluation. A plain boolean - false
 * is the right value for a settings.json from before this existed.
 *
 * <p>downloadsFolderShownAs (design_docs/0118) is the downloads folder as the person using the
 * app sees it - the host side of a container's volume mapping, say. For display only: it is put
 * in front of a torrent's path when that is shown, and never opened, resolved or written to.
 * Empty (the default, and what a settings.json from before this existed reads as) means "not
 * told", and paths are then shown relative to the downloads folder. Read live.
 */
public record Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                        long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                        boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                        long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                        EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                        boolean seedRatioLimitEnabled, double seedRatioLimit,
                        boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                        int eventLogRetentionDays,
                        boolean watchFolderEnabled, int watchFolderRetentionDays,
                        ThemePreference theme,
                        int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                        int magnetFetchConcurrencyLimit,
                        int dhtReannounceIntervalSeconds,
                        int dhtRefreshIntervalSeconds,
                        int watchFolderPollIntervalSeconds,
                        boolean authEnabled,
                        int authTokenTtlDays,
                        Boolean lsdEnabled,
                        int lsdAnnounceIntervalSeconds,
                        int maxConnectionsPerTorrent,
                        boolean utpEnabled,
                        int utpConnectTimeoutSeconds,
                        boolean blocklistEnabled,
                        String blocklistSource,
                        Integer blocklistRefreshHours,
                        boolean proxyEnabled,
                        String proxyHost,
                        int proxyPort,
                        String proxyUsername,
                        Boolean proxyBlockUnsupported,
                        boolean finishedNoticesSkipOtherApps,
                        String downloadsFolderShownAs) {

    /** design_docs/0078 - weekly, a common cadence for public lists (most publish daily at
     * most, and re-downloading more often just costs the publisher bandwidth). */
    private static final int DEFAULT_BLOCKLIST_REFRESH_HOURS = 168;

    /** design_docs/0072 - the global default a per-torrent TorrentLimitOverride inherits from
     * unless it sets its own. Unlike the rate-limit fields above, a per-torrent connection-count
     * override (and this global default) is resolved once, at TorrentSession construction/
     * restore time only - a Semaphore's permit count can't be live-resized the way RateLimiter
     * re-reads its limit on every acquire(). A change here (or to a per-torrent override) takes
     * effect only the next time the affected torrent(s) are constructed - a full app restart, or
     * a remove-and-re-add for a single torrent - not on a plain pause/resume, since
     * pauseTorrent()/resumeTorrent() reuse the same TorrentSession object rather than
     * recreating it. Matches this codebase's existing restart-required precedent
     * (dhtEnabled/acceptIncomingConnections) rather than the fully-live precedent rate limits
     * get. */
    private static final int DEFAULT_MAX_CONNECTIONS_PER_TORRENT = 30;

    private static final int DEFAULT_AUTH_TOKEN_TTL_DAYS = 30;
    /** design_docs/0062 - see this record's own class-level Javadoc for why 300s (matching
     * dhtReannounceIntervalSeconds/dhtRefreshIntervalSeconds) is a reasonable LSD cadence. */
    private static final int DEFAULT_LSD_ANNOUNCE_INTERVAL_SECONDS = 300;

    private static final int DEFAULT_EVENT_LOG_RETENTION_DAYS = 30;
    private static final int DEFAULT_WATCH_FOLDER_RETENTION_DAYS = 7;
    private static final String DEFAULT_SCHEDULE_START = "23:00";
    private static final String DEFAULT_SCHEDULE_END = "07:00";
    /** Starting values shown once a user enables a disabled seeding limit - meaningless while
     * disabled, same spirit as DEFAULT_SCHEDULE_START/END above. */
    private static final double DEFAULT_SEED_RATIO_LIMIT = 2.0;
    private static final long DEFAULT_SEED_TIME_LIMIT_MINUTES = 24 * 60;
    /** design_docs/0028's addendum. Overall wall-clock budget for one magnet-add's whole
     * metadata-fetch phase (tracker or DHT path) - a bounded retry loop, not a single batch,
     * keeps re-announcing/re-querying and racing fresh candidates until this elapses or one
     * succeeds. */
    private static final int DEFAULT_MAGNET_FETCH_TIME_BUDGET_SECONDS = 90;
    /** How many peer candidates one round of the retry loop above races concurrently - also
     * drives the tracker announce's own num_want, so raising this actually asks trackers for
     * more too, not just using more of a fixed-size response. */
    private static final int DEFAULT_MAGNET_FETCH_CANDIDATES_PER_ROUND = 50;
    /** Engine-wide cap (LiveResizableSemaphore) on simultaneous in-flight metadata-fetch
     * connection attempts across every magnet-add happening at once - bounds total socket
     * fan-out regardless of how many magnets or rounds are concurrently in progress. */
    private static final int DEFAULT_MAGNET_FETCH_CONCURRENCY_LIMIT = 64;
    /** design_docs/0036's own addendum - see this record's own class-level Javadoc for the
     * DHT-etiquette reasoning behind 300s rather than something much shorter. */
    private static final int DEFAULT_DHT_REANNOUNCE_INTERVAL_SECONDS = 300;
    /** design_docs/0028's own 2026-08-30 addendum - see this record's own class-level Javadoc
     * for why 300s is reasonable here despite being much shorter than libtorrent's own ~15
     * minute bucket-refresh cadence. */
    private static final int DEFAULT_DHT_REFRESH_INTERVAL_SECONDS = 300;
    /** design_docs/0056's own 2026-09-06 addendum - matches the fixed 30s cadence this field
     * replaces. */
    private static final int DEFAULT_WATCH_FOLDER_POLL_INTERVAL_SECONDS = 30;
    /** design_docs/0074's slice 4 - short enough that a peer not answering µTP doesn't
     * meaningfully delay falling back to TCP, per the user's own explicit call on the tradeoff. */
    private static final int DEFAULT_UTP_CONNECT_TIMEOUT_SECONDS = 2;

    /** Backfills encryptionMode to PREFERRED when null - the common case being a settings.json
     * persisted before this field existed, which Jackson otherwise deserializes with this
     * field simply absent. Every caller, including Jackson's own record deserialization,
     * goes through the canonical constructor this compact form guards, so this is the one
     * place the default actually needs enforcing - the secondary constructors below already
     * pass PREFERRED explicitly and are unaffected. Same defensive-compact-constructor idiom
     * InfoHash already uses in this codebase. See design_docs/0052. */
    public Settings {
        if (encryptionMode == null) {
            encryptionMode = EncryptionMode.PREFERRED;
        }
        if (eventLogRetentionDays <= 0) {
            eventLogRetentionDays = DEFAULT_EVENT_LOG_RETENTION_DAYS;
        }
        if (watchFolderRetentionDays <= 0) {
            watchFolderRetentionDays = DEFAULT_WATCH_FOLDER_RETENTION_DAYS;
        }
        if (theme == null) {
            theme = ThemePreference.SYSTEM;
        }
        // Never "unlimited" for the same reason eventLogRetentionDays/watchFolderRetentionDays
        // aren't - see design_docs/0028's addendum. A user can still set any of these
        // generously high (that's the point of them being editable), just not to a degenerate
        // value that would mean "never give up" or "no concurrency bound at all."
        if (magnetFetchTimeBudgetSeconds <= 0) {
            magnetFetchTimeBudgetSeconds = DEFAULT_MAGNET_FETCH_TIME_BUDGET_SECONDS;
        }
        if (magnetFetchCandidatesPerRound <= 0) {
            magnetFetchCandidatesPerRound = DEFAULT_MAGNET_FETCH_CANDIDATES_PER_ROUND;
        }
        if (magnetFetchConcurrencyLimit <= 0) {
            magnetFetchConcurrencyLimit = DEFAULT_MAGNET_FETCH_CONCURRENCY_LIMIT;
        }
        if (dhtReannounceIntervalSeconds <= 0) {
            dhtReannounceIntervalSeconds = DEFAULT_DHT_REANNOUNCE_INTERVAL_SECONDS;
        }
        if (dhtRefreshIntervalSeconds <= 0) {
            dhtRefreshIntervalSeconds = DEFAULT_DHT_REFRESH_INTERVAL_SECONDS;
        }
        if (watchFolderPollIntervalSeconds <= 0) {
            watchFolderPollIntervalSeconds = DEFAULT_WATCH_FOLDER_POLL_INTERVAL_SECONDS;
        }
        if (authTokenTtlDays <= 0) {
            authTokenTtlDays = DEFAULT_AUTH_TOKEN_TTL_DAYS;
        }
        if (lsdAnnounceIntervalSeconds <= 0) {
            lsdAnnounceIntervalSeconds = DEFAULT_LSD_ANNOUNCE_INTERVAL_SECONDS;
        }
        if (lsdEnabled == null) {
            lsdEnabled = true;
        }
        if (maxConnectionsPerTorrent <= 0) {
            maxConnectionsPerTorrent = DEFAULT_MAX_CONNECTIONS_PER_TORRENT;
        }
        if (utpConnectTimeoutSeconds <= 0) {
            utpConnectTimeoutSeconds = DEFAULT_UTP_CONNECT_TIMEOUT_SECONDS;
        }
        // design_docs/0078. A boxed Integer so an absent field (a settings.json from before this
        // existed) can be told apart from an explicit 0, which means "never refresh
        // automatically" - unlike every other interval on this record, where 0 is degenerate. A
        // negative value has no meaning and takes the default too.
        if (blocklistRefreshHours == null || blocklistRefreshHours < 0) {
            blocklistRefreshHours = DEFAULT_BLOCKLIST_REFRESH_HOURS;
        }
        if (blocklistSource == null) {
            blocklistSource = "";
        }
        // design_docs/0079. Boxed so an absent field (a settings.json from before proxy support)
        // can be told apart from an explicit false: the safe default is to turn off everything a
        // proxy can't carry, and only someone who deliberately switched that off gets false.
        if (proxyBlockUnsupported == null) {
            proxyBlockUnsupported = true;
        }
        if (proxyHost == null) {
            proxyHost = "";
        }
        if (proxyUsername == null) {
            proxyUsername = "";
        }
        // design_docs/0118. Absent in a settings.json from before this existed.
        downloadsFolderShownAs = downloadsFolderShownAs == null ? "" : downloadsFolderShownAs.strip();
    }

    /** Same as the canonical constructor above but without downloadsFolderShownAs - for every
     * caller that predates design_docs/0118, defaulting it to "not told". Same "add a sibling
     * overload, touch zero existing call sites" pattern as below. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent,
                     boolean utpEnabled,
                     int utpConnectTimeoutSeconds,
                     boolean blocklistEnabled,
                     String blocklistSource,
                     Integer blocklistRefreshHours,
                     boolean proxyEnabled,
                     String proxyHost,
                     int proxyPort,
                     String proxyUsername,
                     Boolean proxyBlockUnsupported,
                     boolean finishedNoticesSkipOtherApps) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                proxyEnabled, proxyHost, proxyPort, proxyUsername, proxyBlockUnsupported,
                finishedNoticesSkipOtherApps, "");
    }

    /** Same as the canonical constructor above but without finishedNoticesSkipOtherApps - for
     * every caller that predates design_docs/0115, defaulting it off. Same "add a sibling
     * overload, touch zero existing call sites" pattern as below. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent,
                     boolean utpEnabled,
                     int utpConnectTimeoutSeconds,
                     boolean blocklistEnabled,
                     String blocklistSource,
                     Integer blocklistRefreshHours,
                     boolean proxyEnabled,
                     String proxyHost,
                     int proxyPort,
                     String proxyUsername,
                     Boolean proxyBlockUnsupported) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                proxyEnabled, proxyHost, proxyPort, proxyUsername, proxyBlockUnsupported,
                false);
    }

    /** Same as the canonical constructor above but without the five proxy fields - for every
     * caller that predates design_docs/0079 (the blocklist-era constructor below and, through it,
     * every older one), defaulting to no proxy. Same "add a sibling overload, touch zero existing
     * call sites" pattern used for every prior field addition to this record. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent,
                     boolean utpEnabled,
                     int utpConnectTimeoutSeconds,
                     boolean blocklistEnabled,
                     String blocklistSource,
                     Integer blocklistRefreshHours) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                false, "", 0, "", null);
    }

    /** Same as the canonical constructor above but without the three blocklist fields - for every
     * caller that predates design_docs/0078 (every secondary constructor below, plus any direct
     * thirty-seven-arg caller), defaulting to disabled with no source. Same "add a sibling
     * overload, touch zero existing call sites" pattern used for every prior field addition to
     * this record. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent,
                     boolean utpEnabled,
                     int utpConnectTimeoutSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, false, "", null);
    }

    /** Same as the canonical constructor above but without utpConnectTimeoutSeconds - for every
     * caller that predates this addition (every secondary constructor below, plus any direct
     * thirty-five-arg caller), defaulting to 0 (the compact constructor above normalizes that to
     * DEFAULT_UTP_CONNECT_TIMEOUT_SECONDS, so passing 0 here is equivalent to passing the
     * default explicitly). Same "add a sibling overload, touch zero existing call sites" pattern
     * used for every prior field addition to this record. See design_docs/0074's slice 4. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent,
                     boolean utpEnabled) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled, 0);
    }

    /** Same as the canonical constructor above but without utpEnabled - for every caller that
     * predates this addition (every secondary constructor below, plus any direct
     * thirty-four-arg caller), defaulting to false (no inbound µTP support - see this record's
     * own class-level Javadoc for why that's the only sensible default). Same "add a sibling
     * overload, touch zero existing call sites" pattern used for every prior field addition to
     * this record. See design_docs/0074's slice 3. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds,
                     int maxConnectionsPerTorrent) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, false);
    }

    /** Same as the canonical constructor above but without maxConnectionsPerTorrent - for
     * every caller that predates this addition (every secondary constructor below, plus any
     * direct thirty-arg caller), defaulting it (the compact constructor above normalizes 0 to
     * DEFAULT_MAX_CONNECTIONS_PER_TORRENT, so passing 0 here is equivalent to passing the
     * default explicitly). Same "add a sibling overload, touch zero existing call sites"
     * pattern used for every prior field addition to this record. See design_docs/0072. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays,
                     Boolean lsdEnabled,
                     int lsdAnnounceIntervalSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, 0);
    }

    /** Same as the canonical constructor above but without lsdEnabled/lsdAnnounceIntervalSeconds
     * - for every caller that predates this addition (every secondary constructor below, plus
     * any direct twenty-nine-arg caller), defaulting lsdEnabled to true (matches
     * dhtEnabled/acceptIncomingConnections) and lsdAnnounceIntervalSeconds to 0 (the compact
     * constructor above normalizes that to DEFAULT_LSD_ANNOUNCE_INTERVAL_SECONDS, so passing 0
     * here is equivalent to passing the default explicitly). Same "add a sibling overload, touch
     * zero existing call sites" pattern used for every prior field addition to this record. See
     * design_docs/0062. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled,
                     int authTokenTtlDays) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, true, 0);
    }

    /** Same as the canonical constructor above but without authTokenTtlDays - for every caller
     * that predates this addition (every secondary constructor below, plus any direct
     * twenty-six-arg caller), defaulting to 0 (the compact constructor above normalizes that
     * to DEFAULT_AUTH_TOKEN_TTL_DAYS, so passing 0 here is equivalent to passing the default
     * explicitly). Same "add a sibling overload, touch zero existing call sites" pattern used
     * for every prior field addition to this record. See design_docs/0061's own addendum. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds,
                     boolean authEnabled) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                0);
    }

    /** Same as the canonical constructor above but without authEnabled - for every caller that
     * predates this addition (every secondary constructor below, plus any direct
     * twenty-five-arg caller), defaulting to false. Same "add a sibling overload, touch zero
     * existing call sites" pattern used for every prior field addition to this record. See
     * design_docs/0061. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds,
                     int watchFolderPollIntervalSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, false);
    }

    /** Same as the canonical constructor above but without watchFolderPollIntervalSeconds -
     * for every caller that predates this addition (every secondary constructor below, plus any
     * direct twenty-four-arg caller, e.g. WatchFolderTest's settingsWithWatchFolder()),
     * defaulting it (the compact constructor above normalizes 0 to the real default, so passing
     * 0 here is equivalent to passing the default explicitly). Same "add a sibling overload,
     * touch zero existing call sites" pattern used for every prior field addition to this
     * record. See design_docs/0056's own 2026-09-06 addendum. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds,
                     int dhtRefreshIntervalSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, 0);
    }

    /** Same as the canonical constructor above but without dhtRefreshIntervalSeconds - for
     * every caller that predates this addition (every secondary constructor below, plus any
     * direct twenty-three-arg caller), defaulting it (the compact constructor above normalizes
     * 0 to the real default, so passing 0 here is equivalent to passing the default
     * explicitly). Same "add a sibling overload, touch zero existing call sites" pattern used
     * for every prior field addition to this record. See design_docs/0028's own 2026-08-30
     * addendum. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit,
                     int dhtReannounceIntervalSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, 0);
    }

    /** Same as the canonical constructor above but without dhtReannounceIntervalSeconds
     * - for every caller that predates this addition (every secondary constructor below, plus
     * any direct twenty-two-arg caller), defaulting it (the compact constructor above
     * normalizes 0 to the real default, so passing 0 here is equivalent to passing the default
     * explicitly). Same "add a sibling overload, touch zero existing call sites" pattern used
     * for every prior field addition to this record. See design_docs/0036's own addendum. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme,
                     int magnetFetchTimeBudgetSeconds, int magnetFetchCandidatesPerRound,
                     int magnetFetchConcurrencyLimit) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit, 0);
    }

    /** Same as the canonical constructor above but without the three magnetFetch* fields - for
     * every caller that predates this addition (every secondary constructor below, plus any
     * direct nineteen-arg caller), defaulting all three (the compact constructor above
     * normalizes 0 to each real default, so passing 0 here is equivalent to passing the
     * default explicitly). Same "add a sibling overload, touch zero existing call sites"
     * pattern used for every prior field addition to this record. See design_docs/0028's
     * addendum. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays,
                     ThemePreference theme) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                0, 0, 0);
    }

    /** Same as the canonical constructor above but without theme - for every caller that
     * predates the theme switcher's addition of it (every secondary constructor below, plus any
     * direct eighteen-arg caller, e.g. WatchFolderTest's settingsWithWatchFolder()), defaulting to
     * ThemePreference.SYSTEM. Same "add a sibling overload, touch zero existing call sites"
     * pattern used for every prior field addition to this record. See design_docs/0032's "Manual theme switcher" section. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays,
                     boolean watchFolderEnabled, int watchFolderRetentionDays) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays,
                ThemePreference.SYSTEM);
    }

    /** Same as the canonical constructor above but without watchFolderEnabled/
     * watchFolderRetentionDays - for every caller that predates the watch folder's addition
     * (every secondary constructor below, plus any direct sixteen-arg caller), defaulting to
     * disabled/DEFAULT_WATCH_FOLDER_RETENTION_DAYS. Same "add a sibling overload, touch zero
     * existing call sites" pattern used for every prior field addition to this record. See
     * design_docs/0056. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes,
                     int eventLogRetentionDays) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, false, DEFAULT_WATCH_FOLDER_RETENTION_DAYS);
    }

    /** Same as the canonical constructor above but without eventLogRetentionDays or
     * watchFolderEnabled/watchFolderRetentionDays - for every caller that predates library
     * events' addition (every secondary constructor below, plus the two tests that construct
     * the previously-canonical fifteen-arg form directly), defaulting to
     * DEFAULT_EVENT_LOG_RETENTION_DAYS/disabled/DEFAULT_WATCH_FOLDER_RETENTION_DAYS. Same "add
     * a sibling overload, touch zero existing call sites" pattern used for every prior field
     * addition to this record. See design_docs/0055. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds,
                     boolean seedRatioLimitEnabled, double seedRatioLimit,
                     boolean seedTimeLimitEnabled, long seedTimeLimitMinutes) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, DEFAULT_EVENT_LOG_RETENTION_DAYS);
    }

    /** Convenience constructor for every caller that doesn't care about the rate-limit
     * schedule or encryption mode (most of this project's existing tests, which predate
     * both) - defaults the schedule to disabled with placeholder times and encryption mode to
     * PREFERRED, matching defaults()' own defaults. Same "add a sibling overload, touch zero
     * existing call sites" pattern already used for RateLimiters/enableDht/
     * acceptIncomingConnections - see design_docs/0042. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                false, DEFAULT_SCHEDULE_START, DEFAULT_SCHEDULE_END, 0, 0, EncryptionMode.PREFERRED, 0,
                false, DEFAULT_SEED_RATIO_LIMIT, false, DEFAULT_SEED_TIME_LIMIT_MINUTES);
    }

    /** Same as the nine-arg constructor above but with an explicit rate-limit schedule and
     * PREFERRED encryption mode - for callers that predate encryptionMode's addition but do
     * care about the schedule. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, EncryptionMode.PREFERRED, 0,
                false, DEFAULT_SEED_RATIO_LIMIT, false, DEFAULT_SEED_TIME_LIMIT_MINUTES);
    }

    /** Same as the ten-arg constructor above but with an explicit encryption mode - for
     * callers that predate rateLimitBurstSeconds' addition but do care about encryption mode.
     * See design_docs/0053. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode, 0,
                false, DEFAULT_SEED_RATIO_LIMIT, false, DEFAULT_SEED_TIME_LIMIT_MINUTES);
    }

    /** Same as the eleven-arg constructor above but with an explicit rateLimitBurstSeconds -
     * for callers that predate seeding limits' addition but do care about burst. See
     * design_docs/0054. */
    public Settings(boolean dhtEnabled, boolean acceptIncomingConnections,
                     long uploadRateLimitBytesPerSec, long downloadRateLimitBytesPerSec,
                     boolean rateLimitScheduleEnabled, String rateLimitScheduleStart, String rateLimitScheduleEnd,
                     long scheduledUploadRateLimitBytesPerSec, long scheduledDownloadRateLimitBytesPerSec,
                     EncryptionMode encryptionMode, long rateLimitBurstSeconds) {
        this(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, false, DEFAULT_SEED_RATIO_LIMIT, false, DEFAULT_SEED_TIME_LIMIT_MINUTES);
    }

    /** A copy with the three blocklist fields replaced (design_docs/0078) - for callers (mainly
     * tests) that want "these settings, but with the blocklist configured" without spelling out
     * every other field. */
    public Settings withBlocklist(boolean enabled, String source, int refreshHours) {
        return new Settings(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec,
                downloadRateLimitBytesPerSec, rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, enabled, source, refreshHours,
                proxyEnabled, proxyHost, proxyPort, proxyUsername, proxyBlockUnsupported,
                finishedNoticesSkipOtherApps, downloadsFolderShownAs);
    }

    /** A copy with the proxy fields replaced (design_docs/0079) - same purpose as
     * withBlocklist() above. */
    public Settings withProxy(boolean enabled, String host, int port, String username, boolean blockUnsupported) {
        return new Settings(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec,
                downloadRateLimitBytesPerSec, rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                enabled, host, port, username, blockUnsupported, finishedNoticesSkipOtherApps,
                downloadsFolderShownAs);
    }

    /** A copy with finishedNoticesSkipOtherApps replaced (design_docs/0115) - same purpose as
     * withBlocklist() above. */
    public Settings withFinishedNoticesSkipOtherApps(boolean skip) {
        return new Settings(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                proxyEnabled, proxyHost, proxyPort, proxyUsername, proxyBlockUnsupported,
                skip, downloadsFolderShownAs);
    }

    /** A copy with downloadsFolderShownAs replaced (design_docs/0118) - same purpose as
     * withBlocklist() above. */
    public Settings withDownloadsFolderShownAs(String shownAs) {
        return new Settings(dhtEnabled, acceptIncomingConnections, uploadRateLimitBytesPerSec, downloadRateLimitBytesPerSec,
                rateLimitScheduleEnabled, rateLimitScheduleStart, rateLimitScheduleEnd,
                scheduledUploadRateLimitBytesPerSec, scheduledDownloadRateLimitBytesPerSec, encryptionMode,
                rateLimitBurstSeconds, seedRatioLimitEnabled, seedRatioLimit, seedTimeLimitEnabled,
                seedTimeLimitMinutes, eventLogRetentionDays, watchFolderEnabled, watchFolderRetentionDays, theme,
                magnetFetchTimeBudgetSeconds, magnetFetchCandidatesPerRound, magnetFetchConcurrencyLimit,
                dhtReannounceIntervalSeconds, dhtRefreshIntervalSeconds, watchFolderPollIntervalSeconds, authEnabled,
                authTokenTtlDays, lsdEnabled, lsdAnnounceIntervalSeconds, maxConnectionsPerTorrent, utpEnabled,
                utpConnectTimeoutSeconds, blocklistEnabled, blocklistSource, blocklistRefreshHours,
                proxyEnabled, proxyHost, proxyPort, proxyUsername, proxyBlockUnsupported,
                finishedNoticesSkipOtherApps, shownAs);
    }

    /** Both rate limits (base and scheduled) default to unlimited (0) - opting into a cap is
     * a deliberate user action, not a surprise out-of-the-box slowdown. The schedule itself
     * defaults to disabled. Encryption mode defaults to PREFERRED - see this record's own
     * Javadoc for why that default differs from the rate limits' opt-in default. Burst
     * defaults to 0, meaning "the original 1-second default" - see this record's own Javadoc.
     * Both seeding limits default disabled, same opt-in reasoning as the rate limits.
     *
     * <p>utpEnabled defaults true here (design_docs/0074's slice 5, confirmed with the user) -
     * unlike every other field on this record, this can't be done by changing what any of the
     * telescoping constructors above default utpEnabled to, since every one of those
     * legitimately needs to keep defaulting it false for its own already-established "predates
     * this field" callers. Instead this builds the ordinary defaults first, then reconstructs
     * with every field read back via its own accessor except utpEnabled - keeping every other
     * default defined in exactly one place (the four-arg constructor chain above) while only
     * this one factory method's own result actually differs. See that field's own Javadoc for
     * why a fresh settings.json is the only thing this can affect - an existing install's
     * already-persisted file (explicit false, or missing the field entirely) reads back false
     * either way, a primitive boolean having no absent-vs-explicit-false distinction to exploit
     * the way lsdEnabled's own boxed Boolean does. */
    public static Settings defaults() {
        Settings base = new Settings(true, true, 0, 0);
        return new Settings(base.dhtEnabled(), base.acceptIncomingConnections(),
                base.uploadRateLimitBytesPerSec(), base.downloadRateLimitBytesPerSec(),
                base.rateLimitScheduleEnabled(), base.rateLimitScheduleStart(), base.rateLimitScheduleEnd(),
                base.scheduledUploadRateLimitBytesPerSec(), base.scheduledDownloadRateLimitBytesPerSec(),
                base.encryptionMode(), base.rateLimitBurstSeconds(),
                base.seedRatioLimitEnabled(), base.seedRatioLimit(),
                base.seedTimeLimitEnabled(), base.seedTimeLimitMinutes(),
                base.eventLogRetentionDays(),
                base.watchFolderEnabled(), base.watchFolderRetentionDays(),
                base.theme(),
                base.magnetFetchTimeBudgetSeconds(), base.magnetFetchCandidatesPerRound(),
                base.magnetFetchConcurrencyLimit(),
                base.dhtReannounceIntervalSeconds(),
                base.dhtRefreshIntervalSeconds(),
                base.watchFolderPollIntervalSeconds(),
                base.authEnabled(),
                base.authTokenTtlDays(),
                base.lsdEnabled(),
                base.lsdAnnounceIntervalSeconds(),
                base.maxConnectionsPerTorrent(),
                true, // utpEnabled - the one field this factory changes, see this method's own Javadoc
                base.utpConnectTimeoutSeconds());
    }
}
