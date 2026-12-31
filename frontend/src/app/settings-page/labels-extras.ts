import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { HlmAlertDialogImports } from '@spartan-ng/helm/alert-dialog';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';

import { Label, Torrent } from '../models/torrent.model';
import { LabelService } from '../services/label.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { apiErrorMessage } from '../shared/api-error';

/** The server's own limit on a label name (design_docs/0077). */
const MAX_NAME_LENGTH = 32;

export interface LabelRow {
  id: string;
  name: string;
  /** How many torrents carry it, as a phrase: "On 3 torrents", "Not on any torrent". */
  uses: string;
}

/** Every label, by name, with how many of the given torrents carry it. Counting only: the
 * server owns the list and what deleting one does (design_docs/0077). */
export function labelRows(labels: readonly Label[], torrents: readonly Torrent[]): LabelRow[] {
  const counts = new Map<string, number>();
  for (const torrent of torrents) {
    for (const id of torrent.labelIds) {
      counts.set(id, (counts.get(id) ?? 0) + 1);
    }
  }
  return labels
    .map((label) => {
      const n = counts.get(label.id) ?? 0;
      const uses = n === 0 ? 'Not on any torrent' : n === 1 ? 'On 1 torrent' : `On ${n} torrents`;
      return { id: label.id, name: label.name, uses };
    })
    .sort((a, b) => a.name.localeCompare(b.name));
}

/**
 * The managed label list (design_docs/0077): make, rename and delete labels. Each acts at once
 * through LabelService, apart from the settings form and its Save button. A torrent holds label
 * ids, so a rename changes one record and every torrent shows the new name; a delete takes the
 * label off every torrent, which the server does.
 */
@Component({
  selector: 'app-labels-extras',
  imports: [HlmAlertDialogImports, HlmButton, HlmInput],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col border-t">
      @if (rows().length === 0) {
        <p class="text-muted-foreground px-4 py-4 text-sm">There are no labels yet.</p>
      } @else {
        <ul class="divide-border-soft divide-y" aria-label="Labels">
          @for (row of rows(); track row.id) {
            <li class="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-3">
              @if (editingId() === row.id) {
                <form class="flex min-w-0 flex-1 flex-wrap items-end gap-2" (submit)="$event.preventDefault(); rename(row)">
                  <div class="flex min-w-0 flex-[1_1_14rem] flex-col gap-1">
                    <label [for]="'rename-' + row.id" class="text-sm font-medium">New name for {{ row.name }}</label>
                    <input
                      hlmInput
                      class="h-11"
                      autocomplete="off"
                      [id]="'rename-' + row.id"
                      [maxLength]="maxNameLength"
                      [value]="editName()"
                      (input)="editName.set($any($event.target).value)"
                    />
                  </div>
                  <button hlmBtn type="submit" class="h-11 px-4" [disabled]="busy() || editName().trim() === ''">
                    Rename
                  </button>
                  <button hlmBtn variant="ghost" type="button" class="h-11 px-4" (click)="editingId.set(null)">
                    Cancel
                  </button>
                </form>
              } @else {
                <span class="flex min-w-0 flex-[1_1_14rem] flex-col gap-0.5">
                  <span class="font-semibold wrap-anywhere">{{ row.name }}</span>
                  <span class="text-muted-foreground text-sm">{{ row.uses }}</span>
                </span>
                <button
                  hlmBtn
                  variant="outline"
                  type="button"
                  class="h-11 px-4"
                  [disabled]="busy()"
                  [attr.aria-label]="'Rename ' + row.name"
                  (click)="startRename(row)"
                >
                  Rename
                </button>
                <button
                  hlmBtn
                  variant="outline"
                  type="button"
                  class="h-11 px-4"
                  [disabled]="busy()"
                  [attr.aria-label]="'Delete ' + row.name"
                  (click)="deleting.set(row); deleteDialog.open()"
                >
                  Delete
                </button>
              }
            </li>
          }
        </ul>
      }

      <form class="flex flex-wrap items-end gap-2 border-t px-4 py-4" (submit)="$event.preventDefault(); create()">
        <div class="flex min-w-0 flex-[1_1_14rem] flex-col gap-1">
          <label for="newManagedLabel" class="text-sm font-medium">New label</label>
          <input
            hlmInput
            id="newManagedLabel"
            class="h-11"
            autocomplete="off"
            [maxLength]="maxNameLength"
            [value]="newName()"
            (input)="newName.set($any($event.target).value)"
          />
        </div>
        <button hlmBtn variant="outline" type="submit" class="h-11 px-4" [disabled]="busy() || newName().trim() === ''">
          Create
        </button>
      </form>

      <p class="text-muted-foreground border-t px-4 py-3 text-sm">
        An app such as Sonarr or Radarr finds its category by the label’s name. Renaming or deleting
        one it uses makes it lose track of those downloads.
      </p>
    </div>

    <hlm-alert-dialog #deleteDialog="hlmAlertDialog">
      <hlm-alert-dialog-content *hlmAlertDialogPortal="let ctx">
        <hlm-alert-dialog-header>
          <h2 hlmAlertDialogTitle>Delete the label “{{ deleting()?.name }}”?</h2>
          <p hlmAlertDialogDescription>
            {{ deleting()?.uses }}. The label is taken off them; the torrents and their files stay.
          </p>
        </hlm-alert-dialog-header>
        <hlm-alert-dialog-footer>
          <button hlmAlertDialogCancel class="h-11 px-4">Keep the label</button>
          <button hlmAlertDialogAction variant="destructive" class="h-11 px-4" (click)="delete(); ctx.close()">
            Delete the label
          </button>
        </hlm-alert-dialog-footer>
      </hlm-alert-dialog-content>
    </hlm-alert-dialog>
  `,
})
export class LabelsExtras {
  private readonly labelService = inject(LabelService);
  private readonly events = inject(TorrentEventsService);

  readonly maxNameLength = MAX_NAME_LENGTH;
  readonly rows = computed(() => labelRows(this.labelService.labels(), this.events.torrents()));

  readonly busy = signal(false);
  readonly newName = signal('');
  readonly editingId = signal<string | null>(null);
  readonly editName = signal('');
  /** The label the delete dialog is asking about. */
  readonly deleting = signal<LabelRow | null>(null);

  startRename(row: LabelRow): void {
    this.editName.set(row.name);
    this.editingId.set(row.id);
  }

  create(): void {
    const name = this.newName().trim();
    if (name === '' || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.labelService.create(name).subscribe({
      next: () => {
        this.busy.set(false);
        this.newName.set('');
      },
      error: (error: unknown) => this.failed('Could not create the label', error),
    });
  }

  rename(row: LabelRow): void {
    const name = this.editName().trim();
    if (name === '' || this.busy()) {
      return;
    }
    if (name === row.name) {
      this.editingId.set(null);
      return;
    }
    this.busy.set(true);
    this.labelService.rename(row.id, name).subscribe({
      next: () => {
        this.busy.set(false);
        this.editingId.set(null);
      },
      error: (error: unknown) => this.failed('Could not rename the label', error),
    });
  }

  delete(): void {
    const row = this.deleting();
    if (!row || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.labelService.delete(row.id).subscribe({
      next: () => this.busy.set(false),
      error: (error: unknown) => this.failed('Could not delete the label', error),
    });
  }

  private failed(title: string, error: unknown): void {
    this.busy.set(false);
    toast.error(title, { description: apiErrorMessage(error, 'Please try again.') });
  }
}
