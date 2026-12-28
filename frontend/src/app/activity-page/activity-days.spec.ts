import { LibraryEvent } from '../models/events.model';
import { groupByDay, matchesActivityFilter, mergeEvents } from './activity-days';

function event(fields: Partial<LibraryEvent>): LibraryEvent {
  return {
    timestamp: '2026-12-28T02:14:00Z',
    type: 'ADDED',
    infoHash: 'aa',
    torrentName: 'torrent',
    message: null,
    ...fields,
  };
}

/** Local-time dates, so the tests hold in any time zone. */
function local(year: number, month: number, day: number, hour: number): string {
  return new Date(year, month - 1, day, hour).toISOString();
}

describe('matchesActivityFilter', () => {
  it('treats events with no torrent as engine events', () => {
    expect(matchesActivityFilter(event({ type: 'SERVER_STARTED', infoHash: null }), 'engine')).toBe(true);
    expect(matchesActivityFilter(event({}), 'engine')).toBe(false);
  });

  it('puts errors under problems but not a reached seeding limit', () => {
    expect(matchesActivityFilter(event({ type: 'ERROR' }), 'problems')).toBe(true);
    expect(matchesActivityFilter(event({ type: 'SEEDING_LIMIT_REACHED' }), 'problems')).toBe(false);
  });

  it('does not count a failing tracker as a problem', () => {
    expect(matchesActivityFilter(event({ type: 'TRACKER_UNREACHABLE' }), 'problems')).toBe(false);
  });

  it('groups added and removed, and finished on its own', () => {
    expect(matchesActivityFilter(event({ type: 'REMOVED' }), 'library')).toBe(true);
    expect(matchesActivityFilter(event({ type: 'COMPLETED' }), 'library')).toBe(false);
    expect(matchesActivityFilter(event({ type: 'COMPLETED' }), 'finished')).toBe(true);
  });
});

describe('mergeEvents', () => {
  it('shows an event once when it is in both lists', () => {
    const same = event({});
    expect(mergeEvents([same], [{ ...same }]).length).toBe(1);
  });

  it('orders by time, not by timestamp text', () => {
    const earlier = event({ timestamp: '2026-12-28T02:14:00.5Z', type: 'ADDED' });
    const later = event({ timestamp: '2026-12-28T02:14:00.55Z', type: 'COMPLETED' });
    expect(mergeEvents([earlier], [later]).map((e) => e.type)).toEqual(['COMPLETED', 'ADDED']);
  });
});

describe('groupByDay', () => {
  const now = new Date(2026, 11, 28, 12);

  it('names today and yesterday and leaves other days plain', () => {
    const days = groupByDay(
      [
        event({ timestamp: local(2026, 12, 28, 2) }),
        event({ timestamp: local(2026, 12, 28, 1) }),
        event({ timestamp: local(2026, 12, 27, 23) }),
        event({ timestamp: local(2026, 12, 20, 9) }),
      ],
      now,
    );
    expect(days.map((day) => day.heading)).toEqual([
      'Today, Monday 28 December',
      'Yesterday, Sunday 27 December',
      'Sunday 20 December',
    ]);
    expect(days.map((day) => day.events.length)).toEqual([2, 1, 1]);
  });

  it('adds the year for a day in another year', () => {
    const [day] = groupByDay([event({ timestamp: local(2025, 12, 31, 9) })], now);
    expect(day.heading).toBe('Wednesday 31 December 2025');
  });

  it('returns nothing for no events', () => {
    expect(groupByDay([], now)).toEqual([]);
  });
});
