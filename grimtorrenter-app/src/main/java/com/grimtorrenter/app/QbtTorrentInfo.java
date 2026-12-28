package com.grimtorrenter.app;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.label.Label;
import com.grimtorrenter.engine.label.LabelRegistry;
import com.grimtorrenter.engine.metainfo.MultiFileTorrent;
import com.grimtorrenter.engine.torrent.Eta;
import com.grimtorrenter.engine.torrent.EtaStatus;
import com.grimtorrenter.engine.torrent.SeedingLimitOverride;
import com.grimtorrenter.engine.torrent.TorrentSession;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * One entry of qBittorrent's {@code torrents/info} (design_docs/0107): every field Sonarr,
 * Radarr and Scryer read, under qBittorrent's names. Built from a live session or a pending
 * magnet, never stored.
 *
 * <ul>
 *   <li>{@code size} is the wanted bytes, the denominator of {@code progress}: Sonarr works out
 *       what's left as size x (1 - progress). {@code total_size} is the whole torrent.</li>
 *   <li>{@code ratio} and {@code seeding_time} come from the same figures the engine's seeding
 *       limit check uses, so an *arr app's removal check agrees with the engine.</li>
 *   <li>Paths follow qBittorrent's shape: {@code content_path} is the file or the torrent's own
 *       directory, {@code save_path} the directory that holds it, and {@code root_path} the
 *       torrent's own directory, or empty for a single file.</li>
 *   <li>{@code category} is the first label and {@code tags} all of them, first included.</li>
 * </ul>
 */
public record QbtTorrentInfo(
        String hash,
        @JsonProperty("infohash_v1") String infohashV1,
        @JsonProperty("infohash_v2") String infohashV2,
        String name,
        long size,
        @JsonProperty("total_size") long totalSize,
        @JsonProperty("amount_left") long amountLeft,
        double progress,
        long eta,
        String state,
        String category,
        String tags,
        @JsonProperty("save_path") String savePath,
        @JsonProperty("root_path") String rootPath,
        @JsonProperty("content_path") String contentPath,
        double ratio,
        @JsonProperty("ratio_limit") double ratioLimit,
        @JsonProperty("seeding_time") long seedingTime,
        @JsonProperty("seeding_time_limit") long seedingTimeLimit,
        @JsonProperty("inactive_seeding_time_limit") long inactiveSeedingTimeLimit,
        @JsonProperty("last_activity") long lastActivity,
        @JsonProperty("added_on") long addedOn,
        @JsonProperty("completion_on") long completionOn,
        long uploaded,
        long downloaded,
        long upspeed,
        long dlspeed,
        @JsonProperty("private") boolean isPrivate,
        /** The labels as ids, for filtering by category or tag; not sent. */
        @JsonIgnore List<String> labelIds
) {

    static QbtTorrentInfo from(TorrentSession session, LabelRegistry labels, long nowMillis) {
        String hash = session.metadata().infoHash().hex();
        long wanted = session.wantedBytes();
        long remaining = Math.max(0, session.bytesRemaining());
        boolean complete = remaining == 0;
        long downloadRate = session.downloadRate().bytesPerSec();
        long uploadRate = session.uploadRate().bytesPerSec();
        Eta eta = session.eta();
        long downloaded = session.bytesDownloaded();
        long uploaded = session.bytesUploaded();
        long completedAt = session.completedAtEpochMillis();
        SeedingLimitOverride override = session.seedingLimitOverride();
        Path content = session.contentPath().toAbsolutePath().normalize();
        Path save = content.getParent();
        boolean multiFile = session.metadata() instanceof MultiFileTorrent;
        Instant addedAt = session.addedAt();
        return new QbtTorrentInfo(
                hash,
                hash,
                "",
                session.metadata().name(),
                wanted,
                session.metadata().totalLength(),
                remaining,
                session.progress(),
                eta.status() == EtaStatus.ESTIMATE && eta.seconds() != null ? eta.seconds() : QbtMapping.NO_ETA,
                QbtMapping.state(session.state(), complete, session.missingFiles(), downloadRate, uploadRate),
                category(session.labelIds(), labels),
                tags(session.labelIds(), labels),
                save.toString(),
                multiFile ? content.toString() : "",
                content.toString(),
                downloaded > 0 ? (double) uploaded / downloaded : 0,
                QbtMapping.ratioLimitOut(override.ratioLimit()),
                completedAt > 0 ? Math.max(0, (nowMillis - completedAt) / 1000) : 0,
                QbtMapping.seedingTimeLimitOut(override.timeLimitMinutes()),
                QbtMapping.LIMIT_GLOBAL,
                session.lastActivityMillis() / 1000,
                addedAt != null ? addedAt.getEpochSecond() : 0,
                completedAt > 0 ? completedAt / 1000 : -1,
                uploaded,
                downloaded,
                uploadRate,
                downloadRate,
                session.metadata().isPrivate(),
                session.labelIds());
    }

    /** A magnet still waiting for its metadata. Like qBittorrent's own metaDL entry, it has no
     * size or files yet, and its content path is the save path. */
    static QbtTorrentInfo fromPending(TorrentEngine.PendingMagnet pending, LabelRegistry labels, Path downloads) {
        String hash = pending.infoHash().hex();
        String savePath = downloads.toAbsolutePath().normalize().toString();
        SeedingLimitOverride override = Objects.requireNonNullElse(pending.seedingLimitOverride(),
                SeedingLimitOverride.INHERIT);
        return new QbtTorrentInfo(
                hash,
                hash,
                "",
                pending.displayName() != null ? pending.displayName() : hash,
                0,
                0,
                0,
                0,
                QbtMapping.NO_ETA,
                QbtMapping.pendingState(pending.stopped()),
                category(pending.labelIds(), labels),
                tags(pending.labelIds(), labels),
                savePath,
                "",
                savePath,
                0,
                QbtMapping.ratioLimitOut(override.ratioLimit()),
                0,
                QbtMapping.seedingTimeLimitOut(override.timeLimitMinutes()),
                QbtMapping.LIMIT_GLOBAL,
                0,
                0,
                -1,
                0,
                0,
                0,
                0,
                false,
                pending.labelIds());
    }

    /** The first label's name, or "" for none: qBittorrent's "uncategorized". */
    static String category(List<String> labelIds, LabelRegistry labels) {
        for (String id : labelIds) {
            Optional<Label> label = labels.get(id);
            if (label.isPresent()) {
                return label.get().name();
            }
        }
        return "";
    }

    /** Every label's name, first included, joined the way qBittorrent writes tags. */
    static String tags(List<String> labelIds, LabelRegistry labels) {
        return labelIds.stream()
                .map(labels::get)
                .flatMap(Optional::stream)
                .map(Label::name)
                .collect(Collectors.joining(", "));
    }
}
