import { Injectable, computed, inject, signal } from '@angular/core';

import { LabelService } from '../services/label.service';
import { SortOrder, StateFilter } from './library-filter';

/**
 * What the Library is currently showing: search text, state group, chosen labels and sort order.
 * Held in a root service, not the page component, so it survives opening a torrent and coming
 * back. In memory only - it resets on a page reload, as the old UI's filters did
 * (design_docs/0043).
 */
@Injectable({ providedIn: 'root' })
export class LibraryView {
  private readonly labelService = inject(LabelService);

  readonly search = signal('');
  readonly state = signal<StateFilter>('all');
  readonly sort = signal<SortOrder>('added');
  private readonly chosenLabelIds = signal<readonly string[]>([]);

  /** The chosen labels minus any that no longer exist (deleted here or from another browser) -
   * otherwise a deleted label would leave an invisible filter that matches nothing
   * (design_docs/0077). */
  readonly labelIds = computed(() => {
    const names = this.labelService.namesById();
    return this.chosenLabelIds().filter((id) => names.has(id));
  });

  readonly isFiltered = computed(
    () => this.search().trim() !== '' || this.state() !== 'all' || this.labelIds().length > 0,
  );

  toggleLabel(id: string): void {
    this.chosenLabelIds.update((ids) =>
      ids.includes(id) ? ids.filter((other) => other !== id) : [...ids, id],
    );
  }

  clearFilters(): void {
    this.search.set('');
    this.state.set('all');
    this.chosenLabelIds.set([]);
  }
}
