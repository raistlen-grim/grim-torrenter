import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { HlmLabel } from '@spartan-ng/helm/label';

import { AuthService } from '../services/auth.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { apiErrorMessage } from '../shared/api-error';
import { Mark } from '../shared/mark/mark';

/**
 * The one screen reachable with no token at all (design_docs/0061). A single shared password, no
 * username field - this app has exactly one torrent list per deployment, not one per account.
 * On success, starts TorrentEventsService itself (App's constructor deliberately skips that
 * when auth is required and no token exists yet) before navigating into the app.
 */
@Component({
  selector: 'app-login-page',
  imports: [HlmButton, HlmInput, HlmLabel, Mark, ReactiveFormsModule],
  templateUrl: './login-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginPage {
  private readonly authService = inject(AuthService);
  private readonly torrentEventsService = inject(TorrentEventsService);
  private readonly router = inject(Router);

  readonly form = new FormGroup({
    password: new FormControl('', { nonNullable: true, validators: [Validators.required] }),
  });
  readonly submitting = signal(false);
  readonly errorMessage = signal<string | null>(null);

  submit(): void {
    if (this.form.invalid || this.submitting()) {
      return;
    }
    this.submitting.set(true);
    this.errorMessage.set(null);
    this.authService.login(this.form.controls.password.value).subscribe({
      next: () => {
        this.torrentEventsService.connect();
        this.router.navigateByUrl('/');
      },
      error: (error: unknown) => {
        this.submitting.set(false);
        // Only a 401 means the password was wrong - anything else (a 429, a network error, a
        // 500) says what actually happened. See design_docs/0096.
        const status = error instanceof HttpErrorResponse ? error.status : undefined;
        if (status === 401) {
          this.errorMessage.set('Incorrect password.');
        } else if (status === 429) {
          this.errorMessage.set('Too many attempts. Wait a moment and try again.');
        } else {
          this.errorMessage.set(apiErrorMessage(error, 'Could not log in. Please try again.'));
        }
      },
    });
  }
}
