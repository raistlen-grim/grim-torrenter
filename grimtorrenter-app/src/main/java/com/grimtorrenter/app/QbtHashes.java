package com.grimtorrenter.app;

import com.grimtorrenter.engine.metainfo.InfoHash;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * qBittorrent's {@code hashes} parameter (design_docs/0107): info hashes separated by {@code |},
 * or {@code all}. Accepted in either case, always used in lowercase. At most {@value #MAX_HASHES}
 * entries, and one malformed entry rejects the whole request (design_docs/0090).
 *
 * @param all   true for {@code all}; hashes is then empty
 * @param hashes the named hashes, deduplicated, in order
 */
record QbtHashes(boolean all, List<InfoHash> hashes) {

    static final int MAX_HASHES = 1000;
    private static final Pattern HEX_40 = Pattern.compile("[0-9a-fA-F]{40}");

    /** Empty for a missing, malformed or over-long parameter. */
    static Optional<QbtHashes> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String trimmed = value.strip();
        if (trimmed.equalsIgnoreCase("all")) {
            return Optional.of(new QbtHashes(true, List.of()));
        }
        String[] parts = trimmed.split("\\|", -1);
        if (parts.length > MAX_HASHES) {
            return Optional.empty();
        }
        Set<InfoHash> hashes = new LinkedHashSet<>();
        for (String part : parts) {
            Optional<InfoHash> hash = parseOne(part);
            if (hash.isEmpty()) {
                return Optional.empty();
            }
            hashes.add(hash.get());
        }
        return Optional.of(new QbtHashes(false, new ArrayList<>(hashes)));
    }

    /** One 40-character hex info hash, any case; empty if it isn't one. */
    static Optional<InfoHash> parseOne(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.strip();
        if (!HEX_40.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        return Optional.of(new InfoHash(trimmed.toLowerCase(Locale.ROOT)));
    }
}
