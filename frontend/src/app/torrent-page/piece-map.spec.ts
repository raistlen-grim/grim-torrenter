import { PieceState } from '../models/torrent.model';
import { pieceCells } from './piece-map';

describe('pieceCells', () => {
  it('gives one cell per piece when there are few', () => {
    const pieces: PieceState[] = ['COMPLETE', 'IN_PROGRESS', 'NEEDED'];
    expect(pieceCells(pieces, 10)).toEqual([
      { have: 1, arriving: false },
      { have: 0, arriving: true },
      { have: 0, arriving: false },
    ]);
  });

  it('groups many pieces into the cell limit, covering every piece once', () => {
    const pieces: PieceState[] = Array.from({ length: 1000 }, (_, i) => (i < 500 ? 'COMPLETE' : 'NEEDED'));
    const cells = pieceCells(pieces, 10);
    expect(cells.length).toBe(10);
    expect(cells.slice(0, 5).every((cell) => cell.have === 1)).toBe(true);
    expect(cells.slice(5).every((cell) => cell.have === 0)).toBe(true);
  });

  it('reports the share complete and any arriving piece within a cell', () => {
    const pieces: PieceState[] = ['COMPLETE', 'COMPLETE', 'IN_PROGRESS', 'NEEDED'];
    expect(pieceCells(pieces, 1)).toEqual([{ have: 0.5, arriving: true }]);
  });

  it('handles uneven division without empty cells', () => {
    const pieces: PieceState[] = Array.from({ length: 7 }, () => 'COMPLETE');
    const cells = pieceCells(pieces, 3);
    expect(cells.length).toBe(3);
    expect(cells.every((cell) => cell.have === 1)).toBe(true);
  });

  it('returns nothing for no pieces', () => {
    expect(pieceCells([], 10)).toEqual([]);
  });
});
