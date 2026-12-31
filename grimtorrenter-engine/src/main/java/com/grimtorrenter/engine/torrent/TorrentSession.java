package com.grimtorrenter.engine.torrent;

import com.grimtorrenter.engine.GuardedTask;
import com.grimtorrenter.engine.blocklist.IpFilter;
import com.grimtorrenter.engine.proxy.ProxyProvider;
import com.grimtorrenter.engine.dht.DhtNode;
import com.grimtorrenter.engine.metainfo.TorrentFile;
import com.grimtorrenter.engine.metainfo.TorrentMetadata;
import com.grimtorrenter.engine.mse.EncryptionMode;
import com.grimtorrenter.engine.peer.PeerConnection;
import com.grimtorrenter.engine.peer.PeerConnectionListener;
import com.grimtorrenter.engine.peer.PeerActivity;
import com.grimtorrenter.engine.peer.PeerSource;
import com.grimtorrenter.engine.peer.PeerTransportType;
import com.grimtorrenter.engine.peerwire.Bitfield;
import com.grimtorrenter.engine.peerwire.Cancel;
import com.grimtorrenter.engine.peerwire.Choke;
import com.grimtorrenter.engine.peerwire.Extended;
import com.grimtorrenter.engine.peerwire.Handshake;
import com.grimtorrenter.engine.peerwire.Have;
import com.grimtorrenter.engine.peerwire.Interested;
import com.grimtorrenter.engine.peerwire.KeepAlive;
import com.grimtorrenter.engine.peerwire.NotInterested;
import com.grimtorrenter.engine.peerwire.PeerMessage;
import com.grimtorrenter.engine.peerwire.Piece;
import com.grimtorrenter.engine.peerwire.Port;
import com.grimtorrenter.engine.peerwire.Request;
import com.grimtorrenter.engine.peerwire.Unchoke;
import com.grimtorrenter.engine.pex.PexCodec;
import com.grimtorrenter.engine.pex.PexMessage;
import com.grimtorrenter.engine.piece.FilePriorities;
import com.grimtorrenter.engine.piece.FilePriority;
import com.grimtorrenter.engine.piece.PieceAvailability;
import com.grimtorrenter.engine.piece.PieceManager;
import com.grimtorrenter.engine.piece.PieceState;
import com.grimtorrenter.engine.piece.RarestFirstPieceSelectionStrategy;
import com.grimtorrenter.engine.ratelimit.AppliedLimit;
import com.grimtorrenter.engine.ratelimit.RateLimiters;
import com.grimtorrenter.engine.stats.HistoryResolution;
import com.grimtorrenter.engine.stats.TransferDelta;
import com.grimtorrenter.engine.stats.TransferHistory;
import com.grimtorrenter.engine.stats.TransferRate;
import com.grimtorrenter.engine.storage.FileHandlePool;
import com.grimtorrenter.engine.storage.StorageException;
import com.grimtorrenter.engine.storage.TorrentStorage;
import com.grimtorrenter.engine.tracker.NoOpTrackerClient;
import com.grimtorrenter.engine.tracker.PeerAddress;
import com.grimtorrenter.engine.tracker.PeerId;
import com.grimtorrenter.engine.tracker.TrackerClient;
import com.grimtorrenter.engine.tracker.TrackerEvent;
import com.grimtorrenter.engine.tracker.TrackerRequest;
import com.grimtorrenter.engine.tracker.TrackerResponse;
import com.grimtorrenter.engine.tracker.TrackerStatus;
import com.grimtorrenter.engine.utp.UtpSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/**
 * The orchestrator: wires TrackerClient + PeerConnections + PieceManager +
 * TorrentStorage into a running download. See design_docs/0017 for the
 * scope calls made in this class (startup behavior, connection limits,
 * scheduling, known imperfections).
 */
public final class TorrentSession implements AutoCloseable {

    /** java.lang.System.Logger, not a logging framework dependency - grimtorrenter-engine
     * stays Quarkus-free per design_docs/0005; this is the JDK's own logging facade. */
    private static final System.Logger LOG = System.getLogger(TorrentSession.class.getName());

    /** Peers asked for per tracker announce. 200, not BEP 3's default of 50: in a real swarm only
     * a few percent of the addresses a tracker returns accept an outbound connection, so 50 left
     * a session with two or three usable peers. A 200-peer UDP response (1,220 bytes) fits
     * UdpTrackerClient's receive buffer. See design_docs/0017's 2026-10-06 revision. */
    private static final int NUM_WANT = 200;
    /** The default this session's own maxConnections field falls back to via create()/
     * restoreAsync()'s lower-arity overloads - now a per-session instance field, not a fixed
     * constant, since design_docs/0072 lets both the global default and a per-torrent override
     * change what a given session is constructed with. See connectionSlots's own Javadoc for
     * why this is resolved once at construction rather than being live like a RateLimiter. */
    private static final int DEFAULT_MAX_CONNECTIONS = 30;
    /** Upper bound on simultaneous outbound attempts per session - see outboundAttemptSlots.
     * 64, not the 16 it was until 2026-10-06: a dead address holds its attempt for up to 12s
     * (2s of uTP, then 10s of TCP) and under 2% of a real swarm's addresses answer, so 16 found
     * one or two peers a minute. See design_docs/0017's 2026-10-06 revision. */
    private static final int MAX_PENDING_OUTBOUND = 64;
    /** The same bound while seeding: there is no download waiting on more peers, and the peers
     * that want a seeder mostly dial it. */
    private static final int MAX_PENDING_OUTBOUND_SEEDING = 16;
    /** Attempts started per free connection slot. Most dials fail, so one attempt per free slot
     * fills a session slowly; the rare surplus success is closed again (attemptConnect()). */
    private static final int ATTEMPTS_PER_FREE_SLOT = 4;
    /** How long a failed address is left alone before it may be dialled again - doubling with
     * each further failure up to the maximum. See FailedAddresses. */
    private static final long FAILED_ADDRESS_INITIAL_BACKOFF_MILLIS = 5 * 60 * 1000L;
    private static final long FAILED_ADDRESS_MAX_BACKOFF_MILLIS = 2 * 60 * 60 * 1000L;
    /** How often fillConnections() runs with nothing else prompting it, so an address whose
     * backoff has ended is retried even while no tracker, DHT or PEX batch arrives. */
    private static final long CONNECTION_REFILL_INTERVAL_SECONDS = 60;
    /** Per-connection request pipeline bounds - the actual depth is sized from that peer's own
     * recent download rate (pipelineDepthFor()), so a fast peer isn't capped at MIN blocks per
     * round trip. MAX stays well under what common clients accept queued from one peer.
     * See design_docs/0080. */
    private static final int MIN_PIPELINE_DEPTH = 5;
    private static final int MAX_PIPELINE_DEPTH = 128;
    private static final double PIPELINE_HORIZON_SECONDS = 2.0;
    /** How long a peer may sit on a requested block before another peer is allowed to be asked
     * for it too. */
    private static final long IN_FLIGHT_BLOCK_TIMEOUT_MILLIS = 30_000;
    /** Endgame (design_docs/0080): once every still-missing block is already in flight, idle
     * peers may also be asked for blocks other peers hold, up to this many holders per block. */
    private static final int MAX_ENDGAME_HOLDERS_PER_BLOCK = 3;
    private final InFlightBlocks<PeerConnection> inFlightBlocks = new InFlightBlocks<>(IN_FLIGHT_BLOCK_TIMEOUT_MILLIS);
    private static final long KEEPALIVE_INTERVAL_SECONDS = 60;
    private static final long CHOKING_INTERVAL_SECONDS = 10;
    private static final int MAX_UNCHOKED_PEERS = 4;
    /** BEP 11 Peer Exchange - the ut_pex extension name, and the local id we advertise for
     * it in our own extended handshake (the id a peer uses when sending ut_pex messages to
     * us; see PeerConnection's own remoteExtensionId/sendExtended split for the two-id
     * BEP 10 negotiation). Not more than once a minute per BEP 11's own recommendation. See
     * design_docs/0040. */
    private static final String PEX_EXTENSION_NAME = "ut_pex";
    private static final int PEX_EXTENSION_ID = 1;
    private static final long PEX_INTERVAL_SECONDS = 60;
    /** BEP 11's own recommended sanity bound on a single message's "added" list - for what we
     * send and for what we accept. */
    private static final int MAX_PEX_ADDED_PER_MESSAGE = 50;
    /** Candidate addresses kept per torrent, from every source together - libtorrent's
     * max_peerlist_size default. Bounds what trackers, DHT and especially PEX (any connected peer)
     * can make us hold. Package-private for tests. See design_docs/0092. */
    static final int MAX_KNOWN_ADDRESSES = 3000;
    private static final long KNOWN_ADDRESSES_PRUNE_INTERVAL_MILLIS = 60_000;
    private volatile long lastKnownAddressesPruneMillis;
    /** What every outbound/inbound connection advertises in its own extended handshake -
     * just ut_pex for now, and not even that for a private torrent (BEP 27) - see
     * extensionsToAdvertise(). */
    private static final Map<String, Integer> PEX_EXTENSION_TO_ADVERTISE = Map.of(PEX_EXTENSION_NAME, PEX_EXTENSION_ID);
    /** Generous over our own 16 KiB request size (PieceManager.BLOCK_SIZE) - guards against
     * a peer requesting an absurd block length rather than trusting untrusted input. */
    private static final int MAX_SERVABLE_BLOCK_LENGTH = 128 * 1024;
    private static final Duration DHT_PING_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DHT_QUERY_TIMEOUT = Duration.ofSeconds(5);
    /** Used only when start() falls back to DHT because every tracker failed - there's no
     * TrackerResponse to read a real interval from in that case. A real tracker's own
     * interval (once one responds again via a later reannounce) still overrides this the
     * next time start() succeeds normally. See design_docs/0036. */
    private static final long DHT_BACKSTOP_REANNOUNCE_INTERVAL_SECONDS = 1800;

    private final TorrentMetadata metadata;
    private final TrackerClient trackerClient;
    private final TorrentStorage storage;
    /** See lastActivityMillis(). Written only by the sampling tick. */
    private volatile long lastActivityMillis;
    private final PieceManager pieceManager;

    /**
     * How many connected peers hold each piece, for rarest-first selection (design_docs/0117).
     * Its {@code current} counts exist only while the state is DOWNLOADING - see
     * trackAvailabilityOnlyWhileDownloading() - so a seeding torrent, which chooses no pieces,
     * keeps none. Bounded by pieces x connections while it does exist.
     */
    private final HolderCounts holderCounts;
    /** Serialises creating and dropping holderCounts.current; never held while calling out. */
    private final ReentrantLock availabilityLock = new ReentrantLock();

    /**
     * What the piece selection strategy reads its counts through. PieceManager (and with it the
     * strategy) is built before the session, and the counts come and go with the DOWNLOADING
     * state, so the strategy holds this and the session swaps what is behind it. With no counts
     * every piece reads as held by nobody, which makes them all equal - and selection is only
     * ever asked for while downloading anyway.
     */
    private static final class HolderCounts implements IntUnaryOperator {
        private volatile PieceAvailability<PeerConnection> current;

        @Override
        public int applyAsInt(int piece) {
            PieceAvailability<PeerConnection> counts = current;
            return counts == null ? 0 : counts.countOf(piece);
        }
    }

    private static PieceManager newPieceManager(TorrentMetadata metadata, FilePriorities filePriorities,
                                                HolderCounts holderCounts) {
        return new PieceManager(metadata, new RarestFirstPieceSelectionStrategy(holderCounts), filePriorities);
    }
    private final PeerId ourPeerId;
    private final int ourListenPort;
    private final TorrentSessionListener listener;
    /** Nullable - DHT is an optional enhancement (see design_docs/0028); a peer's Port
     * message is simply never acted on when it's null (DHT unavailable this process). */
    private final DhtNode dhtNode;
    /** Whether BEP 14 Local Service Discovery is genuinely running at the engine level right
     * now - a plain snapshot boolean, not a live-checked reference like dhtNode above, because
     * unlike DHT this session has no LSD-specific work of its own to do (no per-session
     * scheduled announce/lookup - LSD is entirely orchestrated by TorrentEngine's
     * maintenanceScheduler, see that class's own lsdService field Javadoc). Exists purely so
     * usesLsd() below can mirror usesDht()'s self-contained shape for TorrentView
     * (grimtorrenter-app) - TorrentEventListener deliberately has no TorrentEngine reference
     * (would create a circular CDI dependency with TorrentEngineProducer), so usesLsd can't be
     * computed from TorrentEngine at TorrentView-assembly time the way a naive "just ask the
     * engine" approach would. See design_docs/0062. */
    private final boolean lsdActive;
    /** design_docs/0074's slice 4 - gates attemptConnect()'s own µTP-first attempt before the
     * plain-TCP fallback. Captured once at construction, same restart-required treatment as
     * lsdActive above - there's no live-resizable resource at stake the way dhtEnabled/
     * lsdEnabled have, but keeping this one setting's liveness semantics uniform between its
     * inbound (slice 3, structurally restart-required - DhtNode's acceptor is wired at
     * TorrentEngine construction) and outbound (this field) uses avoids a confusing "half-live"
     * setting. */
    private final boolean utpEnabled;
    /** Read live on every outbound µTP attempt, unlike utpEnabled above - see
     * Settings.utpConnectTimeoutSeconds's own Javadoc for why this one has no restart-required
     * resource tied to it. Never null; only ever read when utpEnabled is true. */
    private final Supplier<Integer> utpConnectTimeoutSeconds;
    /** Shared across every connection this session makes - see design_docs/0042. Never
     * null; callers that don't care about rate limiting get RateLimiters.unlimited() via
     * create()/restoreAsync()'s own lower-arity overloads. */
    private final RateLimiters rateLimiters;
    /** Shared across every TorrentSession the owning TorrentEngine creates or restores -
     * bounds how many pieces can be mid-verification (a full-piece byte[] read plus a SHA-1
     * hash) across the whole engine at once, not just within this session. Never null;
     * callers that don't care get an effectively-unbounded Semaphore via create()/
     * restoreAsync()'s own lower-arity overloads. See design_docs/0048. */
    private final Semaphore pieceVerificationLimiter;
    /** Read live on every outbound connection attempt, not snapshotted here - see
     * EncryptionMode's own Javadoc for why. Never null; callers that don't care get
     * DISABLED via create()/restoreAsync()'s own lower-arity overloads. See
     * design_docs/0052. */
    private final Supplier<EncryptionMode> encryptionMode;
    /** Read once, at the point enterDownloading() schedules discoverPeersViaDht()'s periodic
     * task - not re-read mid-flight, same "fixed for this torrent's run, re-read on the next
     * start()" precedent a real tracker's own response.interval() already follows (a
     * ScheduledExecutorService's fixed-delay period can't be changed once scheduled without
     * cancelling and rebuilding it). Drives DHT peer discovery for any non-private torrent
     * DHT is eligible for, not just a genuinely trackerless one - see design_docs/0036's own
     * 2026-09-06 revision. Never null; callers that don't care get a fixed 300s default via
     * create()/restoreAsync()'s own lower-arity overloads. */
    private final Supplier<Long> dhtReannounceIntervalSeconds;

    /** This torrent's override of the global seeding-limit defaults - never null, defaults to
     * SeedingLimitOverride.INHERIT (both metrics follow the global default) via create()/
     * restoreAsync()'s own lower-arity overloads. Mutable at runtime (setSeedingLimitOverride())
     * since, unlike the other constructor-injected collaborators above, this is genuinely
     * per-torrent user data that can change after the session already exists. See
     * design_docs/0054. */
    private volatile SeedingLimitOverride seedingLimitOverride;
    /** This torrent's override of the global bandwidth/connection-count defaults - never null,
     * defaults to TorrentLimitOverride.INHERIT via create()/restoreAsync()'s own lower-arity
     * overloads, mutable at runtime (setTorrentLimits()) for the same reason
     * seedingLimitOverride is. Only the bandwidth half of a live change actually takes effect
     * immediately (RateLimiters.forTorrent() reads this field live on every acquire()) - the
     * maxConnectionsOverride half has no effect on this already-constructed session's
     * connectionSlots until the torrent is next constructed (a restart or remove-and-re-add).
     * See design_docs/0072. */
    private volatile TorrentLimitOverride torrentLimitOverride;
    /** Epoch millis this torrent first reached SEEDING, 0 if never. Was purely in-memory
     * (reset to 0 on every restart, per design_docs/0054's own callout - the seeding-limit
     * check's own byte counters already reset the same way, so this matched rather than being
     * a half-persisted exception to that) until design_docs/0064 started persisting it:
     * initialized from PersistedLifetimeStats at construction instead of always starting at 0,
     * which - as a direct consequence, not a separate fix - also closes a real restore-time
     * bug this field's own re-stamping guard (see checkForCompletion()) couldn't close on its
     * own: that guard only ever prevented re-stamping *within one process run*, so a restored
     * already-complete torrent's first post-restart completion check used to re-stamp this to
     * "now" every single restart. A restored session now starts with the real persisted value
     * already in place, so the same guard now correctly holds across restarts too. */
    private volatile long completedAtEpochMillis;
    /** True if verifyThenSettle() (the restore-only re-verification pass) found every piece
     * already present and valid on disk, before this session's first start() was ever called -
     * false for a create()d session (never pre-populated, always starts everything NEEDED) and
     * false for a restored session that genuinely had data still missing. Distinct from
     * completedAtEpochMillis == 0 (which only distinguishes "first completion in this
     * process" from "a later resume of a torrent this same process already saw complete"):
     * this additionally catches the cross-restart case, where completedAtEpochMillis is back
     * at 0 on a brand-new session object even though the torrent finished long before this
     * process even started. Read by TorrentEventListener (grimtorrenter-app) alongside
     * completedAtEpochMillis to decide whether a DOWNLOADING -&gt; SEEDING transition is a
     * genuinely new completion worth a library event, or just this restart/resume rediscovering
     * data that was already done - see design_docs/0055's own COMPLETED-event Javadoc and the
     * real duplicate-event bug this field was added to fix. */
    private volatile boolean wasCompleteOnRestore;
    /** See hadCompletedBefore(). Written under the lock checkForCompletion() takes. */
    private volatile boolean hadCompletedBefore;
    /** This torrent's uploaded-byte total from every process run before this one, loaded once
     * at construction and never itself mutated afterward - lifetimeUploadedBytes() adds it to
     * bytesUploaded() (this run's own contribution), rather than bytesUploaded() itself being
     * made lifetime-cumulative, which would corrupt its two existing meanings: BEP 3's
     * "uploaded" announce field (session-scoped by protocol convention) and
     * design_docs/0054's seeding-ratio-limit check. See design_docs/0064. */
    private final long lifetimeUploadedBytesBaseline;
    /** Cumulative active (DOWNLOADING/VERIFYING/SEEDING) time from every process run before
     * this one, plus every completed active period so far *this* run - activeSince below
     * covers whatever active period is still ongoing. Folded in by setState() on every
     * transition out of an active state; timeActiveMillis() adds whatever's still ongoing.
     * See design_docs/0064. */
    private final AtomicLong activeMillisAccumulated;
    /** Null when not currently in an active state. Set by setState() on every transition into
     * DOWNLOADING/VERIFYING/SEEDING from a non-active state (left alone for a transition
     * between two active states, e.g. DOWNLOADING -&gt; SEEDING on completion - the clock keeps
     * running), cleared (after folding the elapsed time into activeMillisAccumulated) on every
     * transition into STOPPED/ERROR. See design_docs/0064. */
    private volatile Instant activeSince;
    /** Bytes received and discarded because the piece they belonged to failed its hash check
     * on live download (verifyPiece(), not verifyThenSettle()'s restore-time re-verification -
     * see wastedBytes()'s own Javadoc for why that distinction matters). Seeded from persisted
     * state at construction, like lifetimeUploadedBytesBaseline, but - unlike that field - this
     * one keeps accumulating directly (no existing "this session's own contribution" method to
     * add to), same idiom as accumulatedUploaded/accumulatedReceived. See design_docs/0066. */
    private final AtomicLong wastedBytes;
    /** When this torrent was first added, for the details panel's "Added" fact (see
     * design_docs/0032). Nullable, not Optional - same convention as lastError() - because a
     * directory restored from a process that predates this field has no marker to read it
     * back from (see TorrentEngine.readAddedAtMarker()); "unknown" is a real, permanent state
     * for those torrents, not something to backfill with a guess (e.g. the restore time,
     * which would be wrong) or default away. Immutable per session, unlike the
     * runtime/mutable fields above - set once at construction (create()/restoreAsync()) and
     * never reassigned. */
    private final Instant addedAt;

    private final Set<PeerConnection> connections = ConcurrentHashMap.newKeySet();
    /** Rates, per-peer rates and minute history, fed by the engine's sampling tick through
     * sampleTransfer(). See design_docs/0102. */
    private final SessionTransfer<PeerConnection> transfer =
            new SessionTransfer<>(PeerConnection::downloadedBytes, PeerConnection::uploadedBytes);
    /** How this session originally learned of each candidate address - first source wins
     * (putIfAbsent via recordKnownPeers()), never overwritten by a later rediscovery through a
     * different source. attemptConnect() looks this up to tag the resulting PeerConnection.
     * See design_docs/0066. */
    private final Map<PeerAddress, PeerSource> knownAddresses = new ConcurrentHashMap<>();
    /** Addresses attemptConnect() failed to reach, each excluded from fillConnections() until
     * its backoff runs out - so a freed slot goes to a fresh candidate first, and a session
     * whose candidates have all failed once still recovers instead of sitting at zero peers
     * (permanent exclusion, the original 2026-09-06 design, did exactly that on a real torrent
     * with 2,300 seeders). Bounded with knownAddresses: an entry is dropped with its address when
     * makeRoomInKnownAddresses() runs. See design_docs/0017's 2026-10-06 revision and 0092. */
    private final FailedAddresses failedAddresses = new FailedAddresses(
            FAILED_ADDRESS_INITIAL_BACKOFF_MILLIS, FAILED_ADDRESS_MAX_BACKOFF_MILLIS);
    /** Bounds *established* connections, inbound and outbound together, to maxConnections -
     * one permit per connection, taken once its handshake has completed and held until it
     * disconnects. Until 2026-10-05 an outbound attempt took its permit before dialling, so a
     * session with a large candidate pool sat with nearly every permit held by dials to dead
     * addresses and refused the live peers connecting in ("at the connection limit of 30" with
     * 1-11 peers actually connected, on a real container). Attempts are now bounded separately
     * by outboundAttemptSlots. See design_docs/0017's 2026-10-05 revision, and its 2026-09-06
     * one for the unbounded-attempt cascade (a real OutOfMemoryError) that made an atomic bound
     * necessary in the first place.
     *
     * <p>Sized from maxConnections, resolved once at construction (design_docs/0072) - unlike
     * a RateLimiter, a Semaphore's permit count can't be live-resized, so a changed global
     * default or per-torrent override only takes effect the next time this session is
     * constructed (a restart or remove-and-re-add), not on a plain pause/resume of the same
     * object. */
    private final Semaphore connectionSlots;
    /** The connections currently holding a connectionSlots permit - what makes a release happen
     * exactly once, whichever of adopt() and onDisconnected() gets to a dead connection first,
     * and never for a connection that was closed without ever being given one. */
    private final Set<PeerConnection> slotHolders = ConcurrentHashMap.newKeySet();
    /** Bounds outbound attempts still in flight (dialling or mid-handshake) - the atomic bound
     * the 2026-09-06 cascade needs, now separate from connectionSlots so pending dials can't
     * crowd out inbound peers. One permit per attempt, taken in fillConnections() before the
     * attempt's thread starts and released as soon as connect() returns or throws. Worst case
     * per session is therefore maxConnections established plus this many attempts. */
    private final Semaphore outboundAttemptSlots;
    private final int maxPendingOutbound;
    /** Resolved once at construction (design_docs/0072) - see connectionSlots's own Javadoc for
     * why this can't be live-updated the way RateLimiter's limit can. */
    private final int maxConnections;
    /** A second, narrower fix needed alongside connectionSlots (found the same day, once the
     * first fix was deployed): connectionSlots alone bounds the *total* number of concurrent
     * attempts, but does nothing to stop several concurrent fillConnections() calls from each
     * independently picking the *same* still-untried address before any of them has resolved -
     * observed in production as one address attempted over a dozen times within milliseconds,
     * every attempt wasted on a peer already known to be unreachable/refusing rather than
     * spreading across the real candidate pool. `.add()`'s own atomic "was this newly added"
     * return value is the claim: fillConnections() only spawns an attempt if it actually wins
     * the add for that address, so two concurrent calls can never both claim the same one.
     * Released when the attempt ends, either way. The outcome is recorded (failedAddresses on
     * failure, connections on success) *before* the claim is released, and fillConnections()
     * re-checks both *after* winning a claim - so a concurrent call working from a candidate
     * list it built before the attempt finished can win the claim but never re-dial the
     * address. (Until 2026-10-06 the claim was instead kept forever on failure, which closed the
     * same race but made a later retry impossible.) See design_docs/0017's 2026-09-06 revision,
     * its later dated addendum, and its 2026-10-06 revision. */
    private final Set<PeerAddress> inFlightAddresses = ConcurrentHashMap.newKeySet();
    /** The connected-peer-address snapshot as of the last PEX broadcast, for computing the
     * next cycle's added/dropped delta - only ever read/written from the scheduler's single
     * thread (sendPexUpdates(), same as reannounce()/sendKeepAlives()/updateChoking()), so
     * a plain field needs no synchronization of its own. See design_docs/0040. */
    private Set<PeerAddress> previousPexPeers = Set.of();
    /** BEP 3's announce "uploaded"/"downloaded" count from the most recent STARTED event, not over
     * the torrent's life or this process's: trackers (private ones especially) credit the change
     * between announces, so data restored from disk or reported before a pause must not be
     * reported again. bytesUploaded() at the last start(), and bytes of pieces verified by live
     * download since it. See design_docs/0091. */
    private volatile long uploadedAtStart;
    private final AtomicLong downloadedSinceStart = new AtomicLong();
    private final AtomicLong accumulatedUploaded = new AtomicLong();
    private final AtomicLong accumulatedReceived = new AtomicLong();
    private final AtomicInteger chokingRotation = new AtomicInteger();

    private volatile TorrentState state = TorrentState.STOPPED;
    private volatile Throwable lastError;
    private volatile ScheduledExecutorService scheduler;
    /** True only while the most recent tracker announce (start() or reannounce()) actually
     * failed - reflects current tracker health, not "ever failed this session," and not
     * whether DHT is actually running right now (discoverPeersViaDht() runs on its own
     * independent schedule regardless of this flag - see design_docs/0036's own 2026-09-06
     * revision). Only ever set true for a real (non-NoOp) TrackerClient; a genuinely
     * trackerless torrent's NoOpTrackerClient never fails, so this stays false there. See
     * design_docs/0039. */
    private volatile boolean dhtBackstopActive;

    /** This torrent's label ids (design_docs/0077) - ids, never names, so a label rename touches
     * nothing here. Purely descriptive (labels change no engine behavior), which is why it's a
     * post-construction setter rather than threaded through create()/restoreAsync() like file
     * priorities are (design_docs/0075). */
    private volatile List<String> labelIds = List.of();
    private volatile AddedVia addedVia;

    /** The engine-wide IP blocklist (design_docs/0078), or IpFilter.NONE until one is set. A
     * post-construction setter rather than a factory parameter: nothing needs the filter before a
     * peer address is known, and peers are only known after a network round trip, long after
     * TorrentEngine has set this. */
    private volatile IpFilter ipFilter = IpFilter.NONE;

    /** Where outbound TCP peer connections go (design_docs/0079): ProxyProvider.NONE (direct)
     * until TorrentEngine sets the engine's live one. Read fresh on every connection attempt, so a
     * settings change applies to the next connection. Same post-construction-setter reasoning as
     * ipFilter above. */
    private volatile ProxyProvider proxyProvider = ProxyProvider.NONE;

    /** True only while the session sits in ERROR because its very first announce failed and no
     * other peer-discovery path (DHT) could cover for it - a condition that can clear on its own
     * (a tracker comes back, a proxy is fixed or switched off), unlike an I/O failure. start() may
     * resume from ERROR only while this is set, and a background retry (scheduleStartRetry()) keeps
     * trying with backoff. Cleared by stop(), by a successful start, and by fail(). See
     * design_docs/0036's 2026-09-20 addendum. */
    private volatile boolean startFailedRetryable;
    /** True while files this torrent wants are known to be absent from disk and nothing has
     * been put back: found at restore, or by a recheck. The session sits in ERROR with a message
     * saying so and touches neither the disk nor the network until recheck() is called again,
     * which is the user saying "download them again". See design_docs/0088. */
    private volatile boolean missingFiles;
    /** How many wanted files were found gone, as counted when missingFiles was last set; 0 while
     * it is false. A figure as well as the message, so a client can say "3 of 5" in its own
     * words. */
    private volatile int missingFileCount;
    /** Whether the recheck that clears missingFiles should go on to start the torrent - the
     * running/paused intent it had, kept up to date by start()/stop() while it waits. */
    private volatile boolean resumeWhenFilesReturn;
    private volatile boolean startRetryActive;
    private static final int NO_START = -1;
    /** The lifecycleGeneration of the start() in its unlocked network phase, or NO_START. That
     * start is still current only while this equals lifecycleGeneration (see startInFlight()); a
     * stop() makes it stale at once, so a resume straight after a pause isn't refused while the
     * cancelled announce is still out. Guarded by this. See design_docs/0098. */
    private int inFlightStartGeneration = NO_START;
    /** Bumped by every stop() (and so by recheck()/close()); a start() whose announce was in
     * flight across a bump discards its outcome. Guarded by this. See design_docs/0092. */
    private int lifecycleGeneration;
    /** Identifies the current verification pass - bumped by each recheck() so an earlier,
     * abandoned pass can tell it has been superseded. See verifyThenSettle(). */
    private final AtomicInteger verificationRun = new AtomicInteger();
    private final AtomicBoolean forcedReannounceInFlight =
            new AtomicBoolean();
    /** The background STOPPED announce started by the most recent stop(), or null if stop() has
     * never run. See stop() and design_docs/0081. */
    private volatile Thread stoppedAnnounce;
    /** Released by retryStartNow() to cut the retry thread's backoff short. */
    private final Semaphore startRetryWake = new Semaphore(0);
    private volatile long startRetryInitialMillis = 30_000;
    private static final long START_RETRY_MAX_MILLIS = 900_000;

    /** Package-private, for tests only - waiting out the real 30s first retry would make the test
     * suite crawl. */
    void setStartRetryInitialMillisForTesting(long millis) {
        this.startRetryInitialMillis = millis;
    }

    private TorrentSession(TorrentMetadata metadata, TrackerClient trackerClient, TorrentStorage storage,
                            PieceManager pieceManager, HolderCounts holderCounts, PeerId ourPeerId,
                            int ourListenPort,
                            TorrentSessionListener listener, DhtNode dhtNode, RateLimiters rateLimiters,
                            Semaphore pieceVerificationLimiter, Supplier<EncryptionMode> encryptionMode,
                            SeedingLimitOverride seedingLimitOverride, TorrentState initialState,
                            Instant addedAt, Supplier<Long> dhtReannounceIntervalSeconds, boolean lsdActive,
                            PersistedLifetimeStats persistedLifetimeStats,
                            TorrentLimitOverride torrentLimitOverride, int maxConnections, boolean utpEnabled,
                            Supplier<Integer> utpConnectTimeoutSeconds) {
        this.metadata = metadata;
        this.trackerClient = trackerClient;
        this.storage = storage;
        this.pieceManager = pieceManager;
        this.holderCounts = holderCounts;
        this.ourPeerId = ourPeerId;
        this.ourListenPort = ourListenPort;
        this.listener = listener;
        this.dhtNode = dhtNode;
        this.lsdActive = lsdActive;
        this.rateLimiters = rateLimiters;
        this.pieceVerificationLimiter = pieceVerificationLimiter;
        this.encryptionMode = encryptionMode;
        this.seedingLimitOverride = seedingLimitOverride;
        this.torrentLimitOverride = torrentLimitOverride;
        this.maxConnections = maxConnections;
        this.connectionSlots = new Semaphore(maxConnections);
        this.maxPendingOutbound =
                (int) Math.min((long) maxConnections * ATTEMPTS_PER_FREE_SLOT, MAX_PENDING_OUTBOUND);
        this.outboundAttemptSlots = new Semaphore(maxPendingOutbound);
        this.state = initialState;
        this.addedAt = addedAt;
        this.dhtReannounceIntervalSeconds = dhtReannounceIntervalSeconds;
        this.utpEnabled = utpEnabled;
        this.utpConnectTimeoutSeconds = utpConnectTimeoutSeconds;
        this.lifetimeUploadedBytesBaseline = persistedLifetimeStats.uploadedBytesBaseline();
        this.activeMillisAccumulated = new AtomicLong(persistedLifetimeStats.activeMillisBaseline());
        this.completedAtEpochMillis = persistedLifetimeStats.completedAtEpochMillis();
        this.wastedBytes = new AtomicLong(persistedLifetimeStats.wastedBytesBaseline());
        // initialState can already be an active state (restoreAsync()'s VERIFYING) without
        // ever going through setState(), which is what normally starts the clock - see
        // design_docs/0064.
        if (isActiveState(initialState)) {
            this.activeSince = Instant.now();
        }
    }

    /** Same as the eight-arg overload below but with no rate limiting - for every caller
     * that predates rate limiting and doesn't need it (tests, mainly). See
     * design_docs/0042. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                RateLimiters.unlimited());
    }

    /** Same as the nine-arg overload below but with an unbounded file-handle pool - see
     * FileHandlePool.unbounded(). */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, FileHandlePool.unbounded());
    }

    /** Same as the ten-arg overload below but with an effectively-unbounded piece-
     * verification limiter - see the Semaphore built in TorrentEngine's own lower-arity
     * constructor for why Integer.MAX_VALUE, not a dedicated factory method, is used for
     * "unbounded" here. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, new Semaphore(Integer.MAX_VALUE));
    }

    /** Same as the eleven-arg overload below but with encryption disabled - for every caller
     * that predates MSE and doesn't need it (tests, mainly). See design_docs/0052. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, () -> EncryptionMode.DISABLED);
    }

    /** Same as the twelve-arg overload below but with no seeding-limit override - for every
     * caller that predates seeding limits and doesn't need one (tests, mainly; a brand-new
     * torrent has nothing to override yet anyway). See design_docs/0054. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, SeedingLimitOverride.INHERIT);
    }

    /** Same as the thirteen-arg overload below but stamps addedAt as now - every caller that
     * predates the details panel's "Added" fact (tests, mainly; a genuinely brand-new torrent
     * has no other addedAt to give it anyway). See design_docs/0032. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                Instant.now());
    }

    /** Same as the fifteen-arg overload below but with a fixed 300s trackerless-reannounce
     * interval - for every caller that predates design_docs/0036's own addendum (tests,
     * mainly). */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, () -> 300L);
    }

    /** Same as the sixteen-arg overload below but with lsdActive defaulted to false - for
     * every caller that predates LSD's addition (tests, mainly). See design_docs/0062. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, dhtReannounceIntervalSeconds, false);
    }

    /** Same as the eighteen-arg overload below but with PersistedLifetimeStats.NONE - for
     * every caller that predates 0064 (tests, mainly). A genuinely new torrent has no lifetime
     * stats to load anyway, so this is also what TorrentEngine's own addTorrent() uses for a
     * brand-new torrent - only the reused-path/restoreAsync() cases pass real persisted
     * values. See design_docs/0064. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds,
                                         boolean lsdActive) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, dhtReannounceIntervalSeconds, lsdActive, PersistedLifetimeStats.NONE);
    }

    /** Same as the nineteen-arg overload below but with no per-torrent bandwidth/connection
     * override and the default connection cap - for every caller that predates design_docs/0072
     * (tests, mainly; a genuinely new torrent has no override to give it anyway). */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds,
                                         boolean lsdActive,
                                         PersistedLifetimeStats persistedLifetimeStats) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats,
                TorrentLimitOverride.INHERIT, DEFAULT_MAX_CONNECTIONS);
    }

    /** Same as the twenty-one-arg overload below but with no outbound µTP support - for every
     * caller that predates design_docs/0074's slice 4 (tests, mainly). */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds,
                                         boolean lsdActive,
                                         PersistedLifetimeStats persistedLifetimeStats,
                                         TorrentLimitOverride torrentLimitOverride,
                                         int maxConnections) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats, torrentLimitOverride,
                maxConnections, false, () -> 0);
    }

    /** torrentLimitOverride is the value TorrentEngine already read back from this torrent's own
     * marker file (design_docs/0072); maxConnections is the already-resolved effective value
     * (TorrentLimits.effectiveMaxConnections()) - resolved once here, not re-resolved later, per
     * connectionSlots's own Javadoc on why a Semaphore can't be live-resized. utpEnabled/
     * utpConnectTimeoutSeconds are design_docs/0074's slice 4 - see this class's own matching
     * field Javadoc for their differing liveness. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds,
                                         boolean lsdActive,
                                         PersistedLifetimeStats persistedLifetimeStats,
                                         TorrentLimitOverride torrentLimitOverride,
                                         int maxConnections,
                                         boolean utpEnabled,
                                         Supplier<Integer> utpConnectTimeoutSeconds) throws IOException {
        return create(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener, dhtNode,
                rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                addedAt, dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats, torrentLimitOverride,
                maxConnections, utpEnabled, utpConnectTimeoutSeconds,
                FilePriorities.allMedium(metadata.files().size()));
    }

    /** filePriorities is the value TorrentEngine already read back from this torrent's own marker
     * file (design_docs/0075) - handed to PieceManager at construction rather than set afterwards,
     * so nothing can observe an all-MEDIUM window on a torrent that isn't. */
    public static TorrentSession create(TorrentMetadata metadata, TrackerClient trackerClient,
                                         Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                         TorrentSessionListener listener, DhtNode dhtNode,
                                         RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                         Semaphore pieceVerificationLimiter,
                                         Supplier<EncryptionMode> encryptionMode,
                                         SeedingLimitOverride seedingLimitOverride,
                                         Instant addedAt,
                                         Supplier<Long> dhtReannounceIntervalSeconds,
                                         boolean lsdActive,
                                         PersistedLifetimeStats persistedLifetimeStats,
                                         TorrentLimitOverride torrentLimitOverride,
                                         int maxConnections,
                                         boolean utpEnabled,
                                         Supplier<Integer> utpConnectTimeoutSeconds,
                                         FilePriorities filePriorities) throws IOException {
        TorrentStorage storage = TorrentStorage.create(metadata, downloadDirectory, fileHandlePool);
        HolderCounts holderCounts = new HolderCounts();
        PieceManager pieceManager = newPieceManager(metadata, filePriorities, holderCounts);
        return new TorrentSession(metadata, trackerClient, storage, pieceManager, holderCounts, ourPeerId,
                ourListenPort,
                listener, dhtNode, rateLimiters, pieceVerificationLimiter, encryptionMode, seedingLimitOverride,
                TorrentState.STOPPED, addedAt, dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats,
                torrentLimitOverride, maxConnections, utpEnabled, utpConnectTimeoutSeconds);
    }

    /** Same as the nine-arg overload below but with no rate limiting - see create()'s own
     * pair of overloads for why this exists. See design_docs/0042. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, RateLimiters.unlimited(), autoStart);
    }

    /** Same as the ten-arg overload below but with an unbounded file-handle pool - see
     * FileHandlePool.unbounded(). */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, FileHandlePool.unbounded(), autoStart);
    }

    /** Same as the eleven-arg overload below but with an effectively-unbounded piece-
     * verification limiter - see create()'s matching overload for why. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, new Semaphore(Integer.MAX_VALUE), autoStart);
    }

    /**
     * Like create(), but for a torrent that may already have data on disk from a
     * previous process's run (see design_docs/0026). Returns immediately in
     * VERIFYING state - the caller should register/show the session right away
     * rather than waiting - and re-hashes every piece against storage on a
     * background virtual thread, so already-downloaded pieces are seeded as
     * complete rather than being re-requested from peers. Once verification
     * finishes, settles into STOPPED and then, if autoStart is true, calls the
     * normal start() (which is what actually reaches DOWNLOADING/SEEDING).
     * TorrentStorage.create() pre-allocates every file to its full length
     * regardless of progress, so reading any piece here is always safe even for
     * a torrent that's 0% downloaded - it just fails verification.
     */
    /** Same as the twelve-arg overload below but with encryption disabled - for every caller
     * that predates MSE and doesn't need it (tests, mainly). See design_docs/0052. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter, boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, () -> EncryptionMode.DISABLED,
                autoStart);
    }

    /** Same as the thirteen-arg overload below but with no seeding-limit override - for every
     * caller that predates seeding limits and doesn't need one (tests, mainly). See
     * design_docs/0054. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                SeedingLimitOverride.INHERIT, autoStart);
    }

    /** seedingLimitOverride is the value TorrentEngine already read back from this torrent's
     * own marker file (design_docs/0054) - restoring is exactly where a previously-set
     * per-torrent override needs to actually take effect again, not just a freshly-added
     * torrent's default. Same as the fourteen-arg overload below but stamps addedAt as now -
     * every caller that predates the details panel's "Added" fact (tests, mainly). */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, Instant.now(), autoStart);
    }

    /** addedAt is nullable - TorrentEngine.restoreOne() passes whatever
     * readAddedAtMarker() found, which is null for a directory that predates this field (see
     * design_docs/0032); a genuinely new torrent (addTorrent()'s own use of this method, for
     * the reused-directory "removed with keep files, now re-added" case) always has a real
     * value. */
    /** Same as the sixteen-arg overload below but with a fixed 300s trackerless-reannounce
     * interval - for every caller that predates design_docs/0036's own addendum (tests,
     * mainly). */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, () -> 300L, autoStart);
    }

    /** Same as the seventeen-arg overload below but with lsdActive defaulted to false - for
     * every caller that predates LSD's addition (tests, mainly). See design_docs/0062. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, false, autoStart);
    }

    /** Same as the nineteen-arg overload below but with PersistedLifetimeStats.NONE - for
     * every caller that predates 0064 (tests, mainly). See design_docs/0064. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, lsdActive, autoStart,
                PersistedLifetimeStats.NONE);
    }

    /** Same as the twenty-one-arg overload below but with no per-torrent bandwidth/connection
     * override and the default connection cap - for every caller that predates design_docs/0072
     * (tests, mainly). */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart,
                                               PersistedLifetimeStats persistedLifetimeStats) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, lsdActive, autoStart,
                persistedLifetimeStats, TorrentLimitOverride.INHERIT, DEFAULT_MAX_CONNECTIONS);
    }

    /** Same as the twenty-two-arg overload below but with no outbound µTP support - for every
     * caller that predates design_docs/0074's slice 4 (tests, mainly). */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart,
                                               PersistedLifetimeStats persistedLifetimeStats,
                                               TorrentLimitOverride torrentLimitOverride,
                                               int maxConnections) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, lsdActive, autoStart,
                persistedLifetimeStats, torrentLimitOverride, maxConnections, false, () -> 0);
    }

    /** torrentLimitOverride/maxConnections - see create()'s matching overload's own Javadoc;
     * the same reasoning applies here. utpEnabled/utpConnectTimeoutSeconds are design_docs/0074's
     * slice 4 - see this class's own matching field Javadoc for their differing liveness. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart,
                                               PersistedLifetimeStats persistedLifetimeStats,
                                               TorrentLimitOverride torrentLimitOverride,
                                               int maxConnections,
                                               boolean utpEnabled,
                                               Supplier<Integer> utpConnectTimeoutSeconds) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, lsdActive, autoStart,
                persistedLifetimeStats, torrentLimitOverride, maxConnections, utpEnabled,
                utpConnectTimeoutSeconds, FilePriorities.allMedium(metadata.files().size()));
    }

    /** See the create() overload taking filePriorities for why this is a constructor-time
     * argument, not a setter - restoreAsync()'s background verification starts immediately and
     * wasCompleteOnRestore reads the wanted set. design_docs/0075. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart,
                                               PersistedLifetimeStats persistedLifetimeStats,
                                               TorrentLimitOverride torrentLimitOverride,
                                               int maxConnections,
                                               boolean utpEnabled,
                                               Supplier<Integer> utpConnectTimeoutSeconds,
                                               FilePriorities filePriorities) throws IOException {
        return restoreAsync(metadata, trackerClient, downloadDirectory, ourPeerId, ourListenPort, listener,
                dhtNode, rateLimiters, fileHandlePool, pieceVerificationLimiter, encryptionMode,
                seedingLimitOverride, addedAt, dhtReannounceIntervalSeconds, lsdActive, autoStart,
                persistedLifetimeStats, torrentLimitOverride, maxConnections, utpEnabled,
                utpConnectTimeoutSeconds, filePriorities, false);
    }

    /** reportMissingFiles is for a torrent this engine already had (a restart): if any file it
     * wants is gone from disk, the session comes back in ERROR saying so, with nothing recreated
     * and nothing downloaded, instead of quietly fetching it all again - see missingFiles and
     * design_docs/0088. False (every lower-arity overload) keeps the older behaviour of putting
     * absent files back and verifying, which is what re-adding a torrent over a partly present
     * directory wants. */
    public static TorrentSession restoreAsync(TorrentMetadata metadata, TrackerClient trackerClient,
                                               Path downloadDirectory, PeerId ourPeerId, int ourListenPort,
                                               TorrentSessionListener listener, DhtNode dhtNode,
                                               RateLimiters rateLimiters, FileHandlePool fileHandlePool,
                                               Semaphore pieceVerificationLimiter,
                                               Supplier<EncryptionMode> encryptionMode,
                                               SeedingLimitOverride seedingLimitOverride,
                                               Instant addedAt,
                                               Supplier<Long> dhtReannounceIntervalSeconds,
                                               boolean lsdActive,
                                               boolean autoStart,
                                               PersistedLifetimeStats persistedLifetimeStats,
                                               TorrentLimitOverride torrentLimitOverride,
                                               int maxConnections,
                                               boolean utpEnabled,
                                               Supplier<Integer> utpConnectTimeoutSeconds,
                                               FilePriorities filePriorities,
                                               boolean reportMissingFiles) throws IOException {
        TorrentStorage storage = TorrentStorage.open(metadata, downloadDirectory, fileHandlePool);
        HolderCounts holderCounts = new HolderCounts();
        PieceManager pieceManager = newPieceManager(metadata, filePriorities, holderCounts);
        List<Integer> missing = reportMissingFiles ? missingWantedFiles(storage, filePriorities) : List.of();
        if (!missing.isEmpty()) {
            // Constructed STOPPED and then moved to ERROR, rather than constructed in ERROR, so
            // the listener sees the transition like any other failure and records it.
            TorrentSession session = new TorrentSession(metadata, trackerClient, storage, pieceManager, holderCounts,
                    ourPeerId, ourListenPort, listener, dhtNode, rateLimiters, pieceVerificationLimiter,
                    encryptionMode, seedingLimitOverride, TorrentState.STOPPED, addedAt,
                    dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats,
                    torrentLimitOverride, maxConnections, utpEnabled, utpConnectTimeoutSeconds);
            session.enterMissingFiles(missing.size(), autoStart);
            return session;
        }
        storage.allocate();
        TorrentSession session = new TorrentSession(metadata, trackerClient, storage, pieceManager, holderCounts,
                ourPeerId, ourListenPort, listener, dhtNode, rateLimiters, pieceVerificationLimiter,
                encryptionMode, seedingLimitOverride, TorrentState.VERIFYING, addedAt,
                dhtReannounceIntervalSeconds, lsdActive, persistedLifetimeStats,
                torrentLimitOverride, maxConnections, utpEnabled, utpConnectTimeoutSeconds);
        Thread.ofVirtual().start(() -> session.verifyThenSettle(autoStart, session.verificationRun.get()));
        return session;
    }

    /** Files with a priority other than SKIP that are not on disk. A skipped file is left out on
     * purpose: deleting one you chose not to download is a reasonable thing to do, and its
     * absence costs nothing until a piece that overlaps it is written. */
    private static List<Integer> missingWantedFiles(TorrentStorage storage, FilePriorities filePriorities) {
        return storage.missingFiles().stream().filter(i -> filePriorities.get(i).isWanted()).toList();
    }

    private synchronized void enterMissingFiles(int missingCount, boolean resumeWhenFilesReturn) {
        int total = metadata.files().size();
        String what = total == 1 ? "The file is"
                : missingCount == total ? "The files are"
                : missingCount + " of " + total + " files are";
        this.missingFileCount = missingCount;
        this.missingFiles = true;
        this.resumeWhenFilesReturn = resumeWhenFilesReturn;
        this.startFailedRetryable = false;
        this.lastError = new StorageException(what + " missing from the downloads folder. "
                + "Force a recheck to download again, or remove the torrent.");
        LOG.log(System.Logger.Level.WARNING, "Torrent " + metadata.infoHash() + ": " + lastError.getMessage());
        setState(TorrentState.ERROR);
    }

    /**
     * Runs off the constructing thread so restoreAsync() can return immediately.
     * Narrow, accepted race: if stop() is called while this is still running (state
     * flips away from VERIFYING), this abandons the rehash rather than finishing it -
     * any pieces not yet re-checked just get treated as NEEDED and re-downloaded
     * normally later, same as the updateChoking()/stop() interaction noted in
     * design_docs/0025. Not a correctness issue, just a missed optimization in a
     * rare window.
     *
     * <p>Each iteration acquires a pieceVerificationLimiter permit before the read+verify
     * pair and releases it right after - with many torrents restoring at once (each on its
     * own virtual thread, all calling this concurrently), this bounds how many multi-MB
     * byte[] buffers and SHA-1 hashes are in flight across the whole engine simultaneously,
     * rather than letting every restoring torrent's full piece set pile up in memory at
     * once. See design_docs/0048.
     */
    private void verifyThenSettle(boolean autoStart, int run) {
        try {
            for (int i = 0; i < pieceManager.pieceCount(); i++) {
                // The run check matters once recheck() exists: a pass abandoned by a stop() must
                // not wake up and carry on (from the middle) when a later recheck() puts the
                // session back into VERIFYING with its own pass. See design_docs/0082.
                if (state != TorrentState.VERIFYING || verificationRun.get() != run) {
                    return;
                }
                pieceVerificationLimiter.acquireUninterruptibly();
                try {
                    byte[] bytes = storage.read(pieceManager.pieceOffset(i), pieceManager.pieceLength(i));
                    pieceManager.verify(i, bytes);
                } finally {
                    pieceVerificationLimiter.release();
                }
            }
        } catch (IOException e) {
            fail(e);
            return;
        }
        synchronized (this) {
            if (state != TorrentState.VERIFYING || verificationRun.get() != run) {
                return;
            }
            // Recorded before setState()/start() ever run, regardless of autoStart - a
            // torrent restored but not yet auto-started can still be resumed manually later,
            // and checkForCompletion() needs this flag set correctly whenever that happens.
            wasCompleteOnRestore = pieceManager.isWantedComplete();
            setState(TorrentState.STOPPED);
        }
        if (autoStart) {
            start();
        }
    }

    /**
     * Forced recheck: throws away what this session believes is complete and re-verifies every
     * piece against what is actually on disk, the same pass restoreAsync() runs at startup.
     * Networking is stopped first (peers are disconnected, STOPPED is announced in the
     * background), the session sits in VERIFYING while the pass runs, and afterwards it goes
     * back to running if it was in any state other than STOPPED when this was called - a paused
     * torrent stays paused. Returns immediately; false (and does nothing) if a verification pass
     * is already running. See design_docs/0082.
     *
     * <p>Files the torrent wants that are gone from disk are reported, not recreated: the first
     * recheck that finds any leaves the session in ERROR saying so, and a recheck made in that
     * state is what recreates them and verifies, after which they download again. See
     * design_docs/0088.
     */
    public synchronized boolean recheck() {
        if (state == TorrentState.VERIFYING) {
            return false;
        }
        boolean resumeAfter = missingFiles ? resumeWhenFilesReturn : state != TorrentState.STOPPED || startInFlight();
        if (!missingFiles) {
            // First report, never recreate: a file deleted while the torrent was loaded is the
            // same situation as one found missing at restore. The next recheck is the go-ahead.
            List<Integer> missing = missingWantedFiles(storage, pieceManager.filePriorities());
            if (!missing.isEmpty()) {
                stop();
                // A handle still cached for a deleted file would go on reading the old data.
                closeStorage();
                pieceManager.resetCompletion();
                enterMissingFiles(missing.size(), resumeAfter);
                return true;
            }
        }
        stop();
        if (missingFiles) {
            try {
                closeStorage();
                storage.allocate();
            } catch (IOException e) {
                // Still missing, now with the reason they couldn't be put back.
                resumeWhenFilesReturn = resumeAfter;
                lastError = e;
                setState(TorrentState.ERROR);
                return true;
            }
            missingFiles = false;
            missingFileCount = 0;
            lastError = null;
        }
        pieceManager.resetCompletion();
        int run = verificationRun.incrementAndGet();
        setState(TorrentState.VERIFYING);
        Thread.ofVirtual().name("recheck-" + metadata.infoHash()).start(() -> verifyThenSettle(resumeAfter, run));
        return true;
    }

    /**
     * Forced reannounce: asks the tracker(s) and DHT for peers now instead of waiting for the
     * next scheduled round. Runs in the background and returns immediately. False (nothing
     * done) unless the torrent is DOWNLOADING or SEEDING, or if a forced reannounce is already
     * in flight - so repeated clicks can't stack up announces. See design_docs/0082.
     */
    public boolean reannounceNow() {
        if (!state.isRunning()) {
            return false;
        }
        if (!forcedReannounceInFlight.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofVirtual().name("reannounce-" + metadata.infoHash()).start(() -> {
            try {
                reannounce();
            } finally {
                forcedReannounceInFlight.set(false);
            }
        });
        discoverPeersViaDht();
        return true;
    }

    /** Every start is treated as fully fresh in itself - no verification of pre-existing disk
     * data happens here. Pre-existing completion state, when there is any, comes only from
     * restoreAsync()'s background recheck. See design_docs/0017 and design_docs/0026.
     *
     * <p>A genuinely trackerless torrent (trackerClient is a NoOpTrackerClient - see
     * createTrackerClient) is no longer special-cased here (see design_docs/0036's own
     * 2026-09-06 revision) - NoOpTrackerClient.announce() never throws and always succeeds
     * with zero peers and a deliberately huge interval, so it flows through the exact same
     * path as any other tracker's success response, harmlessly. DHT peer discovery - the
     * thing this branch used to exist to reach via startViaDht() - is now enterDownloading()'s
     * job for every non-private torrent regardless of tracker kind, via the periodic
     * discoverPeersViaDht() task below. */
    public void start() {
        StartTicket ticket = beginStart();
        if (ticket != null) {
            finishStart(ticket);
        }
    }

    /**
     * Like start(), but returns as soon as the session has moved to STARTING; the announce runs on
     * a virtual thread, and the session goes on to DOWNLOADING/SEEDING or ERROR from there. For
     * a request that shouldn't wait out a slow tracker - adding a torrent, resuming one. A
     * stop() meanwhile cancels it the same way it cancels a synchronous start(). See
     * design_docs/0098.
     */
    public void startInBackground() {
        StartTicket ticket = beginStart();
        if (ticket != null) {
            Thread.ofVirtual().name("start-" + metadata.infoHash()).start(() -> finishStart(ticket));
        }
    }

    /** What start()'s locked first half hands to its unlocked network phase. */
    private record StartTicket(int generation, Thread pendingStopped) {
    }

    /** start()'s locked first half: null if there is nothing to start, otherwise the session is
     * now committed to finishStart() - STARTING if it was STOPPED, still ERROR for a retry. */
    private StartTicket beginStart() {
        int generation;
        Thread pendingStopped;
        synchronized (this) {
            if (missingFiles) {
                // Nothing on disk to write to, and starting must not be what puts it back - only an
                // explicit recheck does that. The request is remembered, and a session that had
                // been paused goes back to showing why it can't run. See design_docs/0088.
                resumeWhenFilesReturn = true;
                if (state == TorrentState.STOPPED) {
                    setState(TorrentState.ERROR);
                }
                return null;
            }
            if (startInFlight()
                    || (state != TorrentState.STOPPED && !(state == TorrentState.ERROR && startFailedRetryable))) {
                return null;
            }
            startFailedRetryable = false;
            generation = ++lifecycleGeneration;
            inFlightStartGeneration = generation;
            pendingStopped = stoppedAnnounce;
            uploadedAtStart = bytesUploaded();
            downloadedSinceStart.set(0);
            if (state == TorrentState.STOPPED) {
                setState(TorrentState.STARTING);
            }
        }
        return new StartTicket(generation, pendingStopped);
    }

    /** start()'s network phase and its locked second half. */
    private void finishStart(StartTicket ticket) {
        int generation = ticket.generation();
        Thread pendingStopped = ticket.pendingStopped();

        // The announce (and any DHT fallback) can take as long as the slowest tracker's timeout,
        // so it runs without the session lock: stop(), recheck(), choking and every peer's read
        // loop stay responsive meanwhile. A stop() in that window bumps lifecycleGeneration, and
        // the outcome is then discarded below. See design_docs/0092.
        StartOutcome outcome = null;
        try {
            // A STOPPED announce from a just-finished stop() may still be on its way out - let it
            // land first so the tracker doesn't see STARTED then STOPPED. Bounded by the tracker
            // clients' own timeouts, like the announce below. See design_docs/0081.
            if (pendingStopped != null) {
                pendingStopped.join();
            }
            outcome = announceStart();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (inFlightStartGeneration == generation) {
                    inFlightStartGeneration = NO_START;
                }
                if (outcome != null && generation == lifecycleGeneration) {
                    applyStartOutcome(outcome);
                } else if (outcome == null && generation == lifecycleGeneration
                        && state == TorrentState.STARTING) {
                    // Interrupted before any answer: don't leave the session showing STARTING
                    // forever. Back to STOPPED, as if the start had never been asked for.
                    setState(TorrentState.STOPPED);
                } else if (outcome != null && outcome.response() != null && !runningAgain()) {
                    // Stopped (or rechecked, or closed) while announcing, after the tracker had
                    // accepted our STARTED - take it back. Not if a newer start has already
                    // begun: its STARTED may be out by now, and a STOPPED landing after it would
                    // drop us. A second STARTED is harmless; the tracker treats it as an announce.
                    announceStoppedInBackground(new TrackerRequest(metadata.infoHash(), ourPeerId, ourListenPort,
                            0, 0, bytesRemaining(), TrackerEvent.STOPPED, 0));
                }
            }
        }
    }

    /** Whether a start() that is still current (no stop() since it began) is announcing. Caller
     * holds the session lock. */
    private boolean startInFlight() {
        return inFlightStartGeneration != NO_START && inFlightStartGeneration == lifecycleGeneration;
    }

    /** Whether a newer start() has taken over from a cancelled one - running, or on its way.
     * Caller holds the session lock. */
    private boolean runningAgain() {
        return startInFlight() || state == TorrentState.STARTING || state.isRunning();
    }

    /** What start()'s network phase found: a tracker response, or failing that the DHT
     * backstop's peers, or neither (trackerFailure set, dhtPeers null). */
    private record StartOutcome(TrackerResponse response, List<PeerAddress> dhtPeers,
                                RuntimeException trackerFailure) {
    }

    /** start()'s network phase - runs without the session lock. Every tracker failing falls back
     * to a DHT lookup when DHT is eligible: a torrent's tracker(s) being unreachable shouldn't
     * strand it when another peer-discovery path is available (design_docs/0036). An empty but
     * successful DHT lookup counts as success, same as a tracker answering with zero peers. */
    private StartOutcome announceStart() {
        try {
            return new StartOutcome(trackerClient.announce(new TrackerRequest(metadata.infoHash(), ourPeerId,
                    ourListenPort, 0, 0, bytesRemaining(), TrackerEvent.STARTED, NUM_WANT)), null, null);
        } catch (RuntimeException trackerFailure) {
            if (!dhtEligible()) {
                return new StartOutcome(null, null, trackerFailure);
            }
            try {
                return new StartOutcome(null,
                        dhtNode.findPeers(metadata.infoHash(), ourListenPort, false, DHT_QUERY_TIMEOUT), trackerFailure);
            } catch (RuntimeException dhtFailure) {
                LOG.log(System.Logger.Level.DEBUG, "DHT fallback failed for " + metadata.infoHash(), dhtFailure);
                return new StartOutcome(null, null, trackerFailure);
            }
        }
    }

    /** start()'s second half, under the session lock: go DOWNLOADING from whichever source
     * answered, or into the retryable ERROR state (with a background retry) if none did. */
    private void applyStartOutcome(StartOutcome outcome) {
        if (outcome.response() != null) {
            dhtBackstopActive = false;
            enterDownloading(outcome.response().peers(), Math.max(outcome.response().interval(), 30),
                    PeerSource.TRACKER);
            return;
        }
        RuntimeException trackerFailure = outcome.trackerFailure();
        if (outcome.dhtPeers() != null) {
            dhtBackstopActive = true;
            LOG.log(System.Logger.Level.INFO, "Initial tracker announce failed for " + metadata.infoHash()
                    + " - falling back to DHT, found " + outcome.dhtPeers().size() + " peer(s): "
                    + trackerFailure.getMessage());
            enterDownloading(outcome.dhtPeers(), DHT_BACKSTOP_REANNOUNCE_INTERVAL_SECONDS, PeerSource.DHT);
            return;
        }
        dhtBackstopActive = false;
        LOG.log(System.Logger.Level.WARNING, "Initial tracker announce failed for " + metadata.infoHash()
                + (dhtEligible() ? ", and DHT fallback also failed: " : ": ") + trackerFailure.getMessage());
        lastError = trackerFailure;
        startFailedRetryable = true;
        setState(TorrentState.ERROR);
        scheduleStartRetry();
    }

    /** BEP 27: a private torrent's peer discovery must stay confined to whatever its
     * tracker(s) coordinate - every DHT touch point in this class (find_peers lookups,
     * implicitly announce_peer too, since PeerLookup.findPeers does both - see
     * design_docs/0028) checks this before ever using dhtNode, the same way each already
     * checks dhtNode != null. Does not affect onPeerAnnouncedDhtPort()'s ping - that only
     * strengthens this process's general DHT routing table and never queries or announces
     * anything about this specific torrent's info hash, so it carries no privacy leak. */
    private boolean dhtEligible() {
        return dhtNode != null && !metadata.isPrivate();
    }

    /** BEP 27: never advertise ut_pex support for a private torrent - not sending it in our
     * own extended handshake's "m" dict means a well-behaved peer never sends us one either.
     * See sendPexUpdates() for the other, equally necessary half of this: that method's own
     * decision to send a peer PEX data depends entirely on whether *they* advertised support
     * in *their* handshake, completely independent of what we advertise here, so this alone
     * isn't sufficient - both halves gate on metadata.isPrivate(). */
    private Map<String, Integer> extensionsToAdvertise() {
        return metadata.isPrivate() ? Map.of() : PEX_EXTENSION_TO_ADVERTISE;
    }

    /**
     * Retries a failed first announce in the background, with backoff (30s doubling to 15 minutes),
     * for as long as the session stays in its retryable ERROR state. Without this a torrent whose
     * only way to find peers failed once - most visibly with a SOCKS5 proxy, where the block
     * switch removes DHT as a fallback - sat in ERROR forever, even for a fully downloaded seeder,
     * until someone paused and resumed it by hand. The live proxy/tracker settings are re-read on
     * every attempt, so fixing or disabling the proxy is picked up without a restart. One thread at
     * a time (startRetryActive); it exits as soon as the session leaves that state - recovered,
     * paused, removed or failed for another reason. See design_docs/0036's 2026-09-20 addendum.
     */
    private void scheduleStartRetry() {
        if (startRetryActive) {
            return;
        }
        startRetryActive = true;
        Thread.ofVirtual().name("start-retry-" + metadata.infoHash()).start(() -> {
            long delayMillis = startRetryInitialMillis;
            try {
                while (true) {
                    // Sleeps out the backoff, or wakes early if retryStartNow() releases the
                    // semaphore. An early wake also restarts the backoff from its initial delay:
                    // something the operator just changed is the reason for it, so a failure right
                    // after that deserves a quick second look, not the long wait it had built up.
                    boolean woken = startRetryWake.tryAcquire(delayMillis, TimeUnit.MILLISECONDS);
                    startRetryWake.drainPermits();
                    if (state != TorrentState.ERROR || !startFailedRetryable) {
                        return;
                    }
                    start();
                    if (state != TorrentState.ERROR || !startFailedRetryable) {
                        return;
                    }
                    delayMillis = woken ? startRetryInitialMillis : Math.min(delayMillis * 2, START_RETRY_MAX_MILLIS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                startRetryActive = false;
            }
        });
    }

    /**
     * Cuts the background retry's wait short and tries the announce again right now - called when
     * something that could have caused the failure has just changed (the proxy settings or its
     * password). A no-op unless this session is in the retryable ERROR state; returns immediately
     * (the attempt itself runs on the retry thread). See scheduleStartRetry().
     */
    public void retryStartNow() {
        if (state == TorrentState.ERROR && startFailedRetryable) {
            startRetryWake.release();
        }
    }

    private void enterDownloading(List<PeerAddress> peers, long reannounceIntervalSeconds, PeerSource source) {
        // A start that gets this far has recovered from whatever error a previous attempt left -
        // without this the row would keep showing that stale message under a healthy state.
        lastError = null;
        recordKnownPeers(peers, source);
        forgetCompletionIfIncomplete();
        setState(TorrentState.DOWNLOADING);

        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(GuardedTask.of("reannounce", this::reannounce),
                reannounceIntervalSeconds, reannounceIntervalSeconds, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(GuardedTask.of("keep-alives", this::sendKeepAlives),
                KEEPALIVE_INTERVAL_SECONDS, KEEPALIVE_INTERVAL_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(GuardedTask.of("choking", this::updateChoking),
                CHOKING_INTERVAL_SECONDS, CHOKING_INTERVAL_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(GuardedTask.of("PEX", this::sendPexUpdates),
                PEX_INTERVAL_SECONDS, PEX_INTERVAL_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(GuardedTask.of("connection refill", this::fillConnections),
                CONNECTION_REFILL_INTERVAL_SECONDS, CONNECTION_REFILL_INTERVAL_SECONDS, TimeUnit.SECONDS);
        // Zero initial delay, unlike every task above - a freshly-started torrent shouldn't
        // wait a full dhtReannounceIntervalSeconds (default 300s) for its first DHT lookup,
        // the same immediacy the old trackerless-only startViaDht() used to provide
        // synchronously, just non-blockingly here instead. See discoverPeersViaDht()'s own
        // Javadoc.
        scheduler.scheduleWithFixedDelay(GuardedTask.of("DHT peer discovery", this::discoverPeersViaDht),
                0, dhtReannounceIntervalSeconds.get(), TimeUnit.SECONDS);

        fillConnections();
        // A restore()d torrent can already be fully complete before its first start() -
        // without this, it would sit in DOWNLOADING forever since nothing else here re-checks
        // completion (that normally only happens when a new piece is verified). See design_docs/0026.
        checkForCompletion();
    }

    /** Deliberately doesn't call closeStorage() - a paused torrent must still be able to
     * resume via start() and keep reading/writing normally. This mattered a lot more before
     * design_docs/0047: TorrentStorage used to hold its FileChannels open for its whole
     * lifetime and had no reopen path once closed, so closing storage here would have been
     * exactly the bug design_docs/0030 fixed. Now storage.close() only evicts idle entries
     * from the shared FileHandlePool - genuinely safe to call even on a pause, since a later
     * read()/write() would just reopen on demand - but there's still no reason to evict a
     * torrent's files the moment it's paused, since resumeTorrent() (or continued seeding)
     * will likely touch them again soon. Only close() actually evicts, for when the session
     * is being permanently discarded (removeTorrent, engine shutdown, AutoCloseable teardown
     * in tests) rather than merely paused. See design_docs/0030, design_docs/0047. */
    public synchronized void stop() {
        // Cancels a start() whose announce is still in flight: its outcome is discarded when it
        // returns. See design_docs/0092.
        lifecycleGeneration++;
        if (state == TorrentState.STOPPED) {
            return;
        }
        if (state == TorrentState.STARTING) {
            // Nothing is running yet. If the tracker accepts the in-flight STARTED, finishStart()
            // sees the bumped generation and sends the STOPPED itself. See design_docs/0098.
            startFailedRetryable = false;
            setState(TorrentState.STOPPED);
            return;
        }
        startFailedRetryable = false;
        if (missingFiles) {
            // A pause while the files are missing: record the intent and go quiet. It never
            // announced STARTED, so there is no STOPPED to send either.
            resumeWhenFilesReturn = false;
            setState(TorrentState.STOPPED);
            return;
        }
        // Totals captured now, before the connections they're read from are torn down.
        TrackerRequest stopped = new TrackerRequest(metadata.infoHash(), ourPeerId, ourListenPort,
                announceUploaded(), announceDownloaded(), bytesRemaining(), TrackerEvent.STOPPED, 0);
        setState(TorrentState.STOPPED);
        shutdownNetworking();
        // The announce itself is best-effort and can take as long as the slowest tracker's
        // timeout, so it runs in the background rather than holding up the caller (a pause
        // request, removal, or every other torrent's turn during engine shutdown). start()
        // waits for it, so a quick pause-then-resume can't deliver STARTED ahead of STOPPED.
        // See design_docs/0081.
        announceStoppedInBackground(stopped);
    }

    /** Caller holds the session lock. */
    private void announceStoppedInBackground(TrackerRequest stopped) {
        stoppedAnnounce = Thread.ofVirtual().name("stopped-announce-" + metadata.infoHash()).start(() -> {
            try {
                trackerClient.announce(stopped);
            } catch (RuntimeException ignored) {
                // best-effort - we've already stopped locally regardless
            }
        });
    }

    /** Waits for the background STOPPED announce that the last stop() started, if it is still
     * running. Returns false if it hasn't finished within the timeout (it keeps running). Used by
     * engine shutdown to give the announces a bounded chance to go out before the process exits.
     * See design_docs/0081. */
    public boolean awaitStoppedAnnounce(Duration timeout) throws InterruptedException {
        Thread announce = stoppedAnnounce;
        return announce == null || announce.join(timeout);
    }

    /** Stops (if not already) and releases storage - unlike a plain stop(), this session is
     * never coming back. See design_docs/0030. */
    @Override
    public void close() {
        stop();
        closeStorage();
    }

    /** The ERROR this sets is not retryable (startFailedRetryable is cleared): start() won't
     * leave it, only a recheck() will, and file handles reopen on demand when that reads - so
     * releasing storage here is safe, and frees the handles while the torrent sits failed.
     * Handles its own networking teardown rather than going through stop()/close(), because
     * stop() would announce STOPPED and overwrite the ERROR state this method just set. */
    private synchronized void fail(Throwable cause) {
        startFailedRetryable = false;
        if (state == TorrentState.ERROR || state == TorrentState.STOPPED) {
            return;
        }
        // A start() still announcing must not bring this back to DOWNLOADING on storage that has
        // just been closed. See design_docs/0098.
        lifecycleGeneration++;
        LOG.log(System.Logger.Level.WARNING, "Torrent " + metadata.infoHash() + " failed", cause);
        lastError = cause;
        setState(TorrentState.ERROR);
        shutdownNetworking();
        closeStorage();
    }

    private void shutdownNetworking() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        for (PeerConnection connection : connections) {
            connection.close();
        }
        connections.clear();
    }

    /** TorrentStorage.close() no longer declares IOException (see design_docs/0047) - it
     * just evicts this torrent's files from the shared FileHandlePool, which is a
     * best-effort, non-throwing operation on its own. */
    private void closeStorage() {
        storage.close();
    }

    /** DOWNLOADING/VERIFYING/SEEDING count as "active" for timeActiveMillis() - anything the
     * torrent is actively doing, not narrowly "transferring bytes right now". STOPPED/ERROR
     * don't. See design_docs/0064. */
    private static boolean isActiveState(TorrentState state) {
        return state == TorrentState.DOWNLOADING || state == TorrentState.VERIFYING || state == TorrentState.SEEDING;
    }

    /**
     * Keeps the per-piece holder counts (design_docs/0117) for exactly as long as the torrent is
     * DOWNLOADING: created and filled from the connections already open on the way in (a start,
     * or a finished torrent that wants a file it had skipped), dropped on the way to any other
     * state - completion, stop, error. Called from setState(), so no exit path can miss it.
     * Entering DOWNLOADING again always starts from fresh counts, which is also the recovery
     * should they ever be suspected wrong.
     *
     * <p>A Have or Bitfield that arrives between the state change and the counts being
     * published is not lost: the connection applied it to its own piece set first, and that set
     * is what the fill below reads.
     */
    private void trackAvailabilityOnlyWhileDownloading(TorrentState newState) {
        availabilityLock.lock();
        try {
            if (newState != TorrentState.DOWNLOADING) {
                holderCounts.current = null;
                return;
            }
            if (holderCounts.current != null) {
                return;
            }
            PieceAvailability<PeerConnection> fresh = new PieceAvailability<>(pieceManager.pieceCount());
            holderCounts.current = fresh;
            for (PeerConnection connection : connections) {
                countPieces(fresh, connection);
            }
        } finally {
            availabilityLock.unlock();
        }
    }

    /** Counts everything the connection currently holds, replacing what was counted for it. */
    private void countPieces(PieceAvailability<PeerConnection> counts, PeerConnection connection) {
        counts.replace(connection, connection.peerPieces(pieceManager.pieceCount()));
        forgetIfClosed(counts, connection);
    }

    /** Closes the gap where a connection is counted just after its disconnect was handled:
     * closed is set before onDisconnected() runs, so either that removal comes after the count
     * above, or this check sees the connection closed. Without it a dead connection's pieces
     * would stay counted until the next fresh start. */
    private void forgetIfClosed(PieceAvailability<PeerConnection> counts, PeerConnection connection) {
        if (connection.isClosed()) {
            counts.remove(connection);
        }
    }

    private void onPeerHas(PeerConnection connection, int pieceIndex) {
        PieceAvailability<PeerConnection> counts = holderCounts.current;
        if (counts != null) {
            counts.have(connection, pieceIndex);
            forgetIfClosed(counts, connection);
        }
    }

    private void onPeerSentItsPieces(PeerConnection connection) {
        PieceAvailability<PeerConnection> counts = holderCounts.current;
        if (counts != null) {
            countPieces(counts, connection);
        }
    }

    private void forgetPiecesOf(PeerConnection connection) {
        PieceAvailability<PeerConnection> counts = holderCounts.current;
        if (counts != null) {
            counts.remove(connection);
        }
    }

    private void setState(TorrentState newState) {
        TorrentState old = state;
        state = newState;
        trackAvailabilityOnlyWhileDownloading(newState);
        if (old != newState) {
            boolean wasActive = isActiveState(old);
            boolean nowActive = isActiveState(newState);
            if (nowActive && !wasActive) {
                activeSince = Instant.now();
            } else if (!nowActive && wasActive) {
                Instant since = activeSince;
                if (since != null) {
                    activeMillisAccumulated.addAndGet(Duration.between(since, Instant.now()).toMillis());
                }
                activeSince = null;
            }
            LOG.log(System.Logger.Level.INFO,
                    "Torrent " + metadata.infoHash() + ": " + old + " -> " + newState);
            // Guarded: a listener failure (the app's event log on a full disk, say) must not leave
            // this transition half-done - fail() still has networking and storage to tear down
            // after this call. See design_docs/0093.
            try {
                listener.onStateChanged(this, old, newState);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR, "State listener failed for " + metadata.infoHash(), e);
            }
        }
    }

    /** Package-private (not private) so tests can trigger exactly one reannounce cycle
     * directly, rather than waiting out the real scheduled interval (30s minimum) - same
     * rationale as TorrentEngine.selectTrackerTiers's own package-private-for-testing note.
     * A genuinely trackerless torrent's NoOpTrackerClient.announce() always succeeds
     * instantly with zero peers and a deliberately huge interval, so this cycle is harmless
     * (if largely pointless) for it - its real peer discovery is discoverPeersViaDht()'s job,
     * on its own independent schedule. See design_docs/0036's own 2026-09-06 revision.
     *
     * <p>dhtBackstopActive now purely reflects the tracker's own last-attempt health (true
     * on failure, false on success) - decoupled from whether a DHT lookup actually ran, since
     * discoverPeersViaDht() below runs on its own schedule regardless of tracker health. */
    void reannounce() {
        if (!state.isRunning()) {
            return;
        }
        try {
            TrackerResponse response = trackerClient.announce(new TrackerRequest(metadata.infoHash(), ourPeerId,
                    ourListenPort, announceUploaded(), announceDownloaded(), bytesRemaining(), null, NUM_WANT));
            dhtBackstopActive = false;
            recordKnownPeers(response.peers(), PeerSource.TRACKER);
            fillConnections();
        } catch (RuntimeException e) {
            // Transient tracker failure - existing connections keep working; retry next interval.
            // DHT peer discovery continues regardless, on its own schedule (discoverPeersViaDht()).
            LOG.log(System.Logger.Level.DEBUG, "Re-announce failed for " + metadata.infoHash(), e);
            dhtBackstopActive = true;
        }
    }

    /** BEP 5: independent, periodic DHT peer discovery - concurrent with, not a substitute
     * for, whatever a tracker itself already provides. Runs for any non-private torrent DHT
     * is eligible for (dhtEligible()), regardless of tracker health, on its own schedule (see
     * enterDownloading()) rather than being tied to reannounce()'s tracker-driven cadence -
     * this is the revision design_docs/0036 describes on 2026-09-06: DHT was previously only
     * ever consulted as a last-resort backstop once every tracker had failed outright
     * (start()'s backstop/the now-removed reannounceViaDhtBackstop()) or as the sole
     * mechanism for a genuinely trackerless torrent (the now-removed startViaDht()/
     * reannounceViaDht()) - both of those were real DHT usage, just gated far more narrowly
     * than a healthy tracker-bearing torrent needs to get any DHT-sourced peers at all.
     *
     * <p>Runs on its own virtual thread per tick, same reasoning as every other DHT call site
     * in this class: a multi-second lookup must never block the session's single scheduler
     * thread, shared with keepalive/choking/PEX/reannounce. addKnownPeers() is safe to call
     * regardless of what state the session is in by the time this completes. Package-private,
     * not private, so tests can trigger exactly one cycle directly rather than waiting out
     * the real scheduled interval - same rationale as reannounce()'s own package-private-for-
     * testing note. */
    void discoverPeersViaDht() {
        if (!dhtEligible()) {
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                List<PeerAddress> peers = dhtNode.findPeers(metadata.infoHash(), ourListenPort, false, DHT_QUERY_TIMEOUT);
                // DEBUG, not silent - this was the missing half of the attemptConnect() logging
                // added while diagnosing the original peer-count gap: without this, "DHT ran but
                // found almost nothing" and "DHT hasn't run yet" were indistinguishable from the
                // outside.
                LOG.log(System.Logger.Level.DEBUG, "DHT peer discovery for " + metadata.infoHash()
                        + " found " + peers.size() + " peer(s)");
                addKnownPeers(peers, PeerSource.DHT);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.DEBUG, "DHT peer discovery failed for " + metadata.infoHash(), e);
            }
        });
    }

    private void sendKeepAlives() {
        for (PeerConnection connection : connections) {
            connection.sendKeepAlive();
        }
    }

    /**
     * BEP 11 Peer Exchange: gossips which peers we're connected to, not our whole
     * knownAddresses candidate pool - PEX shares who's actually in the swarm and reachable,
     * not untested tracker/DHT candidates. The added/dropped delta is computed once per
     * session per cycle (not per connection - see design_docs/0040) against
     * previousPexPeers, then the same delta is sent to every currently-connected,
     * ut_pex-supporting peer, each with its own address filtered out of "added" (no point
     * telling a peer about itself). A peer that's connected but never sent an extended
     * handshake, or doesn't support ut_pex, is silently skipped (remoteExtensionId is
     * empty for it).
     *
     * <p>Package-private (not private) so tests can trigger exactly one PEX cycle
     * directly, rather than waiting out the real 60s scheduled interval - same rationale as
     * reannounce()'s own package-private-for-testing note.
     *
     * <p>BEP 27: never sends anything for a private torrent, regardless of what a connected
     * peer advertised in their own handshake - extensionsToAdvertise() only stops us
     * advertising ut_pex ourselves (so a well-behaved peer never sends us one), but a peer
     * choosing to advertise ut_pex support in *their* own handshake is entirely their own
     * decision, unaffected by ours; this is the check that actually stops us gossiping a
     * private swarm's membership regardless. */
    void sendPexUpdates() {
        if (metadata.isPrivate()) {
            return;
        }
        Set<PeerAddress> current = new HashSet<>();
        for (PeerConnection connection : connections) {
            current.add(connection.remoteAddress());
        }
        Set<PeerAddress> added = new HashSet<>(current);
        added.removeAll(previousPexPeers);
        Set<PeerAddress> dropped = new HashSet<>(previousPexPeers);
        dropped.removeAll(current);
        previousPexPeers = current;

        if (added.isEmpty() && dropped.isEmpty()) {
            return;
        }
        List<PeerAddress> addedCapped = added.stream().limit(MAX_PEX_ADDED_PER_MESSAGE).toList();
        List<PeerAddress> droppedList = List.copyOf(dropped);

        for (PeerConnection connection : connections) {
            connection.remoteExtensionId(PEX_EXTENSION_NAME).ifPresent(theirExtensionId -> {
                List<PeerAddress> addedForThisPeer =
                        addedCapped.stream().filter(a -> !a.equals(connection.remoteAddress())).toList();
                if (addedForThisPeer.isEmpty() && droppedList.isEmpty()) {
                    return;
                }
                connection.sendExtended(
                        theirExtensionId, PexCodec.encode(new PexMessage(addedForThisPeer, droppedList)));
            });
        }
    }

    /** Package-private, for tests only - a connected peer's own extended handshake
     * arrives asynchronously on that connection's read loop, independent of when
     * connectedPeerCount() first reflects the connection itself; a test that needs to
     * know remoteExtensionId is actually populated before triggering a PEX cycle (rather
     * than guessing with a sleep) polls this instead. See design_docs/0040. */
    boolean hasReceivedExtendedHandshakeFrom(PeerAddress address) {
        return connections.stream()
                .filter(c -> c.remoteAddress().equals(address))
                .anyMatch(c -> c.remoteExtensionId(PEX_EXTENSION_NAME).isPresent());
    }

    /** ut_pex is the only extension TorrentSession's own steady-state connections handle
     * (BEP 9's ut_metadata is only ever used by the separate one-shot MetadataFetcher
     * during magnet resolution, see design_docs/0028) - anything else, including our own
     * handshake (extendedMessageId 0, already consumed internally by PeerConnection before
     * this is even called), is ignored. "added" feeds straight into the existing
     * addKnownPeers() - same mechanism tracker/DHT-discovered peers already use; "dropped"
     * is decoded but deliberately never acted on (see design_docs/0040). A malformed
     * message is dropped silently rather than disconnecting a peer over one bad message.
     *
     * <p>BEP 27: ignored entirely for a private torrent, belt-and-suspenders against a
     * peer sending one anyway despite us never advertising support (extensionsToAdvertise())
     * - private-torrent peer discovery must stay confined to the tracker, so an unsolicited
     * PEX "added" list is never allowed to feed knownAddresses here even if one arrives. */
    private void handleExtended(PeerConnection connection, Extended extended) {
        if (metadata.isPrivate() || extended.extendedMessageId() != PEX_EXTENSION_ID) {
            return;
        }
        try {
            PexMessage message = PexCodec.decode(extended.payload());
            // BEP 11's own bound on "added", applied to what we accept as well as what we send -
            // one message could otherwise carry hundreds of thousands. See design_docs/0092.
            List<PeerAddress> added = message.added();
            addKnownPeers(added.subList(0, Math.min(MAX_PEX_ADDED_PER_MESSAGE, added.size())), PeerSource.PEX);
        } catch (RuntimeException ignored) {
            // Malformed ut_pex message - drop it, same tolerance MetadataFetcher's own
            // ut_metadata decoding already applies to a peer sending us garbage.
        }
    }

    /**
     * Starts outbound attempts while the session has free connection slots:
     * ATTEMPTS_PER_FREE_SLOT per free slot, since most dials fail, up to the session's attempt
     * bound (lower while seeding), less the attempts already in flight. Those are reads of two
     * counters, not atomic - concurrent calls can each see the same room - but
     * outboundAttemptSlots.tryAcquire() is what actually bounds how many attempts exist, every
     * call, however many threads race here, and an attempt that succeeds into a full session is
     * simply closed again (attemptConnect()). Addresses never tried come first; ones whose
     * backoff has ended (failedAddresses) fill whatever room is left, longest-waiting first.
     * inFlightAddresses.add()'s own atomic return value is what stops two concurrent calls from
     * both claiming the *same* candidate - see its own field Javadoc.
     */
    private void fillConnections() {
        TorrentState current = state;
        if (!current.isRunning()) {
            return;
        }
        int attemptBound = current == TorrentState.SEEDING
                ? Math.min(maxPendingOutbound, MAX_PENDING_OUTBOUND_SEEDING) : maxPendingOutbound;
        int pending = maxPendingOutbound - outboundAttemptSlots.availablePermits();
        long forFreeSlots = (long) connectionSlots.availablePermits() * ATTEMPTS_PER_FREE_SLOT;
        int wanted = (int) Math.min(forFreeSlots, attemptBound) - pending;
        if (wanted <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        List<PeerAddress> candidates = new ArrayList<>(knownAddresses.keySet().stream()
                .filter(address -> !failedAddresses.contains(address))
                .filter(this::dialable)
                .limit(wanted)
                .toList());
        if (candidates.size() < wanted) {
            failedAddresses.dueForRetry(now).stream()
                    .filter(knownAddresses::containsKey)
                    .filter(this::dialable)
                    .limit(wanted - candidates.size())
                    .forEach(candidates::add);
        }
        for (PeerAddress address : candidates) {
            if (!inFlightAddresses.add(address)) {
                // Lost the claim race to another concurrent fillConnections() call - it's
                // already being attempted, skip without touching a slot.
                continue;
            }
            if (failedAddresses.isBackingOff(address, System.currentTimeMillis()) || connectedTo(address)) {
                // Another attempt on this address finished (failed, or connected) after the
                // candidate list above was built and has already released its claim - see
                // inFlightAddresses's own Javadoc.
                inFlightAddresses.remove(address);
                continue;
            }
            if (!outboundAttemptSlots.tryAcquire()) {
                inFlightAddresses.remove(address);
                break;
            }
            Thread.ofVirtual().start(() -> attemptConnect(address));
        }
    }

    private boolean dialable(PeerAddress address) {
        return !inFlightAddresses.contains(address)
                && !ipFilter.isBlocked(address.address())
                && !connectedTo(address);
    }

    private boolean connectedTo(PeerAddress address) {
        return connections.stream().anyMatch(c -> c.remoteAddress().equals(address));
    }

    /** A failed address is left alone for a backoff (failedAddresses), then becomes eligible
     * again. On failure, releases this attempt's outboundAttemptSlots permit and calls
     * fillConnections() again so a fresh candidate takes its place - most tracker/DHT-supplied
     * addresses are unreachable at any given moment, so without that a burst of fast failures
     * leaves the session under-connected until the next external trigger (design_docs/0036's
     * 2026-09-06 revision). On success the attempt permit is swapped for a connectionSlots one;
     * if the session filled while this dial was pending (inbound peers, or other dials - there
     * are more attempts than free slots), the new connection is closed rather than kept over
     * the cap. */
    private void attemptConnect(PeerAddress address) {
        PeerConnection connection;
        try {
            PeerSource source = knownAddresses.getOrDefault(address, PeerSource.UNKNOWN);
            connection = connect(address, source);
        } catch (IOException | RuntimeException e) {
            // Most tracker-provided addresses are unreachable - this is the common case, not exceptional -
            // but silently swallowing every failure left no way to tell that apart from a systemic
            // connection-layer problem (e.g. every attempt failing) without this. DEBUG, not WARNING -
            // still the expected common case, just now observable when needed.
            LOG.log(System.Logger.Level.DEBUG, "Connection attempt to " + address + " for "
                    + metadata.infoHash() + " failed: " + e);
            // Recorded before the claim is released, never the other way round - see
            // inFlightAddresses's own Javadoc.
            failedAddresses.recordFailure(address, System.currentTimeMillis());
            inFlightAddresses.remove(address);
            outboundAttemptSlots.release();
            fillConnections();
            return;
        }
        outboundAttemptSlots.release();
        if (connection.remotePeerId().equals(ourPeerId)) {
            // Our own public address came back from a tracker, DHT or PEX and we dialled it.
            // Never again this session; close() runs onDisconnected(), which refills.
            LOG.log(System.Logger.Level.DEBUG, "Connection to " + address + " for " + metadata.infoHash()
                    + " is to ourselves - dropped");
            failedAddresses.exclude(address);
            inFlightAddresses.remove(address);
            connection.close();
            return;
        }
        if (!connectionSlots.tryAcquire()) {
            // Full - other peers took the room while this dial was pending. Not a failure of
            // the address, so it stays eligible for a later refill.
            inFlightAddresses.remove(address);
            connection.close();
            return;
        }
        if (!adopt(connection)) {
            // Reached, shook hands, then dropped us before we'd even registered it. Treated
            // like a failed attempt, so it isn't re-dialled on every refill.
            failedAddresses.recordFailure(address, System.currentTimeMillis());
            inFlightAddresses.remove(address);
            return;
        }
        failedAddresses.clear(address);
        // Now covered by the connections-based filter in fillConnections() instead.
        inFlightAddresses.remove(address);
        onPeerConnected(connection);
    }

    private PeerConnection connect(PeerAddress address, PeerSource source) throws IOException {
        if (utpEnabled) {
            try {
                return connectViaUtp(address, source);
            } catch (IOException | RuntimeException e) {
                LOG.log(System.Logger.Level.DEBUG, "uTP connect to " + address + " for "
                        + metadata.infoHash() + " failed, falling back to TCP: " + e);
            }
        }
        return PeerConnection.connect(address, metadata.infoHash(), ourPeerId, new PeerListener(),
                extensionsToAdvertise(), rateLimiters, encryptionMode.get(), source, proxyProvider);
    }

    /** No MSE over µTP, matching design_docs/0074's slice 3 inbound precedent - µTP already
     * looks like ordinary UDP traffic to DPI (MSE's whole point), so real clients (e.g.
     * libtorrent) skip MSE there too. socket is only ever closed here on failure - on success,
     * UtpSocket.close() (called transitively once the resulting PeerConnection closes) already
     * closes its own ownsSocket=true socket, the same lifecycle slice 1 established. */
    private PeerConnection connectViaUtp(PeerAddress address, PeerSource source) throws IOException {
        DatagramSocket socket = new DatagramSocket();
        try {
            UtpSocket utpSocket = UtpSocket.connect(socket,
                    new InetSocketAddress(address.address(), address.port()),
                    Duration.ofSeconds(utpConnectTimeoutSeconds.get()));
            return PeerConnection.connectViaUtp(utpSocket, address, metadata.infoHash(), ourPeerId,
                    new PeerListener(), extensionsToAdvertise(), rateLimiters, source);
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    /** Registers a freshly handshaken connection whose connectionSlots permit the caller has
     * just acquired - unless it has already died, or the session stopped while it was being
     * set up, in which case the permit is given back and false returned. PeerConnection starts
     * its read loop (and sends the extended handshake) before the factory method returns, so a
     * peer that closes straight after its handshake fires onDisconnected() before the caller
     * gets here; adding it regardless left dead connections in the set for the rest of the
     * session (80 listed against a cap of 30 on a seeding torrent after 13 hours, 2026-10-03).
     * Add first, then check: closed is set before onDisconnected() runs, so whichever side
     * loses the race still removes it, and slotHolders.remove() lets exactly one of them
     * release the permit. See design_docs/0017's 2026-10-03 and 2026-10-05 corrections. */
    private boolean adopt(PeerConnection connection) {
        slotHolders.add(connection);
        connections.add(connection);
        if (!state.isRunning()) {
            connection.close();
        }
        if (connection.isClosed()) {
            connections.remove(connection);
            forgetPiecesOf(connection);
            releaseSlot(connection);
            return false;
        }
        return true;
    }

    private void releaseSlot(PeerConnection connection) {
        if (slotHolders.remove(connection)) {
            connectionSlots.release();
        }
    }

    private void onPeerConnected(PeerConnection connection) {
        // ourListenPort doubles as our DHT node's UDP port too (see design_docs/0028), so
        // this is the one port value every peer needs telling about regardless of DHT
        // even being enabled this process - a peer with DHT disabled just ignores it.
        connection.sendPort(ourListenPort);
        if (pieceManager.completedCount() > 0) {
            connection.sendBitfield(buildBitfield());
        }
        updateInterest(connection);
    }

    /** Adopts a connection PeerServer already accepted and routed here by info hash - the
     * inbound counterpart to attemptConnect()/fillConnections(). Public since PeerServer calls it
     * from another package, as an IncomingConnectionHandler method reference. Closes the socket
     * itself, rather than throwing, when the session doesn't want the connection: PeerServer's
     * job ends at routing. Returns whether the connection was kept, so TorrentEngine can count
     * them (design_docs/0086). See design_docs/0038. */
    public boolean acceptIncomingConnection(Socket socket, InputStream in, OutputStream out, Handshake remoteHandshake)
            throws IOException {
        return acceptInbound(socket.getRemoteSocketAddress(), socket.getInetAddress(), socket::close, remoteHandshake,
                () -> PeerConnection.accept(socket, in, out, remoteHandshake, ourPeerId,
                        new PeerListener(), extensionsToAdvertise(), rateLimiters));
    }

    /** The µTP counterpart to acceptIncomingConnection(), for a connection UtpPeerAcceptor has
     * routed here after its own µTP handshake. Same rules. See design_docs/0074. */
    public boolean acceptIncomingUtpConnection(UtpSocket utpSocket, Handshake remoteHandshake) throws IOException {
        return acceptInbound(utpSocket.remoteAddress(), utpSocket.remoteAddress().getAddress(), utpSocket::close,
                remoteHandshake, () -> PeerConnection.acceptViaUtp(utpSocket, remoteHandshake, ourPeerId,
                        new PeerListener(), extensionsToAdvertise(), rateLimiters));
    }

    @FunctionalInterface
    private interface InboundTransport {
        void close() throws IOException;
    }

    @FunctionalInterface
    private interface InboundAccept {
        PeerConnection accept() throws IOException;
    }

    /** The rules both inbound paths share: refused (and closed) unless the session is running,
     * the address isn't blocked, it isn't our own connection to ourselves, and a connection slot
     * is free. Slots, not a connections.size() check: inbound and outbound share the
     * maxConnections budget, and a size check would let the two race past it. */
    private boolean acceptInbound(SocketAddress remote, InetAddress address, InboundTransport transport,
                                  Handshake remoteHandshake, InboundAccept accept) throws IOException {
        String refusal = null;
        if (!state.isRunning()) {
            refusal = "torrent is " + state;
        } else if (blocked(address)) {
            refusal = "address is blocked";
        } else if (remoteHandshake.peerId().equals(ourPeerId)) {
            refusal = "it is our own connection to ourselves";
        } else if (!connectionSlots.tryAcquire()) {
            refusal = "at the connection limit of " + maxConnections;
        }
        if (refusal != null) {
            logInboundRefused(remote, refusal);
            transport.close();
            return false;
        }
        PeerConnection connection;
        try {
            connection = accept.accept();
        } catch (IOException | RuntimeException e) {
            connectionSlots.release();
            throw e;
        }
        if (!adopt(connection)) {
            logInboundRefused(remote, "peer closed straight after the handshake");
            return false;
        }
        onPeerConnected(connection);
        return true;
    }

    /** DEBUG - the session's half of PeerServer's own per-connection logging: why a connection
     * that named this torrent was not kept. One that is kept shows up later as onDisconnected()'s
     * own line. */
    private void logInboundRefused(SocketAddress remote, String reason) {
        LOG.log(System.Logger.Level.DEBUG, "Inbound connection from " + remote
                + " for " + metadata.infoHash() + " not kept: " + reason);
    }

    /**
     * Seeds additional known peer addresses directly, bypassing tracker announce entirely.
     * Its only current external caller is TorrentEngine.onLsdPeerFound() (source LSD); source
     * is an explicit parameter rather than assumed, since this is a general "seed addresses
     * from outside" entry point, not an LSD-specific one - see design_docs/0066. Safe to call
     * regardless of current state; only actually attempts connections if the session is
     * already running.
     */
    public void addKnownPeers(List<PeerAddress> addresses, PeerSource source) {
        recordKnownPeers(addresses, source);
        fillConnections();
    }

    /** First source wins - putIfAbsent, not put, so a peer independently rediscovered later
     * through a different source keeps whichever one originally told us about it. See
     * design_docs/0066. */
    private void recordKnownPeers(Collection<PeerAddress> addresses, PeerSource source) {
        for (PeerAddress address : addresses) {
            if (blocked(address.address())) {
                continue;
            }
            if (knownAddresses.size() >= MAX_KNOWN_ADDRESSES && !knownAddresses.containsKey(address)
                    && !makeRoomInKnownAddresses()) {
                // Full of addresses not yet tried. The approximate size check (concurrent
                // callers) only lets it overshoot by a handful.
                return;
            }
            knownAddresses.putIfAbsent(address, source);
        }
    }

    /** At the cap, forgets every known address that has failed at least once and isn't being
     * dialled right now - they were the least likely to work anyway, and one is simply retried
     * if a tracker, DHT or PEX mentions it again. Throttled, since a list full of untried
     * addresses frees nothing and every further add would rescan it. True if there's now room.
     * The self-connection exclusion is kept (FailedAddresses.clear() never drops it). */
    private boolean makeRoomInKnownAddresses() {
        long now = System.currentTimeMillis();
        if (now - lastKnownAddressesPruneMillis >= KNOWN_ADDRESSES_PRUNE_INTERVAL_MILLIS) {
            lastKnownAddressesPruneMillis = now;
            knownAddresses.keySet().removeIf(address -> {
                if (failedAddresses.contains(address) && !inFlightAddresses.contains(address)) {
                    failedAddresses.clear(address);
                    return true;
                }
                return false;
            });
        }
        return knownAddresses.size() < MAX_KNOWN_ADDRESSES;
    }

    /** Package-private, for tests. */
    int knownAddressCount() {
        return knownAddresses.size();
    }

    private Bitfield buildBitfield() {
        byte[] bits = new byte[(pieceManager.pieceCount() + 7) / 8];
        for (int i = 0; i < pieceManager.pieceCount(); i++) {
            if (pieceManager.isComplete(i)) {
                bits[i / 8] |= (byte) (0x80 >> (i % 8));
            }
        }
        return new Bitfield(bits);
    }

    private void updateInterest(PeerConnection connection) {
        boolean weWantSomething = pieceManager.wantsAnyOf(connection::peerHasPiece);
        if (weWantSomething && !connection.amInterested()) {
            connection.sendInterested();
        } else if (!weWantSomething && connection.amInterested()) {
            connection.sendNotInterested();
        }
    }

    private void handleMessage(PeerConnection connection, PeerMessage message) {
        if (!state.isRunning()) {
            return;
        }
        switch (message) {
            case Unchoke ignored -> requestMore(connection);
            // PeerConnection has already applied both to its own piece set by the time they
            // arrive here.
            case Have have -> {
                onPeerHas(connection, have.pieceIndex());
                onAvailabilityChanged(connection);
            }
            case Bitfield ignored -> {
                onPeerSentItsPieces(connection);
                onAvailabilityChanged(connection);
            }
            case Piece piece -> onPieceBlockReceived(connection, piece);
            case Choke ignored -> inFlightBlocks.releaseAll(connection);
            // Re-evaluate immediately on interest change (in addition to the periodic tick)
            // so a peer isn't left waiting up to CHOKING_INTERVAL_SECONDS for a free slot.
            case Interested ignored -> updateChoking();
            case NotInterested ignored -> updateChoking();
            case Request request -> onBlockRequested(connection, request);
            // Requests are served synchronously and immediately (see onBlockRequested) -
            // there's never a queued/pending send to actually cancel.
            case Cancel ignored -> {
            }
            case Port port -> onPeerAnnouncedDhtPort(connection, port);
            case KeepAlive ignored -> {
            }
            // BEP 10's extension protocol has no torrent-level semantics of its own -
            // PeerConnection already handles the extended handshake internally (see
            // design_docs/0028). BEP 11's ut_pex is the one extension built on top of it
            // this class handles - see design_docs/0040.
            case Extended extended -> handleExtended(connection, extended);
        }
    }

    /**
     * A peer telling us its DHT node's UDP port isn't itself proof it's really a live one
     * there - verified with a direct ping (background, best-effort) before it can ever
     * reach our routing table, the same "only trust nodes directly heard from" rule
     * DhtNode's own query handling already follows for everything else. A no-op if DHT is
     * disabled for this process. See design_docs/0028.
     */
    private void onPeerAnnouncedDhtPort(PeerConnection connection, Port port) {
        if (dhtNode == null) {
            return;
        }
        InetSocketAddress address = new InetSocketAddress(connection.remoteAddress().address(), port.listenPort());
        Thread.ofVirtual().start(() -> {
            try {
                dhtNode.ping(address, DHT_PING_TIMEOUT);
            } catch (RuntimeException ignored) {
                // Not a reachable DHT node at that address/port - fine, just don't add it.
            }
        });
    }

    private void onAvailabilityChanged(PeerConnection connection) {
        updateInterest(connection);
        if (!connection.peerChoking() && connection.amInterested()) {
            requestMore(connection);
        }
    }

    /**
     * Fills this connection's request pipeline (sized from its own recent download rate) with
     * blocks no other peer currently has outstanding - see InFlightBlocks and
     * design_docs/0080, which superseded design_docs/0016's "no cross-peer coordination".
     */
    private void requestMore(PeerConnection connection) {
        if (connection.peerChoking()) {
            return;
        }
        int depth = pipelineDepthFor(connection);
        int misses = 0;
        while (connection.pendingRequestCount() < depth && misses < 3) {
            long now = System.currentTimeMillis();
            // The predicate skips pieces whose every missing block is already in flight on some
            // peer, so this peer moves on to another piece instead of idling behind the others.
            OptionalInt pieceIndex = pieceManager.selectNextPiece(
                    piece -> connection.peerHasPiece(piece) && hasRequestableBlock(piece, connection, now),
                    inFlightBlocks::anyInFlight);
            if (pieceIndex.isEmpty()) {
                if (inEndgame() && requestDuplicateBlock(connection, now)) {
                    continue;
                }
                break;
            }
            if (!requestOneBlock(pieceIndex.getAsInt(), connection, now)) {
                // Lost the claim to another peer between the check and the claim - re-select.
                misses++;
            }
        }
    }

    private static int pipelineDepthFor(PeerConnection connection) {
        int byRate = (int) Math.ceil(
                connection.downloadRateBytesPerSec() * PIPELINE_HORIZON_SECONDS / PieceManager.BLOCK_SIZE);
        return Math.max(MIN_PIPELINE_DEPTH, Math.min(MAX_PIPELINE_DEPTH, byRate));
    }

    private boolean hasRequestableBlock(int pieceIndex, PeerConnection connection, long now) {
        int blockCount = pieceManager.blockCount(pieceIndex);
        for (int block = 0; block < blockCount; block++) {
            if (!pieceManager.isBlockReceived(pieceIndex, block)
                    && inFlightBlocks.isFreeFor(
                            pieceIndex, pieceManager.blockOffsetWithinPiece(pieceIndex, block), connection, now)) {
                return true;
            }
        }
        return false;
    }

    /** Every still-missing wanted block is already in flight somewhere - nothing left to hand out
     * exclusively, so the tail would otherwise wait on the slowest holder. The count is
     * approximate (expired claims still count as in flight), which only errs toward waiting. */
    private boolean inEndgame() {
        return pieceManager.missingWantedBlocksAtMost(inFlightBlocks.size());
    }

    private boolean requestDuplicateBlock(PeerConnection connection, long now) {
        OptionalInt pieceIndex = pieceManager.selectNextPiece(piece -> connection.peerHasPiece(piece)
                && hasDuplicableBlock(piece, connection));
        if (pieceIndex.isEmpty()) {
            return false;
        }
        int piece = pieceIndex.getAsInt();
        int blockCount = pieceManager.blockCount(piece);
        for (int block = 0; block < blockCount; block++) {
            if (pieceManager.isBlockReceived(piece, block)) {
                continue;
            }
            int begin = pieceManager.blockOffsetWithinPiece(piece, block);
            if (inFlightBlocks.tryClaimDuplicate(piece, begin, connection, now, MAX_ENDGAME_HOLDERS_PER_BLOCK)) {
                connection.sendRequest(piece, begin, pieceManager.blockLength(piece, block));
                return true;
            }
        }
        return false;
    }

    private boolean hasDuplicableBlock(int pieceIndex, PeerConnection connection) {
        int blockCount = pieceManager.blockCount(pieceIndex);
        for (int block = 0; block < blockCount; block++) {
            if (!pieceManager.isBlockReceived(pieceIndex, block)
                    && inFlightBlocks.canDuplicate(pieceIndex,
                            pieceManager.blockOffsetWithinPiece(pieceIndex, block), connection,
                            MAX_ENDGAME_HOLDERS_PER_BLOCK)) {
                return true;
            }
        }
        return false;
    }

    private boolean requestOneBlock(int pieceIndex, PeerConnection connection, long now) {
        int blockCount = pieceManager.blockCount(pieceIndex);
        for (int block = 0; block < blockCount; block++) {
            if (pieceManager.isBlockReceived(pieceIndex, block)) {
                continue;
            }
            int begin = pieceManager.blockOffsetWithinPiece(pieceIndex, block);
            if (inFlightBlocks.tryClaim(pieceIndex, begin, connection, now)) {
                connection.sendRequest(pieceIndex, begin, pieceManager.blockLength(pieceIndex, block));
                return true;
            }
        }
        return false;
    }

    /**
     * Deliberately simple - no upload-rate tracking or reciprocity (real
     * BEP 3 tit-for-tat), just a capped rotation across whoever's
     * currently interested. Confirmed with the user as a reasonable
     * trade-off; see design_docs/0025 and ChokingStrategy's own Javadoc.
     * Synchronized since this can be triggered concurrently from multiple
     * peers' read-loop threads (on Interested/NotInterested) as well as
     * the periodic scheduled tick.
     */
    private synchronized void updateChoking() {
        if (!state.isRunning()) {
            return;
        }
        List<PeerConnection> interested = connections.stream().filter(PeerConnection::peerInterested).toList();
        Set<PeerConnection> toUnchoke =
                ChokingStrategy.selectToUnchoke(interested, MAX_UNCHOKED_PEERS, chokingRotation.getAndIncrement());

        for (PeerConnection connection : connections) {
            boolean shouldUnchoke = toUnchoke.contains(connection);
            if (shouldUnchoke && connection.amChoking()) {
                connection.sendUnchoke();
            } else if (!shouldUnchoke && !connection.amChoking()) {
                connection.sendChoke();
            }
        }
    }

    private void onBlockRequested(PeerConnection connection, Request request) {
        if (connection.amChoking()) {
            return; // a compliant peer shouldn't request while choked - ignore rather than serve
        }
        if (request.length() <= 0 || request.length() > MAX_SERVABLE_BLOCK_LENGTH) {
            return;
        }
        if (!pieceManager.isComplete(request.index())) {
            return;
        }
        byte[] block;
        try {
            block = storage.read(pieceManager.pieceOffset(request.index()) + request.begin(), request.length());
        } catch (IOException e) {
            // A failed read serving one peer isn't fatal to the whole session the way a
            // failed write while downloading is (see onPieceBlockReceived) - log and move on.
            LOG.log(System.Logger.Level.WARNING, "Failed to read block to serve for torrent " + metadata.infoHash(), e);
            return;
        }
        connection.sendPiece(request.index(), request.begin(), block);
    }

    private void onPieceBlockReceived(PeerConnection connection, Piece piece) {
        if (!isExpectedBlock(connection, piece)) {
            // Never asked this peer for it, or it doesn't fit a block we still need - writing it
            // could overwrite verified data. See design_docs/0090.
            LOG.log(System.Logger.Level.DEBUG, "Dropped unrequested block (" + piece.index() + ", "
                    + piece.begin() + ", " + piece.block().length + " bytes) from " + connection.remoteAddress()
                    + " for " + metadata.infoHash());
            return;
        }
        // Cancel the same block on every other peer that was also asked for it (endgame
        // duplicates, or a taken-over claim) - their replies would only be thrown away.
        for (PeerConnection holder : inFlightBlocks.release(piece.index(), piece.begin())) {
            if (holder != connection) {
                holder.sendCancel(piece.index(), piece.begin(), piece.block().length);
            }
        }
        if (pieceManager.isBlockReceived(piece.index(), piece.begin() / PieceManager.BLOCK_SIZE)) {
            // Duplicate of a block another peer already delivered (e.g. after a timed-out claim
            // was taken over) - nothing to write.
            requestMore(connection);
            return;
        }
        try {
            storage.write(pieceManager.pieceOffset(piece.index()) + piece.begin(), piece.block());
        } catch (IOException e) {
            fail(e);
            return;
        }
        pieceManager.markBlockReceived(piece.index(), piece.begin());

        if (pieceManager.isPieceReadyToVerify(piece.index())) {
            verifyPiece(piece.index());
        }
        requestMore(connection);
    }

    /** A block is only written if it is exactly one of the blocks of a not-yet-verified piece and
     * this connection holds a claim on it - which it only does after we sent it the matching
     * Request (requestOneBlock()/requestDuplicateBlock()). A late reply whose claim was already
     * released (choke, takeover) is dropped too; the block is simply requested again. */
    private boolean isExpectedBlock(PeerConnection connection, Piece piece) {
        int index = piece.index();
        int begin = piece.begin();
        if (index < 0 || index >= pieceManager.pieceCount() || begin < 0 || begin % PieceManager.BLOCK_SIZE != 0) {
            return false;
        }
        int blockIndex = begin / PieceManager.BLOCK_SIZE;
        return blockIndex < pieceManager.blockCount(index)
                && piece.block().length == pieceManager.blockLength(index, blockIndex)
                && !pieceManager.isComplete(index)
                && inFlightBlocks.isHeldBy(index, begin, connection);
    }

    /** Same pieceVerificationLimiter as verifyThenSettle() - bounds how many pieces are
     * mid-verification across the whole engine at once, not just this session's own
     * completions. See design_docs/0048. */
    private void verifyPiece(int pieceIndex) {
        boolean verified;
        pieceVerificationLimiter.acquireUninterruptibly();
        try {
            byte[] bytes = storage.read(pieceManager.pieceOffset(pieceIndex), pieceManager.pieceLength(pieceIndex));
            verified = pieceManager.verify(pieceIndex, bytes);
            if (!verified) {
                // Live download only, not verifyThenSettle()'s restore-time re-check - see
                // wastedBytes()'s own Javadoc. design_docs/0066.
                wastedBytes.addAndGet(bytes.length);
            }
        } catch (IOException e) {
            fail(e);
            return;
        } finally {
            pieceVerificationLimiter.release();
        }
        if (verified) {
            downloadedSinceStart.addAndGet(pieceManager.pieceLength(pieceIndex));
            try {
                listener.onPieceCompleted(this, pieceIndex);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR, "Piece listener failed for " + metadata.infoHash(), e);
            }
            for (PeerConnection connection : connections) {
                connection.sendHave(pieceIndex);
            }
            checkForCompletion();
        }
    }

    /**
     * A torrent that has data still to fetch has not completed, whatever its record says. The
     * stamp is carried across a remove-and-re-add and across restarts (design_docs/0064), which
     * is right while the data is still there; but a torrent re-added after its files were
     * deleted, or one that now wants files it had skipped, is downloading again. Without this
     * it kept the old time for good: its seed-time clock ran from the first completion, and it
     * was never "newly finished" to the attention list (design_docs/0064, 2026-12-29 addendum).
     * Cleared here, the next completion stamps a fresh time through the usual guard.
     *
     * <p>Called before the state moves to DOWNLOADING, under the same lock checkForCompletion()
     * stamps under. A complete torrent passing through DOWNLOADING on an ordinary start or
     * resume is untouched: it is wanted-complete.
     */
    private void forgetCompletionIfIncomplete() {
        synchronized (this) {
            if (completedAtEpochMillis != 0 && !pieceManager.isWantedComplete()) {
                completedAtEpochMillis = 0;
            }
        }
    }

    private void checkForCompletion() {
        boolean justCompleted;
        synchronized (this) {
            justCompleted = state == TorrentState.DOWNLOADING && pieceManager.isWantedComplete();
            if (justCompleted) {
                // Stamped *before* setState() flips the (volatile) state field, both still
                // inside this same synchronized block - not just "as soon as possible after."
                // state becomes visible as SEEDING to any other thread the instant setState()
                // runs, with no synchronization of its own required to observe that (a plain
                // volatile read, e.g. checkSeedingLimits() reading session.state() from a
                // completely different thread) - the Java Memory Model gives no guarantee that
                // such a reader also sees completedAtEpochMillis's write if it happened *after*
                // exiting this block, even by a few CPU instructions. Ordering it first, still
                // under the same lock, means the happens-before edge on the state write also
                // covers this one. Guarded, not unconditional - enterDownloading() calls
                // checkForCompletion() on every start(), including every resume and every
                // restart of an already-complete torrent (see its own comment), so without this
                // guard a routine pause/resume cycle would keep resetting the seed-time clock to
                // zero. See design_docs/0054/0064.
                // Recorded before the stamp below overwrites the evidence, and before setState()
                // calls the listener - see hadCompletedBefore().
                hadCompletedBefore = completedAtEpochMillis != 0;
                if (completedAtEpochMillis == 0) {
                    completedAtEpochMillis = System.currentTimeMillis();
                }
                setState(TorrentState.SEEDING);
            }
        }
        if (!justCompleted) {
            return;
        }
        for (PeerConnection connection : connections) {
            updateInterest(connection);
        }
        if (announceDownloaded() == 0) {
            // Already complete when this run started (restored, resumed, or priorities narrowed
            // to what we had) - it was not completed now, and trackers count every COMPLETED as
            // a finished download. See design_docs/0091.
            return;
        }
        // Off this thread - usually a peer's read loop, sometimes start() under the session lock -
        // since an announce can take a tracker timeout. See design_docs/0092.
        TrackerRequest completed = new TrackerRequest(metadata.infoHash(), ourPeerId, ourListenPort,
                announceUploaded(), announceDownloaded(), 0, TrackerEvent.COMPLETED, 0);
        Thread.ofVirtual().name("completed-announce-" + metadata.infoHash()).start(() -> {
            try {
                trackerClient.announce(completed);
            } catch (RuntimeException ignored) {
                // best-effort - local completion state doesn't depend on the tracker being reachable
            }
        });
    }

    public TorrentMetadata metadata() {
        return metadata;
    }

    public TorrentState state() {
        return state;
    }

    public Throwable lastError() {
        return lastError;
    }

    /** See the field's own Javadoc. */
    public boolean missingFiles() {
        return missingFiles;
    }

    /** How many of the files this torrent wants are gone from disk; 0 unless missingFiles(). */
    public int missingFileCount() {
        return missingFiles ? missingFileCount : 0;
    }

    /** Null when unknown - see this field's own Javadoc. */
    public Instant addedAt() {
        return addedAt;
    }

    /** 0 if this torrent has never completed - see this field's own Javadoc. See
     * design_docs/0054/0064. */
    public long completedAtEpochMillis() {
        return completedAtEpochMillis;
    }

    /** See this field's own Javadoc. */
    public boolean wasCompleteOnRestore() {
        return wasCompleteOnRestore;
    }

    /**
     * Whether this torrent already had a completion time when it last became complete - true
     * for a resume or restart of a finished torrent, false for a download that has just
     * finished for the first time (or again, after forgetCompletionIfIncomplete()).
     *
     * <p>For a listener's DOWNLOADING to SEEDING callback. completedAtEpochMillis() can't answer
     * this there: it is stamped before the state changes, so by the time a listener runs it is
     * never 0. That is why no COMPLETED library event was ever recorded for a real download
     * (design_docs/0055, 2026-12-29 addendum).
     */
    public boolean hadCompletedBefore() {
        return hadCompletedBefore;
    }

    public SeedingLimitOverride seedingLimitOverride() {
        return seedingLimitOverride;
    }

    /** Called by TorrentEngine after it's already persisted the new value to this torrent's
     * marker file - this only updates the live, in-memory copy the engine's own periodic
     * seeding-limit check reads. See design_docs/0054. */
    public void setSeedingLimitOverride(SeedingLimitOverride seedingLimitOverride) {
        this.seedingLimitOverride = seedingLimitOverride;
    }

    public TorrentLimitOverride torrentLimits() {
        return torrentLimitOverride;
    }

    /** Called by TorrentEngine after it's already persisted the new value to this torrent's
     * marker file - only the bandwidth half takes effect immediately (RateLimiters.forTorrent()
     * reads this field live); the maxConnectionsOverride half is stored but has no effect on
     * this already-constructed session's connectionSlots. See design_docs/0072. */
    public void setTorrentLimits(TorrentLimitOverride torrentLimitOverride) {
        this.torrentLimitOverride = torrentLimitOverride;
    }

    public int connectedPeerCount() {
        return connections.size();
    }

    /** How many of the connections above the remote peer opened to us (design_docs/0086). */
    public int incomingPeerCount() {
        int count = 0;
        for (PeerConnection connection : connections) {
            if (connection.incoming()) {
                count++;
            }
        }
        return count;
    }

    /** What TorrentEngine loads from (or defaults for a brand-new torrent to) this torrent's
     * lifetime-stats marker, and hands to create()/restoreAsync() - see design_docs/0064/0065.
     * NONE is the all-zero baseline every genuinely new torrent starts from. */
    public record PersistedLifetimeStats(long uploadedBytesBaseline, long activeMillisBaseline,
                                          long completedAtEpochMillis, long wastedBytesBaseline) {
        public static final PersistedLifetimeStats NONE = new PersistedLifetimeStats(0, 0, 0, 0);
    }

    /** baseline + this run's own contribution (bytesUploaded()) - see
     * lifetimeUploadedBytesBaseline's own Javadoc for why this isn't bytesUploaded() itself
     * made lifetime-cumulative. See design_docs/0064. */
    public long lifetimeUploadedBytes() {
        return lifetimeUploadedBytesBaseline + bytesUploaded();
    }

    /** Cumulative time spent DOWNLOADING/VERIFYING/SEEDING, across every process run this
     * torrent has ever existed for - see activeMillisAccumulated/activeSince's own Javadoc.
     * See design_docs/0064. */
    public long timeActiveMillis() {
        Instant since = activeSince;
        long ongoing = since == null ? 0 : Duration.between(since, Instant.now()).toMillis();
        return activeMillisAccumulated.get() + ongoing;
    }

    /** Bytes received and discarded because the piece they belonged to failed a live-download
     * hash check - see this field's own Javadoc for why restore-time re-verification
     * (verifyThenSettle()) deliberately doesn't feed this. See design_docs/0066. */
    public long wastedBytes() {
        return wastedBytes.get();
    }

    /** A read-only snapshot of one connected peer's state, for external consumers (the
     * REST layer) - not the live PeerConnection itself, which stays engine-internal (see
     * design_docs/0006/0031). */
    public record PeerSnapshot(
            PeerAddress address,
            PeerId peerId,
            boolean amChoking,
            boolean amInterested,
            boolean peerChoking,
            boolean peerInterested,
            long downloadedBytes,
            long uploadedBytes,
            boolean incoming,
            PeerSource source,
            /** Fraction (0-1) of the torrent's total pieces this peer has, per their
             * advertised bitfield/Have messages. See design_docs/0067. */
            double percentAvailable,
            /** Fraction (0-1) of the pieces *we still need* that this peer has - explains why
             * a peer isn't helping much (they may have plenty overall but little we lack). 0
             * when we need nothing (already complete/seeding) - moot once there's nothing left
             * to want. See design_docs/0067. */
            double relevance,
            /** Orthogonal to source/incoming above - which transport this connection actually
             * uses. See design_docs/0066's own addendum. */
            PeerTransportType transportType,
            /** At-a-glance health summary - see PeerActivity. design_docs/0076. */
            PeerActivity activity,
            /** This connection's own rates, from the sampling tick. See design_docs/0102. */
            TransferRate downloadRate,
            TransferRate uploadRate
    ) {
    }

    /** BitSet arithmetic: O(peers x pieces / 64), with one lock acquisition for the needed set
     * rather than one per piece per peer. */
    public List<PeerSnapshot> peers() {
        int totalPieces = pieceManager.pieceCount();
        BitSet neededPieces = pieceManager.stillNeededPieces();
        int stillNeeded = neededPieces.cardinality();
        return connections.stream()
                .map(c -> {
                    BitSet peerPieces = c.peerPieces(totalPieces);
                    int has = peerPieces.cardinality();
                    peerPieces.and(neededPieces);
                    int relevant = peerPieces.cardinality();
                    double percentAvailable = totalPieces == 0 ? 0 : (double) has / totalPieces;
                    double relevance = stillNeeded == 0 ? 0 : (double) relevant / stillNeeded;
                    return new PeerSnapshot(c.remoteAddress(), c.remotePeerId(), c.amChoking(), c.amInterested(),
                            c.peerChoking(), c.peerInterested(), c.downloadedBytes(), c.uploadedBytes(),
                            c.incoming(), c.source(), percentAvailable, relevance, c.transportType(),
                            c.activity(), transfer.peerDownload(c), transfer.peerUpload(c));
                })
                .toList();
    }

    /** How long "capped" stays true after the limiter last held this torrent back - long enough to
     * bridge the gaps between blocks under a tight cap, short enough to clear soon after the cap
     * stops biting. See design_docs/0102. */
    public static final long CAPPED_WINDOW_MILLIS = 3_000;

    /** Called by the engine's 1 s sampling tick, and only by it: meters every connection's bytes
     * since the last tick. Returns the torrent's total for the engine-wide figure. See
     * design_docs/0102. */
    public TransferDelta sampleTransfer(long elapsedNanos, long nowMillis) {
        TransferDelta delta = transfer.sample(connections, state.isRunning(), elapsedNanos, nowMillis);
        if (delta.downloadBytes() > 0 || delta.uploadBytes() > 0) {
            lastActivityMillis = nowMillis;
        }
        return delta;
    }

    /** When data last moved in either direction, by the 1 s sampling tick - 0 if none has since
     * this process started (not persisted). What a qBittorrent client calls last_activity
     * (design_docs/0107). */
    public long lastActivityMillis() {
        return lastActivityMillis;
    }

    /** IDLE unless running, so a pause reads 0 at once rather than on the next tick. */
    public TransferRate downloadRate() {
        return state.isRunning() ? transfer.download() : TransferRate.IDLE;
    }

    public TransferRate uploadRate() {
        return state.isRunning() ? transfer.upload() : TransferRate.IDLE;
    }

    /** SECOND or MINUTE; there is no per-torrent hourly history. */
    public TransferHistory transferHistory(HistoryResolution resolution, long nowMillis) {
        return switch (resolution) {
            case SECOND -> TransferHistory.ofSeconds(downloadRate(), uploadRate(), nowMillis);
            case MINUTE -> transfer.minutes().snapshot(nowMillis);
            case HOUR -> throw new IllegalArgumentException("Per-torrent history has no hourly resolution");
        };
    }

    /** The download limit applying to this torrent right now, and whose it is. */
    public AppliedLimit downloadLimit() {
        return rateLimiters.downloadLimit();
    }

    public AppliedLimit uploadLimit() {
        return rateLimiters.uploadLimit();
    }

    /** True if a rate limiter held any of this torrent's connections back in the last few
     * seconds. Asked of the connections, not by comparing the rate with the limit: torrents that
     * inherit the global limit share one bucket, so a torrent can be held back by the others'
     * traffic while well under the limit itself (design_docs/0072). See design_docs/0102. */
    public boolean downloadCapped(long nowMillis) {
        for (PeerConnection connection : connections) {
            if (connection.downloadThrottledWithin(CAPPED_WINDOW_MILLIS, nowMillis)) {
                return true;
            }
        }
        return false;
    }

    public boolean uploadCapped(long nowMillis) {
        for (PeerConnection connection : connections) {
            if (connection.uploadThrottledWithin(CAPPED_WINDOW_MILLIS, nowMillis)) {
                return true;
            }
        }
        return false;
    }

    /** Time to completion, and why there is none when there isn't. The pieces check is BitSet
     * arithmetic, O(peers x pieces / 64), and only runs for a running torrent with peers and
     * something left to get. See design_docs/0102. */
    public Eta eta() {
        long remaining = bytesRemaining();
        if (remaining <= 0 || !state.isRunning() || connections.isEmpty()) {
            return etaFrom(remaining, state.isRunning(), connections.size(), 0, false, 0);
        }
        int totalPieces = pieceManager.pieceCount();
        BitSet needed = pieceManager.stillNeededPieces();
        BitSet held = new BitSet(totalPieces);
        boolean allChoking = true;
        for (PeerConnection connection : connections) {
            held.or(connection.peerPieces(totalPieces));
            allChoking &= connection.peerChoking();
        }
        needed.andNot(held);
        return etaFrom(remaining, true, connections.size(), needed.cardinality(), allChoking,
                downloadRate().averageBytesPerSec());
    }

    /** EtaStatus's precedence as a pure function, for testing. */
    static Eta etaFrom(long bytesRemaining, boolean running, int peerCount, int unavailablePieces,
                       boolean allPeersChoking, long averageBytesPerSec) {
        if (bytesRemaining <= 0) {
            return Eta.of(EtaStatus.COMPLETE);
        }
        if (!running) {
            return Eta.of(EtaStatus.NOT_RUNNING);
        }
        if (peerCount == 0) {
            return Eta.of(EtaStatus.NO_PEERS);
        }
        if (unavailablePieces > 0) {
            return new Eta(null, EtaStatus.UNAVAILABLE, unavailablePieces);
        }
        if (allPeersChoking) {
            return Eta.of(EtaStatus.CHOKED);
        }
        if (averageBytesPerSec <= 0) {
            return Eta.of(EtaStatus.STALLED);
        }
        long seconds = (bytesRemaining + averageBytesPerSec - 1) / averageBytesPerSec;
        return new Eta(seconds, EtaStatus.ESTIMATE, 0);
    }

    /** Delegates straight to the wrapped TrackerClient - a plain TrackerClient reports
     * nothing (empty by default), NoOpTrackerClient (trackerless torrents) inherits that,
     * and MultiTrackerClient aggregates its TrackedTrackerClient-wrapped trackers' own
     * statuses. See design_docs/0031's Trackers endpoint. */
    public List<TrackerStatus> trackers() {
        return trackerClient.statuses();
    }

    /** A file's static shape (from TorrentMetadata.files()) plus how much of it is
     * currently downloaded, for external consumers - see design_docs/0031's Files
     * endpoint. bytesDownloaded is piece-granular (whole completed pieces only, same
     * verified-only basis as bytesDownloaded()/progress()), not block-granular - matches
     * pieceStates()'s own granularity, and a byte count that jumps in piece-sized steps
     * rather than continuously is fine for a per-file progress display. */
    public record FileProgress(List<String> pathSegments, long length, long bytesDownloaded,
                                  FilePriority priority) {
    }

    /** Files are laid out contiguously in the torrent's overall byte stream (standard
     * BitTorrent layout) with no alignment to piece boundaries, so a single piece can
     * span two files - each piece's contribution is split across every file it overlaps,
     * proportional to the overlap, rather than credited to just one of them. */
    public List<FileProgress> files() {
        List<TorrentFile> files = metadata.files();
        long[] fileStarts = new long[files.size() + 1];
        for (int f = 0; f < files.size(); f++) {
            fileStarts[f + 1] = fileStarts[f] + files.get(f).length();
        }
        // One pass over the pieces, both lists being in byte order: each complete piece credits
        // the files it overlaps, starting from the first file not wholly before it. O(pieces +
        // files) rather than O(pieces x files).
        long[] downloaded = new long[files.size()];
        int first = 0;
        for (int i = 0; i < pieceManager.pieceCount(); i++) {
            long pieceStart = pieceManager.pieceOffset(i);
            long pieceEnd = pieceStart + pieceManager.pieceLength(i);
            while (first < files.size() && fileStarts[first + 1] <= pieceStart) {
                first++;
            }
            if (!pieceManager.isComplete(i)) {
                continue;
            }
            for (int f = first; f < files.size() && fileStarts[f] < pieceEnd; f++) {
                long overlap = Math.min(pieceEnd, fileStarts[f + 1]) - Math.max(pieceStart, fileStarts[f]);
                if (overlap > 0) {
                    downloaded[f] += overlap;
                }
            }
        }
        FilePriorities priorities = pieceManager.filePriorities();
        List<FileProgress> progress = new ArrayList<>(files.size());
        for (int f = 0; f < files.size(); f++) {
            TorrentFile file = files.get(f);
            progress.add(new FileProgress(file.pathSegments(), file.length(), downloaded[f], priorities.get(f)));
        }
        return progress;
    }

    /** One entry per piece, in index order - see design_docs/0031's Piece map endpoint. */
    public List<PieceState> pieceStates() {
        List<PieceState> states = new ArrayList<>(pieceManager.pieceCount());
        for (int i = 0; i < pieceManager.pieceCount(); i++) {
            states.add(pieceManager.stateOf(i));
        }
        return states;
    }

    /** True for a torrent with no tracker at all - a trackerless magnet resolved via DHT,
     * or a plain .torrent upload that genuinely listed none (see design_docs/0028's
     * NoOpTrackerClient). A distinct concept from usesDht() below: this is about whether a
     * tracker exists at all, not whether DHT is actually contributing peers - a private
     * trackerless torrent (isTrackerless() true, usesDht() false) or a tracker-bearing
     * torrent with DHT globally disabled (isTrackerless() false, usesDht() false) both show
     * that the two can diverge. No longer what TorrentView.usesDht reads - see usesDht()
     * below, added by design_docs/0036's own 2026-09-06 revision. */
    public boolean isTrackerless() {
        return trackerClient instanceof NoOpTrackerClient;
    }

    /** True whenever DHT is actually eligible as a peer source for this torrent right now -
     * dhtEligible(), exposed publicly. Replaces isTrackerless() as what TorrentView.usesDht
     * reads (see design_docs/0031, design_docs/0036's own 2026-09-06 revision): DHT is now a
     * routine concurrent peer source for any non-private torrent with DHT configured, not
     * just a trackerless-only or last-resort mechanism, so "does this torrent have zero
     * trackers" is no longer the question the frontend's "DHT Enabled/Disabled" label
     * actually needs answered. */
    public boolean usesDht() {
        return dhtEligible();
    }

    /** BEP 27 gating, same reasoning as dhtEligible()/extensionsToAdvertise() above: a private
     * torrent's info hash must never be broadcast to the LAN via LSD either. lsdActive itself
     * is a construction-time snapshot of "was LSD running at the engine level when this session
     * was created" - see that field's own Javadoc for why this can't be a live dhtNode-style
     * reference. See design_docs/0062. */
    public boolean usesLsd() {
        return lsdActive && !metadata.isPrivate();
    }

    /** True only while the most recent tracker announce (start() or reannounce()) actually
     * failed - see design_docs/0036 for the backstop this originally tracked, design_docs/0039
     * for why this is exposed. Purely a tracker-health signal now (decoupled from whether a
     * DHT lookup happens to be running - see discoverPeersViaDht(), which runs on its own
     * schedule regardless). Always false for a trackerless torrent, whose NoOpTrackerClient
     * never fails. */
    public boolean isDhtBackstopActive() {
        return dhtBackstopActive;
    }

    public int completedPieceCount() {
        return pieceManager.completedCount();
    }

    public long bytesDownloaded() {
        return pieceManager.completedBytes();
    }

    /** Raw bytes received over the wire (every block, as soon as it arrives - see
     * PeerConnection), whether or not the piece it belongs to has passed verification
     * yet - unlike bytesDownloaded() (verified-complete pieces only, used for progress/%),
     * this exists purely for a rate calculation, where "how fast is data actually flowing
     * right now" matters more than "how much is proven correct so far". Never used for
     * progress: a piece that later fails verification has its block state reset
     * (PieceManager.verify), but this total isn't adjusted back down for that, so it
     * isn't a valid stand-in for verified progress. See design_docs/0031.
     *
     * <p>Mirrors bytesUploaded()'s accumulator-plus-live-connections pattern exactly (see
     * design_docs/0025) so a peer disconnecting doesn't cause this to drop. */
    public long bytesReceived() {
        long total = accumulatedReceived.get();
        for (PeerConnection connection : connections) {
            total += connection.downloadedBytes();
        }
        return total;
    }

    /** Announce "uploaded" - since the last STARTED. See uploadedAtStart. */
    private long announceUploaded() {
        return Math.max(0, bytesUploaded() - uploadedAtStart);
    }

    /** Announce "downloaded" - verified by live download since the last STARTED. See
     * uploadedAtStart. */
    private long announceDownloaded() {
        return downloadedSinceStart.get();
    }

    /** Where the torrent's content is on disk - see TorrentStorage.contentPath(). */
    public Path contentPath() {
        return storage.contentPath();
    }

    /** Bytes of the files this torrent wants (skipped files excluded) - the denominator of
     * progress(). See design_docs/0075. */
    public long wantedBytes() {
        return pieceManager.wantedBytes();
    }

    /** Wanted bytes not yet verified - a skipped file's bytes never count. See design_docs/0075. */
    public long bytesRemaining() {
        return pieceManager.wantedBytes() - pieceManager.wantedBytesCompleted();
    }

    /** accumulatedUploaded alone only reflects peers that have already disconnected -
     * this adds still-connected peers' live counters so the reported figure doesn't
     * undercount while we're actively serving anyone. See design_docs/0025. Public so
     * the app layer can expose it (e.g. in TorrentView), not just the tracker requests. */
    public long bytesUploaded() {
        long total = accumulatedUploaded.get();
        for (PeerConnection connection : connections) {
            total += connection.uploadedBytes();
        }
        return total;
    }

    /** Fraction of the *wanted* set that's verified - a torrent with a skipped file reads 100%
     * once everything else is done. See design_docs/0075. */
    public double progress() {
        long wanted = pieceManager.wantedBytes();
        return wanted == 0 ? 1.0 : (double) pieceManager.wantedBytesCompleted() / wanted;
    }

    public void setProxyProvider(ProxyProvider provider) {
        this.proxyProvider = provider;
    }

    public void setIpFilter(IpFilter filter) {
        this.ipFilter = filter;
    }

    /** True (and counted) when the blocklist refuses this address. */
    private boolean blocked(InetAddress address) {
        IpFilter filter = ipFilter;
        if (filter.isBlocked(address)) {
            filter.recordBlocked();
            return true;
        }
        return false;
    }

    /** Called after the blocklist changes (design_docs/0078): forgets already-known addresses that
     * are now blocked and closes established connections to them, so a reload takes effect on
     * peers we already have, not just future ones. Each closed connection releases its own slot
     * through the normal disconnect path. */
    public void applyIpFilterChange() {
        IpFilter filter = ipFilter;
        knownAddresses.keySet().removeIf(address -> filter.isBlocked(address.address()));
        for (PeerConnection connection : connections) {
            if (filter.isBlocked(connection.remoteAddress().address())) {
                filter.recordBlocked();
                connection.close();
            }
        }
    }

    public List<String> labelIds() {
        return labelIds;
    }

    public void setLabelIds(List<String> ids) {
        this.labelIds = List.copyOf(ids);
    }

    /** How this torrent was added, or null when that was never recorded - see AddedVia. */
    public AddedVia addedVia() {
        return addedVia;
    }

    /** Set once by TorrentEngine from the torrent's record, before the session is visible. */
    public void setAddedVia(AddedVia addedVia) {
        this.addedVia = addedVia;
    }

    public FilePriorities filePriorities() {
        return pieceManager.filePriorities();
    }

    /**
     * Applies new per-file priorities live (design_docs/0075). Throws IllegalArgumentException if
     * the count doesn't match the torrent's file count or nothing would be wanted. A completed
     * (SEEDING) torrent that now has unfinished wanted pieces drops back to DOWNLOADING; a
     * DOWNLOADING torrent whose wanted set is now already complete finishes immediately.
     */
    public void setFilePriorities(FilePriorities newPriorities) {
        if (newPriorities.priorities().size() != metadata.files().size()) {
            throw new IllegalArgumentException("Expected " + metadata.files().size()
                    + " priorities, got " + newPriorities.priorities().size());
        }
        pieceManager.setFilePriorities(newPriorities);
        forgetCompletionIfIncomplete();
        synchronized (this) {
            if (state == TorrentState.SEEDING && !pieceManager.isWantedComplete()) {
                setState(TorrentState.DOWNLOADING);
            }
        }
        if (!state.isRunning()) {
            return;
        }
        checkForCompletion();
        for (PeerConnection connection : connections) {
            updateInterest(connection);
            if (!connection.peerChoking() && connection.amInterested()) {
                requestMore(connection);
            }
        }
    }

    private final class PeerListener implements PeerConnectionListener {
        @Override
        public void onMessage(PeerConnection connection, PeerMessage message) {
            handleMessage(connection, message);
        }

        @Override
        public void onDisconnected(PeerConnection connection, Throwable cause) {
            accumulatedUploaded.addAndGet(connection.uploadedBytes());
            accumulatedReceived.addAndGet(connection.downloadedBytes());
            // Message only, no trace - a normal churn event, but without this there's no way to
            // tell a peer that left from one that dropped us over something we sent.
            LOG.log(System.Logger.Level.DEBUG, "Peer " + connection.remoteAddress() + " disconnected from "
                    + metadata.infoHash() + " after receiving " + connection.downloadedBytes() + " bytes: "
                    + (cause == null ? "closed locally" : cause));
            connections.remove(connection);
            inFlightBlocks.releaseAll(connection);
            forgetPiecesOf(connection);
            // Releases this connection's connectionSlots permit if it holds one (it doesn't if
            // it was closed before adopt(), e.g. a dial that landed in a full session) - then
            // backfills. Deliberately not added to failedAddresses: this peer was reachable and
            // connected successfully once, so there's no reason to treat it as dead going
            // forward (unlike attemptConnect()'s own catch block, which never got that far).
            // See design_docs/0017's own 2026-09-06 revision.
            releaseSlot(connection);
            fillConnections();
        }
    }
}
