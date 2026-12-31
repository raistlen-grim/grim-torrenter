package com.grimtorrenter.app;

import com.grimtorrenter.app.AttentionAcknowledgements.Acknowledged;
import com.grimtorrenter.app.AttentionService.Completion;
import com.grimtorrenter.app.AttentionService.CutOff;
import com.grimtorrenter.app.AttentionService.Observed;
import com.grimtorrenter.app.AttentionService.TorrentFacts;
import com.grimtorrenter.app.AttentionView.Item;
import com.grimtorrenter.app.AttentionView.Kind;
import com.grimtorrenter.app.AttentionView.Level;
import com.grimtorrenter.app.HealthService.TrackerSummary;
import com.grimtorrenter.app.HealthView.Check;
import com.grimtorrenter.app.HealthView.Group;
import com.grimtorrenter.app.HealthView.State;
import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.torrent.AddedVia;
import com.grimtorrenter.engine.torrent.Eta;
import com.grimtorrenter.engine.torrent.EtaStatus;
import com.grimtorrenter.engine.torrent.TorrentState;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    // ---- design_docs/0115: the engine cut off from the network ----

    private static final long CUT_OFF_LIMIT = AttentionService.CUT_OFF_AFTER_MILLIS;
    private static final TrackerSummary NONE_ANSWERING = new TrackerSummary(10, 10, false);

    @Test
    void cutOffStartsWhenEveryTrackerFailsAndNoPeerIsConnectedAndKeepsItsStartTime() {
        CutOff first = CutOff.next(null, NONE_ANSWERING, 0, 1_000);
        CutOff later = CutOff.next(first, new TrackerSummary(8, 8, true), 0, 31_000);

        assertEquals(new CutOff(1_000, 10, false), first);
        // Since is the start of the run; what was seen is the latest.
        assertEquals(new CutOff(1_000, 8, true), later);
    }

    @Test
    void aConnectedPeerOrAnAnsweringTrackerEndsTheRun() {
        CutOff running = new CutOff(1_000, 10, false);

        // Dead trackers while DHT still finds peers is normal, and is not "cut off".
        assertNull(CutOff.next(running, NONE_ANSWERING, 1, 31_000));
        assertNull(CutOff.next(running, new TrackerSummary(10, 9, false), 0, 31_000));
        // One tracker alone can't be told from a dead tracker - the health check's own rule.
        assertNull(CutOff.next(running, new TrackerSummary(1, 1, true), 0, 31_000));
        assertNull(CutOff.next(running, new TrackerSummary(0, 0, false), 0, 31_000));
    }

    @Test
    void cutOffIsRaisedOnlyAfterTheWholeLimitAndThenComesFirst() {
        TorrentFacts failed = new TorrentFacts("aa", "Sintel", TorrentState.ERROR, "boom", false, 0,
                new Observed(TorrentState.ERROR, 0, NOW - 5, NOW - 5), () -> null);
        CutOff justUnder = new CutOff(NOW - CUT_OFF_LIMIT + 1, 10, true);
        CutOff atLimit = new CutOff(NOW - CUT_OFF_LIMIT, 10, true);

        assertEquals(List.of("TORRENT_ERROR:aa"),
                AttentionService.evaluate(List.of(failed), HEALTHY, justUnder, NOW).stream().map(Item::id).toList());

        List<Item> items = AttentionService.evaluate(List.of(failed), HEALTHY, atLimit, NOW);
        assertEquals(List.of("CUT_OFF", "TORRENT_ERROR:aa"), items.stream().map(Item::id).toList());
        Item item = items.get(0);
        assertEquals(Kind.CUT_OFF, item.kind());
        assertEquals(NOW - CUT_OFF_LIMIT, item.sinceEpochMillis());
        assertEquals(10, item.trackersInUse());
        assertTrue(item.namesNotResolving());
        assertFalse(item.dismissible());
    }

    @Test
    void everyItemSoFarIsAProblemAndTheViewCountsThem() {
        List<Item> items = AttentionService.evaluate(List.of(), health(new Check("config", State.FAILED, "broken")),
                new CutOff(NOW - CUT_OFF_LIMIT, 4, false), NOW);

        AttentionView view = AttentionView.of(items);

        assertTrue(items.stream().allMatch(item -> item.level() == Level.PROBLEM));
        assertEquals(2, view.problemCount());
        assertEquals(0, view.noticeCount());
    }

    // ---- design_docs/0115: finished downloads ----

    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final Acknowledged NOTHING_SEEN = new Acknowledged(0, Map.of());

    private static TorrentFacts completed(String hash, TorrentState state, long completedAt, Double ratioLimit,
                                           Long timeLimitMinutes) {
        return completed(hash, state, completedAt, ratioLimit, timeLimitMinutes, AddedVia.REST_API);
    }

    private static TorrentFacts completed(String hash, TorrentState state, long completedAt, Double ratioLimit,
                                           Long timeLimitMinutes, AddedVia addedVia) {
        return new TorrentFacts(hash, "name-" + hash, state, null, false, 0, null, () -> null,
                new Completion(completedAt, ratioLimit, timeLimitMinutes, 4096,
                        new ShownPaths.ShownPath("name-" + hash, true), addedVia));
    }

    private static List<String> ids(List<Item> items) {
        return items.stream().map(Item::id).toList();
    }

    @Test
    void aFinishedDownloadIsADismissibleNoticeSayingWhatItIsDoingNow() {
        TorrentFacts done = completed("aa", TorrentState.SEEDING, NOW - 5_000, 2.0, null);

        List<Item> items = AttentionService.evaluate(List.of(done), HEALTHY, null, NOTHING_SEEN, NOW);

        assertEquals(1, items.size());
        Item item = items.get(0);
        assertEquals("FINISHED:aa", item.id());
        assertEquals(Level.NOTICE, item.level());
        assertTrue(item.dismissible());
        assertEquals(NOW - 5_000, item.sinceEpochMillis());
        assertTrue(item.seeding());
        assertEquals(2.0, item.seedRatioLimit());
        assertNull(item.seedTimeLimitMinutes());
        assertEquals(4096, item.uploadedBytes());
        assertEquals("name-aa", item.path());
        assertTrue(item.pathInDownloadsFolder());
    }

    @Test
    void whatFinishedBeforeTheSeenThroughTimeOrWasDismissedIsNotRaised() {
        List<TorrentFacts> torrents = List.of(
                completed("before", TorrentState.SEEDING, NOW - 100, null, null),
                completed("dismissed", TorrentState.SEEDING, NOW - 10, null, null),
                completed("new", TorrentState.SEEDING, NOW - 5, null, null));
        Acknowledged acknowledged = new Acknowledged(NOW - 50, Map.of("FINISHED:dismissed", NOW - 1));

        assertEquals(List.of("FINISHED:new"),
                ids(AttentionService.evaluate(torrents, HEALTHY, null, acknowledged, NOW)));
        // The list a dismissal is checked and pruned against still has the dismissed one.
        assertEquals(List.of("FINISHED:new", "FINISHED:dismissed"),
                ids(AttentionService.finished(torrents, acknowledged.noticesSeenThroughMillis(), false, NOW)));
    }

    @Test
    void aNoticeExpiresAfterTheRetentionUnlessItIsStillSeedingWithNoLimit() {
        long old = NOW - 8 * DAY;
        List<TorrentFacts> torrents = List.of(
                completed("seeding-unlimited", TorrentState.SEEDING, old, null, null),
                completed("seeding-limited", TorrentState.SEEDING, old, null, 600L),
                completed("stopped-unlimited", TorrentState.STOPPED, old, null, null),
                completed("stopped-recent", TorrentState.STOPPED, NOW - 6 * DAY, null, null));

        assertEquals(List.of("FINISHED:stopped-recent", "FINISHED:seeding-unlimited"),
                ids(AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW)));
    }

    @Test
    void aTorrentThatNeverCompletedOrIsInErrorRaisesNoNotice() {
        List<TorrentFacts> torrents = List.of(
                downloading("still-going", NOW, EtaStatus.ESTIMATE, 0),
                completed("broken", TorrentState.ERROR, NOW - 5, null, null));

        List<Item> items = AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW);

        assertEquals(List.of("TORRENT_ERROR:broken"), ids(items));
    }

    @Test
    void noticesFollowProblemsNewestFirstAndAreCountedApart() {
        List<TorrentFacts> torrents = List.of(
                completed("older", TorrentState.SEEDING, NOW - 900, null, null),
                new TorrentFacts("err", "e", TorrentState.ERROR, "x", false, 0, null, () -> null),
                completed("newer", TorrentState.SEEDING, NOW - 100, null, null));

        AttentionView view = AttentionView.of(
                AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW));

        assertEquals(List.of("TORRENT_ERROR:err", "FINISHED:newer", "FINISHED:older"), ids(view.items()));
        assertEquals(1, view.problemCount());
        assertEquals(2, view.noticeCount());
        assertEquals(0, view.moreFinished());
        assertEquals(AttentionService.NOTICE_RETENTION_DAYS, view.noticeRetentionDays());
    }

    @Test
    void onlyTheNewestNoticesAreSentAndTheRestAreCounted() {
        List<TorrentFacts> torrents = new ArrayList<>();
        int total = AttentionView.MAX_NOTICES + 3;
        for (int i = 0; i < total; i++) {
            torrents.add(completed("t" + i, TorrentState.SEEDING, NOW - 1_000 + i, null, null));
        }

        AttentionView view = AttentionView.of(
                AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW));

        assertEquals(AttentionView.MAX_NOTICES, view.items().size());
        assertEquals("FINISHED:t" + (total - 1), view.items().get(0).id());
        assertEquals(total, view.noticeCount());
        assertEquals(3, view.moreFinished());
    }

    @Test
    void theSettingLeavesOutOnlyWhatAnotherAppAskedForAndOnlyItsNotice() {
        List<TorrentFacts> torrents = List.of(
                completed("other-app", TorrentState.SEEDING, NOW - 40, null, null, AddedVia.QBITTORRENT_API),
                completed("watched", TorrentState.SEEDING, NOW - 30, null, null, AddedVia.WATCH_FOLDER),
                completed("unknown", TorrentState.SEEDING, NOW - 20, null, null, null),
                completed("mine", TorrentState.SEEDING, NOW - 10, null, null, AddedVia.REST_API),
                completed("other-app-broken", TorrentState.ERROR, NOW - 5, null, null, AddedVia.QBITTORRENT_API));

        // Off, the default: everything is shown.
        assertEquals(List.of("TORRENT_ERROR:other-app-broken", "FINISHED:mine", "FINISHED:unknown",
                        "FINISHED:watched", "FINISHED:other-app"),
                ids(AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, false, NOW)));
        // On: the other app's finished download goes, its problem stays.
        assertEquals(List.of("TORRENT_ERROR:other-app-broken", "FINISHED:mine", "FINISHED:unknown",
                        "FINISHED:watched"),
                ids(AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, true, NOW)));
    }

    /** Every torrent is checked after a restart. A finished one says so instead of "not
     * seeding", and an old one that was seeding with no limit is not dropped meanwhile - which
     * would also let the pruning pass forget its dismissal. */
    @Test
    void aFinishedTorrentBeingCheckedSaysSoAndKeepsItsPlace() {
        List<TorrentFacts> torrents = List.of(
                completed("old-unlimited", TorrentState.VERIFYING, NOW - 8 * DAY, null, null),
                completed("old-limited", TorrentState.VERIFYING, NOW - 8 * DAY, 2.0, null),
                completed("recent", TorrentState.VERIFYING, NOW - 10, 2.0, null));

        List<Item> items = AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW);

        assertEquals(List.of("FINISHED:recent", "FINISHED:old-unlimited"), ids(items));
        assertTrue(items.get(0).checking());
        assertFalse(items.get(0).seeding());
    }

    /** The few seconds after the check, while trackers are contacted: the same, as "starting". */
    @Test
    void aFinishedTorrentThatIsStartingSaysSoAndKeepsItsPlace() {
        List<TorrentFacts> torrents = List.of(
                completed("old-unlimited", TorrentState.STARTING, NOW - 8 * DAY, null, null),
                completed("recent", TorrentState.STARTING, NOW - 10, 2.0, null));

        List<Item> items = AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, NOW);

        assertEquals(List.of("FINISHED:recent", "FINISHED:old-unlimited"), ids(items));
        assertTrue(items.get(0).starting());
        assertFalse(items.get(0).checking());
        assertFalse(items.get(0).seeding());
    }

    // ---- design_docs/0116: added and never arrived ----

    private static LibraryEvent magnetFailed(String infoHash, long at) {
        return new LibraryEvent(Instant.ofEpochMilli(at), EventType.MAGNET_ADD_FAILED, infoHash, null,
                "No peer had the details");
    }

    private static LibraryEvent watchFailed(String filename, long at) {
        return new LibraryEvent(Instant.ofEpochMilli(at), EventType.WATCH_FOLDER_ADD_FAILED, null, null,
                "Watch folder: could not add " + filename);
    }

    @Test
    void aFailedAddIsADismissibleProblemCarryingWhatHappened() {
        LibraryEvent event = magnetFailed("aa", NOW - 60_000);

        List<Item> items = AttentionService.evaluate(List.of(), HEALTHY, null, NOTHING_SEEN, false,
                List.of(event), NOW);

        assertEquals(1, items.size());
        Item item = items.get(0);
        assertEquals(AttentionService.failedAddId(event), item.id());
        assertEquals(AttentionView.Kind.ADD_FAILED, item.kind());
        assertEquals(Level.PROBLEM, item.level());
        assertTrue(item.dismissible());
        assertEquals(NOW - 60_000, item.sinceEpochMillis());
        assertEquals("aa", item.infoHash());
        assertEquals("MAGNET", item.reason());
        assertEquals("No peer had the details", item.message());
        assertEquals(1, AttentionView.of(items).problemCount());
    }

    @Test
    void failedAddsComeAfterTheOtherProblemsNewestFirstAndBeforeNotices() {
        List<TorrentFacts> torrents = List.of(
                new TorrentFacts("err", "e", TorrentState.ERROR, "x", false, 0, null, () -> null),
                completed("done", TorrentState.SEEDING, NOW - 10, null, null));
        LibraryEvent older = watchFailed("a.torrent", NOW - 900);
        LibraryEvent newer = magnetFailed("bb", NOW - 100);

        List<Item> items = AttentionService.evaluate(torrents, HEALTHY, null, NOTHING_SEEN, false,
                List.of(newer, older), NOW);

        assertEquals(List.of("TORRENT_ERROR:err", AttentionService.failedAddId(newer),
                AttentionService.failedAddId(older), "FINISHED:done"), ids(items));
        assertEquals("WATCH_FOLDER", items.get(2).reason());
        assertNull(items.get(2).infoHash());
    }

    @Test
    void aFailedAddGoesWhenSeenDismissedExpiredOrTheMagnetArrivedAfterAll() {
        LibraryEvent seen = watchFailed("seen.torrent", NOW - 5_000);
        LibraryEvent dismissed = watchFailed("dismissed.torrent", NOW - 400);
        LibraryEvent expired = watchFailed("expired.torrent", NOW - 8 * DAY);
        LibraryEvent arrived = magnetFailed("arrived", NOW - 300);
        LibraryEvent repeatNewer = magnetFailed("twice", NOW - 200);
        LibraryEvent repeatOlder = magnetFailed("twice", NOW - 250);
        LibraryEvent kept = watchFailed("kept.torrent", NOW - 100);
        List<LibraryEvent> events = List.of(kept, repeatNewer, repeatOlder, arrived, dismissed, seen, expired);
        List<TorrentFacts> torrents = List.of(downloading("arrived", NOW, EtaStatus.ESTIMATE, 0));
        // Failed adds seen through NOW - 1000; notices not at all - the two are independent.
        Acknowledged acknowledged = new Acknowledged(0,
                Map.of(AttentionService.failedAddId(dismissed), NOW - 1), NOW - 1_000);

        assertEquals(List.of(AttentionService.failedAddId(kept), AttentionService.failedAddId(repeatNewer)),
                ids(AttentionService.evaluate(torrents, HEALTHY, null, acknowledged, false, events, NOW)));
        // What a dismissal is checked and pruned against still has the dismissed one.
        assertEquals(List.of(AttentionService.failedAddId(kept), AttentionService.failedAddId(repeatNewer),
                        AttentionService.failedAddId(dismissed)),
                ids(AttentionService.failedAdds(events, torrents, acknowledged.failedAddsSeenThrough(), NOW)));
    }
}
