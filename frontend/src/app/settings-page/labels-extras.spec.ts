import { Label, Torrent } from '../models/torrent.model';
import { labelRows } from './labels-extras';

const labels: Label[] = [
  { id: 'b', name: 'tv' },
  { id: 'a', name: 'movies' },
  { id: 'c', name: 'old' },
];

function torrent(labelIds: string[]): Torrent {
  return { labelIds } as Torrent;
}

describe('label rows', () => {
  it('lists labels by name', () => {
    expect(labelRows(labels, []).map((row) => row.name)).toEqual(['movies', 'old', 'tv']);
  });

  it('says how many torrents carry each label', () => {
    const rows = labelRows(labels, [torrent(['a', 'b']), torrent(['b']), torrent([])]);
    expect(rows.map((row) => row.uses)).toEqual(['On 1 torrent', 'Not on any torrent', 'On 2 torrents']);
  });

  it('ignores an id no label has', () => {
    expect(labelRows(labels, [torrent(['gone'])]).every((row) => row.uses === 'Not on any torrent')).toBe(true);
  });
});
