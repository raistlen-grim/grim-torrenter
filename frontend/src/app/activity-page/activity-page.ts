import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { HlmButton } from '@spartan-ng/helm/button';

import { LibraryEvent } from '../models/events.model';
import { EventsService } from '../services/events.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { eventLabel } from '../shared/event-labels';
import {
  ACTIVITY_FILTERS,
  ActivityFilter,
  groupByDay,
  matchesActivityFilter,
  mergeEvents,
} from './activity-days';

/** How many events are drawn at first, and how many more each "Show earlier" adds. */
const PAGE = 100;

const time = new Intl.DateTimeFormat('en-GB', { timeStyle: 'short' });

/**
 * What happened, newest first, grouped by day (design_docs/0108): torrents added, finished,
 * removed or stopped by a limit, and engine events. A curated history, not a debug log
 * (design_docs/0055).
 *
 * <p>The stored history is fetched once on entry; events pushed over the WebSocket since are
 * merged in, each shown once, so the page stays current without polling. If the fetch fails
 * the live events still show and a retry is offered (design_docs/0095).
 *
 * <p>The server's list is bounded by its retention setting, but may still be long, so only the
 * newest are drawn until more are asked for.
 */
@Component({
  selector: 'app-activity-page',
  imports: [HlmButton, RouterLink],
  templateUrl: './activity-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ActivityPage {
  private readonly eventsService = inject(EventsService);
  private readonly torrentEvents = inject(TorrentEventsService);

  readonly filters = ACTIVITY_FILTERS;
  readonly filter = signal<ActivityFilter>('all');
  readonly loadFailed = signal(false);
  readonly loaded = signal(false);
  private readonly stored = signal<LibraryEvent[]>([]);
  private readonly shown = signal(PAGE);
  /** Read once: day headings ("Today") are worked out against when the page was opened. */
  private readonly openedAt = new Date();

  constructor() {
    this.load();
  }

  load(): void {
    this.loadFailed.set(false);
    this.eventsService.list().subscribe({
      next: (events) => {
        this.stored.set(events);
        this.loaded.set(true);
      },
      error: () => {
        this.loadFailed.set(true);
        this.loaded.set(true);
      },
    });
  }

  private readonly matching = computed(() => {
    const filter = this.filter();
    return mergeEvents(this.stored(), this.torrentEvents.libraryEvents()).filter((event) =>
      matchesActivityFilter(event, filter),
    );
  });

  readonly hasMore = computed(() => this.matching().length > this.shown());

  readonly days = computed(() => {
    // A torrent that has since been removed has no page to link to.
    const present = new Set(this.torrentEvents.torrents().map((torrent) => torrent.infoHash));
    return groupByDay(this.matching().slice(0, this.shown()), this.openedAt).map((day) => ({
      key: day.key,
      heading: day.heading,
      events: day.events.map((event, index) => {
        const label = eventLabel(event.type);
        return {
          key: `${event.timestamp}-${event.type}-${index}`,
          time: time.format(new Date(event.timestamp)),
          label: label.label,
          tone: label.tone,
          name: event.torrentName,
          link: event.infoHash !== null && present.has(event.infoHash) ? event.infoHash : null,
          message: event.message,
        };
      }),
    }));
  });

  setFilter(filter: ActivityFilter): void {
    this.filter.set(filter);
    this.shown.set(PAGE);
  }

  showEarlier(): void {
    this.shown.update((count) => count + PAGE);
  }
}
