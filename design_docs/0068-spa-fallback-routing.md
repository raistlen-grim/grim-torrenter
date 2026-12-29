# 0068 — SPA fallback routing for direct navigation/refresh

**Status:** Accepted

## Decision

Fixes a long-standing `TODO.md` item: refreshing the page (or directly navigating to a link)
while on a client-side Angular route - e.g. `/torrents/<infoHash>` - 404'd, because
[[0010-frontend-integration-and-docker-build]]'s static-resource serving only knows about real
files under `META-INF/resources`; it has no notion of Angular's own client-side router deciding
what `/torrents/<infoHash>` means. Standard SPA-hosting problem, standard fix: serve
`index.html` for any GET request nothing else already claimed, and let the frontend's router
take it from there once it loads.

## Not a JAX-RS catch-all resource

The obvious-looking approach - a `@Path("{path:.*}")` JAX-RS resource - was rejected after
tracing `AuthenticationFilter` ([[0061-authentication]]): it's a `@PreMatching`
`ContainerRequestFilter`, which runs for *every* request RESTEasy Reactive dispatches into,
before resource matching even happens - including a hypothetical catch-all resource, matched or
not. With `authEnabled` on, a plain browser page refresh (no `Authorization` header - this is a
navigation, not an authenticated XHR) would then get a **401**, not the intended fallback -
worse than the bug being fixed, and specific to exactly the scenario (a fresh page load) this
feature exists for.

**Registered directly on the Vert.x `Router`** instead (`SpaFallbackRoute`, an
`@ApplicationScoped` bean observing `Router` at startup, same `@Observes`-on-a-CDI-event idiom
`TorrentEngineLifecycle` already uses for `StartupEvent`/`ShutdownEvent`) - this runs entirely
outside RESTEasy Reactive's own dispatch pipeline, the same way Quarkus's built-in static-file
handler already does (which is why static assets were never auth-gated either). `.last()` means
the handler only ever fires for a GET request nothing else - the static handler, or a real
`/api`/`/ws` route - already claimed. `/api`/`/ws` paths are still explicitly excluded inside
the handler too, defensively: a genuinely missing API route should keep 404ing, not silently
return the app shell.

## Read once, tolerate absence

`index.html`'s bytes are read once, at `Router`-registration time (Quarkus startup), not per
request - it's a fixed build artifact, no reason to re-read the classpath on every fallback hit.

**If it's absent, the fallback route is simply never registered - not a startup failure.**
`META-INF/resources` is only ever populated at Docker build time
([[0010-frontend-integration-and-docker-build]]'s own `COPY --from=frontend-build`), *before*
`mvn package` runs inside that build stage - a plain local `mvn test`/`quarkus:dev` run (this
project's normal manual-build workflow, per this repo's own working conventions) has no such
file unless the frontend was separately built and copied in by hand. Failing every
`@QuarkusTest` in the module over a file no local run would ever have is a worse trade than
silently skipping a feature nothing local was exercising anyway.

## Stability ([[0051-stability-as-a-standing-consideration]])

- **No new unbounded growth**: `indexHtml`'s bytes are held once, for the life of the
  application - the same size class as the frontend bundle itself, not a per-request or
  per-connection allocation.
- **No hostile-peer/tracker angle**: this serves a fixed local file to the browser; no peer or
  tracker input reaches this path at all.
- **No new locking/concurrency concern**: the byte array is read once at startup and never
  mutated - safe to share across every request's handler invocation with no synchronization.

## Alternatives considered

- **A JAX-RS catch-all resource** - rejected; see the `AuthenticationFilter` interaction above.
- **Reading `index.html` per request** - rejected; it's a fixed build artifact with no reason to
  re-read the classpath on every fallback hit, and the startup-time read already needs the same
  absence-handling logic either way.
- **Extension-sniffing** (only fall back for paths with no file extension, 404 everything else)
  - rejected; the standard, widely-used SPA convention (e.g. nginx's own `try_files $uri
  /index.html`) falls back for *any* unmatched GET, accepting that a genuinely mistyped asset
  path returns the app shell instead of a 404 as a known, harmless trade-off - not worth the
  extra logic to avoid.

## Addendum (2026-12-29): the route runs first and decides from the path

**What broke.** On 0.12.0, opening `/engine` (or any client-side route) directly answered
`404 {"error":"HTTP 404 Not Found"}`, while navigating there inside the app worked. That body is
this app's own `WebApplicationExceptionMapper`, so the REST layer was answering the unknown
path itself and the request never reached a route registered `.last()`. 0.12.0 is the Quarkus 4
upgrade ([[0113-quarkus-4-and-jackson-3]]), which listed "a page refresh on a client-side
route" as something to check by hand; it was not checked. The exact change inside Quarkus was
not confirmed (no migration note was found, and dependency sources are not read here), so the
fix does not depend on it.

**The change.** `SpaFallbackRoute` now registers with a very low order, so it runs before every
other handler, and decides from the path alone (`servesAppShell()`):

- `/api`, `/ws` and `/q` and anything below them are left alone, so an unknown API path is
  still a 404;
- `/` is left to the static handler, which already serves `index.html` there;
- a path whose last segment contains a dot is treated as a file and left to the static handler;
- every other GET gets the app shell.

**This reverses "extension-sniffing" under Alternatives considered.** It was rejected as extra
logic for no gain while a catch-all at the end worked. A route that runs first has to tell
pages from files somehow, and no client-side route has a dot in its last segment. The side
effect is the better behaviour: a missing asset is now a 404 instead of HTML.

**Constraint this adds:** a client-side route must not end in a segment containing a dot, and a
new top-level server path outside `/api`, `/ws` and `/q` must be added to `servesAppShell()`.

**Stability:** unchanged. One string check per GET, no allocation, the same bytes held once.
Still outside the JAX-RS authentication filter, as before, and it serves nothing but the fixed
app shell.

**Tests:** `SpaFallbackRouteTest` covers the decision. The route itself needs a built frontend
on the classpath, so it is checked by hand: open `/engine` directly, refresh on a torrent's
page, and confirm `/api/nope` is still a JSON 404.
Confirmed on a local image build on 2026-12-29: `/engine` opens directly.
