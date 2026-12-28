import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/** A key for the qBittorrent-compatible API, as listed - never the key itself. */
export interface ApiKey {
  id: string;
  name: string;
  createdAt: string;
}

/** The creation response: the only time the key itself is ever sent. */
export interface CreatedApiKey extends ApiKey {
  key: string;
}

/**
 * API keys that let Sonarr, Radarr and Scryer use GrimTorrenter as a qBittorrent client
 * (design_docs/0107). Managed on the native API; the keys themselves only work on /api/v2.
 */
@Injectable({ providedIn: 'root' })
export class ApiKeyService {
  private readonly http = inject(HttpClient);

  list(): Observable<ApiKey[]> {
    return this.http.get<ApiKey[]>('/api/auth/api-keys');
  }

  create(name: string): Observable<CreatedApiKey> {
    return this.http.post<CreatedApiKey>('/api/auth/api-keys', { name });
  }

  revoke(id: string): Observable<void> {
    return this.http.delete<void>(`/api/auth/api-keys/${encodeURIComponent(id)}`);
  }
}
