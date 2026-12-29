import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';

import { PieceState, PiecesResponse } from '../models/torrent.model';
import { TorrentService } from '../services/torrent.service';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { pollWhileInput } from '../shared/poll-while-input';

const POLL_MS = 3000;
const MAX_CELLS = 240;
const EMPTY: PiecesResponse = { pieces: [], pieceLength: 0 };

interface Cell {
  /** CSS colour: how much of this stretch of the torrent you have. */
  fill: string;
  arriving: boolean;
}

/**
 * Groups the pieces into at most `maxCells` equal stretches. Each cell is the share of its
 * pieces that are complete, and whether any is arriving now. A torrent can have tens of
 * thousands of pieces; this keeps the drawing a fixed size whatever the torrent.
 */
export function pieceCells(pieces: readonly PieceState[], maxCells: number): { have: number; arriving: boolean }[] {
  const cellCount = Math.min(pieces.length, maxCells);
  const cells: { have: number; arriving: boolean }[] = [];
  for (let cell = 0; cell < cellCount; cell++) {
    const start = Math.floor((cell * pieces.length) / cellCount);
    const end = Math.floor(((cell + 1) * pieces.length) / cellCount);
    let complete = 0;
    let arriving = false;
    for (let i = start; i < end; i++) {
      if (pieces[i] === 'COMPLETE') {
        complete++;
      } else if (pieces[i] === 'IN_PROGRESS') {
        arriving = true;
      }
    }
    cells.push({ have: complete / (end - start), arriving });
  }
  return cells;
}

/**
 * Which parts of the torrent you have, start to end, as a strip of cells. Shown only while the
 * torrent is incomplete, so a finished torrent's page doesn't poll for a map that is all one
 * colour. The strip is one image to a screen reader, named by the caption beside it
 * (design_docs/0031).
 */
@Component({
  selector: 'app-piece-map',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (cells().length > 0) {
      <div class="flex flex-col gap-2">
        <!-- A grid, not a wrapping flex row: every cell is the same width on every row. With
             flex, the cells left over on the last row grew to fill it and read as a second,
             coarser bar. -->
        <div
          class="grid grid-cols-[repeat(auto-fill,minmax(0.25rem,1fr))] gap-px"
          role="img"
          [attr.aria-label]="summary()"
        >
          @for (cell of cells(); track $index) {
            <span
              class="h-3 rounded-[1px]"
              [class.outline]="cell.arriving"
              [class.outline-1]="cell.arriving"
              [class.outline-download]="cell.arriving"
              [style.background]="cell.fill"
            ></span>
          }
        </div>
        <p class="text-muted-foreground flex flex-wrap gap-x-4 gap-y-1 text-xs">
          <span class="font-mono tabular-nums">{{ summary() }}</span>
          <span class="flex items-center gap-1.5">
            <span class="bg-download size-2.5 rounded-[1px]" aria-hidden="true"></span>You have it
          </span>
          <span class="flex items-center gap-1.5">
            <span class="bg-track outline-download size-2.5 rounded-[1px] outline outline-1" aria-hidden="true"></span>
            Arriving now
          </span>
          <span class="flex items-center gap-1.5">
            <span class="bg-track size-2.5 rounded-[1px]" aria-hidden="true"></span>Still needed
          </span>
        </p>
      </div>
    }
  `,
})
export class PieceMap {
  private readonly torrentService = inject(TorrentService);

  readonly infoHash = input.required<string>();

  private readonly response = toSignal(
    pollWhileInput(this.infoHash, POLL_MS, (hash) => this.torrentService.pieces(hash)),
    { initialValue: EMPTY },
  );

  readonly cells = computed<Cell[]>(() =>
    pieceCells(this.response().pieces, MAX_CELLS).map((cell) => ({
      fill: `color-mix(in srgb, var(--download) ${Math.round(cell.have * 100)}%, var(--track))`,
      arriving: cell.arriving,
    })),
  );

  readonly summary = computed(() => {
    const { pieces, pieceLength } = this.response();
    const complete = pieces.filter((piece) => piece === 'COMPLETE').length;
    return `${complete} of ${pieces.length} pieces, ${new FormatBytesPipe().transform(pieceLength)} each`;
  });
}
