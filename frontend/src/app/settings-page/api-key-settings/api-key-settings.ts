import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';

import { ApiKey, ApiKeyService, CreatedApiKey } from '../../services/api-key.service';
import { apiErrorMessage } from '../../shared/api-error';
import { copyToClipboard } from '../../shared/clipboard';

/** Mirrors ApiKeys.MAX_NAME_LENGTH on the server. */
const MAX_NAME_LENGTH = 64;

/**
 * Settings → Security's API key list (design_docs/0107): create a named key, see it once, revoke
 * it. Saves immediately, like the password above it - keys aren't Settings fields, and the global
 * Save button has nothing to do with them. Errors show inline: the server's message is the reason
 * (a bad name, the 32-key cap).
 */
@Component({
  selector: 'app-api-key-settings',
  imports: [ButtonModule, DatePipe, InputTextModule, ReactiveFormsModule],
  templateUrl: './api-key-settings.html',
  styleUrl: './api-key-settings.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApiKeySettings {
  private readonly apiKeyService = inject(ApiKeyService);

  readonly maxNameLength = MAX_NAME_LENGTH;
  readonly keys = signal<ApiKey[]>([]);
  /** The key just created - shown until dismissed, and never again. */
  readonly created = signal<CreatedApiKey | null>(null);
  readonly copied = signal(false);
  readonly busy = signal(false);
  readonly error = signal<string | null>(null);

  readonly nameControl = new FormControl('', {
    nonNullable: true,
    validators: [Validators.required, Validators.maxLength(MAX_NAME_LENGTH), Validators.pattern(/\S/)],
  });

  constructor() {
    this.refresh();
  }

  create(): void {
    if (this.nameControl.invalid || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.apiKeyService.create(this.nameControl.value).subscribe({
      next: (created) => {
        this.busy.set(false);
        this.created.set(created);
        this.copied.set(false);
        this.nameControl.reset();
        this.refresh();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(apiErrorMessage(error, 'Could not create the key'));
      },
    });
  }

  revoke(key: ApiKey): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.apiKeyService.revoke(key.id).subscribe({
      next: () => {
        this.busy.set(false);
        if (this.created()?.id === key.id) {
          this.created.set(null);
        }
        this.refresh();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(apiErrorMessage(error, `Could not revoke ${key.name}`));
      },
    });
  }

  copyCreated(): void {
    const created = this.created();
    if (created) {
      copyToClipboard(created.key).then(
        () => this.copied.set(true),
        () => this.error.set('Could not copy - select the key and copy it by hand'),
      );
    }
  }

  dismissCreated(): void {
    this.created.set(null);
  }

  private refresh(): void {
    this.apiKeyService.list().subscribe({
      next: (keys) => this.keys.set(keys),
      error: (error: unknown) => this.error.set(apiErrorMessage(error, 'Could not load the API keys')),
    });
  }
}
