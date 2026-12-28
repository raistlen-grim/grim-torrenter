package com.grimtorrenter.app;

import com.grimtorrenter.app.AttentionView.Item;
import com.grimtorrenter.app.HealthView.Check;
import com.grimtorrenter.app.HealthView.Group;
import com.grimtorrenter.app.HealthView.State;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.torrent.Eta;
import com.grimtorrenter.engine.torrent.EtaStatus;
import com.grimtorrenter.engine.torrent.TorrentSession;
import com.grimtorrenter.engine.torrent.TorrentState;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Decides what needs the user's attention (design_docs/0110): torrents in error, health checks
 * that have failed, and torrents that have been downloading for a long time without getting
 * anywhere. Only outcomes raise an item - a failing tracker or "no incoming connections" never
 * does on its own.
 *
 * <p>"For how long" is observed: every 30 seconds this looks at each torrent and remembers when
 * its state last changed and when its verified piece count last rose. In memory only, one small
 * record per torrent, pruned to the torrents that still exist. After a restart every torrent
 * starts afresh, which can delay an item but never invents one.
 *
 * <p>No locking: the scheduler thread writes the map, request and snapshot threads read it, and
 * a read racing a write at worst sees a "since" one observation old.
 */
@ApplicationScoped
public class AttentionService {

    /** How long a torrent may download without one more verified piece before it is raised. */
    static final long NOT_PROGRESSING_AFTER_MILLIS = 30 * 60 * 1000L;

    /** The health report touches the filesystem, so one report is reused for this long rather
     * than asked for on every 2 second snapshot tick. */
    private static final long HEALTH_TTL_MILLIS = 15_000;

    @Inject
    TorrentEngine torrentEngine;

    @Inject
    HealthService healthService;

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

    /** One torrent as the rules see it. eta is a supplier because working it out is the only
     * expensive part, and it is needed only for a torrent already past the time limit. */
    record TorrentFacts(String infoHash, String name, TorrentState state, String errorMessage,
                        boolean missingFiles, int connectedPeers, Observed observed, Supplier<Eta> eta) {
    }

    private record CachedHealth(HealthView report, long atMillis) {
    }

    private final Map<String, Observed> observedByInfoHash = new ConcurrentHashMap<>();
    private volatile CachedHealth cachedHealth;

    /** SKIP so a slow pass can't overlap the next. Runs whether or not anyone is watching: the
     * point is to know how long something has been wrong when someone does look. */
    @Scheduled(every = "30s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void observe() {
        observe(System.currentTimeMillis());
    }

    void observe(long nowMillis) {
        Set<String> present = new HashSet<>();
        for (TorrentSession session : torrentEngine.listTorrents()) {
            String infoHash = session.metadata().infoHash().hex();
            present.add(infoHash);
            observedByInfoHash.compute(infoHash, (key, previous) ->
                    Observed.next(previous, session.state(), session.completedPieceCount(), nowMillis));
        }
        // Removed torrents: without this the map would only ever grow.
        observedByInfoHash.keySet().retainAll(present);
    }

    public AttentionView report() {
        long nowMillis = System.currentTimeMillis();
        List<TorrentFacts> torrents = new ArrayList<>();
        for (TorrentSession session : torrentEngine.listTorrents()) {
            String infoHash = session.metadata().infoHash().hex();
            Throwable error = session.lastError();
            torrents.add(new TorrentFacts(infoHash, session.metadata().name(), session.state(),
                    error != null ? error.getMessage() : null, session.missingFiles(),
                    session.connectedPeerCount(), observedByInfoHash.get(infoHash), session::eta));
        }
        return new AttentionView(evaluate(torrents, health(nowMillis), nowMillis));
    }

    private HealthView health(long nowMillis) {
        CachedHealth cached = cachedHealth;
        if (cached == null || nowMillis - cached.atMillis() >= HEALTH_TTL_MILLIS) {
            cached = new CachedHealth(healthService.report(), nowMillis);
            cachedHealth = cached;
        }
        return cached.report();
    }

    /** The rules, as a pure function: errors, then health, then torrents not progressing, each
     * kind with the longest-standing first. */
    static List<Item> evaluate(List<TorrentFacts> torrents, HealthView health, long nowMillis) {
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

        List<Item> items = new ArrayList<>(errors);
        for (Group group : health.groups()) {
            for (Check check : group.checks()) {
                if (raises(check)) {
                    items.add(Item.health(check.name(), check.message()));
                }
            }
        }
        items.addAll(notProgressing);
        return items;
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
