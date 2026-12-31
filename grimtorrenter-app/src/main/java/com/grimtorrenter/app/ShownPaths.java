package com.grimtorrenter.app;

import com.grimtorrenter.engine.settings.SettingsStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

/**
 * Turns where a torrent's content is, as this process sees it, into a path worth showing a
 * person. In a container the process's own path (/app/downloads/...) is not one the person can
 * open, so what is shown is either relative to the downloads folder, or - once the
 * downloadsFolderShownAs setting says what that folder is called outside - a whole path built
 * on it. Display only: nothing here is opened or resolved. See design_docs/0118.
 */
@ApplicationScoped
public class ShownPaths {

    @Inject
    AppDirectories appDirectories;

    @Inject
    SettingsStore settingsStore;

    /** For plain JUnit tests that build a bean by hand, without CDI. */
    static ShownPaths of(AppDirectories appDirectories, SettingsStore settingsStore) {
        ShownPaths shownPaths = new ShownPaths();
        shownPaths.appDirectories = appDirectories;
        shownPaths.settingsStore = settingsStore;
        return shownPaths;
    }

    /**
     * @param path              what to show
     * @param inDownloadsFolder true when path is relative to the downloads folder, so a client
     *                          says "in the downloads folder, under ..."; false when it is a
     *                          whole path
     */
    public record ShownPath(String path, boolean inDownloadsFolder) {
    }

    /** Reads the setting each time, so a change shows on the next snapshot. */
    public ShownPath of(Path content) {
        return shown(content, appDirectories.downloads(), settingsStore.current().downloadsFolderShownAs());
    }

    /** Content outside the downloads folder (nothing puts it there today) falls back to the
     * process's own absolute path, which is at least true. */
    static ShownPath shown(Path content, Path downloads, String downloadsShownAs) {
        Path absolute = content.toAbsolutePath().normalize();
        Path folder = downloads.toAbsolutePath().normalize();
        if (!absolute.startsWith(folder) || absolute.equals(folder)) {
            return new ShownPath(absolute.toString(), false);
        }
        Path relative = folder.relativize(absolute);
        if (downloadsShownAs == null || downloadsShownAs.isBlank()) {
            return new ShownPath(joined("", '/', relative), true);
        }
        // The folder may be on a machine with different separators from this one (a Windows
        // host, a Linux container), so the separator is taken from what was typed.
        String base = downloadsShownAs.strip();
        char separator = base.indexOf('\\') >= 0 && base.indexOf('/') < 0 ? '\\' : '/';
        int end = base.length();
        while (end > 0 && base.charAt(end - 1) == separator) {
            end--;
        }
        return new ShownPath(joined(base.substring(0, end) + separator, separator, relative), false);
    }

    private static String joined(String prefix, char separator, Path relative) {
        StringBuilder path = new StringBuilder(prefix);
        boolean first = true;
        for (Path part : relative) {
            if (!first) {
                path.append(separator);
            }
            path.append(part);
            first = false;
        }
        return path.toString();
    }
}
