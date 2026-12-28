import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';

import { Torrent, Tracker } from '../models/torrent.model';
import { TorrentService } from '../services/torrent.service';
import { pollWhileInput } from '../shared/poll-while-input';
import { TrackerRow, plainRow, trackerRow } from './tracker-facts';

const POLL_MS = 5000;

/**
 * Where this torrent's peers come from: each tracker, then the trackerless sources the server
 * says apply to it, one line each in a dense table (design_docs/0108: this section is for
 * someone who knows what a tracker is, so it favours figures over explanation). Polled only
 * while the page is open (design_docs/0031). A failing tracker is muted here and raised nowhere.
 * On a narrow screen the table scrolls sideways inside its card instead of growing taller.
 */
@Component({
  selector: 'app-sources-section',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="bg-card rounded-xl border" aria-labelledby="sourcesHeading">
      <h2 id="sourcesHeading" class="font-display px-4 pt-4 pb-2 text-lg font-bold">
        Where peers come from
      </h2>
      @if (rows().length === 0) {
        <p class="text-muted-foreground px-4 pb-4 text-sm">This torrent lists no trackers.</p>
      } @else {
        <!-- Focusable so a keyboard can scroll it sideways when it is wider than the screen. -->
        <div
          class="focus-visible:ring-ring/50 overflow-x-auto rounded-b-xl outline-none focus-visible:ring-3"
          tabindex="0"
          role="region"
          aria-labelledby="sourcesHeading"
        >
          <table class="w-full text-left text-sm whitespace-nowrap">
            <thead class="text-muted-foreground text-xs">
              <tr>
                <th scope="col" class="px-4 py-2 font-medium">Source</th>
                <th scope="col" class="px-3 py-2 font-medium">Status</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Seeders</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Downloaders</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Peers given</th>
                <th scope="col" class="px-3 py-2 font-medium">Last asked</th>
                <th scope="col" class="px-3 py-2 font-medium">Asks again</th>
                <th scope="col" class="py-2 pr-4 pl-3 text-right font-medium">Tier</th>
              </tr>
            </thead>
            <tbody>
              @for (row of rows(); track row.key) {
                <tr class="border-border-soft border-t">
                  <th scope="row" class="px-4 py-2 font-mono text-xs font-medium">{{ row.name }}</th>
                  <td class="px-3 py-1" [class.text-muted-foreground]="row.quiet" [class.text-ok]="!row.quiet">
                    @if (row.error) {
                      <!-- The reason is a sentence, so it opens on its own line below and the
                           row itself stays one line. -->
                      <button
                        type="button"
                        class="focus-visible:ring-ring/50 -mx-1.5 inline-flex min-h-7 items-center gap-1 rounded-md px-1.5 underline decoration-dotted underline-offset-4 outline-none focus-visible:ring-3"
                        [attr.aria-expanded]="opened().has(row.key)"
                        (click)="toggle(row.key)"
                      >
                        {{ row.status }}<span class="sr-only">, show why</span>
                        <span aria-hidden="true" class="text-xs">{{ opened().has(row.key) ? '▴' : '▾' }}</span>
                      </button>
                    } @else {
                      {{ row.status }}
                    }
                  </td>
                  <td class="px-3 py-2 text-right font-mono text-xs tabular-nums">{{ row.seeders }}</td>
                  <td class="px-3 py-2 text-right font-mono text-xs tabular-nums">{{ row.downloaders }}</td>
                  <td class="px-3 py-2 text-right font-mono text-xs tabular-nums">{{ row.peers }}</td>
                  <td class="px-3 py-2">{{ row.lastAsked }}</td>
                  <td class="px-3 py-2">{{ row.asksAgain }}</td>
                  <td class="py-2 pr-4 pl-3 text-right font-mono text-xs tabular-nums">{{ row.tier }}</td>
                </tr>
                @if (row.error && opened().has(row.key)) {
                  <tr>
                    <td colspan="8" class="text-muted-foreground px-4 pt-0 pb-2 text-sm wrap-anywhere whitespace-normal">
                      {{ row.error }}
                    </td>
                  </tr>
                }
              }
            </tbody>
          </table>
        </div>
      }
    </section>
  `,
})
export class SourcesSection {
  private readonly torrentService = inject(TorrentService);

  readonly torrent = input.required<Torrent>();
  private readonly infoHash = computed(() => this.torrent().infoHash);

  private readonly trackers = toSignal(
    pollWhileInput(this.infoHash, POLL_MS, (hash) => this.torrentService.trackers(hash)),
    { initialValue: [] as Tracker[] },
  );

  /** Which failing trackers have their reason open, by announce URL. */
  readonly opened = signal<ReadonlySet<string>>(new Set());

  toggle(key: string): void {
    this.opened.update((current) => {
      const next = new Set(current);
      if (!next.delete(key)) {
        next.add(key);
      }
      return next;
    });
  }

  readonly rows = computed<TrackerRow[]>(() => {
    const torrent = this.torrent();
    // Read on each poll, which is what keeps "5 minutes ago" current.
    const now = Date.now();
    const rows = this.trackers().map((tracker) => trackerRow(tracker, now));
    if (torrent.usesDht) {
      rows.push(plainRow('DHT', 'In use'));
    }
    if (torrent.usesLsd) {
      rows.push(plainRow('Local network', 'In use'));
    }
    return rows;
  });
}
