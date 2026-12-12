import { EventType } from '../models/events.model';
import { HealthCheck, HealthState, ServiceState, ServiceStatus } from '../models/system.model';
import { TorrentState, TrackerState } from '../models/torrent.model';
import { StatusTone } from './status-indicator/status-indicator';

export interface StatusDisplay {
  icon: string;
  label: string;
  tone: StatusTone;
}

/** Label wording deliberately departs from the raw enum in one place - STOPPED displays
 * as "Paused", matching the style guide's own status vocabulary (design_docs/0033); the
 * backend enum itself is untouched, this is a display-only mapping. */
const TORRENT_STATE_DISPLAY: Record<TorrentState, StatusDisplay> = {
  DOWNLOADING: { icon: 'pi-arrow-down', label: 'Downloading', tone: 'active' },
  SEEDING: { icon: 'pi-arrow-up', label: 'Seeding', tone: 'active' },
  VERIFYING: { icon: 'pi-refresh', label: 'Verifying', tone: 'active' },
  STOPPED: { icon: 'pi-pause', label: 'Paused', tone: 'dim' },
  // The first announce of an add or resume is still in flight - design_docs/0098.
  STARTING: { icon: 'pi-spin pi-spinner', label: 'Starting', tone: 'dim' },
  ERROR: { icon: 'pi-exclamation-triangle', label: 'Error', tone: 'alarm' },
  // Not a real backend TorrentState - a pending magnet, see design_docs/0070.
  FETCHING_METADATA: { icon: 'pi-spin pi-spinner', label: 'Fetching metadata', tone: 'dim' },
  // A pending magnet added or paused stopped - design_docs/0107.
  METADATA_STOPPED: { icon: 'pi-pause', label: 'Paused, no metadata yet', tone: 'dim' },
};

export function torrentStateDisplay(state: TorrentState): StatusDisplay {
  return TORRENT_STATE_DISPLAY[state];
}

const TRACKER_STATE_DISPLAY: Record<TrackerState, StatusDisplay> = {
  WORKING: { icon: 'pi-check-circle', label: 'Working', tone: 'active' },
  ERROR: { icon: 'pi-exclamation-triangle', label: 'Error', tone: 'alarm' },
  UNKNOWN: { icon: 'pi-circle', label: 'Unknown', tone: 'dim' },
};

export function trackerStateDisplay(state: TrackerState): StatusDisplay {
  return TRACKER_STATE_DISPLAY[state];
}

/** See design_docs/0055. ERROR reuses the same alarm tone as a torrent/tracker error;
 * SEEDING_LIMIT_REACHED is 'dim' rather than 'alarm' - it's an expected, user-configured
 * outcome (a limit doing exactly what it was set to do), not a problem. SERVER_STARTED is
 * 'active' - a genuinely notable timeline marker (e.g. correlating other events against an
 * auto-updater like Watchtower recreating the container), not routine noise.
 * DHT_UNAVAILABLE/PEER_SERVER_UNAVAILABLE (design_docs/0059) are 'alarm' - the same condition
 * the Services page shows live, just with a timestamp; same icon as SERVICE_DISPLAY below for
 * that same reason. MAGNET_ADD_FAILED (design_docs/0060) is likewise 'alarm' - the real
 * failure reason lives in the event's own message field (torrentName is always null for this
 * type, see EventType's own Javadoc), which the Events page template already renders as
 * plain text. TRACKER_UNREACHABLE is 'alarm' like every other reachability problem in this
 * table; TRACKER_RECOVERED is 'active' like COMPLETED/SERVER_STARTED - genuinely good news,
 * not routine. Both fold the specific tracker URL into the message field rather than the
 * label, matching MAGNET_ADD_FAILED's own precedent for per-instance detail.
 * BLOCKLIST_UPDATED is 'dim' (routine housekeeping - a scheduled refresh doing its job),
 * BLOCKLIST_FAILED 'alarm' (protection is running on a stale or missing list); both fold the
 * detail into the message, like the tracker events. design_docs/0078. */
const EVENT_TYPE_DISPLAY: Record<EventType, StatusDisplay> = {
  ADDED: { icon: 'pi-plus-circle', label: 'Added', tone: 'active' },
  COMPLETED: { icon: 'pi-check-circle', label: 'Completed', tone: 'active' },
  ERROR: { icon: 'pi-exclamation-triangle', label: 'Error', tone: 'alarm' },
  REMOVED: { icon: 'pi-trash', label: 'Removed', tone: 'dim' },
  SEEDING_LIMIT_REACHED: { icon: 'pi-pause', label: 'Seeding limit reached', tone: 'dim' },
  SERVER_STARTED: { icon: 'pi-server', label: 'Server started', tone: 'active' },
  DHT_UNAVAILABLE: { icon: 'pi-sitemap', label: 'DHT unavailable', tone: 'alarm' },
  PEER_SERVER_UNAVAILABLE: { icon: 'pi-sign-in', label: 'Peer server unavailable', tone: 'alarm' },
  MAGNET_ADD_FAILED: { icon: 'pi-link', label: 'Magnet add failed', tone: 'alarm' },
  TRACKER_UNREACHABLE: { icon: 'pi-wifi', label: 'Tracker unreachable', tone: 'alarm' },
  TRACKER_RECOVERED: { icon: 'pi-wifi', label: 'Tracker recovered', tone: 'active' },
  LSD_UNAVAILABLE: { icon: 'pi-wifi', label: 'LSD unavailable', tone: 'alarm' },
  BLOCKLIST_UPDATED: { icon: 'pi-ban', label: 'Blocklist updated', tone: 'dim' },
  BLOCKLIST_FAILED: { icon: 'pi-ban', label: 'Blocklist failed', tone: 'alarm' },
  STORAGE_UNWRITABLE: { icon: 'pi-folder', label: 'Storage not writable', tone: 'alarm' },
};

export function eventTypeDisplay(type: EventType): StatusDisplay {
  return EVENT_TYPE_DISPLAY[type];
}

/** Engine-wide singleton subsystems only (DHT, the inbound peer server, LSD - design_docs/0062
 * added the third) - see design_docs/0059. name is matched against TorrentEngine's own stable
 * identifiers ("dht"/"peerServer"/"lsd"); an unrecognized name falls back to itself as the
 * label rather than throwing, so a future backend-only addition degrades gracefully instead of
 * breaking the page. */
const SERVICE_DISPLAY: Record<string, { label: string; icon: string }> = {
  dht: { label: 'DHT', icon: 'pi-sitemap' },
  peerServer: { label: 'Peer Server', icon: 'pi-sign-in' },
  lsd: { label: 'LSD', icon: 'pi-wifi' },
};

/** RUNNING/DISABLED/FAILED map onto the same 'active'/'dim'/'alarm' ink-weight vocabulary
 * every other status display in this app already uses (see StatusTone's own Javadoc) -
 * DISABLED is 'dim' like STOPPED/Paused, a deliberately inert state, not a problem. DEGRADED
 * also reuses 'dim' rather than adding a 4th tone (confirmed with the user, staying within
 * The style guide's deliberate 3-tone cap) - it isn't a problem either (DHT is running and
 * self-healing), just not yet fully populated. Reusing 'dim' alone would read identically to
 * DISABLED though, so services-page.html adds its own explicit "sparse" text for DEGRADED
 * rows, the same way it already adds an explicit checkmark for RUNNING rather than relying on
 * tone alone (see design_docs/0059's "explicit healthy checkmarks" addendum, and its own
 * DEGRADED-state addendum). */
const SERVICE_STATE_TONE: Record<ServiceState, StatusTone> = {
  RUNNING: 'active',
  DEGRADED: 'dim',
  DISABLED: 'dim',
  FAILED: 'alarm',
};

export function serviceStatusDisplay(status: ServiceStatus): StatusDisplay {
  const display = SERVICE_DISPLAY[status.name] ?? { label: status.name, icon: 'pi-question-circle' };
  return { icon: display.icon, label: display.label, tone: SERVICE_STATE_TONE[status.state] };
}

/** The Health page's groups, in the backend's own order (design_docs/0086). An unrecognised
 * name falls back to itself, so a backend-only addition still shows up. */
const HEALTH_GROUP_LABELS: Record<string, string> = {
  network: 'Network services',
  storage: 'Storage',
  connectivity: 'Connectivity',
  protection: 'Protection',
  build: 'This build',
};

export function healthGroupLabel(name: string): string {
  return HEALTH_GROUP_LABELS[name] ?? name;
}

/** Health checks by their stable backend name. The three network services keep the labels and
 * icons SERVICE_DISPLAY above already gives them. */
const HEALTH_CHECK_DISPLAY: Record<string, { label: string; icon: string }> = {
  ...SERVICE_DISPLAY,
  downloads: { label: 'Downloads folder', icon: 'pi-folder' },
  config: { label: 'Config folder', icon: 'pi-folder' },
  watch: { label: 'Watch folder', icon: 'pi-folder-open' },
  freeSpace: { label: 'Free space', icon: 'pi-database' },
  incoming: { label: 'Incoming connections', icon: 'pi-sign-in' },
  trackers: { label: 'Trackers', icon: 'pi-megaphone' },
  proxy: { label: 'Proxy', icon: 'pi-globe' },
  blocklist: { label: 'IP blocklist', icon: 'pi-ban' },
  auth: { label: 'Password', icon: 'pi-lock' },
  version: { label: 'Version', icon: 'pi-tag' },
  uptime: { label: 'Running for', icon: 'pi-clock' },
  user: { label: 'Running as', icon: 'pi-user' },
};

/** Same three-tone ink-weight vocabulary as everything else here: only FAILED is the alarm,
 * OK is active, and INFO/WARNING/DISABLED are all dim - told apart by the message beside them
 * (and OK by its checkmark), the same "never tone alone" rule serviceStatusDisplay() follows.
 * WARNING staying dim rather than becoming a fourth tone matches DEGRADED above. */
const HEALTH_STATE_TONE: Record<HealthState, StatusTone> = {
  OK: 'active',
  INFO: 'dim',
  WARNING: 'dim',
  DISABLED: 'dim',
  FAILED: 'alarm',
};

export function healthCheckDisplay(check: HealthCheck): StatusDisplay {
  const display = HEALTH_CHECK_DISPLAY[check.name] ?? { label: check.name, icon: 'pi-question-circle' };
  return { icon: display.icon, label: display.label, tone: HEALTH_STATE_TONE[check.state] };
}
