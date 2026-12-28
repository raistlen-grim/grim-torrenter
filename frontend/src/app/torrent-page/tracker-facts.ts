import { Tracker } from '../models/torrent.model';
import { standingFor } from '../shared/standing-for';

/** Shown in a cell that has no value. */
export const NONE = '—';

/**
 * A tracker as one row of the torrent page's dense table. Wording only; every figure is the
 * server's (design_docs/0031, 0067).
 */
export interface TrackerRow {
  /** The announce URL: unique within a torrent, where two trackers can share a host. */
  key: string;
  /** Protocol and host, without the path: "udp://tracker.example.org:1337". */
  name: string;
  /** "Answering", "Not asked yet" or "Not answering": always short, so a row stays one line. */
  status: string;
  /** Why it is not answering, in the server's words; empty otherwise. Shown on request. */
  error: string;
  /** Muted, never amber: a tracker not answering is ordinary and is not something the user is
   * asked to act on (design_docs/0108, principle 1). */
  quiet: boolean;
  seeders: string;
  downloaders: string;
  peers: string;
  lastAsked: string;
  asksAgain: string;
  tier: string;
}

function shortAddress(url: string): string {
  try {
    const parsed = new URL(url);
    return parsed.host ? `${parsed.protocol}//${parsed.host}` : url;
  } catch {
    return url;
  }
}

function figure(value: number | null): string {
  return value === null ? NONE : String(value);
}

/** "5 minutes ago" for a past instant, "in 5 minutes" for a future one. Null when there is no
 * time or it can't be read. */
export function relativeTime(iso: string | null, nowMillis: number): string | null {
  const at = iso === null ? NaN : Date.parse(iso);
  if (Number.isNaN(at)) {
    return null;
  }
  if (at <= nowMillis) {
    return `${standingFor(at, nowMillis)} ago`;
  }
  // The same wording run forwards: the distance from now to then.
  return at - nowMillis < 60_000 ? 'in under a minute' : `in ${standingFor(nowMillis, at)}`;
}

function status(tracker: Tracker): string {
  switch (tracker.status) {
    case 'WORKING':
      return 'Answering';
    case 'ERROR':
      return 'Not answering';
    case 'UNKNOWN':
      return 'Not asked yet';
  }
}

export function trackerRow(tracker: Tracker, nowMillis: number): TrackerRow {
  const next = relativeTime(tracker.nextAnnounceAt, nowMillis);
  return {
    key: tracker.url,
    name: shortAddress(tracker.url),
    status: status(tracker),
    error: tracker.status === 'ERROR' ? (tracker.lastError ?? '') : '',
    quiet: tracker.status !== 'WORKING',
    // After an error these are from the last answer (design_docs/0031); still the best known.
    seeders: figure(tracker.seeders),
    downloaders: figure(tracker.leechers),
    peers: figure(tracker.peers),
    lastAsked: relativeTime(tracker.lastAnnouncedAt, nowMillis) ?? NONE,
    // A time already past means the request is due and waiting its turn.
    asksAgain: next === null ? NONE : next.endsWith('ago') ? 'Due now' : next,
    // Tiers are numbered from 0 on the wire; a person counts from 1.
    tier: String(tracker.tier + 1),
  };
}

/** A source that is not a tracker (DHT, the local network): a name and a status, no figures. */
export function plainRow(name: string, status: string, quiet = false): TrackerRow {
  return {
    key: name,
    name,
    status,
    error: '',
    quiet,
    seeders: NONE,
    downloaders: NONE,
    peers: NONE,
    lastAsked: NONE,
    asksAgain: NONE,
    tier: NONE,
  };
}
