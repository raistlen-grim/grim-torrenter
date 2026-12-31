import { AttentionItem } from '../models/attention.model';
import { attentionCard, standingFor } from './attention-card';

const NOW = 1_000_000_000_000;
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;

function item(fields: Partial<AttentionItem>): AttentionItem {
  return {
    id: 'x',
    kind: 'NOT_PROGRESSING',
    level: 'PROBLEM',
    dismissible: false,
    sinceEpochMillis: NOW - 3 * HOUR,
    infoHash: 'aa',
    name: 'Sintel',
    reason: 'STALLED',
    unavailablePieces: 0,
    connectedPeers: 9,
    missingFiles: false,
    check: null,
    message: null,
    trackersInUse: 0,
    namesNotResolving: false,
    seeding: false,
    checking: false,
    starting: false,
    seedRatioLimit: null,
    seedTimeLimitMinutes: null,
    uploadedBytes: 0,
    path: null,
    pathInDownloadsFolder: false,
    ...fields,
  };
}

describe('standingFor', () => {
  it('uses the largest whole unit', () => {
    expect(standingFor(NOW - 40 * MINUTE, NOW)).toBe('40 minutes');
    expect(standingFor(NOW - 90 * MINUTE, NOW)).toBe('1 hour');
    expect(standingFor(NOW - 47 * HOUR, NOW)).toBe('47 hours');
    expect(standingFor(NOW - 72 * HOUR, NOW)).toBe('3 days');
  });

  it('is empty when the server does not know since when', () => {
    expect(standingFor(0, NOW)).toBe('');
  });

  it('never says zero minutes', () => {
    expect(standingFor(NOW - 5_000, NOW)).toBe('1 minute');
  });
});

describe('attentionCard', () => {
  it('words a download with unavailable pieces', () => {
    const card = attentionCard(item({ reason: 'UNAVAILABLE', unavailablePieces: 37 }), NOW);
    expect(card.heading).toBe('Sintel');
    expect(card.text).toBe('Not downloading for 3 hours.');
    expect(card.detail).toBe('37 pieces you still need are not held by any of the 9 connected peers.');
    expect(card.action).toBe('lookForPeers');
  });

  it('words each of the other reasons', () => {
    expect(attentionCard(item({ reason: 'NO_PEERS', connectedPeers: 0 }), NOW).detail).toBe(
      'No peers are connected.',
    );
    expect(attentionCard(item({ reason: 'CHOKED', connectedPeers: 1 }), NOW).detail).toBe(
      '1 peer has what you need, but none is sending.',
    );
    expect(attentionCard(item({ reason: 'STALLED' }), NOW).detail).toBe(
      '9 peers are connected, but nothing is arriving.',
    );
  });

  it('offers a recheck or a remove for missing files and shows the error otherwise', () => {
    const missing = attentionCard(item({ kind: 'TORRENT_ERROR', missingFiles: true, message: 'm' }), NOW);
    expect(missing.text).toBe('Files are missing from disk, noticed 3 hours ago.');
    expect(missing.action).toBe('missingFiles');
    expect(missing.detail).toBe(
      'If you moved them, remove the torrent. To download what is missing, check the files again.',
    );

    const failed = attentionCard(
      item({ kind: 'TORRENT_ERROR', message: 'Disk full', sinceEpochMillis: 0 }),
      NOW,
    );
    expect(failed.text).toBe('Stopped by an error.');
    expect(failed.detail).toBe('Disk full');
    expect(failed.action).toBe('none');
  });

  it('names a health check and passes on the server message', () => {
    const card = attentionCard(
      item({ kind: 'HEALTH', check: 'downloads', message: '/downloads is not writable', infoHash: null, name: null }),
      NOW,
    );
    expect(card.heading).toBe('Downloads folder');
    expect(card.text).toBe('/downloads is not writable');
    expect(card.action).toBe('engine');
    expect(card.infoHash).toBeNull();
  });

  it('says the engine is cut off, and what to restart when names are not resolving', () => {
    const cutOff = item({
      kind: 'CUT_OFF',
      infoHash: null,
      name: null,
      reason: null,
      sinceEpochMillis: NOW - 40 * MINUTE,
      trackersInUse: 10,
    });

    const blocked = attentionCard(cutOff, NOW);
    expect(blocked.heading).toBe("GrimTorrenter can't reach the network");
    expect(blocked.text).toBe(
      'None of the 10 trackers in use has answered for 40 minutes, and no peer is connected.',
    );
    expect(blocked.detail).toContain('firewall');
    expect(blocked.action).toBe('engine');
    expect(blocked.infoHash).toBeNull();

    const noNetwork = attentionCard({ ...cutOff, namesNotResolving: true }, NOW);
    expect(noNetwork.detail).toContain('restart it');
  });

  it('words something that was added and never arrived, and lets it be dismissed', () => {
    const magnet = attentionCard(
      item({ kind: 'ADD_FAILED', dismissible: true, reason: 'MAGNET', infoHash: 'aa', message: 'No peer had the details', sinceEpochMillis: NOW - 2 * 3_600_000 }),
      NOW,
    );
    expect(magnet.heading).toBe('A magnet link could not be added');
    expect(magnet.text).toBe('GrimTorrenter gave up on it 2 hours ago. Nothing was added.');
    expect(magnet.detail).toBe('No peer had the details');
    expect(magnet.dismissible).toBe(true);
    // The info hash is the magnet's; there is no torrent page to open.
    expect(magnet.infoHash).toBeNull();
    expect(magnet.action).toBe('activity');

    const file = attentionCard(
      item({ kind: 'ADD_FAILED', dismissible: true, reason: 'WATCH_FOLDER', message: 'Watch folder: could not add a.torrent', sinceEpochMillis: 0 }),
      NOW,
    );
    expect(file.heading).toBe('A watch folder file could not be added');
    expect(file.text).toBe('It was moved to the watch folder’s “failed” folder.');
  });

  it('does not offer to dismiss a state that clears itself', () => {
    expect(attentionCard(item({ kind: 'TORRENT_ERROR', infoHash: 'aa' }), NOW).dismissible).toBe(false);
  });
});
