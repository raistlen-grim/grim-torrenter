import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { HlmButton } from '@spartan-ng/helm/button';
import { toast } from '@spartan-ng/brain/sonner';
import { Observable, catchError, from, map, mergeMap, of, switchMap, toArray } from 'rxjs';

import { AddTorrentResponse } from '../models/torrent.model';
import { LabelService } from '../services/label.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { TorrentService } from '../services/torrent.service';
import { apiErrorMessage } from '../shared/api-error';
import { generateLocalId } from '../shared/local-id';
import { classifyMagnetLines } from './magnet-lines';

/** How many add requests are in flight at once. */
const MAX_CONCURRENT = 3;

interface StagedFile {
  id: string;
  file: File;
  /** Why the server refused it, once tried. */
  error: string | null;
}

/** One row of "Ready to add". */
interface Row {
  id: string;
  name: string;
  note: string;
  tone: 'normal' | 'skip' | 'failed';
  /** Set for files, which are left out by a button; magnet lines are edited in the box. */
  fileId: string | null;
}

type Outcome = 'added' | 'existed' | 'failed';

function plural(n: number, singular: string, pluralForm: string): string {
  return n === 1 ? `1 ${singular}` : `${n} ${pluralForm}`;
}

/**
 * Add torrents: choose or drop any number of .torrent files, paste any number of magnet links,
 * see what will be added, then add them together (design_docs/0108).
 *
 * <p>The list is a preview of the input, not of the torrents. Reading a .torrent file's size
 * and contents here would mean a second copy of the server's parser in the browser, so a file
 * shows its name only; the server's answer after adding is the real torrent
 * (design_docs/0029, 0070). A chosen label is put on each new torrent with a second request,
 * since the add endpoints don't take one.
 *
 * <p>Requests go out a few at a time. If everything is added the page returns to the Library;
 * anything refused stays listed with the server's reason so it can be fixed or left out.
 */
@Component({
  selector: 'app-add-page',
  imports: [HlmButton, RouterLink],
  templateUrl: './add-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AddPage {
  private readonly torrentService = inject(TorrentService);
  private readonly events = inject(TorrentEventsService);
  private readonly labelService = inject(LabelService);
  private readonly router = inject(Router);

  readonly labels = this.labelService.labels;
  readonly magnetText = signal('');
  readonly labelId = signal('');
  readonly dragging = signal(false);
  readonly adding = signal(false);
  private readonly files = signal<StagedFile[]>([]);
  /** Magnet links the server refused, by URI, with its reason. */
  private readonly magnetErrors = signal<ReadonlyMap<string, string>>(new Map());

  private readonly magnetLines = computed(() =>
    classifyMagnetLines(this.magnetText(), this.events.torrents()),
  );

  readonly rows = computed<Row[]>(() => {
    const fileRows = this.files().map(
      (staged): Row => ({
        id: staged.id,
        name: staged.file.name,
        note: staged.error ?? 'Torrent file.',
        tone: staged.error ? 'failed' : 'normal',
        fileId: staged.id,
      }),
    );
    const errors = this.magnetErrors();
    const magnetRows = this.magnetLines().map((line, index): Row => {
      const error = line.kind === 'magnet' ? errors.get(line.uri) : undefined;
      return {
        id: `magnet-${index}`,
        name: line.name,
        note: error ?? line.note,
        tone: error ? 'failed' : line.kind === 'magnet' ? 'normal' : 'skip',
        fileId: null,
      };
    });
    return [...fileRows, ...magnetRows];
  });

  private readonly magnetsToAdd = computed(() =>
    this.magnetLines().flatMap((line) => (line.kind === 'magnet' ? [line.uri] : [])),
  );

  readonly addCount = computed(() => this.files().length + this.magnetsToAdd().length);

  readonly skipNote = computed(() => {
    const skipped = this.magnetLines().length - this.magnetsToAdd().length;
    return skipped === 0 ? '' : `${plural(skipped, 'line', 'lines')} will be skipped.`;
  });

  readonly addLabel = computed(() =>
    this.addCount() === 0 ? 'Add torrents' : `Add ${plural(this.addCount(), 'torrent', 'torrents')}`,
  );

  onMagnetInput(text: string): void {
    this.magnetText.set(text);
    this.magnetErrors.set(new Map());
  }

  onFilesPicked(input: HTMLInputElement): void {
    this.stage(input.files);
    // Cleared so choosing the same file again still fires a change event.
    input.value = '';
  }

  onDragOver(event: DragEvent): void {
    if (event.dataTransfer?.types.includes('Files')) {
      event.preventDefault();
      this.dragging.set(true);
    }
  }

  onDrop(event: DragEvent): void {
    this.dragging.set(false);
    if (event.dataTransfer?.types.includes('Files')) {
      event.preventDefault();
      this.stage(event.dataTransfer.files);
    }
  }

  leaveOut(fileId: string): void {
    this.files.update((files) => files.filter((staged) => staged.id !== fileId));
  }

  /** Only .torrent files are staged; anything else dropped alongside is named in one message. */
  private stage(list: FileList | null | undefined): void {
    const all = list ? Array.from(list) : [];
    const torrents = all.filter((file) => file.name.toLowerCase().endsWith('.torrent'));
    if (torrents.length < all.length) {
      toast.error(
        `${plural(all.length - torrents.length, 'file was', 'files were')} left out`,
        { description: 'Only .torrent files can be added.' },
      );
    }
    this.files.update((files) => [
      ...files,
      ...torrents.map((file) => ({ id: generateLocalId(), file, error: null })),
    ]);
  }

  add(): void {
    if (this.adding() || this.addCount() === 0) {
      return;
    }
    const labelId = this.labelId();
    const fileJobs = this.files().map((staged) => ({
      request: this.torrentService.upload(staged.file),
      onError: (reason: string) =>
        this.files.update((files) =>
          files.map((other) => (other.id === staged.id ? { ...other, error: reason } : other)),
        ),
      onDone: () => this.leaveOut(staged.id),
    }));
    const magnetJobs = this.magnetsToAdd().map((uri) => ({
      request: this.torrentService.addMagnet(uri),
      onError: (reason: string) =>
        this.magnetErrors.update((errors) => new Map(errors).set(uri, reason)),
      onDone: () => undefined,
    }));

    this.adding.set(true);
    this.magnetErrors.set(new Map());
    from([...fileJobs, ...magnetJobs])
      .pipe(
        mergeMap(
          (job) =>
            this.addOne(job.request, labelId).pipe(
              map((outcome): Outcome => {
                job.onDone();
                return outcome;
              }),
              catchError((error: unknown) => {
                job.onError(apiErrorMessage(error, 'The server refused it.'));
                return of<Outcome>('failed');
              }),
            ),
          MAX_CONCURRENT,
        ),
        toArray(),
      )
      .subscribe((outcomes) => this.finish(outcomes));
  }

  /** Adds one torrent, shows it in the list at once, and labels it if it is new and a label was
   * chosen. A label that can't be applied doesn't undo the add; the torrent is there without it. */
  private addOne(request: Observable<AddTorrentResponse>, labelId: string): Observable<Outcome> {
    return request.pipe(
      switchMap((response) => {
        this.events.upsert(response.torrent);
        if (response.alreadyExisted) {
          return of<Outcome>('existed');
        }
        if (labelId === '') {
          return of<Outcome>('added');
        }
        return this.torrentService.setLabels(response.torrent.infoHash, [labelId]).pipe(
          map((labelled): Outcome => {
            this.events.upsert(labelled);
            return 'added';
          }),
          catchError(() => {
            toast.error(`Added "${response.torrent.name}" without its label`);
            return of<Outcome>('added');
          }),
        );
      }),
    );
  }

  private finish(outcomes: Outcome[]): void {
    this.adding.set(false);
    const added = outcomes.filter((outcome) => outcome === 'added').length;
    const existed = outcomes.filter((outcome) => outcome === 'existed').length;
    const failed = outcomes.filter((outcome) => outcome === 'failed').length;

    const parts: string[] = [];
    if (added > 0) {
      parts.push(`Added ${plural(added, 'torrent', 'torrents')}`);
    }
    if (existed > 0) {
      parts.push(`${existed} already in your library`);
    }
    if (failed > 0) {
      toast.error(`${plural(failed, 'torrent', 'torrents')} could not be added`, {
        description: parts.join('. ') || 'The reasons are shown in the list.',
      });
      // Added magnet links now read as "already in your library" on their own, since the
      // list is classified against the live library; the refused ones stay with their reason.
      return;
    }
    toast.success(parts.join('. '));
    this.router.navigateByUrl('/library');
  }
}
