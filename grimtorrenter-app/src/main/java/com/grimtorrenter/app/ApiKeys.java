package com.grimtorrenter.app;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Named API keys for the qBittorrent-compatible API (design_docs/0107) - "sonarr", "radarr",
 * created in Settings → Security, each shown once and revocable on its own. Never accepted on the
 * native API, and native session tokens are never accepted on /api/v2.
 *
 * <p>A key is {@value #KEY_PREFIX} + 32 SecureRandom bytes, base64url. Stored as a SHA-256 hash,
 * not PBKDF2: a slow hash protects low-entropy human passwords, and a 256-bit random key doesn't
 * need one. Checking a key is one hash and one map lookup by that hash, so it costs nothing per
 * request in an *arr app's API Key mode, where every request carries the key. A lookup by hash
 * leaks nothing useful through timing: an attacker learns at most about the hash of their own
 * guess.
 *
 * <p>At most {@value #MAX_KEYS} keys, and names are 1-{@value #MAX_NAME_LENGTH} characters with
 * no control characters. The hash-to-id map is rebuilt from the store after each change and
 * swapped in whole, so readers never lock.
 */
@ApplicationScoped
public class ApiKeys {

    static final int MAX_KEYS = 32;
    static final int MAX_NAME_LENGTH = 64;
    static final String KEY_PREFIX = "gtk_";
    private static final int KEY_BYTES = 32;
    private static final int ID_BYTES = 9;

    /** The view of a key the REST API and UI see - never the hash. */
    public record ApiKeyView(String id, String name, Instant createdAt) {
        static ApiKeyView from(StoredApiKey key) {
            return new ApiKeyView(key.id(), key.name(), key.createdAt());
        }
    }

    /** The one response that carries the key itself - creation. */
    public record CreatedApiKey(String id, String name, Instant createdAt, String key) {
    }

    @Inject
    AuthStore authStore;

    @Inject
    QbtSessions qbtSessions;

    private final SecureRandom random = new SecureRandom();
    private volatile Map<String, String> idByHash = Map.of();

    @PostConstruct
    void init() {
        rebuildIndex();
    }

    List<ApiKeyView> list() {
        return authStore.apiKeys().stream().map(ApiKeyView::from).toList();
    }

    /** Throws IllegalArgumentException for a bad name and IllegalStateException at the cap.
     * synchronized: creation is rare, and the cap check and the add must not interleave. */
    synchronized CreatedApiKey create(String name) {
        String trimmed = validateName(name);
        if (authStore.apiKeys().size() >= MAX_KEYS) {
            throw new IllegalStateException("At most " + MAX_KEYS + " API keys - revoke one first");
        }
        String key = KEY_PREFIX + randomBase64Url(KEY_BYTES);
        StoredApiKey stored = new StoredApiKey(randomBase64Url(ID_BYTES), trimmed, Instant.now(), sha256Hex(key));
        authStore.addApiKey(stored);
        rebuildIndex();
        return new CreatedApiKey(stored.id(), stored.name(), stored.createdAt(), key);
    }

    /** Revoking drops every /api/v2 session logged in with the key at once, like a password
     * change does for native sessions (design_docs/0094). Returns whether it existed. */
    synchronized boolean revoke(String id) {
        boolean removed = authStore.removeApiKey(id);
        if (removed) {
            rebuildIndex();
            qbtSessions.dropForKey(id);
        }
        return removed;
    }

    /** The id of the key, if it's a current one. */
    Optional<String> verify(String key) {
        if (key == null || !key.startsWith(KEY_PREFIX)) {
            return Optional.empty();
        }
        return Optional.ofNullable(idByHash.get(sha256Hex(key)));
    }

    boolean exists(String id) {
        return idByHash.containsValue(id);
    }

    private void rebuildIndex() {
        idByHash = authStore.apiKeys().stream()
                .collect(Collectors.toUnmodifiableMap(StoredApiKey::keyHash, StoredApiKey::id, (a, b) -> a));
    }

    private static String validateName(String name) {
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("A key name must be 1-" + MAX_NAME_LENGTH + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("A key name can't contain control characters");
        }
        return trimmed;
    }

    private String randomBase64Url(int bytes) {
        byte[] buffer = new byte[bytes];
        random.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
