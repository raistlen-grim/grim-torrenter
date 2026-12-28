import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';

import { Peer } from '../models/torrent.model';
import { TorrentService } from '../services/torrent.service';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { FormatRatePipe } from '../shared/format-rate.pipe';
import { activityLabel, comparePeersByActivity } from '../shared/peer-activity';
import { pollWhileInput } from '../shared/poll-while-input';

const POLL_MS = 3000;
const SHOWN_AT_FIRST = 10;

const SOURCE_NAMES: Record<Peer['source'], string> = {
  TRACKER: 'Tracker',
  DHT: 'DHT',
  PEX: 'Peer exchange',
  LSD: 'Local network',
  UNKNOWN: 'Unknown',
};

interface PeerRow {
  key: string;
  activity: string;
  active: boolean;
  download: number;
  upload: number;
  has: string;
  wanted: string;
  downloaded: number;
  uploaded: number;
  via: string;
  transport: string;
}

function percent(fraction: number): string {
  return `${Math.round(fraction * 100)}%`;
}

function row(peer: Peer): PeerRow {
  return {
    key: `${peer.address}:${peer.port}`,
    activity: activityLabel(peer.activity),
    active: peer.activity === 'ACTIVE',
    download: peer.downloadRateBytesPerSec,
    upload: peer.uploadRateBytesPerSec,
    has: percent(peer.percentAvailable),
    wanted: percent(peer.relevance),
    downloaded: peer.downloadedBytes,
    uploaded: peer.uploadedBytes,
    // An incoming peer found us, so there is no "how we found it".
    via: peer.incoming ? 'Incoming' : SOURCE_NAMES[peer.source],
    transport: peer.transportType === 'UTP' ? 'uTP' : 'TCP',
  };
}

/**
 * The peers this torrent is connected to, most useful first: the server classes each as active,
 * waiting or idle (design_docs/0076) and the order follows that, then bytes moved, so rows don't
 * reshuffle on every poll. Polled only while the page is open. Shows a handful until asked for
 * the rest, so a torrent with hundreds of peers doesn't draw hundreds of rows by default.
 */
@Component({
  selector: 'app-peers-section',
  imports: [FormatBytesPipe, FormatRatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="bg-card rounded-xl border" aria-labelledby="peersHeading">
      <div class="flex flex-wrap items-baseline justify-between gap-x-4 px-4 pt-4 pb-2">
        <h2 id="peersHeading" class="font-display text-lg font-bold">Peers</h2>
        <span class="text-muted-foreground text-sm">{{ summary() }}</span>
      </div>
      @if (rows().length > 0) {
        <!-- Dense, one line a peer (design_docs/0108). Scrolls sideways inside the card on a
             narrow screen; focusable so a keyboard can scroll it. -->
        <div
          class="focus-visible:ring-ring/50 overflow-x-auto outline-none focus-visible:ring-3"
          tabindex="0"
          role="region"
          aria-labelledby="peersHeading"
        >
          <table class="w-full text-left text-sm whitespace-nowrap">
            <thead class="text-muted-foreground text-xs">
              <tr>
                <th scope="col" class="px-4 py-2 font-medium">Address</th>
                <th scope="col" class="px-3 py-2 font-medium">Status</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Down</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Up</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Has</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Of what you need</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Downloaded</th>
                <th scope="col" class="px-3 py-2 text-right font-medium">Uploaded</th>
                <th scope="col" class="px-3 py-2 font-medium">Found through</th>
                <th scope="col" class="py-2 pr-4 pl-3 font-medium">Transport</th>
              </tr>
            </thead>
            <tbody class="font-mono text-xs tabular-nums">
              @for (peer of rows(); track peer.key) {
                <tr class="border-border-soft border-t">
                  <th scope="row" class="px-4 py-2 font-medium">{{ peer.key }}</th>
                  <td
                    class="px-3 py-2 font-sans text-sm"
                    [class.text-ok]="peer.active"
                    [class.text-muted-foreground]="!peer.active"
                  >
                    {{ peer.activity }}
                  </td>
                  <td class="px-3 py-2 text-right">{{ peer.download | formatRate }}</td>
                  <td class="px-3 py-2 text-right">{{ peer.upload | formatRate }}</td>
                  <td class="px-3 py-2 text-right">{{ peer.has }}</td>
                  <td class="px-3 py-2 text-right">{{ peer.wanted }}</td>
                  <td class="px-3 py-2 text-right">{{ peer.downloaded | formatBytes }}</td>
                  <td class="px-3 py-2 text-right">{{ peer.uploaded | formatBytes }}</td>
                  <td class="px-3 py-2 font-sans text-sm">{{ peer.via }}</td>
                  <td class="py-2 pr-4 pl-3 font-sans text-sm">{{ peer.transport }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
      @if (total() > shownAtFirst) {
        <div class="border-border-soft border-t px-2 py-1">
          <button
            type="button"
            class="text-primary focus-visible:ring-ring/50 min-h-11 rounded-md px-2 text-sm font-medium outline-none hover:underline focus-visible:ring-3"
            [attr.aria-expanded]="showAll()"
            (click)="showAll.set(!showAll())"
          >
            {{ showAll() ? 'Show fewer' : 'Show all ' + total() }}
          </button>
        </div>
      }
    </section>
  `,
})
export class PeersSection {
  private readonly torrentService = inject(TorrentService);

  readonly infoHash = input.required<string>();
  readonly shownAtFirst = SHOWN_AT_FIRST;
  readonly showAll = signal(false);

  private readonly peers = toSignal(
    pollWhileInput(this.infoHash, POLL_MS, (hash) => this.torrentService.peers(hash)),
    { initialValue: [] as Peer[] },
  );

  readonly total = computed(() => this.peers().length);

  readonly rows = computed(() => {
    const sorted = [...this.peers()].sort(comparePeersByActivity);
    return (this.showAll() ? sorted : sorted.slice(0, SHOWN_AT_FIRST)).map(row);
  });

  readonly summary = computed(() => {
    const total = this.total();
    if (total === 0) {
      return 'None connected';
    }
    return total > SHOWN_AT_FIRST && !this.showAll()
      ? `${total} connected, showing the ${SHOWN_AT_FIRST} most useful`
      : `${total} connected`;
  });
}
