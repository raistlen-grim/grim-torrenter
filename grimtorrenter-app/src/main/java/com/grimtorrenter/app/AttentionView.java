package com.grimtorrenter.app;

import java.util.ArrayList;
import java.util.List;

/**
 * GET /api/attention and the "attention" WebSocket message: what needs the user, decided by the
 * server so every client shows the same list. An item is a kind and fields, not a sentence - the
 * client chooses the words. See design_docs/0110, and 0115 for levels, the counts, CUT_OFF and
 * FINISHED.
 *
 * @param items               problems first, in the order of Kind (failed adds newest first);
 *                            then notices, newest first
 * @param problemCount        how many items are problems
 * @param noticeCount         how many notices there are, including any not sent
 * @param noticeRetentionDays how long a notice stays before it is dropped unasked, so a client
 *                            can say so without its own copy of the number
 * @param moreFinished        notices not sent because only the newest MAX_NOTICES are
 */
public record AttentionView(List<Item> items, int problemCount, int noticeCount, int noticeRetentionDays,
                            int moreFinished) {

    /** How many notices are sent at most. The rest are counted, and every completion is in the
     * event log anyway. */
    static final int MAX_NOTICES = 50;

    /** The counts are the server's: a client shows them as they are and never works them out,
     * since the notices it is sent are capped. items must already be ordered as evaluate()
     * orders them - problems, then notices newest first. */
    static AttentionView of(List<Item> items) {
        List<Item> sent = new ArrayList<>();
        int problems = 0;
        int notices = 0;
        for (Item item : items) {
            if (item.level() == Level.PROBLEM) {
                problems++;
                sent.add(item);
            } else {
                notices++;
                if (notices <= MAX_NOTICES) {
                    sent.add(item);
                }
            }
        }
        return new AttentionView(List.copyOf(sent), problems, notices, AttentionService.NOTICE_RETENTION_DAYS,
                Math.max(0, notices - MAX_NOTICES));
    }

    /** What an item is, not whether the user will act on it - a notice can prompt action too. */
    public enum Level {
        /** Something is wrong. */
        PROBLEM,
        /** Something the user was waiting for has happened. */
        NOTICE
    }

    /** In the order the list is sorted: the engine being cut off first, since it explains
     * whatever follows it. */
    public enum Kind {
        /** Nothing can be reached: every tracker in use has been failing, and no running torrent
         * has had a connected peer, for a sustained time. One item for the whole engine.
         * trackersInUse and namesNotResolving say what was seen (design_docs/0115). */
        CUT_OFF,
        /** A torrent in the ERROR state. message is its error; missingFiles says whether a
         * recheck or a remove is the way out (design_docs/0088). */
        TORRENT_ERROR,
        /** A health check that is FAILED, or free space at WARNING. check and message are the
         * health report's own (design_docs/0086). */
        HEALTH,
        /** A torrent that has been downloading for a long time without one more verified piece.
         * reason is its ETA status - NO_PEERS, UNAVAILABLE, CHOKED or STALLED. */
        NOT_PROGRESSING,
        /** Something that was added and never became a torrent: a magnet link that gave up, or a
         * watch-folder file that could not be added. An event, not a state, so it stays until
         * dismissed or it expires. reason is MAGNET or WATCH_FOLDER, message is the event's own,
         * infoHash is the magnet's (there is no torrent to open). See design_docs/0116. */
        ADD_FAILED,
        /** A torrent that has every piece it wants. The only notice. seeding, the two limits, uploadedBytes and path say what it is doing now and
         * where the files are, so that nobody leaves a torrent seeding without knowing
         * (design_docs/0115). */
        FINISHED
    }

    /**
     * Fields that don't apply to a kind are null (or 0/false for the primitives).
     *
     * @param id                   stable across updates: the kind plus the info hash or check
     *                             name
     * @param dismissible          whether the user can dismiss it; false for a state that
     *                             clears itself
     * @param sinceEpochMillis     when this began (for FINISHED, when it completed), as far as
     *                             the server has observed; 0 if unknown
     * @param trackersInUse        CUT_OFF only: how many distinct trackers the running torrents
     *                             use
     * @param namesNotResolving    CUT_OFF only: every one of them failed at the name lookup, the
     *                             sign of a machine or container with no working network at all
     * @param seeding              FINISHED only: it is seeding now
     * @param checking             FINISHED only: its files are being checked now (after a
     *                             restart, or a recheck), so whether it will seed isn't known yet
     * @param starting             FINISHED only: it has been started and is contacting trackers,
     *                             a few seconds before it seeds
     * @param seedRatioLimit       FINISHED only: the ratio it will stop at, global default or
     *                             its own; null for none
     * @param seedTimeLimitMinutes FINISHED only: how long it will seed for; null for no limit
     * @param uploadedBytes        FINISHED only: uploaded over the torrent's whole life
     * @param path                 FINISHED only: where its content is, as a path worth showing
     *                             a person (design_docs/0118)
     * @param pathInDownloadsFolder FINISHED only: path is relative to the downloads folder,
     *                             not a whole path
     */
    public record Item(
            String id,
            Kind kind,
            Level level,
            boolean dismissible,
            long sinceEpochMillis,
            String infoHash,
            String name,
            String reason,
            int unavailablePieces,
            int connectedPeers,
            boolean missingFiles,
            String check,
            String message,
            int trackersInUse,
            boolean namesNotResolving,
            boolean seeding,
            boolean checking,
            boolean starting,
            Double seedRatioLimit,
            Long seedTimeLimitMinutes,
            long uploadedBytes,
            String path,
            boolean pathInDownloadsFolder) {

        static String finishedId(String infoHash) {
            return Kind.FINISHED + ":" + infoHash;
        }

        static Item cutOff(long since, int trackersInUse, boolean namesNotResolving) {
            return new Item(Kind.CUT_OFF.name(), Kind.CUT_OFF, Level.PROBLEM, false, since, null, null,
                    null, 0, 0, false, null, null, trackersInUse, namesNotResolving, false, false, false, null, null, 0, null, false);
        }

        static Item torrentError(String infoHash, String name, String message, boolean missingFiles, long since) {
            return new Item(Kind.TORRENT_ERROR + ":" + infoHash, Kind.TORRENT_ERROR, Level.PROBLEM, false, since,
                    infoHash, name, null, 0, 0, missingFiles, null, message, 0, false, false, false, false, null, null, 0, null, false);
        }

        static Item notProgressing(String infoHash, String name, String reason, int unavailablePieces,
                                   int connectedPeers, long since) {
            return new Item(Kind.NOT_PROGRESSING + ":" + infoHash, Kind.NOT_PROGRESSING, Level.PROBLEM, false, since,
                    infoHash, name, reason, unavailablePieces, connectedPeers, false, null, null, 0, false,
                    false, false, false, null, null, 0, null, false);
        }

        static Item health(String check, String message) {
            return new Item(Kind.HEALTH + ":" + check, Kind.HEALTH, Level.PROBLEM, false, 0, null, null,
                    null, 0, 0, false, check, message, 0, false, false, false, false, null, null, 0, null, false);
        }

        static Item addFailed(String id, long failedAt, String infoHash, String reason, String message) {
            return new Item(id, Kind.ADD_FAILED, Level.PROBLEM, true, failedAt, infoHash, null,
                    reason, 0, 0, false, null, message, 0, false, false, false, false, null, null, 0, null, false);
        }

        static Item finished(String infoHash, String name, long completedAt, boolean seeding, boolean checking,
                             boolean starting, Double seedRatioLimit, Long seedTimeLimitMinutes,
                             long uploadedBytes, ShownPaths.ShownPath shown) {
            return new Item(finishedId(infoHash), Kind.FINISHED, Level.NOTICE, true, completedAt, infoHash, name,
                    null, 0, 0, false, null, null, 0, false, seeding, checking, starting, seedRatioLimit,
                    seedTimeLimitMinutes, uploadedBytes, shown.path(), shown.inDownloadsFolder());
        }
    }
}
