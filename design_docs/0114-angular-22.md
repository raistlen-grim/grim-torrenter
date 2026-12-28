# 0114 - Angular 22

Status: Accepted (2026-12-29). Builds and the frontend tests pass; not yet checked in a browser. Supersedes
[[0106-stay-on-angular-21-and-primeng-21]]. Follows [[0105-dependency-updates-and-scanning]].

## Decision

The frontend moves from Angular 21 to 22 (`@angular/core` 22.3.4, `@angular/build` and
`@angular/cli` 22.3.2, `@angular/cdk` 22.3.5) and from TypeScript 5.9 to 6.0. The only reason
for staying on 21 was PrimeNG (0106), and PrimeNG left with the UI rebuild (0108).

## What changed

`ng update` did the version changes and ran its migrations. Almost all of them found nothing to
do, because the rebuilt UI already declares `OnPush` on every component, is zoneless and uses no
removed API. Two migrations did make edits, handled differently:

- **`withXhr()` added to `provideHttpClient`. Kept for now.** Angular 22 makes `fetch` the
  default HTTP backend, and the migration pins the old XHR one. Nothing here needs XHR, but the
  backend sits under login, the 401 redirect and file upload, none of which the unit tests
  exercise against a real backend. Swapping it is a separate, browser-checked step (TODO.md).
- **Two template diagnostics suppressed. Reverted.** The migration switched off
  `nullishCoalescingNotNullable` and `optionalChainNotNullable` in `tsconfig.app.json` so the
  upgrade adds no warnings. They flag `??` and `?.` on values that can't be null, which is dead
  code in a template. The suppression was removed; anything they report is to be fixed.

By hand:

- **The `undici` override is removed.** 0106 added it because `@angular/build` 21 pinned a
  vulnerable `undici`. `@angular/build` 22 no longer depends on `undici`; the remaining users
  (jsdom, and nx under the spartan CLI) take a range and resolve to a current release unaided.
- **Dependabot** no longer ignores vitest majors (`@angular/build` 22 accepts vitest 4 or 5).
  Angular majors and the TypeScript major stay ignored: they move together, by `ng update`.

- **Initial bundle warning budget raised from 500 kB to 550 kB.** The build was already over
  500 kB on Angular 21 (502.98 kB in CI on 2026-12-28) and is 522.88 kB on 22, about 131 kB
  compressed. A budget that always warns hides the next real increase, so it now sits just
  above the current size. The 1 MB error budget is unchanged.

Node is unchanged: Angular 22 needs `^22.22.3`, `^24.15.0` or `^26`, and CI and the Docker
image build on the current Node 22.

## Alternatives considered

- **Take `fetch` in the same step.** One less shim, but it would mix a behaviour change into a
  version upgrade and make a regression harder to place.
- **Keep the diagnostics suppressed.** Quieter, but it leaves the project permanently opted out
  of two checks it never chose to disable.

## Stability

No runtime behaviour is meant to change. The HTTP backend is deliberately the same one as
before. Removing the `undici` override changes only build and test tooling, not anything
shipped in the image's static files.

## Thin frontend

No implication: no API or client logic changes.
