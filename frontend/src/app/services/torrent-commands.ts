import { Injectable, inject } from '@angular/core';
import { toast } from '@spartan-ng/brain/sonner';
import { Observable, catchError, from, map, mergeMap, of, toArray } from 'rxjs';

import { Torrent } from '../models/torrent.model';
import { apiErrorMessage } from '../shared/api-error';
import { copyToClipboard } from '../shared/clipboard';
import { magnetLinkFor } from '../shared/magnet';
import { TorrentActionsService } from './torrent-actions.service';
import { TorrentEventsService } from './torrent-events.service';
import { TorrentService } from './torrent.service';

/** How many requests a bulk action keeps in flight at once. */
const MAX_CONCURRENT = 4;

/**
 * One torrent's actions as any screen offers them, each with the message it needs when it
 * fails (or, where nothing visible changes on success, when it works). One copy, so the Torrent
 * page and the Library's bulk actions can't word the same failure two ways. The requests and
 * the shared "in flight" state stay in TorrentActionsService. See design_docs/0108, stage 4.
 *
 * <p>Every method takes the torrent as it was when the action started, so a message about a
 * slow request names the right torrent even if the user has moved on.
 */
@Injectable({ providedIn: 'root' })
export class TorrentCommands {
  private readonly actions = inject(TorrentActionsService);
  private readonly torrentService = inject(TorrentService);
  private readonly events = inject(TorrentEventsService);

  pause(torrent: Torrent): void {
    this.run(this.actions.pause(torrent.infoHash), 'pause', torrent);
  }

  resume(torrent: Torrent): void {
    this.run(this.actions.resume(torrent.infoHash), 'resume', torrent);
  }

  /** A recheck drops the torrent's peers while it runs but destroys nothing, and the torrent
   * shows as checking at once, so it needs no confirmation (design_docs/0082). */
  recheck(torrent: Torrent): void {
    this.run(this.actions.recheck(torrent.infoHash), 'check the files of', torrent);
  }

  /** Nothing visible changes when this works, so it says so. */
  reannounce(torrent: Torrent): void {
    this.run(this.actions.reannounce(torrent.infoHash), 'look for more peers for', torrent, () =>
      toast.info('Asking trackers for more peers', { description: torrent.name }),
    );
  }

  /** onRemoved runs after a successful remove, so a page showing this torrent can leave. */
  remove(torrent: Torrent, deleteFiles: boolean, onRemoved?: () => void): void {
    this.run(this.actions.remove(torrent.infoHash, deleteFiles), 'remove', torrent, onRemoved);
  }

  copyMagnetLink(torrent: Torrent): void {
    copyToClipboard(magnetLinkFor(torrent.infoHash, torrent.name)).then(
      () => toast.success('Magnet link copied', { description: torrent.name }),
      () => toast.error('Could not copy the magnet link', { description: torrent.name }),
    );
  }

  /** Pause, resume or remove several torrents. Requests go out a few at a time, not all at
   * once, so selecting a whole library doesn't open hundreds of connections; failures are
   * counted and reported in one message, not one each. onDone runs when every request has
   * finished, whatever the outcome. */
  pauseMany(torrents: readonly Torrent[], onDone?: () => void): void {
    this.runMany(torrents, (t) => this.actions.pause(t.infoHash), 'pause', onDone);
  }

  resumeMany(torrents: readonly Torrent[], onDone?: () => void): void {
    this.runMany(torrents, (t) => this.actions.resume(t.infoHash), 'resume', onDone);
  }

  removeMany(torrents: readonly Torrent[], deleteFiles: boolean, onDone?: () => void): void {
    this.runMany(torrents, (t) => this.actions.remove(t.infoHash, deleteFiles), 'remove', onDone);
  }

  /** Puts a label on every one of these torrents, or takes it off them. Each request carries
   * that torrent's whole label list (design_docs/0077); torrents already as asked are skipped. */
  setLabelOnMany(torrents: readonly Torrent[], labelId: string, on: boolean, onDone?: () => void): void {
    const changing = torrents.filter((torrent) => torrent.labelIds.includes(labelId) !== on);
    this.runMany(
      changing,
      (torrent) => {
        const labelIds = on
          ? [...torrent.labelIds, labelId]
          : torrent.labelIds.filter((id) => id !== labelId);
        return this.torrentService.setLabels(torrent.infoHash, labelIds).pipe(
          map((updated) => {
            this.events.upsert(updated);
          }),
        );
      },
      'label',
      onDone,
    );
  }

  private runMany(
    torrents: readonly Torrent[],
    request: (torrent: Torrent) => Observable<void>,
    verb: string,
    onDone?: () => void,
  ): void {
    from(torrents)
      .pipe(
        mergeMap(
          (torrent) =>
            request(torrent).pipe(
              map(() => null),
              catchError((error: unknown) => of({ torrent, error })),
            ),
          MAX_CONCURRENT,
        ),
        toArray(),
      )
      .subscribe((results) => {
        const failures = results.filter((result) => result !== null);
        if (failures.length === 1) {
          toast.error(`Could not ${verb} "${failures[0].torrent.name}"`, {
            description: apiErrorMessage(failures[0].error, 'Please try again.'),
          });
        } else if (failures.length > 1) {
          toast.error(`Could not ${verb} ${failures.length} of ${torrents.length} torrents`, {
            description: apiErrorMessage(failures[0].error, 'Please try again.'),
          });
        }
        onDone?.();
      });
  }

  private run(
    request: Observable<void>,
    verb: string,
    torrent: Torrent,
    onSuccess?: () => void,
  ): void {
    request.subscribe({
      next: () => onSuccess?.(),
      error: (error: unknown) =>
        toast.error(`Could not ${verb} "${torrent.name}"`, {
          description: apiErrorMessage(error, 'Please try again.'),
        }),
    });
  }
}
