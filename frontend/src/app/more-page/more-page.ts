import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';

import { SessionService } from '../services/session.service';

/**
 * The phone bottom bar's last item: the places that don't fit in the bar itself, and logging
 * out. On a wide screen these are all in the header, so nothing links here. See
 * design_docs/0108.
 */
@Component({
  selector: 'app-more-page',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-6">
      <h1 class="font-display text-3xl font-bold">More</h1>
      <nav aria-label="More" class="bg-card flex flex-col rounded-xl border">
        <a routerLink="/activity" class="flex min-h-13 items-center px-4 font-semibold">Activity</a>
        <a routerLink="/settings" class="flex min-h-13 items-center border-t px-4 font-semibold">
          Settings
        </a>
        @if (session.canLogOut()) {
          <button
            type="button"
            class="flex min-h-13 items-center border-t px-4 text-left font-semibold"
            (click)="session.logOut()"
          >
            Log out
          </button>
        }
      </nav>
    </div>
  `,
})
export class MorePage {
  readonly session = inject(SessionService);
}
