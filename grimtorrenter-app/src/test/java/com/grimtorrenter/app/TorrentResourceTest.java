package com.grimtorrenter.app;

import com.grimtorrenter.engine.bencode.BDictionary;
import com.grimtorrenter.engine.bencode.BList;
import com.grimtorrenter.engine.bencode.BInteger;
import com.grimtorrenter.engine.bencode.BString;
import com.grimtorrenter.engine.bencode.BencodeEncoder;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.torrent.TorrentSession;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.oneOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@QuarkusTestResource(CleanDownloadsResource.class)
@QuarkusTestResource(TestSettingsResource.class)
class TorrentResourceTest {

    @Inject
    TorrentEngine torrentEngine;

    /** @QuarkusTest shares one TorrentEngine (and its `sessions` map) across every test
     * method in this class - a test that uploads a torrent and never removes it leaks
     * into whichever other test happens to run after it. JUnit5's default method order is
     * a deterministic hash of the method set, not declaration order, so this doesn't
     * reliably surface until the set of test methods changes (adding a new test can
     * reorder every other one) - fixing it here, generically, rather than chasing
     * individual leaks each time that happens. */
    @AfterEach
    void removeAllTorrents() {
        for (TorrentSession session : torrentEngine.listTorrents()) {
            torrentEngine.removeTorrent(session.metadata().infoHash(), true);
        }
        // A magnet with an unreachable tracker now stays pending (retrying until its time budget)
        // rather than failing on the first announce, so it leaks the same way a session would.
        for (var pending : torrentEngine.listPendingMagnets()) {
            torrentEngine.removeTorrent(pending.infoHash(), true);
        }
        for (com.grimtorrenter.engine.label.Label label : torrentEngine.labels().list()) {
            torrentEngine.deleteLabel(label.id());
        }
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Announce URL is deliberately unreachable - this test exercises the REST/upload
     * plumbing, not tracker communication, which is already covered at the engine level. */
    private static byte[] torrentBytes(String name, byte[] content) {
        BDictionary info = new BDictionary(Map.of(
                BString.of("name"), BString.of(name),
                BString.of("piece length"), new BInteger(content.length),
                BString.of("pieces"), BString.of(sha1(content)),
                BString.of("length"), new BInteger(content.length)));
        BDictionary top = new BDictionary(Map.of(
                BString.of("announce"), BString.of("http://127.0.0.1:1/announce"),
                BString.of("info"), info));
        return BencodeEncoder.encode(top);
    }

    @Test
    void listStartsEmpty() {
        given()
                .when().get("/api/torrents")
                .then().statusCode(200).body("$", hasSize(0));
    }

    /** Every per-torrent endpoint 404s for an unknown torrent, these three included. See
     * design_docs/0094. */
    @Test
    void removePauseAndResumeOfAnUnknownTorrentAre404() {
        String unknown = "0".repeat(40);
        given().when().delete("/api/torrents/" + unknown).then().statusCode(404)
                .body("error", equalTo("Torrent not found: " + unknown));
        given().when().post("/api/torrents/" + unknown + "/pause").then().statusCode(404);
        given().when().post("/api/torrents/" + unknown + "/resume").then().statusCode(404);
    }

    /** A thrown BadRequestException reaches the client with its reason in the same
     * {"error": ...} shape every other error uses. See design_docs/0094. */
    @Test
    void aThrownBadRequestCarriesItsReasonInTheErrorBody() {
        given().when().get("/api/torrents/not-a-hash").then().statusCode(400)
                .contentType(ContentType.JSON)
                .body("error", equalTo("Invalid info hash: not-a-hash"));
    }

    @Test
    void uploadGetAndDeleteRoundTrip() {
        byte[] torrent = torrentBytes("test-file.bin", new byte[]{1, 2, 3, 4, 5});

        String infoHash =
                given()
                        .multiPart("file", "test.torrent", torrent)
                        .when().post("/api/torrents")
                        .then().statusCode(200)
                        .body("torrent.name", equalTo("test-file.bin"))
                        .body("alreadyExisted", equalTo(false))
                        .body("torrent.usesDht", equalTo(false))
                        .body("torrent.trackerCount", equalTo(1))
                        .body("torrent.dhtBackstopActive", equalTo(false))
                        .extract().path("torrent.infoHash");

        given()
                .when().get("/api/torrents/" + infoHash)
                .then().statusCode(200)
                .body("infoHash", equalTo(infoHash))
                .body("usesDht", equalTo(false))
                .body("trackerCount", equalTo(1))
                .body("dhtBackstopActive", equalTo(false))
                .body("fileCount", equalTo(1))
                .body("missingFiles", equalTo(false))
                .body("missingFileCount", equalTo(0))
                .body("contentPath", org.hamcrest.Matchers.endsWith("test-file.bin"))
                // No downloadsFolderShownAs in the test settings, so relative to the downloads folder.
                .body("shownPath", equalTo("test-file.bin"))
                .body("shownPathInDownloadsFolder", equalTo(true));

        given()
                .when().delete("/api/torrents/" + infoHash)
                .then().statusCode(204);

        given()
                .when().get("/api/torrents/" + infoHash)
                .then().statusCode(404);
    }

    @Test
    void uploadingTheSameTorrentTwiceReportsAlreadyExisted() {
        byte[] torrent = torrentBytes("duplicate-upload-test.bin", new byte[]{7, 8, 9});

        given()
                .multiPart("file", "test.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .body("alreadyExisted", equalTo(false));

        given()
                .multiPart("file", "test.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .body("alreadyExisted", equalTo(true));
    }

    @Test
    void deleteWithoutDeleteDataKeepsDownloadedFiles() {
        byte[] torrent = torrentBytes("keep-data-test.bin", new byte[]{1, 2, 3});

        String infoHash =
                given()
                        .multiPart("file", "test.torrent", torrent)
                        .when().post("/api/torrents")
                        .then().statusCode(200)
                        .extract().path("torrent.infoHash");

        Path directory = Path.of("target", "test-downloads", "keep-data-test.bin");
        assertTrue(Files.exists(directory));

        given()
                .when().delete("/api/torrents/" + infoHash)
                .then().statusCode(204);

        assertTrue(Files.exists(directory));
    }

    @Test
    void deleteWithDeleteDataQueryParamRemovesDownloadedFiles() {
        byte[] torrent = torrentBytes("delete-data-test.bin", new byte[]{4, 5, 6});

        String infoHash =
                given()
                        .multiPart("file", "test.torrent", torrent)
                        .when().post("/api/torrents")
                        .then().statusCode(200)
                        .extract().path("torrent.infoHash");

        Path directory = Path.of("target", "test-downloads", "delete-data-test.bin");
        assertTrue(Files.exists(directory));

        given()
                .queryParam("deleteData", true)
                .when().delete("/api/torrents/" + infoHash)
                .then().statusCode(204);

        assertFalse(Files.exists(directory));
    }

    @Test
    void addMagnetWithUnreachableButUsableTrackerIsAccepted() {
        // The actual peer-fetch chain is covered end-to-end at the engine level
        // (TorrentEngineMagnetTest) - this only exercises the REST plumbing, same
        // rationale as torrentBytes()'s deliberately-unreachable tracker above.
        // Returns synchronously with a pending (FETCHING_METADATA) TorrentView now - see
        // design_docs/0070 - not just a 204 acknowledgement.
        String magnetUri = "magnet:?xt=urn:btih:" + "a".repeat(40)
                + "&tr=http%3A%2F%2F127.0.0.1%3A1%2Fannounce";

        given()
                .contentType("text/plain")
                .body(magnetUri)
                .when().post("/api/torrents/magnet")
                .then().statusCode(200)
                .body("torrent.state", equalTo("FETCHING_METADATA"))
                .body("alreadyExisted", equalTo(false));
    }

    /** design_docs/0107: labelId and stopped on add. A magnet added stopped is a pending
     * METADATA_STOPPED torrent carrying its labels; resume starts the fetch, pause stops it. */
    @Test
    void addMagnetStoppedWithLabelsThenResumeAndPauseIt() {
        String tv = createLabel("tv");
        String infoHash = "c".repeat(40);
        String magnetUri = "magnet:?xt=urn:btih:" + infoHash + "&tr=http%3A%2F%2F127.0.0.1%3A1%2Fannounce";

        given()
                .contentType("text/plain")
                .queryParam("labelId", tv)
                .queryParam("stopped", true)
                .body(magnetUri)
                .when().post("/api/torrents/magnet")
                .then().statusCode(200)
                .body("torrent.state", equalTo("METADATA_STOPPED"))
                .body("torrent.labelIds", equalTo(java.util.List.of(tv)));

        given().when().post("/api/torrents/" + infoHash + "/resume")
                .then().statusCode(200)
                .body("state", equalTo("FETCHING_METADATA"));
        given().when().post("/api/torrents/" + infoHash + "/pause")
                .then().statusCode(200)
                .body("state", equalTo("METADATA_STOPPED"));
    }

    @Test
    void addTorrentStoppedWithLabels() {
        String tv = createLabel("tv");

        given()
                .multiPart("file", "test.torrent", torrentBytes("add-stopped.bin", new byte[]{7, 7, 7}))
                .queryParam("labelId", tv)
                .queryParam("stopped", true)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .body("torrent.state", equalTo("STOPPED"))
                .body("torrent.labelIds", equalTo(java.util.List.of(tv)));
    }

    @Test
    void addWithAnUnknownLabelReturns400() {
        given()
                .multiPart("file", "test.torrent", torrentBytes("add-unknown-label.bin", new byte[]{8, 8, 8}))
                .queryParam("labelId", "not-a-label")
                .when().post("/api/torrents")
                .then().statusCode(400);
        given()
                .contentType("text/plain")
                .queryParam("labelId", "not-a-label")
                .body("magnet:?xt=urn:btih:" + "d".repeat(40) + "&tr=http%3A%2F%2F127.0.0.1%3A1%2Fannounce")
                .when().post("/api/torrents/magnet")
                .then().statusCode(400);
    }

    @Test
    void addMagnetWithMalformedUriReturns400() {
        given()
                .contentType("text/plain")
                .body("not-a-magnet-uri")
                .when().post("/api/torrents/magnet")
                .then().statusCode(400);
    }

    @Test
    void addMagnetWithNoUsableTrackerReturns400() {
        String magnetUri = "magnet:?xt=urn:btih:" + "b".repeat(40);

        given()
                .contentType("text/plain")
                .body(magnetUri)
                .when().post("/api/torrents/magnet")
                .then().statusCode(400);
    }

    @Test
    void gettingUnknownTorrentReturns404() {
        given()
                .when().get("/api/torrents/" + "0".repeat(40))
                .then().statusCode(404);
    }

    /** See design_docs/0031 - the three self-contained per-torrent detail endpoints
     * added in the "cheap tier" pass. */
    /** design_docs/0082. Only the REST contract - what a recheck actually does is covered by
     * TorrentSessionTest. The state isn't asserted: a one-piece torrent can finish verifying
     * before the response is even built. */
    @Test
    void recheckReturnsTheTorrentAndIsRepeatable() {
        String infoHash = upload(torrentBytes("recheck-test.bin", new byte[]{1, 2, 3}));

        given()
                .when().post("/api/torrents/" + infoHash + "/recheck")
                .then().statusCode(200).body("infoHash", equalTo(infoHash));
        given()
                .when().post("/api/torrents/" + infoHash + "/recheck")
                .then().statusCode(200).body("infoHash", equalTo(infoHash));
    }

    /** The upload helper's tracker is unreachable and DHT is off in tests, so the torrent never
     * reaches DOWNLOADING - exactly the "nothing to bring forward" case. */
    @Test
    void reannounceIsRejectedForATorrentThatIsNotRunning() {
        String infoHash = upload(torrentBytes("reannounce-test.bin", new byte[]{1, 2, 3}));
        torrentEngine.pauseTorrent(new com.grimtorrenter.engine.metainfo.InfoHash(infoHash));

        given()
                .when().post("/api/torrents/" + infoHash + "/reannounce")
                .then().statusCode(409);
    }

    /** Pause and resume answer with the torrent as it now is, so a client needn't wait for the
     * next snapshot (design_docs/0097). The upload helper's tracker is unreachable and DHT is
     * off, so a resume comes back STARTING (design_docs/0098), never DOWNLOADING - what matters is that it's no
     * longer STOPPED. */
    @Test
    void pauseAndResumeReturnTheTorrentInItsNewState() {
        String infoHash = upload(torrentBytes("pause-resume-test.bin", new byte[]{1, 2, 3}));

        given()
                .when().post("/api/torrents/" + infoHash + "/pause")
                .then().statusCode(200)
                .body("infoHash", equalTo(infoHash))
                .body("state", equalTo("STOPPED"));
        given()
                .when().post("/api/torrents/" + infoHash + "/resume")
                .then().statusCode(200)
                .body("infoHash", equalTo(infoHash))
                .body("state", not(equalTo("STOPPED")));
    }

    @Test
    void recheckAndReannounceReturn404ForUnknownTorrent() {
        String unknown = "0123456789abcdef0123456789abcdef01234567";

        given().when().post("/api/torrents/" + unknown + "/recheck").then().statusCode(404);
        given().when().post("/api/torrents/" + unknown + "/reannounce").then().statusCode(404);
    }

    @Test
    void getPiecesReturnsOneNeededEntryForAFreshSinglePieceUpload() {
        byte[] torrent = torrentBytes("pieces-test.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/pieces")
                .then().statusCode(200)
                .body("pieces", hasSize(1))
                .body("pieces[0]", equalTo("NEEDED"))
                .body("pieceLength", greaterThan(0));
    }

    @Test
    void getFilesReturnsTheSingleFileForASingleFileTorrent() {
        byte[] torrent = torrentBytes("files-test.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/files")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].pathSegments", equalTo(List.of("files-test.bin")))
                .body("[0].length", equalTo(3))
                .body("[0].bytesDownloaded", equalTo(0));
    }

    /** start()'s initial announce is synchronous (see design_docs/0017), so by the time
     * upload() returns, the (deliberately unreachable) tracker has already been attempted
     * and failed - no polling needed, unlike the async DHT/piece-download tests. See
     * design_docs/0031. */
    @Test
    void getTrackersReturnsErrorStatusForAnUnreachableTracker() {
        byte[] torrent = torrentBytes("trackers-test.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/trackers")
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].url", equalTo("http://127.0.0.1:1/announce"))
                .body("[0].tier", equalTo(0))
                .body("[0].status", equalTo("ERROR"))
                .body("[0].lastError", notNullValue());
    }

    @Test
    void getPeersReturnsEmptyListWhenNoneConnected() {
        byte[] torrent = torrentBytes("peers-test.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/peers")
                .then().statusCode(200)
                .body("$", hasSize(0));
    }

    @Test
    void detailEndpointsReturn404ForUnknownTorrent() {
        String unknownHash = "0".repeat(40);
        given().when().get("/api/torrents/" + unknownHash + "/pieces").then().statusCode(404);
        given().when().get("/api/torrents/" + unknownHash + "/files").then().statusCode(404);
        given().when().get("/api/torrents/" + unknownHash + "/peers").then().statusCode(404);
        given().when().get("/api/torrents/" + unknownHash + "/trackers").then().statusCode(404);
        given().when().get("/api/torrents/" + unknownHash + "/seeding-limits").then().statusCode(404);
        given().when().get("/api/torrents/" + unknownHash + "/limits").then().statusCode(404);
    }

    /** -1 for both fields is SeedingLimitOverride.INHERIT - a fresh upload has never had its
     * override touched. See design_docs/0054. */
    @Test
    void getSeedingLimitsReturnsInheritForAFreshUpload() {
        byte[] torrent = torrentBytes("seeding-limits-fresh.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/seeding-limits")
                .then().statusCode(200)
                .body("ratioLimit", equalTo(-1f))
                .body("timeLimitMinutes", equalTo(-1));
    }

    @Test
    void putSeedingLimitsUpdatesTheOverrideAndGetReflectsIt() {
        byte[] torrent = torrentBytes("seeding-limits-update.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .contentType(ContentType.JSON)
                .body("""
                        {"ratioLimit": 3.0, "timeLimitMinutes": 90}""")
                .when().put("/api/torrents/" + infoHash + "/seeding-limits")
                .then().statusCode(200)
                .body("ratioLimit", equalTo(3.0f))
                .body("timeLimitMinutes", equalTo(90));

        given()
                .when().get("/api/torrents/" + infoHash + "/seeding-limits")
                .then().statusCode(200)
                .body("ratioLimit", equalTo(3.0f))
                .body("timeLimitMinutes", equalTo(90));
    }

    /** -1 for all three fields is TorrentLimitOverride.INHERIT - a fresh upload has never had
     * its override touched. See design_docs/0072. */
    @Test
    void getLimitsReturnsInheritForAFreshUpload() {
        byte[] torrent = torrentBytes("limits-fresh.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .when().get("/api/torrents/" + infoHash + "/limits")
                .then().statusCode(200)
                .body("uploadBytesPerSecOverride", equalTo(-1))
                .body("downloadBytesPerSecOverride", equalTo(-1))
                .body("maxConnectionsOverride", equalTo(-1));
    }

    @Test
    void putLimitsUpdatesTheOverrideAndGetReflectsIt() {
        byte[] torrent = torrentBytes("limits-update.bin", new byte[]{1, 2, 3});
        String infoHash = upload(torrent);

        given()
                .contentType(ContentType.JSON)
                .body("""
                        {"uploadBytesPerSecOverride": 500000, "downloadBytesPerSecOverride": 250000, "maxConnectionsOverride": 10}""")
                .when().put("/api/torrents/" + infoHash + "/limits")
                .then().statusCode(200)
                .body("uploadBytesPerSecOverride", equalTo(500000))
                .body("downloadBytesPerSecOverride", equalTo(250000))
                .body("maxConnectionsOverride", equalTo(10));

        given()
                .when().get("/api/torrents/" + infoHash + "/limits")
                .then().statusCode(200)
                .body("uploadBytesPerSecOverride", equalTo(500000))
                .body("downloadBytesPerSecOverride", equalTo(250000))
                .body("maxConnectionsOverride", equalTo(10));
    }

    private static String upload(byte[] torrent) {
        return given()
                .multiPart("file", "test.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .extract().path("torrent.infoHash");
    }

    /** Two 8-byte files at 8-byte pieces, so each file is exactly one piece. */
    private static byte[] twoFileTorrentBytes(String name) {
        byte[] hashes = new byte[40];
        System.arraycopy(sha1(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}), 0, hashes, 0, 20);
        System.arraycopy(sha1(new byte[]{9, 10, 11, 12, 13, 14, 15, 16}), 0, hashes, 20, 20);
        BDictionary info = new BDictionary(Map.of(
                BString.of("name"), BString.of(name),
                BString.of("piece length"), new BInteger(8),
                BString.of("pieces"), BString.of(hashes),
                BString.of("files"), new BList(List.of(
                        new BDictionary(Map.of(BString.of("length"), new BInteger(8),
                                BString.of("path"), new BList(List.of(BString.of("a.bin"))))),
                        new BDictionary(Map.of(BString.of("length"), new BInteger(8),
                                BString.of("path"), new BList(List.of(BString.of("b.bin")))))))));
        BDictionary top = new BDictionary(Map.of(
                BString.of("announce"), BString.of("http://127.0.0.1:1/announce"),
                BString.of("info"), info));
        return BencodeEncoder.encode(top);
    }

    /** design_docs/0075 - every file starts at MEDIUM. */
    @Test
    void filesReportMediumPriorityForAFreshUpload() {
        String infoHash = upload(twoFileTorrentBytes("priorities-fresh"));

        given()
                .when().get("/api/torrents/" + infoHash + "/files")
                .then().statusCode(200)
                .body("$", hasSize(2))
                .body("[0].priority", equalTo("MEDIUM"))
                .body("[1].priority", equalTo("MEDIUM"));
    }

    @Test
    void putFilePrioritiesReturnsTheUpdatedFilesAndGetReflectsThem() {
        String infoHash = upload(twoFileTorrentBytes("priorities-update"));

        given()
                .contentType(ContentType.JSON)
                .body("""
                        ["HIGH", "SKIP"]""")
                .when().put("/api/torrents/" + infoHash + "/files/priorities")
                .then().statusCode(200)
                .body("$", hasSize(2))
                .body("[0].priority", equalTo("HIGH"))
                .body("[1].priority", equalTo("SKIP"))
                .body("[1].pathSegments[0]", equalTo("b.bin"));

        given()
                .when().get("/api/torrents/" + infoHash + "/files")
                .then().statusCode(200)
                .body("[0].priority", equalTo("HIGH"))
                .body("[1].priority", equalTo("SKIP"));
    }

    @Test
    void putFilePrioritiesRejectsBadInputWithA400AndChangesNothing() {
        String infoHash = upload(twoFileTorrentBytes("priorities-bad-input"));

        // every file skipped
        given().contentType(ContentType.JSON).body("[\"SKIP\", \"SKIP\"]")
                .when().put("/api/torrents/" + infoHash + "/files/priorities")
                .then().statusCode(400);
        // wrong length
        given().contentType(ContentType.JSON).body("[\"HIGH\"]")
                .when().put("/api/torrents/" + infoHash + "/files/priorities")
                .then().statusCode(400);
        // unknown priority name
        given().contentType(ContentType.JSON).body("[\"URGENT\", \"LOW\"]")
                .when().put("/api/torrents/" + infoHash + "/files/priorities")
                .then().statusCode(400);

        given()
                .when().get("/api/torrents/" + infoHash + "/files")
                .then().statusCode(200)
                .body("[0].priority", equalTo("MEDIUM"))
                .body("[1].priority", equalTo("MEDIUM"));
    }

    @Test
    void putFilePrioritiesForAnUnknownTorrentReturns404() {
        given().contentType(ContentType.JSON).body("[\"LOW\"]")
                .when().put("/api/torrents/" + "0".repeat(40) + "/files/priorities")
                .then().statusCode(404);
    }

    private static String createLabel(String name) {
        return given()
                .contentType(ContentType.JSON)
                .body("{\"name\": \"" + name + "\"}")
                .when().post("/api/labels")
                .then().statusCode(200)
                .extract().path("id");
    }

    /** design_docs/0077 - a fresh upload has no labels; TorrentView carries ids only. */
    @Test
    void aFreshUploadHasNoLabels() {
        String infoHash = upload(torrentBytes("labels-fresh.bin", new byte[]{1, 2, 3}));

        given()
                .when().get("/api/torrents/" + infoHash)
                .then().statusCode(200)
                .body("labelIds", hasSize(0));
    }

    @Test
    void putLabelsAssignsIdsReturnsTheTorrentAndGetReflectsIt() {
        String infoHash = upload(torrentBytes("labels-assign.bin", new byte[]{1, 2, 3}));
        String movies = createLabel("Movies");
        String music = createLabel("Music");

        given()
                .contentType(ContentType.JSON)
                .body("[\"" + music + "\", \"" + movies + "\"]")
                .when().put("/api/torrents/" + infoHash + "/labels")
                .then().statusCode(200)
                .body("infoHash", equalTo(infoHash))
                .body("labelIds", equalTo(List.of(music, movies)));

        given()
                .when().get("/api/torrents/" + infoHash)
                .then().body("labelIds", equalTo(List.of(music, movies)));
    }

    @Test
    void putLabelsRejectsAnUnknownLabelIdWith400AndAnUnknownTorrentWith404() {
        String infoHash = upload(torrentBytes("labels-bad.bin", new byte[]{1, 2, 3}));

        given().contentType(ContentType.JSON).body("[\"not-a-label\"]")
                .when().put("/api/torrents/" + infoHash + "/labels").then().statusCode(400);
        given().contentType(ContentType.JSON).body("[]")
                .when().put("/api/torrents/" + "0".repeat(40) + "/labels").then().statusCode(404);

        given().when().get("/api/torrents/" + infoHash).then().body("labelIds", hasSize(0));
    }

    /** Deleting a label strips it from every torrent that carried it; renaming doesn't touch a
     * torrent's ids at all. */
    @Test
    void deletingALabelRemovesItFromTorrentsAndRenamingDoesNot() {
        String infoHash = upload(torrentBytes("labels-cascade.bin", new byte[]{1, 2, 3}));
        String movies = createLabel("Movies");
        given().contentType(ContentType.JSON).body("[\"" + movies + "\"]")
                .when().put("/api/torrents/" + infoHash + "/labels").then().statusCode(200);

        given().contentType(ContentType.JSON).body("{\"name\": \"Films\"}")
                .when().put("/api/labels/" + movies).then().statusCode(200);
        given().when().get("/api/torrents/" + infoHash).then().body("labelIds", equalTo(List.of(movies)));

        given().when().delete("/api/labels/" + movies).then().statusCode(204);
        given().when().get("/api/torrents/" + infoHash).then().body("labelIds", hasSize(0));
    }

    @Test
    void invalidInfoHashReturns400() {
        given()
                .when().get("/api/torrents/not-a-valid-hash")
                .then().statusCode(400);
    }

    /** Rates, ETA and caps come from the server (design_docs/0102): a torrent that isn't running
     * reads 0 with an empty trend, and bytesReceived is gone. */
    @Test
    void aTorrentCarriesServerSideRatesEtaAndLimits() {
        byte[] torrent = torrentBytes("rates.bin", new byte[]{9, 8, 7});
        String infoHash = given().multiPart("file", "rates.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .extract().path("torrent.infoHash");

        given()
                .when().get("/api/torrents/" + infoHash)
                .then().statusCode(200)
                .body("downloadRateBytesPerSec", equalTo(0))
                .body("uploadRateBytesPerSec", equalTo(0))
                .body("downloadRateTrend", hasSize(0))
                .body("etaStatus", oneOf("NOT_RUNNING", "COMPLETE", "NO_PEERS"))
                .body("etaSeconds", nullValue())
                .body("downloadLimitSource", oneOf("NONE", "GLOBAL", "SCHEDULED"))
                .body("downloadCapped", equalTo(false))
                .body("uploadCapped", equalTo(false))
                .body("$", not(hasKey("bytesReceived")));
    }

    @Test
    void peersCarryTheirOwnRates() {
        byte[] torrent = torrentBytes("peer-rates.bin", new byte[]{4, 4, 4});
        String infoHash = given().multiPart("file", "peer-rates.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .extract().path("torrent.infoHash");

        // No peers on an unreachable tracker - the shape is checked at the engine level; here it's
        // enough that the endpoint still answers with the new view.
        given().when().get("/api/torrents/" + infoHash + "/peers").then().statusCode(200);
    }

    /** design_docs/0102: per-torrent history at second and minute resolution only. */
    @Test
    void torrentHistoryComesAtSecondAndMinuteResolution() {
        byte[] torrent = torrentBytes("history.bin", new byte[]{1, 1, 1});
        String infoHash = given().multiPart("file", "history.torrent", torrent)
                .when().post("/api/torrents")
                .then().statusCode(200)
                .extract().path("torrent.infoHash");

        given().when().get("/api/torrents/" + infoHash + "/history?resolution=second")
                .then().statusCode(200)
                .body("resolution", equalTo("second"))
                .body("intervalSeconds", equalTo(1))
                .body("download", hasSize(60))
                .body("upload", hasSize(60));
        given().when().get("/api/torrents/" + infoHash + "/history?resolution=MINUTE")
                .then().statusCode(200)
                .body("resolution", equalTo("minute"))
                .body("intervalSeconds", equalTo(60))
                .body("download", hasSize(60));
        given().when().get("/api/torrents/" + infoHash + "/history?resolution=hour")
                .then().statusCode(400);
        given().when().get("/api/torrents/" + infoHash + "/history")
                .then().statusCode(400)
                .body("error", equalTo("resolution must be second, minute or hour"));
        given().when().get("/api/torrents/" + "0".repeat(40) + "/history?resolution=second")
                .then().statusCode(404);
    }
}
