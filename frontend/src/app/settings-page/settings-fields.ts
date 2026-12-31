import { Settings } from '../models/settings.model';

type KeysOfType<T> = { [K in keyof Settings]: Settings[K] extends T ? K : never }[keyof Settings];
type BooleanKey = KeysOfType<boolean>;
type NumberKey = KeysOfType<number>;
type StringKey = KeysOfType<string>;

interface Base {
  label: string;
  hint: string;
  /** Shown only while this switch is on. */
  showWhen?: BooleanKey;
}

/**
 * One setting as the page draws it. The page is generated from these declarations, so a new
 * setting is one entry here and nothing else.
 *
 * <p>`number` shows the stored value divided by `scale` (bytes/sec as KB/s, minutes as hours).
 * `optionalNumber` is a number with an on/off switch: the switch is either its own boolean
 * setting (`enabledKey`), or, without one, the server's convention that 0 means "off".
 */
export type Field =
  | (Base & { kind: 'toggle'; key: BooleanKey })
  | (Base & { kind: 'number'; key: NumberKey; unit: string; min: number; step?: number; scale?: number })
  | (Base & {
      kind: 'optionalNumber';
      key: NumberKey;
      enabledKey?: BooleanKey;
      unit: string;
      min: number;
      step?: number;
      scale?: number;
      /** What the number starts at when switched on from "off" with nothing stored. */
      fallback: number;
    })
  | (Base & { kind: 'select'; key: StringKey; options: readonly { value: string; label: string }[] })
  | (Base & { kind: 'time'; key: StringKey })
  | (Base & { kind: 'text'; key: StringKey; placeholder?: string });

export type GroupId =
  | 'appearance'
  | 'speed'
  | 'seeding'
  | 'labels'
  | 'network'
  | 'proxy'
  | 'blocklist'
  | 'watch'
  | 'magnets'
  | 'inbox'
  | 'activity'
  | 'security';

export interface Group {
  id: GroupId;
  label: string;
  hint: string;
  fields: readonly Field[];
}

const KB = 1024;
const RESTART = 'Takes effect after the app restarts.';

export const GROUPS: readonly Group[] = [
  {
    id: 'appearance',
    label: 'Appearance',
    hint: 'How the app looks. Shown at once; kept when you save.',
    fields: [
      {
        kind: 'select',
        key: 'theme',
        label: 'Theme',
        hint: 'System follows your device.',
        options: [
          { value: 'SYSTEM', label: 'System' },
          { value: 'LIGHT', label: 'Light' },
          { value: 'DARK', label: 'Dark' },
        ],
      },
      {
        kind: 'text',
        key: 'downloadsFolderShownAs',
        label: 'Downloads folder, as you see it',
        hint: 'Where the downloads folder is on your own machine or network, for example /srv/data/downloads. In Docker the app only knows the folder by its name inside the container, so a torrent’s location is shown relative to the downloads folder until you fill this in. Only used to show paths; nothing is moved.',
      },
    ],
  },
  {
    id: 'speed',
    label: 'Speed limits',
    hint: 'Caps on transfer speed, always or during set hours.',
    fields: [
      { kind: 'optionalNumber', key: 'downloadRateLimitBytesPerSec', label: 'Download limit', hint: 'Caps how fast data is received.', unit: 'KB/s', min: 1, scale: KB, fallback: 1024 },
      { kind: 'optionalNumber', key: 'uploadRateLimitBytesPerSec', label: 'Upload limit', hint: 'Caps how fast data is sent.', unit: 'KB/s', min: 1, scale: KB, fallback: 1024 },
      { kind: 'number', key: 'rateLimitBurstSeconds', label: 'Burst allowance', hint: 'Extra speed allowed in short bursts above a limit. 0 uses the default of 1 second.', unit: 'seconds', min: 0 },
      { kind: 'toggle', key: 'rateLimitScheduleEnabled', label: 'Different limits during set hours', hint: 'Use other limits between two times each day, then return to the limits above.' },
      { kind: 'time', key: 'rateLimitScheduleStart', label: 'From', hint: 'A window crossing midnight, such as 23:00 to 07:00, works.', showWhen: 'rateLimitScheduleEnabled' },
      { kind: 'time', key: 'rateLimitScheduleEnd', label: 'Until', hint: '', showWhen: 'rateLimitScheduleEnabled' },
      { kind: 'optionalNumber', key: 'scheduledDownloadRateLimitBytesPerSec', label: 'Download limit in those hours', hint: 'Replaces the download limit above. Off means no limit in those hours.', unit: 'KB/s', min: 1, scale: KB, fallback: 1024, showWhen: 'rateLimitScheduleEnabled' },
      { kind: 'optionalNumber', key: 'scheduledUploadRateLimitBytesPerSec', label: 'Upload limit in those hours', hint: 'Replaces the upload limit above. Off means no limit in those hours.', unit: 'KB/s', min: 1, scale: KB, fallback: 1024, showWhen: 'rateLimitScheduleEnabled' },
    ],
  },
  {
    id: 'seeding',
    label: 'Seeding',
    hint: 'When to stop uploading what you have downloaded. A torrent can have its own.',
    fields: [
      { kind: 'optionalNumber', key: 'seedRatioLimit', enabledKey: 'seedRatioLimitEnabled', label: 'Stop at ratio', hint: 'Stop seeding once uploaded reaches this many times the download.', unit: 'times', min: 0.1, step: 0.1, fallback: 2 },
      { kind: 'optionalNumber', key: 'seedTimeLimitMinutes', enabledKey: 'seedTimeLimitEnabled', label: 'Stop after', hint: 'Stop seeding after this long, whatever the ratio.', unit: 'hours', min: 0.1, step: 0.5, scale: 60, fallback: 24 },
    ],
  },
  {
    // No settings of its own: the label list is managed by LabelsExtras, which acts at once.
    id: 'labels',
    label: 'Labels',
    hint: 'The labels you can put on torrents and filter the Library by. Changes here happen at once, separately from the Save button.',
    fields: [],
  },
  {
    id: 'network',
    label: 'Network',
    hint: 'How peers are found and connected to.',
    fields: [
      { kind: 'toggle', key: 'acceptIncomingConnections', label: 'Accept incoming connections', hint: `Lets other peers connect to you directly. ${RESTART}` },
      { kind: 'select', key: 'encryptionMode', label: 'Protocol encryption', hint: 'How connections to peers are encrypted. Applies to new connections at once.', options: [{ value: 'DISABLED', label: 'Off' }, { value: 'PREFERRED', label: 'Preferred' }, { value: 'REQUIRED', label: 'Required' }] },
      { kind: 'number', key: 'maxConnectionsPerTorrent', label: 'Connections per torrent', hint: 'The most peers one torrent connects to. A torrent can have its own. Applies the next time a torrent is started by the app, not on pause and resume.', unit: 'peers', min: 1 },
      { kind: 'toggle', key: 'dhtEnabled', label: 'DHT', hint: `Finds peers without a tracker. ${RESTART}` },
      { kind: 'number', key: 'dhtReannounceIntervalSeconds', label: 'Ask DHT for peers every', hint: 'Per torrent. Applies the next time each torrent starts.', unit: 'seconds', min: 60, showWhen: 'dhtEnabled' },
      { kind: 'number', key: 'dhtRefreshIntervalSeconds', label: 'Refresh DHT nodes every', hint: RESTART, unit: 'seconds', min: 60, showWhen: 'dhtEnabled' },
      { kind: 'toggle', key: 'lsdEnabled', label: 'Local discovery', hint: `Finds peers on the same local network. ${RESTART}` },
      { kind: 'number', key: 'lsdAnnounceIntervalSeconds', label: 'Announce locally every', hint: RESTART, unit: 'seconds', min: 60, showWhen: 'lsdEnabled' },
      { kind: 'toggle', key: 'utpEnabled', label: 'uTP (experimental)', hint: `Connects to peers over uTP as well as TCP. ${RESTART}` },
      { kind: 'number', key: 'utpConnectTimeoutSeconds', label: 'uTP connect timeout', hint: 'How long to wait for a peer over uTP before falling back to TCP.', unit: 'seconds', min: 1, showWhen: 'utpEnabled' },
    ],
  },
  {
    id: 'proxy',
    label: 'Proxy',
    hint: 'Send outgoing traffic through a SOCKS5 proxy.',
    fields: [
      { kind: 'toggle', key: 'proxyEnabled', label: 'Use a proxy', hint: 'Peer connections, tracker requests and the blocklist download go through it. New connections use it at once; existing ones stay direct until they reconnect.' },
      { kind: 'text', key: 'proxyHost', label: 'Host', hint: 'The proxy’s hostname or IP address.' },
      { kind: 'number', key: 'proxyPort', label: 'Port', hint: '1 to 65535.', unit: '', min: 1 },
      { kind: 'text', key: 'proxyUsername', label: 'Username', hint: 'Leave empty if the proxy needs no login.' },
      { kind: 'toggle', key: 'proxyBlockUnsupported', label: 'Block anything that can’t use the proxy', hint: `A SOCKS5 proxy can’t carry DHT, uTP, local discovery or incoming connections. With this on they are switched off while the proxy is in use, so nothing goes around it. With it off they keep using your real address. ${RESTART}` },
    ],
  },
  {
    id: 'blocklist',
    label: 'Blocklist',
    hint: 'Refuse connections to and from a list of IP ranges.',
    fields: [
      { kind: 'toggle', key: 'blocklistEnabled', label: 'Use a blocklist', hint: 'Applies to every torrent. Picked up within about a minute of saving, or use Reload.' },
      { kind: 'text', key: 'blocklistSource', label: 'Source', hint: 'A file path or an http(s) address. PeerGuardian .p2p, eMule .dat, plain ranges and CIDR lines are understood, gzip or not. IPv4 only. A relative path is read from the config folder.' },
      { kind: 'number', key: 'blocklistRefreshHours', label: 'Download again every', hint: '0 means only on Reload or when the source changes. A file is re-read whenever it changes.', unit: 'hours', min: 0 },
    ],
  },
  {
    id: 'watch',
    label: 'Watch folder',
    hint: 'Add torrents dropped into a folder.',
    fields: [
      { kind: 'toggle', key: 'watchFolderEnabled', label: 'Watch the folder', hint: 'Any .torrent file put in it is added. Applies to new files at once.' },
      { kind: 'number', key: 'watchFolderRetentionDays', label: 'Keep added files for', hint: 'How long the original .torrent file is kept after it is added.', unit: 'days', min: 1, showWhen: 'watchFolderEnabled' },
      { kind: 'number', key: 'watchFolderPollIntervalSeconds', label: 'Check every', hint: RESTART, unit: 'seconds', min: 1, showWhen: 'watchFolderEnabled' },
    ],
  },
  {
    id: 'magnets',
    label: 'Magnet links',
    hint: 'How hard to try for a magnet link’s details before giving up.',
    fields: [
      { kind: 'number', key: 'magnetFetchTimeBudgetSeconds', label: 'Give up after', hint: 'Applies to magnet links added from now on.', unit: 'seconds', min: 1 },
      { kind: 'number', key: 'magnetFetchCandidatesPerRound', label: 'Peers to ask', hint: 'How many peers are asked for the details.', unit: 'peers', min: 1 },
      { kind: 'number', key: 'magnetFetchConcurrencyLimit', label: 'Ask at once', hint: 'How many of them are asked at the same time.', unit: 'peers', min: 1 },
    ],
  },
  {
    id: 'inbox',
    label: 'Inbox',
    hint: 'What the Inbox tells you about.',
    fields: [
      { kind: 'toggle', key: 'finishedNoticesSkipOtherApps', label: 'Leave out downloads other apps asked for', hint: 'Finished downloads that an app such as Sonarr or Radarr added are not listed. Turn this on only if that app also removes them when they are done: the list is what stops a torrent seeding unnoticed. Problems with those downloads are still shown.' },
    ],
  },
  {
    id: 'activity',
    label: 'Activity',
    hint: 'How long the Activity page’s history is kept.',
    fields: [
      { kind: 'number', key: 'eventLogRetentionDays', label: 'Keep activity for', hint: 'Older entries are removed at the next hourly clean-up.', unit: 'days', min: 1 },
    ],
  },
  {
    id: 'security',
    label: 'Security',
    hint: 'Protect the app with a password.',
    fields: [
      { kind: 'toggle', key: 'authEnabled', label: 'Require a password', hint: 'Protects the whole app and its API. Takes effect on the next request. This does not encrypt the connection: put a reverse proxy with TLS in front before exposing the app beyond your own network.' },
      { kind: 'number', key: 'authTokenTtlDays', label: 'Stay logged in for', hint: 'Days without use before a login is forgotten. Each use starts the count again.', unit: 'days', min: 1, showWhen: 'authEnabled' },
    ],
  },
];

/** What the form holds for each control. */
export type FormValue = string | number | boolean | null;

/** The name of an optionalNumber's on/off control when the setting has no boolean of its own. */
export function switchControl(key: string): string {
  return `${key}__on`;
}

function shown(stored: number, scale = 1): number {
  // One decimal place is as fine as any scaled setting needs (hours from minutes).
  return Math.round((stored / scale) * 10) / 10;
}

/** The form's starting values for these settings. */
export function toFormValues(settings: Settings, groups: readonly Group[] = GROUPS): Record<string, FormValue> {
  const values: Record<string, FormValue> = {};
  for (const field of groups.flatMap((group) => group.fields)) {
    switch (field.kind) {
      case 'number':
        values[field.key] = shown(settings[field.key], field.scale);
        break;
      case 'optionalNumber': {
        const stored = settings[field.key];
        values[field.key] = stored > 0 ? shown(stored, field.scale) : field.fallback;
        if (field.enabledKey) {
          values[field.enabledKey] = settings[field.enabledKey];
        } else {
          values[switchControl(field.key)] = stored > 0;
        }
        break;
      }
      default:
        values[field.key] = settings[field.key] ?? '';
    }
  }
  return values;
}

function isOn(field: Field & { kind: 'optionalNumber' }, values: Record<string, FormValue>): boolean {
  return values[field.enabledKey ?? switchControl(field.key)] === true;
}

/** Whether a field is in play: not hidden by its `showWhen` switch. */
export function isShown(field: Field, values: Record<string, FormValue>): boolean {
  return field.showWhen === undefined || values[field.showWhen] === true;
}

/** Why a field's value can't be saved, or null. Only what is on screen and switched on is
 * checked; the server remains the authority on ranges and reports anything stricter. */
export function fieldError(field: Field, values: Record<string, FormValue>): string | null {
  if (!isShown(field, values)) {
    return null;
  }
  if (field.kind === 'number' || (field.kind === 'optionalNumber' && isOn(field, values))) {
    const value = values[field.key];
    if (typeof value !== 'number' || Number.isNaN(value) || value < field.min) {
      return `Enter ${field.min} or more.`;
    }
  }
  return null;
}

/**
 * The settings to send: the last settings the server gave, with every declared field replaced
 * by the form's value. Starting from the server's copy means a setting this page doesn't
 * declare is sent back unchanged, never dropped.
 */
export function toSettings(
  baseline: Settings,
  values: Record<string, FormValue>,
  groups: readonly Group[] = GROUPS,
): Settings {
  const patch: Record<string, unknown> = {};
  for (const field of groups.flatMap((group) => group.fields)) {
    switch (field.kind) {
      case 'number':
        patch[field.key] = Math.round(Number(values[field.key]) * (field.scale ?? 1) * 1000) / 1000;
        break;
      case 'optionalNumber': {
        const stored = Math.round(Number(values[field.key]) * (field.scale ?? 1) * 1000) / 1000;
        if (field.enabledKey) {
          patch[field.enabledKey] = values[field.enabledKey] === true;
          // Kept as it was while switched off, so switching back on returns to it.
          patch[field.key] = isOn(field, values) ? stored : baseline[field.key];
        } else {
          patch[field.key] = isOn(field, values) ? stored : 0;
        }
        break;
      }
      default:
        patch[field.key] = values[field.key];
    }
  }
  return { ...baseline, ...patch } as Settings;
}
