import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { HlmButton } from '@spartan-ng/helm/button';
import { toast } from '@spartan-ng/brain/sonner';
import { Subject, merge } from 'rxjs';

import { BlocklistStatus } from '../models/blocklist.model';
import { BlocklistService } from '../services/blocklist.service';
import { apiErrorMessage } from '../shared/api-error';
import { pollEvery } from '../shared/poll';

const POLL_MS = 5000;
const dateTime = new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'short' });
const count = new Intl.NumberFormat('en-GB');

/**
 * What the blocklist is doing right now, and a Reload that acts at once (design_docs/0078).
 * Polled only while this group is open.
 */
@Component({
  selector: 'app-blocklist-extras',
  imports: [HlmButton],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-3 border-t px-4 py-4">
      <h3 class="font-semibold">Right now</h3>
      <p class="text-sm" aria-live="polite">{{ statusLine() }}</p>
      @if (status()?.lastError; as error) {
        <p class="text-destructive text-sm wrap-anywhere">{{ error }}</p>
      }
      <button hlmBtn variant="outline" type="button" class="h-11 self-start px-4" [disabled]="reloading()" (click)="reload()">
        {{ reloading() ? 'Reloading…' : 'Reload' }}
      </button>
    </div>
  `,
})
export class BlocklistExtras {
  private readonly blocklistService = inject(BlocklistService);

  readonly reloading = signal(false);
  private readonly reloaded = new Subject<BlocklistStatus>();
  readonly status = toSignal<BlocklistStatus | null>(
    merge(pollEvery(POLL_MS, () => this.blocklistService.status()), this.reloaded),
    { initialValue: null },
  );

  readonly statusLine = computed(() => {
    const status = this.status();
    if (!status) {
      return 'Checking.';
    }
    if (status.loading) {
      return 'Loading the list.';
    }
    if (!status.enabled) {
      return 'Off.';
    }
    if (status.rangeCount === 0) {
      return status.lastError ? 'The list is not loaded.' : 'Waiting to load.';
    }
    const parts = [`Enforcing ${count.format(status.rangeCount)} IP ranges`];
    if (status.loadedAtEpochMillis > 0) {
      parts.push(`loaded ${dateTime.format(new Date(status.loadedAtEpochMillis))}`);
    }
    if (status.blockedCount > 0) {
      parts.push(`${count.format(status.blockedCount)} connections refused since the app started`);
    }
    return `${parts.join(', ')}.`;
  });

  reload(): void {
    this.reloading.set(true);
    this.blocklistService.reload().subscribe({
      next: (status) => {
        this.reloading.set(false);
        this.reloaded.next(status);
      },
      error: (error: unknown) => {
        this.reloading.set(false);
        toast.error('Could not reload the blocklist', { description: apiErrorMessage(error, 'Please try again.') });
      },
    });
  }
}
