package com.grimtorrenter.engine.torrent;

/**
 * How a torrent came to be in the library, recorded once when it is added and kept with its
 * record (design_docs/0115). A fact about the torrent, not a judgement: what to do with it - the
 * attention list can leave out the downloads another app asked for - is decided by whoever
 * reads it.
 *
 * <p>A torrent added before this existed has none, and stays that way: unknown is not guessed.
 */
public enum AddedVia {
    /** GrimTorrenter's own REST API: the web UI, or any client written against it. */
    REST_API,
    /** The qBittorrent-compatible API - in practice another app (Sonarr, Radarr and the like)
     * adding what it wants downloaded. */
    QBITTORRENT_API,
    /** A file dropped in the watch folder. */
    WATCH_FOLDER
}
