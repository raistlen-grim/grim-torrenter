import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { toast } from '@spartan-ng/brain/sonner';
import { merge, Subject } from 'rxjs';
import { toSignal } from '@angular/core/rxjs-interop';

import { FilePriority, TorrentFile } from '../models/torrent.model';
import { TorrentService } from '../services/torrent.service';
import { apiErrorMessage } from '../shared/api-error';
import { FormatBytesPipe } from '../shared/format-bytes.pipe';
import { pollWhileInput } from '../shared/poll-while-input';
import { progressPercent } from '../shared/progress-percent';

const POLL_MS = 5000;
const SHOWN_AT_FIRST = 8;

const PRIORITIES: readonly { value: FilePriority; label: string }[] = [
  { value: 'HIGH', label: 'High' },
  { value: 'MEDIUM', label: 'Normal' },
  { value: 'LOW', label: 'Low' },
  { value: 'SKIP', label: 'Skip' },
];

interface FileRow {
  /** Position in the server's list, which is what a priority change is addressed by. */
  index: number;
  path: string;
  meta: string;
  priority: FilePriority;
}

const bytes = new FormatBytesPipe();

function row(file: TorrentFile, index: number): FileRow {
  const size = bytes.transform(file.length);
  const done = file.length > 0 ? file.bytesDownloaded / file.length : 1;
  return {
    index,
    path: file.pathSegments.join('/'),
    meta: done >= 1 ? `${size} · complete` : `${size} · ${progressPercent(done)}%`,
    priority: file.priority,
  };
}

/**
 * The torrent's files with how far along each is and a priority that can be changed in place.
 * Polled only while the page is open (design_docs/0031). A priority change sends the whole
 * list, one entry per file in the server's order, and the response is the updated list
 * (design_docs/0075) - applied at once so the choice doesn't flick back until the next poll.
 * Shows the first few until asked for the rest; a torrent can hold thousands of files.
 */
@Component({
  selector: 'app-files-section',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="bg-card rounded-xl border" aria-labelledby="filesHeading">
      <div class="flex flex-wrap items-baseline justify-between gap-x-4 px-4 pt-4 pb-2">
        <h2 id="filesHeading" class="font-display text-lg font-bold">Files</h2>
        <span class="text-muted-foreground text-sm">{{ summary() }}</span>
      </div>
      <ul class="divide-border-soft divide-y">
        @for (file of rows(); track file.index) {
          <li class="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3">
            <span class="flex min-w-0 flex-[1_1_16rem] flex-col gap-0.5">
              <span class="font-semibold wrap-anywhere" [id]="'file' + file.index">{{ file.path }}</span>
              <span class="text-muted-foreground font-mono text-xs tabular-nums">{{ file.meta }}</span>
            </span>
            <select
              class="border-input bg-card focus-visible:border-ring focus-visible:ring-ring/50 h-11 rounded-md border px-3 text-sm outline-none focus-visible:ring-3 disabled:opacity-60"
              [attr.aria-label]="'Priority'"
              [attr.aria-describedby]="'file' + file.index"
              [disabled]="saving()"
              (change)="setPriority(file.index, $any($event.target))"
            >
              @for (option of priorities; track option.value) {
                <option [value]="option.value" [selected]="option.value === file.priority">
                  {{ option.label }}
                </option>
              }
            </select>
          </li>
        }
      </ul>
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
export class FilesSection {
  private readonly torrentService = inject(TorrentService);

  readonly infoHash = input.required<string>();
  readonly priorities = PRIORITIES;
  readonly shownAtFirst = SHOWN_AT_FIRST;
  readonly showAll = signal(false);
  readonly saving = signal(false);

  /** The list a priority change returned, fed into the same stream as the poll. */
  private readonly saved = new Subject<TorrentFile[]>();

  private readonly files = toSignal(
    merge(
      pollWhileInput(this.infoHash, POLL_MS, (hash) => this.torrentService.files(hash)),
      this.saved,
    ),
    { initialValue: [] as TorrentFile[] },
  );

  readonly total = computed(() => this.files().length);

  readonly rows = computed(() => {
    const all = this.files().map(row);
    return this.showAll() ? all : all.slice(0, SHOWN_AT_FIRST);
  });

  readonly summary = computed(() => {
    const files = this.files();
    if (files.length === 0) {
      return '';
    }
    const skipped = files.filter((file) => file.priority === 'SKIP').length;
    const count = files.length === 1 ? '1 file' : `${files.length} files`;
    return skipped > 0 ? `${count}, ${skipped} skipped` : count;
  });

  /** Takes the select itself so a refused change can put it back: the bound priority never
   * changed, so Angular has nothing to re-apply. */
  setPriority(index: number, select: HTMLSelectElement): void {
    const previous = this.files()[index].priority;
    const priority = select.value as FilePriority;
    const priorities = this.files().map((file, i) => (i === index ? priority : file.priority));
    this.saving.set(true);
    this.torrentService.setFilePriorities(this.infoHash(), priorities).subscribe({
      next: (files) => {
        this.saved.next(files);
        this.saving.set(false);
      },
      error: (error: unknown) => {
        this.saving.set(false);
        select.value = previous;
        toast.error('Could not change the priority', {
          description: apiErrorMessage(error, 'Please try again.'),
        });
      },
    });
  }
}
