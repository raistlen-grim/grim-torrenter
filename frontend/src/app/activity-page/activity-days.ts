import { EventType, LibraryEvent } from '../models/events.model';
import { eventLabel } from '../shared/event-labels';

/** Which events a filter shows. Grouping for reading only: the event types are the server's. */
export type ActivityFilter = 'all' | 'problems' | 'finished' | 'library' | 'engine';

export const ACTIVITY_FILTERS: readonly { id: ActivityFilter; label: string }[] = [
  { id: 'all', label: 'Everything' },
  { id: 'problems', label: 'Problems' },
  { id: 'finished', label: 'Finished' },
  { id: 'library', label: 'Added and removed' },
  { id: 'engine', label: 'Engine' },
];

const LIBRARY_TYPES: ReadonlySet<EventType> = new Set(['ADDED', 'REMOVED']);

/** `engine` is every event not about one torrent - the server sends those with no info hash
 * (design_docs/0055). */
export function matchesActivityFilter(event: LibraryEvent, filter: ActivityFilter): boolean {
  switch (filter) {
    case 'all':
      return true;
    case 'problems':
      return eventLabel(event.type).tone === 'problem';
    case 'finished':
      return event.type === 'COMPLETED';
    case 'library':
      return LIBRARY_TYPES.has(event.type);
    case 'engine':
      return event.infoHash === null;
  }
}

/** Identifies the same event whether it came from the stored history or a live push, so
 * merging the two can't show it twice. */
function eventKey(event: LibraryEvent): string {
  return `${event.timestamp}|${event.infoHash}|${event.type}`;
}

function eventTime(event: LibraryEvent): number {
  const millis = Date.parse(event.timestamp);
  return Number.isNaN(millis) ? 0 : millis;
}

/** The stored history and the live events as one list, newest first, each event once. Ordered
 * by time, not by the timestamp text: the server's ISO strings drop trailing fractional zeros,
 * so they don't sort correctly as strings. */
export function mergeEvents(
  stored: readonly LibraryEvent[],
  live: readonly LibraryEvent[],
): LibraryEvent[] {
  const merged = new Map<string, LibraryEvent>();
  for (const event of [...stored, ...live]) {
    merged.set(eventKey(event), event);
  }
  return Array.from(merged.values()).sort((a, b) => eventTime(b) - eventTime(a));
}

export interface ActivityDay {
  /** Local calendar day, as a sortable key. */
  key: string;
  heading: string;
  events: LibraryEvent[];
}

const weekday = new Intl.DateTimeFormat('en-GB', { weekday: 'long' });
const month = new Intl.DateTimeFormat('en-GB', { month: 'long' });

/** "Sunday 20 December", with the year when asked. Put together here from the weekday and month
 * names, not taken whole from Intl: the punctuation of a full date differs between versions of
 * the locale data ("Wednesday 31 December 2025" in one, "Wednesday, 31 December 2025" in
 * another), which made the heading depend on the browser and broke a test in CI. */
function dayName(date: Date, withYear: boolean): string {
  const name = `${weekday.format(date)} ${date.getDate()} ${month.format(date)}`;
  return withYear ? `${name} ${date.getFullYear()}` : name;
}

function dayKey(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

/**
 * Groups events (already newest first) by the viewer's local calendar day, with headings like
 * "Today, Monday 28 December". The year is added only for days outside the current year. `now`
 * is passed in so this stays a pure function.
 */
export function groupByDay(events: readonly LibraryEvent[], now: Date): ActivityDay[] {
  const today = dayKey(now);
  const yesterdayDate = new Date(now);
  yesterdayDate.setDate(now.getDate() - 1);
  const yesterday = dayKey(yesterdayDate);

  const days: ActivityDay[] = [];
  for (const event of events) {
    const date = new Date(eventTime(event));
    const key = dayKey(date);
    let day = days[days.length - 1];
    if (!day || day.key !== key) {
      const name = dayName(date, date.getFullYear() !== now.getFullYear());
      const heading = key === today ? `Today, ${name}` : key === yesterday ? `Yesterday, ${name}` : name;
      day = { key, heading, events: [] };
      days.push(day);
    }
    day.events.push(event);
  }
  return days;
}
