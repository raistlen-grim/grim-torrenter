import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { toast } from '@spartan-ng/brain/sonner';
import { HlmButton } from '@spartan-ng/helm/button';
import { Observable, switchMap } from 'rxjs';

import { Attention } from '../models/attention.model';
import { AttentionService } from '../services/attention.service';
import { TorrentCommands } from '../services/torrent-commands';
import { TorrentEventsService } from '../services/torrent-events.service';
import { TorrentService } from '../services/torrent.service';
import { apiErrorMessage } from '../shared/api-error';
import { pluralTorrentCount } from '../shared/plural-torrent-count';
import { attentionCard } from './attention-card';
import { FinishedCard, finishedCard } from './finished-card';

/** How many finished downloads are drawn before "N more finished". */
const FINISHED_SHOWN_AT_FIRST = 5;

/**
 * The home page: what needs the user, then what has finished (design_docs/0108, 0110, 0115).
 * The list is the server's, pushed over the WebSocket on every tick, so this page asks for
 * nothing and decides nothing; it words each item and offers the actions that fit. When there
 * is nothing it says so and gets out of the way.
 */
@Component({
  selector: 'app-inbox-page',
  imports: [HlmButton, RouterLink],
  templateUrl: './inbox-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InboxPage {
  private readonly events = inject(TorrentEventsService);
  private readonly commands = inject(TorrentCommands);
  private readonly attention = inject(AttentionService);
  private readonly torrentService = inject(TorrentService);

  /** The problems. Null until the server's first list arrives. */
  readonly cards = computed(() => {
    const items = this.events.attention();
    // Read here, not in a timer: the list is re-sent every couple of seconds, which is what
    // keeps "for 3 hours" current.
    const now = Date.now();
    return items === null
      ? null
      : items.filter((item) => item.level === 'PROBLEM').map((item) => attentionCard(item, now));
  });

  /** The notices: downloads that have finished, newest first as the server sent them. */
  readonly finished = computed(() => {
    const now = Date.now();
    return (this.events.attention() ?? [])
      .filter((item) => item.kind === 'FINISHED')
      .map((item) => finishedCard(item, now));
  });

  /** Many can finish at once (a watch folder, another app's grabs). The first few are drawn;
   * the rest are one press away. How it is drawn is this page's business, not the server's. */
  readonly showAllFinished = signal(false);
  readonly finishedShown = computed(() =>
    this.showAllFinished() ? this.finished() : this.finished().slice(0, FINISHED_SHOWN_AT_FIRST),
  );
  readonly finishedHidden = computed(() => this.finished().length - this.finishedShown().length);

  /** How long notices are kept and how many the server did not send. */
  readonly notices = this.events.attentionNotices;

  readonly summary = computed(() => {
    const torrents = this.events.torrents();
    const running = torrents.filter(
      (torrent) => torrent.state === 'DOWNLOADING' || torrent.state === 'SEEDING',
    ).length;
    return `${pluralTorrentCount(torrents.length)} in the library, ${running} running.`;
  });

  private torrent(infoHash: string | null) {
    return this.events.torrents().find((torrent) => torrent.infoHash === infoHash);
  }

  recheck(infoHash: string | null): void {
    const torrent = this.torrent(infoHash);
    if (torrent) {
      this.commands.recheck(torrent);
    }
  }

  /** For a torrent whose files are gone, usually because they were moved somewhere else once
   * it finished. The existing remove that keeps files, so anything still on disk is left
   * alone; the item goes with the torrent. */
  removeFromLibrary(infoHash: string | null): void {
    const torrent = this.torrent(infoHash);
    if (torrent) {
      this.commands.remove(torrent, false);
    }
  }

  lookForPeers(infoHash: string | null): void {
    const torrent = this.torrent(infoHash);
    if (torrent) {
      this.commands.reannounce(torrent);
    }
  }

  /** How many items are things that could not be added, for "Dismiss all N". */
  readonly failedAddCount = computed(
    () => (this.events.attention() ?? []).filter((item) => item.kind === 'ADD_FAILED').length,
  );

  dismissProblem(id: string): void {
    this.apply(this.attention.dismiss(id), 'Could not dismiss it');
  }

  dismissFailedAdds(): void {
    this.apply(this.attention.dismissFailedAdds(), 'Could not dismiss them');
  }

  dismiss(card: FinishedCard): void {
    this.apply(this.attention.dismiss(card.id), 'Could not dismiss it', card.heading);
  }

  dismissAll(): void {
    this.apply(this.attention.dismissNotices(), 'Could not dismiss them');
  }

  /** The existing pause. The item stays, now saying "Not seeding", until it is dismissed. */
  stopSeeding(card: FinishedCard): void {
    const torrent = this.torrent(card.infoHash);
    if (torrent) {
      this.commands.pause(torrent);
    }
  }

  /** Lifts both seeding limits for this torrent only (design_docs/0054: 0 is "no limit for
   * this torrent"), then dismisses the item - the user has said what they want it to do. */
  keepSeeding(card: FinishedCard): void {
    if (card.infoHash === null) {
      return;
    }
    this.apply(
      this.torrentService
        .updateSeedingLimits(card.infoHash, { ratioLimit: 0, timeLimitMinutes: 0 })
        .pipe(switchMap(() => this.attention.dismiss(card.id))),
      'Could not change the seeding limit',
      card.heading,
    );
  }

  /** The existing remove that keeps the files, as on the torrent's own page. The item goes
   * with the torrent. */
  remove(card: FinishedCard): void {
    const torrent = this.torrent(card.infoHash);
    if (torrent) {
      this.commands.remove(torrent, false);
    }
  }

  /** Each call answers with the list as it now is; showing that at once beats waiting for the
   * next push. */
  private apply(request: Observable<Attention>, failure: string, description?: string): void {
    request.subscribe({
      next: (attention) => this.events.applyAttention(attention),
      error: (error: unknown) =>
        toast.error(failure, { description: apiErrorMessage(error, description ?? '') }),
    });
  }
}
