/**
 * The words that go in front of a path the server sent. The server says whether the path is
 * whole or relative to the downloads folder (it is relative until Settings is told what that
 * folder is called outside the app); only the wording is decided here. See design_docs/0118.
 */
export function filesLocationLabel(inDownloadsFolder: boolean, missing = false): string {
  const start = missing ? 'Files were expected in' : 'Files are in';
  return inDownloadsFolder ? `${start} the downloads folder, under` : start;
}
