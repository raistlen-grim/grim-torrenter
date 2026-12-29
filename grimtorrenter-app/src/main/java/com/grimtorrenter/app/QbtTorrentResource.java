package com.grimtorrenter.app;

import com.grimtorrenter.engine.torrent.AddedVia;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.label.Label;
import com.grimtorrenter.engine.label.LabelConflictException;
import com.grimtorrenter.engine.magnet.MagnetLink;
import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.metainfo.MultiFileTorrent;
import com.grimtorrenter.engine.torrent.SeedingLimitOverride;
import com.grimtorrenter.engine.torrent.TorrentSession;
import io.quarkus.logging.Log;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * qBittorrent's {@code torrents/*} endpoints (design_docs/0107), exactly the subset Sonarr,
 * Radarr and Scryer call. A translation layer over the engine: categories and tags are labels,
 * states and fields are mapped by {@link QbtMapping} and {@link QbtTorrentInfo}.
 *
 * <p>Replies are qBittorrent's: plain text, {@code Ok.}/{@code Fails.} or an empty 200, built
 * here rather than thrown, so the native API's JSON error shape never reaches these clients.
 * A missing or malformed {@code hashes} is a 400; unknown hashes in a valid list are skipped, as
 * in qBittorrent.
 */
@Path("/api/v2/torrents")
public class QbtTorrentResource {

    /** At most this many files, and this many URLs, in one add (design_docs/0090). */
    static final int MAX_ADD_ITEMS = 100;

    @Inject
    TorrentEngine torrentEngine;

    @Inject
    QbtLabels labels;

    @Inject
    AppDirectories appDirectories;

    // ---- Listing -------------------------------------------------------------------------

    /**
     * Every torrent and pending magnet, filtered and sorted. {@code category} matches torrents
     * carrying that label anywhere in their list ("" means no labels at all), {@code tag} the
     * same. {@code sort} supports {@code added_on} and {@code completion_on}; anything else sorts
     * by {@code added_on}.
     */
    @GET
    @Path("/info")
    @Produces(MediaType.APPLICATION_JSON)
    public Response info(@QueryParam("filter") String filter,
                         @QueryParam("category") String category,
                         @QueryParam("tag") String tag,
                         @QueryParam("hashes") String hashes,
                         @QueryParam("sort") String sort,
                         @QueryParam("reverse") String reverse) {
        Set<InfoHash> only = null;
        if (hashes != null && !hashes.isBlank()) {
            Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
            if (parsed.isEmpty()) {
                return badRequest();
            }
            only = parsed.get().all() ? null : new HashSet<>(parsed.get().hashes());
        }
        Optional<String> categoryId = labelFilter(category);
        Optional<String> tagId = labelFilter(tag);
        if ((category != null && !category.isEmpty() && categoryId.isEmpty())
                || (tag != null && !tag.isEmpty() && tagId.isEmpty())) {
            return Response.ok(List.of(), MediaType.APPLICATION_JSON).build();
        }
        Set<InfoHash> wanted = only;
        Comparator<QbtTorrentInfo> order = "completion_on".equals(sort)
                ? Comparator.comparingLong(QbtTorrentInfo::completionOn)
                : Comparator.comparingLong(QbtTorrentInfo::addedOn);
        order = order.thenComparing(QbtTorrentInfo::hash);
        if (Boolean.parseBoolean(reverse)) {
            order = order.reversed();
        }
        List<QbtTorrentInfo> list = allInfo()
                .filter(info -> wanted == null || wanted.contains(new InfoHash(info.hash())))
                .filter(info -> matchesLabel(category, categoryId, info))
                .filter(info -> matchesLabel(tag, tagId, info))
                .filter(info -> QbtMapping.matchesFilter(filter, info.state(), info.dlspeed(), info.upspeed()))
                .sorted(order)
                .toList();
        return Response.ok(list, MediaType.APPLICATION_JSON).build();
    }

    /** What Sonarr polls right after an add to see whether the torrent is loaded: 404 for an
     * unknown hash (not loaded yet), 200 for a pending magnet. */
    @GET
    @Path("/properties")
    @Produces(MediaType.APPLICATION_JSON)
    public Response properties(@QueryParam("hash") String hash) {
        Optional<QbtTorrentInfo> found = QbtHashes.parseOne(hash).flatMap(this::infoFor);
        if (found.isEmpty()) {
            return notFound();
        }
        QbtTorrentInfo info = found.get();
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("hash", info.hash());
        properties.put("infohash_v1", info.infohashV1());
        properties.put("infohash_v2", info.infohashV2());
        properties.put("name", info.name());
        properties.put("save_path", info.savePath());
        properties.put("seeding_time", info.seedingTime());
        properties.put("total_size", info.totalSize());
        properties.put("addition_date", info.addedOn());
        properties.put("completion_date", info.completionOn());
        properties.put("share_ratio", info.ratio());
        properties.put("total_uploaded", info.uploaded());
        properties.put("total_downloaded", info.downloaded());
        properties.put("up_speed", info.upspeed());
        properties.put("dl_speed", info.dlspeed());
        properties.put("eta", info.eta());
        properties.put("is_private", info.isPrivate());
        return Response.ok(properties, MediaType.APPLICATION_JSON).build();
    }

    /** The torrent's files, each named by its path from save_path, as qBittorrent names them.
     * Empty for a pending magnet, which has no files yet; 404 for an unknown hash. */
    @GET
    @Path("/files")
    @Produces(MediaType.APPLICATION_JSON)
    public Response files(@QueryParam("hash") String hash) {
        Optional<InfoHash> infoHash = QbtHashes.parseOne(hash);
        if (infoHash.isEmpty()) {
            return notFound();
        }
        Optional<TorrentSession> session = torrentEngine.getTorrent(infoHash.get());
        if (session.isEmpty()) {
            return torrentEngine.getPendingMagnet(infoHash.get()).isPresent()
                    ? Response.ok(List.of(), MediaType.APPLICATION_JSON).build()
                    : notFound();
        }
        boolean multiFile = session.get().metadata() instanceof MultiFileTorrent;
        String root = session.get().metadata().name();
        List<Map<String, Object>> files = new ArrayList<>();
        List<TorrentSession.FileProgress> progress = session.get().files();
        for (int i = 0; i < progress.size(); i++) {
            TorrentSession.FileProgress file = progress.get(i);
            String relative = String.join("/", file.pathSegments());
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", i);
            entry.put("name", multiFile ? root + "/" + relative : relative);
            entry.put("size", file.length());
            entry.put("progress", file.length() == 0 ? 1.0 : (double) file.bytesDownloaded() / file.length());
            entry.put("priority", switch (file.priority()) {
                case SKIP -> 0;
                case LOW, MEDIUM -> 1;
                case HIGH -> 6;
            });
            files.add(entry);
        }
        return Response.ok(files, MediaType.APPLICATION_JSON).build();
    }

    // ---- Adding ---------------------------------------------------------------------------

    @POST
    @Path("/add")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.TEXT_PLAIN)
    public Response addMultipart(@BeanParam QbtAddForm form) {
        List<FileUpload> uploads = form.torrents == null ? List.of() : form.torrents;
        if (uploads.size() > MAX_ADD_ITEMS) {
            return badRequest();
        }
        List<byte[]> files = new ArrayList<>();
        for (FileUpload upload : uploads) {
            try {
                files.add(Files.readAllBytes(upload.uploadedFile()));
            } catch (IOException e) {
                labels.recordProblem("could not read an uploaded torrent file: " + e.getMessage());
            }
        }
        return add(new AddRequest(files, uploads.size(), form.urls, form.category, form.tags, form.stopped,
                form.paused, form.ratioLimit, form.seedingTimeLimit));
    }

    @POST
    @Path("/add")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response addForm(@FormParam("urls") String urls,
                            @FormParam("category") String category,
                            @FormParam("tags") String tags,
                            @FormParam("stopped") String stopped,
                            @FormParam("paused") String paused,
                            @FormParam("ratioLimit") String ratioLimit,
                            @FormParam("seedingTimeLimit") String seedingTimeLimit) {
        return add(new AddRequest(List.of(), 0, urls, category, tags, stopped, paused, ratioLimit,
                seedingTimeLimit));
    }

    /** One add, from either encoding. fileCount counts the parts sent, read or not. */
    private record AddRequest(List<byte[]> files, int fileCount, String urls, String category, String tags,
                              String stopped, String paused, String ratioLimit, String seedingTimeLimit) {
    }

    /**
     * {@code 200 Ok.} if anything was added or was already there (whose category and tags are
     * then applied), {@code 409 Fails.} if nothing was. qBittorrent 5 answers 409 for "already
     * present" too; Ok. lets Sonarr track the torrent that's there rather than reject the grab.
     * The category is created if missing; a category that can't be a label fails the add, a tag
     * that can't is skipped. Each failure is logged and recorded in the event log.
     */
    private Response add(AddRequest request) {
        List<String> urls = splitUrls(request.urls());
        if (urls.size() > MAX_ADD_ITEMS) {
            return badRequest();
        }
        if (request.fileCount() == 0 && urls.isEmpty()) {
            return badRequest();
        }
        OptionalDouble ratio;
        OptionalLong minutes;
        try {
            ratio = QbtMapping.ratioLimitIn(request.ratioLimit());
            minutes = QbtMapping.seedingTimeLimitIn(request.seedingTimeLimit());
        } catch (NumberFormatException e) {
            return badRequest();
        }
        if (QbtMapping.isStopWhenComplete(request.ratioLimit())
                || QbtMapping.isStopWhenComplete(request.seedingTimeLimit())) {
            Log.info("qBittorrent API: a seeding limit of 0 (stop when complete) has no equivalent here;"
                    + " the torrent seeds with no limit instead");
        }
        SeedingLimitOverride override = ratio.isEmpty() && minutes.isEmpty() ? null
                : new SeedingLimitOverride(ratio.orElse(-1), minutes.orElse(-1));

        String categoryId = null;
        if (request.category() != null && !request.category().isBlank()) {
            try {
                categoryId = labels.findOrCreate(request.category()).id();
            } catch (IllegalArgumentException e) {
                labels.recordProblem("nothing added: category \"" + request.category().strip() + "\" can't be a label: "
                        + e.getMessage());
                return fails(Response.Status.CONFLICT);
            }
        }
        List<String> tagIds = labels.resolveTags(QbtLabels.splitTags(request.tags()));
        List<String> labelIds = new ArrayList<>();
        if (categoryId != null) {
            labelIds.add(categoryId);
        }
        for (String tagId : tagIds) {
            if (labelIds.contains(tagId)) {
                continue;
            }
            if (labelIds.size() >= TorrentEngine.MAX_LABELS_PER_TORRENT) {
                labels.recordProblem("tags skipped on add: at most " + TorrentEngine.MAX_LABELS_PER_TORRENT
                        + " labels per torrent");
                break;
            }
            labelIds.add(tagId);
        }
        // Scryer sends both names with the same value; if they ever disagree, stopped wins.
        String stoppedValue = request.stopped() != null ? request.stopped() : request.paused();
        boolean stopped = stoppedValue != null && Boolean.parseBoolean(stoppedValue.strip());
        TorrentEngine.AddOptions options = new TorrentEngine.AddOptions(labelIds, stopped, override,
                AddedVia.QBITTORRENT_API);

        String category = categoryId;
        int accepted = 0;
        for (byte[] bytes : request.files()) {
            if (addFile(bytes, options, category, tagIds)) {
                accepted++;
            }
        }
        for (String url : urls) {
            if (addUrl(url, options, category, tagIds)) {
                accepted++;
            }
        }
        return accepted > 0 ? Response.ok("Ok.", MediaType.TEXT_PLAIN).build() : fails(Response.Status.CONFLICT);
    }

    private boolean addFile(byte[] bytes, TorrentEngine.AddOptions options, String categoryId, List<String> tagIds) {
        try {
            TorrentEngine.AddTorrentResult result = torrentEngine.addTorrent(bytes, options);
            if (result.alreadyExisted()) {
                labels.apply(result.session().metadata().infoHash(), categoryId, tagIds);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            labels.recordProblem("could not add a torrent file: " + e.getMessage());
            return false;
        }
    }

    /** Magnet links only. An http(s) URL to a .torrent is refused for now (design_docs/0107,
     * resolved question 6). Only the URL's scheme and host are recorded: a private tracker's
     * URL carries the user's passkey. */
    private boolean addUrl(String url, TorrentEngine.AddOptions options, String categoryId, List<String> tagIds) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("magnet:")) {
            labels.recordProblem("refused " + describeUrl(url)
                    + ": only magnet links can be added by URL; send the .torrent file instead");
            return false;
        }
        MagnetLink magnet;
        try {
            magnet = MagnetLink.parse(url);
        } catch (RuntimeException e) {
            labels.recordProblem("could not add a malformed magnet link");
            return false;
        }
        try {
            TorrentEngine.AddMagnetResult result = torrentEngine.addMagnet(magnet, options);
            if (result.alreadyExisted()) {
                labels.apply(magnet.infoHash(), categoryId, tagIds);
            }
            return true;
        } catch (RuntimeException e) {
            labels.recordProblem("could not add magnet " + magnet.infoHash().hex() + ": " + e.getMessage());
            return false;
        }
    }

    private static String describeUrl(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() != null && uri.getHost() != null) {
                return "a " + uri.getScheme() + " URL on " + uri.getHost();
            }
        } catch (IllegalArgumentException e) {
            // Falls through to the generic description.
        }
        return "a URL that isn't a magnet link";
    }

    private static List<String> splitUrls(String urls) {
        if (urls == null || urls.isBlank()) {
            return List.of();
        }
        return Stream.of(urls.split("[\r\n]+")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    // ---- Per-torrent actions --------------------------------------------------------------

    /** {@code hashes=all} is refused: a leaked key shouldn't delete everything in one request,
     * and the *arr apps always name hashes. */
    @POST
    @Path("/delete")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response delete(@FormParam("hashes") String hashes, @FormParam("deleteFiles") String deleteFiles) {
        Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
        if (parsed.isEmpty() || parsed.get().all()) {
            return badRequest();
        }
        boolean deleteData = Boolean.parseBoolean(deleteFiles);
        for (InfoHash infoHash : parsed.get().hashes()) {
            torrentEngine.removeTorrent(infoHash, deleteData);
        }
        return ok();
    }

    @POST
    @Path("/stop")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response stop(@FormParam("hashes") String hashes) {
        return forEach(hashes, torrentEngine::pauseTorrent);
    }

    /** qBittorrent 4.x's name for stop. */
    @POST
    @Path("/pause")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response pause(@FormParam("hashes") String hashes) {
        return stop(hashes);
    }

    @POST
    @Path("/start")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response start(@FormParam("hashes") String hashes) {
        return forEach(hashes, torrentEngine::resumeTorrent);
    }

    /** qBittorrent 4.x's name for start. */
    @POST
    @Path("/resume")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response resume(@FormParam("hashes") String hashes) {
        return start(hashes);
    }

    /** Either limit may be left out, keeping its current value. Applies to loaded torrents
     * only: a pending magnet keeps the limits it was added with. */
    @POST
    @Path("/setShareLimits")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response setShareLimits(@FormParam("hashes") String hashes,
                                   @FormParam("ratioLimit") String ratioLimit,
                                   @FormParam("seedingTimeLimit") String seedingTimeLimit) {
        OptionalDouble ratio;
        OptionalLong minutes;
        try {
            ratio = QbtMapping.ratioLimitIn(ratioLimit);
            minutes = QbtMapping.seedingTimeLimitIn(seedingTimeLimit);
        } catch (NumberFormatException e) {
            return badRequest();
        }
        return forEach(hashes, infoHash -> torrentEngine.getTorrent(infoHash).ifPresent(session -> {
            SeedingLimitOverride current = session.seedingLimitOverride();
            torrentEngine.setSeedingLimitOverride(infoHash, new SeedingLimitOverride(
                    ratio.orElse(current.ratioLimit()), minutes.orElse(current.timeLimitMinutes())));
        }));
    }

    /** Swaps each torrent's first label for the category, leaving its other labels alone. An
     * empty category removes the first label. An unknown category is a 409, as in qBittorrent. */
    @POST
    @Path("/setCategory")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response setCategory(@FormParam("hashes") String hashes, @FormParam("category") String category) {
        Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
        if (parsed.isEmpty()) {
            return badRequest();
        }
        String categoryId;
        if (category == null || category.isBlank()) {
            categoryId = "";
        } else {
            Optional<Label> label = labels.byName(category);
            if (label.isEmpty()) {
                return fails(Response.Status.CONFLICT);
            }
            categoryId = label.get().id();
        }
        for (InfoHash infoHash : targets(parsed.get())) {
            labels.apply(infoHash, categoryId, List.of());
        }
        return ok();
    }

    /** No queue here, so priorities don't exist: qBittorrent's own answer when queueing is off.
     * Sonarr ignores a 409 from this. */
    @POST
    @Path("/topPrio")
    @Produces(MediaType.TEXT_PLAIN)
    public Response topPrio() {
        return fails(Response.Status.CONFLICT);
    }

    /** No queue, so a started torrent is already as good as force-started. */
    @POST
    @Path("/setForceStart")
    @Produces(MediaType.TEXT_PLAIN)
    public Response setForceStart() {
        return ok();
    }

    // ---- Categories -----------------------------------------------------------------------

    /** Every label, as a category with qBittorrent's default (empty) save path. */
    @GET
    @Path("/categories")
    @Produces(MediaType.APPLICATION_JSON)
    public Map<String, Map<String, String>> categories() {
        Map<String, Map<String, String>> categories = new LinkedHashMap<>();
        for (Label label : labels.registry().list()) {
            categories.put(label.name(), Map.of("name", label.name(), "savePath", ""));
        }
        return categories;
    }

    /** Creates the label. 409 if it exists (ignoring case), 400 for a name that can't be a
     * label. savePath is accepted and ignored. */
    @POST
    @Path("/createCategory")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response createCategory(@FormParam("category") String category) {
        if (category == null || category.isBlank()) {
            return badRequest();
        }
        try {
            labels.registry().create(category);
            return ok();
        } catch (LabelConflictException e) {
            return fails(Response.Status.CONFLICT);
        } catch (IllegalArgumentException e) {
            return badRequest();
        } catch (UncheckedIOException e) {
            Log.error("qBittorrent API: could not save the label list", e);
            return Response.serverError().type(MediaType.TEXT_PLAIN).entity("Fails.").build();
        }
    }

    // ---- Tags -----------------------------------------------------------------------------

    @GET
    @Path("/tags")
    @Produces(MediaType.APPLICATION_JSON)
    public List<String> tags() {
        return labels.registry().list().stream().map(Label::name).toList();
    }

    /** Creates each label that doesn't exist yet. Names that can't be labels are skipped. */
    @POST
    @Path("/createTags")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response createTags(@FormParam("tags") String tags) {
        labels.resolveTags(QbtLabels.splitTags(tags));
        return ok();
    }

    /** Appends each tag to each torrent's labels, creating labels as needed; never reorders, so
     * the category stays first. 409 if every named tag was skipped, so the client knows nothing
     * happened. */
    @POST
    @Path("/addTags")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response addTags(@FormParam("hashes") String hashes, @FormParam("tags") String tags) {
        Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
        if (parsed.isEmpty()) {
            return badRequest();
        }
        List<String> names = QbtLabels.splitTags(tags);
        List<String> tagIds = labels.resolveTags(names);
        if (!names.isEmpty() && tagIds.isEmpty()) {
            return fails(Response.Status.CONFLICT);
        }
        for (InfoHash infoHash : targets(parsed.get())) {
            labels.apply(infoHash, null, tagIds);
        }
        return ok();
    }

    /** Removes the named labels from each torrent; removing the first makes the next one the
     * category. An empty list removes nothing (qBittorrent would remove every tag, which here
     * would take the category too). */
    @POST
    @Path("/removeTags")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response removeTags(@FormParam("hashes") String hashes, @FormParam("tags") String tags) {
        Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
        if (parsed.isEmpty()) {
            return badRequest();
        }
        List<String> ids = existingLabelIds(tags);
        if (!ids.isEmpty()) {
            for (InfoHash infoHash : targets(parsed.get())) {
                labels.remove(infoHash, ids);
            }
        }
        return ok();
    }

    /** Deletes only labels that no torrent carries; the rest are skipped. An API key can't strip
     * a label from the user's torrents by deleting it. */
    @POST
    @Path("/deleteTags")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_PLAIN)
    public Response deleteTags(@FormParam("tags") String tags) {
        for (String id : existingLabelIds(tags)) {
            if (!labels.inUse(id)) {
                torrentEngine.deleteLabel(id);
            }
        }
        return ok();
    }

    // ---- Helpers --------------------------------------------------------------------------

    private List<String> existingLabelIds(String tags) {
        return QbtLabels.splitTags(tags).stream()
                .map(labels::byName)
                .flatMap(Optional::stream)
                .map(Label::id)
                .toList();
    }

    private Response forEach(String hashes, Consumer<InfoHash> action) {
        Optional<QbtHashes> parsed = QbtHashes.parse(hashes);
        if (parsed.isEmpty()) {
            return badRequest();
        }
        for (InfoHash infoHash : targets(parsed.get())) {
            action.accept(infoHash);
        }
        return ok();
    }

    /** The named hashes, or every torrent and pending magnet for {@code all}. */
    private List<InfoHash> targets(QbtHashes hashes) {
        if (!hashes.all()) {
            return hashes.hashes();
        }
        return Stream.concat(
                torrentEngine.listTorrents().stream().map(session -> session.metadata().infoHash()),
                torrentEngine.listPendingMagnets().stream().map(TorrentEngine.PendingMagnet::infoHash)).toList();
    }

    private Stream<QbtTorrentInfo> allInfo() {
        long now = System.currentTimeMillis();
        java.nio.file.Path downloads = appDirectories.downloads();
        return Stream.concat(
                torrentEngine.listTorrents().stream().map(session -> QbtTorrentInfo.from(session, labels.registry(), now)),
                torrentEngine.listPendingMagnets().stream()
                        .map(pending -> QbtTorrentInfo.fromPending(pending, labels.registry(), downloads)));
    }

    private Optional<QbtTorrentInfo> infoFor(InfoHash infoHash) {
        return torrentEngine.getTorrent(infoHash)
                .map(session -> QbtTorrentInfo.from(session, labels.registry(), System.currentTimeMillis()))
                .or(() -> torrentEngine.getPendingMagnet(infoHash)
                        .map(pending -> QbtTorrentInfo.fromPending(pending, labels.registry(), appDirectories.downloads())));
    }

    /** The label a category or tag filter names; empty for no filter, "" or an unknown name. */
    private Optional<String> labelFilter(String name) {
        if (name == null || name.isEmpty()) {
            return Optional.empty();
        }
        return labels.byName(name).map(Label::id);
    }

    /** null: no filter. "": no labels at all. Otherwise the label is anywhere in the list. */
    private static boolean matchesLabel(String name, Optional<String> labelId, QbtTorrentInfo info) {
        if (name == null) {
            return true;
        }
        if (name.isEmpty()) {
            return info.category().isEmpty();
        }
        return labelId.isPresent() && info.labelIds().contains(labelId.get());
    }

    private static Response ok() {
        return Response.ok("", MediaType.TEXT_PLAIN).build();
    }

    private static Response badRequest() {
        return fails(Response.Status.BAD_REQUEST);
    }

    private static Response notFound() {
        return Response.status(Response.Status.NOT_FOUND).type(MediaType.TEXT_PLAIN).entity("Not Found").build();
    }

    private static Response fails(Response.Status status) {
        return Response.status(status).type(MediaType.TEXT_PLAIN).entity("Fails.").build();
    }
}
