# 0118 - Shown paths, and what the downloads folder is called outside the app

Status: Accepted (2026-12-31), built; released as 0.16.0.
Revises what [[0115-attention-list-second-slice]] ("After 0.13.1") and
[[0088-missing-files-are-reported]] (2026-12-31 addendum) say about showing an absolute path.

## The problem

0.13.2 made the Inbox's finished notice show the absolute path to a torrent's files, and 0.15.1
put the same path on the torrent's page. The path is the one the process sees. In a container
that is `/app/downloads/Some Torrent`, which exists nowhere the person can open: their files are
in whatever host folder they mapped to `/app/downloads`. Raised by the user on the deployed
0.15.1. The app is shipped as a Docker image, so this is the usual case, not an edge.

## Decision

Two things, both decided on the server.

1. **Without being told anything, show the path relative to the downloads folder.** "Files are
   in the downloads folder, under `Some Torrent`" is true in a container and outside one, and
   the person knows which folder they gave the app for downloads.
2. **A setting, `downloadsFolderShownAs`, says what that folder is called outside the app.** With
   it set to `/srv/data/downloads`, the path shown is `/srv/data/downloads/Some Torrent`. Empty
   by default. It is display only: it is put in front of the relative path as text and is never
   opened, resolved, created or written to.

### Fields

`ShownPaths` (grimtorrenter-app) turns a content path into a `ShownPath(path, inDownloadsFolder)`.

- `TorrentView` gains `shownPath` and `shownPathInDownloadsFolder`. `contentPath` stays as it
  was, absolute and as the process sees it: that is the right value for a script running beside
  the app, and it matches `content_path` in the qBittorrent-compatible API ([[0107-qbittorrent-compatible-api]]),
  which is unchanged because the apps that read it need the process's own path.
- The attention list's FINISHED item keeps one path field: `path` is now the shown path, and
  `pathInDownloadsFolder` is added. The item never had a use for the process's own path.
- `inDownloadsFolder` is true only for the relative form. A client needs it for one thing: to
  put "the downloads folder, under" in front. Both clients' wording is one shared function
  (`shared/files-location.ts`).

### Details

- The separator used to join is taken from the setting: a value with `\` and no `/` is joined
  with `\`, so a Windows host path reads correctly from a Linux container. The relative form
  always uses `/`.
- Trailing separators on the setting are dropped before joining.
- Content outside the downloads folder is shown as the process's absolute path, not relative.
  Nothing puts content there today (there is one downloads folder); the fallback keeps the field
  true if that changes.
- The setting is read on each use, so a change shows on the next 2 second snapshot.
- The setting sits in Settings under Appearance, since it changes only what is shown.

## Alternatives considered

- **Detect the host path.** From inside a container the mount table gives the source path
  relative to the filesystem it is on, not the host path, and is less use still on merged or
  network filesystems. Wrong answers here would be worse than none.
- **Show `downloads/Some Torrent`** (the folder's own name in front). One field instead of two,
  but the folder's name inside the container need not be its name outside, so it could mislead
  in the same way the absolute path does.
- **A general list of path mappings**, as Sonarr and Radarr have. There is one downloads folder,
  so there is one mapping to give.
- **Leave it to the README.** The README did say the path is inside the container; the user
  still found the line meaningless.

## Thin frontend ([[0071-thin-frontend-as-a-standing-consideration]])

The server composes the path. A client shows `shownPath` and chooses between two fixed
phrasings on one boolean; it never joins paths, never reads the setting to do so, and needs no
knowledge of where the downloads folder is. A client that ignores the boolean still shows a
true, if terser, path.

## Stability and safety ([[0051-stability-as-a-standing-consideration]])

- No new state beyond one string in `settings.json`; no growth, no threads, no I/O. Composing
  the path is a few string operations per torrent per snapshot, on values already in memory.
- The setting is never used to reach the filesystem, so it cannot move, expose or delete
  anything whatever it is set to. `PUT /api/settings` refuses a value over 1024 characters or
  containing control characters (it must be one line of text), and the record trims it. The
  frontend renders it as text, not markup.
- A `settings.json` from before this reads as empty, which is the relative form.

## Checks

- `ShownPathsTest`: relative form, nested content, a relative downloads directory, the setting
  with and without trailing separators, `/` alone, Windows separators, content outside the
  folder (including a sibling whose name starts the same), the setting read live, and the
  record's trimming.
- `SettingsResourceTest`: a two-line value is refused and nothing is stored.
- `TorrentResourceTest`: `shownPath` and `shownPathInDownloadsFolder` on a real torrent.
- `AttentionServiceTest`: the finished item carries both fields.
- Frontend: `files-location.spec.ts`, and `finished-card.spec.ts` for the relative form.
- By hand, on a running instance: see `TODO.md`.
