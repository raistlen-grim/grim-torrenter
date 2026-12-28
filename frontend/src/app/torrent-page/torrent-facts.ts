import { LimitSource, Torrent } from '../models/torrent.model';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { FormatDurationPipe } from '../shared/format-duration.pipe';
import { limitSourceName } from '../shared/limit-source';

/** One labelled figure on the Torrent page. */
export interface Fact {
  label: string;
  value: string;
  note?: string;
}

const bytes = new FormatBytesPipe();
const duration = new FormatDurationPipe();

/** en-GB day-month order with a 24 hour clock, in the viewer's own time zone. */
const dateTime = new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'short' });

function limitFact(label: string, limit: number, source: LimitSource, capped: boolean): Fact {
  if (limit <= 0) {
    return { label, value: 'None' };
  }
  const held = capped ? ', holding it back now' : '';
  return { label, value: `${bytes.transform(limit)}/s`, note: `From ${limitSourceName(source)}${held}` };
}

/**
 * The figures under a torrent's heading, in reading order. Wording and formatting only: every
 * number is the server's (design_docs/0102, 0064). Ratio is lifetime uploaded over verified
 * downloaded, the server's own definition.
 */
export function torrentFacts(torrent: Torrent): Fact[] {
  const ratio =
    torrent.bytesDownloaded > 0
      ? (torrent.lifetimeUploadedBytes / torrent.bytesDownloaded).toFixed(2)
      : null;
  const facts: Fact[] = [
    {
      label: 'Downloaded',
      value: `${bytes.transform(torrent.bytesDownloaded)} of ${bytes.transform(torrent.totalLength)}`,
      note: `${torrent.completedPieces} of ${torrent.totalPieces} pieces checked`,
    },
    {
      label: 'Uploaded',
      value: bytes.transform(torrent.lifetimeUploadedBytes),
      note: ratio === null ? undefined : `Ratio ${ratio}`,
    },
    { label: 'Peers connected', value: String(torrent.connectedPeers) },
    { label: 'Time active', value: duration.transform(torrent.timeActiveMillis) },
    {
      label: 'Added',
      value: torrent.addedAt ? dateTime.format(new Date(torrent.addedAt)) : 'Not recorded',
    },
  ];
  if (torrent.completedAtEpochMillis > 0) {
    facts.push({
      label: 'Finished downloading',
      value: dateTime.format(new Date(torrent.completedAtEpochMillis)),
    });
  }
  facts.push(
    limitFact(
      'Download limit',
      torrent.downloadLimitBytesPerSec,
      torrent.downloadLimitSource,
      torrent.downloadCapped,
    ),
    limitFact(
      'Upload limit',
      torrent.uploadLimitBytesPerSec,
      torrent.uploadLimitSource,
      torrent.uploadCapped,
    ),
  );
  if (torrent.wastedBytes > 0) {
    facts.push({
      label: 'Discarded',
      value: bytes.transform(torrent.wastedBytes),
      note: 'Received but failed its check',
    });
  }
  return facts;
}
