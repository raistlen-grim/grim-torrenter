package com.grimtorrenter.app;

import com.grimtorrenter.engine.bencode.BDictionary;
import com.grimtorrenter.engine.bencode.BInteger;
import com.grimtorrenter.engine.bencode.BString;
import com.grimtorrenter.engine.bencode.BencodeEncoder;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.label.Label;
import com.grimtorrenter.engine.torrent.TorrentSession;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The qBittorrent-compatible torrent endpoints (design_docs/0107), driven in the order Sonarr
 * (and Radarr, a subset of it) and Scryer call them. Auth is off here; QbtAuthTest covers it.
 * Data can't be downloaded in a test, so a torrent is completed by writing its content where
 * content_path says and rechecking, which is also a check that content_path is right.
 */
@QuarkusTest
@QuarkusTestResource(CleanDownloadsResource.class)
@QuarkusTestResource(TestSettingsResource.class)
class QbtTorrentResourceTest {

    private static final String V2 = "/api/v2";
    private static final byte[] CONTENT = {9, 8, 7, 6, 5, 4, 3, 2, 1};

    @Inject
    TorrentEngine torrentEngine;

    @Inject
    JsonLinesEventStore eventStore;

    @AfterEach
    void removeEverything() {
        for (TorrentSession session : torrentEngine.listTorrents()) {
            torrentEngine.removeTorrent(session.metadata().infoHash(), true);
        }
        for (var pending : torrentEngine.listPendingMagnets()) {
            torrentEngine.removeTorrent(pending.infoHash(), true);
        }
        for (Label label : torrentEngine.labels().list()) {
            torrentEngine.deleteLabel(label.id());
        }
    }

    /** Sonarr: Test (version, preferences, categories), a grab with a category and the
     * indexer's limits, the properties poll, queue polling to completion, post-import category,
     * and removal. */
    @Test
    void sonarrFlow() throws Exception {
        given().when().get(V2 + "/app/webapiVersion").then().statusCode(200).body(equalTo("2.11.2"));
        given().when().get(V2 + "/app/preferences").then().statusCode(200)
                .body("queueing_enabled", equalTo(false))
                .body("max_ratio_act", equalTo(0))
                .body("max_inactive_seeding_time_enabled", equalTo(false))
                .body("auto_tmm_enabled", equalTo(false))
                .body("dht", equalTo(false))
                .body("save_path", equalTo(Path.of("target", "test-downloads").toAbsolutePath().normalize().toString()));

        // Test: the category is missing, so Sonarr creates it.
        given().when().get(V2 + "/torrents/categories").then().statusCode(200).body("$", not(hasKey("tv")));
        form().formParam("category", "tv").when().post(V2 + "/torrents/createCategory").then().statusCode(200);
        form().formParam("category", "TV").when().post(V2 + "/torrents/createCategory").then().statusCode(409);
        given().when().get(V2 + "/torrents/categories").then().statusCode(200)
                .body("tv.name", equalTo("tv"))
                .body("tv.savePath", equalTo(""));

        // Grab: one torrent file, the category, the indexer's limits, added stopped.
        byte[] torrent = torrentBytes("sonarr-episode.mkv", CONTENT);
        String hash = infoHashOf("sonarr-episode.mkv");
        given().multiPart("torrents", "episode.torrent", torrent, "application/x-bittorrent")
                .multiPart("category", "tv")
                .multiPart("stopped", "true")
                .multiPart("ratioLimit", "1.5")
                .multiPart("seedingTimeLimit", "60")
                .when().post(V2 + "/torrents/add")
                .then().statusCode(200).body(equalTo("Ok."));

        // WaitForTorrent: loaded straight away; an unknown hash is a 404.
        given().queryParam("hash", hash).when().get(V2 + "/torrents/properties").then().statusCode(200)
                .body("hash", equalTo(hash))
                .body("seeding_time", equalTo(0));
        given().queryParam("hash", hash.toUpperCase()).when().get(V2 + "/torrents/properties").then().statusCode(200);
        given().queryParam("hash", "0".repeat(40)).when().get(V2 + "/torrents/properties").then().statusCode(404);

        Map<String, Object> queued = onlyTorrent(given().queryParam("category", "tv"));
        assertEquals(hash, queued.get("hash"));
        assertEquals("stoppedDL", queued.get("state"));
        assertEquals("tv", queued.get("category"));
        assertEquals("tv", queued.get("tags"));
        assertEquals(CONTENT.length, ((Number) queued.get("size")).intValue());
        assertEquals(CONTENT.length, ((Number) queued.get("amount_left")).intValue());
        assertEquals(0.0, ((Number) queued.get("progress")).doubleValue());
        assertEquals(8_640_000, ((Number) queued.get("eta")).intValue());
        assertEquals(1.5, ((Number) queued.get("ratio_limit")).doubleValue());
        assertEquals(60, ((Number) queued.get("seeding_time_limit")).intValue());
        assertEquals(-2, ((Number) queued.get("inactive_seeding_time_limit")).intValue());
        assertEquals(-1, ((Number) queued.get("completion_on")).intValue());
        assertEquals("", queued.get("root_path"));
        Path content = Path.of((String) queued.get("content_path"));
        assertEquals(content.getParent().toString(), queued.get("save_path"));
        assertEquals("sonarr-episode.mkv", content.getFileName().toString());
        assertTrue(content.isAbsolute());
        given().queryParam("hash", hash).when().get(V2 + "/torrents/files").then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].name", equalTo("sonarr-episode.mkv"))
                .body("[0].size", equalTo(CONTENT.length));

        // Complete it: the data where content_path says, then a recheck.
        Files.write(content, CONTENT);
        given().when().post("/api/torrents/" + hash + "/recheck").then().statusCode(200);
        Map<String, Object> completed = awaitState(hash, "stoppedUP");
        assertEquals(1.0, ((Number) completed.get("progress")).doubleValue());
        assertEquals(0, ((Number) completed.get("amount_left")).intValue());
        given().queryParam("filter", "completed").when().get(V2 + "/torrents/info").then().statusCode(200)
                .body("hash", hasItem(hash));

        // Post-import category: unknown is a 409, an existing one replaces the first label.
        form().formParam("hashes", hash).formParam("category", "tv-imported")
                .when().post(V2 + "/torrents/setCategory").then().statusCode(409);
        form().formParam("category", "tv-imported").when().post(V2 + "/torrents/createCategory").then().statusCode(200);
        form().formParam("hashes", hash).formParam("category", "tv-imported")
                .when().post(V2 + "/torrents/setCategory").then().statusCode(200);
        given().queryParam("category", "tv").when().get(V2 + "/torrents/info").then().statusCode(200).body("$", hasSize(0));
        assertEquals("tv-imported", onlyTorrent(given().queryParam("category", "tv-imported")).get("category"));

        // A second grab of the same torrent is Ok. (qBittorrent says 409) and applies the category.
        given().multiPart("torrents", "episode.torrent", torrent, "application/x-bittorrent")
                .multiPart("category", "tv")
                .when().post(V2 + "/torrents/add")
                .then().statusCode(200).body(equalTo("Ok."));
        assertEquals("tv", onlyTorrent(given().queryParam("hashes", hash)).get("category"));

        // Priority needs a queue; force start is a no-op.
        form().formParam("hashes", hash).when().post(V2 + "/torrents/topPrio").then().statusCode(409);
        form().formParam("hashes", hash).formParam("value", "true")
                .when().post(V2 + "/torrents/setForceStart").then().statusCode(200);

        // Share limits on their own (older API versions): the one left out is kept.
        form().formParam("hashes", hash).formParam("ratioLimit", "-1")
                .when().post(V2 + "/torrents/setShareLimits").then().statusCode(200);
        Map<String, Object> limited = onlyTorrent(given().queryParam("hashes", hash));
        assertEquals(-1, ((Number) limited.get("ratio_limit")).intValue());
        assertEquals(60, ((Number) limited.get("seeding_time_limit")).intValue());

        // Removal: never all at once; one hash with its files.
        form().formParam("hashes", "all").formParam("deleteFiles", "true")
                .when().post(V2 + "/torrents/delete").then().statusCode(400);
        form().formParam("hashes", hash).formParam("deleteFiles", "true")
                .when().post(V2 + "/torrents/delete").then().statusCode(200);
        given().when().get(V2 + "/torrents/info").then().statusCode(200).body("$", hasSize(0));
        assertFalse(Files.exists(content));
    }

    /** Sonarr's magnet grab: listed with its category straight away as metaDL, and served by
     * properties while it waits for metadata. */
    @Test
    void aMagnetIsListedWithItsCategoryWhileItFetchesMetadata() {
        String hash = "1234567890abcdef1234567890abcdef12345678";
        String magnet = "magnet:?xt=urn:btih:" + hash.toUpperCase() + "&dn=show&tr=http://127.0.0.1:1/announce";
        form().formParam("urls", magnet).formParam("category", "tv")
                .when().post(V2 + "/torrents/add").then().statusCode(200).body(equalTo("Ok."));

        given().queryParam("hash", hash).when().get(V2 + "/torrents/properties").then().statusCode(200);
        given().queryParam("hash", hash).when().get(V2 + "/torrents/files").then().statusCode(200).body("$", hasSize(0));
        Map<String, Object> pending = onlyTorrent(given().queryParam("category", "tv"));
        assertEquals(hash, pending.get("hash"));
        assertEquals("metaDL", pending.get("state"));
        assertEquals("show", pending.get("name"));

        // Scryer's stop and start work on it too.
        form().formParam("hashes", hash).when().post(V2 + "/torrents/stop").then().statusCode(200);
        assertEquals("stoppedDL", onlyTorrent(given().queryParam("hashes", hash)).get("state"));
        form().formParam("hashes", hash).when().post(V2 + "/torrents/start").then().statusCode(200);
        assertEquals("metaDL", onlyTorrent(given().queryParam("hashes", hash)).get("state"));

        // Post-import category before the metadata arrives.
        form().formParam("category", "tv-imported").when().post(V2 + "/torrents/createCategory").then().statusCode(200);
        form().formParam("hashes", hash).formParam("category", "tv-imported")
                .when().post(V2 + "/torrents/setCategory").then().statusCode(200);
        assertEquals("tv-imported", onlyTorrent(given().queryParam("hashes", hash)).get("category"));
    }

    /** Scryer: version, a full listing before and after an add from its own origin, a refused
     * URL add, stop and start, the post-import category and tag, and its tag cleanup. */
    @Test
    void scryerFlow() throws Exception {
        String origin = "http://localhost:" + RestAssured.port;
        given().header("Origin", origin).when().get(V2 + "/app/version").then().statusCode(200).body(equalTo("v5.0.0"));
        listAll(origin).then().statusCode(200).body("$", hasSize(0));

        // An http(s) .torrent URL is refused with 409, and its passkey never reaches the logs.
        given().header("Origin", origin).contentType(ContentType.URLENC)
                .formParam("urls", "https://tracker.example/download/1.torrent?passkey=secret-passkey")
                .formParam("category", "movies")
                .when().post(V2 + "/torrents/add").then().statusCode(409).body(equalTo("Fails."));
        // Most events carry no message (a label being created, for one), so only those with one are checked.
        List<String> messages = eventStore.all().stream().map(LibraryEvent::message).filter(Objects::nonNull).toList();
        assertTrue(messages.stream().anyMatch(m -> m.contains("https URL on tracker.example")));
        assertTrue(messages.stream().noneMatch(m -> m.contains("secret-passkey")));
        // An unparseable torrent is refused the same way.
        given().header("Origin", origin)
                .multiPart("torrents", "broken.torrent", new byte[]{1, 2, 3}, "application/x-bittorrent")
                .when().post(V2 + "/torrents/add").then().statusCode(409).body(equalTo("Fails."));
        // From another site, refused before anything happens.
        given().header("Origin", "https://evil.example").contentType(ContentType.URLENC)
                .formParam("category", "evil").when().post(V2 + "/torrents/createCategory").then().statusCode(403);

        // The add: both stop names, the category (created by the add) and a static tag.
        byte[] torrent = torrentBytes("scryer-movie.mkv", CONTENT);
        String hash = infoHashOf("scryer-movie.mkv");
        given().header("Origin", origin)
                .multiPart("torrents", "movie.torrent", torrent, "application/x-bittorrent")
                .multiPart("category", "movies")
                .multiPart("tags", "static1")
                .multiPart("paused", "true")
                .multiPart("stopped", "true")
                .multiPart("savepath", "/elsewhere")
                .when().post(V2 + "/torrents/add").then().statusCode(200).body(equalTo("Ok."));
        Map<String, Object> added = listAll(origin).then().statusCode(200).extract().jsonPath().getMap("[0]");
        assertEquals(hash, added.get("hash"));
        assertEquals(hash, added.get("infohash_v1"));
        assertEquals("", added.get("infohash_v2"));
        assertEquals("movies", added.get("category"));
        assertEquals("movies, static1", added.get("tags"));
        assertEquals("stoppedDL", added.get("state"));
        assertEquals(CONTENT.length, ((Number) added.get("total_size")).intValue());
        assertEquals(false, added.get("private"));

        // Start, then stop again.
        given().header("Origin", origin).contentType(ContentType.URLENC).formParam("hashes", hash)
                .when().post(V2 + "/torrents/start").then().statusCode(200);
        assertNotEquals("stoppedDL", onlyTorrent(given().queryParam("hashes", hash)).get("state"));
        given().header("Origin", origin).contentType(ContentType.URLENC).formParam("hashes", hash)
                .when().post(V2 + "/torrents/stop").then().statusCode(200);
        assertEquals("stoppedDL", awaitState(hash, "stoppedDL").get("state"));
        given().queryParam("filter", "stopped").when().get(V2 + "/torrents/info").then().body("hash", hasItem(hash));

        // Tag after import: the tag is appended, the category stays first.
        form().formParam("tags", "scryer:imported").when().post(V2 + "/torrents/createTags").then().statusCode(200);
        form().formParam("hashes", hash).formParam("tags", "scryer:imported")
                .when().post(V2 + "/torrents/addTags").then().statusCode(200);
        Map<String, Object> imported = onlyTorrent(given().queryParam("hashes", hash));
        assertEquals("movies", imported.get("category"));
        assertEquals("movies, static1, scryer:imported", imported.get("tags"));
        given().queryParam("tag", "scryer:imported").when().get(V2 + "/torrents/info").then().body("hash", hasItem(hash));
        // Every tag skipped: 409, so the client knows nothing happened.
        form().formParam("hashes", hash).formParam("tags", "x".repeat(40))
                .when().post(V2 + "/torrents/addTags").then().statusCode(409);

        // Cleanup of legacy tags: an unused one goes, one still on a torrent stays.
        form().formParam("tags", "scryer-title-old").when().post(V2 + "/torrents/createTags").then().statusCode(200);
        form().formParam("tags", "scryer-title-old,static1").when().post(V2 + "/torrents/deleteTags").then().statusCode(200);
        given().when().get(V2 + "/torrents/tags").then().statusCode(200)
                .body("$", hasItem("static1"))
                .body("$", not(hasItem("scryer-title-old")));

        // removeTags takes the label off the torrent; an empty list removes nothing.
        form().formParam("hashes", hash).formParam("tags", "static1")
                .when().post(V2 + "/torrents/removeTags").then().statusCode(200);
        form().formParam("hashes", hash).formParam("tags", "")
                .when().post(V2 + "/torrents/removeTags").then().statusCode(200);
        assertEquals("movies, scryer:imported", onlyTorrent(given().queryParam("hashes", hash)).get("tags"));

        // Malformed hashes are a 400.
        form().formParam("hashes", "not-a-hash").when().post(V2 + "/torrents/stop").then().statusCode(400);
    }

    private static Response listAll(String origin) {
        return given().header("Origin", origin)
                .queryParam("filter", "all").queryParam("sort", "added_on").queryParam("reverse", "true")
                .when().get(V2 + "/torrents/info");
    }

    private static RequestSpecification form() {
        return given().contentType(ContentType.URLENC);
    }

    private static Map<String, Object> onlyTorrent(RequestSpecification request) {
        List<Map<String, Object>> list = request.when().get(V2 + "/torrents/info")
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertEquals(1, list.size(), "expected exactly one torrent, got " + list);
        return list.get(0);
    }

    private static Map<String, Object> awaitState(String hash, String state) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        Map<String, Object> torrent;
        do {
            torrent = onlyTorrent(given().queryParam("hashes", hash));
            if (state.equals(torrent.get("state"))) {
                return torrent;
            }
            Thread.sleep(50);
        } while (System.currentTimeMillis() < deadline);
        throw new AssertionError("Never reached " + state + ": " + torrent);
    }

    private static byte[] torrentBytes(String name, byte[] content) {
        BDictionary top = new BDictionary(Map.of(
                BString.of("announce"), BString.of("http://127.0.0.1:1/announce"),
                BString.of("info"), info(name, content)));
        return BencodeEncoder.encode(top);
    }

    private static BDictionary info(String name, byte[] content) {
        return new BDictionary(Map.of(
                BString.of("name"), BString.of(name),
                BString.of("piece length"), new BInteger(content.length),
                BString.of("pieces"), BString.of(sha1(content)),
                BString.of("length"), new BInteger(content.length)));
    }

    /** The info hash torrentBytes(name, CONTENT) has: the SHA-1 of its bencoded info dict. */
    private static String infoHashOf(String name) {
        return HexFormat.of().formatHex(sha1(BencodeEncoder.encode(info(name, CONTENT))));
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
