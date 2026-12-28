import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { switchMap } from 'rxjs';

import { HistoryResolution, TransferHistory } from '../models/stats.model';
import { DiskUsage, HealthReport, ResourceUsage } from '../models/system.model';
import { LimitSource } from '../models/torrent.model';
import { StatsService } from '../services/stats.service';
import { SystemService } from '../services/system.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { eventLabel } from '../shared/event-labels';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { limitSourceName } from '../shared/limit-source';
import { pluralTorrentCount } from '../shared/plural-torrent-count';
import { pollEvery } from '../shared/poll';
import { TransferChart } from '../shared/transfer-chart/transfer-chart';
import { healthGroupLabel, healthRow, healthSummary } from './health-labels';

const HEALTH_POLL_MS = 15_000;
const USAGE_POLL_MS = 5000;
const DISK_POLL_MS = 30_000;
const HISTORY_POLL_MS: Record<HistoryResolution, number> = {
  second: 2000,
  minute: 15_000,
  hour: 60_000,
};
const RECENT_EVENTS = 6;

const WINDOWS: readonly { id: HistoryResolution; label: string; chartLabel: string }[] = [
  { id: 'second', label: 'Last minute', chartLabel: 'Throughput over the last minute' },
  { id: 'minute', label: 'Last 2 hours', chartLabel: 'Throughput over the last 2 hours' },
  { id: 'hour', label: 'Last 7 days', chartLabel: 'Throughput over the last 7 days' },
];

interface Tile {
  label: string;
  value: string;
  note: string;
  /** Amber only when a limit is holding traffic back right now. */
  attention: boolean;
}

interface Meter {
  name: string;
  value: string;
  width: string;
}

const bytes = new FormatBytesPipe();
const time = new Intl.DateTimeFormat('en-GB', { timeStyle: 'short' });

function rateTile(label: string, rate: number, limit: number, source: LimitSource, capped: boolean): Tile {
  const from = limitSourceName(source, "a torrent's own limit");
  const note =
    limit <= 0
      ? 'No limit'
      : `${capped ? 'At the limit' : 'Limit'} of ${bytes.transform(limit)}/s${from ? `, from ${from}` : ''}`;
  return { label, value: `${bytes.transform(rate)}/s`, note, attention: capped };
}

function percent(fraction: number): string {
  return `${Math.round(Math.min(1, Math.max(0, fraction)) * 100)}%`;
}

/**
 * The engine as a whole (design_docs/0108): one sentence on its health, the live figures,
 * throughput over time, every health check with the server's own message, the process's
 * headroom, and the last few things that happened.
 *
 * <p>Nothing here is decided in the browser. The health report's states and messages are the
 * server's (design_docs/0086), the live figures are its "transfer" WebSocket message
 * (design_docs/0102), and this page only names and lays them out. Its polls run only while the
 * page is open and each skips a failed tick instead of ending (shared/poll).
 *
 * <p>Not shown, because nothing reports them yet (TODO.md, "UI rebuild"): engine-wide peer
 * count and where peers came from, open files, uTP share, and how long the engine has gone
 * without an incoming connection.
 */
@Component({
  selector: 'app-engine-page',
  imports: [RouterLink, TransferChart],
  templateUrl: './engine-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EnginePage {
  private readonly events = inject(TorrentEventsService);
  private readonly system = inject(SystemService);
  private readonly stats = inject(StatsService);

  readonly windows = WINDOWS;
  readonly window = signal<HistoryResolution>('minute');

  private readonly health = toSignal<HealthReport | null>(
    pollEvery(HEALTH_POLL_MS, () => this.system.health()),
    { initialValue: null },
  );
  private readonly usage = toSignal<ResourceUsage | null>(
    pollEvery(USAGE_POLL_MS, () => this.system.resourceUsage()),
    { initialValue: null },
  );
  private readonly disk = toSignal<DiskUsage | null>(
    pollEvery(DISK_POLL_MS, () => this.system.diskUsage()),
    { initialValue: null },
  );
  readonly history = toSignal<TransferHistory | null>(
    toObservable(this.window).pipe(
      switchMap((window) => pollEvery(HISTORY_POLL_MS[window], () => this.stats.history(window))),
    ),
    { initialValue: null },
  );

  /** The previous window's history stays on screen, dimmed, until the new one arrives. */
  readonly historyLoading = computed(() => {
    const history = this.history();
    return history !== null && history.resolution !== this.window();
  });

  readonly chartLabel = computed(
    () => WINDOWS.find((option) => option.id === this.window())?.chartLabel ?? '',
  );

  readonly summary = computed(() => {
    const health = this.health();
    return health
      ? { text: healthSummary(health.status), status: health.status }
      : { text: 'Checking the engine.', status: 'OK' as const };
  });

  readonly torrentCount = computed(() => pluralTorrentCount(this.events.torrents().length));

  readonly tiles = computed<Tile[]>(() => {
    const transfer = this.events.transfer();
    const disk = this.disk();
    const tiles: Tile[] = [];
    if (transfer) {
      tiles.push(
        rateTile(
          'Download',
          transfer.downloadRateBytesPerSec,
          transfer.downloadLimitBytesPerSec,
          transfer.downloadLimitSource,
          transfer.downloadCapped,
        ),
        rateTile(
          'Upload',
          transfer.uploadRateBytesPerSec,
          transfer.uploadLimitBytesPerSec,
          transfer.uploadLimitSource,
          transfer.uploadCapped,
        ),
      );
    }
    if (disk) {
      tiles.push({
        label: 'Disk free',
        value: bytes.transform(disk.freeBytes),
        note: 'In the downloads folder',
        attention: false,
      });
    }
    if (transfer) {
      tiles.push({
        label: 'Lifetime ratio',
        value: transfer.ratio === null ? 'None yet' : transfer.ratio.toFixed(2),
        note: `${bytes.transform(transfer.lifetimeUploadedBytes)} sent, ${bytes.transform(transfer.lifetimeDownloadedBytes)} received`,
        attention: false,
      });
    }
    return tiles;
  });

  readonly groups = computed(() =>
    (this.health()?.groups ?? []).map((group) => ({
      name: group.name,
      label: healthGroupLabel(group.name),
      rows: group.checks.map(healthRow),
    })),
  );

  readonly meters = computed<Meter[]>(() => {
    const usage = this.usage();
    if (!usage) {
      return [];
    }
    const meters: Meter[] = [
      {
        name: 'Memory',
        value: `${bytes.transform(usage.heapUsedBytes)} of ${bytes.transform(usage.heapMaxBytes)}`,
        width: percent(usage.heapMaxBytes > 0 ? usage.heapUsedBytes / usage.heapMaxBytes : 0),
      },
    ];
    // -1 is the JVM's own "can't tell" (see ResourceUsage); the meter is left out then.
    if (usage.processCpuLoad >= 0) {
      const cores = usage.availableProcessors === 1 ? '1 core' : `${usage.availableProcessors} cores`;
      meters.push({
        name: 'Processor',
        value: `${percent(usage.processCpuLoad)} of ${cores}`,
        width: percent(usage.processCpuLoad),
      });
    }
    return meters;
  });

  /** The newest few of the events the WebSocket has delivered since this tab opened. The full,
   * stored history is the Activity page's. */
  readonly recent = computed(() =>
    this.events
      .libraryEvents()
      .slice(0, RECENT_EVENTS)
      .map((event, index) => {
        const label = eventLabel(event.type);
        return {
          key: `${event.timestamp}-${index}`,
          time: time.format(new Date(event.timestamp)),
          label: label.label,
          problem: label.tone === 'problem',
          text: event.torrentName ?? event.message ?? '',
        };
      }),
  );
}
