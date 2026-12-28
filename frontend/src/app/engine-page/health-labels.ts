import { HealthCheck, HealthReport, HealthState } from '../models/system.model';

/**
 * Labels for the health report's stable names (design_docs/0086). The server decides every
 * state and writes every message; this only names things. An unrecognised name falls back to
 * itself, so a server-only addition still shows up.
 */
const GROUP_LABELS: Record<string, string> = {
  network: 'Network services',
  storage: 'Storage',
  connectivity: 'Connectivity',
  protection: 'Protection',
  build: 'This build',
};

const CHECK_LABELS: Record<string, string> = {
  dht: 'DHT',
  peerServer: 'Peer server',
  lsd: 'Local discovery',
  downloads: 'Downloads folder',
  config: 'Config folder',
  watch: 'Watch folder',
  freeSpace: 'Free space',
  incoming: 'Incoming connections',
  trackers: 'Trackers',
  proxy: 'Proxy',
  blocklist: 'IP blocklist',
  auth: 'Password',
  version: 'Version',
  uptime: 'Running for',
  user: 'Running as',
};

/** The word shown beside a check. INFO is a plain fact with nothing to say about its state,
 * so it has no word; its message stands alone. */
const STATE_WORDS: Record<HealthState, string> = {
  OK: 'Healthy',
  INFO: '',
  WARNING: 'Worth a look',
  FAILED: 'Not working',
  DISABLED: 'Off',
};

export interface HealthRow {
  name: string;
  label: string;
  state: HealthState;
  stateWord: string;
  message: string;
}

export function healthGroupLabel(name: string): string {
  return GROUP_LABELS[name] ?? name;
}

export function healthCheckLabel(name: string): string {
  return CHECK_LABELS[name] ?? name;
}

export function healthRow(check: HealthCheck): HealthRow {
  return {
    name: check.name,
    label: healthCheckLabel(check.name),
    state: check.state,
    stateWord: STATE_WORDS[check.state],
    message: check.message,
  };
}

/** The page's opening sentence, from the report's overall status (the worst state present). */
export function healthSummary(status: HealthReport['status']): string {
  switch (status) {
    case 'OK':
      return 'The engine is healthy.';
    case 'WARNING':
      return 'The engine is running. Something below is worth a look.';
    case 'FAILED':
      return 'Part of the engine is not working.';
  }
}
