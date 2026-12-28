package com.grimtorrenter.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.grimtorrenter.engine.settings.Settings;
import com.grimtorrenter.engine.settings.SettingsStore;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Authentication and cross-site rules of the qBittorrent-compatible API (design_docs/0107),
 * driven the way the *arr apps and Scryer drive them. One ordered test, like AuthResourceTest:
 * the settings and key stores are shared by every @QuarkusTest. Auth is switched on through the
 * SettingsStore bean directly, so no password is set - AuthResourceTest relies on starting with
 * none - and switched back off at the end.
 *
 * <p>{@value #PROBE} (200 when let through, 403 when refused) checks authentication. Cross-site
 * checks need a non-safe method, so they use logout, which drops the session it's given.
 */
@QuarkusTest
@QuarkusTestResource(TestSettingsResource.class)
@QuarkusTestResource(TestAuthResource.class)
class QbtAuthTest {

    private static final String PROBE = "/api/v2/app/webapiVersion";
    private static final String LOGOUT = "/api/v2/auth/logout";

    @Inject
    SettingsStore settingsStore;

    @Inject
    ObjectMapper objectMapper;

    @Test
    void fullFlow() throws Exception {
        // Auth off: everything passes, and login sets a cookie whatever the password.
        given().when().get(PROBE).then().statusCode(200).body(equalTo(QbtAppResource.WEB_API_VERSION));
        given().when().get("/api/v2/app/version").then().statusCode(200).body(equalTo(QbtAppResource.APP_VERSION));
        login("anything").then().statusCode(200)
                .body(equalTo("Ok."))
                .cookie(QbtAuthenticationFilter.SID_COOKIE, notNullValue());
        String openSid = login("anything").then().extract().cookie(QbtAuthenticationFilter.SID_COOKIE);

        // A key, created on the native API; the listing never shows it.
        Map<String, Object> created = given().contentType(ContentType.JSON)
                .body(Map.of("name", "sonarr"))
                .when().post("/api/auth/api-keys")
                .then().statusCode(200)
                .extract().as(Map.class);
        String key = (String) created.get("key");
        String keyId = (String) created.get("id");
        given().when().get("/api/auth/api-keys").then().statusCode(200)
                .body("find { it.id == '" + keyId + "' }.name", equalTo("sonarr"))
                .body("find { it.id == '" + keyId + "' }", not(hasKey("key")));
        given().contentType(ContentType.JSON).body(Map.of("name", " "))
                .when().post("/api/auth/api-keys").then().statusCode(400);

        Settings original = settingsStore.current();
        settingsStore.update(withAuthEnabled(original, true));
        try {
            // Unauthenticated: 403 "Forbidden", never 401 - Sonarr's probe reads 403 as "v2 is here".
            given().when().get(PROBE).then().statusCode(403).body(equalTo("Forbidden"));

            // API Key mode: the bearer key on every request.
            given().header("Authorization", "Bearer " + key).when().get(PROBE).then().statusCode(200);
            given().header("Authorization", "Bearer " + key + "x").when().get(PROBE).then().statusCode(403);
            // An API key is no good on the native API.
            given().header("Authorization", "Bearer " + key).when().get("/api/torrents").then().statusCode(401);

            // A cookie from the open period authenticates nothing now.
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, openSid).when().get(PROBE).then().statusCode(403);

            // Username-and-password mode: a wrong key is "Fails." with no cookie.
            Response failed = login("gtk_wrong");
            failed.then().statusCode(200).body(equalTo("Fails."));
            assertNull(failed.getCookie(QbtAuthenticationFilter.SID_COOKIE));

            Response loggedIn = login(key);
            loggedIn.then().statusCode(200).body(equalTo("Ok."))
                    .header("Set-Cookie", containsString("HttpOnly"))
                    .header("Set-Cookie", containsString("SameSite=Strict"))
                    .header("Set-Cookie", containsString("Path=/"));
            String sid = loggedIn.getCookie(QbtAuthenticationFilter.SID_COOKIE);

            // The cookie works, with Sonarr's Basic credentials alongside ignored.
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).when().get(PROBE).then().statusCode(200);
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).auth().preemptive().basic("user", "pass")
                    .when().get(PROBE).then().statusCode(200);

            // Cross-site: another site's Origin is refused (the session survives), a bearer
            // request passes whatever its Origin, and Scryer's Origin - this app's own address -
            // passes, on login too.
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).header("Origin", "https://evil.example")
                    .when().post(LOGOUT).then().statusCode(403);
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).when().get(PROBE).then().statusCode(200);
            given().header("Authorization", "Bearer " + key).header("Origin", "https://evil.example")
                    .when().post(LOGOUT).then().statusCode(200);
            String ownOrigin = "http://localhost:" + RestAssured.port;
            Response scryerLogin = given().contentType(ContentType.URLENC).header("Origin", ownOrigin)
                    .formParam("username", "scryer").formParam("password", key)
                    .when().post("/api/v2/auth/login");
            scryerLogin.then().statusCode(200).body(equalTo("Ok."));
            String scryerSid = scryerLogin.getCookie(QbtAuthenticationFilter.SID_COOKIE);

            // Logout, from Scryer's own origin, ends that session only.
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, scryerSid).header("Origin", ownOrigin)
                    .when().post(LOGOUT).then().statusCode(200);
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, scryerSid).when().get(PROBE).then().statusCode(403);
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).when().get(PROBE).then().statusCode(200);

            // Revoking the key ends its sessions and the bearer key at once.
            settingsStore.update(withAuthEnabled(original, false));
            given().when().delete("/api/auth/api-keys/" + keyId).then().statusCode(204);
            given().when().delete("/api/auth/api-keys/" + keyId).then().statusCode(404);
            settingsStore.update(withAuthEnabled(original, true));
            given().cookie(QbtAuthenticationFilter.SID_COOKIE, sid).when().get(PROBE).then().statusCode(403);
            given().header("Authorization", "Bearer " + key).when().get(PROBE).then().statusCode(403);
        } finally {
            settingsStore.update(original);
        }
    }

    private static Response login(String password) {
        return given()
                .contentType(ContentType.URLENC)
                .formParam("username", "admin")
                .formParam("password", password)
                .when().post("/api/v2/auth/login");
    }

    /** Settings has no wither for authEnabled; a JSON round trip changes just that field. */
    @SuppressWarnings("unchecked")
    private Settings withAuthEnabled(Settings settings, boolean enabled) {
        Map<String, Object> map = objectMapper.convertValue(settings, Map.class);
        map.put("authEnabled", enabled);
        return objectMapper.convertValue(map, Settings.class);
    }
}
