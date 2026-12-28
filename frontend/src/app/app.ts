import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { HlmToaster } from '@spartan-ng/helm/sonner';

import { AuthService } from './services/auth.service';
import { ThemeService } from './services/theme.service';
import { TorrentEventsService } from './services/torrent-events.service';

/**
 * The root component: starts the app-wide services and hosts the router outlet and the one
 * toaster every page's messages appear in. The header and bottom bar are the Shell's
 * (design_docs/0108).
 */
@Component({
  selector: 'app-root',
  imports: [HlmToaster, RouterOutlet],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <router-outlet />
    <hlm-toaster [theme]="theme.resolved()" position="bottom-center" />
  `,
})
export class App {
  private readonly torrentEventsService = inject(TorrentEventsService);
  // Injecting ThemeService is also what starts it: it applies the theme from its constructor.
  readonly theme = inject(ThemeService);

  constructor() {
    const authService = inject(AuthService);
    // Connect immediately unless auth is enabled and there's no token yet to connect with - in
    // that case LoginPage connects once login succeeds instead. Fails open (connects anyway) on
    // a status-check error, matching authGuard's own reasoning: the real boundary is server-side
    // regardless.
    authService.status().subscribe({
      next: (status) => {
        if (!status.authEnabled || authService.token()) {
          this.torrentEventsService.connect();
        }
      },
      error: () => this.torrentEventsService.connect(),
    });
  }
}
