import { Tracker } from '../models/torrent.model';
import { plainRow, relativeTime, trackerRow } from './tracker-facts';

const NOW = Date.parse('2026-12-28T12:00:00Z');

function tracker(fields: Partial<Tracker>): Tracker {
  return {
    url: 'udp://tracker.example.org:1337/announce',
    tier: 0,
    status: 'WORKING',
    lastAnnouncedAt: '2026-12-28T11:55:00Z',
    nextAnnounceAt: '2026-12-28T12:25:00Z',
    lastError: null,
    seeders: 12,
    leechers: 1,
    peers: 9,
    ...fields,
  };
}

describe('relativeTime', () => {
  it('words past and future instants', () => {
    expect(relativeTime('2026-12-28T11:55:00Z', NOW)).toBe('5 minutes ago');
    expect(relativeTime('2026-12-28T12:25:00Z', NOW)).toBe('in 25 minutes');
    expect(relativeTime('2026-12-28T14:00:00Z', NOW)).toBe('in 2 hours');
    expect(relativeTime('2026-12-28T12:00:20Z', NOW)).toBe('in under a minute');
  });

  it('is null without a readable time', () => {
    expect(relativeTime(null, NOW)).toBeNull();
    expect(relativeTime('not a date', NOW)).toBeNull();
  });
});

describe('trackerRow', () => {
  it('fills every column for an answering tracker', () => {
    expect(trackerRow(tracker({}), NOW)).toEqual({
      key: 'udp://tracker.example.org:1337/announce',
      name: 'udp://tracker.example.org:1337',
      status: 'Answering',
      error: '',
      quiet: false,
      seeders: '12',
      downloaders: '1',
      peers: '9',
      lastAsked: '5 minutes ago',
      asksAgain: 'in 25 minutes',
      tier: '1',
    });
  });

  it('keeps a failing tracker quiet, with its error and its last known figures', () => {
    const row = trackerRow(tracker({ status: 'ERROR', lastError: 'Timed out' }), NOW);
    expect(row.status).toBe('Not answering');
    expect(row.error).toBe('Timed out');
    expect(row.quiet).toBe(true);
    expect(row.seeders).toBe('12');
  });

  it('has no error to show when the server gave no reason, or the tracker has since answered', () => {
    expect(trackerRow(tracker({ status: 'ERROR' }), NOW).error).toBe('');
    expect(trackerRow(tracker({ lastError: 'Timed out' }), NOW).error).toBe('');
  });

  it('shows a dash for what a tracker has not said yet', () => {
    const row = trackerRow(
      tracker({ status: 'UNKNOWN', lastAnnouncedAt: null, nextAnnounceAt: null, seeders: null, leechers: null, peers: null }),
      NOW,
    );
    expect(row.status).toBe('Not asked yet');
    expect([row.seeders, row.downloaders, row.peers, row.lastAsked, row.asksAgain]).toEqual(['—', '—', '—', '—', '—']);
  });

  it('says a request is due when its time has passed', () => {
    expect(trackerRow(tracker({ nextAnnounceAt: '2026-12-28T11:59:00Z' }), NOW).asksAgain).toBe('Due now');
  });

  it('falls back to the whole address when it is not a URL', () => {
    expect(trackerRow(tracker({ url: 'nonsense' }), NOW).name).toBe('nonsense');
  });
});

describe('plainRow', () => {
  it('has a name and a status and dashes for the figures', () => {
    const row = plainRow('DHT', 'In use');
    expect(row.status).toBe('In use');
    expect(row.quiet).toBe(false);
    expect(row.peers).toBe('—');
  });
});
