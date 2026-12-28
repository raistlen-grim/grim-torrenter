import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { combineLatest, switchMap } from 'rxjs';

import { TransferHistory } from '../models/stats.model';
import { TorrentService } from '../services/torrent.service';
import { pollEvery } from '../shared/poll';
import { TransferChart } from '../shared/transfer-chart/transfer-chart';

type Window = 'second' | 'minute';

const POLL_MS: Record<Window, number> = { second: 2000, minute: 15_000 };

const WINDOWS: readonly { id: Window; label: string }[] = [
  { id: 'second', label: 'Last minute' },
  { id: 'minute', label: 'Last hour' },
];

/**
 * This torrent's download and upload over the last minute or hour (design_docs/0102). The
 * history is held in memory on the server only, so a restart starts it afresh. Polled only
 * while the page is open, restarting when the torrent or the window changes.
 */
@Component({
  selector: 'app-speed-section',
  imports: [TransferChart],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="bg-card flex flex-col gap-3 rounded-xl border p-4" aria-labelledby="speedHeading">
      <div class="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
        <h2 id="speedHeading" class="font-display text-lg font-bold">Speed</h2>
        <div class="flex gap-2" role="group" aria-label="Time window">
          @for (option of windows; track option.id) {
            <button
              type="button"
              [attr.aria-pressed]="window() === option.id"
              class="border-input bg-card aria-pressed:border-primary aria-pressed:bg-primary aria-pressed:text-primary-foreground focus-visible:ring-ring/50 h-10 rounded-full border px-3.5 text-sm font-medium outline-none focus-visible:ring-3"
              (click)="window.set(option.id)"
            >
              {{ option.label }}
            </button>
          }
        </div>
      </div>
      <app-transfer-chart [class.opacity-50]="loading()" [history]="history()" [label]="chartLabel()" />
    </section>
  `,
})
export class SpeedSection {
  private readonly torrentService = inject(TorrentService);

  readonly infoHash = input.required<string>();
  readonly windows = WINDOWS;
  readonly window = signal<Window>('second');

  readonly history = toSignal<TransferHistory | null>(
    combineLatest([toObservable(this.infoHash), toObservable(this.window)]).pipe(
      switchMap(([infoHash, window]) =>
        pollEvery(POLL_MS[window], () => this.torrentService.history(infoHash, window)),
      ),
    ),
    { initialValue: null },
  );

  /** The previous window's history stays on screen, dimmed, until the new one arrives. */
  readonly loading = computed(() => {
    const history = this.history();
    return history !== null && history.resolution !== this.window();
  });

  readonly chartLabel = computed(() =>
    this.window() === 'second' ? 'Speed over the last minute' : 'Speed over the last hour',
  );
}
