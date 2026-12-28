import { Injectable, effect, inject } from '@angular/core';
import { toast } from '@spartan-ng/brain/sonner';

import { TorrentEventsService } from './torrent-events.service';

/** An event timestamp as epoch millis; 0 (older than any real event) when absent or unparseable. */
function eventTime(timestamp: string | undefined): number {
  const millis = timestamp === undefined ? NaN : Date.parse(timestamp);
  return Number.isNaN(millis) ? 0 : millis;
}

/**
 * Says so when a magnet link gives up. A magnet's row is a real torrent waiting for its details
 * (design_docs/0070), so when the server's fetch gives up it simply drops the row; the
 * MAGNET_ADD_FAILED library event is the only signal (design_docs/0060). Started by the Shell,
 * so it runs on every signed-in page, wherever the magnet was added from.
 *
 * <p>Timestamps are compared as times, not strings: the server's ISO strings drop trailing
 * fractional zeros, so "…:00.55Z" sorts before "…:00.5Z" as text. The cursor starts at the
 * newest event already buffered, so old failures aren't replayed.
 */
@Injectable({ providedIn: 'root' })
export class MagnetFailureNotifier {
  private readonly events = inject(TorrentEventsService);
  private lastSeen = eventTime(this.events.libraryEvents()[0]?.timestamp);

  constructor() {
    effect(() => {
      const events = this.events.libraryEvents();
      const since = this.lastSeen;
      const fresh = events.filter(
        (event) => event.type === 'MAGNET_ADD_FAILED' && eventTime(event.timestamp) > since,
      );
      this.lastSeen = Math.max(since, eventTime(events[0]?.timestamp));
      for (const event of fresh.reverse()) {
        toast.error('A magnet link could not be added', {
          description: event.message ?? event.torrentName ?? event.infoHash ?? undefined,
          duration: 8000,
        });
      }
    });
  }
}
