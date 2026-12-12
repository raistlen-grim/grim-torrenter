package com.grimtorrenter.app;

import com.grimtorrenter.engine.settings.SettingsStore;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;

/**
 * qBittorrent's {@code auth/login} and {@code auth/logout} (design_docs/0107), for an *arr app
 * in username-and-password mode. The password is an API key; the username is ignored (but the
 * clients only log in when it's non-empty - the setup docs say so).
 *
 * <ul>
 *   <li>Success: {@code 200 Ok.} with the {@code SID} cookie ({@code HttpOnly},
 *       {@code SameSite=Strict}, {@code Path=/}). The cookie is set even with auth off, where any
 *       password succeeds: Scryer treats a successful login without Set-Cookie as an error.
 *       That cookie is never stored, so it authenticates nothing once auth is switched on.</li>
 *   <li>Wrong key: {@code 200 Fails.}, as qBittorrent answers.</li>
 *   <li>Throttled: 403 with Retry-After and qBittorrent's "banned" wording, which Scryer
 *       recognizes. The throttle is global, not per address, so the wording is slightly off,
 *       but it's the text clients understand. It's /api/v2's own throttle, never the web
 *       UI's.</li>
 * </ul>
 * {@code Path=/}, not {@code /api/v2}: behind a reverse proxy with a URL base the browser-side
 * path wouldn't match. Native endpoints ignore cookies, so the wider path exposes nothing.
 */
@Path("/api/v2/auth")
public class QbtAuthResource {

    static final String BANNED_MESSAGE =
            "Your IP address has been banned after too many failed authentication attempts.";

    @Inject
    SettingsStore settingsStore;

    @Inject
    ApiKeys apiKeys;

    @Inject
    QbtSessions qbtSessions;

    @POST
    @Path("/login")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response login(@FormParam("username") String username, @FormParam("password") String password) {
        if (!settingsStore.current().authEnabled()) {
            return ok(qbtSessions.unstoredSid());
        }
        LoginThrottle throttle = qbtSessions.loginThrottle;
        if (!throttle.tryBegin()) {
            return Response.status(Response.Status.FORBIDDEN)
                    .type(MediaType.TEXT_PLAIN)
                    .header("Retry-After", throttle.retryAfterSeconds())
                    .entity(BANNED_MESSAGE)
                    .build();
        }
        String keyId = null;
        try {
            keyId = apiKeys.verify(password).orElse(null);
        } finally {
            throttle.finish(keyId != null);
        }
        if (keyId == null) {
            return Response.ok("Fails.", MediaType.TEXT_PLAIN).build();
        }
        return ok(qbtSessions.issue(keyId));
    }

    /** Drops the session, if any. Always 200, as in qBittorrent. */
    @POST
    @Path("/logout")
    @Produces(MediaType.TEXT_PLAIN)
    public Response logout(@CookieParam(QbtAuthenticationFilter.SID_COOKIE) String sid) {
        qbtSessions.drop(sid);
        return Response.ok("", MediaType.TEXT_PLAIN).build();
    }

    private static Response ok(String sid) {
        NewCookie cookie = new NewCookie.Builder(QbtAuthenticationFilter.SID_COOKIE)
                .value(sid)
                .path("/")
                .httpOnly(true)
                .sameSite(NewCookie.SameSite.STRICT)
                .build();
        return Response.ok("Ok.", MediaType.TEXT_PLAIN).cookie(cookie).build();
    }
}
