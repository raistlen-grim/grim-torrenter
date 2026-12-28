import { Injectable, computed, inject } from '@angular/core';
import { Router } from '@angular/router';

import { AuthService } from './auth.service';
import { TorrentEventsService } from './torrent-events.service';

/**
 * Ending the session, for whichever part of the UI offers "Log out" (the header on a wide
 * screen, the More page on a phone). See design_docs/0095.
 */
@Injectable({ providedIn: 'root' })
export class SessionService {
  private readonly auth = inject(AuthService);
  private readonly events = inject(TorrentEventsService);
  private readonly router = inject(Router);

  /** Only while auth is on and this browser holds a token - with auth off there's no session to
   * end. authGuard refreshes authEnabled on every guarded navigation. */
  readonly canLogOut = computed(
    () => this.auth.authEnabled() === true && this.auth.token() !== null,
  );

  /** Ends the session server-side (which also closes its WebSocket there), stops this tab's
   * socket so it doesn't keep reconnecting with no token, and goes to the login page. Done on
   * failure too - AuthService.logout() clears the token either way. */
  logOut(): void {
    this.auth.logout().subscribe({
      complete: () => this.leave(),
      error: () => this.leave(),
    });
  }

  private leave(): void {
    this.events.disconnect();
    this.router.navigateByUrl('/login');
  }
}
