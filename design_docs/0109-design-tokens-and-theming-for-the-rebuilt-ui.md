# 0109 - Design tokens and theming for the rebuilt UI

Status: Accepted (2026-12-28). Written and wired in on the `ui-rebuild` branch with Tailwind 4.3
and spartan/ui 1.11 (style "vega"); not yet built or seen in a browser. Replaces
[[0032-style-guide-and-primeng-theme]]'s PrimeNG preset once the old frontend is removed.
Implements the identity in [[0108-ui-rebuild-structure-identity-and-component-library]].

## Decision

1. **One token file, `frontend/src/theme/tokens.css`, is the whole of the app's theming.** It sets
   the CSS variables spartan/ui's Helm components read (`--background`, `--primary`, `--border`
   and the rest of that set), so components are themed by values, not by overriding their styles.
   The same file adds this app's own roles that spartan has no name for: `--attention`,
   `--attention-surface`, `--ok`, `--download`, `--download-soft`, `--upload`, `--border-soft`,
   `--track`, `--mark`.
2. **Light values on `:root`, dark values under a `dark` class on `<html>`.** That is the selector
   spartan's Tailwind preset uses for its `dark:` variant, so the app and the library switch on
   one thing.
3. **`ThemeService` keeps deciding the theme and sets that class** in place of the old
   `data-theme` attribute. The preference is still stored through the Settings API as SYSTEM,
   LIGHT or DARK (0032's "Manual theme switcher"), and SYSTEM still follows the OS.
4. **The app's own roles and the three typefaces are exposed to Tailwind** through `@theme` blocks
   in the same file (`text-attention`, `bg-attention-surface`, `font-display`, `font-mono`).
   Components use utilities and variables, never literal colour values.
5. **Colour roles are fixed and the same in both themes:** primary is anything pressable and
   download; attention is only for things that need the user; ok is healthy states and upload.
   `--destructive` (removing a torrent, deleting files) is a red added here; the identity mocks
   did not need one.
6. **Marks are SVG files in `frontend/public/`:** `favicon.svg` is the plain skull, used wherever
   the mark is small; `mark-scythe.svg` is the skull with a scythe, for large uses. The in-app
   header mark is drawn inline so it can take `--mark`.

## How it is wired

- `frontend/.postcssrc.json` runs Tailwind through `@tailwindcss/postcss`.
- `frontend/src/styles.css` (the global stylesheet; SCSS is no longer used) imports, in order,
  Tailwind's layers, `@spartan-ng/brain/hlm-tailwind-preset.css`, then `theme/tokens.css`. It
  names `libs/ui` as a Tailwind source, since the copied components live outside `src/`.
- spartan's CLI copied the Helm components to `frontend/libs/ui/` and added `@spartan-ng/helm/*`
  path aliases to `tsconfig.json`. That code is this project's to edit. `components.json` records
  the CLI's settings; `.nx/` is its cache and is ignored by git and Docker.
- `provideSpartanHlm()` is registered in `app.config.ts`.
- The old PrimeNG components, preset and `styles.scss` are deleted. Kept and moved to
  `app/shared/`: `chart-geometry`, `limit-mode` (`add-state` was kept too, then replaced in stage 5 of 0108). Deleted with the old screens and to
  be rewritten from git history when their screens are rebuilt: `torrent-commands`,
  `add-torrent-controller`, `status-display`, the list filter service and the rate-limit settings
  logic with its test.
- A temporary foundation page (removed once every place was rebuilt) showed the tokens, typefaces and a few components in both
  themes. The login page is rebuilt on the new components, since the auth redirect needs it.

## Not done here

- (Done 2026-12-28) `favicon.ico` is the plain skull at 16, 32 and 48 pixels, drawn from the
  same shapes as `favicon.svg`. It is a binary file: if the mark changes it has to be redrawn.
- (Done 2026-12-28) Fonts are bundled, not loaded from Google: the `@fontsource-variable`
  packages for Bricolage Grotesque, Instrument Sans and JetBrains Mono (all OFL-1.1) are listed
  in `angular.json`'s styles, and the tokens name the families with their "Variable" suffix. The
  app makes no request to a third party, so it works without internet access and tells nobody
  that it is running.
- `primeng`, `primeicons` and `@primeuix/themes` are still in `package.json`, unused. They are
  removed with `npm uninstall` so the lockfile stays in step.
- The identity says "dark by default", but the stored default preference is SYSTEM. Left as
  SYSTEM for now; changing the default is a one-line backend change if wanted.

## Alternatives considered

- **spartan's theme generator (`ng g @spartan-ng/cli:ui-theme`)** - writes one of its stock
  palettes. The identity is this project's own, so the values are written by hand in the same
  variable names.
- **A `data-theme` attribute instead of a class** - what the current UI uses, but it would mean
  redefining the preset's `dark:` variant. Following the library's selector is less to maintain.
- **Tokens in Tailwind's `@theme` only** - loses the plain CSS variables that hand-written SVG
  (the charts, the piece map) needs to read.

## Stability ([[0051-stability-as-a-standing-consideration]])

No stability implication: static CSS and SVG, and one extra class toggle in a service that
already ran on the same events.

## Thin frontend ([[0071-thin-frontend-as-a-standing-consideration]])

No implication: presentation only. The theme preference stays a server-stored setting, as before.
