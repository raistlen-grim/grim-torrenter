package com.grimtorrenter.app;

import com.grimtorrenter.engine.settings.SettingsStore;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cookie sessions (the {@code SID} cookie) for the qBittorrent-compatible API's
 * username-and-password mode (design_docs/0107): an *arr app logs in with an API key as the
 * password and sends the cookie from then on. In memory only, like SessionTokenStore, with the
 * same sliding TTL (Settings.authTokenTtlDays). Each session remembers which key logged it in;
 * QbtAuthenticationFilter also checks that the key still exists, so a session can never outlive
 * its key, and ApiKeys.revoke() drops them at once anyway.
 *
 * <p>Bounded: at most {@value #MAX_PER_KEY} sessions per key (a client that logs in again on
 * every restart, or on every 403, would otherwise pile them up) and {@value #MAX_TOTAL} in all.
 * Past either cap the oldest goes - the oldest for that key first. The caps are enforced with a
 * scan of a map that the caps themselves keep small, and are approximate under concurrent logins
 * (two at once may both see room); the next login, or the hourly sweep, trims any excess. No
 * locks.
 *
 * <p>Also holds the /api/v2 login throttle: its own LoginThrottle instance, never the web UI's,
 * because the throttle is global and a misconfigured *arr app retrying a wrong key every minute
 * mustn't lock the user out of the web UI (design_docs/0094).
 */
@ApplicationScoped
public class QbtSessions {

    static final int MAX_PER_KEY = 16;
    static final int MAX_TOTAL = 256;
    private static final int SID_BYTES = 32;

    private record Session(String keyId, Instant expiry, long sequence) {
    }

    @Inject
    SettingsStore settingsStore;

    final LoginThrottle loginThrottle = new LoginThrottle();

    private final Map<String, Session> sessionsById = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final SecureRandom random = new SecureRandom();

    /** A fresh SID for keyId, evicting past the caps. */
    String issue(String keyId) {
        trim(keyId);
        String sid = newSid();
        sessionsById.put(sid, new Session(keyId, Instant.now().plus(ttl()), sequence.incrementAndGet()));
        return sid;
    }

    /** A random SID that's never stored - what login hands out with auth off. Clients insist on a
     * cookie, and one that later authenticates nothing is the right one: switching auth on must
     * not turn a session from the open period into a valid one. */
    String unstoredSid() {
        return newSid();
    }

    /** The key a live session belongs to, refreshing its sliding expiry; empty if unknown or
     * expired (an expired one is removed). */
    Optional<String> validate(String sid) {
        if (sid == null) {
            return Optional.empty();
        }
        Duration ttl = ttl();
        Session refreshed = sessionsById.computeIfPresent(sid, (id, session) -> session.expiry().isAfter(Instant.now())
                ? new Session(session.keyId(), Instant.now().plus(ttl), session.sequence())
                : null);
        return refreshed == null ? Optional.empty() : Optional.of(refreshed.keyId());
    }

    void drop(String sid) {
        if (sid != null) {
            sessionsById.remove(sid);
        }
    }

    void dropForKey(String keyId) {
        sessionsById.values().removeIf(session -> session.keyId().equals(keyId));
    }

    int size() {
        return sessionsById.size();
    }

    @Scheduled(every = "1h")
    void sweepExpired() {
        Instant now = Instant.now();
        sessionsById.values().removeIf(session -> session.expiry().isBefore(now));
    }

    /** Makes room for one more session for keyId. */
    private void trim(String keyId) {
        while (sessionsById.values().stream().filter(session -> session.keyId().equals(keyId)).count() >= MAX_PER_KEY) {
            if (!removeOldest(keyId)) {
                break;
            }
        }
        while (sessionsById.size() >= MAX_TOTAL) {
            if (!removeOldest(null)) {
                break;
            }
        }
    }

    /** Removes the oldest session (of keyId, or of any key when null). False if none. */
    private boolean removeOldest(String keyId) {
        Optional<Map.Entry<String, Session>> oldest = sessionsById.entrySet().stream()
                .filter(entry -> keyId == null || entry.getValue().keyId().equals(keyId))
                .min(Comparator.comparingLong(entry -> entry.getValue().sequence()));
        oldest.ifPresent(entry -> sessionsById.remove(entry.getKey(), entry.getValue()));
        return oldest.isPresent();
    }

    private String newSid() {
        byte[] bytes = new byte[SID_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private Duration ttl() {
        return Duration.ofDays(settingsStore.current().authTokenTtlDays());
    }
}
