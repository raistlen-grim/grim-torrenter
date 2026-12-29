import { EventType } from '../models/events.model';

/** How an event reads in a list: a short label, and whether it is a problem, good news or
 * routine. Wording only; the server decides what happened (design_docs/0055). A seeding limit
 * being reached is routine, not a problem: it is a limit doing what it was set to do. */
export interface EventLabel {
  label: string;
  tone: 'problem' | 'good' | 'routine';
}

const LABELS: Record<EventType, EventLabel> = {
  ADDED: { label: 'Added', tone: 'routine' },
  COMPLETED: { label: 'Finished downloading', tone: 'good' },
  ERROR: { label: 'Error', tone: 'problem' },
  REMOVED: { label: 'Removed', tone: 'routine' },
  SEEDING_LIMIT_REACHED: { label: 'Seeding limit reached', tone: 'routine' },
  SERVER_STARTED: { label: 'App started', tone: 'routine' },
  DHT_UNAVAILABLE: { label: 'DHT unavailable', tone: 'problem' },
  PEER_SERVER_UNAVAILABLE: { label: 'Incoming connections unavailable', tone: 'problem' },
  MAGNET_ADD_FAILED: { label: 'Magnet link gave up', tone: 'problem' },
  TRACKER_UNREACHABLE: { label: 'Tracker not answering', tone: 'routine' },
  TRACKER_RECOVERED: { label: 'Tracker answering again', tone: 'routine' },
  LSD_UNAVAILABLE: { label: 'Local discovery unavailable', tone: 'problem' },
  BLOCKLIST_UPDATED: { label: 'Blocklist updated', tone: 'routine' },
  BLOCKLIST_FAILED: { label: 'Blocklist update failed', tone: 'problem' },
  STORAGE_UNWRITABLE: { label: 'Storage not writable', tone: 'problem' },
  WATCH_FOLDER_ADD_FAILED: { label: 'Watch folder file not added', tone: 'problem' },
};

/** An event type this client doesn't know falls back to its own name, so a server-only
 * addition still shows up. */
export function eventLabel(type: EventType): EventLabel {
  return LABELS[type] ?? { label: type, tone: 'routine' };
}
