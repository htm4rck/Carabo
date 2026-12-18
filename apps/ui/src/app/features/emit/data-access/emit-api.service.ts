import { Injectable } from '@angular/core';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../../environments/environment';
import type { EmissionResult, ManualEmission } from '../domain/manual-emission';

@Injectable({ providedIn: 'root' })
export class EmitApi {
  private readonly baseUrl = environment.apiUrl;
  constructor(private readonly http: HttpClient) {}

  emitDocument(payload: ManualEmission): Observable<EmissionResult> {
    const headers = new HttpHeaders({ 'Idempotency-Key': payload.externalId });
    return this.http.post<EmissionResult>(`${this.baseUrl}/documents/emit`, payload, { headers });
  }

  findEmission(externalId: string): Observable<EmissionResult> {
    return this.http.get<EmissionResult>(
      `${this.baseUrl}/documents/external/${encodeURIComponent(externalId)}`,
    );
  }
}
