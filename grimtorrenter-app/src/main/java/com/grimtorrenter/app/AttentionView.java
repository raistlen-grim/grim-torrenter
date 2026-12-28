package com.grimtorrenter.app;

import java.util.List;

/**
 * GET /api/attention and the "attention" WebSocket message: what needs the user, decided by the
 * server so every client shows the same list. An item is a kind and fields, not a sentence - the
 * client chooses the words. See design_docs/0110.
 */
public record AttentionView(List<Item> items) {

    /** In the order the list is sorted: errors first. */
    public enum Kind {
        /** A torrent in the ERROR state. message is its error; missingFiles says whether a
         * recheck or a remove is the way out (design_docs/0088). */
        TORRENT_ERROR,
        /** A health check that is FAILED, or free space at WARNING. check and message are the
         * health report's own (design_docs/0086). */
        HEALTH,
        /** A torrent that has been downloading for a long time without one more verified piece.
         * reason is its ETA status - NO_PEERS, UNAVAILABLE, CHOKED or STALLED. */
        NOT_PROGRESSING
    }

    /**
     * Fields that don't apply to a kind are null (or 0/false for the primitives).
     *
     * @param id               stable across updates: the kind plus the info hash or check name
     * @param sinceEpochMillis when this began, as far as the server has observed; 0 if unknown
     */
    public record Item(
            String id,
            Kind kind,
            long sinceEpochMillis,
            String infoHash,
            String name,
            String reason,
            int unavailablePieces,
            int connectedPeers,
            boolean missingFiles,
            String check,
            String message) {

        static Item torrentError(String infoHash, String name, String message, boolean missingFiles, long since) {
            return new Item(Kind.TORRENT_ERROR + ":" + infoHash, Kind.TORRENT_ERROR, since, infoHash, name,
                    null, 0, 0, missingFiles, null, message);
        }

        static Item notProgressing(String infoHash, String name, String reason, int unavailablePieces,
                                   int connectedPeers, long since) {
            return new Item(Kind.NOT_PROGRESSING + ":" + infoHash, Kind.NOT_PROGRESSING, since, infoHash, name,
                    reason, unavailablePieces, connectedPeers, false, null, null);
        }

        static Item health(String check, String message) {
            return new Item(Kind.HEALTH + ":" + check, Kind.HEALTH, 0, null, null,
                    null, 0, 0, false, check, message);
        }
    }
}
