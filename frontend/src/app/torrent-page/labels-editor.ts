import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';

import { Torrent } from '../models/torrent.model';
import { LabelService } from '../services/label.service';
import { TorrentEventsService } from '../services/torrent-events.service';
import { TorrentService } from '../services/torrent.service';
import { apiErrorMessage } from '../shared/api-error';

/** The server's own limit on a label name (design_docs/0077). */
const MAX_NAME_LENGTH = 32;

/**
 * A torrent's labels, shown as chips and changed in place: "Change labels" reveals every label
 * as a toggle, and each press saves at once. The request carries the torrent's whole label list
 * and the response is the updated torrent, applied straight away (design_docs/0077). A new
 * label is created in the managed list and then put on this torrent.
 */
@Component({
  selector: 'app-labels-editor',
  imports: [HlmButton, HlmInput],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-3">
      <div class="flex flex-wrap items-center gap-2">
        @if (current().length > 0) {
          <ul class="flex flex-wrap gap-2" aria-label="Labels">
            @for (label of current(); track label.id) {
              <li class="bg-secondary rounded-md px-2.5 py-1 text-sm">{{ label.name }}</li>
            }
          </ul>
        }
        <button
          type="button"
          class="text-primary focus-visible:ring-ring/50 min-h-11 rounded-md px-1 text-sm font-medium outline-none hover:underline focus-visible:ring-3"
          [attr.aria-expanded]="open()"
          (click)="open.set(!open())"
        >
          {{ open() ? 'Done' : current().length > 0 ? 'Change labels' : 'Add a label' }}
        </button>
      </div>

      @if (open()) {
        <div class="bg-card flex flex-col gap-3 rounded-xl border p-4">
          @if (all().length > 0) {
            <div class="flex flex-wrap gap-2" role="group" aria-label="Labels on this torrent">
              @for (label of all(); track label.id) {
                <button
                  type="button"
                  [attr.aria-pressed]="label.on"
                  [disabled]="saving()"
                  class="border-input bg-card aria-pressed:border-primary aria-pressed:bg-accent aria-pressed:text-accent-foreground focus-visible:ring-ring/50 h-10 rounded-md border px-3.5 text-sm outline-none focus-visible:ring-3 disabled:opacity-60"
                  (click)="toggle(label.id)"
                >
                  {{ label.name }}
                </button>
              }
            </div>
          }
          <form class="flex flex-wrap items-end gap-2" (submit)="$event.preventDefault(); create()">
            <div class="flex min-w-0 flex-[1_1_14rem] flex-col gap-1">
              <label for="newLabel" class="text-sm font-medium">New label</label>
              <input
                hlmInput
                id="newLabel"
                class="h-11"
                autocomplete="off"
                [maxLength]="maxNameLength"
                [value]="newName()"
                (input)="newName.set($any($event.target).value)"
              />
            </div>
            <button
              hlmBtn
              variant="outline"
              type="submit"
              class="h-11 px-4"
              [disabled]="saving() || newName().trim() === ''"
            >
              Create and add
            </button>
          </form>
        </div>
      }
    </div>
  `,
})
export class LabelsEditor {
  private readonly labelService = inject(LabelService);
  private readonly torrentService = inject(TorrentService);
  private readonly events = inject(TorrentEventsService);

  readonly torrent = input.required<Torrent>();
  readonly maxNameLength = MAX_NAME_LENGTH;
  readonly open = signal(false);
  readonly saving = signal(false);
  readonly newName = signal('');

  /** Every managed label, with whether this torrent carries it. */
  readonly all = computed(() => {
    const ids = this.torrent().labelIds;
    return this.labelService.labels().map((label) => ({ ...label, on: ids.includes(label.id) }));
  });

  readonly current = computed(() => this.all().filter((label) => label.on));

  toggle(id: string): void {
    const ids = this.torrent().labelIds;
    this.save(ids.includes(id) ? ids.filter((other) => other !== id) : [...ids, id]);
  }

  create(): void {
    const name = this.newName().trim();
    if (name === '' || this.saving()) {
      return;
    }
    this.saving.set(true);
    this.labelService.create(name).subscribe({
      next: (created) => {
        this.newName.set('');
        this.save([...this.torrent().labelIds, created.id]);
      },
      error: (error: unknown) => {
        this.saving.set(false);
        toast.error('Could not create the label', {
          description: apiErrorMessage(error, 'Please try again.'),
        });
      },
    });
  }

  private save(labelIds: string[]): void {
    this.saving.set(true);
    this.torrentService.setLabels(this.torrent().infoHash, labelIds).subscribe({
      next: (updated) => {
        this.events.upsert(updated);
        this.saving.set(false);
      },
      error: (error: unknown) => {
        this.saving.set(false);
        toast.error('Could not change the labels', {
          description: apiErrorMessage(error, 'Please try again.'),
        });
      },
    });
  }
}
