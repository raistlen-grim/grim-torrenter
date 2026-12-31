package com.grimtorrenter.engine.piece;

import java.util.OptionalInt;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

/**
 * Among the pieces the peer can serve, in this order (design_docs/0117):
 *
 * <ol>
 *   <li>highest file-priority tier first, never an unwanted piece (design_docs/0075) - rarity
 *       never overrides what the user asked for;
 *   <li>a piece already started (a block received or in flight) before a new one, so
 *       connections finish pieces rather than each opening its own;
 *   <li>the fewest connected peers holding it;
 *   <li>ties broken at random, so peers that see the same counts don't all pick the same piece.
 * </ol>
 *
 * <p>Until {@link #RANDOM_FIRST_PIECES} pieces are complete, rule 3 is skipped: a rare piece is
 * held by few (often slow) peers, and with no complete piece there is nothing to upload.
 *
 * <p>One pass over the incomplete pieces, no allocation; the random tie-break is a reservoir of
 * one. Holds no state of its own, so one instance is safe to call from any thread.
 */
public final class RarestFirstPieceSelectionStrategy implements PieceSelectionStrategy {

    public static final int RANDOM_FIRST_PIECES = 4;

    private final IntUnaryOperator holdersOf;
    private final IntUnaryOperator randomBelow;

    /**
     * @param holdersOf how many connected peers hold a piece - PieceAvailability.countOf() in
     *     TorrentSession. Read once per candidate piece, under PieceManager's lock, so it must
     *     not block.
     */
    public RarestFirstPieceSelectionStrategy(IntUnaryOperator holdersOf) {
        this(holdersOf, bound -> ThreadLocalRandom.current().nextInt(bound));
    }

    /** @param randomBelow a random int in [0, bound) for the bound it is given; fixed in tests. */
    public RarestFirstPieceSelectionStrategy(IntUnaryOperator holdersOf, IntUnaryOperator randomBelow) {
        this.holdersOf = holdersOf;
        this.randomBelow = randomBelow;
    }

    @Override
    public OptionalInt selectNextPiece(PieceManager manager, IntPredicate peerCanServe, IntPredicate inFlight) {
        boolean byRarity = manager.completedCountUnderLock() >= RANDOM_FIRST_PIECES;
        int best = -1;
        int bestTier = 0;
        boolean bestStarted = false;
        int bestHolders = 0;
        int ties = 0;
        for (int i = manager.nextIncompletePiece(0); i < manager.pieceCount(); i = manager.nextIncompletePiece(i + 1)) {
            int tier = manager.tierUnderLock(i);
            if (tier == 0 || tier < bestTier || !peerCanServe.test(i)) {
                continue;
            }
            boolean started = manager.startedUnderLock(i) || inFlight.test(i);
            int holders = byRarity ? holdersOf.applyAsInt(i) : 0;
            boolean better;
            if (best < 0 || tier > bestTier) {
                better = true;
            } else if (started != bestStarted) {
                better = started;
            } else {
                better = holders < bestHolders;
            }
            if (better) {
                best = i;
                bestTier = tier;
                bestStarted = started;
                bestHolders = holders;
                ties = 1;
            } else if (started == bestStarted && holders == bestHolders) {
                // As good as the best so far: the n-th equal candidate replaces it one time in n,
                // which leaves every one of them equally likely by the end.
                ties++;
                if (randomBelow.applyAsInt(ties) == 0) {
                    best = i;
                }
            }
        }
        return best < 0 ? OptionalInt.empty() : OptionalInt.of(best);
    }
}
