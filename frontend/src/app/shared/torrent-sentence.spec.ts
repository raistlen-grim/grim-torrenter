import { Torrent } from '../models/torrent.model';
import { isComplete, torrentFigures, torrentSentence } from './torrent-sentence';

function torrent(fields: Partial<Torrent>): Torrent {
  return {
    state: 'DOWNLOADING',
    etaStatus: 'ESTIMATE',
    etaSeconds: 720,
    progress: 0.5,
    totalLength: 2 * 1024 * 1024 * 1024,
    bytesDownloaded: 1024 * 1024 * 1024,
    lifetimeUploadedBytes: 0,
    connectedPeers: 22,
    completedPieces: 50,
    totalPieces: 100,
    unavailablePieces: 0,
    downloadRateBytesPerSec: 3 * 1024 * 1024,
    uploadRateBytesPerSec: 0,
    downloadCapped: false,
    uploadCapped: false,
    lastError: null,
    ...fields,
  } as Torrent;
}

describe('torrentSentence', () => {
  it('describes a healthy download with rate, peers and time left', () => {
    expect(torrentSentence(torrent({}))).toEqual({
      text: 'Downloading at 3.0 MB/s from 22 peers. 12m 0s left.',
      tone: 'normal',
    });
  });

  it('uses the singular for one peer and notes a limit that is holding it back', () => {
    const sentence = torrentSentence(torrent({ connectedPeers: 1, downloadCapped: true }));
    expect(sentence.text).toBe('Downloading at 3.0 MB/s from 1 peer. 12m 0s left. At its download limit.');
  });

  it('marks unavailable pieces and a stall as needing attention', () => {
    expect(torrentSentence(torrent({ etaStatus: 'UNAVAILABLE', unavailablePieces: 37 }))).toEqual({
      text: "Can't finish yet. 37 pieces are not held by any connected peer.",
      tone: 'attention',
    });
    expect(torrentSentence(torrent({ etaStatus: 'UNAVAILABLE', unavailablePieces: 1 })).text).toBe(
      "Can't finish yet. 1 piece is not held by any connected peer.",
    );
    expect(torrentSentence(torrent({ etaStatus: 'STALLED' })).tone).toBe('attention');
  });

  it('does not treat looking for peers or waiting on them as a problem', () => {
    expect(torrentSentence(torrent({ etaStatus: 'NO_PEERS' }))).toEqual({
      text: 'Looking for peers.',
      tone: 'normal',
    });
    expect(torrentSentence(torrent({ etaStatus: 'CHOKED' })).tone).toBe('normal');
  });

  it('shows the server error for a torrent in the error state', () => {
    expect(torrentSentence(torrent({ state: 'ERROR', lastError: 'Files are missing' }))).toEqual({
      text: 'Stopped: Files are missing',
      tone: 'attention',
    });
    expect(torrentSentence(torrent({ state: 'ERROR' })).text).toBe('Stopped by an error.');
  });

  it('says files are missing whatever state the torrent sits in', () => {
    const missing = { text: 'Files are missing from disk.', tone: 'attention' };
    expect(torrentSentence(torrent({ state: 'ERROR', lastError: 'm', missingFiles: true }))).toEqual(missing);
    expect(torrentSentence(torrent({ state: 'STOPPED', missingFiles: true }))).toEqual(missing);
  });

  it('says how many files are missing when the server sent the counts', () => {
    const missing = { state: 'ERROR', missingFiles: true } as const;
    expect(torrentSentence(torrent({ ...missing, fileCount: 1, missingFileCount: 1 })).text).toBe(
      'The file is missing from disk.',
    );
    expect(torrentSentence(torrent({ ...missing, fileCount: 5, missingFileCount: 3 })).text).toBe(
      '3 of 5 files are missing from disk.',
    );
    expect(torrentSentence(torrent({ ...missing, fileCount: 5, missingFileCount: 5 })).text).toBe(
      'Files are missing from disk.',
    );
  });

  it('distinguishes seeding to someone, to nobody, and with no peers', () => {
    const seeding = { state: 'SEEDING', completedPieces: 100 } as const;
    expect(torrentSentence(torrent({ ...seeding, uploadRateBytesPerSec: 512 * 1024 })).text).toBe(
      'Seeding at 512.0 KB/s.',
    );
    expect(torrentSentence(torrent({ ...seeding, connectedPeers: 4 })).text).toBe(
      'Seeding. Nobody is downloading it right now.',
    );
    expect(torrentSentence(torrent({ ...seeding, connectedPeers: 0 })).text).toBe(
      'Seeding. No peers connected.',
    );
  });

  it('says where a paused torrent stopped', () => {
    expect(torrentSentence(torrent({ state: 'STOPPED', progress: 0.61 })).text).toBe('Paused at 61%.');
    expect(torrentSentence(torrent({ state: 'STOPPED', completedPieces: 100 })).text).toBe(
      'Paused. Everything is downloaded.',
    );
  });

  it('has a sentence for a magnet whose details have not arrived', () => {
    expect(torrentSentence(torrent({ state: 'FETCHING_METADATA' })).text).toBe(
      'Waiting for a peer to send the torrent details.',
    );
    expect(torrentSentence(torrent({ state: 'METADATA_STOPPED' })).text).toBe(
      'Paused before the torrent details arrived.',
    );
  });
});

describe('torrentFigures', () => {
  it('shows progress and size while incomplete', () => {
    expect(torrentFigures(torrent({}))).toBe('50% of 2.0 GB');
  });

  it('shows size and ratio once complete', () => {
    const done = torrent({
      completedPieces: 100,
      bytesDownloaded: 2 * 1024 * 1024 * 1024,
      lifetimeUploadedBytes: 3 * 1024 * 1024 * 1024,
    });
    expect(isComplete(done)).toBe(true);
    expect(torrentFigures(done)).toBe('2.0 GB · ratio 1.50');
  });

  it('is empty for a magnet with no details yet', () => {
    expect(torrentFigures(torrent({ state: 'FETCHING_METADATA', totalLength: 0 }))).toBe('');
  });
});
