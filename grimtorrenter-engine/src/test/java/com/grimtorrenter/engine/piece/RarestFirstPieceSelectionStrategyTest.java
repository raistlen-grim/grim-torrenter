package com.grimtorrenter.engine.piece;

import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.metainfo.MultiFileTorrent;
import com.grimtorrenter.engine.metainfo.PieceHashes;
import com.grimtorrenter.engine.metainfo.TorrentFile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** design_docs/0117. */
class RarestFirstPieceSelectionStrategyTest {

    private static final int PIECE_LENGTH = 10;
    private static final int PIECES = 8;

    /** With these, the first of several equal candidates always wins, or the last always does. */
    private static final IntUnaryOperator FIRST_OF_TIES = bound -> bound - 1;
    private static final IntUnaryOperator LAST_OF_TIES = bound -> 0;

    private static final IntPredicate EVERY_PIECE = piece -> true;
    private static final IntPredicate NOTHING_IN_FLIGHT = piece -> false;

    private static byte[] pieceBytes(int index) {
        byte[] b = new byte[PIECE_LENGTH];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (index * 31 + i);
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

    /*
     * Three files back to back, pieceLength 10, total 80 -> 8 pieces, none shared:
     *   A: bytes 0-39  -> pieces 0-3
     *   B: bytes 40-59 -> pieces 4, 5
     *   C: bytes 60-79 -> pieces 6, 7
     */
    private static MultiFileTorrent metadata() {
        ByteArrayOutputStream hashes = new ByteArrayOutputStream();
        for (int i = 0; i < PIECES; i++) {
            hashes.writeBytes(sha1(pieceBytes(i)));
        }
        byte[] infoHash = new byte[20];
        infoHash[0] = 17;
        return new MultiFileTorrent("t",
                List.of(new TorrentFile(List.of("a"), 40), new TorrentFile(List.of("b"), 20),
                        new TorrentFile(List.of("c"), 20)),
                PIECE_LENGTH, new PieceHashes(hashes.toByteArray()), InfoHash.of(infoHash), null, List.of());
    }

    private static PieceManager manager(IntUnaryOperator holdersOf, IntUnaryOperator randomBelow,
                                        FilePriority a, FilePriority b, FilePriority c) {
        return new PieceManager(metadata(), new RarestFirstPieceSelectionStrategy(holdersOf, randomBelow),
                new FilePriorities(List.of(a, b, c)));
    }

    private static PieceManager manager(IntUnaryOperator holdersOf, IntUnaryOperator randomBelow) {
        return manager(holdersOf, randomBelow, FilePriority.MEDIUM, FilePriority.MEDIUM, FilePriority.MEDIUM);
    }

    /** Completes pieces 0-3 (all of file A), which takes selection past the random first pieces. */
    private static void completeFirstFour(PieceManager manager) {
        for (int i = 0; i < RarestFirstPieceSelectionStrategy.RANDOM_FIRST_PIECES; i++) {
            assertTrue(manager.verify(i, pieceBytes(i)));
        }
    }

    private static IntUnaryOperator holders(int... byPiece) {
        return piece -> byPiece[piece];
    }

    @Test
    void theRarestPieceIsChosen() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 3, 1, 2, 3), FIRST_OF_TIES);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(5), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void theRarestPieceThePeerCanServeIsChosen() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 3, 1, 2, 3), FIRST_OF_TIES);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(6), manager.selectNextPiece(piece -> piece != 5, NOTHING_IN_FLIGHT));
    }

    @Test
    void aCompletePieceIsNeverChosenHoweverRare() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 0, 5, 5, 5), FIRST_OF_TIES);
        completeFirstFour(manager);
        assertTrue(manager.verify(4, pieceBytes(4)));

        assertEquals(OptionalInt.of(5), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void filePriorityBeatsRarity() {
        // Piece 4 (MEDIUM) has one holder; the HIGH pieces 6 and 7 have five and four.
        PieceManager manager = manager(holders(0, 0, 0, 0, 1, 9, 5, 4), FIRST_OF_TIES,
                FilePriority.MEDIUM, FilePriority.MEDIUM, FilePriority.HIGH);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(7), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void aLowerTierIsUsedOnceThePeerHasNothingInAHigherOne() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 9, 2, 1, 1), FIRST_OF_TIES,
                FilePriority.MEDIUM, FilePriority.LOW, FilePriority.HIGH);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(5), manager.selectNextPiece(piece -> piece < 6, NOTHING_IN_FLIGHT));
    }

    @Test
    void anUnwantedPieceIsNeverChosen() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 1, 1, 5, 5), FIRST_OF_TIES,
                FilePriority.MEDIUM, FilePriority.SKIP, FilePriority.MEDIUM);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(6), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
        assertEquals(OptionalInt.empty(), manager.selectNextPiece(piece -> piece == 4 || piece == 5, NOTHING_IN_FLIGHT));
    }

    @Test
    void aPieceWithAReceivedBlockBeatsARarerNewOne() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 3, 1, 9, 3), FIRST_OF_TIES);
        completeFirstFour(manager);
        manager.markBlockReceived(6, 0);

        assertEquals(OptionalInt.of(6), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void aPieceWithABlockInFlightBeatsARarerNewOne() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 3, 1, 9, 3), FIRST_OF_TIES);
        completeFirstFour(manager);

        assertEquals(OptionalInt.of(7), manager.selectNextPiece(EVERY_PIECE, piece -> piece == 7));
    }

    @Test
    void amongStartedPiecesTheRarestIsChosen() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 1, 6, 4, 5), FIRST_OF_TIES);
        completeFirstFour(manager);
        manager.markBlockReceived(5, 0);

        assertEquals(OptionalInt.of(6), manager.selectNextPiece(EVERY_PIECE, piece -> piece == 6 || piece == 7));
    }

    @Test
    void aStartedPieceDoesNotBeatAHigherTier() {
        PieceManager manager = manager(holders(0, 0, 0, 0, 1, 1, 5, 5), FIRST_OF_TIES,
                FilePriority.MEDIUM, FilePriority.MEDIUM, FilePriority.HIGH);
        completeFirstFour(manager);
        manager.markBlockReceived(4, 0);

        assertEquals(OptionalInt.of(6), manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void equallyRarePiecesAreChosenBetweenAtRandom() {
        int[] counts = {0, 0, 0, 0, 2, 2, 5, 2};
        PieceManager first = manager(holders(counts), FIRST_OF_TIES);
        PieceManager last = manager(holders(counts), LAST_OF_TIES);
        completeFirstFour(first);
        completeFirstFour(last);

        assertEquals(OptionalInt.of(4), first.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
        assertEquals(OptionalInt.of(7), last.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void theRandomChoiceIsOnlyEverAmongTheEquallyGoodPieces() {
        int[] counts = {0, 0, 0, 0, 2, 2, 5, 2};
        PieceManager manager = new PieceManager(metadata(), new RarestFirstPieceSelectionStrategy(holders(counts)));
        completeFirstFour(manager);

        Set<Integer> chosen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            chosen.add(manager.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT).orElseThrow());
        }

        // Each of the three is missed by 500 picks with probability (2/3)^500.
        assertEquals(Set.of(4, 5, 7), chosen);
    }

    @Test
    void untilFourPiecesAreCompleteRarityIsIgnored() {
        // Piece 7 is far the rarest, but every piece counts as equal for now.
        int[] counts = {9, 9, 9, 9, 9, 9, 9, 1};
        PieceManager first = manager(holders(counts), FIRST_OF_TIES);
        PieceManager last = manager(holders(counts), LAST_OF_TIES);
        for (int i = 4; i < 7; i++) {
            assertTrue(first.verify(i, pieceBytes(i)));
        }

        assertEquals(OptionalInt.of(0), first.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
        assertEquals(OptionalInt.of(7), last.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));

        // The fourth complete piece switches rarity on.
        assertTrue(first.verify(0, pieceBytes(0)));
        assertEquals(OptionalInt.of(7), first.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void untilFourPiecesAreCompleteTierAndStartedStillApply() {
        int[] counts = {1, 1, 1, 1, 1, 1, 9, 9};
        PieceManager byTier = manager(holders(counts), FIRST_OF_TIES,
                FilePriority.MEDIUM, FilePriority.MEDIUM, FilePriority.HIGH);
        PieceManager byStarted = manager(holders(counts), FIRST_OF_TIES);
        byStarted.markBlockReceived(5, 0);

        assertEquals(OptionalInt.of(6), byTier.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
        assertEquals(OptionalInt.of(5), byStarted.selectNextPiece(EVERY_PIECE, NOTHING_IN_FLIGHT));
    }

    @Test
    void nothingIsChosenWhenThePeerCanServeNothing() {
        PieceManager manager = manager(holders(1, 1, 1, 1, 1, 1, 1, 1), FIRST_OF_TIES);

        assertEquals(OptionalInt.empty(), manager.selectNextPiece(piece -> false, NOTHING_IN_FLIGHT));
    }
}
