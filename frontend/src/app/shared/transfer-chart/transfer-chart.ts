import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';

import { TransferHistory } from '../../models/stats.model';
import { agoLabel, linePath, seriesMax, xTickIndexes, yTicks } from '../chart-geometry';
import { FormatRatePipe } from '../format-rate.pipe';
import { generateLocalId } from '../local-id';

const HEIGHT = 200;
const MARGIN = { top: 10, right: 8, bottom: 26, left: 76 };

function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}

function latest(values: readonly (number | null)[]): number | null {
  for (let index = values.length - 1; index >= 0; index--) {
    if (values[index] !== null) {
      return values[index];
    }
  }
  return null;
}

/**
 * Download and upload over time as two lines on one rate axis (design_docs/0102). Gaps (the app
 * wasn't running) are breaks in the line, not zeros. Used by the Torrent page's speed section;
 * the Engine page will use it too.
 *
 * <p>The two series are told apart by more than colour: the legend names each beside its line
 * key and latest figure, and upload is drawn dashed. To a screen reader the plot is one image
 * whose name gives the latest figure of each series.
 *
 * <p>Sized to its container's width by a ResizeObserver, disconnected on destroy.
 *
 * <p>Pointing at the plot, or focusing it and using the arrow keys (Home and End jump to either
 * end), shows one interval's time and both rates under the chart. "Show as a table" lists every
 * interval, so no value is reachable only by pointing.
 */
@Component({
  selector: 'app-transfer-chart',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { class: 'block' },
  template: `
    <ul class="mb-2 flex flex-wrap gap-x-5 gap-y-1 text-sm" aria-hidden="true">
      <li class="flex items-center gap-2">
        <svg width="18" height="4"><line x1="0" y1="2" x2="18" y2="2" stroke="var(--download)" stroke-width="2" /></svg>
        Download <span class="font-mono tabular-nums">{{ rate(latestDownload()) }}</span>
      </li>
      <li class="flex items-center gap-2">
        <svg width="18" height="4"><line x1="0" y1="2" x2="18" y2="2" stroke="var(--upload)" stroke-width="2" stroke-dasharray="5 3" /></svg>
        Upload <span class="font-mono tabular-nums">{{ rate(latestUpload()) }}</span>
      </li>
    </ul>
    @if (width() > 0) {
      <svg
        role="img"
        tabindex="0"
        class="focus-visible:ring-ring/50 block touch-pan-y rounded-md outline-none focus-visible:ring-3"
        [attr.aria-label]="description()"
        [attr.aria-describedby]="readoutId"
        [attr.width]="width()"
        [attr.height]="height"
        (pointermove)="onPointerMove($event)"
        (pointerdown)="onPointerMove($event)"
        (pointerleave)="hoverIndex.set(null)"
        (keydown)="onKeydown($event)"
        (focus)="onFocus()"
        (blur)="hoverIndex.set(null)"
      >
        @for (tick of yTickMarks(); track tick.label) {
          <line [attr.x1]="margin.left" [attr.x2]="width() - margin.right" [attr.y1]="tick.y" [attr.y2]="tick.y" stroke="var(--border-soft)" />
          <text [attr.x]="margin.left - 8" [attr.y]="tick.y + 4" text-anchor="end" class="fill-muted-foreground font-mono text-[11px]">{{ tick.label }}</text>
        }
        @for (tick of xTickMarks(); track tick.label) {
          <text [attr.x]="tick.x" [attr.y]="height - 6" [attr.text-anchor]="tick.anchor" class="fill-muted-foreground text-[11px]">{{ tick.label }}</text>
        }
        <path [attr.d]="uploadPath()" fill="none" stroke="var(--upload)" stroke-width="2" stroke-dasharray="5 3" stroke-linecap="round" stroke-linejoin="round" />
        <path [attr.d]="downloadPath()" fill="none" stroke="var(--download)" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
        @if (hover(); as point) {
          <line [attr.x1]="point.x" [attr.x2]="point.x" [attr.y1]="margin.top" [attr.y2]="height - margin.bottom" stroke="var(--muted-foreground)" stroke-dasharray="2 3" />
          @if (point.uploadY !== null) {
            <circle [attr.cx]="point.x" [attr.cy]="point.uploadY" r="4" fill="var(--upload)" stroke="var(--card)" stroke-width="2" />
          }
          @if (point.downloadY !== null) {
            <circle [attr.cx]="point.x" [attr.cy]="point.downloadY" r="4" fill="var(--download)" stroke="var(--card)" stroke-width="2" />
          }
        }
      </svg>
      <!-- Always present so the chart's height doesn't jump when the readout appears. -->
      <p [id]="readoutId" class="text-muted-foreground min-h-5 font-mono text-xs tabular-nums" aria-live="polite">
        @if (hover(); as point) {
          {{ point.time }} · Download {{ rate(point.download) }} · Upload {{ rate(point.upload) }}
        } @else {
          Point at the graph, or focus it and use the arrow keys, for one moment's figures.
        }
      </p>
      <button
        type="button"
        class="text-primary focus-visible:ring-ring/50 min-h-11 rounded-md text-sm font-medium outline-none hover:underline focus-visible:ring-3"
        [attr.aria-expanded]="showTable()"
        (click)="showTable.set(!showTable())"
      >
        {{ showTable() ? 'Hide the table' : 'Show as a table' }}
      </button>
      @if (showTable()) {
        <div class="max-h-72 overflow-y-auto rounded-md border" tabindex="0" role="region" [attr.aria-label]="label() + ', as a table'">
          <table class="w-full text-left text-sm">
            <thead class="bg-muted sticky top-0">
              <tr>
                <th scope="col" class="px-3 py-2 font-medium">Time</th>
                <th scope="col" class="px-3 py-2 font-medium">Download</th>
                <th scope="col" class="px-3 py-2 font-medium">Upload</th>
              </tr>
            </thead>
            <tbody class="font-mono text-xs tabular-nums">
              @for (row of rows(); track row.time) {
                <tr class="border-border-soft border-t">
                  <td class="px-3 py-1.5">{{ row.time }}</td>
                  <td class="px-3 py-1.5">{{ rate(row.download) }}</td>
                  <td class="px-3 py-1.5">{{ rate(row.upload) }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
    }
  `,
})
export class TransferChart {
  private readonly formatRate = new FormatRatePipe();

  readonly history = input.required<TransferHistory | null>();
  /** What the chart shows, for its accessible name, e.g. "Speed over the last minute". */
  readonly label = input.required<string>();

  /** Unique per chart, so two on one page don't share an id. */
  readonly readoutId = `chart-readout-${generateLocalId()}`;
  readonly height = HEIGHT;
  readonly margin = MARGIN;
  readonly width = signal(0);

  constructor() {
    const host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    // Absent in a unit-test DOM; the chart then just doesn't draw.
    if (typeof ResizeObserver !== 'undefined') {
      const observer = new ResizeObserver((entries) =>
        this.width.set(Math.floor(entries[0].contentRect.width)),
      );
      observer.observe(host);
      inject(DestroyRef).onDestroy(() => observer.disconnect());
    }
  }

  private readonly count = computed(() => this.history()?.download.length ?? 0);
  private readonly plotWidth = computed(() => Math.max(0, this.width() - MARGIN.left - MARGIN.right));
  private readonly plotHeight = HEIGHT - MARGIN.top - MARGIN.bottom;

  private readonly ticks = computed(() => {
    const history = this.history();
    return yTicks(history ? seriesMax(history.download, history.upload) : 0);
  });

  private readonly x = (index: number): number => {
    const count = this.count();
    return MARGIN.left + (count <= 1 ? this.plotWidth() : (index * this.plotWidth()) / (count - 1));
  };

  private readonly y = (value: number): number => {
    const ticks = this.ticks();
    return MARGIN.top + this.plotHeight - (value / ticks[ticks.length - 1]) * this.plotHeight;
  };

  readonly yTickMarks = computed(() =>
    this.ticks().map((value) => ({ y: this.y(value), label: this.formatRate.transform(value) })),
  );

  /** About four labels across the window, newest ("Now") always among them. */
  readonly xTickMarks = computed(() => {
    const history = this.history();
    const count = this.count();
    if (!history || count === 0) {
      return [];
    }
    const indexes = xTickIndexes(count, Math.max(1, Math.round(count / 4)));
    return indexes.map((index) => ({
      x: this.x(index),
      label: agoLabel((count - 1 - index) * history.intervalSeconds),
      anchor: index === count - 1 ? 'end' : index === 0 ? 'start' : 'middle',
    }));
  });

  readonly downloadPath = computed(() => linePath(this.history()?.download ?? [], this.x, this.y));
  readonly uploadPath = computed(() => linePath(this.history()?.upload ?? [], this.x, this.y));

  readonly latestDownload = computed(() => latest(this.history()?.download ?? []));
  readonly latestUpload = computed(() => latest(this.history()?.upload ?? []));

  /** The interval under the pointer or keyboard cursor, or null. */
  readonly hoverIndex = signal<number | null>(null);
  readonly showTable = signal(false);

  private intervalStart(history: TransferHistory, index: number): number {
    return history.endEpochMillis - (this.count() - index) * history.intervalSeconds * 1000;
  }

  /** Seconds matter in the one-minute window, the weekday in the week-long one. */
  private readonly timeFormat = computed(() => {
    const interval = this.history()?.intervalSeconds ?? 1;
    return new Intl.DateTimeFormat(
      'en-GB',
      interval < 60
        ? { hour: '2-digit', minute: '2-digit', second: '2-digit' }
        : interval < 3600
          ? { hour: '2-digit', minute: '2-digit' }
          : { weekday: 'short', hour: '2-digit', minute: '2-digit' },
    );
  });

  readonly hover = computed(() => {
    const index = this.hoverIndex();
    const history = this.history();
    if (index === null || !history || index >= this.count()) {
      return null;
    }
    const download = history.download[index];
    const upload = history.upload[index];
    return {
      x: this.x(index),
      downloadY: download === null ? null : this.y(download),
      uploadY: upload === null ? null : this.y(upload),
      download,
      upload,
      time: this.timeFormat().format(new Date(this.intervalStart(history, index))),
    };
  });

  /** Every interval, newest first. Built only while the table is open. */
  readonly rows = computed(() => {
    const history = this.history();
    if (!history || !this.showTable()) {
      return [];
    }
    const format = this.timeFormat();
    return history.download
      .map((download, index) => ({
        time: format.format(new Date(this.intervalStart(history, index))),
        download,
        upload: history.upload[index],
      }))
      .reverse();
  });

  onPointerMove(event: PointerEvent): void {
    const count = this.count();
    if (count === 0) {
      return;
    }
    const bounds = (event.currentTarget as Element).getBoundingClientRect();
    const offset = event.clientX - bounds.left - MARGIN.left;
    const step = count <= 1 ? 1 : this.plotWidth() / (count - 1);
    this.hoverIndex.set(clamp(Math.round(offset / step), 0, count - 1));
  }

  onKeydown(event: KeyboardEvent): void {
    const count = this.count();
    if (count === 0) {
      return;
    }
    const current = this.hoverIndex() ?? count - 1;
    const next =
      event.key === 'ArrowLeft'
        ? current - 1
        : event.key === 'ArrowRight'
          ? current + 1
          : event.key === 'Home'
            ? 0
            : event.key === 'End'
              ? count - 1
              : null;
    if (next !== null) {
      event.preventDefault();
      this.hoverIndex.set(clamp(next, 0, count - 1));
    }
  }

  /** Focus starts the readout on the newest interval. */
  onFocus(): void {
    if (this.count() > 0 && this.hoverIndex() === null) {
      this.hoverIndex.set(this.count() - 1);
    }
  }

  readonly description = computed(
    () =>
      `${this.label()}. Download now ${this.rate(this.latestDownload())}, upload now ${this.rate(this.latestUpload())}.`,
  );

  rate(value: number | null): string {
    return value === null ? 'no data' : this.formatRate.transform(value);
  }
}
