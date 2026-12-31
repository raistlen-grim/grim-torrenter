package com.grimtorrenter.app;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.grimtorrenter.engine.events.EventStore;
import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.torrent.TorrentSession;
import com.grimtorrenter.engine.torrent.TorrentSessionListener;
import com.grimtorrenter.engine.torrent.TorrentState;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;

/**
 * Pushes state transitions immediately (downloading -> seeding -> error,
 * etc.) - the moments worth reacting to right away. Piece-level progress
 * is deliberately NOT pushed here to avoid a large torrent's rapid piece
 * completions flooding the socket; TorrentSnapshotScheduler's periodic
 * tick covers that instead. See design_docs/0019 for the hybrid push
 * model this and TorrentSnapshotScheduler implement together.
 *
 * <p>Has no TorrentEngine reference by design - avoids a circular CDI
 * dependency with TorrentEngineProducer, which injects this listener to
 * construct the TorrentEngine in the first place.
 *
 * <p>Also the recording point for the two library events (design_docs/0055) that are outcomes
 * of a state transition rather than something TorrentEngine itself decided to do: reaching
 * ERROR, and genuinely completing a download for the first time (DOWNLOADING -> SEEDING, gated
 * by TorrentSession.completedAtEpochMillis()/wasCompleteOnRestore() - see
 * recordLibraryEventIfNotable()'s own Javadoc for why both are needed). An ordinary pause/resume
 * (any other transition, including SEEDING -> STOPPED - TorrentEngine's own seeding-limit check
 * records that case itself, with the actual reason, before it ever reaches this listener) is not
 * an event a user needs reviewing, so nothing is recorded for it.
 */
@ApplicationScoped
public class TorrentEventListener implements TorrentSessionListener {

    @Inject
    ObjectMapper objectMapper;

    @Inject
    EventStore eventStore;

    @Inject
    WebSocketBroadcaster broadcaster;

    @Inject
    ShownPaths shownPaths;

    /** Never throws - this runs inside TorrentSession's state transitions, which must complete
     * whatever happens to the event log or the push. See design_docs/0093. */
    @Override
    public void onStateChanged(TorrentSession session, TorrentState oldState, TorrentState newState) {
        try {
            recordLibraryEventIfNotable(session, oldState, newState);
            broadcast(new TorrentEventMessage("state-changed", TorrentView.from(session, shownPaths)));
        } catch (RuntimeException e) {
            Log.errorf(e, "Could not report %s -> %s for torrent %s", oldState, newState,
                    session.metadata().infoHash());
        }
    }

    /** A DOWNLOADING -&gt; SEEDING transition alone isn't enough to mean "just finished
     * downloading" - it also fires every time an already-complete torrent is (re)started,
     * since enterDownloading() unconditionally calls checkForCompletion() on every start(),
     * restore included. Two guards, both needed, catching two different repeat scenarios:
     * completedAtEpochMillis() == 0 catches a same-process pause/resume of a torrent this
     * process has already seen complete once (it's stamped non-zero the first time and never
     * reset). wasCompleteOnRestore() catches the cross-restart case that guard alone can't
     * fully cover on its own: design_docs/0064 now persists completedAtEpochMillis, so a
     * restored session usually already starts non-zero for a torrent that finished before this
     * process even started - but a crash between that completion and the next lifetime-stats
     * flush (design_docs/0064's own accepted loss window) can still leave it reading 0 on
     * restore despite the torrent genuinely having finished already, which is exactly what
     * wasCompleteOnRestore() (derived independently, from re-verifying the actual data on
     * disk) still guards against. This is exactly the real bug that shipped with 0055's first
     * cut: the same already-long-since-complete torrent recorded a fresh COMPLETED event on
     * every server restart.
     *
     * <p>hadCompletedBefore(), not completedAtEpochMillis() == 0, is what says "first
     * completion": the engine stamps the completion time before it changes state, so in this
     * callback the time is never 0. Checking it meant a real download never recorded COMPLETED
     * at all - the tests passed because they called this on a session that had never completed
     * (design_docs/0055, 2026-12-29 addendum). */
    private void recordLibraryEventIfNotable(TorrentSession session, TorrentState oldState, TorrentState newState) {
        EventType type;
        if (newState == TorrentState.ERROR) {
            type = EventType.ERROR;
        } else if (oldState == TorrentState.DOWNLOADING && newState == TorrentState.SEEDING
                && !session.hadCompletedBefore() && !session.wasCompleteOnRestore()) {
            type = EventType.COMPLETED;
        } else {
            return;
        }
        String infoHash = session.metadata().infoHash().hex();
        eventStore.record(new LibraryEvent(Instant.now(), type, infoHash, session.metadata().name(), null));
    }

    @Override
    public void onPieceCompleted(TorrentSession session, int pieceIndex) {
        // Intentionally no-op - see class Javadoc.
    }

    private void broadcast(TorrentEventMessage message) {
        try {
            broadcaster.broadcast(objectMapper.writeValueAsString(message));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize torrent event", e);
        }
    }
}
