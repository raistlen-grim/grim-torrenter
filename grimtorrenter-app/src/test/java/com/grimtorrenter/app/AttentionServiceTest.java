package com.grimtorrenter.app;

import com.grimtorrenter.app.AttentionService.Observed;
import com.grimtorrenter.app.AttentionService.TorrentFacts;
import com.grimtorrenter.app.AttentionView.Item;
import com.grimtorrenter.app.AttentionView.Kind;
import com.grimtorrenter.app.HealthView.Check;
import com.grimtorrenter.app.HealthView.Group;
import com.grimtorrenter.app.HealthView.State;
import com.grimtorrenter.engine.torrent.Eta;
import com.grimtorrenter.engine.torrent.EtaStatus;
import com.grimtorrenter.engine.torrent.TorrentState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The attention list's rules, without booting the app - design_docs/0110. */
class AttentionServiceTest {

    private static final long NOW = 10_000_000_000L;
    private static final long LIMIT = AttentionService.NOT_PROGRESSING_AFTER_MILLIS;
    private static final HealthView HEALTHY = HealthView.of(List.of());

    private static TorrentFacts downloading(String hash, long progressSince, EtaStatus status, int unavailable) {
        return new TorrentFacts(hash, "name-" + hash, TorrentState.DOWNLOADING, null, false, 4,
                new Observed(TorrentState.DOWNLOADING, 10, progressSince, progressSince),
                () -> new Eta(null, status, unavailable));
    }

    private static HealthView health(Check... checks) {
        return HealthView.of(List.of(new Group("storage", List.of(checks))));
    }

    @Test
    void aTorrentInErrorIsRaisedWithItsMessageAndWhenItBegan() {
        TorrentFacts failed = new TorrentFacts("aa", "Sintel", TorrentState.ERROR, "Files are missing", true, 0,
                new Observed(TorrentState.ERROR, 10, NOW - 5_000, NOW - 5_000), () -> {
                    throw new AssertionError("an errored torrent needs no ETA");
                });

        List<Item> items = AttentionService.evaluate(List.of(failed), HEALTHY, NOW);

        assertEquals(1, items.size());
        Item item = items.get(0);
        assertEquals(Kind.TORRENT_ERROR, item.kind());
        assertEquals("TORRENT_ERROR:aa", item.id());
        assertEquals("Files are missing", item.message());
        assertTrue(item.missingFiles());
        assertEquals(NOW - 5_000, item.sinceEpochMillis());
    }

    @Test
    void aTorrentInErrorNotYetObservedIsStillRaisedWithSinceUnknown() {
        TorrentFacts failed = new TorrentFacts("aa", "Sintel", TorrentState.ERROR, "boom", false, 0, null, () -> null);

        assertEquals(0, AttentionService.evaluate(List.of(failed), HEALTHY, NOW).get(0).sinceEpochMillis());
    }

    @Test
    void aDownloadIsRaisedOnlyOnceItHasGoneTheWholeLimitWithoutAPiece() {
        TorrentFacts justUnder = downloading("aa", NOW - LIMIT + 1, EtaStatus.STALLED, 0);
        TorrentFacts atLimit = downloading("bb", NOW - LIMIT, EtaStatus.UNAVAILABLE, 37);

        List<Item> items = AttentionService.evaluate(List.of(justUnder, atLimit), HEALTHY, NOW);

        assertEquals(1, items.size());
        Item item = items.get(0);
        assertEquals(Kind.NOT_PROGRESSING, item.kind());
        assertEquals("bb", item.infoHash());
        assertEquals("UNAVAILABLE", item.reason());
        assertEquals(37, item.unavailablePieces());
        assertEquals(4, item.connectedPeers());
        assertEquals(NOW - LIMIT, item.sinceEpochMillis());
    }

    @Test
    void aSlowDownloadWithAnEstimateIsNotRaised() {
        TorrentFacts slow = new TorrentFacts("aa", "big", TorrentState.DOWNLOADING, null, false, 2,
                new Observed(TorrentState.DOWNLOADING, 10, NOW - 2 * LIMIT, NOW - 2 * LIMIT),
                () -> new Eta(90_000L, EtaStatus.ESTIMATE, 0));

        assertTrue(AttentionService.evaluate(List.of(slow), HEALTHY, NOW).isEmpty());
    }

    @Test
    void theEtaIsNotWorkedOutForADownloadStillInsideTheLimit() {
        TorrentFacts fresh = new TorrentFacts("aa", "new", TorrentState.DOWNLOADING, null, false, 0,
                new Observed(TorrentState.DOWNLOADING, 0, NOW - 1_000, NOW - 1_000), () -> {
                    throw new AssertionError("no ETA needed yet");
                });

        assertTrue(AttentionService.evaluate(List.of(fresh), HEALTHY, NOW).isEmpty());
    }

    @Test
    void seedingPausedAndUnobservedTorrentsAreNeverRaised() {
        Observed old = new Observed(TorrentState.SEEDING, 10, NOW - 9 * LIMIT, NOW - 9 * LIMIT);
        List<TorrentFacts> torrents = List.of(
                new TorrentFacts("aa", "seed", TorrentState.SEEDING, null, false, 0, old, () -> null),
                new TorrentFacts("bb", "paused", TorrentState.STOPPED, null, false, 0, old, () -> null),
                new TorrentFacts("cc", "just added", TorrentState.DOWNLOADING, null, false, 0, null, () -> null));

        assertTrue(AttentionService.evaluate(torrents, HEALTHY, NOW).isEmpty());
    }

    @Test
    void onlyFailedChecksAndLowFreeSpaceAreRaisedFromTheHealthReport() {
        HealthView report = health(
                new Check("downloads", State.FAILED, "/downloads is not writable"),
                new Check("freeSpace", State.WARNING, "Only 200 MB for downloads"),
                new Check("trackers", State.WARNING, "None of 3 answering"),
                new Check("dht", State.WARNING, "Sparse routing table"),
                new Check("incoming", State.INFO, "None received since start"),
                new Check("config", State.OK, "/config"));

        List<Item> items = AttentionService.evaluate(List.of(), report, NOW);

        assertEquals(List.of("HEALTH:downloads", "HEALTH:freeSpace"), items.stream().map(Item::id).toList());
        assertEquals("/downloads is not writable", items.get(0).message());
        assertEquals("downloads", items.get(0).check());
    }

    @Test
    void errorsComeFirstThenHealthThenStuckDownloadsEachOldestFirst() {
        List<TorrentFacts> torrents = List.of(
                downloading("stuck-new", NOW - LIMIT, EtaStatus.STALLED, 0),
                downloading("stuck-old", NOW - 3 * LIMIT, EtaStatus.NO_PEERS, 0),
                new TorrentFacts("err-new", "e2", TorrentState.ERROR, "x", false, 0,
                        new Observed(TorrentState.ERROR, 0, NOW - 10, NOW - 10), () -> null),
                new TorrentFacts("err-old", "e1", TorrentState.ERROR, "x", false, 0,
                        new Observed(TorrentState.ERROR, 0, NOW - 99, NOW - 99), () -> null));

        List<Item> items = AttentionService.evaluate(torrents,
                health(new Check("config", State.FAILED, "broken")), NOW);

        assertEquals(List.of("TORRENT_ERROR:err-old", "TORRENT_ERROR:err-new", "HEALTH:config",
                "NOT_PROGRESSING:stuck-old", "NOT_PROGRESSING:stuck-new"), items.stream().map(Item::id).toList());
    }

    @Test
    void aStateChangeRestartsBothClocksSoPausedTimeIsNeverCounted() {
        Observed paused = new Observed(TorrentState.STOPPED, 10, 1_000, 1_000);

        Observed resumed = Observed.next(paused, TorrentState.DOWNLOADING, 10, 9_000);

        assertEquals(9_000, resumed.stateSinceMillis());
        assertEquals(9_000, resumed.progressSinceMillis());
    }

    @Test
    void aNewPieceRestartsOnlyTheProgressClock() {
        Observed before = new Observed(TorrentState.DOWNLOADING, 10, 1_000, 2_000);

        Observed after = Observed.next(before, TorrentState.DOWNLOADING, 11, 9_000);

        assertEquals(1_000, after.stateSinceMillis());
        assertEquals(9_000, after.progressSinceMillis());
        assertFalse(after.equals(before));
    }

    @Test
    void nothingChangingKeepsTheSameRecord() {
        Observed before = new Observed(TorrentState.DOWNLOADING, 10, 1_000, 2_000);

        assertSame(before, Observed.next(before, TorrentState.DOWNLOADING, 10, 9_000));
        assertEquals(new Observed(TorrentState.SEEDING, 3, 5, 5), Observed.next(null, TorrentState.SEEDING, 3, 5));
    }
}
