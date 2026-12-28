package com.grimtorrenter.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.grimtorrenter.engine.settings.InMemorySettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** API keys for the qBittorrent-compatible API (design_docs/0107): created, verified by hash,
 * persisted without the key itself, capped, and revoked along with their sessions. */
class ApiKeysTest {

    private static JsonAuthStore authStore(Path configDirectory) {
        JsonAuthStore store = new JsonAuthStore();
        store.directories = AppDirectories.of(configDirectory.resolve("downloads"), configDirectory,
                configDirectory.resolve("watch"));
        store.bootstrapPassword = Optional.empty();
        store.objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        store.init();
        return store;
    }

    private static ApiKeys apiKeys(JsonAuthStore store, QbtSessions sessions) {
        ApiKeys keys = new ApiKeys();
        keys.authStore = store;
        keys.qbtSessions = sessions;
        keys.init();
        return keys;
    }

    private static QbtSessions sessions() {
        QbtSessions sessions = new QbtSessions();
        sessions.settingsStore = new InMemorySettingsStore();
        return sessions;
    }

    @Test
    void aCreatedKeyVerifiesAndSurvivesAReloadWithoutBeingStored(@TempDir Path tempDir) throws Exception {
        ApiKeys keys = apiKeys(authStore(tempDir), sessions());

        ApiKeys.CreatedApiKey created = keys.create("  sonarr ");

        assertEquals("sonarr", created.name());
        assertTrue(created.key().startsWith(ApiKeys.KEY_PREFIX));
        assertEquals(Optional.of(created.id()), keys.verify(created.key()));
        assertEquals(Optional.empty(), keys.verify(created.key() + "x"));
        assertEquals(Optional.empty(), keys.verify("not-a-key"));
        assertEquals(Optional.empty(), keys.verify(null));
        String onDisk = Files.readString(tempDir.resolve("auth.json"));
        assertFalse(onDisk.contains(created.key()));
        assertTrue(onDisk.contains(ApiKeys.sha256Hex(created.key())));

        ApiKeys reloaded = apiKeys(authStore(tempDir), sessions());
        assertEquals(Optional.of(created.id()), reloaded.verify(created.key()));
        assertEquals(1, reloaded.list().size());
        assertEquals("sonarr", reloaded.list().get(0).name());
    }

    @Test
    void revokingAKeyStopsItAndDropsItsSessions(@TempDir Path tempDir) {
        QbtSessions sessions = sessions();
        ApiKeys keys = apiKeys(authStore(tempDir), sessions);
        ApiKeys.CreatedApiKey created = keys.create("radarr");
        String sid = sessions.issue(created.id());

        assertTrue(keys.revoke(created.id()));

        assertEquals(Optional.empty(), keys.verify(created.key()));
        assertFalse(keys.exists(created.id()));
        assertEquals(Optional.empty(), sessions.validate(sid));
        assertFalse(keys.revoke(created.id()));
    }

    @Test
    void namesAreValidatedAndTheNumberOfKeysIsCapped(@TempDir Path tempDir) {
        ApiKeys keys = apiKeys(authStore(tempDir), sessions());

        assertThrows(IllegalArgumentException.class, () -> keys.create(null));
        assertThrows(IllegalArgumentException.class, () -> keys.create("   "));
        assertThrows(IllegalArgumentException.class, () -> keys.create("x".repeat(ApiKeys.MAX_NAME_LENGTH + 1)));
        assertThrows(IllegalArgumentException.class, () -> keys.create("bad\nname"));

        for (int i = 0; i < ApiKeys.MAX_KEYS; i++) {
            keys.create("key " + i);
        }
        assertThrows(IllegalStateException.class, () -> keys.create("one too many"));
    }

    /** Changing the password keeps the keys, and an auth.json from before keys existed reads
     * back with none. */
    @Test
    void thePasswordAndTheKeysAreIndependent(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("auth.json"), "{\"passwordHash\":null}");
        JsonAuthStore store = authStore(tempDir);
        assertTrue(store.apiKeys().isEmpty());
        ApiKeys keys = apiKeys(store, sessions());
        ApiKeys.CreatedApiKey created = keys.create("scryer");

        store.setPassword("a long enough password");

        assertEquals(Optional.of(created.id()), apiKeys(authStore(tempDir), sessions()).verify(created.key()));
        assertTrue(authStore(tempDir).verify("a long enough password"));
    }
}
