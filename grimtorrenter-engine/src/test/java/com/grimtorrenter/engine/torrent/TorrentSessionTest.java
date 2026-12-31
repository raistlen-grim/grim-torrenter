package com.grimtorrenter.engine.torrent;

import com.grimtorrenter.engine.bencode.BDictionary;
import com.grimtorrenter.engine.bencode.BInteger;
import com.grimtorrenter.engine.bencode.BString;
import com.grimtorrenter.engine.bencode.BValue;
import com.grimtorrenter.engine.bencode.BencodeDecoder;
import com.grimtorrenter.engine.bencode.BencodeEncoder;
import com.grimtorrenter.engine.dht.DhtNode;
import com.grimtorrenter.engine.dht.NodeId;
import com.grimtorrenter.engine.dht.NodeInfo;
import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.metainfo.MultiFileTorrent;
import com.grimtorrenter.engine.metainfo.PieceHashes;
import com.grimtorrenter.engine.metainfo.SingleFileTorrent;
import com.grimtorrenter.engine.metainfo.TorrentFile;
import com.grimtorrenter.engine.metainfo.TorrentMetadata;
import com.grimtorrenter.engine.mse.EncryptionMode;
import com.grimtorrenter.engine.peer.PeerSource;
import com.grimtorrenter.engine.peer.PeerTransportType;
import com.grimtorrenter.engine.peerwire.Bitfield;
import com.grimtorrenter.engine.peerwire.Extended;
import com.grimtorrenter.engine.peerwire.Handshake;
import com.grimtorrenter.engine.peerwire.Have;
import com.grimtorrenter.engine.peerwire.Interested;
import com.grimtorrenter.engine.peerwire.PeerMessage;
import com.grimtorrenter.engine.peerwire.PeerWireCodec;
import com.grimtorrenter.engine.peerwire.Piece;
import com.grimtorrenter.engine.peerwire.Port;
import com.grimtorrenter.engine.peerwire.Request;
import com.grimtorrenter.engine.peerwire.Unchoke;
import com.grimtorrenter.engine.pex.PexCodec;
import com.grimtorrenter.engine.pex.PexMessage;
import com.grimtorrenter.engine.piece.FilePriorities;
import com.grimtorrenter.engine.piece.FilePriority;
import com.grimtorrenter.engine.piece.PieceState;
import com.grimtorrenter.engine.ratelimit.RateLimiters;
import com.grimtorrenter.engine.settings.InMemorySettingsStore;
import com.grimtorrenter.engine.settings.Settings;
import com.grimtorrenter.engine.storage.FileHandlePool;
import com.grimtorrenter.engine.tracker.NoOpTrackerClient;
import com.grimtorrenter.engine.tracker.PeerAddress;
import com.grimtorrenter.engine.tracker.PeerId;
import com.grimtorrenter.engine.tracker.TrackerClient;
import com.grimtorrenter.engine.tracker.TrackerEvent;
import com.grimtorrenter.engine.tracker.TrackerRequest;
import com.grimtorrenter.engine.tracker.TrackerResponse;
import com.grimtorrenter.engine.tracker.TrackerStatus;
import com.grimtorrenter.engine.utp.UtpSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TorrentSessionTest {

    private static final Duration DHT_TEST_TIMEOUT = Duration.ofSeconds(2);

    private ServerSocket serverSocket;
    private final List<DhtNode> dhtNodes = new ArrayList<>();

    @AfterEach
    void tearDown() throws IOException {
        if (serverSocket != null && !serverSocket.isClosed()) {
            serverSocket.close();
        }
        dhtNodes.forEach(DhtNode::close);
    }

    /** Ephemeral (port 0) loopback DHT nodes, same setup as PeerLookupTest - the DHT
     * backstop is exercised end-to-end over real local UDP sockets, not faked. */
    private DhtNode createDhtNode(int idSeed) {
        DhtNode node = new DhtNode(NodeId.of(fill(20, idSeed)), 0);
        dhtNodes.add(node);
        return node;
    }

    private static NodeInfo contactOf(DhtNode node) {
        return new NodeInfo(node.ourId(), InetAddress.getLoopbackAddress(), node.port());
    }

    private static byte[] fill(int length, int seed) {
        byte[] b = new byte[length];
        for (int i = 0; i < length; i++) {
            b[i] = (byte) (seed + i);
        }
        return b;
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PeerId fakeRemotePeerId() {
        return PeerId.of(fill(20, 100));
    }

    /** The session's own id - must differ from every fake peer's, since a session drops a
     * connection whose remote peer id is its own (design_docs/0017's 2026-10-05 revision). */
    private static PeerId fakeLocalPeerId() {
        return PeerId.of(fill(20, 60));
    }

    /** Reads and discards messages until one of the requested type arrives - the client
     * legitimately interleaves other protocol messages (Interested, KeepAlive, ...). */
    private static <T extends PeerMessage> T readUntil(InputStream in, Class<T> type) throws IOException {
        while (true) {
            PeerMessage message = PeerWireCodec.readMessage(in);
            if (type.isInstance(message)) {
                return type.cast(message);
            }
        }
    }

    private static TorrentMetadata singlePieceMetadata(byte[] content) {
        return new SingleFileTorrent("file.bin", content.length, content.length,
                new PieceHashes(sha1(content)), InfoHash.of(fill(20, 9)), null, List.of());
    }

    /** BEP 27 - same shape as singlePieceMetadata but with isPrivate true, for tests proving
     * DHT/PEX are never touched for a private torrent. Distinct info hash from
     * singlePieceMetadata's so a private-torrent test's DhtNode fixtures never collide with a
     * non-private test's, even though each test method already uses its own isolated DhtNode
     * set. */
    private static TorrentMetadata privateSinglePieceMetadata(byte[] content) {
        return new SingleFileTorrent("file.bin", content.length, content.length,
                new PieceHashes(sha1(content)), InfoHash.of(fill(20, 77)), null, List.of(), true);
    }

    private static TorrentMetadata twoPieceMetadata(byte[] piece0, byte[] piece1) {
        byte[] hashes = new byte[40];
        System.arraycopy(sha1(piece0), 0, hashes, 0, 20);
        System.arraycopy(sha1(piece1), 0, hashes, 20, 20);
        return new SingleFileTorrent("file.bin", piece0.length + piece1.length, piece0.length,
                new PieceHashes(hashes), InfoHash.of(fill(20, 9)), null, List.of());
    }

    /** Two 10-byte files laid out contiguously (20 bytes total) under 8-byte pieces, so the
     * middle piece [8,16) straddles the boundary: 2 bytes belong to file A ([8,10)) and 6
     * bytes belong to file B ([10,16)) - the exact case files() exists to handle correctly.
     * See design_docs/0031. */
    private static TorrentMetadata straddlingBoundaryMultiFileMetadata(byte[] content) {
        byte[] piece0 = Arrays.copyOfRange(content, 0, 8);
        byte[] piece1 = Arrays.copyOfRange(content, 8, 16);
        byte[] piece2 = Arrays.copyOfRange(content, 16, 20);
        byte[] hashes = new byte[60];
        System.arraycopy(sha1(piece0), 0, hashes, 0, 20);
        System.arraycopy(sha1(piece1), 0, hashes, 20, 20);
        System.arraycopy(sha1(piece2), 0, hashes, 40, 20);
        List<TorrentFile> files = List.of(
                new TorrentFile(List.of("a.bin"), 10),
                new TorrentFile(List.of("b.bin"), 10));
        return new MultiFileTorrent("multi", files, 8, new PieceHashes(hashes),
                InfoHash.of(fill(20, 9)), null, List.of());
    }

    private static final class FakeTrackerClient implements TrackerClient {
        final List<TrackerRequest> requests = new CopyOnWriteArrayList<>();
        volatile List<PeerAddress> peersToReturn = List.of();
        volatile RuntimeException failure;
        /** Empty unless a test needs to prove TorrentSession.trackers() actually delegates
         * to the wrapped TrackerClient - see trackersDelegatesToTheWrappedTrackerClient. */
        volatile List<TrackerStatus> statusesToReturn = List.of();
        /** checkForCompletion() sends this announce AFTER releasing the lock that triggers
         * the SEEDING state-changed event (see design_docs/0017) - waiting on the state
         * transition alone doesn't guarantee this has happened yet, so tests that need to
         * know the COMPLETED announce was actually sent should await this instead. */
        final CountDownLatch completedAnnounceLatch = new CountDownLatch(1);

        @Override
        public List<TrackerStatus> statuses() {
            return statusesToReturn;
        }

        @Override
        public TrackerResponse announce(TrackerRequest request) {
            requests.add(request);
            if (request.event() == TrackerEvent.COMPLETED) {
                completedAnnounceLatch.countDown();
            }
            if (failure != null) {
                throw failure;
            }
            return new TrackerResponse(3600, null, 0, 0, peersToReturn, null, null);
        }
    }

    private static final class RecordingListener implements TorrentSessionListener {
        final List<TorrentState> stateChanges = new CopyOnWriteArrayList<>();
        final CountDownLatch seedingLatch = new CountDownLatch(1);
        final CountDownLatch pieceCompletedLatch = new CountDownLatch(1);
        /** What a listener could tell about the completion at the moment it was told. */
        final List<Boolean> hadCompletedBeforeWhenSeeding = new CopyOnWriteArrayList<>();
        final List<Long> completedAtWhenSeeding = new CopyOnWriteArrayList<>();

        @Override
        public void onStateChanged(TorrentSession session, TorrentState oldState, TorrentState newState) {
            stateChanges.add(newState);
            if (newState == TorrentState.SEEDING) {
                hadCompletedBeforeWhenSeeding.add(session.hadCompletedBefore());
                completedAtWhenSeeding.add(session.completedAtEpochMillis());
                seedingLatch.countDown();
            }
        }

        @Override
        public void onPieceCompleted(TorrentSession session, int pieceIndex) {
            pieceCompletedLatch.countDown();
        }
    }

    @Test
    void startAnnouncesStartedEventAndTransitionsToDownloading(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null);
        session.start();
        try {
            assertEquals(1, tracker.requests.size());
            assertEquals(TrackerEvent.STARTED, tracker.requests.get(0).event());
            assertEquals(TorrentState.DOWNLOADING, session.state());
        } finally {
            session.stop();
        }
    }

    @Test
    void startTransitionsToErrorWhenTrackerFails(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null);
        session.start();

        assertEquals(TorrentState.ERROR, session.state());
        assertNotNull(session.lastError());
    }

    /** Same as startTransitionsToErrorWhenTrackerFails but with a DhtNode present - since
     * this DHT node has no known contacts at all (an empty routing table, matching
     * PeerLookupTest's lookupWithNoKnownContactsReturnsEmptyList), the backstop lookup
     * itself completes but finds nobody, which is still not "DHT unavailable" - confirms
     * ERROR is reserved for when no peer-discovery path exists at all, not merely "found no
     * peers this attempt." See design_docs/0036. */
    @Test
    void startTransitionsToErrorWhenTrackerFailsAndDhtFindsNoPeers(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        RecordingListener listener = new RecordingListener();
        DhtNode sessionDht = createDhtNode(1);

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, sessionDht);
        try {
            session.start();

            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertEquals(0, session.peers().size());
        } finally {
            session.stop();
        }
    }

    /** The DHT backstop itself: every tracker fails on start(), but a peer for this
     * infoHash is discoverable via DHT (announced to a node this session's DhtNode knows
     * about) - drives a real download through it, over real local UDP sockets for the DHT
     * exchange (same style as PeerLookupTest) plus the file's existing fake-peer/ServerSocket
     * fixture for the actual peer-wire connection. See design_docs/0036. */
    @Test
    void fallsBackToDhtWhenAllTrackersFailOnStart(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        AtomicReference<Request> receivedRequest = new AtomicReference<>();
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (!infoHash.equals(theirHandshake.infoHash())) {
                    throw new AssertionError("info hash mismatch");
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                receivedRequest.set(readUntil(socket.getInputStream(), Request.class));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, content));
                readUntil(socket.getInputStream(), Have.class);
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));

        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));
        // findPeers's own side effect (see PeerLookupTest's findPeersAlsoAnnouncesUsToTheRespondingNodes)
        // announces peerAnnouncer to dhtResponder as a peer on fakePeerAddress.port() -
        // exactly the get_peers+announce_peer sequence a real peer would perform, but
        // through DhtNode's public API rather than its package-private getPeers/announcePeer.
        peerAnnouncer.findPeers(infoHash, fakePeerAddress.port(), false, DHT_TEST_TIMEOUT);

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, PeerId.of(fill(20, 50)), 6881, listener, sessionDht);
        try {
            session.start();

            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertTrue(session.isDhtBackstopActive());
            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
            assertEquals(new Request(0, 0, content.length), receivedRequest.get());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);

        assertArrayEquals(content, Files.readAllBytes(tempDir.resolve("file.bin")));
    }

    /** BEP 27 counterpart to fallsBackToDhtWhenAllTrackersFailOnStart directly above - same
     * setup (a peer genuinely is discoverable via DHT for this info hash), but the torrent is
     * private, so dhtEligible() must exclude it even though dhtNode is configured and healthy.
     * Proves the private torrent goes straight to ERROR instead of silently getting a DHT
     * peer-discovery leak the moment its tracker fails - the exact live gap design_docs/0036's
     * 2026-09-06 revision closed (BEP 27 was never parsed or respected anywhere before it). */
    @Test
    void privateTorrentNeverFallsBackToDhtWhenTrackerFails(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = privateSinglePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.findPeers(infoHash, 6882, false, DHT_TEST_TIMEOUT);

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), sessionDht);
        try {
            session.start();

            assertEquals(TorrentState.ERROR, session.state());
            assertFalse(session.isDhtBackstopActive());
        } finally {
            session.stop();
        }
    }

    /** reannounce() and discoverPeersViaDht() are both package-private specifically so this
     * can trigger cycles directly instead of waiting out real scheduled intervals. Starts
     * normally (tracker succeeds, zero peers), fails the tracker and drives one reannounce -
     * isDhtBackstopActive() should reflect the failure immediately, purely as a tracker-health
     * signal now (design_docs/0036's own 2026-09-06 revision decoupled it from whether a DHT
     * lookup actually runs). A separate, directly-triggered discoverPeersViaDht() cycle is
     * what actually connects the DHT-discovered peer - proving DHT peer discovery no longer
     * depends on reannounce() at all. Then simulates the tracker recovering on the next
     * reannounce and confirms the flag reverts to false - proving it tracks current reality,
     * not "ever failed this session." See design_docs/0036/0039. */
    @Test
    void fallsBackToDhtWhenReannounceFails(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 50));

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, remoteId));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));

        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));
        // findPeers's own side effect (see PeerLookupTest's findPeersAlsoAnnouncesUsToTheRespondingNodes)
        // announces peerAnnouncer to dhtResponder as a peer on fakePeerAddress.port() -
        // exactly the get_peers+announce_peer sequence a real peer would perform, but
        // through DhtNode's public API rather than its package-private getPeers/announcePeer.
        peerAnnouncer.findPeers(infoHash, fakePeerAddress.port(), false, DHT_TEST_TIMEOUT);

        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), sessionDht);
        try {
            session.start();
            assertEquals(TorrentState.DOWNLOADING, session.state());

            tracker.failure = new RuntimeException("tracker down");
            session.reannounce();
            assertTrue(session.isDhtBackstopActive());

            session.discoverPeersViaDht();
            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(1, peers.size());
            assertEquals(fakePeerAddress, peers.get(0).address());

            tracker.failure = null;
            session.reannounce();
            assertFalse(session.isDhtBackstopActive());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** The actual new capability design_docs/0036's 2026-09-06 revision adds: DHT peer
     * discovery concurrent with a perfectly healthy tracker, not just a last-resort backstop
     * once the tracker has failed. The tracker here never fails and never even offers this
     * peer itself (FakeTrackerClient's default empty peersToReturn) - the only way this
     * session ever learns about it is discoverPeersViaDht(), triggered directly the same way
     * fallsBackToDhtWhenReannounceFails triggers it, but without ever touching tracker.failure
     * at all. isDhtBackstopActive() staying false throughout is the proof this isn't the
     * degraded/backstop path - a genuinely healthy tracker session got a DHT-sourced peer. */
    @Test
    void discoverPeersViaDhtSupplementsAHealthyTracker(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 50));

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, remoteId));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.findPeers(infoHash, fakePeerAddress.port(), false, DHT_TEST_TIMEOUT);

        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), sessionDht);
        try {
            session.start();
            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertFalse(session.isDhtBackstopActive());
            assertTrue(session.peers().isEmpty());

            session.discoverPeersViaDht();
            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(1, peers.size());
            assertEquals(fakePeerAddress, peers.get(0).address());
            assertFalse(session.isDhtBackstopActive());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    @Test
    void downloadsSinglePieceFromFakePeerAndReachesSeeding(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        AtomicReference<Request> receivedRequest = new AtomicReference<>();
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (!infoHash.equals(theirHandshake.infoHash())) {
                    throw new AssertionError("info hash mismatch");
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());

                // The client legitimately sends other messages first (e.g. Interested, in
                // response to our Bitfield) before ever sending a Request - read past those
                // rather than assuming the very next message is the one we're waiting for.
                receivedRequest.set(readUntil(socket.getInputStream(), Request.class));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, content));

                readUntil(socket.getInputStream(), Have.class);
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, PeerId.of(fill(20, 50)), 6881, listener, null);
        try {
            session.start();

            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));
            assertTrue(listener.pieceCompletedLatch.await(1, TimeUnit.SECONDS));
            assertTrue(tracker.completedAnnounceLatch.await(5, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
            assertEquals(1.0, session.progress());
            assertEquals(new Request(0, 0, content.length), receivedRequest.get());
            assertTrue(tracker.requests.stream().anyMatch(r -> r.event() == TrackerEvent.COMPLETED));
            // Announce byte counts are per STARTED event: nothing at start, the piece by
            // completion. See design_docs/0091.
            TrackerRequest started = tracker.requests.get(0);
            assertEquals(TrackerEvent.STARTED, started.event());
            assertEquals(0, started.downloaded());
            assertEquals(0, started.uploaded());
            TrackerRequest completed = tracker.requests.stream()
                    .filter(r -> r.event() == TrackerEvent.COMPLETED).findFirst().orElseThrow();
            assertEquals(content.length, completed.downloaded());
            // A genuinely just-downloaded torrent (never restored) must never be flagged as
            // "already complete before we started" - that flag is what TorrentEventListener
            // (grimtorrenter-app) uses to tell a real completion apart from a restore/resume
            // rediscovering old data, and this is the one case that must still count as real.
            assertFalse(session.wasCompleteOnRestore());
            // What the listener could see when it was told, which is when it decides whether to
            // record COMPLETED. The time is already stamped by then, so "time == 0" can never
            // mean "first completion" there; hadCompletedBefore() is what does.
            assertEquals(List.of(false), listener.hadCompletedBeforeWhenSeeding);
            assertTrue(listener.completedAtWhenSeeding.get(0) > 0);
        } finally {
            session.stop();
        }
        fakePeer.join(2000);

        assertArrayEquals(content, Files.readAllBytes(tempDir.resolve("file.bin")));
    }

    /** End-to-end proof the download RateLimiter is actually wired into a real transfer,
     * not just unit-tested in isolation (see RateLimiterTest for that) - a 1000-byte piece
     * capped at 500 bytes/sec must take measurably longer than an unthrottled loopback
     * transfer would (low single-digit ms), not just eventually complete. A generous lower
     * bound (not a tight upper one) avoids flakiness while still clearly proving real
     * throttling happened. See design_docs/0042. */
    @Test
    void downloadRateLimitActuallyThrottlesARealTransfer(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(1000, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (!infoHash.equals(theirHandshake.infoHash())) {
                    throw new AssertionError("info hash mismatch");
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                readUntil(socket.getInputStream(), Request.class);
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, content));
                readUntil(socket.getInputStream(), Have.class);
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        InMemorySettingsStore settingsStore = new InMemorySettingsStore(new Settings(true, true, 0, 500));
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir, PeerId.of(fill(20, 50)),
                6881, listener, null, RateLimiters.from(settingsStore));
        long start = System.nanoTime();
        try {
            session.start();
            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertTrue(elapsedMs >= 1500,
                    "expected the 1000-byte piece to be throttled to roughly 2s at 500 bytes/sec, took " + elapsedMs + "ms");
        } finally {
            session.stop();
        }
        fakePeer.join(2000);

        assertArrayEquals(content, Files.readAllBytes(tempDir.resolve("file.bin")));
    }

    /**
     * The same fake peer both gives us the piece AND then asks for it back - narratively a
     * bit odd for a real swarm, but it's the simplest way to exercise the actual code path
     * being tested (do we unchoke an interested peer and correctly serve a requested block)
     * without building a separate two-peer test harness.
     */
    @Test
    void unchokesInterestedPeerAndServesRequestedBlockOnceWeHaveIt(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        AtomicReference<Piece> receivedPiece = new AtomicReference<>();
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());

                readUntil(socket.getInputStream(), Request.class);
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, content));
                readUntil(socket.getInputStream(), Have.class);

                // Now ask for it back - exercises the serving path.
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Interested());
                readUntil(socket.getInputStream(), Unchoke.class);
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Request(0, 0, content.length));
                receivedPiece.set(readUntil(socket.getInputStream(), Piece.class));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, PeerId.of(fill(20, 50)), 6881, listener, null);
        try {
            session.start();
            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));

            fakePeer.join(5000);
            assertEquals(new Piece(0, 0, content), receivedPiece.get());
        } finally {
            session.stop();
        }
    }

    /** A trackerless session (NoOpTrackerClient - see design_docs/0028) starts with zero
     * known peers; addKnownPeers is how a DHT-discovered peer list reaches it. */
    @Test
    void addKnownPeersSeedsAdditionalPeersAndAttemptsConnection(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        CountDownLatch handshakeReceived = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (infoHash.equals(theirHandshake.infoHash())) {
                    handshakeReceived.countDown();
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        TorrentSession session = TorrentSession.create(metadata, new NoOpTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            session.addKnownPeers(List.of(fakePeerAddress), PeerSource.UNKNOWN);

            assertTrue(handshakeReceived.await(5, TimeUnit.SECONDS));
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** The connection-refill fix (design_docs/0017's own 2026-09-06 revision,
     * design_docs/0036's matching addendum): a failed address must not be dialled again while
     * its backoff is running, even though the tracker keeps re-offering it on every reannounce
     * - proof failedAddresses actually excludes it from fillConnections()'s candidate selection,
     * not just from the one fillConnections() call immediately following its own failure. (The
     * retry once the backoff is over is covered by FailedAddressesTest - the first backoff is
     * minutes long.) badServer accepts the TCP connection (so a real attempt genuinely happens,
     * counted precisely) but closes immediately without completing the peer-wire handshake,
     * failing attemptConnect() the same way an unresponsive real peer would. */
    @Test
    void failedAddressIsNotRetriedDuringItsBackoffEvenWhenTheTrackerKeepsOfferingIt(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));

        ServerSocket badServer = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        PeerAddress badAddress = new PeerAddress(InetAddress.getLoopbackAddress(), badServer.getLocalPort());
        AtomicInteger attemptCount = new AtomicInteger();
        Thread badPeer = new Thread(() -> {
            try {
                while (true) {
                    Socket socket = badServer.accept();
                    attemptCount.incrementAndGet();
                    socket.close();
                }
            } catch (IOException ignored) {
                // badServer.close() in the test's finally unblocks accept() - expected exit.
            }
        });
        badPeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(badAddress);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();

            long deadline = System.currentTimeMillis() + 5000;
            while (attemptCount.get() < 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, attemptCount.get());

            // The tracker still offers the same (now-failed) address on this reannounce -
            // fillConnections() must exclude it via failedAddresses regardless.
            session.reannounce();
            Thread.sleep(200);
            assertEquals(1, attemptCount.get());
        } finally {
            session.stop();
            badServer.close();
        }
        badPeer.join(2000);
    }

    /** Regression test for two real production bugs (both 2026-09-06, both traced to
     * fillConnections()'s own reactive refill-on-failure): an `OutOfMemoryError` (fixed with
     * connectionSlots, a Semaphore bounding *total* concurrent attempts) and, once that alone
     * was deployed, a second bug where the *same* address got attempted over a dozen times
     * within milliseconds instead of spreading across the known pool (fixed with
     * inFlightAddresses, claimed atomically at candidate-selection time - see both fields'
     * own Javadoc). Each fake server loops accepting connections and counts them by port,
     * closing each one immediately without completing the handshake (failing attemptConnect())
     * - proves both properties in one pass: peak concurrent attempts never exceeds the
     * session's attempt bound (64 since design_docs/0017's 2026-10-06 revision), and every one
     * of the 60 candidates is attempted *exactly once*, never zero (every candidate eventually
     * reached) and never more than once (no duplicate/wasted attempts at an address already
     * claimed or already failed and still backing off). See
     * design_docs/0017's own 2026-09-06 revision. */
    @Test
    void neverDuplicatesOrExceedsMaxConnectionsEvenUnderABurstOfFailures(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));

        int candidateCount = 60;
        List<PeerAddress> candidates = new ArrayList<>();
        List<ServerSocket> badServers = new ArrayList<>();
        List<Thread> badPeers = new ArrayList<>();
        AtomicInteger currentlyOpen = new AtomicInteger();
        AtomicInteger peakOpen = new AtomicInteger();
        Map<Integer, AtomicInteger> attemptsByPort = new ConcurrentHashMap<>();

        for (int i = 0; i < candidateCount; i++) {
            ServerSocket badServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            badServers.add(badServer);
            int port = badServer.getLocalPort();
            candidates.add(new PeerAddress(InetAddress.getLoopbackAddress(), port));
            attemptsByPort.put(port, new AtomicInteger());
            Thread badPeer = new Thread(() -> {
                try {
                    while (true) {
                        Socket socket = badServer.accept();
                        attemptsByPort.get(port).incrementAndGet();
                        int open = currentlyOpen.incrementAndGet();
                        peakOpen.updateAndGet(peak -> Math.max(peak, open));
                        // Closes immediately, without completing the peer-wire handshake -
                        // attemptConnect() fails reading it. Deliberately not held open (unlike
                        // this file's other single-address tests) - a duplicate attempt racing
                        // in in this test needs to resolve fast enough that both attempts land
                        // within the same fillConnections() cascade, not be delayed past it.
                        socket.close();
                        currentlyOpen.decrementAndGet();
                    }
                } catch (IOException ignored) {
                    // badServer.close() in the test's finally unblocks accept() - expected exit.
                }
            });
            badPeers.add(badPeer);
            badPeer.start();
        }

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = candidates;
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            // Enough time for every candidate to be attempted and fail, across as many
            // fillConnections() refill cascades as it takes.
            Thread.sleep(4000);

            assertTrue(peakOpen.get() <= 64,
                    "peak concurrent attempts was " + peakOpen.get() + ", expected <= MAX_PENDING_OUTBOUND (64)");
            for (Map.Entry<Integer, AtomicInteger> entry : attemptsByPort.entrySet()) {
                assertEquals(1, entry.getValue().get(),
                        "port " + entry.getKey() + " was attempted " + entry.getValue().get() + " time(s), expected exactly 1");
            }
        } finally {
            session.stop();
            for (ServerSocket badServer : badServers) {
                badServer.close();
            }
        }
        for (Thread badPeer : badPeers) {
            badPeer.join(2000);
        }
    }

    /** Genuinely trackerless (NoOpTrackerClient) - enterDownloading()'s discoverPeersViaDht()
     * task, scheduled with a zero initial delay, fires essentially immediately after start()
     * returns, replacing the old startViaDht()/TorrentEngine.seedFromDhtIfTrackerless()
     * mechanisms (both removed - see design_docs/0036's own 2026-09-06 revision). Same
     * DHT-over-real-loopback-UDP setup as fallsBackToDhtWhenAllTrackersFailOnStart, but for
     * the genuinely-trackerless path rather than the tracker-degraded backstop path -
     * isDhtBackstopActive() should stay false throughout, since a trackerless torrent's
     * NoOpTrackerClient never fails. */
    @Test
    void discoverPeersViaDhtFindsPeersImmediatelyForATrackerlessTorrent(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        CountDownLatch handshakeReceived = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (infoHash.equals(theirHandshake.infoHash())) {
                    handshakeReceived.countDown();
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.findPeers(infoHash, fakePeerAddress.port(), false, DHT_TEST_TIMEOUT);

        TorrentSession session = TorrentSession.create(metadata, new NoOpTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), sessionDht);
        try {
            session.start();

            assertTrue(handshakeReceived.await(5, TimeUnit.SECONDS));
            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertFalse(session.isDhtBackstopActive());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** Proves discoverPeersViaDht()'s periodic re-query genuinely works on its own schedule,
     * not just the immediate first tick - that first tick runs before the peer is announced
     * to DHT at all, so it finds nothing; the peer only becomes discoverable afterwards, and
     * is picked up on a later scheduled cycle without the task ever being triggered directly
     * (unlike fallsBackToDhtWhenReannounceFails, which does trigger one cycle manually) - a
     * short dhtReannounceIntervalSeconds keeps the test itself fast. This also demonstrates
     * the mechanism is now independent of reannounce()/the tracker entirely - a genuinely
     * trackerless torrent's NoOpTrackerClient plays no role in finding this peer at all. See
     * design_docs/0036's own 2026-09-06 revision. */
    @Test
    void discoverPeersViaDhtPicksUpANewlyAnnouncedPeerOnALaterCycle(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        DhtNode sessionDht = createDhtNode(1);
        DhtNode dhtResponder = createDhtNode(2);
        DhtNode peerAnnouncer = createDhtNode(3);
        sessionDht.routingTable().insert(contactOf(dhtResponder));
        peerAnnouncer.routingTable().insert(contactOf(dhtResponder));

        TorrentSession session = TorrentSession.create(metadata, new NoOpTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), sessionDht,
                RateLimiters.unlimited(), FileHandlePool.unbounded(), new Semaphore(Integer.MAX_VALUE),
                () -> EncryptionMode.DISABLED, SeedingLimitOverride.INHERIT, Instant.now(), () -> 1L);
        try {
            session.start();
            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertTrue(session.peers().isEmpty());

            // Only now does the peer become discoverable via DHT - start()'s own lookup
            // already ran and found nothing, so it must come from a later scheduled cycle.
            peerAnnouncer.findPeers(infoHash, fakePeerAddress.port(), false, DHT_TEST_TIMEOUT);

            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(1, peers.size());
            assertEquals(fakePeerAddress, peers.get(0).address());
            assertFalse(session.isDhtBackstopActive());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** design_docs/0074's slice 4 - proves attemptConnect() (driven here via addKnownPeers(),
     * exactly like addKnownPeersSeedsAdditionalPeersAndAttemptsConnection above) actually tries
     * µTP first when Settings.utpEnabled is on and a real µTP-speaking peer answers, rather than
     * just compiling. Uses the widest create() overload directly since utpEnabled/
     * utpConnectTimeoutSeconds are its own two newest trailing params. */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void attemptConnectPrefersUtpWhenEnabledAndThePeerSpeaksIt(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 3));
        InfoHash infoHash = metadata.infoHash();

        DatagramSocket fakePeerSocket = new DatagramSocket();
        PeerAddress fakePeerAddress =
                new PeerAddress(InetAddress.getLoopbackAddress(), fakePeerSocket.getLocalPort());

        CountDownLatch handshakeReceived = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try {
                UtpSocket accepted = UtpSocket.accept(fakePeerSocket);
                Handshake theirHandshake = PeerWireCodec.readHandshake(accepted.getInputStream());
                if (infoHash.equals(theirHandshake.infoHash())) {
                    handshakeReceived.countDown();
                }
                PeerWireCodec.writeHandshake(accepted.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        TorrentSession session = TorrentSession.create(metadata, new NoOpTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null, RateLimiters.unlimited(),
                FileHandlePool.unbounded(), new Semaphore(Integer.MAX_VALUE), () -> EncryptionMode.DISABLED,
                SeedingLimitOverride.INHERIT, Instant.now(), () -> 300L, false, TorrentSession.PersistedLifetimeStats.NONE,
                TorrentLimitOverride.INHERIT, 30, true, () -> 2);
        try {
            session.start();
            session.addKnownPeers(List.of(fakePeerAddress), PeerSource.UNKNOWN);

            assertTrue(handshakeReceived.await(10, TimeUnit.SECONDS));
            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(PeerTransportType.UTP, peers.get(0).transportType());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** design_docs/0074's slice 4 - proves the µTP-first attempt actually falls back to TCP
     * (rather than just failing outright) when nothing answers µTP: fakePeerAddress's port has a
     * real TCP listener but nothing bound to it over UDP, and a short utpConnectTimeoutSeconds
     * (1) keeps the test fast. */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void attemptConnectFallsBackToTcpWhenUtpTimesOut(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 4));
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        CountDownLatch handshakeReceived = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                Handshake theirHandshake = PeerWireCodec.readHandshake(socket.getInputStream());
                if (infoHash.equals(theirHandshake.infoHash())) {
                    handshakeReceived.countDown();
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        TorrentSession session = TorrentSession.create(metadata, new NoOpTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null, RateLimiters.unlimited(),
                FileHandlePool.unbounded(), new Semaphore(Integer.MAX_VALUE), () -> EncryptionMode.DISABLED,
                SeedingLimitOverride.INHERIT, Instant.now(), () -> 300L, false, TorrentSession.PersistedLifetimeStats.NONE,
                TorrentLimitOverride.INHERIT, 30, true, () -> 1);
        try {
            session.start();
            session.addKnownPeers(List.of(fakePeerAddress), PeerSource.UNKNOWN);

            assertTrue(handshakeReceived.await(10, TimeUnit.SECONDS));
            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(PeerTransportType.TCP, peers.get(0).transportType());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** acceptIncomingConnection() is the inbound counterpart to addKnownPeers()'s outbound
     * connection above - here the "fake peer" is the one who dials in and speaks first
     * (matching a real inbound connection), and the test itself plays PeerServer's role of
     * accepting the socket and reading the initial handshake before handing both off to
     * the session. See design_docs/0038. */
    @Test
    void acceptIncomingConnectionAdoptsARemotelyInitiatedConnection(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 50));

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int ourPort = serverSocket.getLocalPort();

        AtomicReference<Port> receivedPort = new AtomicReference<>();
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), ourPort)) {
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, remoteId));
                PeerWireCodec.readHandshake(socket.getInputStream());
                receivedPort.set(readUntil(socket.getInputStream(), Port.class));
                Thread.sleep(300);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        Socket accepted = serverSocket.accept();
        Handshake remoteHandshake = PeerWireCodec.readHandshake(accepted.getInputStream());

        TorrentSession session = TorrentSession.create(metadata, new FakeTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            session.acceptIncomingConnection(accepted, accepted.getInputStream(), accepted.getOutputStream(), remoteHandshake);

            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
            assertEquals(1, peers.size());
            assertEquals(remoteId, peers.get(0).peerId());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
        assertEquals(new Port(6881), receivedPort.get());
    }

    /** acceptIncomingUtpConnection() is the µTP counterpart to acceptIncomingConnection() above
     * (design_docs/0074's slice 3) - same shape, a real UtpSocket pair standing in for what
     * UtpPeerAcceptor would hand over in production, having already completed its own uTP-level
     * handshake and read the remote's BT handshake before calling this. */
    @Test
    void acceptIncomingUtpConnectionAdoptsARemotelyInitiatedConnection(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 2));
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 51));

        DatagramSocket acceptorSocket = new DatagramSocket();
        DatagramSocket initiatorSocket = new DatagramSocket();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        UtpSocket initiator;
        UtpSocket accepted;
        try {
            Future<UtpSocket> acceptFuture = executor.submit(() -> UtpSocket.accept(acceptorSocket));
            initiator = UtpSocket.connect(initiatorSocket,
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), acceptorSocket.getLocalPort()));
            accepted = acceptFuture.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdown();
        }
        try {
            PeerWireCodec.writeHandshake(initiator.getOutputStream(), Handshake.of(infoHash, remoteId));
            Handshake remoteHandshake = PeerWireCodec.readHandshake(accepted.getInputStream());

            TorrentSession session = TorrentSession.create(metadata, new FakeTrackerClient(), tempDir,
                    fakeLocalPeerId(), 6881, new RecordingListener(), null);
            try {
                session.start();
                session.acceptIncomingUtpConnection(accepted, remoteHandshake);

                List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);
                assertEquals(1, peers.size());
                assertEquals(remoteId, peers.get(0).peerId());
            } finally {
                session.stop();
            }
        } finally {
            initiator.close();
            initiatorSocket.close();
            acceptorSocket.close();
        }
    }

    /** Extracts the id a peer's own extended handshake (extendedMessageId 0) advertised
     * for extensionName - i.e. the id we must use when sending that peer a message of
     * that extension (see PeerConnection.remoteExtensionId's own Javadoc on this half of
     * BEP 10's two-id negotiation). Used by the PEX tests below to correctly identify
     * TorrentSession's own advertised ut_pex id, exactly as a real peer would have to. */
    private static int extractAdvertisedExtensionId(Extended handshake, String extensionName) {
        BValue decoded = BencodeDecoder.decode(handshake.payload());
        if (!(decoded instanceof BDictionary dict) || !(dict.get("m") instanceof BDictionary m)
                || !(m.get(extensionName) instanceof BInteger id)) {
            throw new AssertionError("Extended handshake did not advertise " + extensionName);
        }
        return (int) id.value();
    }

    /** sendPexUpdates() gossips who we're connected to, not our whole known-candidates
     * pool - two fake peers connect (each advertising its own, deliberately different,
     * ut_pex id - proving the per-connection remoteExtensionId lookup, not a shared/wrong
     * one, drives what's sent), then one directly-triggered PEX cycle (see
     * sendPexUpdates()'s own package-private-for-testing note) should tell each about the
     * other, and only the other - never about itself. See design_docs/0040. */
    @Test
    void sendPexUpdatesTellsEachConnectedPeerAboutTheOther(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        ServerSocket serverA = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ServerSocket serverB = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress addressA = new PeerAddress(InetAddress.getLoopbackAddress(), serverA.getLocalPort());
        PeerAddress addressB = new PeerAddress(InetAddress.getLoopbackAddress(), serverB.getLocalPort());

        AtomicReference<PexMessage> receivedByA = new AtomicReference<>();
        AtomicReference<PexMessage> receivedByB = new AtomicReference<>();
        CountDownLatch bothReceived = new CountDownLatch(2);
        Thread fakePeerA = new Thread(() -> runFakePexPeer(serverA, infoHash, 5, receivedByA, bothReceived));
        Thread fakePeerB = new Thread(() -> runFakePexPeer(serverB, infoHash, 7, receivedByB, bothReceived));
        fakePeerA.start();
        fakePeerB.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(addressA, addressB);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            // Waits for each connection's own extended handshake to have actually been
            // received and processed (remoteExtensionId populated) - connectedPeerCount()
            // alone only proves our own connect()/handshake finished, not that the reverse,
            // independent direction (each fake peer's own proactively-sent extended
            // handshake) has landed yet. See hasReceivedExtendedHandshakeFrom's own note.
            long deadline = System.currentTimeMillis() + 5000;
            while ((!session.hasReceivedExtendedHandshakeFrom(addressA)
                    || !session.hasReceivedExtendedHandshakeFrom(addressB))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(session.hasReceivedExtendedHandshakeFrom(addressA));
            assertTrue(session.hasReceivedExtendedHandshakeFrom(addressB));

            session.sendPexUpdates();

            assertTrue(bothReceived.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(addressB), receivedByA.get().added());
            assertEquals(List.of(addressA), receivedByB.get().added());
        } finally {
            session.stop();
        }
        fakePeerA.join(2000);
        fakePeerB.join(2000);
        serverA.close();
        serverB.close();
    }

    private static void runFakePexPeer(ServerSocket serverSocket, InfoHash infoHash, int ourPexId,
                                        AtomicReference<PexMessage> received, CountDownLatch latch) {
        try (Socket socket = serverSocket.accept()) {
            PeerWireCodec.readHandshake(socket.getInputStream());
            PeerWireCodec.writeHandshake(
                    socket.getOutputStream(), Handshake.withExtensionProtocol(infoHash, fakeRemotePeerId()));

            BDictionary ourHandshakeDict = new BDictionary(
                    Map.of(BString.of("m"), new BDictionary(Map.of(BString.of("ut_pex"), new BInteger(ourPexId)))));
            PeerWireCodec.writeMessage(socket.getOutputStream(), new Extended(0, BencodeEncoder.encode(ourHandshakeDict)));

            // The first Extended message is TorrentSession's own extended handshake
            // response - just consumed/skipped here, not otherwise needed by this
            // direction of the test (a message TorrentSession sends TO this fake peer
            // uses *this peer's own* advertised id, per BEP 10 - see the check below -
            // not the id TorrentSession advertised, which only matters for messages sent
            // the other way; see receivingPexAddedFeedsIntoKnownPeersAndAttemptsConnection
            // for that direction).
            readUntil(socket.getInputStream(), Extended.class);

            Extended pexMessage = readUntil(socket.getInputStream(), Extended.class);
            if (pexMessage.extendedMessageId() != ourPexId) {
                throw new AssertionError(
                        "Expected the PEX message on id " + ourPexId + " but got " + pexMessage.extendedMessageId());
            }
            received.set(PexCodec.decode(pexMessage.payload()));
            latch.countDown();
            Thread.sleep(300);
        } catch (Throwable e) {
            // Throwable, not Exception - an AssertionError from the check above (or a
            // decode failure) must still surface as a loud test failure rather than
            // silently vanishing as an uncaught error on this thread, which would just
            // leave bothReceived stuck and the test failing on an opaque timeout instead
            // of the actual cause.
            throw new RuntimeException(e);
        }
    }

    /** BEP 27 counterpart to sendPexUpdatesTellsEachConnectedPeerAboutTheOther above - same
     * two-fake-peer setup, but the torrent is private. Both fake peers still advertise their
     * own ut_pex support (proving extensionsToAdvertise() alone - us simply not advertising
     * support ourselves - isn't what's actually being relied on here); sendPexUpdates() must
     * still refuse to send anything regardless, which is the critical half of the fix that
     * doesn't depend on what we advertise (see extensionsToAdvertise()'s own Javadoc). Proven
     * by bothReceived never counting down within a short bounded wait - runFakePexPeer's
     * second readUntil(Extended.class) blocks forever otherwise, so absence can only be shown
     * within a timeout, not by waiting forever for something that (correctly) never arrives. */
    @Test
    void privateTorrentNeverSendsPexUpdates(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = privateSinglePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        ServerSocket serverA = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ServerSocket serverB = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress addressA = new PeerAddress(InetAddress.getLoopbackAddress(), serverA.getLocalPort());
        PeerAddress addressB = new PeerAddress(InetAddress.getLoopbackAddress(), serverB.getLocalPort());

        AtomicReference<PexMessage> receivedByA = new AtomicReference<>();
        AtomicReference<PexMessage> receivedByB = new AtomicReference<>();
        CountDownLatch bothReceived = new CountDownLatch(2);
        Thread fakePeerA = new Thread(() -> runFakePexPeer(serverA, infoHash, 5, receivedByA, bothReceived));
        Thread fakePeerB = new Thread(() -> runFakePexPeer(serverB, infoHash, 7, receivedByB, bothReceived));
        fakePeerA.start();
        fakePeerB.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(addressA, addressB);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            long deadline = System.currentTimeMillis() + 5000;
            while ((!session.hasReceivedExtendedHandshakeFrom(addressA)
                    || !session.hasReceivedExtendedHandshakeFrom(addressB))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(session.hasReceivedExtendedHandshakeFrom(addressA));
            assertTrue(session.hasReceivedExtendedHandshakeFrom(addressB));

            session.sendPexUpdates();

            assertFalse(bothReceived.await(500, TimeUnit.MILLISECONDS));
        } finally {
            session.stop();
        }
        fakePeerA.join(2000);
        fakePeerB.join(2000);
        serverA.close();
        serverB.close();
    }

    /** The receiving half: a connected peer sends us a ut_pex message introducing a third
     * address we've never heard of - it should feed straight into the existing
     * addKnownPeers() (same mechanism tracker/DHT-discovered peers already use), driving a
     * real connection attempt to that address. See design_docs/0040. */
    @Test
    void receivingPexAddedFeedsIntoKnownPeersAndAttemptsConnection(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress senderAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        ServerSocket introducedServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress introducedAddress = new PeerAddress(InetAddress.getLoopbackAddress(), introducedServer.getLocalPort());

        CountDownLatch introducedHandshakeReceived = new CountDownLatch(1);
        Thread introducedPeer = new Thread(() -> {
            try (Socket socket = introducedServer.accept()) {
                Handshake theirs = PeerWireCodec.readHandshake(socket.getInputStream());
                if (infoHash.equals(theirs.infoHash())) {
                    introducedHandshakeReceived.countDown();
                }
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        introducedPeer.start();

        Thread pexSenderPeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(
                        socket.getOutputStream(), Handshake.withExtensionProtocol(infoHash, fakeRemotePeerId()));

                Extended theirHandshake = readUntil(socket.getInputStream(), Extended.class);
                int ourPexId = extractAdvertisedExtensionId(theirHandshake, "ut_pex");

                PeerWireCodec.writeMessage(socket.getOutputStream(), new Extended(
                        ourPexId, PexCodec.encode(new PexMessage(List.of(introducedAddress), List.of()))));
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        pexSenderPeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(senderAddress);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            assertTrue(introducedHandshakeReceived.await(5, TimeUnit.SECONDS));
        } finally {
            session.stop();
        }
        pexSenderPeer.join(2000);
        introducedPeer.join(2000);
        introducedServer.close();
    }

    @Test
    void pieceStatesStartAllNeeded(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = twoPieceMetadata(fill(20, 1), fill(20, 21));
        try (TorrentSession session = TorrentSession.create(metadata, new FakeTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null)) {
            assertEquals(List.of(PieceState.NEEDED, PieceState.NEEDED), session.pieceStates());
        }
    }

    @Test
    void isTracklessReflectsTheTrackerClientKind(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));

        try (TorrentSession withTracker = TorrentSession.create(metadata, new FakeTrackerClient(),
                tempDir.resolve("a"), fakeLocalPeerId(), 6881, new RecordingListener(), null);
             TorrentSession withoutTracker = TorrentSession.create(metadata, new NoOpTrackerClient(),
                tempDir.resolve("b"), fakeLocalPeerId(), 6881, new RecordingListener(), null)) {
            assertFalse(withTracker.isTrackerless());
            assertTrue(withoutTracker.isTrackerless());
        }
    }

    /** trackers() is a thin delegate to the wrapped TrackerClient's own statuses() - the
     * actual status-tracking logic lives in TrackedTrackerClient/MultiTrackerClient (see
     * their own tests); this only proves TorrentSession wires the delegation through
     * correctly. See design_docs/0031. */
    @Test
    void trackersDelegatesToTheWrappedTrackerClient(@TempDir Path tempDir) throws IOException {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        List<TrackerStatus> expected = List.of(
                new TrackerStatus("http://tracker.example/announce", 0, TrackerStatus.State.WORKING,
                        null, null, null, 5, 2, 30, null));
        tracker.statusesToReturn = expected;

        try (TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null)) {
            assertEquals(expected, session.trackers());
        }
    }

    @Test
    void peersReflectsConnectedPeerState(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 50));

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, remoteId));
                Thread.sleep(500); // keep the connection open long enough for the assertion below
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            List<TorrentSession.PeerSnapshot> peers = awaitOnePeer(session);

            assertEquals(1, peers.size());
            assertEquals(fakePeerAddress, peers.get(0).address());
            assertEquals(remoteId, peers.get(0).peerId());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** Distinguishes percentAvailable from relevance: the peer has piece 0 (which we already
     * have too - restored from disk) and lacks piece 1 (which we still need). percentAvailable
     * counts piece 0 (they have half the torrent); relevance doesn't (the one piece they have
     * isn't one we need) - if these were computed identically, this would catch it. See
     * design_docs/0067. */
    @Test
    void peersReflectsPercentAvailableAndRelevanceSeparately(@TempDir Path tempDir) throws Exception {
        byte[] piece0 = fill(8, 1);
        byte[] piece1 = fill(8, 2);
        TorrentMetadata metadata = twoPieceMetadata(piece0, piece1);
        InfoHash infoHash = metadata.infoHash();
        PeerId remoteId = PeerId.of(fill(20, 50));

        // piece0 correct (already have it), piece1 deliberately wrong (still need it).
        byte[] onDisk = new byte[piece0.length + piece1.length];
        System.arraycopy(piece0, 0, onDisk, 0, piece0.length);
        Files.write(tempDir.resolve("file.bin"), onDisk);

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, remoteId));
                // Bit 0 set (has piece 0), bit 1 clear (lacks piece 1).
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[] {(byte) 0x80}));
                Thread.sleep(500);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        TorrentSession session = TorrentSession.restoreAsync(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null, true);
        try {
            awaitState(session, TorrentState.DOWNLOADING);
            awaitOnePeer(session);
            // awaitOnePeer() only waits for the connection itself to be registered - the fake
            // peer's Bitfield arrives asynchronously afterward on the connection's own read
            // loop, so this also waits for it to actually have been applied.
            List<TorrentSession.PeerSnapshot> peers = awaitPercentAvailableAbove(session, 0);

            assertEquals(1, peers.size());
            assertEquals(0.5, peers.get(0).percentAvailable(), 0.001);
            assertEquals(0.0, peers.get(0).relevance(), 0.001);
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    private static List<TorrentSession.PeerSnapshot> awaitPercentAvailableAbove(TorrentSession session, double floor)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        List<TorrentSession.PeerSnapshot> peers = session.peers();
        while ((peers.isEmpty() || peers.get(0).percentAvailable() <= floor)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
            peers = session.peers();
        }
        return peers;
    }

    /** bytesReceived() mirrors bytesUploaded()'s accumulator-plus-live-connections
     * pattern - this proves the "survives disconnect" half of that specifically, since
     * that's the whole reason the accumulator exists rather than just summing live
     * connections. See design_docs/0031. */
    @Test
    void bytesReceivedSurvivesPeerDisconnect(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                readUntil(socket.getInputStream(), Request.class);
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, content));
                // Keep the connection open briefly so the received block is definitely
                // recorded before this closes it (the try-with-resources close below).
                Thread.sleep(300);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        TorrentSession session = TorrentSession.create(metadata, tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();
            awaitBytesReceivedAtLeast(session, content.length);
            assertEquals(content.length, session.bytesReceived());

            fakePeer.join(2000);
            awaitNoConnections(session);
            assertEquals(content.length, session.bytesReceived());
        } finally {
            session.stop();
        }
    }

    /** Files don't align with piece boundaries - see straddlingBoundaryMultiFileMetadata().
     * The fake peer answers each Request using that request's own index (rather than a
     * fixed send order): pieces are asked for in no particular order (design_docs/0117), and
     * the order isn't this test's concern. Checks progress mid-download, right after the boundary-straddling
     * piece completes, to prove the overlap is actually split rather than credited whole to
     * one file - not just checking the fully-downloaded end state, which a wrong split would
     * also pass. See design_docs/0031. */
    @Test
    void filesReflectsPerFileDownloadProgressAcrossAPieceBoundary(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = straddlingBoundaryMultiFileMetadata(content);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        CountDownLatch boundaryChecked = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0xE0}));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());

                // All three requests arrive together (the pipeline is deeper than three), in
                // whatever order selection chose. Pieces 0 and 1 are answered at once; piece 2
                // is held back so the test can assert mid-download progress with exactly the
                // first file's piece and the boundary-straddling piece complete.
                Request heldBack = null;
                for (int i = 0; i < 3; i++) {
                    Request request = readUntil(socket.getInputStream(), Request.class);
                    if (request.index() == 2) {
                        heldBack = request;
                        continue;
                    }
                    int pieceStart = request.index() * 8;
                    byte[] pieceData = Arrays.copyOfRange(content, pieceStart, pieceStart + request.length());
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(request.index(), 0, pieceData));
                }
                boundaryChecked.await(5, TimeUnit.SECONDS);
                byte[] lastPiece = Arrays.copyOfRange(content, 16, 16 + heldBack.length());
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(2, 0, lastPiece));
                Thread.sleep(300);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null);
        try {
            session.start();
            awaitCompletedPieceCount(session, 2);

            List<TorrentSession.FileProgress> partial = session.files();
            assertEquals(2, partial.size());
            assertEquals(List.of("a.bin"), partial.get(0).pathSegments());
            assertEquals(10, partial.get(0).length());
            assertEquals(10, partial.get(0).bytesDownloaded()); // piece0 (8B) + piece1's 2B overlap
            assertEquals(List.of("b.bin"), partial.get(1).pathSegments());
            assertEquals(10, partial.get(1).length());
            assertEquals(6, partial.get(1).bytesDownloaded()); // piece1's 6B overlap only

            boundaryChecked.countDown();
            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));

            List<TorrentSession.FileProgress> complete = session.files();
            assertEquals(10, complete.get(0).bytesDownloaded());
            assertEquals(10, complete.get(1).bytesDownloaded());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    private static void awaitBytesReceivedAtLeast(TorrentSession session, long expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.bytesReceived() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    private static void awaitNoConnections(TorrentSession session) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.connectedPeerCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    private static List<TorrentSession.PeerSnapshot> awaitOnePeer(TorrentSession session) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.peers().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        return session.peers();
    }

    @Test
    void stopIsIdempotentAndSendsStoppedEvent(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null);
        session.start();
        session.stop();
        session.stop();

        assertEquals(TorrentState.STOPPED, session.state());
        // The announce runs in the background (design_docs/0081).
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));
        assertEquals(1, tracker.requests.stream().filter(r -> r.event() == TrackerEvent.STOPPED).count());
    }

    /**
     * Regression test: stop() (used for pause) must not close storage - it's a final field
     * with no reopen path, so a paused-then-resumed session would permanently fail every
     * subsequent read/write with ClosedChannelException otherwise. Drives a real pause and
     * resume mid-download (not just around a no-op start/stop with nothing in flight) and
     * confirms a piece received *after* resuming still gets written successfully. See
     * design_docs/0030.
     */
    @Test
    void pausingAndResumingKeepsStorageUsable(@TempDir Path tempDir) throws Exception {
        byte[] piece0 = fill(20, 1);
        byte[] piece1 = fill(20, 50);
        TorrentMetadata metadata = twoPieceMetadata(piece0, piece1);
        InfoHash infoHash = metadata.infoHash();

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());

        Thread fakePeer = new Thread(() -> {
            try {
                // First connection: serve piece 0 only (bitfield advertises just bit 0).
                try (Socket socket = serverSocket.accept()) {
                    PeerWireCodec.readHandshake(socket.getInputStream());
                    PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x80}));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                    readUntil(socket.getInputStream(), Request.class);
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, piece0));
                    Thread.sleep(300);
                }
                // Second connection, after the client pauses and resumes: serve piece 1.
                try (Socket socket = serverSocket.accept()) {
                    PeerWireCodec.readHandshake(socket.getInputStream());
                    PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[]{(byte) 0x40}));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                    readUntil(socket.getInputStream(), Request.class);
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(1, 0, piece1));
                    readUntil(socket.getInputStream(), Have.class);
                    Thread.sleep(300);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.create(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null);
        try {
            session.start();
            awaitCompletedPieceCount(session, 1);

            session.stop();
            assertEquals(TorrentState.STOPPED, session.state());

            session.start();
            assertTrue(listener.seedingLatch.await(15, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);

        byte[] expected = new byte[piece0.length + piece1.length];
        System.arraycopy(piece0, 0, expected, 0, piece0.length);
        System.arraycopy(piece1, 0, expected, piece0.length, piece1.length);
        assertArrayEquals(expected, Files.readAllBytes(tempDir.resolve("file.bin")));
    }

    private static void awaitCompletedPieceCount(TorrentSession session, int count) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.completedPieceCount() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(count, session.completedPieceCount());
    }

    @Test
    void restoreAsyncReturnsImmediatelyInVerifyingThenAutoStartsIntoSeeding(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        Files.write(tempDir.resolve("file.bin"), content);

        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.restoreAsync(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null, true);
        // Must be visible right away, before verification (a real re-hash) has any chance to finish -
        // that's the whole point of restoreAsync() over a blocking restore().
        assertEquals(TorrentState.VERIFYING, session.state());

        try {
            assertTrue(listener.seedingLatch.await(5, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
            assertEquals(1, session.completedPieceCount());
            assertEquals(content.length, session.bytesDownloaded());
            // wasCompleteOnRestore() is what stops TorrentEventListener (grimtorrenter-app)
            // from recording a fresh COMPLETED library event every time this same
            // already-complete torrent is restored again on a later restart - see
            // design_docs/0055's own real duplicate-event bug this field fixes.
            assertTrue(session.wasCompleteOnRestore());
        } finally {
            session.stop();
        }
    }

    /** A torrent that was already complete on disk downloaded nothing this run: trackers - private
     * ones credit the difference between announces - must see downloaded=0 on every announce,
     * and no COMPLETED event (that would count as another finished download on every restart).
     * See design_docs/0091. */
    @Test
    void restoredCompleteTorrentReportsNothingDownloadedAndNoCompletedEvent(@TempDir Path tempDir)
            throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        Files.write(tempDir.resolve("file.bin"), content);

        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.restoreAsync(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null, true);
        assertTrue(listener.seedingLatch.await(5, TimeUnit.SECONDS));
        session.reannounce();
        // SEEDING is only reached after start()'s announce has returned; stop() then announces
        // STOPPED in the background.
        session.stop();
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));

        assertTrue(tracker.requests.stream().noneMatch(r -> r.event() == TrackerEvent.COMPLETED));
        assertTrue(tracker.requests.stream().anyMatch(r -> r.event() == null));
        assertTrue(tracker.requests.stream().anyMatch(r -> r.event() == TrackerEvent.STOPPED));
        for (TrackerRequest request : tracker.requests) {
            assertEquals(0, request.downloaded(), "downloaded on " + request.event());
            assertEquals(0, request.left(), "left on " + request.event());
        }
    }

    /** A listener that throws (the app's event log on a full disk) must not leave a transition
     * half-done: the session still reaches each state, and stop() still tears down and announces.
     * See design_docs/0093. */
    @Test
    void aThrowingListenerDoesNotBreakStateTransitions(@TempDir Path tempDir) throws Exception {
        TorrentSessionListener throwing = new TorrentSessionListener() {
            @Override
            public void onStateChanged(TorrentSession session, TorrentState oldState, TorrentState newState) {
                throw new IllegalStateException("event log unavailable");
            }

            @Override
            public void onPieceCompleted(TorrentSession session, int pieceIndex) {
                throw new IllegalStateException("event log unavailable");
            }
        };
        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, throwing, null);

        session.start();
        assertEquals(TorrentState.DOWNLOADING, session.state());
        session.stop();
        assertEquals(TorrentState.STOPPED, session.state());
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));
        assertEquals(TrackerEvent.STOPPED, tracker.requests.get(tracker.requests.size() - 1).event());
        session.close();
    }

    /** start()'s first announce can take a tracker timeout; it must not hold the session lock
     * meanwhile. A pause during it returns at once, the start is abandoned when the announce
     * comes back, and the STARTED the tracker accepted is taken back with a STOPPED. See
     * design_docs/0092. */
    @Test
    void stopDuringASlowStartReturnsImmediatelyAndTheStartIsAbandoned(@TempDir Path tempDir) throws Exception {
        CountDownLatch announceEntered = new CountDownLatch(1);
        CountDownLatch releaseAnnounce = new CountDownLatch(1);
        List<TrackerRequest> requests = new CopyOnWriteArrayList<>();
        TrackerClient slowTracker = request -> {
            requests.add(request);
            if (request.event() == TrackerEvent.STARTED) {
                announceEntered.countDown();
                try {
                    releaseAnnounce.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new TrackerResponse(3600, null, 0, 0, List.of(), null, null);
        };
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), slowTracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);

        Thread starter = Thread.ofVirtual().start(session::start);
        assertTrue(announceEntered.await(5, TimeUnit.SECONDS));

        long before = System.nanoTime();
        session.stop();
        assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(2), "stop() waited on the announce");

        releaseAnnounce.countDown();
        starter.join(5000);
        assertEquals(TorrentState.STOPPED, session.state());
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));
        assertEquals(TrackerEvent.STOPPED, requests.get(requests.size() - 1).event());
        session.close();
    }

    /** Candidate addresses are capped per torrent - PEX lets any connected peer hand us
     * addresses, so without it a single peer could grow this without limit. A stopped session is
     * used so nothing is dialled. See design_docs/0092. */
    @Test
    void knownAddressesAreCapped(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        TorrentSession session = TorrentSession.create(
                metadata, new FakeTrackerClient(), tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null);
        List<PeerAddress> flood = new ArrayList<>();
        for (int i = 0; i < TorrentSession.MAX_KNOWN_ADDRESSES + 500; i++) {
            flood.add(new PeerAddress(InetAddress.getByAddress(
                    new byte[]{10, (byte) (i >> 16), (byte) (i >> 8), (byte) i}), 6881));
        }
        session.addKnownPeers(flood, PeerSource.PEX);
        assertEquals(TorrentSession.MAX_KNOWN_ADDRESSES, session.knownAddressCount());
        session.close();
    }

    /** A peer pushing a block we never asked for - here over a piece already verified on disk -
     * must not get it written: that would let any peer corrupt data we then seed. The Interested
     * sent after it is the sync point: the read loop handles messages in order, so by the time
     * our Unchoke comes back the Piece has already been dealt with. See design_docs/0090. */
    @Test
    void unrequestedBlockIsNotWrittenOverVerifiedData(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        InfoHash infoHash = metadata.infoHash();
        Files.write(tempDir.resolve("file.bin"), content);

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        PeerAddress fakePeerAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
        CountDownLatch unchoked = new CountDownLatch(1);
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(), Handshake.of(infoHash, fakeRemotePeerId()));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Piece(0, 0, fill(content.length, 99)));
                PeerWireCodec.writeMessage(socket.getOutputStream(), new Interested());
                readUntil(socket.getInputStream(), Unchoke.class);
                unchoked.countDown();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        fakePeer.start();

        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.peersToReturn = List.of(fakePeerAddress);
        RecordingListener listener = new RecordingListener();
        TorrentSession session = TorrentSession.restoreAsync(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null, true);
        try {
            assertTrue(listener.seedingLatch.await(5, TimeUnit.SECONDS));
            assertTrue(unchoked.await(10, TimeUnit.SECONDS));
            assertArrayEquals(content, Files.readAllBytes(tempDir.resolve("file.bin")));
            assertEquals(1, session.completedPieceCount());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    @Test
    void restoreAsyncWithoutAutoStartSettlesToStoppedAndStaysThere(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        Files.write(tempDir.resolve("file.bin"), content);

        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();
        // Verification holds until released: a one-piece check otherwise can finish before the
        // VERIFYING assertion below runs, and the test fails on timing alone.
        Semaphore verificationLimiter = new Semaphore(0);

        TorrentSession session = TorrentSession.restoreAsync(metadata, tracker, tempDir, fakeLocalPeerId(), 6881,
                listener, null, RateLimiters.unlimited(), FileHandlePool.unbounded(), verificationLimiter, false);
        assertEquals(TorrentState.VERIFYING, session.state());

        verificationLimiter.release();
        awaitState(session, TorrentState.STOPPED);
        assertEquals(1, session.completedPieceCount());
        assertTrue(tracker.requests.isEmpty());
        // wasCompleteOnRestore() must be set even when this restore doesn't auto-start -
        // a later manual resume of this same session object still needs it set correctly.
        assertTrue(session.wasCompleteOnRestore());
    }

    @Test
    void restoreAsyncLeavesIncompleteDataAsNeededAndDownloadsNormally(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        // No file written to tempDir at all - simulates a torrent restored with nothing downloaded yet.

        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = TorrentSession.restoreAsync(
                metadata, tracker, tempDir, fakeLocalPeerId(), 6881, listener, null, true);

        awaitState(session, TorrentState.DOWNLOADING);
        assertEquals(0, session.completedPieceCount());
        assertFalse(session.wasCompleteOnRestore(), "genuinely incomplete data must not be flagged as already complete");
        session.stop();
    }

    /** Proves restoreAsync()'s background verification actually honors a shared
     * pieceVerificationLimiter, not just that the parameter compiles - see design_docs/0048.
     * A zero-permit Semaphore must block verification indefinitely; releasing one permit
     * must let it proceed to completion. */
    @Test
    void restoreVerificationWaitsForAPieceVerificationPermit(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        TorrentMetadata metadata = singlePieceMetadata(content);
        Files.write(tempDir.resolve("file.bin"), content);

        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();
        Semaphore verificationLimiter = new Semaphore(0);

        TorrentSession session = TorrentSession.restoreAsync(metadata, tracker, tempDir, fakeLocalPeerId(), 6881,
                listener, null, RateLimiters.unlimited(), FileHandlePool.unbounded(), verificationLimiter, true);
        assertEquals(TorrentState.VERIFYING, session.state());

        // No permit available - verification must not be able to proceed past its first
        // (and only, for a single-piece torrent) acquire().
        Thread.sleep(200);
        assertEquals(TorrentState.VERIFYING, session.state(), "should still be blocked waiting for a verification permit");

        try {
            verificationLimiter.release();
            assertTrue(listener.seedingLatch.await(5, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
        } finally {
            session.stop();
        }
    }

    /** Uses straddlingBoundaryMultiFileMetadata's layout (a.bin [0,10), b.bin [10,20), 8-byte
     * pieces): piece 0 = a only, piece 1 = a's last 2 bytes + b's first 6, piece 2 = b only.
     * Skipping b therefore leaves pieces 0 and 1 wanted (piece 1 is shared with wanted a) and
     * piece 2 unwanted. On disk: a.bin fully correct, b.bin correct only for the 6 bytes piece 1
     * needs, its last 4 bytes (all of piece 2) left zero - so a restore verifies exactly pieces
     * 0 and 1. See design_docs/0075. */
    private static TorrentMetadata writeContentExceptPieceTwo(Path downloadDirectory, byte[] content)
            throws IOException {
        Path dir = downloadDirectory.resolve("multi");
        Files.createDirectories(dir);
        Files.write(dir.resolve("a.bin"), Arrays.copyOfRange(content, 0, 10));
        byte[] partialB = new byte[10];
        System.arraycopy(content, 10, partialB, 0, 6);
        Files.write(dir.resolve("b.bin"), partialB);
        return straddlingBoundaryMultiFileMetadata(content);
    }

    private static TorrentSession restoreWithPriorities(TorrentMetadata metadata, FakeTrackerClient tracker,
                                                         Path downloadDirectory, RecordingListener listener,
                                                         FilePriorities priorities) throws IOException {
        return TorrentSession.restoreAsync(metadata, tracker, downloadDirectory, fakeLocalPeerId(), 6881,
                listener, null, RateLimiters.unlimited(), FileHandlePool.unbounded(),
                new Semaphore(Integer.MAX_VALUE), () -> EncryptionMode.DISABLED, SeedingLimitOverride.INHERIT,
                Instant.now(), () -> 300L, false, true, TorrentSession.PersistedLifetimeStats.NONE,
                TorrentLimitOverride.INHERIT, 30, false, () -> 2, priorities);
    }

    @Test
    void aTorrentWhoseWantedFilesAreCompleteSeedsWithoutTheSkippedFileAndReportsProgressAgainstWhatIsWanted(
            @TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 3);
        TorrentMetadata metadata = writeContentExceptPieceTwo(tempDir, content);
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = restoreWithPriorities(metadata, tracker, tempDir, listener,
                new FilePriorities(List.of(FilePriority.MEDIUM, FilePriority.SKIP)));
        try {
            assertTrue(listener.seedingLatch.await(5, TimeUnit.SECONDS));
            assertEquals(TorrentState.SEEDING, session.state());
            assertEquals(2, session.completedPieceCount(), "piece 2 (only b's tail) was never on disk");
            assertTrue(session.wasCompleteOnRestore());
            assertEquals(1.0, session.progress(), 0.0001);
            assertEquals(0, session.bytesRemaining());
            assertEquals(List.of(FilePriority.MEDIUM, FilePriority.SKIP),
                    session.files().stream().map(TorrentSession.FileProgress::priority).toList());
        } finally {
            session.stop();
        }
    }

    @Test
    void unskippingAFileOnASeedingTorrentDropsBackToDownloadingAndReskippingItSeedsAgain(
            @TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 3);
        TorrentMetadata metadata = writeContentExceptPieceTwo(tempDir, content);
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();
        TorrentSession session = restoreWithPriorities(metadata, tracker, tempDir, listener,
                new FilePriorities(List.of(FilePriority.MEDIUM, FilePriority.SKIP)));
        try {
            awaitState(session, TorrentState.SEEDING);

            session.setFilePriorities(FilePriorities.allMedium(2));

            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertEquals(4, session.bytesRemaining(), "piece 2 (4 bytes) is wanted again and still missing");
            assertTrue(session.progress() < 1.0);

            session.setFilePriorities(new FilePriorities(List.of(FilePriority.MEDIUM, FilePriority.SKIP)));

            assertEquals(TorrentState.SEEDING, session.state());
            assertEquals(1.0, session.progress(), 0.0001);
            assertEquals(List.of(TorrentState.SEEDING, TorrentState.DOWNLOADING, TorrentState.SEEDING),
                    listener.stateChanges.subList(listener.stateChanges.indexOf(TorrentState.SEEDING),
                            listener.stateChanges.size()));
        } finally {
            session.stop();
        }
    }

    @Test
    void aTorrentWithNoSkippedFilesStillWaitsForEveryPieceBeforeSeeding(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 3);
        TorrentMetadata metadata = writeContentExceptPieceTwo(tempDir, content);
        TorrentSession session = restoreWithPriorities(metadata, new FakeTrackerClient(), tempDir,
                new RecordingListener(), FilePriorities.allMedium(2));
        try {
            awaitState(session, TorrentState.DOWNLOADING);

            assertEquals(4, session.bytesRemaining());
            assertFalse(session.progress() >= 1.0);
        } finally {
            session.stop();
        }
    }

    @Test
    void setFilePrioritiesRejectsAWrongCountOrEverythingSkippedAndChangesNothing(@TempDir Path tempDir)
            throws Exception {
        byte[] content = fill(20, 3);
        TorrentMetadata metadata = writeContentExceptPieceTwo(tempDir, content);
        TorrentSession session = restoreWithPriorities(metadata, new FakeTrackerClient(), tempDir,
                new RecordingListener(), FilePriorities.allMedium(2));
        try {
            awaitState(session, TorrentState.DOWNLOADING);

            assertThrows(IllegalArgumentException.class,
                    () -> session.setFilePriorities(FilePriorities.allMedium(3)));
            assertThrows(IllegalArgumentException.class, () -> session.setFilePriorities(
                    new FilePriorities(List.of(FilePriority.SKIP, FilePriority.SKIP))));

            assertEquals(FilePriorities.allMedium(2), session.filePriorities());
            assertEquals(TorrentState.DOWNLOADING, session.state());
        } finally {
            session.stop();
        }
    }

    /** A configurable stand-in for the engine's blocklist (design_docs/0078): blocks everything or
     * nothing, and counts how many refusals were recorded. */
    private static final class TestIpFilter implements com.grimtorrenter.engine.blocklist.IpFilter {
        volatile boolean blockAll;
        final AtomicInteger recorded = new AtomicInteger();

        @Override
        public boolean isBlocked(InetAddress address) {
            return blockAll;
        }

        @Override
        public void recordBlocked() {
            recorded.incrementAndGet();
        }
    }

    private PeerAddress startLoopbackPeerServer(int acceptTimeoutMillis) throws IOException {
        serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        serverSocket.setSoTimeout(acceptTimeoutMillis);
        return new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
    }

    /** The control for the test below: with nothing blocked, a known peer address really is
     * connected to - so the blocked case's silence means something. */
    @Test
    void anUnblockedKnownPeerIsConnectedTo(@TempDir Path tempDir) throws Exception {
        PeerAddress peer = startLoopbackPeerServer(3000);
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), new FakeTrackerClient(),
                tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setIpFilter(new TestIpFilter());
        session.start();
        try {
            session.addKnownPeers(List.of(peer), PeerSource.LSD);

            serverSocket.accept().close();
        } finally {
            session.stop();
        }
    }

    @Test
    void aBlockedKnownPeerAddressIsNeverEvenAttempted(@TempDir Path tempDir) throws Exception {
        PeerAddress peer = startLoopbackPeerServer(1000);
        TestIpFilter filter = new TestIpFilter();
        filter.blockAll = true;
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), new FakeTrackerClient(),
                tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setIpFilter(filter);
        session.start();
        try {
            session.addKnownPeers(List.of(peer), PeerSource.LSD);

            assertThrows(java.net.SocketTimeoutException.class, () -> serverSocket.accept());
            assertEquals(1, filter.recorded.get());
            assertTrue(session.peers().isEmpty());
        } finally {
            session.stop();
        }
    }

    /** A reload that newly blocks an address we're already connected to must take effect on that
     * live connection, not just on future ones. */
    @Test
    void applyingAChangedFilterClosesAnAlreadyEstablishedConnection(@TempDir Path tempDir) throws Exception {
        PeerAddress peer = startLoopbackPeerServer(5000);
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        Thread fakePeer = new Thread(() -> {
            try (Socket socket = serverSocket.accept()) {
                PeerWireCodec.readHandshake(socket.getInputStream());
                PeerWireCodec.writeHandshake(socket.getOutputStream(),
                        Handshake.of(metadata.infoHash(), PeerId.of(fill(20, 101))));
                Thread.sleep(4000);
            } catch (Exception ignored) {
                // the connection being closed under it is exactly what this test provokes
            }
        });
        fakePeer.start();
        TestIpFilter filter = new TestIpFilter();
        TorrentSession session = TorrentSession.create(metadata, new FakeTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setIpFilter(filter);
        session.start();
        try {
            session.addKnownPeers(List.of(peer), PeerSource.LSD);
            assertEquals(1, awaitOnePeer(session).size());

            filter.blockAll = true;
            session.applyIpFilterChange();

            long deadline = System.currentTimeMillis() + 5000;
            while (!session.peers().isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(session.peers().isEmpty());
            assertEquals(1, filter.recorded.get());
        } finally {
            session.stop();
        }
        fakePeer.join(2000);
    }

    /** An inbound TCP connection from a blocked address is closed on the spot (the universal net
     * behind PeerServer's own earlier check, which µTP has no equivalent of). */
    @Test
    void aBlockedInboundConnectionIsClosedInsteadOfAdopted(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        TestIpFilter filter = new TestIpFilter();
        filter.blockAll = true;
        TorrentSession session = TorrentSession.create(metadata, new FakeTrackerClient(), tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setIpFilter(filter);
        session.start();
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
             Socket accepted = listener.accept()) {
            session.acceptIncomingConnection(accepted, accepted.getInputStream(), accepted.getOutputStream(),
                    Handshake.of(metadata.infoHash(), PeerId.of(fill(20, 101))));

            assertTrue(accepted.isClosed());
            assertEquals(1, filter.recorded.get());
            assertTrue(session.peers().isEmpty());
        } finally {
            session.stop();
        }
    }

    /** design_docs/0036's 2026-09-20 addendum: a first announce that fails with no DHT to fall back
     * on used to leave the torrent in ERROR forever. It now retries in the background and recovers
     * on its own once the tracker (or, in practice, a proxy) is fixed - and the stale error is
     * cleared. */
    @Test
    void aFailedFirstAnnounceIsRetriedInTheBackgroundAndRecoversWithoutAnyoneRestarting(@TempDir Path tempDir)
            throws Exception {
        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setStartRetryInitialMillisForTesting(50);
        try {
            session.start();
            assertEquals(TorrentState.ERROR, session.state());
            assertNotNull(session.lastError());

            tracker.failure = null;

            awaitState(session, TorrentState.DOWNLOADING);
            assertNull(session.lastError(), "the stale error must not linger once it has recovered");
        } finally {
            session.stop();
        }
    }

    @Test
    void theRetriesKeepGoingWhileItStaysBrokenAndStopWhenTheTorrentIsPaused(@TempDir Path tempDir)
            throws Exception {
        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("tracker down");
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setStartRetryInitialMillisForTesting(20);
        session.start();

        long deadline = System.currentTimeMillis() + 5000;
        while (tracker.requests.size() < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(tracker.requests.size() >= 3, "it should have retried more than once");
        assertEquals(TorrentState.ERROR, session.state());

        session.stop();
        // stop()'s own STOPPED announce runs in the background (design_docs/0081) - let it land
        // so it isn't mistaken for a retry.
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));
        int afterStop = tracker.requests.size();
        Thread.sleep(300);

        assertEquals(TorrentState.STOPPED, session.state());
        assertEquals(afterStop, tracker.requests.size(), "no announce may happen after the torrent was paused");
    }

    /** design_docs/0036's 2026-09-20 addendum: changing the proxy settings (or password) wakes the
     * retry immediately instead of letting the backoff run out. The initial delay here is a full
     * minute - the test only passes if the wake-up really cut it short. */
    @Test
    void retryStartNowCutsTheBackoffShortAndRecoversRightAway(@TempDir Path tempDir) throws Exception {
        FakeTrackerClient tracker = new FakeTrackerClient();
        tracker.failure = new RuntimeException("proxy rejected the credentials");
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.setStartRetryInitialMillisForTesting(60_000);
        try {
            session.start();
            assertEquals(TorrentState.ERROR, session.state());
            tracker.failure = null;
            int announcesBefore = tracker.requests.size();

            session.retryStartNow();

            awaitState(session, TorrentState.DOWNLOADING);
            assertTrue(tracker.requests.size() > announcesBefore);
            assertNull(session.lastError());
        } finally {
            session.stop();
        }
    }

    @Test
    void retryStartNowIsANoOpUnlessTheTorrentIsInTheRetryableErrorState(@TempDir Path tempDir) throws Exception {
        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.retryStartNow(); // STOPPED - nothing to do
            session.start();
            int announces = tracker.requests.size();

            session.retryStartNow(); // DOWNLOADING - nothing to do

            Thread.sleep(100);
            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertEquals(announces, tracker.requests.size());
        } finally {
            session.stop();
        }
    }

    /** design_docs/0081: stop() must return without waiting on the tracker - a pause used to
     * hold its request (and engine shutdown every other torrent) for as long as the slowest
     * tracker took to answer. */
    @Test
    void stopReturnsWithoutWaitingForTheStoppedAnnounce(@TempDir Path tempDir) throws Exception {
        CountDownLatch releaseStopped = new CountDownLatch(1);
        List<TrackerEvent> events = new CopyOnWriteArrayList<>();
        TrackerClient slowOnStopped = request -> {
            if (request.event() == TrackerEvent.STOPPED) {
                try {
                    releaseStopped.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            events.add(request.event());
            return new TrackerResponse(3600, null, 0, 0, List.of(), null, null);
        };
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), slowOnStopped, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        try {
            session.start();

            session.stop(); // would hang here forever if it still announced synchronously

            assertEquals(TorrentState.STOPPED, session.state());
            assertFalse(session.awaitStoppedAnnounce(Duration.ofMillis(50)), "the announce is still in flight");
            assertFalse(events.contains(TrackerEvent.STOPPED));
        } finally {
            releaseStopped.countDown();
        }
        assertTrue(session.awaitStoppedAnnounce(Duration.ofSeconds(5)));
        assertEquals(List.of(TrackerEvent.STARTED, TrackerEvent.STOPPED), events);
    }

    /** design_docs/0081: a resume right after a pause waits for the pause's STOPPED announce, so
     * the tracker never sees STARTED arrive first and then drops us on the late STOPPED. */
    @Test
    void startWaitsForAPendingStoppedAnnounceSoTheTrackerSeesThemInOrder(@TempDir Path tempDir) throws Exception {
        CountDownLatch releaseStopped = new CountDownLatch(1);
        List<TrackerEvent> events = new CopyOnWriteArrayList<>();
        TrackerClient slowOnStopped = request -> {
            if (request.event() == TrackerEvent.STOPPED) {
                try {
                    releaseStopped.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            events.add(request.event());
            return new TrackerResponse(3600, null, 0, 0, List.of(), null, null);
        };
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), slowOnStopped, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        session.start();
        session.stop();

        Thread resume = Thread.ofVirtual().start(session::start);
        Thread.sleep(100);
        // STARTING at once (design_docs/0098), but the STARTED announce hasn't gone out yet.
        assertEquals(TorrentState.STARTING, session.state(), "the resume must still be waiting");
        assertEquals(List.of(TrackerEvent.STARTED), events);

        releaseStopped.countDown();
        resume.join(5000);
        try {
            assertEquals(TorrentState.DOWNLOADING, session.state());
            assertEquals(List.of(TrackerEvent.STARTED, TrackerEvent.STOPPED, TrackerEvent.STARTED), events);
        } finally {
            session.stop();
        }
    }

    /** design_docs/0082: a forced recheck of intact data passes through VERIFYING and ends up
     * back where it was, with nothing lost. */
    @Test
    void recheckOfIntactDataGoesThroughVerifyingAndReturnsToSeeding(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        Files.write(tempDir.resolve("file.bin"), content);
        RecordingListener listener = new RecordingListener();
        TorrentSession session = TorrentSession.restoreAsync(singlePieceMetadata(content), new FakeTrackerClient(),
                tempDir, fakeLocalPeerId(), 6881, listener, null, true);
        try {
            awaitState(session, TorrentState.SEEDING);
            listener.stateChanges.clear();

            assertTrue(session.recheck());

            awaitState(session, TorrentState.SEEDING);
            assertTrue(listener.stateChanges.contains(TorrentState.VERIFYING));
            assertEquals(1, session.completedPieceCount());
        } finally {
            session.stop();
        }
    }

    /** design_docs/0082: the point of the feature - data that changed on disk behind the
     * session's back is noticed, and the torrent goes back to downloading it. */
    @Test
    void recheckNoticesCorruptedDataAndGoesBackToDownloading(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        Files.write(tempDir.resolve("file.bin"), content);
        TorrentSession session = TorrentSession.restoreAsync(singlePieceMetadata(content), new FakeTrackerClient(),
                tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null, true);
        try {
            awaitState(session, TorrentState.SEEDING);
            Files.write(tempDir.resolve("file.bin"), fill(20, 7));

            assertTrue(session.recheck());

            awaitState(session, TorrentState.DOWNLOADING);
            assertEquals(0, session.completedPieceCount());
        } finally {
            session.stop();
        }
    }

    /** design_docs/0082: a paused torrent is rechecked but not started. */
    @Test
    void recheckOfAPausedTorrentLeavesItPaused(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 1);
        Files.write(tempDir.resolve("file.bin"), content);
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();
        TorrentSession session = TorrentSession.restoreAsync(singlePieceMetadata(content), tracker,
                tempDir, fakeLocalPeerId(), 6881, listener, null, false);
        awaitState(session, TorrentState.STOPPED);
        listener.stateChanges.clear();

        assertTrue(session.recheck());

        awaitState(session, TorrentState.STOPPED);
        Thread.sleep(100);
        assertEquals(TorrentState.STOPPED, session.state());
        assertEquals(List.of(TorrentState.VERIFYING, TorrentState.STOPPED), listener.stateChanges);
        assertEquals(1, session.completedPieceCount());
        assertTrue(tracker.requests.isEmpty(), "a paused torrent's recheck must not announce anything");
    }

    /** design_docs/0082: a forced reannounce sends a regular (event-less) announce now, and is
     * refused for a torrent that isn't running. */
    @Test
    void reannounceNowAnnouncesImmediatelyAndOnlyWhileRunning(@TempDir Path tempDir) throws Exception {
        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = TorrentSession.create(singlePieceMetadata(fill(20, 1)), tracker, tempDir,
                fakeLocalPeerId(), 6881, new RecordingListener(), null);
        assertFalse(session.reannounceNow(), "not running yet");
        session.start();
        try {
            assertEquals(1, tracker.requests.size());

            assertTrue(session.reannounceNow());

            long deadline = System.currentTimeMillis() + 5000;
            while (tracker.requests.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(2, tracker.requests.size());
            assertNull(tracker.requests.get(1).event());
        } finally {
            session.stop();
        }
        assertFalse(session.reannounceNow(), "stopped");
    }

    /** restoreAsync() the way TorrentEngine.restore() calls it: for a torrent it already had, so
     * files gone from disk are reported rather than recreated. See design_docs/0088. */
    private static TorrentSession restoreReportingMissingFiles(TorrentMetadata metadata, FakeTrackerClient tracker,
                                                                Path downloadDirectory, RecordingListener listener,
                                                                FilePriorities priorities, boolean autoStart)
            throws IOException {
        return TorrentSession.restoreAsync(metadata, tracker, downloadDirectory, fakeLocalPeerId(), 6881,
                listener, null, RateLimiters.unlimited(), FileHandlePool.unbounded(),
                new Semaphore(Integer.MAX_VALUE), () -> EncryptionMode.DISABLED, SeedingLimitOverride.INHERIT,
                Instant.now(), () -> 300L, false, autoStart, TorrentSession.PersistedLifetimeStats.NONE,
                TorrentLimitOverride.INHERIT, 30, false, () -> 2, priorities, true);
    }

    /** design_docs/0088: the reason for the feature - a torrent whose data was deleted by hand
     * comes back saying so, and neither puts empty files back nor starts downloading again. */
    @Test
    void restoreWithItsFileDeletedReportsMissingFilesAndRecreatesAndAnnouncesNothing(@TempDir Path tempDir)
            throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        RecordingListener listener = new RecordingListener();

        TorrentSession session = restoreReportingMissingFiles(metadata, tracker, tempDir, listener,
                FilePriorities.allMedium(1), true);

        assertEquals(TorrentState.ERROR, session.state());
        assertTrue(session.missingFiles());
        assertEquals(1, session.missingFileCount());
        assertTrue(session.lastError().getMessage().startsWith("The file is missing from the downloads folder"),
                session.lastError().getMessage());
        assertEquals(List.of(TorrentState.ERROR), listener.stateChanges);

        // Resume is not the go-ahead - only a recheck is.
        session.start();
        Thread.sleep(100);

        assertEquals(TorrentState.ERROR, session.state());
        assertFalse(Files.exists(tempDir.resolve("file.bin")));
        assertTrue(tracker.requests.isEmpty());
    }

    /** design_docs/0088: a recheck in that state is the user saying "download it again". */
    @Test
    void recheckOfATorrentWithMissingFilesRecreatesThemAndDownloadsAgain(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        TorrentSession session = restoreReportingMissingFiles(metadata, new FakeTrackerClient(), tempDir,
                new RecordingListener(), FilePriorities.allMedium(1), true);
        try {
            assertTrue(session.recheck());

            awaitState(session, TorrentState.DOWNLOADING);
            assertFalse(session.missingFiles());
            assertEquals(0, session.missingFileCount());
            assertNull(session.lastError());
            assertEquals(20, Files.size(tempDir.resolve("file.bin")));
            assertEquals(0, session.completedPieceCount());
        } finally {
            session.stop();
        }
    }

    /** design_docs/0088: the torrent keeps the running/paused intent it had - one that was paused
     * when its files went missing is rechecked but not started, and pausing while it waits
     * counts the same. */
    @Test
    void aPausedTorrentWithMissingFilesIsNotStartedByTheRecheck(@TempDir Path tempDir) throws Exception {
        TorrentMetadata metadata = singlePieceMetadata(fill(20, 1));
        FakeTrackerClient tracker = new FakeTrackerClient();
        TorrentSession session = restoreReportingMissingFiles(metadata, tracker, tempDir,
                new RecordingListener(), FilePriorities.allMedium(1), false);
        assertEquals(TorrentState.ERROR, session.state());

        assertTrue(session.recheck());

        awaitState(session, TorrentState.STOPPED);
        Thread.sleep(100);
        assertEquals(TorrentState.STOPPED, session.state());
        assertFalse(session.missingFiles());
        assertTrue(Files.exists(tempDir.resolve("file.bin")));
        assertTrue(tracker.requests.isEmpty(), "a paused torrent's recheck must not announce anything");

        TorrentSession pausedWhileWaiting = restoreReportingMissingFiles(
                new SingleFileTorrent("other.bin", 20, 20, new PieceHashes(sha1(fill(20, 2))),
                        InfoHash.of(fill(20, 10)), null, List.of()),
                tracker, tempDir, new RecordingListener(), FilePriorities.allMedium(1), true);
        pausedWhileWaiting.stop();
        assertEquals(TorrentState.STOPPED, pausedWhileWaiting.state());
        assertTrue(pausedWhileWaiting.missingFiles());

        assertTrue(pausedWhileWaiting.recheck());

        awaitState(pausedWhileWaiting, TorrentState.STOPPED);
        Thread.sleep(100);
        assertEquals(TorrentState.STOPPED, pausedWhileWaiting.state());
        assertTrue(tracker.requests.isEmpty());
    }

    /** design_docs/0088: only files the torrent wants count. One of two wanted files gone is
     * reported with a count; the same file gone while skipped is not reported at all. */
    @Test
    void onlyWantedFilesCountAsMissing(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(20, 3);
        TorrentMetadata metadata = straddlingBoundaryMultiFileMetadata(content);
        Path dir = tempDir.resolve("multi");
        Files.createDirectories(dir);
        Files.write(dir.resolve("a.bin"), Arrays.copyOfRange(content, 0, 10));

        TorrentSession bothWanted = restoreReportingMissingFiles(metadata, new FakeTrackerClient(), tempDir,
                new RecordingListener(), FilePriorities.allMedium(2), false);
        assertTrue(bothWanted.missingFiles());
        assertEquals(1, bothWanted.missingFileCount());
        assertTrue(bothWanted.lastError().getMessage().startsWith("1 of 2 files are missing"),
                bothWanted.lastError().getMessage());
        assertFalse(Files.exists(dir.resolve("b.bin")));

        TorrentSession secondSkipped = restoreReportingMissingFiles(metadata, new FakeTrackerClient(), tempDir,
                new RecordingListener(), new FilePriorities(List.of(FilePriority.MEDIUM, FilePriority.SKIP)), false);
        awaitState(secondSkipped, TorrentState.STOPPED);
        assertFalse(secondSkipped.missingFiles());
        assertEquals(0, secondSkipped.missingFileCount());
        assertEquals(1, secondSkipped.completedPieceCount(), "piece 0 lies wholly inside the file still on disk");
    }

    /** design_docs/0088: a file deleted while the torrent is loaded gets the same treatment when
     * a recheck finds it - reported first, recreated only by the recheck after that. Replaces
     * the old outcome, a raw I/O error. */
    @Test
    void recheckThatFindsAFileDeletedReportsItAndOnlyTheNextRecheckDownloadsAgain(@TempDir Path tempDir)
            throws Exception {
        byte[] content = fill(20, 1);
        Files.write(tempDir.resolve("file.bin"), content);
        TorrentSession session = TorrentSession.restoreAsync(singlePieceMetadata(content), new FakeTrackerClient(),
                tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null, true);
        try {
            awaitState(session, TorrentState.SEEDING);
            Files.delete(tempDir.resolve("file.bin"));

            assertTrue(session.recheck());

            assertEquals(TorrentState.ERROR, session.state());
            assertTrue(session.missingFiles());
            assertEquals(0, session.completedPieceCount());
            assertFalse(Files.exists(tempDir.resolve("file.bin")));

            assertTrue(session.recheck());

            awaitState(session, TorrentState.DOWNLOADING);
            assertFalse(session.missingFiles());
            assertEquals(0, session.completedPieceCount(), "the recreated file is empty, not the old data");
        } finally {
            session.stop();
        }
    }

    /**
     * Rarest-first (design_docs/0117), end to end. Eight 8-byte pieces; 0-3 are already on disk,
     * which takes selection past its random first four. Of the rest, piece 6 is held by one
     * fake peer and pieces 4, 5 and 7 by both, so 6 must be the first piece asked for - in index
     * order it would have been 4.
     *
     * <p>Each fake peer waits for our Interested before it counts as ready: we only send it once
     * the peer's Bitfield has been handled, which is after its pieces were counted. The seed
     * unchokes only when both are ready, so the first selection sees both sets of counts.
     */
    @Test
    void thePieceOnlyOnePeerHoldsIsRequestedBeforeTheOnesBothHold(@TempDir Path tempDir) throws Exception {
        byte[] content = fill(64, 5);
        byte[] hashes = new byte[8 * 20];
        for (int i = 0; i < 8; i++) {
            System.arraycopy(sha1(Arrays.copyOfRange(content, i * 8, i * 8 + 8)), 0, hashes, i * 20, 20);
        }
        TorrentMetadata metadata = new SingleFileTorrent("file.bin", content.length, 8,
                new PieceHashes(hashes), InfoHash.of(fill(20, 9)), null, List.of());
        InfoHash infoHash = metadata.infoHash();

        byte[] onDisk = new byte[content.length];
        System.arraycopy(content, 0, onDisk, 0, 32);
        Files.write(tempDir.resolve("file.bin"), onDisk);

        CountDownLatch bothCounted = new CountDownLatch(2);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Request> firstRequest = new AtomicReference<>();
        CountDownLatch requested = new CountDownLatch(1);

        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        try (ServerSocket otherServerSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            PeerAddress seedAddress = new PeerAddress(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort());
            PeerAddress otherAddress =
                    new PeerAddress(InetAddress.getLoopbackAddress(), otherServerSocket.getLocalPort());

            // Holds everything, and is the only one that ever unchokes us.
            Thread seed = new Thread(() -> {
                try (Socket socket = serverSocket.accept()) {
                    PeerWireCodec.readHandshake(socket.getInputStream());
                    PeerWireCodec.writeHandshake(socket.getOutputStream(),
                            Handshake.of(infoHash, PeerId.of(fill(20, 100))));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[] {(byte) 0xFF}));
                    readUntil(socket.getInputStream(), Interested.class);
                    bothCounted.countDown();
                    bothCounted.await(5, TimeUnit.SECONDS);
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Unchoke());
                    firstRequest.set(readUntil(socket.getInputStream(), Request.class));
                    requested.countDown();
                    finished.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            // Holds everything but piece 6 (bit 6 clear), and keeps us choked.
            Thread other = new Thread(() -> {
                try (Socket socket = otherServerSocket.accept()) {
                    PeerWireCodec.readHandshake(socket.getInputStream());
                    PeerWireCodec.writeHandshake(socket.getOutputStream(),
                            Handshake.of(infoHash, PeerId.of(fill(20, 130))));
                    PeerWireCodec.writeMessage(socket.getOutputStream(), new Bitfield(new byte[] {(byte) 0xFD}));
                    readUntil(socket.getInputStream(), Interested.class);
                    bothCounted.countDown();
                    finished.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            seed.start();
            other.start();

            FakeTrackerClient tracker = new FakeTrackerClient();
            tracker.peersToReturn = List.of(seedAddress, otherAddress);
            TorrentSession session = TorrentSession.restoreAsync(
                    metadata, tracker, tempDir, fakeLocalPeerId(), 6881, new RecordingListener(), null, true);
            try {
                assertTrue(requested.await(10, TimeUnit.SECONDS), "the seed was never asked for anything");
                assertEquals(6, firstRequest.get().index());
            } finally {
                finished.countDown();
                session.stop();
            }
            seed.join(2000);
            other.join(2000);
        }
    }

    private static void awaitState(TorrentSession session, TorrentState expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (session.state() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(expected, session.state());
    }
}
