import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { HlmAlertDialogImports } from '@spartan-ng/helm/alert-dialog';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmDropdownMenuImports } from '@spartan-ng/helm/dropdown-menu';

import { isPausedState, isPendingMagnet } from '../models/torrent.model';
import { TorrentActionsService } from '../services/torrent-actions.service';
import { TorrentCommands } from '../services/torrent-commands';
import { TorrentEventsService } from '../services/torrent-events.service';
import { filesLocationLabel } from '../shared/files-location';
import { FormatRatePipe } from '../shared/format-rate.pipe';
import { progressPercent } from '../shared/progress-percent';
import { MISSING_FILES_ADVICE, isComplete, torrentSentence } from '../shared/torrent-sentence';
import { FilesSection } from './files-section';
import { LabelsEditor } from './labels-editor';
import { LimitsSection } from './limits-section';
import { PeersSection } from './peers-section';
import { PieceMap } from './piece-map';
import { SourcesSection } from './sources-section';
import { SpeedSection } from './speed-section';
import { torrentFacts } from './torrent-facts';

/**
 * One torrent on a page of its own (design_docs/0108, principle 5): what state it is in, in a
 * sentence; what can be done about it; then the figures, where its peers come from, its files
 * and its peers.
 *
 * <p>The torrent itself comes from the list TorrentEventsService already keeps current, so the
 * heading, sentence and figures update live with no request of their own. Trackers, files and
 * peers are fetched by their sections, only while this page is open.
 *
 * <p>Which actions are offered follows the server's state and the shared in-flight record
 * (TorrentActionsService), the same rules the old menu used: nothing while another action is
 * in flight; no pause, resume, recheck or remove while checking files; recheck needs a session,
 * so not a magnet still waiting for its details; asking for peers needs a running torrent, or
 * the server refuses it (design_docs/0082). A torrent whose files are missing is offered
 * "Remove from the library" and "Check the files again" in place of Pause/Resume.
 */
@Component({
  selector: 'app-torrent-page',
  imports: [
    FilesSection,
    FormatRatePipe,
    HlmAlertDialogImports,
    HlmButton,
    HlmDropdownMenuImports,
    LabelsEditor,
    LimitsSection,
    PeersSection,
    PieceMap,
    RouterLink,
    SourcesSection,
    SpeedSection,
  ],
  templateUrl: './torrent-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TorrentPage {
  private readonly events = inject(TorrentEventsService);
  private readonly actions = inject(TorrentActionsService);
  private readonly router = inject(Router);
  readonly commands = inject(TorrentCommands);

  /** The route's :infoHash, bound by withComponentInputBinding. */
  readonly infoHash = input.required<string>();

  readonly torrent = computed(
    () => this.events.torrents().find((torrent) => torrent.infoHash === this.infoHash()) ?? null,
  );

  readonly sentence = computed(() => {
    const torrent = this.torrent();
    return torrent ? torrentSentence(torrent) : null;
  });

  readonly facts = computed(() => {
    const torrent = this.torrent();
    return torrent && !isPendingMagnet(torrent.state) ? torrentFacts(torrent) : [];
  });

  /** Everything the template needs to decide what to offer, worked out in one place. */
  readonly offer = computed(() => {
    const torrent = this.torrent();
    if (!torrent) {
      return null;
    }
    const busy = this.actions.pendingFor(torrent.infoHash) !== null;
    const checking = torrent.state === 'VERIFYING';
    const pending = isPendingMagnet(torrent.state);
    const running = torrent.state === 'DOWNLOADING' || torrent.state === 'SEEDING';
    return {
      paused: isPausedState(torrent.state),
      // Pause and Resume only record an intent while files are missing; the two things that
      // do something take their place (design_docs/0088, and 0110's 2026-12-31 addendum).
      missingFiles: torrent.missingFiles,
      changeBlocked: busy || checking,
      canLookForPeers: running && !busy,
      canRecheck: !busy && !checking && !pending,
      hasDetails: !pending,
      showBar: !pending && !isComplete(torrent),
      barWidth: `${progressPercent(torrent.progress)}%`,
    };
  });

  readonly missingFilesAdvice = MISSING_FILES_ADVICE;
  readonly filesLocationLabel = filesLocationLabel;

  togglePause(): void {
    const torrent = this.torrent();
    if (!torrent) {
      return;
    }
    if (isPausedState(torrent.state)) {
      this.commands.resume(torrent);
    } else {
      this.commands.pause(torrent);
    }
  }

  remove(deleteFiles: boolean): void {
    const torrent = this.torrent();
    if (torrent) {
      this.commands.remove(torrent, deleteFiles, () => this.router.navigateByUrl('/library'));
    }
  }
}
