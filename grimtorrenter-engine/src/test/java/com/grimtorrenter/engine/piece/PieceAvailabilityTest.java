package com.grimtorrenter.engine.piece;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

class PieceAvailabilityTest {

    private static final int PIECES = 8;
    private final PieceAvailability<Object> availability = new PieceAvailability<>(PIECES);
    private final Object peerA = new Object();
    private final Object peerB = new Object();
    private final Object peerC = new Object();

    private static BitSet pieces(int... indexes) {
        BitSet set = new BitSet();
        for (int index : indexes) {
            set.set(index);
        }
        return set;
    }

    private void assertCounts(int... expected) {
        for (int piece = 0; piece < expected.length; piece++) {
            assertEquals(expected[piece], availability.countOf(piece), "piece " + piece);
        }
    }

    @Test
    void nothingIsHeldBeforeAnyPeerAnnounces() {
        assertCounts(0, 0, 0, 0, 0, 0, 0, 0);
        assertEquals(0, availability.peerCount());
    }

    @Test
    void haveCountsOncePerPeer() {
        availability.have(peerA, 3);
        availability.have(peerB, 3);
        availability.have(peerB, 5);

        assertCounts(0, 0, 0, 2, 0, 1, 0, 0);
    }

    @Test
    void aRepeatedHaveDoesNotCountTwice() {
        availability.have(peerA, 3);
        availability.have(peerA, 3);
        availability.have(peerA, 3);

        assertEquals(1, availability.countOf(3));
    }

    @Test
    void aHaveForAPieceTheTorrentDoesNotHaveIsIgnored() {
        availability.have(peerA, -1);
        availability.have(peerA, PIECES);
        availability.have(peerA, Integer.MAX_VALUE);

        assertCounts(0, 0, 0, 0, 0, 0, 0, 0);
        assertEquals(0, availability.peerCount());
        assertEquals(0, availability.countOf(-1));
        assertEquals(0, availability.countOf(PIECES));
    }

    @Test
    void aBitfieldCountsEveryPieceInIt() {
        availability.replace(peerA, pieces(0, 1, 7));

        assertCounts(1, 1, 0, 0, 0, 0, 0, 1);
    }

    @Test
    void aSecondBitfieldReplacesTheFirst() {
        availability.replace(peerA, pieces(0, 1, 2));
        availability.replace(peerA, pieces(2, 3));

        assertCounts(0, 0, 1, 1, 0, 0, 0, 0);
    }

    @Test
    void aBitfieldAfterHavesDoesNotCountThosePiecesAgain() {
        availability.have(peerA, 2);
        availability.replace(peerA, pieces(2, 4));

        assertCounts(0, 0, 1, 0, 1, 0, 0, 0);
    }

    @Test
    void aHaveAfterABitfieldThatAlreadyHadThePieceDoesNotCountTwice() {
        availability.replace(peerA, pieces(2, 4));
        availability.have(peerA, 4);
        availability.have(peerA, 5);

        assertCounts(0, 0, 1, 0, 1, 1, 0, 0);
    }

    @Test
    void bitsPastThePieceCountAreIgnored() {
        availability.replace(peerA, pieces(1, PIECES, PIECES + 40));

        assertCounts(0, 1, 0, 0, 0, 0, 0, 0);

        availability.remove(peerA);

        assertCounts(0, 0, 0, 0, 0, 0, 0, 0);
    }

    @Test
    void theCallersBitSetIsNeitherKeptNorChanged() {
        BitSet sent = pieces(1, PIECES + 3);
        availability.replace(peerA, sent);

        assertEquals(pieces(1, PIECES + 3), sent);

        sent.set(2);

        assertEquals(0, availability.countOf(2));
        availability.remove(peerA);
        assertCounts(0, 0, 0, 0, 0, 0, 0, 0);
    }

    @Test
    void removeSubtractsExactlyWhatWasCountedForThatPeer() {
        availability.replace(peerA, pieces(0, 1, 2));
        availability.replace(peerB, pieces(1, 2, 3));
        availability.have(peerA, 6);

        availability.remove(peerA);

        assertCounts(0, 1, 1, 1, 0, 0, 0, 0);
        assertEquals(1, availability.peerCount());
    }

    @Test
    void removingAPeerThatNeverAnnouncedAnythingDoesNothing() {
        availability.have(peerA, 1);

        availability.remove(peerB);
        availability.remove(peerB);

        assertCounts(0, 1, 0, 0, 0, 0, 0, 0);
    }

    @Test
    void removingTwiceDoesNotSubtractTwice() {
        availability.have(peerA, 1);
        availability.have(peerB, 1);

        availability.remove(peerA);
        availability.remove(peerA);

        assertEquals(1, availability.countOf(1));
    }

    @Test
    void anEmptyBitfieldLeavesNothingBehindForThePeer() {
        availability.replace(peerA, pieces(0, 1));
        availability.replace(peerA, pieces());

        assertCounts(0, 0, 0, 0, 0, 0, 0, 0);
        assertEquals(0, availability.peerCount());
    }

    @Test
    void rebuildingFromSeveralPeersAddsThemUp() {
        availability.replace(peerA, pieces(0, 1, 2, 3, 4, 5, 6, 7));
        availability.replace(peerB, pieces(0, 2, 4, 6));
        availability.replace(peerC, pieces(0, 7));

        assertCounts(3, 1, 2, 1, 2, 1, 2, 2);
        assertEquals(3, availability.peerCount());
    }

    @Test
    void peersAreToldApartByIdentityNotEquality() {
        String first = new String("same");
        String second = new String("same");
        PieceAvailability<String> byIdentity = new PieceAvailability<>(PIECES);

        byIdentity.have(first, 1);
        byIdentity.have(second, 1);

        assertEquals(2, byIdentity.countOf(1));
    }
}
