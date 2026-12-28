/** Matches the backend's AttentionView: what needs the user, decided by the server. An item is
 * a kind and fields; this client chooses the words. See design_docs/0110. */
export type AttentionKind = 'TORRENT_ERROR' | 'HEALTH' | 'NOT_PROGRESSING';

export interface AttentionItem {
  /** Stable across updates: the kind plus the info hash or check name. */
  id: string;
  kind: AttentionKind;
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
}

export interface Attention {
  items: AttentionItem[];
}
