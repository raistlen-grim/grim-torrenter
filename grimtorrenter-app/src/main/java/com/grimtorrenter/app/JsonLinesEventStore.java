package com.grimtorrenter.app;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.grimtorrenter.engine.events.EventStore;
import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.settings.SettingsStore;
import io.quarkus.logging.Log;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * File-backed EventStore - one JSON-Lines file per calendar day (JVM default time zone) under
 * {@code {config directory}/events/}, append-only (no read-modify-rewrite-whole-
 * file cost on every event, unlike JsonSettingsStore's swap-the-whole-value approach, which
 * doesn't fit an append-heavy log). Retention is enforced by deleting whole day-files older
 * than the live {@code Settings.eventLogRetentionDays} window - see prune()'s own Javadoc and
 * EventLogRetentionScheduler, which calls it hourly. @ApplicationScoped so every injector
 * (TorrentEngineProducer, TorrentEventListener, EventsResource) shares the exact same instance,
 * same reasoning as JsonSettingsStore. See design_docs/0055.
 */
@ApplicationScoped
public class JsonLinesEventStore implements EventStore {

    private static final String EVENTS_SUBDIRECTORY = "events";
    private static final String FILE_PREFIX = "events-";
    private static final String FILE_SUFFIX = ".jsonl";
    private static final DateTimeFormatter FILE_DATE_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE;

    @Inject
    AppDirectories directories;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    SettingsStore settingsStore;

    @Inject
    WebSocketBroadcaster broadcaster;

    private Path eventsDirectory;

    /** How many failed adds are remembered for the attention list (design_docs/0116). */
    static final int MAX_FAILED_ADDS = 20;

    /** The newest failed adds, newest first - an immutable list, replaced whole. Kept in memory
     * because the attention list is worked out every couple of seconds and must not read the
     * log each time. Seeded from the log at startup, so it survives a restart. */
    private volatile List<LibraryEvent> failedAdds = List.of();

    /** Package-private (not private) so a test can call it directly after setting the above
     * fields itself, without going through CDI - matching JsonSettingsStore's own init(). */
    @PostConstruct
    void init() {
        eventsDirectory = directories.config().resolve(EVENTS_SUBDIRECTORY);
        try {
            Files.createDirectories(eventsDirectory);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create events directory " + eventsDirectory, e);
        }
        prune();
        failedAdds = readAll(JsonLinesEventStore::isFailedAdd).stream().limit(MAX_FAILED_ADDS).toList();
    }

    /** Something the user (or the watch folder) added that never became a torrent. */
    static boolean isFailedAdd(LibraryEvent event) {
        return event.type() == EventType.MAGNET_ADD_FAILED || event.type() == EventType.WATCH_FOLDER_ADD_FAILED;
    }

    /** The newest MAX_FAILED_ADDS failed adds still in the log, newest first. No I/O. */
    public List<LibraryEvent> failedAdds() {
        return failedAdds;
    }

    /** Appends to today's file, then broadcasts immediately through the same
     * WebSocketBroadcaster TorrentEventListener/TorrentSnapshotScheduler use - this is the one place both
     * persistence and live push happen, so no caller needs to remember to do both. synchronized
     * so two concurrent events can't interleave their writes to the same day's file - not a hot
     * path (events fire on state transitions and engine decisions, not per-packet or
     * per-piece), so this doesn't reintroduce the synchronized-in-the-hot-path concern
     * design_docs/0050 resolved elsewhere. See design_docs/0055.
     *
     * <p>Never throws. Callers are deep inside the engine - a state transition, a scheduled
     * maintenance task - and a full disk (the most likely failure, for a torrent client) must cost
     * at most this one event, never the operation that produced it. See design_docs/0093. */
    @Override
    public synchronized void record(LibraryEvent event) {
        Path file = fileFor(LocalDate.ofInstant(event.timestamp(), ZoneId.systemDefault()));
        try {
            String line = objectMapper.writeValueAsString(event) + System.lineSeparator();
            Files.writeString(file, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            Log.errorf(e, "Could not record %s event in %s - it is not in the event log", event.type(), file);
        }
        if (isFailedAdd(event)) {
            // Under this method's own lock, so two failures can't lose one another. Remembered
            // even if the write above failed: it happened, and the list is what tells the user.
            List<LibraryEvent> next = new ArrayList<>(MAX_FAILED_ADDS);
            next.add(event);
            failedAdds.stream().limit(MAX_FAILED_ADDS - 1).forEach(next::add);
            failedAdds = List.copyOf(next);
        }
        broadcast(event);
    }

    private void broadcast(LibraryEvent event) {
        try {
            broadcaster.broadcast(objectMapper.writeValueAsString(new TorrentEventMessage("event", event)));
        } catch (RuntimeException e) {
            // Includes Jackson's own JacksonException, unchecked since Jackson 3.
            Log.errorf(e, "Could not push %s event to connected clients", event.type());
        }
    }

    @Override
    public List<LibraryEvent> all() {
        return readAll(event -> true);
    }

    @Override
    public List<LibraryEvent> forTorrent(String infoHash) {
        return readAll(event -> infoHash.equals(event.infoHash()));
    }

    /** Skips, and logs, a line that doesn't parse - a crash mid-append leaves exactly one torn
     * last line, and that mustn't make the whole log unreadable until its day-file ages out of
     * the retention window. A day-file that can't be read at all is skipped the same way. See
     * design_docs/0094. */
    private List<LibraryEvent> readAll(Predicate<LibraryEvent> filter) {
        List<LibraryEvent> events = new ArrayList<>();
        for (Path file : dayFiles()) {
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                Log.errorf(e, "Could not read events from %s - leaving them out", file);
                continue;
            }
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank()) {
                    continue;
                }
                LibraryEvent event;
                try {
                    event = objectMapper.readValue(line, LibraryEvent.class);
                } catch (JacksonException e) {
                    Log.warnf("Skipping unreadable event on line %d of %s: %s", i + 1, file, e.getMessage());
                    continue;
                }
                if (filter.test(event)) {
                    events.add(event);
                }
            }
        }
        events.sort(Comparator.comparing(LibraryEvent::timestamp).reversed());
        return events;
    }

    /** Deletes every day-file dated before today minus the currently configured retention
     * window - reads Settings live on every call rather than caching the window, so a change
     * to eventLogRetentionDays takes effect on this method's very next call (the next hourly
     * tick, or the one run at startup in init()), not synchronously. Package-private so
     * JsonLinesEventStoreTest can call it directly rather than waiting on
     * EventLogRetentionScheduler's real hourly tick, same spirit as TorrentEngine's
     * checkSeedingLimits(). See design_docs/0055 and design_docs/0051.
     *
     * <p>Never throws: it runs in init(), and one undeletable old file mustn't stop the app
     * starting. A file that can't be deleted is logged and retried on the next tick. See
     * design_docs/0094. */
    synchronized void prune() {
        LocalDate cutoff = LocalDate.now(ZoneId.systemDefault()).minusDays(settingsStore.current().eventLogRetentionDays());
        List<Path> files;
        try {
            files = dayFiles();
        } catch (UncheckedIOException e) {
            Log.errorf(e, "Could not list %s to prune old event logs", eventsDirectory);
            return;
        }
        for (Path file : files) {
            parseFileDate(file).filter(date -> date.isBefore(cutoff)).ifPresent(date -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    Log.errorf(e, "Could not delete stale event log file %s", file);
                }
            });
        }
    }

    private List<Path> dayFiles() {
        try (var files = Files.list(eventsDirectory)) {
            return files.filter(p -> p.getFileName().toString().endsWith(FILE_SUFFIX)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list " + eventsDirectory, e);
        }
    }

    private Path fileFor(LocalDate date) {
        return eventsDirectory.resolve(FILE_PREFIX + FILE_DATE_FORMAT.format(date) + FILE_SUFFIX);
    }

    private static Optional<LocalDate> parseFileDate(Path file) {
        String name = file.getFileName().toString();
        if (!name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_SUFFIX)) {
            return Optional.empty();
        }
        String datePart = name.substring(FILE_PREFIX.length(), name.length() - FILE_SUFFIX.length());
        try {
            return Optional.of(LocalDate.parse(datePart, FILE_DATE_FORMAT));
        } catch (DateTimeParseException e) {
            Log.debugf("Ignoring unrecognized file in events directory: %s", name);
            return Optional.empty();
        }
    }
}
