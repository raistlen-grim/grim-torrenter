package com.grimtorrenter.engine.piece;

import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.ReentrantLock;

/**
 * How many connected peers hold each piece of one torrent, so piece selection can ask for the
 * rarest first. See design_docs/0117.
 *
 * <p>For every peer it remembers the pieces it has already counted for that peer. Each update is
 * applied as the difference from that set, and remove() subtracts exactly that set, so the counts
 * stay right whatever a peer sends: a repeated Have, a second bitfield, or a piece number the
 * torrent doesn't have (ignored) can neither count twice nor leave a count behind.
 *
 * <p>Updates take this class's own ReentrantLock (no synchronized, per design_docs/0007) and
 * never call out while holding it. countOf() reads without the lock: the selection strategy calls
 * it for every candidate piece while holding PieceManager's lock and must not wait on a second
 * one. A read that is one update stale only makes one pick slightly less rare.
 *
 * <p>Bounded: one int per piece, plus one bit per piece per peer that has announced anything,
 * released by remove().
 *
 * @param <P> the peer key - a PeerConnection in TorrentSession; compared by identity. Generic so
 *     this package keeps no dependency on the peer package (design_docs/0016).
 */
public final class PieceAvailability<P> {

    private final int pieceCount;
    private final AtomicIntegerArray counts;
    private final Map<P, BitSet> countedByPeer = new IdentityHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    public PieceAvailability(int pieceCount) {
        if (pieceCount < 0) {
            throw new IllegalArgumentException("pieceCount must not be negative: " + pieceCount);
        }
        this.pieceCount = pieceCount;
        this.counts = new AtomicIntegerArray(pieceCount);
    }

    /** The peer announced that it holds one piece. */
    public void have(P peer, int piece) {
        if (piece < 0 || piece >= pieceCount) {
            return;
        }
        lock.lock();
        try {
            BitSet counted = countedByPeer.computeIfAbsent(peer, p -> new BitSet(pieceCount));
            if (!counted.get(piece)) {
                counted.set(piece);
                counts.incrementAndGet(piece);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * The peer sent its whole piece set; pieces is everything it now holds, replacing whatever
     * was counted for it before. Bits at or past the piece count are ignored. The argument is
     * not kept or changed.
     */
    public void replace(P peer, BitSet pieces) {
        BitSet now = (BitSet) pieces.clone();
        if (now.length() > pieceCount) {
            now.clear(pieceCount, now.length());
        }
        lock.lock();
        try {
            BitSet before = countedByPeer.get(peer);
            if (before != null) {
                for (int i = before.nextSetBit(0); i >= 0; i = before.nextSetBit(i + 1)) {
                    if (!now.get(i)) {
                        counts.decrementAndGet(i);
                    }
                }
            }
            for (int i = now.nextSetBit(0); i >= 0; i = now.nextSetBit(i + 1)) {
                if (before == null || !before.get(i)) {
                    counts.incrementAndGet(i);
                }
            }
            if (now.isEmpty()) {
                countedByPeer.remove(peer);
            } else {
                countedByPeer.put(peer, now);
            }
        } finally {
            lock.unlock();
        }
    }

    /** The peer's connection closed. A no-op for a peer that never announced anything. */
    public void remove(P peer) {
        lock.lock();
        try {
            BitSet counted = countedByPeer.remove(peer);
            if (counted != null) {
                for (int i = counted.nextSetBit(0); i >= 0; i = counted.nextSetBit(i + 1)) {
                    counts.decrementAndGet(i);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** How many peers hold the piece; 0 for a piece number the torrent doesn't have. */
    public int countOf(int piece) {
        return piece < 0 || piece >= pieceCount ? 0 : counts.get(piece);
    }

    /** How many peers have something counted - for tests and for checking nothing is left behind. */
    public int peerCount() {
        lock.lock();
        try {
            return countedByPeer.size();
        } finally {
            lock.unlock();
        }
    }
}
