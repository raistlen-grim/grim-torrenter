# 0111 - Tests on every pull request

Status: Accepted (2026-12-28). Written, not yet run. Adds to [[0103-release-workflow]] and
[[0105-dependency-updates-and-scanning]].

## Decision

`.github/workflows/tests.yml` runs on every pull request and on every push to `main`:

- **Backend tests:** `mvn -B test` on JDK 25.
- **Frontend tests and build:** `npm ci`, `ng test --watch=false`, then `ng build` on Node 24
  (Node 22 until 2026-12-29, see [[0114-angular-22]]).

It uses the same versions and the same SHA-pinned actions as the release workflow, so a pull
request that passes here should pass at release.

## Why

Until now tests ran in CI only when a release tag was pushed. Dependabot opens a dozen pull
requests a month, and "mergeable" on them meant only "no text conflict"; a broken update was
found at the next release, mixed in with everything else since the last one. The production
build is included because the tests do not bundle the global styles: a missing stylesheet
(the bundled fonts, 2026-12-28) fails the build and passes the tests.

## Not included

- **The Docker image.** A multi-platform build takes several minutes and is exercised at
  release. A change to the `Dockerfile` or its base images (a Dependabot Docker update) still
  needs a local `docker build` before merging.
- **Path filters.** Both jobs run for every pull request, whichever files it touches. Filters
  save a few minutes and make a "required check" that sometimes never reports.
- **Making the checks required.** That is a branch-protection setting in the repository, not
  something this file can do.

## Stability and security

- **Permissions:** `contents: read` only, no secrets, and the `pull_request` trigger (never
  `pull_request_target`). The jobs run whatever a pull request contains, including the install
  scripts of a new dependency version, so they are given nothing worth taking and cannot
  publish.
- **Bounded:** each job has a timeout, and a new push to a pull request cancels its run in
  progress, so a hung test or a burst of rebases cannot hold runners.
- No effect on the running application.

## Thin frontend

No implication.

## Alternatives considered

- **Reuse the release workflow's test jobs through `workflow_call`.** One definition instead of
  two, but the release jobs depend on the version check and the indirection costs more to read
  than two short jobs cost to keep in step.
- **Run only on Dependabot pull requests.** Rejected: a hand-written change deserves the same
  check.
