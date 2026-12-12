package com.grimtorrenter.app;

import com.grimtorrenter.engine.settings.SettingsStore;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

/**
 * Authentication for the qBittorrent-compatible API under /api/v2 (design_docs/0107). With
 * Settings.authEnabled off, everything is allowed, as on the native API. With it on, a request
 * needs either {@code Authorization: Bearer <API key>} (the *arr apps' API Key mode, sent on
 * every request) or a live {@code SID} cookie from /api/v2/auth/login whose key still exists.
 * Native session tokens don't count here, and API keys don't count on the native API.
 *
 * <p>Refusal is <b>403 {@code Forbidden}</b>, never 401: qBittorrent's own answer. A 403 makes
 * Sonarr log in again, and on its first, credential-less probe it means "API v2 is here"; a 401
 * makes it report the connection as broken. HTTP Basic credentials, which Sonarr sends alongside
 * its cookie, are ignored rather than refused.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION)
public class QbtAuthenticationFilter implements ContainerRequestFilter {

    static final String SID_COOKIE = "SID";
    private static final String LOGIN_PATH = QbtPaths.PREFIX + "/auth/login";

    @Inject
    SettingsStore settingsStore;

    @Inject
    ApiKeys apiKeys;

    @Inject
    QbtSessions qbtSessions;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String path = requestContext.getUriInfo().getPath();
        if (!QbtPaths.isCompat(path) || !settingsStore.current().authEnabled()) {
            return;
        }
        if (QbtPaths.relative(path).equals(LOGIN_PATH)) {
            return;
        }
        String bearer = BearerToken.extract(requestContext.getHeaderString("Authorization"));
        if (bearer != null && apiKeys.verify(bearer).isPresent()) {
            return;
        }
        Cookie sid = requestContext.getCookies().get(SID_COOKIE);
        if (sid != null && qbtSessions.validate(sid.getValue()).filter(apiKeys::exists).isPresent()) {
            return;
        }
        requestContext.abortWith(forbidden());
    }

    static Response forbidden() {
        return Response.status(Response.Status.FORBIDDEN).type(MediaType.TEXT_PLAIN).entity("Forbidden").build();
    }
}
