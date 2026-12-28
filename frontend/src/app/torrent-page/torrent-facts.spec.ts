import { Torrent } from '../models/torrent.model';
import { torrentFacts } from './torrent-facts';

function torrent(fields: Partial<Torrent>): Torrent {
  return {
    bytesDownloaded: 1024 * 1024 * 1024,
    totalLength: 2 * 1024 * 1024 * 1024,
    completedPieces: 50,
    totalPieces: 100,
    lifetimeUploadedBytes: 512 * 1024 * 1024,
    connectedPeers: 9,
    timeActiveMillis: 3 * 3600 * 1000,
    addedAt: null,
    completedAtEpochMillis: 0,
    wastedBytes: 0,
    downloadLimitBytesPerSec: 0,
    downloadLimitSource: 'NONE',
    downloadCapped: false,
    uploadLimitBytesPerSec: 0,
    uploadLimitSource: 'NONE',
    uploadCapped: false,
    ...fields,
  } as Torrent;
}

function fact(fields: Partial<Torrent>, label: string) {
  return torrentFacts(torrent(fields)).find((f) => f.label === label);
}

describe('torrentFacts', () => {
  it('shows downloaded against the total, with pieces', () => {
    expect(fact({}, 'Downloaded')).toEqual({
      label: 'Downloaded',
      value: '1.0 GB of 2.0 GB',
      note: '50 of 100 pieces checked',
    });
  });

  it('shows the ratio only once something is downloaded', () => {
    expect(fact({}, 'Uploaded')?.note).toBe('Ratio 0.50');
    expect(fact({ bytesDownloaded: 0 }, 'Uploaded')?.note).toBeUndefined();
  });

  it('says when the added date was never recorded', () => {
    expect(fact({}, 'Added')?.value).toBe('Not recorded');
  });

  it('leaves out the finished date and discarded bytes when there are none', () => {
    expect(fact({}, 'Finished downloading')).toBeUndefined();
    expect(fact({}, 'Discarded')).toBeUndefined();
    expect(fact({ wastedBytes: 2048 }, 'Discarded')?.value).toBe('2.0 KB');
  });

  it('names whose limit applies and whether it is holding the torrent back', () => {
    expect(fact({}, 'Download limit')).toEqual({ label: 'Download limit', value: 'None' });
    expect(
      fact(
        { uploadLimitBytesPerSec: 1024 * 1024, uploadLimitSource: 'SCHEDULED', uploadCapped: true },
        'Upload limit',
      ),
    ).toEqual({
      label: 'Upload limit',
      value: '1.0 MB/s',
      note: 'From the off-hours schedule, holding it back now',
    });
  });
});
