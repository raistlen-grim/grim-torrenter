import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { HlmButton } from '@spartan-ng/helm/button';

import { TorrentCommands } from '../services/torrent-commands';
import { TorrentEventsService } from '../services/torrent-events.service';
import { pluralTorrentCount } from '../shared/plural-torrent-count';
import { attentionCard } from './attention-card';

/**
 * The home page: only what needs the user (design_docs/0108, 0110). The list is the server's,
 * pushed over the WebSocket on every tick, so this page asks for nothing and decides nothing;
 * it words each item and offers the action that fits. When the list is empty the page says so
 * and gets out of the way.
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

  /** Null until the server's first list arrives. */
  readonly cards = computed(() => {
    const items = this.events.attention();
    // Read here, not in a timer: the list is re-sent every couple of seconds, which is what
    // keeps "for 3 hours" current.
    const now = Date.now();
    return items === null ? null : items.map((item) => attentionCard(item, now));
  });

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

  lookForPeers(infoHash: string | null): void {
    const torrent = this.torrent(infoHash);
    if (torrent) {
      this.commands.reannounce(torrent);
    }
  }
}
