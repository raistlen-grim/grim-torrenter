import { ChangeDetectionStrategy, Component, inject, input, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';
import { finalize, forkJoin } from 'rxjs';

import { SettingsService } from '../services/settings.service';
import { TorrentService } from '../services/torrent.service';
import { apiErrorMessage } from '../shared/api-error';
import { LimitMode, modeFor, modeOptions, sentinelFor, syncValueDisabled } from '../shared/limit-mode';

const BYTES_PER_KB = 1024;
const MINUTES_PER_HOUR = 60;

type RowKey = 'download' | 'upload' | 'connections' | 'ratio' | 'time';

interface Row {
  key: RowKey;
  label: string;
  unit: string;
  step: string;
  min: string;
  note?: string;
  options: { label: string; value: LimitMode }[];
}

function control(mode: LimitMode, value: number) {
  return new FormGroup({
    mode: new FormControl<LimitMode>(mode, { nonNullable: true }),
    value: new FormControl(value, { nonNullable: true }),
  });
}

/**
 * This torrent's own limits: download and upload speed and connections (design_docs/0072), and
 * the ratio and time at which it stops seeding (design_docs/0054). Each is one of three choices
 * - the global default, a value of its own, or no limit - which is the server's own
 * negative/zero/positive convention behind a readable control (shared/limit-mode).
 *
 * <p>Closed until asked for, so opening a torrent's page costs no request for limits most
 * visits never look at. Opening loads the torrent's overrides and the global settings together,
 * so "Use the default" can say what the default currently is. Both overrides are saved with one
 * button; if one of the two requests fails the message says so and the form stays open.
 */
@Component({
  selector: 'app-limits-section',
  imports: [HlmButton, HlmInput, ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="bg-card rounded-xl border" aria-labelledby="limitsHeading">
      <div class="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 px-4 py-3">
        <h2 id="limitsHeading" class="font-display text-lg font-bold">Limits for this torrent</h2>
        @if (!open()) {
          <button hlmBtn variant="outline" class="h-11 px-4" [disabled]="loading()" (click)="load()">
            Change limits
          </button>
        }
      </div>
      @if (open()) {
        <form class="flex flex-col gap-4 border-t px-4 py-4" [formGroup]="form" (ngSubmit)="save()">
          @for (row of rows(); track row.key) {
            <fieldset class="flex flex-wrap items-end gap-x-3 gap-y-2" [formGroupName]="row.key">
              <legend class="mb-1 text-sm font-medium">{{ row.label }}</legend>
              <select
                formControlName="mode"
                [attr.aria-label]="row.label"
                class="border-input bg-card focus-visible:border-ring focus-visible:ring-ring/50 h-11 min-w-0 flex-[1_1_14rem] rounded-md border px-3 text-sm outline-none focus-visible:ring-3"
              >
                @for (option of row.options; track option.value) {
                  <option [value]="option.value">{{ option.label }}</option>
                }
              </select>
              @if (form.controls[row.key].controls.mode.value === 'custom') {
                <span class="flex items-center gap-2">
                  <input
                    hlmInput
                    type="number"
                    formControlName="value"
                    class="h-11 w-28"
                    [attr.aria-label]="row.label + ', ' + row.unit"
                    [attr.min]="row.min"
                    [attr.step]="row.step"
                  />
                  <span class="text-muted-foreground text-sm">{{ row.unit }}</span>
                </span>
              }
              @if (row.note) {
                <p class="text-muted-foreground basis-full text-sm">{{ row.note }}</p>
              }
            </fieldset>
          }
          <div class="flex flex-wrap gap-2">
            <button hlmBtn type="submit" class="h-11 px-4" [disabled]="saving()">Save limits</button>
            <button hlmBtn type="button" variant="ghost" class="h-11 px-4" (click)="open.set(false)">
              Cancel
            </button>
          </div>
        </form>
      }
    </section>
  `,
})
export class LimitsSection {
  private readonly torrentService = inject(TorrentService);
  private readonly settingsService = inject(SettingsService);

  readonly infoHash = input.required<string>();
  readonly open = signal(false);
  readonly loading = signal(false);
  readonly saving = signal(false);
  readonly rows = signal<Row[]>([]);

  readonly form = new FormGroup({
    download: control('default', 500),
    upload: control('default', 500),
    connections: control('default', 30),
    ratio: control('default', 2),
    time: control('default', 24),
  });

  constructor() {
    for (const group of Object.values(this.form.controls)) {
      syncValueDisabled(group.controls.mode, group.controls.value);
    }
  }

  load(): void {
    const infoHash = this.infoHash();
    this.loading.set(true);
    forkJoin([
      this.torrentService.limits(infoHash),
      this.torrentService.seedingLimits(infoHash),
      this.settingsService.current(),
    ])
      .pipe(finalize(() => this.loading.set(false)))
      .subscribe({
        next: ([limits, seeding, settings]) => {
          const kb = (bytes: number) => Math.round(bytes / BYTES_PER_KB);
          const speedDefault = (bytes: number) =>
            bytes > 0 ? `Use the default (${kb(bytes)} KB/s)` : 'Use the default (no limit)';
          const defaultHours = settings.seedTimeLimitMinutes / MINUTES_PER_HOUR;

          this.rows.set([
            {
              key: 'download',
              label: 'Download speed',
              unit: 'KB/s',
              step: '1',
              min: '1',
              options: modeOptions(speedDefault(settings.downloadRateLimitBytesPerSec)),
            },
            {
              key: 'upload',
              label: 'Upload speed',
              unit: 'KB/s',
              step: '1',
              min: '1',
              options: modeOptions(speedDefault(settings.uploadRateLimitBytesPerSec)),
            },
            {
              key: 'connections',
              label: 'Connections',
              unit: 'peers',
              step: '1',
              min: '1',
              note: 'A change here takes effect the next time the app starts.',
              options: modeOptions(`Use the default (${settings.maxConnectionsPerTorrent})`),
            },
            {
              key: 'ratio',
              label: 'Stop seeding at ratio',
              unit: 'times its size',
              step: '0.1',
              min: '0.1',
              options: modeOptions(
                settings.seedRatioLimitEnabled
                  ? `Use the default (${settings.seedRatioLimit})`
                  : 'Use the default (no limit)',
              ),
            },
            {
              key: 'time',
              label: 'Stop seeding after',
              unit: 'hours',
              step: '0.5',
              min: '0.5',
              options: modeOptions(
                settings.seedTimeLimitEnabled
                  ? `Use the default (${defaultHours.toFixed(1)} hours)`
                  : 'Use the default (no limit)',
              ),
            },
          ]);

          // Where there is no override, the value field starts at the global default so that
          // choosing "Custom" begins from a sensible number.
          const or = (override: number, fallback: number) => (override > 0 ? override : fallback);
          this.form.setValue({
            download: {
              mode: modeFor(limits.downloadBytesPerSecOverride),
              value: kb(or(limits.downloadBytesPerSecOverride, settings.downloadRateLimitBytesPerSec)) || 500,
            },
            upload: {
              mode: modeFor(limits.uploadBytesPerSecOverride),
              value: kb(or(limits.uploadBytesPerSecOverride, settings.uploadRateLimitBytesPerSec)) || 500,
            },
            connections: {
              mode: modeFor(limits.maxConnectionsOverride),
              value: or(limits.maxConnectionsOverride, settings.maxConnectionsPerTorrent),
            },
            ratio: {
              mode: modeFor(seeding.ratioLimit),
              value: or(seeding.ratioLimit, settings.seedRatioLimit),
            },
            time: {
              mode: modeFor(seeding.timeLimitMinutes),
              value: or(seeding.timeLimitMinutes, settings.seedTimeLimitMinutes) / MINUTES_PER_HOUR,
            },
          });
          this.open.set(true);
        },
        error: (error: unknown) =>
          toast.error('Could not load the limits', {
            description: apiErrorMessage(error, 'Please try again.'),
          }),
      });
  }

  save(): void {
    const value = this.form.getRawValue();
    const custom = Object.values(value).filter((row) => row.mode === 'custom');
    if (custom.some((row) => !(row.value > 0))) {
      toast.error('A custom limit needs a number above zero');
      return;
    }
    const infoHash = this.infoHash();
    this.saving.set(true);
    forkJoin([
      this.torrentService.updateLimits(infoHash, {
        downloadBytesPerSecOverride: sentinelFor(
          value.download.mode,
          Math.round(value.download.value * BYTES_PER_KB),
        ),
        uploadBytesPerSecOverride: sentinelFor(
          value.upload.mode,
          Math.round(value.upload.value * BYTES_PER_KB),
        ),
        maxConnectionsOverride: sentinelFor(
          value.connections.mode,
          Math.round(value.connections.value),
        ),
      }),
      this.torrentService.updateSeedingLimits(infoHash, {
        ratioLimit: sentinelFor(value.ratio.mode, value.ratio.value),
        timeLimitMinutes: sentinelFor(
          value.time.mode,
          Math.round(value.time.value * MINUTES_PER_HOUR),
        ),
      }),
    ])
      .pipe(finalize(() => this.saving.set(false)))
      .subscribe({
        next: () => {
          toast.success('Limits saved');
          this.open.set(false);
        },
        error: (error: unknown) =>
          toast.error('Could not save all the limits', {
            description: apiErrorMessage(error, 'Open the limits again to see what was saved.'),
          }),
      });
  }
}
