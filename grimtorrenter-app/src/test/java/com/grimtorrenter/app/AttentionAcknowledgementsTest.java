package com.grimtorrenter.app;

import com.grimtorrenter.app.AttentionAcknowledgements.Acknowledged;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The stored dismissals of design_docs/0115, built by hand as JsonSettingsStoreTest does. */
class AttentionAcknowledgementsTest {

    private static final long NOW = 10_000_000_000L;
    private static final long MINUTE = 60_000;

    private static AttentionAcknowledgements open(Path configDirectory, long nowMillis) {
        AttentionAcknowledgements store = new AttentionAcknowledgements();
        store.directories = AppDirectories.of(configDirectory.resolve("downloads"), configDirectory,
                configDirectory.resolve("watch"));
        store.objectMapper = TestJson.mapper();
        store.init(nowMillis);
        return store;
    }

    @Test
    void aFirstStartCountsEverythingUpToNowAsSeenAndWritesTheFile(@TempDir Path tempDir) {
        Path config = tempDir.resolve("config");

        AttentionAcknowledgements store = open(config, NOW);

        assertEquals(new Acknowledged(NOW, Map.of()), store.current());
        assertTrue(Files.exists(config.resolve("attention.json")));
    }

    @Test
    void dismissalsSurviveARestart(@TempDir Path tempDir) {
        AttentionAcknowledgements store = open(tempDir, NOW);
        store.dismiss("FINISHED:aa", NOW + 5);

        AttentionAcknowledgements reopened = open(tempDir, NOW + 999_999);

        assertEquals(new Acknowledged(NOW, Map.of("FINISHED:aa", NOW + 5)), reopened.current());
    }

    @Test
    void dismissingAllIsOneTimestampAndDropsTheSingleDismissalsItCovers(@TempDir Path tempDir) {
        AttentionAcknowledgements store = open(tempDir, NOW);
        store.dismiss("FINISHED:aa", NOW + 5);

        store.dismissAllNotices(NOW + 10);

        assertEquals(new Acknowledged(NOW + 10, Map.of(), NOW), store.current());
    }

    /** design_docs/0116: the two kinds are dismissed apart, each as one timestamp, and each
     * takes only its own single dismissals with it. */
    @Test
    void dismissingAllOfOneKindLeavesTheOtherAlone(@TempDir Path tempDir) {
        AttentionAcknowledgements store = open(tempDir, NOW);
        store.dismiss("FINISHED:aa", NOW + 1);
        store.dismiss("ADD_FAILED:5:abc", NOW + 2);

        store.dismissAllFailedAdds(NOW + 10);

        assertEquals(new Acknowledged(NOW, Map.of("FINISHED:aa", NOW + 1), NOW + 10), store.current());
        assertEquals(store.current(), open(tempDir, NOW + 999_999).current());
    }

    /** A file written before failed adds existed has no time for them. It reads as the notices'
     * own, so an upgrade does not list old failures from the event log. */
    @Test
    void aFileFromBeforeFailedAddsTreatsThemAsSeenThroughTheNoticesTime(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("attention.json"),
                "{\"noticesSeenThroughMillis\":1234,\"dismissed\":{\"FINISHED:aa\":1300}}");

        Acknowledged loaded = open(tempDir, NOW).current();

        assertEquals(1234, loaded.noticesSeenThroughMillis());
        assertEquals(1234, loaded.failedAddsSeenThrough());
        assertEquals(Map.of("FINISHED:aa", 1300L), loaded.dismissed());
    }

    @Test
    void pruningDropsOnlyDismissalsThatAreNoLongerRaisableAndNotJustMade(@TempDir Path tempDir) {
        AttentionAcknowledgements store = open(tempDir, NOW);
        store.dismiss("FINISHED:gone", NOW);
        store.dismiss("FINISHED:kept", NOW);
        store.dismiss("FINISHED:just-now", NOW + 5 * MINUTE);

        store.retainDismissed(Set.of("FINISHED:kept"), NOW + 5 * MINUTE + 1);

        assertEquals(Set.of("FINISHED:kept", "FINISHED:just-now"), store.current().dismissed().keySet());
        assertEquals(store.current(), open(tempDir, NOW + 999_999).current());
    }

    /** Unlike settings.json, an unreadable file must not stop startup - and must not flood the
     * Inbox either. */
    @Test
    void anUnreadableFileStartsAfreshFromNow(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("attention.json"), "{ not json");

        AttentionAcknowledgements store = open(tempDir, NOW);

        assertEquals(new Acknowledged(NOW, Map.of()), store.current());
        store.dismiss("FINISHED:aa", NOW + 1);
        assertEquals(Map.of("FINISHED:aa", NOW + 1), open(tempDir, NOW + 2).current().dismissed());
    }
}
