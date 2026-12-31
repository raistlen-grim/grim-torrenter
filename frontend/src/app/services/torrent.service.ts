import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { HistoryResolution, TransferHistory } from '../models/stats.model';
import {
  AddTorrentResponse,
  FilePriority,
  Peer,
  PiecesResponse,
  SeedingLimitOverride,
  Torrent,
  TorrentFile,
  TorrentLimitOverride,
  Tracker,
} from '../models/torrent.model';

/** What an add can ask for beyond the torrent itself. Both apply only if the add creates the
 * torrent; adding something already in the library changes nothing (design_docs/0107). */
export interface AddOptions {
  /** A label to put on it; an id the server doesn't know refuses the whole add. */
  labelId?: string;
  /** Add it without starting it. */
  stopped?: boolean;
}

function addParams(options: AddOptions): Record<string, string | boolean> {
  const params: Record<string, string | boolean> = {};
  if (options.labelId) {
    params['labelId'] = options.labelId;
  }
  if (options.stopped) {
    params['stopped'] = true;
  }
  return params;
}

@Injectable({ providedIn: 'root' })
export class TorrentService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = '/api/torrents';

  list(): Observable<Torrent[]> {
    return this.http.get<Torrent[]>(this.baseUrl);
  }

  /** Self-contained detail endpoints - not part of the list snapshot, fetched only while
   * a torrent's detail view is open. See design_docs/0031. */
  pieces(infoHash: string): Observable<PiecesResponse> {
    return this.http.get<PiecesResponse>(`${this.baseUrl}/${infoHash}/pieces`);
  }

  files(infoHash: string): Observable<TorrentFile[]> {
    return this.http.get<TorrentFile[]>(`${this.baseUrl}/${infoHash}/files`);
  }

  /** One priority per file, in the same order files() returns them; the response is the
   * updated file list. See design_docs/0075. */
  setFilePriorities(infoHash: string, priorities: FilePriority[]): Observable<TorrentFile[]> {
    return this.http.put<TorrentFile[]>(`${this.baseUrl}/${infoHash}/files/priorities`, priorities);
  }

  /** The torrent's complete list of label ids (not names); the response is the updated
   * torrent. See design_docs/0077. */
  setLabels(infoHash: string, labelIds: string[]): Observable<Torrent> {
    return this.http.put<Torrent>(`${this.baseUrl}/${infoHash}/labels`, labelIds);
  }

  peers(infoHash: string): Observable<Peer[]> {
    return this.http.get<Peer[]>(`${this.baseUrl}/${infoHash}/peers`);
  }

  /** second (the last minute) or minute (the last hour) - see design_docs/0102. */
  history(infoHash: string, resolution: Exclude<HistoryResolution, 'hour'>): Observable<TransferHistory> {
    return this.http.get<TransferHistory>(`${this.baseUrl}/${infoHash}/history`, { params: { resolution } });
  }

  trackers(infoHash: string): Observable<Tracker[]> {
    return this.http.get<Tracker[]>(`${this.baseUrl}/${infoHash}/trackers`);
  }

  upload(file: File, options: AddOptions = {}): Observable<AddTorrentResponse> {
    const formData = new FormData();
    formData.append('file', file, file.name);
    return this.http.post<AddTorrentResponse>(this.baseUrl, formData, { params: addParams(options) });
  }

  /** Returns synchronously with a pending (state 'FETCHING_METADATA') or already-resolved
   * Torrent, same shape as upload() - see design_docs/0070. */
  addMagnet(magnetUri: string, options: AddOptions = {}): Observable<AddTorrentResponse> {
    return this.http.post<AddTorrentResponse>(`${this.baseUrl}/magnet`, magnetUri, {
      headers: { 'Content-Type': 'text/plain' },
      params: addParams(options),
    });
  }

  remove(infoHash: string, deleteData = false): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${infoHash}`, { params: { deleteData } });
  }

  /** Both return the torrent as it is afterwards (design_docs/0097). */
  pause(infoHash: string): Observable<Torrent> {
    return this.http.post<Torrent>(`${this.baseUrl}/${infoHash}/pause`, null);
  }

  resume(infoHash: string): Observable<Torrent> {
    return this.http.post<Torrent>(`${this.baseUrl}/${infoHash}/resume`, null);
  }

  /** Forced recheck (design_docs/0082) - returns at once with the torrent as it now is
   * (normally VERIFYING); progress then arrives through the usual snapshots. */
  recheck(infoHash: string): Observable<Torrent> {
    return this.http.post<Torrent>(`${this.baseUrl}/${infoHash}/recheck`, null);
  }

  /** Forced reannounce (design_docs/0082) - returns once the announce has been started, not
   * when it finishes. 409 unless the torrent is downloading or seeding. */
  reannounce(infoHash: string): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/${infoHash}/reannounce`, null);
  }

  /** See design_docs/0054 - a torrent's override of the global seeding-limit defaults. */
  seedingLimits(infoHash: string): Observable<SeedingLimitOverride> {
    return this.http.get<SeedingLimitOverride>(`${this.baseUrl}/${infoHash}/seeding-limits`);
  }

  updateSeedingLimits(infoHash: string, override: SeedingLimitOverride): Observable<SeedingLimitOverride> {
    return this.http.put<SeedingLimitOverride>(`${this.baseUrl}/${infoHash}/seeding-limits`, override);
  }

  limits(infoHash: string): Observable<TorrentLimitOverride> {
    return this.http.get<TorrentLimitOverride>(`${this.baseUrl}/${infoHash}/limits`);
  }

  updateLimits(infoHash: string, override: TorrentLimitOverride): Observable<TorrentLimitOverride> {
    return this.http.put<TorrentLimitOverride>(`${this.baseUrl}/${infoHash}/limits`, override);
  }
}
