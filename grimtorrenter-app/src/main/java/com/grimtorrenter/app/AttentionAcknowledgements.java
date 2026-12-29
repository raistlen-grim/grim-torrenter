package com.grimtorrenter.app;

import io.quarkus.logging.Log;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * What the user has dismissed from the attention list, kept in attention.json so it survives a
 * restart and is the same in every browser (design_docs/0115).
 *
 * <p>Small by construction: "dismiss all" is one timestamp however many items it covers, and a
 * single dismissal is dropped as soon as its item would no longer be raised anyway.
 *
 * <p>Unlike settings.json, this file never stops startup. Missing or unreadable, it starts from
 * "everything up to now has been seen", so the worst a lost file does is hide notices that were
 * already there - never flood the Inbox with every download the library has ever finished.
 */
@ApplicationScoped
public class AttentionAcknowledgements {

    private static final String FILENAME = "attention.json";

    /** A dismissal younger than this is never pruned: the pruning pass works from a list taken
     * a moment earlier, and must not undo a dismissal made in between. */
    private static final long PRUNE_GRACE_MILLIS = 60_000;

    /**
     * @param noticesSeenThroughMillis    notices about anything that happened at or before this
     *                                    are not raised
     * @param dismissed                   item id to when it was dismissed
     * @param failedAddsSeenThroughMillis likewise for failed adds (design_docs/0116). Null in a
     *                                    file written before they existed: see
     *                                    failedAddsSeenThrough()
     */
    public record Acknowledged(long noticesSeenThroughMillis, Map<String, Long> dismissed,
                               Long failedAddsSeenThroughMillis) {

        public Acknowledged {
            dismissed = dismissed == null ? Map.of() : Map.copyOf(dismissed);
        }

        /** Both kinds seen through the same moment. */
        public Acknowledged(long seenThroughMillis, Map<String, Long> dismissed) {
            this(seenThroughMillis, dismissed, seenThroughMillis);
        }

        static Acknowledged startingAt(long nowMillis) {
            return new Acknowledged(nowMillis, Map.of(), nowMillis);
        }

        /** For a file from before failed adds were raised, the notices' own time: nothing older
         * than the file itself, so an upgrade doesn't list old failures from the event log. */
        long failedAddsSeenThrough() {
            return failedAddsSeenThroughMillis != null ? failedAddsSeenThroughMillis : noticesSeenThroughMillis;
        }

        Acknowledged withDismissed(String id, long nowMillis) {
            Map<String, Long> next = new HashMap<>(dismissed);
            next.put(id, nowMillis);
            return new Acknowledged(noticesSeenThroughMillis, next, failedAddsSeenThroughMillis);
        }

        /** Every item of one kind, as one timestamp. The single dismissals it now covers (ids
         * are "KIND:...") go with it; the other kind is untouched. */
        Acknowledged withAllSeen(AttentionView.Kind kind, long nowMillis) {
            Map<String, Long> next = new HashMap<>(dismissed);
            next.keySet().removeIf(id -> id.startsWith(kind + ":"));
            return kind == AttentionView.Kind.ADD_FAILED
                    ? new Acknowledged(noticesSeenThroughMillis, next, nowMillis)
                    : new Acknowledged(nowMillis, next, failedAddsSeenThrough());
        }

        /** Null when nothing would be dropped, so the caller can skip the write. */
        Acknowledged retaining(Set<String> stillRaisable, long nowMillis) {
            Map<String, Long> next = new HashMap<>(dismissed);
            next.entrySet().removeIf(entry -> !stillRaisable.contains(entry.getKey())
                    && nowMillis - entry.getValue() >= PRUNE_GRACE_MILLIS);
            return next.size() == dismissed.size() ? null
                    : new Acknowledged(noticesSeenThroughMillis, next, failedAddsSeenThroughMillis);
        }
    }

    @Inject
    AppDirectories directories;

    @Inject
    ObjectMapper objectMapper;

    private Path file;
    private volatile Acknowledged current;

    /** Package-private so a test can call it after setting the two fields itself. */
    @PostConstruct
    void init() {
        init(System.currentTimeMillis());
    }

    void init(long nowMillis) {
        file = directories.config().resolve(FILENAME);
        Acknowledged loaded = null;
        if (Files.exists(file)) {
            try {
                loaded = objectMapper.readValue(file.toFile(), Acknowledged.class);
            } catch (RuntimeException e) {
                Log.warnf(e, "Could not read %s - starting the attention list's dismissals afresh", file);
            }
        }
        if (loaded != null) {
            current = loaded;
            return;
        }
        current = Acknowledged.startingAt(nowMillis);
        try {
            // This bean may be the first to touch the config directory.
            Files.createDirectories(file.getParent());
            AtomicJsonFile.write(objectMapper, file, current, false);
        } catch (IOException | RuntimeException e) {
            // Kept in memory; the next dismissal tries the write again.
            Log.warnf(e, "Could not write %s", file);
        }
    }

    public Acknowledged current() {
        return current;
    }

    /** Disk first, then memory, as JsonSettingsStore does: a failed write changes nothing and
     * the caller hears about it. synchronized - dismissals are rare and user-driven. */
    public synchronized void dismiss(String id, long nowMillis) {
        store(current.withDismissed(id, nowMillis));
    }

    /** One timestamp, however many notices there are. Every single dismissal it now covers is
     * dropped with it. */
    public synchronized void dismissAllNotices(long nowMillis) {
        store(current.withAllSeen(AttentionView.Kind.FINISHED, nowMillis));
    }

    /** The same for failed adds. */
    public synchronized void dismissAllFailedAdds(long nowMillis) {
        store(current.withAllSeen(AttentionView.Kind.ADD_FAILED, nowMillis));
    }

    /** Drops dismissals whose item would no longer be raised. Called from a scheduled pass, so
     * it never throws: a failed write leaves the entries for the next pass. */
    public synchronized void retainDismissed(Set<String> stillRaisable, long nowMillis) {
        Acknowledged next = current.retaining(stillRaisable, nowMillis);
        if (next == null) {
            return;
        }
        try {
            store(next);
        } catch (RuntimeException e) {
            Log.warnf(e, "Could not prune %s - it will be tried again", file);
        }
    }

    private void store(Acknowledged next) {
        AtomicJsonFile.write(objectMapper, file, next, false);
        current = next;
    }
}
