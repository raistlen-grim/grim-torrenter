import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { Attention } from '../models/attention.model';

/** Dismissing notices from the attention list (design_docs/0115). The list itself arrives over
 * the WebSocket; each call here answers with the list as it now is. */
@Injectable({ providedIn: 'root' })
export class AttentionService {
  private readonly http = inject(HttpClient);

  dismiss(id: string): Observable<Attention> {
    return this.http.post<Attention>(`/api/attention/${encodeURIComponent(id)}/dismiss`, null);
  }

  dismissFailedAdds(): Observable<Attention> {
    return this.http.post<Attention>('/api/attention/dismiss-failed-adds', null);
  }

  dismissNotices(): Observable<Attention> {
    return this.http.post<Attention>('/api/attention/dismiss-notices', null);
  }
}
