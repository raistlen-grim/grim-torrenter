import { AttentionItem } from '../models/attention.model';
import { healthCheckLabel } from '../engine-page/health-labels';
import { standingFor } from '../shared/standing-for';

export { standingFor };

/**
 * One attention item as the Inbox shows it. Wording only (design_docs/0110): the server decided
 * the item exists, its kind, its reason and since when; this maps those to a heading, a
 * sentence or two, and which actions fit. No thresholds and no timers here.
 */
export interface AttentionCard {
  id: string;
  heading: string;
  /** What is wrong, in a sentence. */
  text: string;
  /** The reason or the server's own message, when there is more to say. */
  detail: string;
  infoHash: string | null;
  /** Which buttons to offer beside "Open". */
  action: 'recheck' | 'lookForPeers' | 'engine' | 'none';
}

function count(n: number, singular: string, plural: string): string {
  return n === 1 ? `1 ${singular}` : `${n} ${plural}`;
}

function notProgressingDetail(item: AttentionItem): string {
  switch (item.reason) {
    case 'NO_PEERS':
      return 'No peers are connected.';
    case 'UNAVAILABLE':
      return `${count(item.unavailablePieces, 'piece you still need is', 'pieces you still need are')} not held by any of the ${count(item.connectedPeers, 'connected peer', 'connected peers')}.`;
    case 'CHOKED':
      return `${count(item.connectedPeers, 'peer has', 'peers have')} what you need, but none is sending.`;
    case 'STALLED':
      return `${count(item.connectedPeers, 'peer is', 'peers are')} connected, but nothing is arriving.`;
    default:
      return '';
  }
}

export function attentionCard(item: AttentionItem, nowMillis: number): AttentionCard {
  const lasting = standingFor(item.sinceEpochMillis, nowMillis);
  switch (item.kind) {
    case 'TORRENT_ERROR':
      return {
        id: item.id,
        heading: item.name ?? 'A torrent',
        text: item.missingFiles
          ? `Files are missing from disk${lasting ? `, noticed ${lasting} ago` : ''}.`
          : `Stopped by an error${lasting ? ` ${lasting} ago` : ''}.`,
        detail: item.missingFiles
          ? 'Check the files again to download what is missing, or remove the torrent.'
          : (item.message ?? ''),
        infoHash: item.infoHash,
        action: item.missingFiles ? 'recheck' : 'none',
      };
    case 'NOT_PROGRESSING':
      return {
        id: item.id,
        heading: item.name ?? 'A torrent',
        text: `Not downloading${lasting ? ` for ${lasting}` : ''}.`,
        detail: notProgressingDetail(item),
        infoHash: item.infoHash,
        action: 'lookForPeers',
      };
    case 'HEALTH':
      return {
        id: item.id,
        heading: item.check ? healthCheckLabel(item.check) : 'The engine',
        text: item.message ?? 'Something in the engine needs a look.',
        detail: '',
        infoHash: null,
        action: 'engine',
      };
  }
}
