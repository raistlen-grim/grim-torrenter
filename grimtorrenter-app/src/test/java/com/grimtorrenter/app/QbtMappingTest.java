package com.grimtorrenter.app;

import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.torrent.TorrentState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The design doc's mapping tables (design_docs/0107), row by row. */
class QbtMappingTest {

    @Test
    void everyStateMapsToAStateSonarrKnows() {
        assertEquals("queuedDL", QbtMapping.state(TorrentState.STARTING, false, false, 0, 0));
        assertEquals("queuedUP", QbtMapping.state(TorrentState.STARTING, true, false, 0, 0));
        assertEquals("checkingDL", QbtMapping.state(TorrentState.VERIFYING, false, false, 0, 0));
        assertEquals("checkingUP", QbtMapping.state(TorrentState.VERIFYING, true, false, 0, 0));
        assertEquals("downloading", QbtMapping.state(TorrentState.DOWNLOADING, false, false, 1, 0));
        assertEquals("stalledDL", QbtMapping.state(TorrentState.DOWNLOADING, false, false, 0, 5));
        assertEquals("uploading", QbtMapping.state(TorrentState.SEEDING, true, false, 0, 1));
        assertEquals("stalledUP", QbtMapping.state(TorrentState.SEEDING, true, false, 0, 0));
        assertEquals("stoppedDL", QbtMapping.state(TorrentState.STOPPED, false, false, 0, 0));
        assertEquals("stoppedUP", QbtMapping.state(TorrentState.STOPPED, true, false, 0, 0));
        assertEquals("error", QbtMapping.state(TorrentState.ERROR, false, false, 0, 0));
        assertEquals("missingFiles", QbtMapping.state(TorrentState.ERROR, false, true, 0, 0));
        assertEquals("missingFiles", QbtMapping.state(TorrentState.STOPPED, true, true, 0, 0));
        assertEquals("metaDL", QbtMapping.pendingState(false));
        assertEquals("stoppedDL", QbtMapping.pendingState(true));
    }

    @Test
    void limitsMapBothWays() {
        // Out: < 0 inherit -> -2, 0 none -> -1, > 0 as is.
        assertEquals(-2, QbtMapping.ratioLimitOut(-1));
        assertEquals(-1, QbtMapping.ratioLimitOut(0));
        assertEquals(1.5, QbtMapping.ratioLimitOut(1.5));
        assertEquals(-2, QbtMapping.seedingTimeLimitOut(-1));
        assertEquals(-1, QbtMapping.seedingTimeLimitOut(0));
        assertEquals(60, QbtMapping.seedingTimeLimitOut(60));

        // In: -2 inherit, -1 none, 0 (stop when complete) none, > 0 as is, absent empty.
        assertEquals(OptionalDouble.of(-1), QbtMapping.ratioLimitIn("-2"));
        assertEquals(OptionalDouble.of(0), QbtMapping.ratioLimitIn("-1"));
        assertEquals(OptionalDouble.of(0), QbtMapping.ratioLimitIn("0"));
        assertEquals(OptionalDouble.of(1.5), QbtMapping.ratioLimitIn("1.5"));
        assertEquals(OptionalDouble.empty(), QbtMapping.ratioLimitIn(null));
        assertEquals(OptionalLong.of(-1), QbtMapping.seedingTimeLimitIn("-2"));
        assertEquals(OptionalLong.of(0), QbtMapping.seedingTimeLimitIn("-1"));
        assertEquals(OptionalLong.of(0), QbtMapping.seedingTimeLimitIn("0"));
        assertEquals(OptionalLong.of(90), QbtMapping.seedingTimeLimitIn("90"));
        assertEquals(OptionalLong.empty(), QbtMapping.seedingTimeLimitIn(" "));
        assertThrows(NumberFormatException.class, () -> QbtMapping.ratioLimitIn("lots"));
        assertThrows(NumberFormatException.class, () -> QbtMapping.ratioLimitIn("NaN"));
        assertTrue(QbtMapping.isStopWhenComplete("0"));
        assertFalse(QbtMapping.isStopWhenComplete("-1"));
    }

    @Test
    void filtersMatchQbittorrentsGroups() {
        assertTrue(QbtMapping.matchesFilter(null, "error", 0, 0));
        assertTrue(QbtMapping.matchesFilter("all", "stoppedUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("unknown-filter", "stoppedUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("downloading", "metaDL", 0, 0));
        assertTrue(QbtMapping.matchesFilter("downloading", "stoppedDL", 0, 0));
        assertFalse(QbtMapping.matchesFilter("downloading", "stalledUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("seeding", "stalledUP", 0, 0));
        assertFalse(QbtMapping.matchesFilter("seeding", "stoppedUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("completed", "stoppedUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("completed", "uploading", 0, 1));
        assertFalse(QbtMapping.matchesFilter("completed", "downloading", 1, 0));
        assertTrue(QbtMapping.matchesFilter("paused", "stoppedDL", 0, 0));
        assertTrue(QbtMapping.matchesFilter("stopped", "stoppedUP", 0, 0));
        assertFalse(QbtMapping.matchesFilter("running", "stoppedUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("resumed", "stalledDL", 0, 0));
        assertTrue(QbtMapping.matchesFilter("active", "uploading", 0, 1));
        assertFalse(QbtMapping.matchesFilter("active", "stalledUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("inactive", "stalledUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("stalled_downloading", "stalledDL", 0, 0));
        assertTrue(QbtMapping.matchesFilter("checking", "checkingUP", 0, 0));
        assertTrue(QbtMapping.matchesFilter("errored", "missingFiles", 0, 0));
    }

    @Test
    void hashesAreParsedStrictlyAndLowercased() {
        String upper = "ABCDEF0123456789ABCDEF0123456789ABCDEF01";
        String lower = upper.toLowerCase();
        assertEquals(List.of(new InfoHash(lower)), QbtHashes.parse(upper).orElseThrow().hashes());
        assertEquals(List.of(new InfoHash(lower)), QbtHashes.parse(lower + "|" + upper).orElseThrow().hashes());
        assertTrue(QbtHashes.parse("all").orElseThrow().all());
        assertTrue(QbtHashes.parse(null).isEmpty());
        assertTrue(QbtHashes.parse("").isEmpty());
        assertTrue(QbtHashes.parse(lower + "|nope").isEmpty());
        assertTrue(QbtHashes.parse("g".repeat(40)).isEmpty());
        String tooMany = String.join("|", java.util.Collections.nCopies(QbtHashes.MAX_HASHES + 1, lower));
        assertTrue(QbtHashes.parse(tooMany).isEmpty());
    }

    @Test
    void tagListsAreTrimmedAndDeduplicatedIgnoringCase() {
        assertEquals(List.of("a", "B"), QbtLabels.splitTags(" a, ,B,A ,b"));
        assertEquals(List.of(), QbtLabels.splitTags(null));
    }
}
