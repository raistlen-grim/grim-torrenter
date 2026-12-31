import { Torrent, isPendingMagnet } from '../models/torrent.model';
import { FormatBytesPipe } from './format-bytes.pipe';
import { humanizeDuration } from './humanize-duration';
import { progressPercent } from './progress-percent';

/**
 * A torrent's status as one sentence, plus whether it reads as a problem.
 *
 * <p>This is wording only (design_docs/0108, principle 4): the server decides the state, the
 * reason (`etaStatus`, the first that applies - design_docs/0102) and every number; this file
 * maps those closed sets to words and never works anything out for itself - no thresholds, no
 * timers, no combining fields to infer a state. A table view would map the same fields to
 * cells instead.
 *
 * <p>Sentences are limited to what the API sends today. "Stalled for 3 hours" needs a
 * since-when field the server doesn't send yet (TODO.md, "UI rebuild").
 */
export interface TorrentSentence {
  text: string;
  /** `attention` for the states and reasons that mean the torrent isn't getting anywhere. */
  tone: 'normal' | 'attention';
}

const formatBytes = new FormatBytesPipe();

function rate(bytesPerSecond: number): string {
  return `${formatBytes.transform(bytesPerSecond)}/s`;
}

function count(n: number, singular: string, plural: string): string {
  return n === 1 ? `1 ${singular}` : `${n} ${plural}`;
}

/** Every piece is verified - the same piece-count test the old "completed" filter used, which
 * avoids comparing the derived `progress` fraction for equality (design_docs/0043). */
export function isComplete(torrent: Torrent): boolean {
  return torrent.totalPieces > 0 && torrent.completedPieces === torrent.totalPieces;
}

/** What to do about missing files, wherever they are reported: the Inbox card and the torrent's
 * own page. The app can't tell files moved on purpose from files lost, so it offers both. */
export const MISSING_FILES_ADVICE =
  'If you moved them, remove the torrent. To download what is missing, check the files again.';

/** How many are gone, from the server's two counts; the general wording when it sent none. */
function missingFilesText(torrent: Torrent): string {
  if (torrent.fileCount === 1) {
    return 'The file is missing from disk.';
  }
  if (torrent.missingFileCount > 0 && torrent.missingFileCount < torrent.fileCount) {
    return `${torrent.missingFileCount} of ${torrent.fileCount} files are missing from disk.`;
  }
  return 'Files are missing from disk.';
}

export function torrentSentence(torrent: Torrent): TorrentSentence {
  // Whatever state it sits in (stopped by the error, or paused while waiting), this is the one
  // thing worth saying; the server's own message names a "force recheck" this UI doesn't have.
  if (torrent.missingFiles) {
    return { text: missingFilesText(torrent), tone: 'attention' };
  }
  switch (torrent.state) {
    case 'ERROR':
      return {
        text: torrent.lastError ? `Stopped: ${torrent.lastError}` : 'Stopped by an error.',
        tone: 'attention',
      };
    case 'FETCHING_METADATA':
      return { text: 'Waiting for a peer to send the torrent details.', tone: 'normal' };
    case 'METADATA_STOPPED':
      return { text: 'Paused before the torrent details arrived.', tone: 'normal' };
    case 'STARTING':
      return { text: 'Starting.', tone: 'normal' };
    case 'VERIFYING':
      return { text: 'Checking the files on disk.', tone: 'normal' };
    case 'STOPPED':
      return {
        text: isComplete(torrent)
          ? 'Paused. Everything is downloaded.'
          : `Paused at ${progressPercent(torrent.progress)}%.`,
        tone: 'normal',
      };
    case 'SEEDING':
      return { text: seedingText(torrent), tone: 'normal' };
    case 'DOWNLOADING':
      return downloadingSentence(torrent);
  }
}

function seedingText(torrent: Torrent): string {
  if (torrent.uploadRateBytesPerSec > 0) {
    const limit = torrent.uploadCapped ? ' At its upload limit.' : '';
    return `Seeding at ${rate(torrent.uploadRateBytesPerSec)}.${limit}`;
  }
  return torrent.connectedPeers > 0
    ? 'Seeding. Nobody is downloading it right now.'
    : 'Seeding. No peers connected.';
}

function downloadingSentence(torrent: Torrent): TorrentSentence {
  switch (torrent.etaStatus) {
    case 'ESTIMATE': {
      const from = `from ${count(torrent.connectedPeers, 'peer', 'peers')}`;
      const left =
        torrent.etaSeconds === null ? '' : ` ${humanizeDuration(torrent.etaSeconds)} left.`;
      const limit = torrent.downloadCapped ? ' At its download limit.' : '';
      return {
        text: `Downloading at ${rate(torrent.downloadRateBytesPerSec)} ${from}.${left}${limit}`,
        tone: 'normal',
      };
    }
    case 'NO_PEERS':
      return { text: 'Looking for peers.', tone: 'normal' };
    case 'CHOKED':
      return { text: 'Waiting for peers to start sending.', tone: 'normal' };
    case 'UNAVAILABLE': {
      const pieces = count(torrent.unavailablePieces, 'piece is', 'pieces are');
      return { text: `Can't finish yet. ${pieces} not held by any connected peer.`, tone: 'attention' };
    }
    case 'STALLED':
      return { text: 'Stalled. Nothing has arrived in the last minute.', tone: 'attention' };
    case 'COMPLETE':
    case 'NOT_RUNNING':
      return { text: 'Downloading.', tone: 'normal' };
  }
}

/**
 * The short figures shown beside the sentence: how far along and how big while incomplete, size
 * and ratio once complete. Empty for a magnet whose details haven't arrived - it has no size yet.
 * Ratio is lifetime uploaded over verified downloaded, the server's own definition
 * (design_docs/0064).
 */
export function torrentFigures(torrent: Torrent): string {
  if (isPendingMagnet(torrent.state)) {
    return '';
  }
  const size = formatBytes.transform(torrent.totalLength);
  if (!isComplete(torrent)) {
    return `${progressPercent(torrent.progress)}% of ${size}`;
  }
  if (torrent.bytesDownloaded <= 0) {
    return size;
  }
  return `${size} · ratio ${(torrent.lifetimeUploadedBytes / torrent.bytesDownloaded).toFixed(2)}`;
}
