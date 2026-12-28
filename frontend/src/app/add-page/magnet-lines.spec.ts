import { Torrent } from '../models/torrent.model';
import { classifyMagnetLines } from './magnet-lines';

const HASH_A = 'a'.repeat(40);
const HASH_B = 'b'.repeat(40);

describe('classifyMagnetLines', () => {
  it('ignores blank lines and returns nothing for empty text', () => {
    expect(classifyMagnetLines('  \n\n ', [])).toEqual([]);
  });

  it('recognises a magnet link and uses its display name', () => {
    const [line] = classifyMagnetLines(`magnet:?xt=urn:btih:${HASH_A}&dn=Cosmos+Laundromat`, []);
    expect(line.kind).toBe('magnet');
    expect(line.name).toBe('Cosmos Laundromat');
  });

  it('marks a link already in the library as skipped, by its library name', () => {
    const library = [{ infoHash: HASH_A.toUpperCase(), name: 'Sintel' } as Torrent];
    const [line] = classifyMagnetLines(`magnet:?xt=urn:btih:${HASH_A}&dn=other`, library);
    expect(line).toEqual({
      kind: 'duplicate',
      name: 'Sintel',
      note: 'Already in your library. It will be skipped.',
    });
  });

  it('adds a link repeated in the same paste only once', () => {
    const text = `magnet:?xt=urn:btih:${HASH_A}\nmagnet:?xt=urn:btih:${HASH_A}\nmagnet:?xt=urn:btih:${HASH_B}`;
    expect(classifyMagnetLines(text, []).map((line) => line.kind)).toEqual([
      'magnet',
      'duplicate',
      'magnet',
    ]);
  });

  it('keeps and explains lines that cannot be added', () => {
    const lines = classifyMagnetLines('https://example.org/file.torrent\nhello', []);
    expect(lines.map((line) => line.kind)).toEqual(['unsupported', 'unsupported']);
    expect(lines[0].note).toContain('web address');
    expect(lines[1].note).toBe('Not a magnet link. This line will be skipped.');
  });
});
