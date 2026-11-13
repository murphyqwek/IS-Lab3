import { inject, Injectable, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { concatMap, defer, endWith, finalize, ignoreElements, of, range, retry, tap, throwError, timer } from 'rxjs';
import { API_CONFIG } from '../core/api.config';
export const MAX_IMPORT_BYTES = 200 * 1024 * 1024 * 1024;
export function validateImportFile(file: File): string | null {
  if (file.size === 0) return 'Файл пустой. Выберите непустой JSON-файл.';
  if (file.size > MAX_IMPORT_BYTES) return 'Размер файла не должен превышать 200 ГиБ.';
  return null;
}
export interface ImportHistory { id: number; username: string; importedObjectsCount: number; createdAt: string; status: string; uploadId?: number | null; errorMessage?: string | null; filename?: string | null; downloadAvailable?: boolean; }
export interface HistoryPage { content: ImportHistory[]; nextCursorId: number | null; nextCursorCreatedAt: string | null; hasNext: boolean; }
export interface HistoryCursor { id: number; createdAt: string; }
interface UploadPlan { uploadId: number; chunked: boolean; chunkSize: number | null; chunkCount: number; }
@Injectable({ providedIn: 'root' })
export class ImportService {
  private readonly http = inject(HttpClient);
  readonly historyOpen = signal(false);
  readonly revision = signal(0);
  readonly notice = signal<{ text: string; error: boolean } | null>(null);
  readonly uploadProgress = signal<number | null>(null);
  downloadUrl(historyId: number): string { return `${API_CONFIG.history}/${historyId}/file`; }
  upload(file: File) {
    return defer(() => {
      const error = validateImportFile(file);
      if (error) return throwError(() => new Error(error));
      this.uploadProgress.set(0);
      const params = new HttpParams().set('filename', file.name).set('fileSize', file.size);
      return this.http.post<UploadPlan>(`${API_CONFIG.uploading}/open`, null, { params }).pipe(
        concatMap(plan => {
          if (plan.chunked && (!plan.chunkSize || plan.chunkSize <= 0
              || plan.chunkCount !== Math.ceil(file.size / plan.chunkSize))) {
            return throwError(() => new Error('Сервер вернул некорректный план загрузки'));
          }
          const chunks = plan.chunked ? range(1, plan.chunkCount) : of(0);
          return chunks.pipe(
            concatMap(number => {
              const start = plan.chunked ? (number - 1) * plan.chunkSize! : 0;
              const end = plan.chunked ? Math.min(start + plan.chunkSize!, file.size) : file.size;
              const body = new FormData();
              body.append('file', plan.chunked ? file.slice(start, end) : file, file.name);
              const params = new HttpParams().set('id', plan.uploadId)
                .set('isChunk', plan.chunked).set('chunkId', number);
              return this.http.post<void>(API_CONFIG.uploading, body, { params }).pipe(
                tap(() => this.uploadProgress.set(Math.floor(end / file.size * 100))),
              );
            }),
            ignoreElements(), endWith(undefined),
            concatMap(() => this.http.post<void>(`${API_CONFIG.uploading}/${plan.uploadId}/complete`, null).pipe(
              retry({ count: 2, delay: (error, attempt) => error instanceof HttpErrorResponse
                && (error.status === 0 || error.status >= 500) ? timer(attempt * 1000) : throwError(() => error) }),
            )),
          );
        }),
      );
    }).pipe(finalize(() => this.uploadProgress.set(null)));
  }
  history(cursor: HistoryCursor | null) {
    let params = new HttpParams().set('size', 5);
    if (cursor) params = params.set('cursorId', cursor.id).set('cursorCreatedAt', cursor.createdAt);
    return this.http.get<HistoryPage>(API_CONFIG.history, { params });
  }
}
