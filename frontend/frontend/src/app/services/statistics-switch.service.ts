import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';

@Injectable({ providedIn: 'root' })
export class StatisticsSwitchService {
  private readonly http = inject(HttpClient);
  private readonly url = '/api/statistics-switch';

  isEnabled(): Observable<boolean> {
    return this.http.get<boolean>(this.url);
  }

  setEnabled(value: boolean): Observable<void> {
    return this.http.post<void>(this.url, null, {
      params: new HttpParams().set('value', String(value)),
    });
  }
}
