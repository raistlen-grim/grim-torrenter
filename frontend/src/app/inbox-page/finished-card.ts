import { AttentionItem } from '../models/attention.model';
import { filesLocationLabel } from '../shared/files-location';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { standingFor } from '../shared/standing-for';

/**
 * One finished download as the Inbox shows it. Wording only (design_docs/0115): the server
 * decided the item exists and sent what the torrent is doing now; this turns that into
 * sentences and says which actions fit. No thresholds and no timers here.
 */
export interface FinishedCard {
  id: string;
  infoHash: string | null;
  heading: string;
  /** "Finished 3 hours ago." */
  when: string;
  /** What it is doing now, and until when. */
  seeding: string;
  /** Seeding with nothing to stop it: the case the notice exists for, so the page gives it
   * more weight. */
  unlimited: boolean;
  uploaded: string;
  path: string | null;
  /** "Files are in", or the longer form for a path inside the downloads folder. */
  pathLabel: string;
  canStopSeeding: boolean;
  /** Only when a limit would otherwise stop it. */
  canKeepSeeding: boolean;
}

const bytes = new FormatBytesPipe();

function unit(n: number, name: string): string {
  return `${n} ${name}${n === 1 ? '' : 's'}`;
}

/** A seeding time limit as a sense of scale, like standingFor: "90 minutes", "36 hours",
 * "5 days". */
function howLong(minutes: number): string {
  if (minutes < 120) {
    return unit(minutes, 'minute');
  }
  const hours = Math.round(minutes / 60);
  return hours < 48 ? unit(hours, 'hour') : unit(Math.round(hours / 24), 'day');
}

function seedingSentence(item: AttentionItem): string {
  if (item.checking) {
    // After a restart every torrent is checked before it carries on. "Not seeding" would be
    // true and misleading.
    return 'Checking its files.';
  }
  if (item.starting) {
    return 'Starting.';
  }
  if (!item.seeding) {
    return 'Not seeding.';
  }
  const ratio = item.seedRatioLimit;
  const minutes = item.seedTimeLimitMinutes;
  if (ratio === null && minutes === null) {
    return 'Seeding with no limit, until you stop it.';
  }
  if (ratio !== null && minutes !== null) {
    return `Seeding until it reaches ratio ${ratio}, or for ${howLong(minutes)} after finishing, whichever comes first.`;
  }
  return ratio !== null
    ? `Seeding until it reaches ratio ${ratio}.`
    : `Seeding for ${howLong(minutes ?? 0)} after finishing.`;
}

export function finishedCard(item: AttentionItem, nowMillis: number): FinishedCard {
  const lasting = standingFor(item.sinceEpochMillis, nowMillis);
  const limited = item.seedRatioLimit !== null || item.seedTimeLimitMinutes !== null;
  return {
    id: item.id,
    infoHash: item.infoHash,
    heading: item.name ?? 'A torrent',
    when: lasting ? `Finished ${lasting} ago.` : 'Finished.',
    seeding: seedingSentence(item),
    unlimited: item.seeding && !limited,
    uploaded: `Uploaded ${bytes.transform(item.uploadedBytes)} so far.`,
    path: item.path,
    pathLabel: filesLocationLabel(item.pathInDownloadsFolder),
    canStopSeeding: item.seeding,
    canKeepSeeding: item.seeding && limited,
  };
}
