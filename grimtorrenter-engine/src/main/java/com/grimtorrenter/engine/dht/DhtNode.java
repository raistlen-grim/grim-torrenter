package com.grimtorrenter.engine.dht;

import com.grimtorrenter.engine.Hashing;
import com.grimtorrenter.engine.bencode.BDictionary;
import com.grimtorrenter.engine.bencode.BList;
import com.grimtorrenter.engine.bencode.BString;
import com.grimtorrenter.engine.bencode.BValue;
import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.tracker.PeerAddress;
import com.grimtorrenter.engine.utp.UtpAcceptor;
import com.grimtorrenter.engine.utp.UtpPacketCodec;
import com.grimtorrenter.engine.utp.UtpSocket;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A BEP 5 Mainline DHT node: owns the single UDP socket used both to query other nodes and
 * to answer queries from them, matching a response back to whichever of our own outgoing
 * queries it belongs to by transaction id. Runs its receive loop on one dedicated virtual
 * thread, written as ordinary blocking-style I/O per design_docs/0007, same as
 * PeerConnection - unlike PeerConnection though, there's exactly one DhtNode per
 * TorrentEngine (the routing table, and the socket itself, are shared across every
 * torrent, not per-session).
 *
 * <p>Every message received - a query from another node, or a response to one of ours -
 * feeds the routing table with its immediate sender. Nodes merely mentioned inside a
 * find_node/get_peers response aren't inserted here: standard Kademlia hygiene only trusts
 * a node once directly heard from, and treats third-party-reported ones as lookup
 * candidates to contact, not routing-table-worthy on their own.
 *
 * <p>Also answers "get_peers" and "announce_peer" queries from other nodes: a peer store
 * (which peers have announced for which info hash, expired after PEER_EXPIRY) backs
 * get_peers, and a rotating-secret token scheme (BEP 5's own recommended approach) guards
 * announce_peer against an announce that didn't follow a real get_peers lookup first.
 *
 * <p>{@code getPeers}/{@code announcePeer} are this node's own client-side queries (one
 * specific address at a time, same shape as ping/findNode) - the iterative, many-node
 * peer discovery built on top of them lives in PeerLookup, not here.
 */
public final class DhtNode implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(DhtNode.class.getName());

    private static final int RECEIVE_BUFFER_SIZE = 2048;
    private static final int TRANSACTION_ID_LENGTH = 2;
    private static final String ID = "id";
    private static final String NODES = "nodes";
    private static final String VALUES = "values";
    private static final String TOKEN = "token";

    private static final long ERROR_BAD_TOKEN = 203;
    private static final Duration PEER_EXPIRY = Duration.ofMinutes(30);
    /** Peer-store bounds - see recordAnnounce(). Comparable to libtorrent's dht_max_torrents
     * (2000) and dht_max_peers (500, of which it returns at most ~100 per reply). */
    static final int MAX_STORED_INFO_HASHES = 2000;
    static final int MAX_PEERS_PER_INFO_HASH = 100;
    /** Keeps a get_peers reply's "values" comfortably inside one UDP datagram. */
    static final int MAX_PEERS_PER_RESPONSE = 50;
    private static final long FULL_STORE_PRUNE_INTERVAL_MILLIS = 60_000;
    private volatile long lastFullStorePruneMillis;
    /** Stale contacts currently being pinged by replaceIfUnreachable() - one ping per stale node
     * at a time, however many packets from new ids land in its full bucket meanwhile. Bounded by
     * the number of buckets (each full bucket has one least-recently-seen contact). */
    private final Set<NodeId> pendingReplacements = ConcurrentHashMap.newKeySet();
    private static final Duration SECRET_ROTATION_INTERVAL = Duration.ofMinutes(5);
    /** Same 5s convention Bootstrap/PeerLookup/TorrentSession's own DHT query timeouts
     * already use - how long to wait for a full bucket's stale contact to answer a
     * replacement ping before evicting it. See design_docs/0028's own 2026-08-30 addendum. */
    private static final Duration REPLACEMENT_PING_TIMEOUT = Duration.ofSeconds(5);
    /** Same 5s convention, for the single find_node lookup a periodic bucket refresh issues. */
    private static final Duration REFRESH_QUERY_TIMEOUT = Duration.ofSeconds(5);
    /** Below this many known nodes, refreshRoutingTable() re-runs full bootstrap instead of
     * a narrow single-bucket refresh - see that method's own Javadoc for why. Reuses
     * RoutingTable.BUCKET_SIZE as a natural "at least one healthy bucket's worth" cutoff,
     * not because it means anything more specific than "clearly still too sparse to be
     * worth a targeted refresh." */
    private static final int MIN_HEALTHY_NODE_COUNT = RoutingTable.BUCKET_SIZE;

    private final NodeId ourId;
    private final DatagramSocket socket;
    private final RoutingTable routingTable;
    private final SecureRandom random = new SecureRandom();
    private final Map<BString, CompletableFuture<KrpcMessage>> pendingQueries = new ConcurrentHashMap<>();
    private final Map<InfoHash, Map<PeerAddress, Instant>> peerStore = new ConcurrentHashMap<>();
    private final Thread receiveLoopThread;
    private final UtpAcceptor utpAcceptor;
    private volatile boolean closed;

    // Only ever read/rotated from the single receive-loop thread (issueToken/isValidToken
    // are only reached via handleQuery), so these need no synchronization of their own.
    private byte[] currentSecret = randomSecret();
    private byte[] previousSecret = randomSecret();
    private Instant secretRotatedAt = Instant.now();

    /** No µTP wiring configured - every inbound ST_SYN completes the µTP-level handshake then is
     * immediately closed, the same observable "no inbound µTP support" outcome as before slice 3
     * existed. What every pre-slice-3 caller (production code not yet passing Settings.
     * utpEnabled through, and every existing test) gets via the two-arg constructor below. */
    public DhtNode(NodeId ourId, int port) {
        this(ourId, port, UtpSocket::close);
    }

    /**
     * onUtpConnectionAccepted is called once per new inbound µTP connection, after its own
     * ST_SYN/ST_STATE handshake has completed - on a dedicated virtual thread (see
     * utp.UtpAcceptor), never inline from this node's own receive loop. design_docs/0074's slice
     * 3: µTP shares this node's socket/port rather than opening a second one, gated end-to-end by
     * Settings.utpEnabled - TorrentEngine passes UtpSocket::close here (reject every inbound
     * attempt) whenever that setting, or inbound connections generally, are off.
     */
    public DhtNode(NodeId ourId, int port, Consumer<UtpSocket> onUtpConnectionAccepted) {
        this.ourId = ourId;
        try {
            // Unbound construction + setReuseAddress(true) before bind() - the convenience
            // constructor new DatagramSocket(port) binds immediately with no chance to set
            // this first. Without it, quickly re-binding the same port right after close()
            // (e.g. Quarkus dev mode's live-reload tearing down and recreating the engine on
            // every backend source change) can fail with "Address already in use" for a
            // window after the old socket closes, purely from OS-level lingering, even though
            // nothing else is actually still using the port. See design_docs/0058.
            this.socket = new DatagramSocket(null);
            this.socket.setReuseAddress(true);
            this.socket.bind(new InetSocketAddress(port));
        } catch (SocketException e) {
            throw new DhtException("Could not bind DHT socket to port " + port, e);
        }
        this.routingTable = new RoutingTable(ourId);
        this.utpAcceptor = new UtpAcceptor(socket, onUtpConnectionAccepted);
        this.receiveLoopThread = Thread.ofVirtual().start(this::receiveLoop);
    }

    public NodeId ourId() {
        return ourId;
    }

    public int port() {
        return socket.getLocalPort();
    }

    public RoutingTable routingTable() {
        return routingTable;
    }

    /** True once the routing table has stayed sparser than {@link #MIN_HEALTHY_NODE_COUNT}
     * known nodes - the same threshold {@link #refreshRoutingTable()} already uses to decide
     * "still too sparse, worth a full bootstrap retry rather than a narrow bucket refresh."
     * Exposed for {@code TorrentEngine.serviceStatuses()} (see design_docs/0059's own
     * DEGRADED-state addendum) - a live, on-demand check, not a cached/debounced one: this
     * node is running and self-healing (refreshRoutingTable() keeps retrying bootstrap below
     * this threshold), so "degraded" here means "still filling in right now," not "stuck." */
    public boolean isDegraded() {
        return routingTable.size() < MIN_HEALTHY_NODE_COUNT;
    }

    /** Every known contact's address, for persisting the routing table across restarts (see
     * design_docs/0028's own 2026-08-30 addendum) - no id, no other metadata. The id isn't
     * needed to re-ping a persisted contact on the next start, and dropping it sidesteps any
     * concern about trusting a stale/wrong id: the real, current one always comes back fresh
     * in that ping's own response, the same as any other newly-heard-from contact. */
    public List<InetSocketAddress> knownContacts() {
        return routingTable.allNodes().stream()
                .map(node -> new InetSocketAddress(node.address(), node.port()))
                .toList();
    }

    /** Populates our routing table from cold start (BEP 5's well-known bootstrap nodes,
     * then an iterative find_node lookup for our own id - see Bootstrap/NodeLookup). Safe
     * to call with no network access: a bootstrap node that doesn't respond is skipped,
     * and if none of them do, this just leaves the routing table empty rather than
     * throwing. */
    public void bootstrap() {
        Bootstrap.run(this);
    }

    /** Same as {@link #bootstrap()}, but pings additionalContacts first (a warm start from a
     * previously-persisted routing table - see design_docs/0028's own 2026-08-30 addendum) -
     * a head start alongside the hardcoded well-known hosts, not a replacement for them.
     * Pinged <b>concurrently</b> (one virtual thread per contact), unlike
     * {@code Bootstrap.seedFrom()}'s own sequential loop over just 5 hardcoded hosts - a
     * persisted list can be far larger, and pinging it sequentially would scale wall-clock
     * time with its size instead of staying roughly one timeout's worth regardless. Same
     * round-of-concurrent-queries shape {@code NodeLookup}/{@code TorrentEngine.raceOneRound()}
     * already establish elsewhere in this codebase. Each contact is verified the same way any
     * bootstrap host is - only trusted (reaches the routing table via {@link #seen}) if it
     * actually answers; an unreachable one costs one timeout and is silently skipped, same
     * tolerance {@code Bootstrap.seedFrom()} already has. */
    public void bootstrap(List<InetSocketAddress> additionalContacts) {
        if (!additionalContacts.isEmpty()) {
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> pings = additionalContacts.stream()
                        .<Future<?>>map(address -> executor.submit(() -> pingQuietly(address)))
                        .toList();
                for (Future<?> ping : pings) {
                    try {
                        ping.get();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (ExecutionException e) {
                        // pingQuietly() never throws - unreachable in practice.
                    }
                }
            }
        }
        bootstrap();
    }

    private void pingQuietly(InetSocketAddress address) {
        try {
            ping(address, REPLACEMENT_PING_TIMEOUT);
        } catch (DhtException e) {
            LOG.log(System.Logger.Level.DEBUG, "Persisted DHT contact " + address + " did not respond", e);
        }
    }

    /** Runs one periodic routing-table-maintenance tick.
     *
     * <p><b>Below {@link #MIN_HEALTHY_NODE_COUNT} known nodes, re-runs full {@link #bootstrap()}</b>
     * instead of a narrow single-bucket refresh - a real, observed failure mode (2026-08-30):
     * bootstrap only successfully contacts a fraction of BEP 5's well-known hosts on some
     * networks/runs (flaky reachability to those specific hosts, seen independently of this
     * feature), and if that leaves the table with only a handful of contacts, the self-lookup
     * that follows has almost nothing to expand from and can terminate having found barely
     * more than what bootstrap itself supplied. The bucket-refresh path below is powerless to
     * recover from that on its own: NodeLookup always seeds itself from whatever's already in
     * the routing table, so repeatedly refreshing individual buckets from a near-empty table
     * just re-queries the same one or two known contacts for different targets, not a genuine
     * second chance at reaching the wider network. Re-running bootstrap gives exactly that -
     * another real attempt at contacting the well-known hosts, which may simply succeed this
     * time (transient DNS/network hiccups, not a permanent block, are the common case).
     *
     * <p>Otherwise, picks the bucket that's gone longest without activity
     * ({@link RoutingTable#mostOverdueBucket()} - a never-touched bucket always comes first)
     * and runs a find_node lookup for a random id inside that bucket's own range
     * ({@link RoutingTable#randomIdInBucket}). Bootstrap's own self-lookup only ever explores
     * the neighborhood near our id; calling this on a schedule (see TorrentEngine's
     * maintenanceScheduler) is what actually reaches every other bucket over time, the same
     * way a real DHT client's periodic bucket refresh does. See design_docs/0028's own
     * 2026-08-30 addendum.
     *
     * <p>Safe to call with an empty or barely-populated routing table (same as bootstrap()) -
     * the lookup just starts from whatever's known and may find nothing, same as any other
     * empty-table lookup. Blocking - intended to be called from its own thread (a scheduled
     * tick spawns a virtual thread for this, never runs it inline), same reasoning as
     * bootstrap() itself. */
    public void refreshRoutingTable() {
        pruneExpiredPeers();
        if (routingTable.size() < MIN_HEALTHY_NODE_COUNT) {
            bootstrap();
            return;
        }
        int bucketIndex = routingTable.mostOverdueBucket();
        NodeId target = routingTable.randomIdInBucket(bucketIndex);
        NodeLookup.run(this, target, REFRESH_QUERY_TIMEOUT);
        routingTable.markRefreshed(bucketIndex);
    }

    /**
     * Iteratively finds peers for infoHash via BEP 5 get_peers, announcing us as a peer
     * for it (on announcePort, or the query's own source port if announceImpliedPort is
     * true) to the closest nodes queried along the way - see PeerLookup, the sole reason
     * this exists as a thin public wrapper (PeerLookup itself, like the rest of this
     * package's internals, stays package-private).
     */
    public List<PeerAddress> findPeers(
            InfoHash infoHash, int announcePort, boolean announceImpliedPort, Duration perQueryTimeout) {
        return PeerLookup.findPeers(this, infoHash, announcePort, announceImpliedPort, perQueryTimeout);
    }

    /** BEP 5 "ping" - just confirms address is a live DHT node; throws DhtException on
     * timeout or an error reply. */
    public void ping(InetSocketAddress address, Duration timeout) {
        KrpcMessage response = sendAndAwait(address, transactionId -> new Ping(transactionId, ourId), timeout);
        requireNotError(response, address);
    }

    /** BEP 5 "find_node" - asks address for the contact info of the nodes closest to
     * target it knows about. */
    public List<NodeInfo> findNode(InetSocketAddress address, NodeId target, Duration timeout) {
        KrpcMessage response =
                sendAndAwait(address, transactionId -> new FindNode(transactionId, ourId, target), timeout);
        requireNotError(response, address);
        BDictionary returnValues = ((KrpcResponse) response).returnValues();
        if (!(returnValues.get(NODES) instanceof BString nodes)) {
            throw new DhtException(address + "'s find_node response is missing 'nodes'");
        }
        return CompactNodes.decode(nodes);
    }

    /** BEP 5 "get_peers" - asks address for peers it knows about for infoHash, or (if it
     * knows none) the nodes closest to it, plus a token to use in a follow-up
     * announce_peer to this same address. */
    public GetPeersResult getPeers(InetSocketAddress address, InfoHash infoHash, Duration timeout) {
        KrpcMessage response =
                sendAndAwait(address, transactionId -> new GetPeers(transactionId, ourId, infoHash), timeout);
        requireNotError(response, address);
        BDictionary returnValues = ((KrpcResponse) response).returnValues();
        if (!(returnValues.get(TOKEN) instanceof BString token)) {
            throw new DhtException(address + "'s get_peers response is missing 'token'");
        }
        List<PeerAddress> peers =
                returnValues.get(VALUES) instanceof BList values ? CompactPeers.decode(values) : List.of();
        List<NodeInfo> nodes =
                returnValues.get(NODES) instanceof BString compactNodes ? CompactNodes.decode(compactNodes) : List.of();
        return new GetPeersResult(token, peers, nodes);
    }

    /** BEP 5 "announce_peer" - tells address we're a peer for infoHash, reachable on port
     * (or, if impliedPort is true, on whatever port this query is actually sent from).
     * token must be one address itself handed back from an earlier getPeers call to it. */
    public void announcePeer(
            InetSocketAddress address, InfoHash infoHash, int port, boolean impliedPort, BString token,
            Duration timeout) {
        KrpcMessage response = sendAndAwait(address, transactionId ->
                new AnnouncePeer(transactionId, ourId, infoHash, impliedPort, port, token), timeout);
        requireNotError(response, address);
    }

    private void requireNotError(KrpcMessage response, InetSocketAddress address) {
        if (response instanceof KrpcError error) {
            throw new DhtException(address + " returned KRPC error " + error.code() + ": " + error.message());
        }
    }

    private KrpcMessage sendAndAwait(
            InetSocketAddress address, Function<BString, KrpcQuery> queryBuilder, Duration timeout) {
        CompletableFuture<KrpcMessage> future = new CompletableFuture<>();
        BString transactionId = reserveTransactionId(future);
        try {
            send(address, queryBuilder.apply(transactionId));
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (IOException e) {
            throw new DhtException("Could not send to " + address, e);
        } catch (TimeoutException e) {
            throw new DhtException("No response from " + address + " within " + timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DhtException("Interrupted while waiting for a response from " + address);
        } catch (CancellationException e) {
            // close() cancels every query still waiting. Unchecked, so without this it would
            // skip every caller's DhtException handling and end the lookup's thread with an
            // uncaught exception on each shutdown. See design_docs/0028's 2026-12-29 addendum.
            throw new DhtException("DHT node closed while waiting for a response from " + address);
        } catch (ExecutionException e) {
            throw new DhtException("Failed while waiting for a response from " + address, e.getCause());
        } finally {
            pendingQueries.remove(transactionId, future);
        }
    }

    private BString reserveTransactionId(CompletableFuture<KrpcMessage> future) {
        byte[] bytes = new byte[TRANSACTION_ID_LENGTH];
        while (true) {
            random.nextBytes(bytes);
            BString candidate = BString.of(bytes);
            if (pendingQueries.putIfAbsent(candidate, future) == null) {
                return candidate;
            }
        }
    }

    private void send(InetSocketAddress address, KrpcMessage message) throws IOException {
        byte[] bytes = KrpcCodec.encode(message);
        socket.send(new DatagramPacket(bytes, bytes.length, address));
    }

    private void trySend(InetSocketAddress address, KrpcMessage message) {
        try {
            send(address, message);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "Could not send DHT response to " + address, e);
        }
    }

    private void receiveLoop() {
        byte[] buffer = new byte[RECEIVE_BUFFER_SIZE];
        while (!closed) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                if (closed) {
                    return;
                }
                LOG.log(System.Logger.Level.WARNING, "DHT socket receive failed", e);
                continue;
            }
            byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());
            handlePacket(data, (InetSocketAddress) packet.getSocketAddress());
        }
    }

    /** Never lets an exception escape - a single malformed, unsupported, or otherwise
     * unhandleable packet must not kill the receive loop for every other torrent relying
     * on this shared node. µTP packets (design_docs/0074's slice 3) are demuxed ahead of the
     * KRPC decode by their own header shape - see UtpPacketCodec.looksLikeUtpPacket - and
     * handed to utpAcceptor rather than ever reaching KrpcCodec.decode.
     *
     * <p><b>Real bug, fixed 2026-09-15</b>: the µTP branch below originally called
     * utpAcceptor.handlePacket() outside this method's own try/catch, trusting that method's own
     * "never lets an exception escape" Javadoc claim instead of independently enforcing it here
     * too - exactly the kind of single-point-of-trust this method's own class-level design
     * otherwise avoids. UtpAcceptor.handlePacket() is now fixed to actually honor its own
     * contract (see its own dated note), but this defense-in-depth wrapping stays regardless -
     * this method's own guarantee must never depend on a collaborator never having a bug, the
     * same reasoning the KRPC path below has always followed. */
    private void handlePacket(byte[] data, InetSocketAddress from) {
        if (UtpPacketCodec.looksLikeUtpPacket(data)) {
            try {
                utpAcceptor.handlePacket(data, from);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.DEBUG, "Ignoring unhandleable uTP packet from " + from, e);
            }
            return;
        }
        try {
            KrpcMessage message = KrpcCodec.decode(data);
            switch (message) {
                case KrpcQuery query -> handleQuery(query, from);
                case KrpcResponse response -> handleResponse(response, from);
                case KrpcError error -> handleError(error, from);
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "Ignoring unhandleable DHT packet from " + from, e);
        }
    }

    private void handleQuery(KrpcQuery query, InetSocketAddress from) {
        seen(query.id(), from);
        trySend(from, buildResponse(query, from));
    }

    private KrpcMessage buildResponse(KrpcQuery query, InetSocketAddress from) {
        return switch (query) {
            case Ping p -> idOnlyResponse(p.transactionId());
            case FindNode f -> findNodeResponse(f.transactionId(), f.target());
            case GetPeers g -> getPeersResponse(g, from);
            case AnnouncePeer a -> announcePeerResponse(a, from);
        };
    }

    private KrpcResponse idOnlyResponse(BString transactionId) {
        return new KrpcResponse(transactionId, new BDictionary(Map.of(BString.of(ID), idValue())));
    }

    private KrpcResponse findNodeResponse(BString transactionId, NodeId target) {
        List<NodeInfo> closest = routingTable.closestNodes(target, RoutingTable.BUCKET_SIZE);
        Map<BString, BValue> values = new HashMap<>();
        values.put(BString.of(ID), idValue());
        values.put(BString.of(NODES), CompactNodes.encode(closest));
        return new KrpcResponse(transactionId, new BDictionary(values));
    }

    /** Returns whichever peers we know about for infoHash (and a token, for a follow-up
     * announce_peer to prove it came after this lookup) - or, if we know none, the same
     * "nodes" closest-contacts fallback find_node uses, treating the info hash as a point
     * in the same 160-bit id space node ids occupy (standard Kademlia/BEP 5 convention). */
    private KrpcResponse getPeersResponse(GetPeers query, InetSocketAddress from) {
        List<PeerAddress> peers = livePeers(query.infoHash());
        Map<BString, BValue> values = new HashMap<>();
        values.put(BString.of(ID), idValue());
        values.put(BString.of(TOKEN), issueToken(from.getAddress()));
        if (peers.isEmpty()) {
            NodeId infoHashAsTarget = NodeId.of(query.infoHash().bytes());
            List<NodeInfo> closest = routingTable.closestNodes(infoHashAsTarget, RoutingTable.BUCKET_SIZE);
            values.put(BString.of(NODES), CompactNodes.encode(closest));
        } else {
            values.put(BString.of(VALUES), CompactPeers.encode(peers));
        }
        return new KrpcResponse(query.transactionId(), new BDictionary(values));
    }

    /** A bad/missing token (didn't follow a get_peers to us, or one issued more than
     * SECRET_ROTATION_INTERVAL*2 ago) is rejected with BEP 5's own "bad token" error code
     * rather than silently ignored - lets a well-behaved remote client understand why and
     * retry with a fresh get_peers, rather than wondering why announcing never seems to
     * take effect. */
    private KrpcMessage announcePeerResponse(AnnouncePeer query, InetSocketAddress from) {
        if (!isValidToken(from.getAddress(), query.token())) {
            return new KrpcError(query.transactionId(), ERROR_BAD_TOKEN, "Bad token");
        }
        int announcedPort = query.impliedPort() ? from.getPort() : query.port();
        recordAnnounce(query.infoHash(), new PeerAddress(from.getAddress(), announcedPort));
        return idOnlyResponse(query.transactionId());
    }

    /** Anyone can announce for any info hash once they've done a get_peers to us, so the store
     * is bounded both ways (see MAX_STORED_INFO_HASHES / MAX_PEERS_PER_INFO_HASH): a new info
     * hash past the cap is refused (after one throttled sweep for expired entries), and a new
     * peer past its hash's cap replaces that hash's least recently announced one. Every
     * per-hash map is only ever touched inside peerStore.compute*, so a plain LinkedHashMap
     * (insertion order = announce order) is safe. See design_docs/0092. */
    private void recordAnnounce(InfoHash infoHash, PeerAddress peer) {
        if (!peerStore.containsKey(infoHash) && peerStore.size() >= MAX_STORED_INFO_HASHES) {
            long now = System.currentTimeMillis();
            if (now - lastFullStorePruneMillis >= FULL_STORE_PRUNE_INTERVAL_MILLIS) {
                lastFullStorePruneMillis = now;
                pruneExpiredPeers();
            }
            if (peerStore.size() >= MAX_STORED_INFO_HASHES) {
                return;
            }
        }
        peerStore.compute(infoHash, (key, peers) -> {
            Map<PeerAddress, Instant> updated = peers != null ? peers : new LinkedHashMap<>();
            updated.remove(peer);
            if (updated.size() >= MAX_PEERS_PER_INFO_HASH) {
                updated.remove(updated.keySet().iterator().next());
            }
            updated.put(peer, Instant.now());
            return updated;
        });
    }

    /** Up to MAX_PEERS_PER_RESPONSE of the peers announced for infoHash within PEER_EXPIRY,
     * most recent first - also dropping any expired ones it passes over. */
    private List<PeerAddress> livePeers(InfoHash infoHash) {
        Instant cutoff = Instant.now().minus(PEER_EXPIRY);
        List<PeerAddress> live = new ArrayList<>();
        peerStore.computeIfPresent(infoHash, (key, peers) -> {
            peers.values().removeIf(announcedAt -> announcedAt.isBefore(cutoff));
            List<PeerAddress> newestFirst = new ArrayList<>(peers.keySet());
            Collections.reverse(newestFirst);
            live.addAll(newestFirst.subList(0, Math.min(MAX_PEERS_PER_RESPONSE, newestFirst.size())));
            return peers.isEmpty() ? null : peers;
        });
        return live;
    }

    /** Drops every announce older than PEER_EXPIRY, and every info hash left with none. Run on
     * each routing-table refresh tick (refreshRoutingTable()) so hashes nobody asks about again
     * don't stay forever. */
    void pruneExpiredPeers() {
        Instant cutoff = Instant.now().minus(PEER_EXPIRY);
        for (InfoHash infoHash : peerStore.keySet()) {
            peerStore.computeIfPresent(infoHash, (key, peers) -> {
                peers.values().removeIf(announcedAt -> announcedAt.isBefore(cutoff));
                return peers.isEmpty() ? null : peers;
            });
        }
    }

    /** Package-private, for tests. */
    int storedInfoHashCount() {
        return peerStore.size();
    }

    private BString issueToken(InetAddress requesterAddress) {
        rotateSecretIfDue();
        return computeToken(currentSecret, requesterAddress);
    }

    /** Accepted against either the current or the previous secret, not just the current
     * one - otherwise a token issued just before a rotation would stop validating moments
     * later, well within the time a well-behaved client needs to look up peers and follow
     * up with an announce. */
    private boolean isValidToken(InetAddress requesterAddress, BString token) {
        rotateSecretIfDue();
        return token.equals(computeToken(currentSecret, requesterAddress))
                || token.equals(computeToken(previousSecret, requesterAddress));
    }

    private void rotateSecretIfDue() {
        if (Duration.between(secretRotatedAt, Instant.now()).compareTo(SECRET_ROTATION_INTERVAL) >= 0) {
            previousSecret = currentSecret;
            currentSecret = randomSecret();
            secretRotatedAt = Instant.now();
        }
    }

    private byte[] randomSecret() {
        byte[] secret = new byte[NodeId.LENGTH_BYTES];
        random.nextBytes(secret);
        return secret;
    }

    /** BEP 5's own recommended token scheme: a hash of a secret (rotated periodically) and
     * the requester's IP - proves a later announce_peer's token came from a get_peers we
     * actually answered for that same address, with no server-side per-token state to
     * store or expire. */
    private static BString computeToken(byte[] secret, InetAddress requesterAddress) {
        return BString.of(Hashing.sha1(secret, requesterAddress.getAddress()));
    }

    private BValue idValue() {
        return BString.of(ourId.bytes());
    }

    private void handleResponse(KrpcResponse response, InetSocketAddress from) {
        extractId(response.returnValues()).ifPresent(id -> seen(id, from));
        complete(response.transactionId(), response);
    }

    /** BEP 5 error replies carry no sender id, so there's nothing to feed the routing
     * table here - only the transaction match matters. */
    private void handleError(KrpcError error, InetSocketAddress from) {
        complete(error.transactionId(), error);
    }

    private void complete(BString transactionId, KrpcMessage message) {
        CompletableFuture<KrpcMessage> future = pendingQueries.get(transactionId);
        if (future != null) {
            future.complete(message);
        }
        // else: a reply for a transaction we're no longer waiting on (already timed out,
        // a duplicate, or unsolicited) - nothing to do.
    }

    private static Optional<NodeId> extractId(BDictionary returnValues) {
        if (!(returnValues.get(ID) instanceof BString id)) {
            return Optional.empty();
        }
        try {
            return Optional.of(NodeId.of(id.bytes()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Records that we've directly heard from id at from. When its bucket is already full,
     * routingTable.insert() hands back that bucket's least-recently-seen contact instead of
     * adding candidate - this is BEP 5's own "ping the oldest contact before evicting it"
     * replacement policy (design_docs/0028's own 2026-08-30 addendum turned it on; the
     * pieces - ping(), RoutingTable#evict - had existed since the routing table itself was
     * first built, just never wired together). The ping runs on its own virtual thread,
     * never inline here - seen() is only ever called from the single receive-loop thread
     * (via handleQuery/handleResponse), which must keep processing other packets rather
     * than block for up to REPLACEMENT_PING_TIMEOUT on every full-bucket insert. */
    private void seen(NodeId id, InetSocketAddress from) {
        NodeInfo candidate = new NodeInfo(id, from.getAddress(), from.getPort());
        routingTable.insert(candidate).ifPresent(stale -> replaceIfUnreachable(stale, candidate));
    }

    private void replaceIfUnreachable(NodeInfo stale, NodeInfo candidate) {
        if (!pendingReplacements.add(stale.id())) {
            // Already being checked - this candidate just isn't added, same as if the stale
            // contact had answered. See design_docs/0092.
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                ping(new InetSocketAddress(stale.address(), stale.port()), REPLACEMENT_PING_TIMEOUT);
                // Still alive - refresh it (moves it to most-recently-seen); candidate is
                // simply not added this round, matching BEP 5.
                routingTable.insert(stale);
            } catch (DhtException e) {
                // Unreachable - make room for candidate instead.
                routingTable.evict(stale.id());
                routingTable.insert(candidate);
            } finally {
                pendingReplacements.remove(stale.id());
            }
        });
    }

    @Override
    public void close() {
        closed = true;
        socket.close();
        try {
            receiveLoopThread.join(Duration.ofSeconds(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (CompletableFuture<KrpcMessage> future : pendingQueries.values()) {
            future.cancel(false);
        }
        pendingQueries.clear();
    }
}
