import { LimitSource } from '../models/torrent.model';

/** Whose limit it is, in words that fit after "from" (design_docs/0102). Empty for NONE.
 * `own` names the TORRENT source, which reads differently on a torrent's page ("this torrent's
 * own limit") and engine-wide ("a torrent's own limit"). */
export function limitSourceName(source: LimitSource, own = "this torrent's own limit"): string {
  switch (source) {
    case 'GLOBAL':
      return 'the global limit';
    case 'SCHEDULED':
      return 'the off-hours schedule';
    case 'TORRENT':
      return own;
    case 'NONE':
      return '';
  }
}
