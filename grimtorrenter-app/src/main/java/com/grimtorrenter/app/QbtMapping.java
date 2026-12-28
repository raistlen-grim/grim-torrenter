package com.grimtorrenter.app;

import com.grimtorrenter.engine.torrent.TorrentState;

import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;

/**
 * The pure translations between this app's model and qBittorrent's (design_docs/0107): torrent
 * states, seeding-limit values and the {@code torrents/info} filters. No beans and no I/O, so
 * each table in the design doc is tested here row by row.
 */
final class QbtMapping {

    /** qBittorrent's "no estimate" ETA. Sonarr treats it, anything negative and anything over a
     * year as unknown. */
    static final long NO_ETA = 8_640_000;

    /** qBittorrent's per-torrent limit values: -2 inherit the global limit, -1 no limit. */
    static final int LIMIT_GLOBAL = -2;
    static final int LIMIT_NONE = -1;

    static final String META_DL = "metaDL";
    static final String STOPPED_DL = "stoppedDL";
    static final String STOPPED_UP = "stoppedUP";

    private static final Set<String> DOWNLOADING_STATES =
            Set.of("downloading", META_DL, "stalledDL", "checkingDL", "queuedDL", STOPPED_DL, "forcedDL");
    private static final Set<String> SEEDING_STATES =
            Set.of("uploading", "stalledUP", "checkingUP", "queuedUP", "forcedUP");
    private static final Set<String> STOPPED_STATES = Set.of(STOPPED_DL, STOPPED_UP);
    private static final Set<String> ERRORED_STATES = Set.of("error", "missingFiles");

    private QbtMapping() {
    }

    /**
     * A torrent's qBittorrent state. Missing files win over STOPPED/ERROR, as the view's own
     * flag does. "Stalled" means running with no data moving by the server's 5 s rate, as in
     * qBittorrent.
     */
    static String state(TorrentState state, boolean complete, boolean missingFiles,
                        long downloadRateBytesPerSec, long uploadRateBytesPerSec) {
        if (missingFiles) {
            return "missingFiles";
        }
        return switch (state) {
            case STARTING -> complete ? "queuedUP" : "queuedDL";
            case VERIFYING -> complete ? "checkingUP" : "checkingDL";
            case DOWNLOADING -> downloadRateBytesPerSec > 0 ? "downloading" : "stalledDL";
            case SEEDING -> uploadRateBytesPerSec > 0 ? "uploading" : "stalledUP";
            case STOPPED -> complete ? STOPPED_UP : STOPPED_DL;
            case ERROR -> "error";
        };
    }

    /** A pending magnet's state: fetching metadata, or stopped before it had any. */
    static String pendingState(boolean stopped) {
        return stopped ? STOPPED_DL : META_DL;
    }

    /** SeedingLimitOverride's ratio (< 0 inherit, 0 none, > 0 the limit) as qBittorrent's. */
    static double ratioLimitOut(double override) {
        if (override < 0) {
            return LIMIT_GLOBAL;
        }
        return override == 0 ? LIMIT_NONE : override;
    }

    /** SeedingLimitOverride's minutes as qBittorrent's seeding_time_limit, also in minutes. */
    static long seedingTimeLimitOut(long overrideMinutes) {
        if (overrideMinutes < 0) {
            return LIMIT_GLOBAL;
        }
        return overrideMinutes == 0 ? LIMIT_NONE : overrideMinutes;
    }

    /**
     * qBittorrent's ratioLimit as the override's value: -2 (or any value below -1) inherits, -1
     * is no limit, a positive value is that limit. qBittorrent's 0 ("stop as soon as complete")
     * has no equivalent and becomes no limit, so the torrent seeds longer than asked, never
     * shorter. Empty when the parameter was absent, so the caller keeps the current value.
     *
     * @throws NumberFormatException for a value that isn't a number
     */
    static OptionalDouble ratioLimitIn(String value) {
        if (value == null || value.isBlank()) {
            return OptionalDouble.empty();
        }
        double parsed = Double.parseDouble(value.strip());
        if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
            throw new NumberFormatException("Not a finite number: " + value);
        }
        if (parsed < LIMIT_NONE) {
            return OptionalDouble.of(-1);
        }
        return OptionalDouble.of(parsed > 0 ? parsed : 0);
    }

    /** As ratioLimitIn(), for seedingTimeLimit in minutes. */
    static OptionalLong seedingTimeLimitIn(String value) {
        if (value == null || value.isBlank()) {
            return OptionalLong.empty();
        }
        long parsed = Long.parseLong(value.strip());
        if (parsed < LIMIT_NONE) {
            return OptionalLong.of(-1);
        }
        return OptionalLong.of(Math.max(parsed, 0));
    }

    /** Whether a limit value is qBittorrent's 0, which has no equivalent here. */
    static boolean isStopWhenComplete(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            return Double.parseDouble(value.strip()) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * qBittorrent's {@code filter} values for {@code torrents/info}, matched on the mapped state
     * and rates. An absent or unknown filter matches everything, as in qBittorrent.
     */
    static boolean matchesFilter(String filter, String qbtState, long downloadRateBytesPerSec,
                                 long uploadRateBytesPerSec) {
        if (filter == null) {
            return true;
        }
        boolean active = downloadRateBytesPerSec > 0 || uploadRateBytesPerSec > 0;
        return switch (filter.toLowerCase(Locale.ROOT)) {
            case "downloading" -> DOWNLOADING_STATES.contains(qbtState);
            case "seeding" -> SEEDING_STATES.contains(qbtState);
            case "completed" -> qbtState.endsWith("UP") || qbtState.equals("uploading");
            case "stopped", "paused" -> STOPPED_STATES.contains(qbtState);
            case "running", "resumed" -> !STOPPED_STATES.contains(qbtState);
            case "active" -> active;
            case "inactive" -> !active;
            case "stalled" -> qbtState.equals("stalledDL") || qbtState.equals("stalledUP");
            case "stalled_uploading" -> qbtState.equals("stalledUP");
            case "stalled_downloading" -> qbtState.equals("stalledDL");
            case "checking" -> qbtState.startsWith("checking");
            case "errored" -> ERRORED_STATES.contains(qbtState);
            default -> true;
        };
    }
}
