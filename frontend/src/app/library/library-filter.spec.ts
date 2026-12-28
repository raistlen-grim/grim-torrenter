import { Torrent, TorrentState } from '../models/torrent.model';
import {
  STATE_FILTERS,
  matchesLabels,
  matchesSearch,
  matchesState,
  sortTorrents,
} from './library-filter';

function torrent(fields: Partial<Torrent>): Torrent {
  return {
    infoHash: 'aa',
    name: 'torrent',
    state: 'SEEDING',
    labelIds: [],
    progress: 1,
    totalLength: 0,
    bytesDownloaded: 0,
    lifetimeUploadedBytes: 0,
    downloadRateBytesPerSec: 0,
    uploadRateBytesPerSec: 0,
    addedAt: null,
    ...fields,
  } as Torrent;
}

describe('matchesState', () => {
  it('puts every state in exactly one group besides all', () => {
    const states: TorrentState[] = [
      'DOWNLOADING',
      'VERIFYING',
      'SEEDING',
      'STOPPED',
      'ERROR',
      'STARTING',
      'FETCHING_METADATA',
      'METADATA_STOPPED',
    ];
    const groups = STATE_FILTERS.map((filter) => filter.id).filter((id) => id !== 'all');
    for (const state of states) {
      const matched = groups.filter((group) => matchesState(torrent({ state }), group));
      expect(matched.length, state).toBe(1);
    }
  });

  it('counts a stopped pending magnet as paused and a fetching one as downloading', () => {
    expect(matchesState(torrent({ state: 'METADATA_STOPPED' }), 'paused')).toBe(true);
    expect(matchesState(torrent({ state: 'FETCHING_METADATA' }), 'downloading')).toBe(true);
  });
});

describe('matchesSearch', () => {
  const names = new Map([['l1', 'Open films']]);

  it('matches on name, ignoring case and surrounding spaces', () => {
    expect(matchesSearch(torrent({ name: 'Sintel (2010)' }), '  sintel ', names)).toBe(true);
    expect(matchesSearch(torrent({ name: 'Sintel (2010)' }), 'debian', names)).toBe(false);
  });

  it('matches on the name of a label the torrent carries', () => {
    expect(matchesSearch(torrent({ labelIds: ['l1'] }), 'films', names)).toBe(true);
    expect(matchesSearch(torrent({ labelIds: [] }), 'films', names)).toBe(false);
  });

  it('matches everything for blank text', () => {
    expect(matchesSearch(torrent({}), '   ', names)).toBe(true);
  });
});

describe('matchesLabels', () => {
  it('needs at least one of the chosen labels, and matches everything when none is chosen', () => {
    expect(matchesLabels(torrent({ labelIds: ['a'] }), [])).toBe(true);
    expect(matchesLabels(torrent({ labelIds: ['a'] }), ['a', 'b'])).toBe(true);
    expect(matchesLabels(torrent({ labelIds: ['c'] }), ['a', 'b'])).toBe(false);
  });
});

describe('sortTorrents', () => {
  it('puts the newest first and torrents with no date last', () => {
    const sorted = sortTorrents(
      [
        torrent({ infoHash: '1', name: 'old', addedAt: '2026-01-01T00:00:00Z' }),
        torrent({ infoHash: '2', name: 'undated', addedAt: null }),
        torrent({ infoHash: '3', name: 'new', addedAt: '2026-12-01T00:00:00Z' }),
      ],
      'added',
    );
    expect(sorted.map((t) => t.name)).toEqual(['new', 'old', 'undated']);
  });

  it('sorts names without regard to case and with numbers in order', () => {
    const sorted = sortTorrents(
      [torrent({ name: 'part 10' }), torrent({ name: 'Part 2' }), torrent({ name: 'alpha' })],
      'name',
    );
    expect(sorted.map((t) => t.name)).toEqual(['alpha', 'Part 2', 'part 10']);
  });

  it('keeps equal values in name order so idle rows do not shuffle', () => {
    const sorted = sortTorrents(
      [
        torrent({ name: 'b' }),
        torrent({ name: 'a' }),
        torrent({ name: 'c', downloadRateBytesPerSec: 5 }),
      ],
      'download',
    );
    expect(sorted.map((t) => t.name)).toEqual(['c', 'a', 'b']);
  });

  it('sorts by ratio, treating nothing downloaded as zero', () => {
    const sorted = sortTorrents(
      [
        torrent({ name: 'none' }),
        torrent({ name: 'high', bytesDownloaded: 10, lifetimeUploadedBytes: 30 }),
        torrent({ name: 'low', bytesDownloaded: 10, lifetimeUploadedBytes: 5 }),
      ],
      'ratio',
    );
    expect(sorted.map((t) => t.name)).toEqual(['high', 'low', 'none']);
  });

  it('does not change the array it was given', () => {
    const original = [torrent({ name: 'b' }), torrent({ name: 'a' })];
    sortTorrents(original, 'name');
    expect(original.map((t) => t.name)).toEqual(['b', 'a']);
  });
});
