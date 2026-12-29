package com.grimtorrenter.app;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import java.io.IOException;
import java.io.InputStream;

/**
 * Serves index.html for a direct navigation or page refresh on an Angular client-side route
 * (e.g. /torrents/&lt;hash&gt; or /engine). The server has no file by that name and no notion of
 * the frontend's router, so without this such a request is a 404. See design_docs/0068.
 *
 * <p>Registered directly on the Vert.x Router, not as a JAX-RS resource: a JAX-RS catch-all
 * would go through AuthenticationFilter's {@code @PreMatching} chain, so a page refresh would
 * 401 once auth is enabled (design_docs/0061). The app shell is as public as the static files.
 *
 * <p>It runs <em>before</em> everything else and decides from the path alone (see
 * servesAppShell()). It used to run last, catching whatever nothing else claimed; on Quarkus 4
 * the REST layer answers an unknown path with its own 404 and the request never got that far
 * (design_docs/0068, 2026-12-29 addendum). Deciding up front does not depend on what any other
 * handler does with a path it doesn't know.
 *
 * <p>Reads index.html once, at Router-registration time, rather than per request. If it's
 * absent - the frontend build only ever copies it into META-INF/resources at Docker build time
 * (design_docs/0010), so a plain local {@code mvn test}/{@code quarkus:dev} run without that
 * step has no such file - the route is simply never registered, a no-op rather than failing
 * application startup over a page nothing local ever asked to serve.
 */
@ApplicationScoped
public class SpaFallbackRoute {

    private static final System.Logger LOG = System.getLogger(SpaFallbackRoute.class.getName());

    /** Routes run lowest order first. Far below anything the framework registers. */
    private static final int BEFORE_EVERYTHING = -1_000_000;

    void register(@Observes Router router) {
        byte[] indexHtml = readIndexHtml();
        if (indexHtml == null) {
            LOG.log(System.Logger.Level.DEBUG,
                    "No META-INF/resources/index.html on the classpath - SPA fallback route not registered");
            return;
        }
        router.route().method(HttpMethod.GET).order(BEFORE_EVERYTHING).handler(ctx -> {
            if (!servesAppShell(ctx.normalizedPath())) {
                ctx.next();
                return;
            }
            ctx.response().putHeader("Content-Type", "text/html; charset=UTF-8").end(Buffer.buffer(indexHtml));
        });
    }

    /**
     * Whether a GET for this path is a page of the app, to be answered with the app shell.
     * Everything else is left to whoever owns it:
     * <ul>
     * <li>"/" - the static handler already serves index.html there;</li>
     * <li>/api, /ws and /q - the REST API, the WebSocket and Quarkus's own endpoints, where an
     * unknown path must stay a 404 and not turn into a page;</li>
     * <li>a last segment with a dot - a file (main-abc.js, favicon.ico). No client-side route
     * has one, and a missing file should be a 404, not HTML.</li>
     * </ul>
     */
    static boolean servesAppShell(String path) {
        if (path == null || path.isEmpty() || path.equals("/")) {
            return false;
        }
        if (isUnder(path, "/api") || isUnder(path, "/ws") || isUnder(path, "/q")) {
            return false;
        }
        return path.indexOf('.', path.lastIndexOf('/') + 1) < 0;
    }

    /** The prefix itself or something below it - "/api" and "/api/x", but not "/apiary". */
    private static boolean isUnder(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    /** Null when absent - see this class's own Javadoc for why that's a real, tolerated case
     * (a local dev/test run with no frontend build copied in yet), not an error. */
    private static byte[] readIndexHtml() {
        try (InputStream in = SpaFallbackRoute.class.getResourceAsStream("/META-INF/resources/index.html")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not read META-INF/resources/index.html", e);
            return null;
        }
    }
}
