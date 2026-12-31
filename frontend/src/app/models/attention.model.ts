/** Matches the backend's AttentionView: what needs the user, decided by the server. An item is
 * a kind and fields; this client chooses the words. See design_docs/0110 and 0115. */
export type AttentionKind =
  | 'CUT_OFF'
  | 'TORRENT_ERROR'
  | 'HEALTH'
  | 'NOT_PROGRESSING'
  // Something added that never became a torrent (design_docs/0116). reason is MAGNET or
  // WATCH_FOLDER, message is what happened; infoHash is a magnet's, with no torrent to open.
  | 'ADD_FAILED'
  | 'FINISHED';

/** What an item is: something wrong, or something the user was waiting for. Not whether they
 * will act on it - a notice can prompt action too. FINISHED is the only notice. */
export type AttentionLevel = 'PROBLEM' | 'NOTICE';

export interface AttentionItem {
  /** Stable across updates: the kind plus the info hash or check name. */
  id: string;
  kind: AttentionKind;
  level: AttentionLevel;
  /** Whether the user can dismiss it. False for a state that clears itself. */
  dismissible: boolean;
  /** When this began, as far as the server has observed; 0 if unknown. */
  sinceEpochMillis: number;
  /** The torrent, for TORRENT_ERROR and NOT_PROGRESSING; null for HEALTH. */
  infoHash: string | null;
  name: string | null;
  /** NOT_PROGRESSING only: the ETA status that explains it - NO_PEERS, UNAVAILABLE, CHOKED or
   * STALLED. */
  reason: string | null;
  unavailablePieces: number;
  connectedPeers: number;
  /** TORRENT_ERROR only: files the torrent wants are gone from disk (design_docs/0088). */
  missingFiles: boolean;
  /** HEALTH only: the health check's stable name (design_docs/0086). */
  check: string | null;
  /** The torrent's error, or the health check's message - text the server writes. */
  message: string | null;
  /** CUT_OFF only: how many distinct trackers the running torrents use. */
  trackersInUse: number;
  /** CUT_OFF only: every one of them failed at the name lookup - the sign of a machine or
   * container with no working network at all. */
  namesNotResolving: boolean;
  /** FINISHED only: it is seeding now. */
  seeding: boolean;
  /** FINISHED only: its files are being checked now, so whether it will seed isn't known yet. */
  checking: boolean;
  /** FINISHED only: it has been started and is contacting trackers, moments before it seeds. */
  starting: boolean;
  /** FINISHED only: the ratio it will stop at, its own or the global default; null for none. */
  seedRatioLimit: number | null;
  /** FINISHED only: how long it will seed for; null for no limit. */
  seedTimeLimitMinutes: number | null;
  /** FINISHED only: uploaded over the torrent's whole life. */
  uploadedBytes: number;
  /** FINISHED only: where its content is, as a path worth showing; relative to the downloads
   * folder when pathInDownloadsFolder says so. See design_docs/0118. */
  path: string | null;
  pathInDownloadsFolder: boolean;
}

export interface Attention {
  items: AttentionItem[];
  /** The server's counts, shown as they are: it may send fewer notices than it counts. */
  problemCount: number;
  noticeCount: number;
  /** How long a notice stays before the server drops it unasked. */
  noticeRetentionDays: number;
  /** Notices not sent, because only the newest are. */
  moreFinished: number;
}

/** What the page says about the notices as a group. */
export interface AttentionNotices {
  retentionDays: number;
  more: number;
}

/** The two numbers beside "Inbox", kept apart (design_docs/0115). */
export interface AttentionCounts {
  problems: number;
  notices: number;
}
