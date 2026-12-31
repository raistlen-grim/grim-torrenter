import { AttentionItem } from '../models/attention.model';
import { healthCheckLabel } from '../engine-page/health-labels';
import { standingFor } from '../shared/standing-for';
import { MISSING_FILES_ADVICE } from '../shared/torrent-sentence';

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
  /** The torrent to open; null when there is none. */
  infoHash: string | null;
  /** Which buttons to offer beside "Open". 'missingFiles' offers two, since the app can't tell
   * files moved on purpose from files lost: check them again, or remove the torrent. */
  action: 'missingFiles' | 'lookForPeers' | 'engine' | 'activity' | 'none';
  /** Whether the user can dismiss it. True for something that is over, false for a state that
   * clears itself. The server says which. */
  dismissible: boolean;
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
        dismissible: item.dismissible,
        heading: item.name ?? 'A torrent',
        text: item.missingFiles
          ? `Files are missing from disk${lasting ? `, noticed ${lasting} ago` : ''}.`
          : `Stopped by an error${lasting ? ` ${lasting} ago` : ''}.`,
        detail: item.missingFiles
          ? MISSING_FILES_ADVICE
          : (item.message ?? ''),
        infoHash: item.infoHash,
        action: item.missingFiles ? 'missingFiles' : 'none',
      };
    case 'NOT_PROGRESSING':
      return {
        id: item.id,
        dismissible: item.dismissible,
        heading: item.name ?? 'A torrent',
        text: `Not downloading${lasting ? ` for ${lasting}` : ''}.`,
        detail: notProgressingDetail(item),
        infoHash: item.infoHash,
        action: 'lookForPeers',
      };
    case 'CUT_OFF':
      return {
        id: item.id,
        dismissible: item.dismissible,
        heading: "GrimTorrenter can't reach the network",
        text: `None of the ${count(item.trackersInUse, 'tracker', 'trackers')} in use has answered${lasting ? ` for ${lasting}` : ''}, and no peer is connected.`,
        detail: item.namesNotResolving
          ? "Names aren't resolving, which usually means this machine or container has lost its network. If it uses another container's network, such as a VPN container, restart it."
          : 'Something is probably blocking it: a firewall, or a VPN that has dropped. The Engine page has more.',
        infoHash: null,
        action: 'engine',
      };
    case 'HEALTH':
      return {
        id: item.id,
        dismissible: item.dismissible,
        heading: item.check ? healthCheckLabel(item.check) : 'The engine',
        text: item.message ?? 'Something in the engine needs a look.',
        detail: '',
        infoHash: null,
        action: 'engine',
      };
    case 'ADD_FAILED':
      return {
        id: item.id,
        dismissible: item.dismissible,
        heading:
          item.reason === 'WATCH_FOLDER'
            ? 'A watch folder file could not be added'
            : 'A magnet link could not be added',
        text:
          item.reason === 'WATCH_FOLDER'
            ? `It was moved to the watch folder’s “failed” folder${lasting ? ` ${lasting} ago` : ''}.`
            : `GrimTorrenter gave up on it${lasting ? ` ${lasting} ago` : ''}. Nothing was added.`,
        detail: item.message ?? '',
        // The info hash is the magnet's: there is no torrent to open.
        infoHash: null,
        action: 'activity',
      };
    case 'FINISHED':
      // A notice, worded by finishedCard(); the Inbox never passes one here.
      return {
        id: item.id,
        dismissible: item.dismissible,
        heading: item.name ?? 'A torrent',
        text: 'Finished.',
        detail: '',
        infoHash: item.infoHash,
        action: 'none',
      };
  }
}
