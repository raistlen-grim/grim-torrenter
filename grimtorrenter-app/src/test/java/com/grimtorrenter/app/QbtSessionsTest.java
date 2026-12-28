package com.grimtorrenter.app;

import com.grimtorrenter.engine.settings.InMemorySettingsStore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The /api/v2 cookie sessions (design_docs/0107): lookup, the per-key and total caps, and
 * revocation by key. */
class QbtSessionsTest {

    private static QbtSessions sessions() {
        QbtSessions sessions = new QbtSessions();
        sessions.settingsStore = new InMemorySettingsStore();
        return sessions;
    }

    @Test
    void anIssuedSessionResolvesToItsKeyUntilDropped() {
        QbtSessions sessions = sessions();
        String sid = sessions.issue("key-a");

        assertEquals(Optional.of("key-a"), sessions.validate(sid));
        sessions.drop(sid);
        assertEquals(Optional.empty(), sessions.validate(sid));
        assertEquals(Optional.empty(), sessions.validate(null));
        assertEquals(Optional.empty(), sessions.validate("made-up"));
    }

    /** What login hands out with auth off - never valid, so switching auth on doesn't turn it
     * into a real session. */
    @Test
    void anUnstoredSidAuthenticatesNothing() {
        QbtSessions sessions = sessions();

        assertEquals(Optional.empty(), sessions.validate(sessions.unstoredSid()));
        assertEquals(0, sessions.size());
    }

    @Test
    void eachKeyKeepsOnlyItsNewestSessionsUpToTheCap() {
        QbtSessions sessions = sessions();
        List<String> sids = new ArrayList<>();
        for (int i = 0; i < QbtSessions.MAX_PER_KEY + 3; i++) {
            sids.add(sessions.issue("key-a"));
        }
        String other = sessions.issue("key-b");

        assertEquals(QbtSessions.MAX_PER_KEY + 1, sessions.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(Optional.empty(), sessions.validate(sids.get(i)));
        }
        assertEquals(Optional.of("key-a"), sessions.validate(sids.get(sids.size() - 1)));
        assertEquals(Optional.of("key-b"), sessions.validate(other));
    }

    @Test
    void theTotalIsCappedAcrossKeys() {
        QbtSessions sessions = sessions();
        String first = sessions.issue("key-0");
        for (int i = 1; i <= QbtSessions.MAX_TOTAL + 5; i++) {
            sessions.issue("key-" + i);
        }

        assertTrue(sessions.size() <= QbtSessions.MAX_TOTAL);
        assertEquals(Optional.empty(), sessions.validate(first));
    }

    @Test
    void droppingAKeysSessionsLeavesOthers() {
        QbtSessions sessions = sessions();
        String a = sessions.issue("key-a");
        String b = sessions.issue("key-b");

        sessions.dropForKey("key-a");

        assertEquals(Optional.empty(), sessions.validate(a));
        assertEquals(Optional.of("key-b"), sessions.validate(b));
    }
}
