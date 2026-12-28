# 0113 - Quarkus 4 and Jackson 3

Status: Accepted (2026-12-29). Builds and the backend tests pass; not yet run as a container. Follows
[[0105-dependency-updates-and-scanning]], which holds major versions for a deliberate migration.

## Decision

`quarkus.platform.version` moves from 3.40.1.1 to 4.0.2.1. Quarkus 4 brings Jackson 3, Vert.x 5,
Jakarta REST 4 and CDI 5. Java 25 and the build image are unchanged (Quarkus 4 needs Java 21 or
later).

## What changed in this code

Only `grimtorrenter-app`; the engine has no Quarkus or Jackson dependency.

- **Jackson packages.** `ObjectMapper` is now `tools.jackson.databind.ObjectMapper`. The
  annotations (`@JsonProperty`, `@JsonIgnore`, `@JsonCreator`) keep their
  `com.fasterxml.jackson.annotation` package.
- **Jackson exceptions are unchecked.** `JsonProcessingException` is gone; everything is
  `tools.jackson.core.JacksonException`, a `RuntimeException`, and `readValue`/`writeValue` no
  longer declare `IOException`. Each `catch` was changed to match:
  - `TorrentEventListener`, `TorrentSnapshotScheduler`: catch `JacksonException`.
  - `JsonLinesEventStore`: a torn line is skipped on `JacksonException`; the broadcast guard
    catches `RuntimeException`, which now covers it.
  - `AtomicJsonFile`: read and write catch `JacksonException` and still throw
    `UncheckedIOException`, which is what its callers have always been promised.
- **Tests.** Hand-built mappers come from `TestJson.mapper()`. `JavaTimeModule` is gone because
  `java.time` support is part of Jackson 3.
- **Vert.x 5.** `SpaFallbackRoute` is the only direct use. It uses no callback API, so it is
  unchanged.

## One default kept at the old behaviour

Jackson 3 fails on a null or missing value for a primitive. `settings.json` written by an older
version lacks the fields added since, and `Settings` relies on them arriving as zero so it can
substitute its defaults. With the new default the app would refuse to start after an upgrade
(0093 makes an unreadable settings file fatal on purpose). So `application.properties` sets
`quarkus.jackson.fail-on-null-for-primitives=false`. The same tolerance applies to request
bodies, which keeps the REST API as forgiving to other clients as it was (0071).

Taken as they come:

- **Trailing tokens now fail.** Nothing here sends or stores JSON with trailing content.
- **`@JsonView` inclusion, getters-as-setters.** Not used.
- **Empty beans, durations as timestamps.** Quarkus keeps the Jackson 2 behaviour itself.

## Alternatives considered

- **Stay on Quarkus 3.** Works until 3.x stops getting fixes; the migration only grows.
- **Accept strict primitives and add defaults to every field.** A larger change to the engine's
  `Settings` record for no gain, and it would still break a hand-edited file.

## Stability

- **Startup after an upgrade.** The primitives setting above is what keeps an existing
  `settings.json` loading. `JsonSettingsStoreTest` covers loading a file through the same mapper
  settings.
- **Never-throw paths.** `JsonLinesEventStore.record()` and its broadcast already catch
  `RuntimeException`, so an unchecked Jackson failure cannot escape into the engine.
- **`AtomicJsonFile`** deletes its temp file on every exit path, as before.
- No new threads, locks or growth.

## Thin frontend

The JSON shapes are meant to be unchanged. Two things to check when it first runs, because they
would be visible to any client:

- **Property order.** Jackson 3 may write properties alphabetically. Order carries no meaning
  in JSON and neither the frontend nor the qBittorrent-compatible API depends on it.
- **Dates.** Instants must still be ISO-8601 strings, as Quarkus has always configured.

## Not verified

The build and tests pass on Quarkus 4.0.2.1, which settles rest-assured's JSON mapping and the
JUnit version. Still to see in a running instance:

- an existing `settings.json` and `auth.json` from 0.11.0 load after the upgrade;
- dates in the API and the event log are still ISO-8601 strings;
- live updates over the WebSocket, and a page refresh on a client-side route
  (`SpaFallbackRoute`, the one direct Vert.x use).
