package com.grimtorrenter.app;

import com.grimtorrenter.app.AttentionAcknowledgements.Acknowledged;
import com.grimtorrenter.app.AttentionView.Item;
import com.grimtorrenter.app.HealthView.Check;
import com.grimtorrenter.app.HealthView.Group;
import com.grimtorrenter.app.HealthView.State;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.settings.Settings;
import com.grimtorrenter.engine.settings.SettingsStore;
import com.grimtorrenter.engine.torrent.AddedVia;
import com.grimtorrenter.engine.torrent.Eta;
import com.grimtorrenter.engine.torrent.EtaStatus;
import com.grimtorrenter.engine.torrent.SeedingLimitOverride;
import com.grimtorrenter.engine.torrent.SeedingLimits;
import com.grimtorrenter.engine.torrent.TorrentSession;
import com.grimtorrenter.engine.torrent.TorrentState;
import com.grimtorrenter.engine.tracker.TrackerStatus;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Decides what needs the user's attention (design_docs/0110, 0115): the engine being cut off
 * from the network, torrents in error, health checks that have failed, torrents that have been
 * downloading for a long time without getting anywhere - and, as notices, downloads that have
 * finished. Only outcomes raise an item - a failing tracker or "no incoming connections" never
 * does on its own.
 *
 * <p>"For how long" is observed: every 30 seconds this looks at each torrent and remembers when
 * its state last changed and when its verified piece count last rose. In memory only, one small
 * record per torrent, pruned to the torrents that still exist. After a restart every torrent
 * starts afresh, which can delay an item but never invents one.
 *
 * <p>Finished downloads are not observed or queued: they are worked out from each torrent's own
 * persisted completion time, less what AttentionAcknowledgements says has been dismissed.
 *
 * <p>No locking: the scheduler thread writes the map, request and snapshot threads read it, and
 * a read racing a write at worst sees a "since" one observation old.
 */
@ApplicationScoped
public class AttentionService {

    /** How long a torrent may download without one more verified piece before it is raised. */
    static final long NOT_PROGRESSING_AFTER_MILLIS = 30 * 60 * 1000L;

    /** How long the engine must look cut off, without a break, before it is raised. Long enough
     * for a VPN to reconnect unreported. A constant like the one above (design_docs/0115). */
    static final long CUT_OFF_AFTER_MILLIS = 10 * 60 * 1000L;

    /** How long a finished download stays in the list before it is dropped unasked. Sent to
     * clients with the list, so the page can say so. */
    static final int NOTICE_RETENTION_DAYS = 7;
    private static final long NOTICE_RETENTION_MILLIS = NOTICE_RETENTION_DAYS * 24L * 60 * 60 * 1000;

    /** The health report touches the filesystem, so one report is reused for this long rather
     * than asked for on every 2 second snapshot tick. */
    private static final long HEALTH_TTL_MILLIS = 15_000;

    @Inject
    TorrentEngine torrentEngine;

    @Inject
    HealthService healthService;

    @Inject
    SettingsStore settingsStore;

    @Inject
    ShownPaths shownPaths;

    @Inject
    AttentionAcknowledgements acknowledgements;

    @Inject
    JsonLinesEventStore eventStore;

    /** What the last observation saw of one torrent. */
    record Observed(TorrentState state, int completedPieces, long stateSinceMillis, long progressSinceMillis) {

        /** The next record, given what the torrent looks like now. A state change restarts both
         * clocks, so time spent paused is never counted as time spent not progressing. */
        static Observed next(Observed previous, TorrentState state, int completedPieces, long nowMillis) {
            if (previous == null || previous.state() != state) {
                return new Observed(state, completedPieces, nowMillis, nowMillis);
            }
            if (completedPieces != previous.completedPieces()) {
                return new Observed(state, completedPieces, previous.stateSinceMillis(), nowMillis);
            }
            return previous;
        }
    }

    /**
     * What a finished item says about a torrent that has completed.
     *
     * @param seedRatioLimit       the limit that applies, its own or the global default; null
     *                             for none
     * @param seedTimeLimitMinutes likewise
     * @param addedVia             how the torrent was added; null when that was never recorded
     */
    record Completion(long completedAtEpochMillis, Double seedRatioLimit, Long seedTimeLimitMinutes,
                      long uploadedBytes, ShownPaths.ShownPath path, AddedVia addedVia) {

        boolean unlimited() {
            return seedRatioLimit == null && seedTimeLimitMinutes == null;
        }
    }

    /**
     * One torrent as the rules see it. eta is a supplier because working it out is the only
     * expensive part, and it is needed only for a torrent already past the time limit.
     *
     * @param completion null for a torrent that has never completed
     */
    record TorrentFacts(String infoHash, String name, TorrentState state, String errorMessage,
                        boolean missingFiles, int connectedPeers, Observed observed, Supplier<Eta> eta,
                        Completion completion) {

        /** A torrent that has never completed. */
        TorrentFacts(String infoHash, String name, TorrentState state, String errorMessage,
                     boolean missingFiles, int connectedPeers, Observed observed, Supplier<Eta> eta) {
            this(infoHash, name, state, errorMessage, missingFiles, connectedPeers, observed, eta, null);
        }
    }

    private record CachedHealth(HealthView report, long atMillis) {
    }

    /**
     * The engine looking cut off, and since when. Null whenever the last observation saw a
     * tracker answering, a peer connected, or fewer than two trackers in use.
     */
    record CutOff(long sinceMillis, int trackersInUse, boolean namesNotResolving) {

        /** The next record. "Cut off" is every tracker in use failing and no running torrent
         * with a connected peer: the second half is what tells it from a set of dead trackers
         * while DHT is still finding peers, which is normal and stays quiet. Any observation
         * that is not cut off ends it, so the time is only ever an unbroken run. */
        static CutOff next(CutOff previous, HealthService.TrackerSummary trackers, int connectedPeers,
                           long nowMillis) {
            if (!trackers.noneAnswering() || connectedPeers > 0) {
                return null;
            }
            return new CutOff(previous != null ? previous.sinceMillis() : nowMillis,
                    trackers.total(), trackers.namesNotResolving());
        }
    }

    private final Map<String, Observed> observedByInfoHash = new ConcurrentHashMap<>();
    private volatile CachedHealth cachedHealth;
    /** Written by the observation only, read by report(). */
    private volatile CutOff cutOff;

    /** SKIP so a slow pass can't overlap the next. Runs whether or not anyone is watching: the
     * point is to know how long something has been wrong when someone does look. */
    @Scheduled(every = "30s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void observe() {
        long nowMillis = System.currentTimeMillis();
        observe(nowMillis);
        pruneDismissals(nowMillis);
    }

    void observe(long nowMillis) {
        Set<String> present = new HashSet<>();
        List<List<TrackerStatus>> runningTrackers = new ArrayList<>();
        int connectedPeers = 0;
        for (TorrentSession session : torrentEngine.listTorrents()) {
            String infoHash = session.metadata().infoHash().hex();
            present.add(infoHash);
            observedByInfoHash.compute(infoHash, (key, previous) ->
                    Observed.next(previous, session.state(), session.completedPieceCount(), nowMillis));
            // The same torrents HealthService's trackers check counts: the ones running now.
            if (session.state() == TorrentState.DOWNLOADING || session.state() == TorrentState.SEEDING) {
                List<TrackerStatus> trackers = session.trackers();
                if (!trackers.isEmpty()) {
                    runningTrackers.add(trackers);
                }
                connectedPeers += session.connectedPeerCount();
            }
        }
        // Removed torrents: without this the map would only ever grow.
        observedByInfoHash.keySet().retainAll(present);
        cutOff = CutOff.next(cutOff, HealthService.trackerSummary(runningTrackers), connectedPeers, nowMillis);
    }

    /** Drops stored dismissals for items that would no longer be raised anyway - the torrent is
     * gone or the notice has expired - so attention.json can't outgrow the library. */
    private void pruneDismissals(long nowMillis) {
        Acknowledged acknowledged = acknowledgements.current();
        if (acknowledged.dismissed().isEmpty()) {
            return;
        }
        Set<String> stillRaisable = new HashSet<>();
        for (Item item : dismissible(facts(), acknowledged, nowMillis)) {
            stillRaisable.add(item.id());
        }
        acknowledgements.retainDismissed(stillRaisable, nowMillis);
    }

    public AttentionView report() {
        long nowMillis = System.currentTimeMillis();
        return AttentionView.of(evaluate(facts(), health(nowMillis), cutOff, acknowledgements.current(),
                skipOtherApps(), failedAddEvents(), nowMillis));
    }

    /** Empty when id is not a dismissible item that could be showing now - nothing is stored for
     * an id that names no real item. Dismissing one already dismissed is accepted. */
    public Optional<AttentionView> dismiss(String id) {
        long nowMillis = System.currentTimeMillis();
        boolean raisable = dismissible(facts(), acknowledgements.current(), nowMillis)
                .stream().anyMatch(item -> item.id().equals(id));
        if (!raisable) {
            return Optional.empty();
        }
        acknowledgements.dismiss(id, nowMillis);
        return Optional.of(report());
    }

    /** Every item a dismissal can name: what would be showing if nothing had been dismissed one
     * by one. Stored dismissals are checked and pruned against this. */
    private List<Item> dismissible(List<TorrentFacts> torrents, Acknowledged acknowledged, long nowMillis) {
        List<Item> items = new ArrayList<>(
                finished(torrents, acknowledged.noticesSeenThroughMillis(), skipOtherApps(), nowMillis));
        items.addAll(failedAdds(failedAddEvents(), torrents, acknowledged.failedAddsSeenThrough(), nowMillis));
        return items;
    }

    /** The failed adds the event store remembers, less any magnet that is being fetched again:
     * that one has not failed yet. In memory on both sides - no I/O. */
    private List<LibraryEvent> failedAddEvents() {
        List<LibraryEvent> events = new ArrayList<>();
        for (LibraryEvent event : eventStore.failedAdds()) {
            if (event.infoHash() == null || !isPendingMagnet(event.infoHash())) {
                events.add(event);
            }
        }
        return events;
    }

    private boolean isPendingMagnet(String infoHash) {
        try {
            return torrentEngine.getPendingMagnet(new InfoHash(infoHash)).isPresent();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public AttentionView dismissFailedAdds() {
        acknowledgements.dismissAllFailedAdds(System.currentTimeMillis());
        return report();
    }

    public AttentionView dismissNotices() {
        acknowledgements.dismissAllNotices(System.currentTimeMillis());
        return report();
    }

    /** Read on every evaluation, so the setting takes effect at once and in both directions:
     * nothing is thrown away while it is on. */
    private boolean skipOtherApps() {
        return settingsStore.current().finishedNoticesSkipOtherApps();
    }

    private List<TorrentFacts> facts() {
        Settings settings = settingsStore.current();
        List<TorrentFacts> torrents = new ArrayList<>();
        for (TorrentSession session : torrentEngine.listTorrents()) {
            String infoHash = session.metadata().infoHash().hex();
            Throwable error = session.lastError();
            torrents.add(new TorrentFacts(infoHash, session.metadata().name(), session.state(),
                    error != null ? error.getMessage() : null, session.missingFiles(),
                    session.connectedPeerCount(), observedByInfoHash.get(infoHash), session::eta,
                    completion(session, settings, shownPaths)));
        }
        return torrents;
    }

    private static Completion completion(TorrentSession session, Settings settings, ShownPaths shownPaths) {
        long completedAt = session.completedAtEpochMillis();
        if (completedAt <= 0) {
            return null;
        }
        SeedingLimitOverride override = session.seedingLimitOverride();
        OptionalDouble ratio = SeedingLimits.effectiveRatioLimit(settings, override);
        OptionalLong minutes = SeedingLimits.effectiveTimeLimitMinutes(settings, override);
        return new Completion(completedAt,
                ratio.isPresent() ? ratio.getAsDouble() : null,
                minutes.isPresent() ? minutes.getAsLong() : null,
                session.lifetimeUploadedBytes(),
                // As a person would look for it, not as this process holds it (design_docs/0118).
                shownPaths.of(session.contentPath()), session.addedVia());
    }

    private HealthView health(long nowMillis) {
        CachedHealth cached = cachedHealth;
        if (cached == null || nowMillis - cached.atMillis() >= HEALTH_TTL_MILLIS) {
            cached = new CachedHealth(healthService.report(), nowMillis);
            cachedHealth = cached;
        }
        return cached.report();
    }

    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, long nowMillis) {
        return evaluate(torrents, health, null, nowMillis);
    }

    /** Without notices: nothing that has finished counts as new. */
    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, CutOff cutOff, long nowMillis) {
        return evaluate(torrents, health, cutOff, Acknowledged.startingAt(nowMillis), nowMillis);
    }

    /** The rules, as a pure function. Problems first: the engine being cut off, then errors,
     * then health, then torrents not progressing, each kind with the longest-standing first. A
     * cut-off engine does not hide the torrents it has stopped: they are true, and they clear
     * with it. Then the notices - finished downloads not yet dismissed - newest first. */
    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, CutOff cutOff,
                               Acknowledged acknowledged, long nowMillis) {
        return evaluate(torrents, health, cutOff, acknowledged, false, nowMillis);
    }

    /** As above. skipOtherApps is the setting that leaves out finished downloads another app
     * asked for (design_docs/0115). It never touches a problem: a download another app wanted
     * that is in error or stuck is still raised. */
    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, CutOff cutOff,
                               Acknowledged acknowledged, boolean skipOtherApps, long nowMillis) {
        return evaluate(torrents, health, cutOff, acknowledged, skipOtherApps, List.of(), nowMillis);
    }

    /** As above. failedAddEvents are the recent failed adds, newest first (design_docs/0116);
     * they are raised after the other problems, being the only ones that are over. */
    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, CutOff cutOff,
                               Acknowledged acknowledged, boolean skipOtherApps,
                               List<LibraryEvent> failedAddEvents, long nowMillis) {
        List<Item> errors = new ArrayList<>();
        List<Item> notProgressing = new ArrayList<>();
        for (TorrentFacts torrent : torrents) {
            Observed observed = torrent.observed();
            if (torrent.state() == TorrentState.ERROR) {
                errors.add(Item.torrentError(torrent.infoHash(), torrent.name(), torrent.errorMessage(),
                        torrent.missingFiles(), observed != null ? observed.stateSinceMillis() : 0));
            } else if (torrent.state() == TorrentState.DOWNLOADING && observed != null
                    && nowMillis - observed.progressSinceMillis() >= NOT_PROGRESSING_AFTER_MILLIS) {
                Eta eta = torrent.eta().get();
                if (isStuck(eta.status())) {
                    notProgressing.add(Item.notProgressing(torrent.infoHash(), torrent.name(), eta.status().name(),
                            eta.unavailablePieces(), torrent.connectedPeers(), observed.progressSinceMillis()));
                }
            }
        }
        Comparator<Item> oldestFirst = Comparator.comparingLong(Item::sinceEpochMillis);
        errors.sort(oldestFirst);
        notProgressing.sort(oldestFirst);

        List<Item> items = new ArrayList<>();
        if (cutOff != null && nowMillis - cutOff.sinceMillis() >= CUT_OFF_AFTER_MILLIS) {
            items.add(Item.cutOff(cutOff.sinceMillis(), cutOff.trackersInUse(), cutOff.namesNotResolving()));
        }
        items.addAll(errors);
        for (Group group : health.groups()) {
            for (Check check : group.checks()) {
                if (raises(check)) {
                    items.add(Item.health(check.name(), check.message()));
                }
            }
        }
        items.addAll(notProgressing);
        for (Item failed : failedAdds(failedAddEvents, torrents, acknowledged.failedAddsSeenThrough(), nowMillis)) {
            if (!acknowledged.dismissed().containsKey(failed.id())) {
                items.add(failed);
            }
        }
        for (Item notice : finished(torrents, acknowledged.noticesSeenThroughMillis(), skipOtherApps, nowMillis)) {
            if (!acknowledged.dismissed().containsKey(notice.id())) {
                items.add(notice);
            }
        }
        return items;
    }

    /**
     * Every finished download that could be showing, newest first, whether or not it has been
     * dismissed one by one - which is what makes this the list a stored dismissal is checked
     * and pruned against.
     *
     * <p>A torrent counts once it has completed after seenThroughMillis. It then stays for
     * NOTICE_RETENTION_DAYS - except one still seeding with no limit, which stays until it is
     * dismissed, stopped, limited or removed: dropping that one unasked after a week would hide
     * exactly what the notice is for. A torrent in error is left to its problem item.
     *
     * <p>With skipOtherApps, a torrent added through the qBittorrent-compatible API is left
     * out. One whose origin was never recorded is kept: unknown is not treated as another app's.
     *
     * <p>Completion here is the engine's own stamp, which a torrent added already complete also
     * gets once its data has been checked. That is deliberate for now: it too is seeding.
     */
    static List<Item> finished(List<TorrentFacts> torrents, long seenThroughMillis, boolean skipOtherApps,
                               long nowMillis) {
        List<Item> finished = new ArrayList<>();
        for (TorrentFacts torrent : torrents) {
            Completion completion = torrent.completion();
            if (completion == null || completion.completedAtEpochMillis() <= seenThroughMillis
                    || torrent.state() == TorrentState.ERROR) {
                continue;
            }
            if (skipOtherApps && completion.addedVia() == AddedVia.QBITTORRENT_API) {
                continue;
            }
            boolean seeding = torrent.state() == TorrentState.SEEDING;
            // Checking counts with seeding here: every torrent is checked after a restart, and
            // one that was seeding with no limit will be again in a moment. Dropping it
            // meanwhile would also let the pruning pass forget that it had been dismissed.
            boolean checking = torrent.state() == TorrentState.VERIFYING;
            // The few seconds between the check and seeding, for the same reason.
            boolean starting = torrent.state() == TorrentState.STARTING;
            boolean recent = nowMillis - completion.completedAtEpochMillis() <= NOTICE_RETENTION_MILLIS;
            if (!recent && !((seeding || checking || starting) && completion.unlimited())) {
                continue;
            }
            finished.add(Item.finished(torrent.infoHash(), torrent.name(), completion.completedAtEpochMillis(),
                    seeding, checking, starting, completion.seedRatioLimit(), completion.seedTimeLimitMinutes(),
                    completion.uploadedBytes(), completion.path()));
        }
        finished.sort(Comparator.comparingLong(Item::sinceEpochMillis).reversed());
        return finished;
    }

    /**
     * Every failed add that could be showing, newest first, whether or not it has been dismissed
     * one by one (design_docs/0116).
     *
     * <p>One counts if it happened after seenThroughMillis and within NOTICE_RETENTION_DAYS. A
     * magnet whose torrent is in the library now did arrive in the end - added again, or by
     * another route - and is left out; of several failures of the same magnet only the newest
     * is kept. The list is bounded by what the event store remembers.
     */
    static List<Item> failedAdds(List<LibraryEvent> events, List<TorrentFacts> torrents, long seenThroughMillis,
                                 long nowMillis) {
        Set<String> inLibrary = new HashSet<>();
        for (TorrentFacts torrent : torrents) {
            inLibrary.add(torrent.infoHash());
        }
        Set<String> magnetsSeen = new HashSet<>();
        List<Item> failed = new ArrayList<>();
        for (LibraryEvent event : events) {
            long at = event.timestamp().toEpochMilli();
            if (at <= seenThroughMillis || nowMillis - at > NOTICE_RETENTION_MILLIS) {
                continue;
            }
            boolean magnet = event.type() == EventType.MAGNET_ADD_FAILED;
            if (magnet && event.infoHash() != null
                    && (inLibrary.contains(event.infoHash()) || !magnetsSeen.add(event.infoHash()))) {
                continue;
            }
            failed.add(Item.addFailed(failedAddId(event), at, event.infoHash(),
                    magnet ? "MAGNET" : "WATCH_FOLDER", event.message()));
        }
        failed.sort(Comparator.comparingLong(Item::sinceEpochMillis).reversed());
        return failed;
    }

    /** Stable for one event: when it happened, and a short digest of what it was, so two
     * failures in the same millisecond still differ. */
    static String failedAddId(LibraryEvent event) {
        int digest = (event.type() + "|" + event.infoHash() + "|" + event.message()).hashCode();
        return AttentionView.Kind.ADD_FAILED + ":" + event.timestamp().toEpochMilli() + ":"
                + Integer.toHexString(digest);
    }

    /** A torrent with an estimate is moving, however slowly: a large piece on a slow swarm can
     * take longer than the time limit. COMPLETE and NOT_RUNNING have nothing left to wait for. */
    private static boolean isStuck(EtaStatus status) {
        return status == EtaStatus.NO_PEERS || status == EtaStatus.UNAVAILABLE
                || status == EtaStatus.CHOKED || status == EtaStatus.STALLED;
    }

    /** A failed check stops something working. Low free space is the one warning that puts an
     * outcome at risk; the others (a sparse DHT table, trackers not answering) are causes. */
    private static boolean raises(Check check) {
        return check.state() == State.FAILED
                || (check.state() == State.WARNING && check.name().equals("freeSpace"));
    }
}
