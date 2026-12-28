import { Torrent, isPausedState } from '../models/torrent.model';

/**
 * Filtering and sorting for the Library, as pure functions over the list the client already
 * holds. Done in the browser for now, as the old UI did; server-side paging and filtering is
 * parked in TODO.md ("UI rebuild").
 *
 * <p>The groups are the server's own states, nothing inferred. There is deliberately no "needs
 * you" group yet: deciding that is the server's job (design_docs/0108, principle 4) and it
 * doesn't send it yet, so the nearest honest group is `error`, the server's ERROR state.
 */
export type StateFilter = 'all' | 'error' | 'downloading' | 'seeding' | 'paused';

export const STATE_FILTERS: readonly { id: StateFilter; label: string }[] = [
  { id: 'all', label: 'All' },
  { id: 'error', label: 'Errors' },
  { id: 'downloading', label: 'Downloading' },
  { id: 'seeding', label: 'Seeding' },
  { id: 'paused', label: 'Paused' },
];

/** Every state falls in exactly one group besides `all`, so the counts add up to the total.
 * `downloading` is everything on its way to complete: downloading, checking files, starting, or
 * a magnet still fetching its details. */
export function matchesState(torrent: Torrent, filter: StateFilter): boolean {
  switch (filter) {
    case 'all':
      return true;
    case 'error':
      return torrent.state === 'ERROR';
    case 'seeding':
      return torrent.state === 'SEEDING';
    case 'paused':
      return isPausedState(torrent.state);
    case 'downloading':
      return (
        torrent.state === 'DOWNLOADING' ||
        torrent.state === 'VERIFYING' ||
        torrent.state === 'STARTING' ||
        torrent.state === 'FETCHING_METADATA'
      );
  }
}

/** Matches the torrent's name or any of its labels' names, so typing a label finds everything
 * carrying it (design_docs/0077). Blank text matches everything. */
export function matchesSearch(
  torrent: Torrent,
  text: string,
  labelNames: ReadonlyMap<string, string>,
): boolean {
  const wanted = text.trim().toLowerCase();
  if (wanted === '') {
    return true;
  }
  return (
    torrent.name.toLowerCase().includes(wanted) ||
    torrent.labelIds.some((id) => labelNames.get(id)?.toLowerCase().includes(wanted))
  );
}

/** A torrent matches when it carries at least one of the chosen labels; none chosen matches
 * everything. */
export function matchesLabels(torrent: Torrent, labelIds: readonly string[]): boolean {
  return labelIds.length === 0 || labelIds.some((id) => torrent.labelIds.includes(id));
}

export type SortOrder = 'added' | 'name' | 'size' | 'progress' | 'download' | 'upload' | 'ratio';

/** Each order reads in its natural direction: newest, A to Z, largest, furthest along, fastest,
 * highest. There is no direction toggle. */
export const SORT_ORDERS: readonly { id: SortOrder; label: string }[] = [
  { id: 'added', label: 'Newest first' },
  { id: 'name', label: 'Name' },
  { id: 'size', label: 'Largest first' },
  { id: 'progress', label: 'Furthest along' },
  { id: 'download', label: 'Fastest download' },
  { id: 'upload', label: 'Fastest upload' },
  { id: 'ratio', label: 'Highest ratio' },
];

function ratio(torrent: Torrent): number {
  return torrent.bytesDownloaded > 0 ? torrent.lifetimeUploadedBytes / torrent.bytesDownloaded : 0;
}

function byName(a: Torrent, b: Torrent): number {
  return a.name.localeCompare(b.name, undefined, { sensitivity: 'base', numeric: true });
}

function compare(a: Torrent, b: Torrent, order: SortOrder): number {
  switch (order) {
    case 'name':
      return byName(a, b);
    case 'added':
      // ISO instants compare correctly as strings. A torrent with no recorded date (added
      // before the field existed) sorts last.
      return (b.addedAt ?? '').localeCompare(a.addedAt ?? '');
    case 'size':
      return b.totalLength - a.totalLength;
    case 'progress':
      return b.progress - a.progress;
    case 'download':
      return b.downloadRateBytesPerSec - a.downloadRateBytesPerSec;
    case 'upload':
      return b.uploadRateBytesPerSec - a.uploadRateBytesPerSec;
    case 'ratio':
      return ratio(b) - ratio(a);
  }
}

/** Returns a new, sorted array. Ties fall back to name, then info hash, so rows with equal
 * values (every idle torrent has a rate of 0) keep a stable order between live updates instead
 * of shuffling. */
export function sortTorrents(torrents: readonly Torrent[], order: SortOrder): Torrent[] {
  return [...torrents].sort(
    (a, b) => compare(a, b, order) || byName(a, b) || a.infoHash.localeCompare(b.infoHash),
  );
}
