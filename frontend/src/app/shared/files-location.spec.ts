import { filesLocationLabel } from './files-location';

describe('filesLocationLabel', () => {
  it('introduces a whole path plainly', () => {
    expect(filesLocationLabel(false)).toBe('Files are in');
    expect(filesLocationLabel(false, true)).toBe('Files were expected in');
  });

  it('says a relative path is inside the downloads folder', () => {
    expect(filesLocationLabel(true)).toBe('Files are in the downloads folder, under');
    expect(filesLocationLabel(true, true)).toBe('Files were expected in the downloads folder, under');
  });
});
