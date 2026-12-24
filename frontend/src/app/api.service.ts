import { HttpClient, HttpInterceptorFn, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, catchError, throwError } from 'rxjs';
import { Metrics, Motif, ReviewDetail, ReviewSummary } from './models';
import { SessionService } from './session.service';

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  private readonly session = inject(SessionService);

  private url(path: string): string {
    return `${this.session.apiUrl()}/api${path}`;
  }

  reviews(filters: { gravite?: string; depot?: string }): Observable<ReviewSummary[]> {
    let params = new HttpParams().set('limit', 100);
    if (filters.gravite) params = params.set('gravite', filters.gravite);
    if (filters.depot) params = params.set('depot', filters.depot);
    return this.http.get<ReviewSummary[]>(this.url('/reviews'), { params });
  }

  review(id: number): Observable<ReviewDetail> {
    return this.http.get<ReviewDetail>(this.url(`/reviews/${id}`));
  }

  metrics(): Observable<Metrics> {
    return this.http.get<Metrics>(this.url('/metrics'));
  }

  /** Échange le code de connexion GitHub (usage unique) contre un jeton de session. */
  redeem(apiUrl: string, code: string): Observable<{ token: string; expireLe: string }> {
    return this.http.post<{ token: string; expireLe: string }>(`${apiUrl}/auth/session`, { code });
  }

  /** Avis sur un verdict : juste (true) ou faux (false), commentaire facultatif. */
  feedback(findingId: number, utile: boolean, commentaire?: string): Observable<void> {
    return this.http.put<void>(this.url(`/findings/${findingId}/feedback`), { utile, commentaire: commentaire ?? null });
  }

  withdrawFeedback(findingId: number): Observable<void> {
    return this.http.delete<void>(this.url(`/findings/${findingId}/feedback`));
  }

  /** Écarte une alerte (droit d'écriture requis) : le check GitHub est recalculé par le worker. */
  dismiss(findingId: number, motif: Motif, commentaire: string): Observable<void> {
    return this.http.put<void>(this.url(`/findings/${findingId}/exception`), { motif, commentaire });
  }

  restore(exceptionId: number): Observable<void> {
    return this.http.delete<void>(this.url(`/exceptions/${exceptionId}`));
  }

  rerun(reviewId: number): Observable<void> {
    return this.http.post<void>(this.url(`/reviews/${reviewId}/rerun`), null);
  }

  /** Réglages de notification d'un compte (slackWebhook : null = inchangé, '' = supprimé). */
  saveNotifications(installationId: number, body: {
    slackWebhook?: string | null; slackNiveau?: string; emails?: string[]; rapportHebdo?: boolean;
  }): Observable<void> {
    return this.http.put<void>(this.url(`/notifications/${installationId}`), body);
  }

  testNotification(installationId: number, channel: 'slack' | 'email'): Observable<void> {
    return this.http.post<void>(this.url(`/notifications/${installationId}/test-${channel}`), null);
  }

  /** Export CSV des revues, avec les mêmes filtres que la liste. */
  exportReviews(filters: Record<string, string>): Observable<Blob> {
    return this.http.get(this.url('/reviews/export'), { params: filters, responseType: 'blob' });
  }

  /** Toutes mes données (RGPD, droit d'accès et portabilité). */
  exportMyData(): Observable<Blob> {
    return this.http.get(this.url('/me/export'), { responseType: 'blob' });
  }

  /** Suppression de mon compte (droit à l'effacement). */
  deleteMyAccount(): Observable<void> {
    return this.http.delete<void>(this.url('/me'));
  }

  /** Session de paiement Stripe Checkout (offre Équipe) pour une installation. */
  checkout(installationId: number, sieges: number): Observable<{ url: string }> {
    return this.http.post<{ url: string }>(this.url('/billing/checkout'), { installationId, sieges });
  }

  /** Portail client Stripe (moyen de paiement, factures, sièges, résiliation). */
  portal(installationId: number): Observable<{ url: string }> {
    return this.http.post<{ url: string }>(this.url('/billing/portal'), { installationId });
  }

  /** Révoque la session côté serveur (sans effet pour le jeton d'opérateur). */
  logout(): Observable<void> {
    return this.http.post<void>(`${this.session.apiUrl()}/auth/logout`, null);
  }
}

/** Ajoute le jeton aux seuls appels vers l'API configurée ; renvoie vers la connexion sur 401. */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const session = inject(SessionService);
  const router = inject(Router);
  const api = session.apiUrl();
  const authed = api !== '' && session.token() !== '' && req.url.startsWith(api + '/')
    ? req.clone({ setHeaders: { Authorization: `Bearer ${session.token()}` } })
    : req;
  return next(authed).pipe(
    catchError((err) => {
      if (err?.status === 401) {
        session.disconnect();
        void router.navigate(['/connexion']);
      }
      return throwError(() => err);
    }),
  );
};
