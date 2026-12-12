package com.grimtorrenter.app;

import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.ext.Provider;

import java.util.Set;

/**
 * Cross-site (CSRF) protection for the qBittorrent-compatible API under /api/v2
 * (design_docs/0107) - a different rule from the native CrossSiteRequestFilter, which skips
 * /api/v2. The native rule (Origin without X-Requested-With → 403) would refuse every write from
 * Scryer, which sends Origin and Referer, set to its configured base URL, on every request -
 * the way qBittorrent's own CSRF check expects.
 *
 * <p>The rule, for a non-safe method:
 * <ul>
 *   <li>{@code Authorization: Bearer …} passes. A browser can't attach that header cross-site
 *       without a CORS preflight, which this app never approves. Whether the key is any good is
 *       QbtAuthenticationFilter's business.</li>
 *   <li>No Origin passes: not a browser (Sonarr, Radarr, scripts).</li>
 *   <li>Otherwise the Origin must pass OriginPolicy - the WebSocket's check: its host matches
 *       Host (or the first X-Forwarded-Host), or it's in grimtorrenter.allowed-origins. That's
 *       the check qBittorrent itself makes. Scryer's Origin is the address it's configured to
 *       reach - this app's own - so it passes; a page on another site doesn't.</li>
 * </ul>
 * This matters more here than on the native API: every qBittorrent write is a form POST, which
 * a browser sends cross-site without asking, and cookie mode means a browser could hold a
 * session. Runs ahead of QbtAuthenticationFilter, so a forged request is refused whether or not
 * auth is on.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION - 100)
public class QbtCrossSiteFilter implements ContainerRequestFilter {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Inject
    OriginPolicy originPolicy;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        if (!QbtPaths.isCompat(requestContext.getUriInfo().getPath())
                || SAFE_METHODS.contains(requestContext.getMethod())) {
            return;
        }
        if (BearerToken.extract(requestContext.getHeaderString("Authorization")) != null) {
            return;
        }
        String origin = requestContext.getHeaderString("Origin");
        if (!originPolicy.allows(origin, requestContext.getHeaderString("Host"),
                requestContext.getHeaderString("X-Forwarded-Host"))) {
            requestContext.abortWith(QbtAuthenticationFilter.forbidden());
        }
    }
}
