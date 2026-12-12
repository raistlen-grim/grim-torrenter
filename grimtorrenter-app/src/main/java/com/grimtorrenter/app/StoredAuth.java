package com.grimtorrenter.app;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.List;

/** auth.json's on-disk shape - the current PasswordHasher-encoded hash string (null if no
 * password has ever been set), and the API keys for the qBittorrent-compatible API
 * (design_docs/0107), each stored as a hash only. Deliberately its own file, never merged into
 * Settings/settings.json (which GET /api/settings echoes back verbatim) - see design_docs/0061.
 * apiKeys is absent from an auth.json written before API keys existed, and reads back empty. */
record StoredAuth(String passwordHash, List<StoredApiKey> apiKeys) {

    @JsonCreator
    StoredAuth {
        apiKeys = apiKeys == null ? List.of() : List.copyOf(apiKeys);
    }

    StoredAuth(String passwordHash) {
        this(passwordHash, List.of());
    }

    StoredAuth withPasswordHash(String newPasswordHash) {
        return new StoredAuth(newPasswordHash, apiKeys);
    }

    StoredAuth withApiKeys(List<StoredApiKey> newApiKeys) {
        return new StoredAuth(passwordHash, newApiKeys);
    }
}
