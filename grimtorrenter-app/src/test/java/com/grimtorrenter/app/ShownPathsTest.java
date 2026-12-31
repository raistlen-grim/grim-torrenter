package com.grimtorrenter.app;

import com.grimtorrenter.app.ShownPaths.ShownPath;
import com.grimtorrenter.engine.settings.InMemorySettingsStore;
import com.grimtorrenter.engine.settings.Settings;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** design_docs/0118. */
class ShownPathsTest {

    private static final Path DOWNLOADS = Path.of("/app/downloads");

    @Test
    void withNothingSetThePathIsRelativeToTheDownloadsFolder() {
        assertEquals(new ShownPath("Sintel", true),
                ShownPaths.shown(Path.of("/app/downloads/Sintel"), DOWNLOADS, ""));
        assertEquals(new ShownPath("Sintel/extras/poster.png", true),
                ShownPaths.shown(Path.of("/app/downloads/Sintel/extras/poster.png"), DOWNLOADS, ""));
    }

    @Test
    void aRelativeDownloadsFolderIsResolvedTheSameWayAsItsContent() {
        assertEquals(new ShownPath("Sintel", true),
                ShownPaths.shown(Path.of("downloads/Sintel"), Path.of("downloads"), ""));
        assertEquals(new ShownPath("Sintel", true),
                ShownPaths.shown(Path.of("downloads/./other/../Sintel"), Path.of("downloads"), ""));
    }

    @Test
    void theNameGivenForTheDownloadsFolderMakesAWholePath() {
        assertEquals(new ShownPath("/srv/data/downloads/Sintel", false),
                ShownPaths.shown(Path.of("/app/downloads/Sintel"), DOWNLOADS, "/srv/data/downloads"));
        assertEquals(new ShownPath("/srv/data/downloads/Sintel", false),
                ShownPaths.shown(Path.of("/app/downloads/Sintel"), DOWNLOADS, " /srv/data/downloads/ "));
        assertEquals(new ShownPath("/Sintel", false),
                ShownPaths.shown(Path.of("/app/downloads/Sintel"), DOWNLOADS, "/"));
    }

    /** The folder may be on a Windows machine while this process runs in a Linux container. */
    @Test
    void theSeparatorIsTheOneInTheNameGiven() {
        assertEquals(new ShownPath("D:\\Torrents\\Sintel\\extras", false),
                ShownPaths.shown(Path.of("/app/downloads/Sintel/extras"), DOWNLOADS, "D:\\Torrents\\"));
        assertEquals(new ShownPath("D:\\Sintel", false),
                ShownPaths.shown(Path.of("/app/downloads/Sintel"), DOWNLOADS, "D:\\"));
    }

    @Test
    void contentOutsideTheDownloadsFolderIsShownAsThisProcessSeesIt() {
        assertEquals(new ShownPath("/elsewhere/Sintel", false),
                ShownPaths.shown(Path.of("/elsewhere/Sintel"), DOWNLOADS, "/srv/data/downloads"));
        // A sibling whose name merely starts the same is not inside.
        assertEquals(new ShownPath("/app/downloads-old/Sintel", false),
                ShownPaths.shown(Path.of("/app/downloads-old/Sintel"), DOWNLOADS, ""));
    }

    @Test
    void theSettingIsReadEachTime() {
        InMemorySettingsStore store = new InMemorySettingsStore();
        ShownPaths shownPaths = ShownPaths.of(
                AppDirectories.of(DOWNLOADS, Path.of("/app/config"), Path.of("/app/watch")), store);
        assertEquals(new ShownPath("Sintel", true), shownPaths.of(Path.of("/app/downloads/Sintel")));

        store.update(store.current().withDownloadsFolderShownAs("/srv/data/downloads"));

        assertEquals(new ShownPath("/srv/data/downloads/Sintel", false),
                shownPaths.of(Path.of("/app/downloads/Sintel")));
    }

    @Test
    void aMissingOrPaddedNameIsStoredAsPlainText() {
        Settings settings = Settings.defaults();
        assertEquals("", settings.downloadsFolderShownAs());
        assertEquals("", settings.withDownloadsFolderShownAs(null).downloadsFolderShownAs());
        assertEquals("/srv/data", settings.withDownloadsFolderShownAs("  /srv/data ").downloadsFolderShownAs());
    }
}
