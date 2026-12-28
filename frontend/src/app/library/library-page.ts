import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { HlmAlertDialogImports } from '@spartan-ng/helm/alert-dialog';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';

import { Torrent, isPendingMagnet } from '../models/torrent.model';
import { LabelService } from '../services/label.service';
import { TorrentCommands } from '../services/torrent-commands';
import { TorrentEventsService } from '../services/torrent-events.service';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { progressPercent } from '../shared/progress-percent';
import { isComplete, torrentFigures, torrentSentence } from '../shared/torrent-sentence';
import {
  SORT_ORDERS,
  STATE_FILTERS,
  SortOrder,
  matchesLabels,
  matchesSearch,
  matchesState,
  sortTorrents,
} from './library-filter';
import { LibraryView } from './library-view';

/** One row as the template needs it: the torrent plus everything worked out from it once per
 * change, so the template itself calls no functions. */
interface Row {
  torrent: Torrent;
  selected: boolean;
  sentence: string;
  attention: boolean;
  figures: string;
  /** Width of the progress bar, or null when there is nothing to show progress of (complete, or
   * a magnet whose details haven't arrived). */
  barWidth: string | null;
}

/**
 * Every torrent, one status sentence each (design_docs/0108). The list comes from
 * TorrentEventsService, which the server keeps current over the WebSocket; searching, filtering
 * and sorting happen here in the browser over that list.
 *
 * <p>Rows use `content-visibility: auto`, so the browser skips layout and paint for rows that
 * are off screen. That keeps a long list cheap without a virtual scroller, which would need
 * every row to be the same height - and these aren't (names wrap, only some rows have a bar).
 */
@Component({
  selector: 'app-library-page',
  imports: [HlmAlertDialogImports, HlmButton, HlmInput, RouterLink],
  templateUrl: './library-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LibraryPage {
  private readonly events = inject(TorrentEventsService);
  private readonly labelService = inject(LabelService);
  private readonly commands = inject(TorrentCommands);
  readonly view = inject(LibraryView);

  readonly sortOrders = SORT_ORDERS;
  readonly labels = this.labelService.labels;

  private readonly torrents = this.events.torrents;

  readonly total = computed(() => this.torrents().length);

  readonly totalSize = computed(() =>
    new FormatBytesPipe().transform(this.torrents().reduce((sum, t) => sum + t.totalLength, 0)),
  );

  /** Counts are over the whole library, not the current search, so a group's number says how
   * many torrents are in that state, whatever else is typed. */
  readonly stateFilters = computed(() => {
    const torrents = this.torrents();
    return STATE_FILTERS.map((filter) => ({
      ...filter,
      count: torrents.filter((torrent) => matchesState(torrent, filter.id)).length,
    }));
  });

  readonly rows = computed<Row[]>(() => {
    const search = this.view.search();
    const state = this.view.state();
    const labelIds = this.view.labelIds();
    const labelNames = this.labelService.namesById();

    const matching = this.torrents().filter(
      (torrent) =>
        matchesState(torrent, state) &&
        matchesLabels(torrent, labelIds) &&
        matchesSearch(torrent, search, labelNames),
    );

    const selected = this.selectedHashes();
    return sortTorrents(matching, this.view.sort()).map((torrent) => {
      const sentence = torrentSentence(torrent);
      const pending = isPendingMagnet(torrent.state);
      return {
        torrent,
        selected: selected.has(torrent.infoHash),
        sentence: sentence.text,
        attention: sentence.tone === 'attention',
        figures: torrentFigures(torrent),
        barWidth: pending || isComplete(torrent) ? null : `${progressPercent(torrent.progress)}%`,
      };
    });
  });

  /** Info hashes ticked by the user. May hold torrents since removed or filtered out of view;
   * `selection` below is what actions use, and it only ever contains rows on screen. */
  private readonly selectedHashes = signal<ReadonlySet<string>>(new Set());

  /** The ticked torrents that are currently shown. An action never touches a torrent the
   * user can't see: narrowing the filter narrows what a bulk action applies to. */
  readonly selection = computed(() =>
    this.rows()
      .filter((row) => row.selected)
      .map((row) => row.torrent),
  );

  readonly allShownSelected = computed(
    () => this.rows().length > 0 && this.selection().length === this.rows().length,
  );

  readonly busy = signal(false);

  readonly labelling = signal(false);

  /** Every label with how much of the selection carries it: all, some or none. */
  readonly selectionLabels = computed(() => {
    const selection = this.selection();
    return this.labels().map((label) => {
      const carrying = selection.filter((torrent) => torrent.labelIds.includes(label.id)).length;
      return {
        ...label,
        // aria-pressed takes "mixed" for a toggle that is on for only part of what it controls.
        pressed: carrying === 0 ? 'false' : carrying === selection.length ? 'true' : 'mixed',
      };
    });
  });

  /** On for all already: take it off all. Otherwise put it on all. */
  toggleLabelOnSelected(labelId: string, pressed: string): void {
    this.busy.set(true);
    this.commands.setLabelOnMany(this.selection(), labelId, pressed !== 'true', () => this.busy.set(false));
  }

  toggleSelected(infoHash: string): void {
    this.selectedHashes.update((hashes) => {
      const next = new Set(hashes);
      if (!next.delete(infoHash)) {
        next.add(infoHash);
      }
      return next;
    });
  }

  toggleAllShown(): void {
    this.selectedHashes.set(
      this.allShownSelected() ? new Set() : new Set(this.rows().map((row) => row.torrent.infoHash)),
    );
  }

  clearSelection(): void {
    this.selectedHashes.set(new Set());
  }

  pauseSelected(): void {
    this.busy.set(true);
    this.commands.pauseMany(this.selection(), () => this.busy.set(false));
  }

  resumeSelected(): void {
    this.busy.set(true);
    this.commands.resumeMany(this.selection(), () => this.busy.set(false));
  }

  removeSelected(deleteFiles: boolean): void {
    this.busy.set(true);
    this.commands.removeMany(this.selection(), deleteFiles, () => {
      this.busy.set(false);
      this.clearSelection();
    });
  }

  setSort(value: string): void {
    this.view.sort.set(value as SortOrder);
  }
}
