package com.grimtorrenter.app;

import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.settings.InMemorySettingsStore;
import com.grimtorrenter.engine.settings.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain JUnit, not @QuarkusTest - same rationale as JsonSettingsStoreTest: this class's own
 * logic (append-to-today's-file, read-all-day-files, prune-by-retention) doesn't need a running
 * container, only a directly-constructed instance with its @ConfigProperty/@Inject fields set
 * by hand. See design_docs/0055.
 */
class JsonLinesEventStoreTest {

    private static JsonLinesEventStore createStore(Path configDirectory, int retentionDays) {
        JsonLinesEventStore store = new JsonLinesEventStore();
        store.directories = AppDirectories.of(configDirectory.resolve("downloads"), configDirectory, configDirectory.resolve("watch"));
        store.broadcaster = new WebSocketBroadcaster();
        store.objectMapper = TestJson.mapper();
        store.settingsStore = new InMemorySettingsStore(settingsWithRetention(retentionDays));
        store.init();
        return store;
    }

    private static Settings settingsWithRetention(int retentionDays) {
        return new Settings(true, true, 0, 0, false, "23:00", "07:00", 0, 0,
                com.grimtorrenter.engine.mse.EncryptionMode.PREFERRED, 0, false, 2.0, false, 1440, retentionDays);
    }

    private static LibraryEvent eventAt(Instant timestamp) {
        return new LibraryEvent(timestamp, EventType.ADDED, "abc123", "some-torrent", null);
    }

    @Test
    void recordThenAllRoundTrips(@TempDir Path tempDir) {
        JsonLinesEventStore store = createStore(tempDir, 30);
        LibraryEvent event = eventAt(Instant.now());

        store.record(event);

        assertEquals(List.of(event), store.all());
    }

    /** record() runs inside engine state transitions and scheduled tasks - a failed append (a
     * full disk, here simulated by today's file being a directory) must cost only this event,
     * never throw into the caller. See design_docs/0093. */
    @Test
    void recordNeverThrowsWhenTheAppendFails(@TempDir Path tempDir) throws IOException {
        JsonLinesEventStore store = createStore(tempDir, 30);
        LibraryEvent event = eventAt(Instant.now());
        String today = java.time.LocalDate.ofInstant(event.timestamp(), java.time.ZoneId.systemDefault()).toString();
        Files.createDirectories(tempDir.resolve("events").resolve("events-" + today + ".jsonl"));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> store.record(event));
    }

    @Test
    void recordWritesToTodaysFile(@TempDir Path tempDir) throws IOException {
        JsonLinesEventStore store = createStore(tempDir, 30);

        store.record(eventAt(Instant.now()));

        String today = java.time.LocalDate.now().toString();
        assertTrue(Files.exists(tempDir.resolve("events").resolve("events-" + today + ".jsonl")));
    }

    @Test
    void forTorrentFiltersByInfoHash(@TempDir Path tempDir) {
        JsonLinesEventStore store = createStore(tempDir, 30);
        LibraryEvent match = eventAt(Instant.now());
        LibraryEvent other = new LibraryEvent(Instant.now(), EventType.ADDED, "other-hash", "other-torrent", null);
        store.record(match);
        store.record(other);

        assertEquals(List.of(match), store.forTorrent("abc123"));
    }

    @Test
    void pruneDeletesADayFileOlderThanTheRetentionWindowAndKeepsOneWithinIt(@TempDir Path tempDir) throws IOException {
        Path eventsDir = tempDir.resolve("events");
        Files.createDirectories(eventsDir);
        String staleDate = java.time.LocalDate.now().minusDays(40).toString();
        String freshDate = java.time.LocalDate.now().minusDays(5).toString();
        Path staleFile = eventsDir.resolve("events-" + staleDate + ".jsonl");
        Path freshFile = eventsDir.resolve("events-" + freshDate + ".jsonl");
        Files.writeString(staleFile, "");
        Files.writeString(freshFile, "");

        JsonLinesEventStore store = createStore(tempDir, 30);
        store.prune();

        assertFalse(Files.exists(staleFile));
        assertTrue(Files.exists(freshFile));
    }

    /** A crash mid-append leaves a torn last line; the rest of the log must stay readable. See
     * design_docs/0094. */
    @Test
    void aTornLineIsSkippedNotFatal(@TempDir Path tempDir) throws IOException {
        JsonLinesEventStore store = createStore(tempDir, 30);
        LibraryEvent event = eventAt(Instant.now());
        store.record(event);
        String today = java.time.LocalDate.ofInstant(event.timestamp(), java.time.ZoneId.systemDefault()).toString();
        Files.writeString(tempDir.resolve("events").resolve("events-" + today + ".jsonl"),
                "{\"timestamp\":\"20", java.nio.file.StandardOpenOption.APPEND);

        assertEquals(List.of(event), store.all());
    }

    /** prune() runs from init(); an old day-file that can't be deleted (here a non-empty
     * directory with a day-file's name) must not stop startup. See design_docs/0094. */
    @Test
    void anUndeletableOldFileDoesNotStopStartup(@TempDir Path tempDir) throws IOException {
        String staleDate = java.time.LocalDate.now().minusDays(40).toString();
        Path undeletable = tempDir.resolve("events").resolve("events-" + staleDate + ".jsonl");
        Files.createDirectories(undeletable);
        Files.writeString(undeletable.resolve("child"), "x");

        JsonLinesEventStore store = org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> createStore(tempDir, 30));

        assertTrue(Files.exists(undeletable));
        assertEquals(List.of(), store.all());
    }

    @Test
    void missingEventsDirectoryIsCreatedOnInit(@TempDir Path tempDir) {
        Path nested = tempDir.resolve("nested").resolve("config");

        createStore(nested, 30);

        assertTrue(Files.isDirectory(nested.resolve("events")));
    }

    /** design_docs/0116: the attention list reads these from memory every couple of seconds, so
     * they are kept as they are recorded, bounded, and found again in the log after a restart. */
    @Test
    void failedAddsAreRememberedNewestFirstBoundedAndAcrossARestart(@TempDir Path tempDir) {
        JsonLinesEventStore store = createStore(tempDir, 30);
        Instant start = Instant.now().minusSeconds(600);
        int total = JsonLinesEventStore.MAX_FAILED_ADDS + 3;
        for (int i = 0; i < total; i++) {
            store.record(new LibraryEvent(start.plusSeconds(i), EventType.ADDED, "aa", "ignored", null));
            store.record(new LibraryEvent(start.plusSeconds(i),
                    i % 2 == 0 ? EventType.MAGNET_ADD_FAILED : EventType.WATCH_FOLDER_ADD_FAILED,
                    null, null, "failure " + i));
        }

        List<LibraryEvent> remembered = store.failedAdds();

        assertEquals(JsonLinesEventStore.MAX_FAILED_ADDS, remembered.size());
        assertEquals("failure " + (total - 1), remembered.get(0).message());
        assertEquals("failure 3", remembered.get(remembered.size() - 1).message());
        assertEquals(remembered, createStore(tempDir, 30).failedAdds());
    }
}
