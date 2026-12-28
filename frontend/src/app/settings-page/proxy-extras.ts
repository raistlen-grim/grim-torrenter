import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';
import { Subject, merge } from 'rxjs';

import { ProxyStatus, ProxyTestResult } from '../models/proxy.model';
import { ProxyService } from '../services/proxy.service';
import { apiErrorMessage } from '../shared/api-error';
import { pollEvery } from '../shared/poll';

const POLL_MS = 10_000;

/**
 * The parts of Proxy that act at once, apart from the page's Save: the proxy password, which
 * the server keeps in its own file and never sends back (design_docs/0079), a connection test,
 * and what the proxy is doing right now. The status is polled only while this group is open.
 */
@Component({
  selector: 'app-proxy-extras',
  imports: [HlmButton, HlmInput],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-3 border-t px-4 py-4">
      <div class="flex flex-col gap-1">
        <h3 class="font-semibold">Proxy password</h3>
        <p class="text-muted-foreground text-sm">
          {{ status()?.hasPassword ? 'A password is set.' : 'No password is set.' }}
          It is never shown again, and is saved at once, separately from the Save button.
        </p>
      </div>
      <form class="flex flex-wrap items-end gap-2" (submit)="$event.preventDefault(); setPassword()">
        <div class="flex min-w-0 flex-[1_1_14rem] flex-col gap-1">
          <label for="proxyPassword" class="text-sm font-medium">New proxy password</label>
          <input hlmInput id="proxyPassword" type="password" class="h-11" autocomplete="off" [value]="password()" (input)="password.set($any($event.target).value)" />
        </div>
        <button hlmBtn variant="outline" type="submit" class="h-11 px-4" [disabled]="busy() || password() === ''">
          Set password
        </button>
        @if (status()?.hasPassword) {
          <button hlmBtn variant="ghost" type="button" class="h-11 px-4" [disabled]="busy()" (click)="clearPassword()">
            Remove password
          </button>
        }
      </form>
    </div>

    <div class="flex flex-col gap-3 border-t px-4 py-4">
      <h3 class="font-semibold">Right now</h3>
      <p class="text-sm" aria-live="polite">{{ statusLine() }}</p>
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <button hlmBtn variant="outline" type="button" class="h-11 px-4" [disabled]="busy() || unsaved()" (click)="test()">
          Test the proxy
        </button>
        @if (unsaved()) {
          <span class="text-muted-foreground text-sm">The test uses what is saved. Save your changes first.</span>
        }
      </div>
      @if (testResult(); as result) {
        <p class="text-sm" role="status" [class.text-ok]="result.reachable" [class.text-destructive]="!result.reachable">
          {{ result.message }}
        </p>
      }
    </div>
  `,
})
export class ProxyExtras {
  private readonly proxyService = inject(ProxyService);

  /** True while the page holds unsaved edits, when a test would not reflect what is on screen. */
  readonly unsaved = input(false);

  readonly password = signal('');
  readonly busy = signal(false);
  readonly testResult = signal<ProxyTestResult | null>(null);

  /** Statuses returned by a password change, fed into the same stream as the poll. */
  private readonly changed = new Subject<ProxyStatus>();
  readonly status = toSignal<ProxyStatus | null>(
    merge(pollEvery(POLL_MS, () => this.proxyService.status()), this.changed),
    { initialValue: null },
  );

  readonly statusLine = computed(() => {
    const status = this.status();
    if (!status) {
      return 'Checking.';
    }
    const others = 'DHT, uTP, local discovery and incoming connections';
    if (status.restartRequired) {
      return status.blockingNow
        ? `Restart the app for the block setting to take effect. Until then, ${others} stay switched off.`
        : `Restart the app for the block setting to take effect. Until then, ${others} are still running and using your real address.`;
    }
    if (status.active && status.blockingNow) {
      return `The proxy is in use. ${others} are off.`;
    }
    if (status.active) {
      return `The proxy is in use. ${others} are not blocked and use your real address.`;
    }
    return 'No proxy is in use.';
  });

  setPassword(): void {
    this.run(this.proxyService.setPassword(this.password()), 'Proxy password saved', 'Could not save the proxy password');
  }

  clearPassword(): void {
    this.run(this.proxyService.clearPassword(), 'Proxy password removed', 'Could not remove the proxy password');
  }

  private run(request: ReturnType<ProxyService['setPassword']>, done: string, failed: string): void {
    this.busy.set(true);
    request.subscribe({
      next: (status) => {
        this.busy.set(false);
        this.password.set('');
        this.changed.next(status);
        toast.success(done);
      },
      error: (error: unknown) => {
        this.busy.set(false);
        toast.error(failed, { description: apiErrorMessage(error, 'Please try again.') });
      },
    });
  }

  test(): void {
    this.busy.set(true);
    this.testResult.set(null);
    this.proxyService.test().subscribe({
      next: (result) => {
        this.busy.set(false);
        this.testResult.set(result);
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.testResult.set({
          reachable: false,
          udpSupported: false,
          message: apiErrorMessage(error, 'The test could not be run.'),
        });
      },
    });
  }
}
