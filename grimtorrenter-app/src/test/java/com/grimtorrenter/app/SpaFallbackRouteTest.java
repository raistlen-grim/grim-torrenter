package com.grimtorrenter.app;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which paths get the app shell (design_docs/0068). The route itself needs a built frontend,
 * so only the decision is tested here. */
class SpaFallbackRouteTest {

    @Test
    void aPageOfTheAppGetsTheAppShell() {
        assertTrue(SpaFallbackRoute.servesAppShell("/engine"));
        assertTrue(SpaFallbackRoute.servesAppShell("/inbox"));
        assertTrue(SpaFallbackRoute.servesAppShell("/torrents/0123456789abcdef0123456789abcdef01234567"));
        // Only the prefix itself and what is below it belongs to the API.
        assertTrue(SpaFallbackRoute.servesAppShell("/apiary"));
        assertTrue(SpaFallbackRoute.servesAppShell("/wsx"));
    }

    @Test
    void theApiTheWebSocketAndQuarkusKeepTheirOwnAnswers() {
        assertFalse(SpaFallbackRoute.servesAppShell("/api"));
        assertFalse(SpaFallbackRoute.servesAppShell("/api/torrents/nope"));
        assertFalse(SpaFallbackRoute.servesAppShell("/api/v2/app/version"));
        assertFalse(SpaFallbackRoute.servesAppShell("/ws/torrents"));
        assertFalse(SpaFallbackRoute.servesAppShell("/q/health"));
    }

    @Test
    void filesAndTheRootAreLeftToTheStaticHandler() {
        assertFalse(SpaFallbackRoute.servesAppShell("/"));
        assertFalse(SpaFallbackRoute.servesAppShell("/main-ABC123.js"));
        assertFalse(SpaFallbackRoute.servesAppShell("/favicon.ico"));
        assertFalse(SpaFallbackRoute.servesAppShell("/media/font.woff2"));
        assertFalse(SpaFallbackRoute.servesAppShell(""));
    }
}
