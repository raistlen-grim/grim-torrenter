package com.grimtorrenter.app;

import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.events.EventType;
import com.grimtorrenter.engine.events.LibraryEvent;
import com.grimtorrenter.engine.label.Label;
import com.grimtorrenter.engine.label.LabelConflictException;
import com.grimtorrenter.engine.label.LabelRegistry;
import com.grimtorrenter.engine.metainfo.InfoHash;
import com.grimtorrenter.engine.torrent.TorrentSession;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * qBittorrent categories and tags as labels (design_docs/0107): a category is the torrent's
 * first label, its tags are all its labels. Names are matched case-insensitively, as the label
 * registry keeps them unique that way.
 *
 * <p>Changing a torrent's labels here is a read, then a write through
 * {@link TorrentEngine#setTorrentLabels}. Two requests changing the same torrent at the same
 * moment can lose one change; the *arr apps change a torrent one request at a time.
 */
@ApplicationScoped
public class QbtLabels {

    /** At most this many names in one {@code tags} parameter (design_docs/0090): more than the
     * label cap, so no legitimate request is cut short. */
    static final int MAX_TAGS_PER_REQUEST = LabelRegistry.MAX_LABELS;

    @Inject
    TorrentEngine torrentEngine;

    @Inject
    JsonLinesEventStore eventStore;

    LabelRegistry registry() {
        return torrentEngine.labels();
    }

    Optional<Label> byName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String wanted = name.strip();
        return registry().list().stream().filter(label -> label.name().equalsIgnoreCase(wanted)).findFirst();
    }

    /**
     * The label with this name, created if there's none.
     *
     * @throws IllegalArgumentException for an invalid name or when the label cap is reached
     */
    Label findOrCreate(String name) {
        Optional<Label> existing = byName(name);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return registry().create(name);
        } catch (LabelConflictException e) {
            // Created by another request in the meantime.
            return byName(name).orElseThrow(() -> e);
        } catch (UncheckedIOException e) {
            throw new IllegalArgumentException("Could not save the label list: " + e.getMessage(), e);
        }
    }

    /** The names in a comma-separated {@code tags} parameter: trimmed, blanks dropped, duplicates
     * (ignoring case) dropped, at most {@value #MAX_TAGS_PER_REQUEST}. */
    static List<String> splitTags(String tags) {
        if (tags == null || tags.isBlank()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        for (String part : tags.split(",")) {
            String name = part.strip();
            if (!name.isEmpty() && seen.add(name.toLowerCase(Locale.ROOT))) {
                names.add(name);
                if (names.size() == MAX_TAGS_PER_REQUEST) {
                    break;
                }
            }
        }
        return names;
    }

    /** Ids for the named tags, creating labels as needed. A tag that can't be a label (a bad
     * name, or the label cap reached) is skipped and recorded, and the rest go ahead. */
    List<String> resolveTags(List<String> names) {
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            try {
                String id = findOrCreate(name).id();
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            } catch (IllegalArgumentException e) {
                recordProblem("tag \"" + name + "\" skipped: " + e.getMessage());
            }
        }
        return ids;
    }

    /** The labels of a torrent or pending magnet; empty if neither exists. */
    Optional<List<String>> labelsOf(InfoHash infoHash) {
        return torrentEngine.getTorrent(infoHash).map(TorrentSession::labelIds)
                .or(() -> torrentEngine.getPendingMagnet(infoHash).map(TorrentEngine.PendingMagnet::labelIds));
    }

    /**
     * Sets the category and appends tags on one torrent or pending magnet. categoryId replaces
     * the first label (any other copy of it is moved to the front), "" removes the first label,
     * and null leaves it alone. Tags already present are kept where they are. Tags past the
     * per-torrent cap are skipped and recorded.
     *
     * @return false if there's no such torrent
     */
    boolean apply(InfoHash infoHash, String categoryId, List<String> tagIds) {
        Optional<List<String>> current = labelsOf(infoHash);
        if (current.isEmpty()) {
            return false;
        }
        List<String> next = new ArrayList<>(current.get());
        if (categoryId != null) {
            if (categoryId.isEmpty()) {
                if (!next.isEmpty()) {
                    next.remove(0);
                }
            } else if (next.isEmpty() || !next.get(0).equals(categoryId)) {
                next.remove(categoryId);
                if (next.isEmpty()) {
                    next.add(categoryId);
                } else {
                    next.set(0, categoryId);
                }
            }
        }
        for (String tagId : tagIds) {
            if (next.contains(tagId)) {
                continue;
            }
            if (next.size() >= TorrentEngine.MAX_LABELS_PER_TORRENT) {
                recordProblem("tag skipped on " + infoHash.hex() + ": at most "
                        + TorrentEngine.MAX_LABELS_PER_TORRENT + " labels per torrent");
                break;
            }
            next.add(tagId);
        }
        if (next.equals(current.get())) {
            return true;
        }
        return setLabels(infoHash, next);
    }

    /** Removes the given labels from one torrent or pending magnet. */
    boolean remove(InfoHash infoHash, List<String> labelIds) {
        Optional<List<String>> current = labelsOf(infoHash);
        if (current.isEmpty()) {
            return false;
        }
        List<String> next = current.get().stream().filter(id -> !labelIds.contains(id)).toList();
        return next.size() == current.get().size() || setLabels(infoHash, next);
    }

    /** Whether any torrent or pending magnet carries the label. */
    boolean inUse(String labelId) {
        return torrentEngine.listTorrents().stream().anyMatch(s -> s.labelIds().contains(labelId))
                || torrentEngine.listPendingMagnets().stream().anyMatch(p -> p.labelIds().contains(labelId));
    }

    private boolean setLabels(InfoHash infoHash, List<String> ids) {
        try {
            return torrentEngine.setTorrentLabels(infoHash, ids);
        } catch (IllegalArgumentException e) {
            // A label deleted between reading and writing.
            recordProblem("labels not changed on " + infoHash.hex() + ": " + e.getMessage());
            return true;
        }
    }

    /** Something a request asked for that didn't happen, in the log and the event log, as a
     * watch-folder failure is. */
    void recordProblem(String what) {
        String message = "qBittorrent API: " + what;
        Log.warn(message);
        eventStore.record(new LibraryEvent(Instant.now(), EventType.ERROR, null, null, message));
    }
}
