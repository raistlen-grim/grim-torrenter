package com.grimtorrenter.app;

import java.time.Instant;

/** One API key as auth.json holds it (design_docs/0107): a random id (what the UI and REST name
 * it by), the user's name for it ("sonarr"), when it was made, and the lowercase-hex SHA-256 of
 * the key itself. The key is shown once, at creation, and never stored. */
record StoredApiKey(String id, String name, Instant createdAt, String keyHash) {
}
