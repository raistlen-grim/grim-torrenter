import { Torrent } from '../models/torrent.model';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { normalizeMagnetCandidate, parseMagnetParams, shortInfoHash } from '../shared/magnet';

/**
 * One pasted line, classified for the Add page's "Ready to add" list. Input checking and
 * preview only (design_docs/0071's allowance for client-side logic): the server still decides
 * what is valid when the link is sent.
 */
export type MagnetLine =
  | { kind: 'magnet'; uri: string; name: string; note: string }
  | { kind: 'duplicate'; name: string; note: string }
  | { kind: 'unsupported'; name: string; note: string };

const URL_RE = /^https?:\/\/\S+$/i;
const formatBytes = new FormatBytesPipe();

function shorten(text: string): string {
  return text.length > 60 ? `${text.slice(0, 57)}…` : text;
}

/**
 * Classifies each non-blank line: a magnet link (or bare info hash) to add, one already in the
 * library or repeated earlier in the same paste, or something that can't be added. Every line
 * is kept and explained; none is dropped silently.
 */
export function classifyMagnetLines(text: string, torrents: readonly Torrent[]): MagnetLine[] {
  const seen = new Set<string>();
  const lines: MagnetLine[] = [];
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (line === '') {
      continue;
    }
    const uri = normalizeMagnetCandidate(line);
    const parsed = uri ? parseMagnetParams(uri) : null;
    if (!uri || !parsed) {
      lines.push({
        kind: 'unsupported',
        name: shorten(line),
        note: URL_RE.test(line)
          ? 'Adding from a web address is not supported. Save the .torrent file and choose it above. This line will be skipped.'
          : 'Not a magnet link. This line will be skipped.',
      });
      continue;
    }
    const name =
      parsed.displayName ?? (parsed.infoHash ? shortInfoHash(parsed.infoHash) : 'Magnet link');
    if (parsed.infoHash) {
      const existing = torrents.find((t) => t.infoHash.toLowerCase() === parsed.infoHash);
      if (existing) {
        lines.push({
          kind: 'duplicate',
          name: existing.name,
          note: 'Already in your library. It will be skipped.',
        });
        continue;
      }
      if (seen.has(parsed.infoHash)) {
        lines.push({ kind: 'duplicate', name, note: 'Listed twice. It will be added once.' });
        continue;
      }
      seen.add(parsed.infoHash);
    }
    const size = parsed.lengthBytes === null ? '' : ` ${formatBytes.transform(parsed.lengthBytes)}.`;
    lines.push({
      kind: 'magnet',
      uri,
      name,
      note: `Magnet link.${size} Files are known once a peer sends the details.`,
    });
  }
  return lines;
}
