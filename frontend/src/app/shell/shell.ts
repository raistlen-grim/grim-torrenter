import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { HlmButton } from '@spartan-ng/helm/button';
import { catchError, of } from 'rxjs';

import { MagnetFailureNotifier } from '../services/magnet-failure-notifier';
import { SessionService } from '../services/session.service';
import { SystemService } from '../services/system.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { FormatRatePipe } from '../shared/format-rate.pipe';
import { Mark } from '../shared/mark/mark';
import { PHONE_PLACES, WIDE_PLACES } from './places';

/** Where this build's source code lives. The licence (AGPL-3.0, section 13) requires anyone
 * running a modified version for others over a network to offer them that version's source -
 * someone doing so points this at their own repository. See LICENSE and the README. */
const SOURCE_URL = 'https://github.com/raistlen-grim/grim-torrenter';

/**
 * The frame around every signed-in page: a header on top, and on a phone a bottom bar in place
 * of the header's navigation. It is the parent route of every place, so the login page (a
 * sibling route) renders without it. See design_docs/0108.
 *
 * <p>The rates are the server's engine-wide figures (the "transfer" WebSocket message,
 * design_docs/0102) - 0 until the first message arrives.
 */
@Component({
  selector: 'app-shell',
  imports: [FormatRatePipe, HlmButton, Mark, RouterLink, RouterLinkActive, RouterOutlet],
  templateUrl: './shell.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Shell {
  private readonly events = inject(TorrentEventsService);
  readonly session = inject(SessionService);

  readonly sourceUrl = SOURCE_URL;

  /** Fetched once: it can't change while this page is loaded against the same backend. Empty
   * until it arrives, or if the request fails (design_docs/0084). */
  readonly version = toSignal(
    inject(SystemService)
      .version()
      .pipe(catchError(() => of(null))),
    { initialValue: null },
  );

  readonly widePlaces = WIDE_PLACES;
  readonly phonePlaces = PHONE_PLACES;

  /** The two counts beside "Inbox", the server's own and kept apart (design_docs/0115): what is
   * wrong, and what has finished. 0 until the first list arrives, so nothing flashes on load. */
  readonly problemCount = computed(() => this.events.attentionCounts()?.problems ?? 0);
  readonly noticeCount = computed(() => this.events.attentionCounts()?.notices ?? 0);

  readonly downloadRate = computed(() => this.events.transfer()?.downloadRateBytesPerSec ?? 0);
  readonly uploadRate = computed(() => this.events.transfer()?.uploadRateBytesPerSec ?? 0);

  constructor() {
    // Injecting it starts it: it reports magnet links that give up, on every signed-in page.
    inject(MagnetFailureNotifier);
  }
}
