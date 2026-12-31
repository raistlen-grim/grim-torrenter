import { AttentionItem } from '../models/attention.model';
import { finishedCard } from './finished-card';

const NOW = 1_000_000_000_000;
const HOUR = 3_600_000;

function item(fields: Partial<AttentionItem>): AttentionItem {
  return {
    id: 'FINISHED:aa',
    kind: 'FINISHED',
    level: 'NOTICE',
    dismissible: true,
    sinceEpochMillis: NOW - 3 * HOUR,
    infoHash: 'aa',
    name: 'Sintel',
    reason: null,
    unavailablePieces: 0,
    connectedPeers: 0,
    missingFiles: false,
    check: null,
    message: null,
    trackersInUse: 0,
    namesNotResolving: false,
    seeding: true,
    checking: false,
    starting: false,
    seedRatioLimit: null,
    seedTimeLimitMinutes: null,
    uploadedBytes: 3 * 1024 * 1024,
    path: '/srv/data/downloads/Sintel',
    pathInDownloadsFolder: false,
    ...fields,
  };
}

describe('finishedCard', () => {
  it('says when it finished, how much it has uploaded and where the files are', () => {
    const card = finishedCard(item({}), NOW);

    expect(card.heading).toBe('Sintel');
    expect(card.when).toBe('Finished 3 hours ago.');
    expect(card.uploaded).toBe('Uploaded 3.0 MB so far.');
    expect(card.path).toBe('/srv/data/downloads/Sintel');
    expect(card.pathLabel).toBe('Files are in');
  });

  it('says a path the server sent relative is inside the downloads folder', () => {
    const card = finishedCard(item({ path: 'Sintel', pathInDownloadsFolder: true }), NOW);

    expect(card.path).toBe('Sintel');
    expect(card.pathLabel).toBe('Files are in the downloads folder, under');
  });

  it('marks seeding with no limit, and offers to stop it but not to keep it', () => {
    const card = finishedCard(item({}), NOW);

    expect(card.seeding).toBe('Seeding with no limit, until you stop it.');
    expect(card.unlimited).toBe(true);
    expect(card.canStopSeeding).toBe(true);
    expect(card.canKeepSeeding).toBe(false);
  });

  it('says what will stop it when a limit applies, and offers to keep seeding', () => {
    expect(finishedCard(item({ seedRatioLimit: 2 }), NOW).seeding).toBe(
      'Seeding until it reaches ratio 2.',
    );
    expect(finishedCard(item({ seedTimeLimitMinutes: 4320 }), NOW).seeding).toBe(
      'Seeding for 3 days after finishing.',
    );
    const both = finishedCard(item({ seedRatioLimit: 1.5, seedTimeLimitMinutes: 90 }), NOW);
    expect(both.seeding).toBe(
      'Seeding until it reaches ratio 1.5, or for 90 minutes after finishing, whichever comes first.',
    );
    expect(both.unlimited).toBe(false);
    expect(both.canKeepSeeding).toBe(true);
  });

  it('offers neither seeding action for a torrent that is not seeding', () => {
    const card = finishedCard(item({ seeding: false, seedRatioLimit: 2 }), NOW);

    expect(card.seeding).toBe('Not seeding.');
    expect(card.unlimited).toBe(false);
    expect(card.canStopSeeding).toBe(false);
    expect(card.canKeepSeeding).toBe(false);
  });

  it('says a torrent is being checked instead of "not seeding", and offers no seeding action', () => {
    const card = finishedCard(item({ seeding: false, checking: true, seedRatioLimit: 2 }), NOW);

    expect(card.seeding).toBe('Checking its files.');
    expect(card.unlimited).toBe(false);
    expect(card.canStopSeeding).toBe(false);
    expect(card.canKeepSeeding).toBe(false);
  });

  it('says a torrent is starting instead of "not seeding", and offers no seeding action', () => {
    const card = finishedCard(item({ seeding: false, starting: true, seedRatioLimit: 2 }), NOW);

    expect(card.seeding).toBe('Starting.');
    expect(card.canStopSeeding).toBe(false);
    expect(card.canKeepSeeding).toBe(false);
  });
});
