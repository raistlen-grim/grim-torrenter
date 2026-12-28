import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, output, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';
import { switchMap } from 'rxjs';

import { ApiKey, ApiKeyService, CreatedApiKey } from '../services/api-key.service';
import { AuthService } from '../services/auth.service';
import { apiErrorMessage } from '../shared/api-error';
import { copyToClipboard } from '../shared/clipboard';

const MIN_PASSWORD_LENGTH = 8;
const date = new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium' });

/**
 * The parts of Security that act at once, apart from the page's Save: setting or changing the
 * password (design_docs/0061) and managing API keys for apps that connect as a download client
 * (the qBittorrent-compatible API). Changing the password logs this browser straight back in
 * with the new one, since the change ends every existing session.
 */
@Component({
  selector: 'app-security-extras',
  imports: [HlmButton, HlmInput, ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <form class="flex flex-col gap-3 border-t px-4 py-4" [formGroup]="passwordForm" (ngSubmit)="savePassword()">
      <div class="flex flex-col gap-1">
        <h3 class="font-semibold">{{ passwordSet() ? 'Change the password' : 'Set a password' }}</h3>
        <p class="text-muted-foreground text-sm">
          @if (passwordSet()) {
            Changing it logs out every other browser. This one stays logged in, and API keys keep working.
          } @else {
            A password has to exist before "Require a password" can be saved.
          }
          Saved at once, separately from the Save button.
        </p>
      </div>
      @if (passwordSet()) {
        <div class="flex max-w-sm flex-col gap-1">
          <label for="currentPassword" class="text-sm font-medium">Current password</label>
          <input hlmInput id="currentPassword" type="password" class="h-11" autocomplete="current-password" formControlName="currentPassword" />
        </div>
      }
      <div class="flex max-w-sm flex-col gap-1">
        <label for="newPassword" class="text-sm font-medium">New password</label>
        <input hlmInput id="newPassword" type="password" class="h-11" autocomplete="new-password" aria-describedby="newPasswordHelp" formControlName="newPassword" />
        <p id="newPasswordHelp" class="text-muted-foreground text-sm">At least {{ minLength }} characters.</p>
      </div>
      <button hlmBtn variant="outline" type="submit" class="h-11 self-start px-4" [disabled]="savingPassword()">
        {{ passwordSet() ? 'Change password' : 'Set password' }}
      </button>
    </form>

    <div class="flex flex-col gap-3 border-t px-4 py-4">
      <div class="flex flex-col gap-1">
        <h3 class="font-semibold">API keys</h3>
        <p class="text-muted-foreground text-sm">
          For Sonarr, Radarr and Scryer, which connect as a qBittorrent download client. Give each app its own key
          and enter it in the app's API key field. Keys only matter while a password is required, and they do not
          open this web page.
        </p>
      </div>

      @if (created(); as key) {
        <div class="bg-attention-surface flex flex-col gap-2 rounded-lg border p-3" role="status">
          <p class="text-sm">The key for <strong>{{ key.name }}</strong>. Copy it now; it is not shown again.</p>
          <code class="font-mono text-sm wrap-anywhere">{{ key.key }}</code>
          <div class="flex flex-wrap gap-2">
            <button hlmBtn variant="outline" type="button" class="h-11 px-4" (click)="copy(key.key)">Copy</button>
            <button hlmBtn variant="ghost" type="button" class="h-11 px-4" (click)="created.set(null)">Done</button>
          </div>
        </div>
      }

      @if (keys().length > 0) {
        <ul class="divide-border-soft divide-y rounded-lg border">
          @for (key of keys(); track key.id) {
            <li class="flex flex-wrap items-center gap-x-4 gap-y-1 px-3 py-2">
              <span class="flex min-w-0 flex-[1_1_12rem] flex-col">
                <span class="font-semibold wrap-anywhere">{{ key.name }}</span>
                <span class="text-muted-foreground text-sm">Created {{ key.created }}</span>
              </span>
              <button
                hlmBtn
                variant="ghost"
                type="button"
                class="text-destructive h-11 px-3"
                [attr.aria-label]="'Revoke the key for ' + key.name"
                (click)="revoke(key.id, key.name)"
              >
                Revoke
              </button>
            </li>
          }
        </ul>
      } @else {
        <p class="text-muted-foreground text-sm">No keys yet.</p>
      }

      <form class="flex flex-wrap items-end gap-2" (submit)="$event.preventDefault(); create()">
        <div class="flex min-w-0 flex-[1_1_14rem] flex-col gap-1">
          <label for="keyName" class="text-sm font-medium">Name for a new key</label>
          <input hlmInput id="keyName" class="h-11" autocomplete="off" placeholder="Sonarr" [value]="newKeyName()" (input)="newKeyName.set($any($event.target).value)" />
        </div>
        <button hlmBtn variant="outline" type="submit" class="h-11 px-4" [disabled]="creating() || newKeyName().trim() === ''">
          Create key
        </button>
      </form>
    </div>
  `,
})
export class SecurityExtras {
  private readonly authService = inject(AuthService);
  private readonly apiKeyService = inject(ApiKeyService);

  /** Emits whether a password exists, so the page can refuse to save "Require a password"
   * without one. */
  readonly passwordSetChange = output<boolean>();

  readonly minLength = MIN_PASSWORD_LENGTH;
  readonly passwordSet = signal(false);
  readonly savingPassword = signal(false);
  readonly passwordForm = new FormGroup({
    currentPassword: new FormControl('', { nonNullable: true }),
    newPassword: new FormControl('', {
      nonNullable: true,
      validators: [Validators.required, Validators.minLength(MIN_PASSWORD_LENGTH)],
    }),
  });

  private readonly rawKeys = signal<ApiKey[]>([]);
  readonly keys = computed(() =>
    this.rawKeys().map((key) => ({ ...key, created: date.format(new Date(key.createdAt)) })),
  );
  readonly created = signal<CreatedApiKey | null>(null);
  readonly creating = signal(false);
  readonly newKeyName = signal('');

  constructor() {
    this.authService.status().subscribe((status) => this.setPasswordSet(status.passwordSet));
    this.apiKeyService.list().subscribe({
      next: (keys) => this.rawKeys.set(keys),
      error: (error: unknown) =>
        toast.error('Could not load the API keys', { description: apiErrorMessage(error, '') }),
    });
  }

  private setPasswordSet(set: boolean): void {
    this.passwordSet.set(set);
    this.passwordSetChange.emit(set);
  }

  savePassword(): void {
    if (this.savingPassword()) {
      return;
    }
    if (this.passwordForm.invalid) {
      toast.error(`The new password needs at least ${MIN_PASSWORD_LENGTH} characters`);
      return;
    }
    const { currentPassword, newPassword } = this.passwordForm.getRawValue();
    this.savingPassword.set(true);
    this.authService
      .setPassword(newPassword, currentPassword || undefined)
      .pipe(switchMap(() => this.authService.login(newPassword)))
      .subscribe({
        next: () => {
          this.savingPassword.set(false);
          this.setPasswordSet(true);
          this.passwordForm.reset();
          toast.success('Password saved');
        },
        error: (error: unknown) => {
          this.savingPassword.set(false);
          const wrong = error instanceof HttpErrorResponse && error.status === 403;
          toast.error(wrong ? 'The current password is not right' : 'Could not save the password', {
            description: wrong ? undefined : apiErrorMessage(error, 'Please try again.'),
          });
        },
      });
  }

  create(): void {
    const name = this.newKeyName().trim();
    if (name === '' || this.creating()) {
      return;
    }
    this.creating.set(true);
    this.apiKeyService.create(name).subscribe({
      next: (key) => {
        this.creating.set(false);
        this.created.set(key);
        this.newKeyName.set('');
        this.rawKeys.update((keys) => [...keys, key]);
      },
      error: (error: unknown) => {
        this.creating.set(false);
        toast.error('Could not create the key', { description: apiErrorMessage(error, 'Please try again.') });
      },
    });
  }

  revoke(id: string, name: string): void {
    this.apiKeyService.revoke(id).subscribe({
      next: () => {
        this.rawKeys.update((keys) => keys.filter((key) => key.id !== id));
        if (this.created()?.id === id) {
          this.created.set(null);
        }
        toast.success(`Revoked the key for ${name}`);
      },
      error: (error: unknown) =>
        toast.error('Could not revoke the key', { description: apiErrorMessage(error, 'Please try again.') }),
    });
  }

  copy(key: string): void {
    copyToClipboard(key).then(
      () => toast.success('Key copied'),
      () => toast.error('Could not copy the key. Select it and copy by hand.'),
    );
  }
}
