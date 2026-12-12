package com.grimtorrenter.app;

import com.grimtorrenter.engine.engine.TorrentEngine;
import com.grimtorrenter.engine.settings.Settings;
import com.grimtorrenter.engine.settings.SettingsStore;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * qBittorrent's {@code app/*} version endpoints (design_docs/0107). The versions are pinned: web
 * API 2.11.2 is the lowest that turns on everything Sonarr branches on, and app version v5.0.0
 * makes Scryer use the 5.x verbs (stop/start rather than pause/resume). Both of 5.x's and 4.x's
 * verbs are accepted on input either way.
 */
@Path("/api/v2/app")
public class QbtAppResource {

    static final String WEB_API_VERSION = "2.11.2";
    static final String APP_VERSION = "v5.0.0";

    @GET
    @Path("/webapiVersion")
    @Produces(MediaType.TEXT_PLAIN)
    public String webapiVersion() {
        return WEB_API_VERSION;
    }

    @Inject
    SettingsStore settingsStore;

    @Inject
    AppDirectories appDirectories;

    @Inject
    TorrentEngine torrentEngine;

    @GET
    @Path("/version")
    @Produces(MediaType.TEXT_PLAIN)
    public String version() {
        return APP_VERSION;
    }

    /**
     * The preferences Sonarr and Scryer read, and nothing else. Two values matter more than they
     * look: {@code queueing_enabled} is sent as false explicitly, because Sonarr assumes true when
     * it's missing, and {@code max_ratio_act} is 0 ("pause"), because Sonarr's Test fails if the
     * client would remove a torrent at its limit. There's no inactive-seeding limit. {@code dht}
     * is whether DHT is running now: Sonarr won't send a magnet without trackers when it's off.
     */
    @GET
    @Path("/preferences")
    @Produces(MediaType.APPLICATION_JSON)
    public Map<String, Object> preferences() {
        Settings settings = settingsStore.current();
        Map<String, Object> preferences = new LinkedHashMap<>();
        preferences.put("save_path", appDirectories.downloads().toAbsolutePath().normalize().toString());
        preferences.put("auto_tmm_enabled", false);
        preferences.put("max_ratio_enabled", settings.seedRatioLimitEnabled());
        preferences.put("max_ratio", settings.seedRatioLimit());
        preferences.put("max_seeding_time_enabled", settings.seedTimeLimitEnabled());
        preferences.put("max_seeding_time", settings.seedTimeLimitMinutes());
        preferences.put("max_inactive_seeding_time_enabled", false);
        preferences.put("max_inactive_seeding_time", 0);
        preferences.put("max_ratio_act", 0);
        preferences.put("queueing_enabled", false);
        preferences.put("dht", torrentEngine.dhtStatus().enabled());
        return preferences;
    }
}
