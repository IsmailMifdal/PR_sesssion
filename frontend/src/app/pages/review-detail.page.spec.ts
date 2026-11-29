import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { authInterceptor } from '../api.service';
import { ReviewDetail } from '../models';
import { SessionService } from '../session.service';
import { ReviewDetailPage } from './review-detail.page';

const DETAIL: ReviewDetail = {
  revue: { id: 7, depot: 'acme/app', pr: 3, commit: 'a'.repeat(40), statut: 'TERMINEE', debut: '2026-11-24T10:00:00Z',
    dureeS: 9, coutUsd: 0.004, tokens: 900, bloquante: false, alertes: 1, vraisProblemes: 1, aVerifier: 0, fauxPositifs: 0,
    graviteMax: 'HAUTE' },
  alertes: [{ id: 11, outil: 'semgrep', regle: 'sqli', fichier: 'A.java', ligne: 3, graviteOutil: 'ERROR', message: 'm', monAvis: null,
    verdict: { decision: 'VRAI_PROBLEME', gravite: 'HAUTE', explication: 'Injection.', correctif: null, confiance: 0.9, modele: 'gpt-4o' } }],
};

describe('ReviewDetailPage : retours sur les verdicts', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      imports: [ReviewDetailPage],
      providers: [provideRouter([]), provideHttpClient(withInterceptors([authInterceptor])), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).connect('https://api.example', 'pss_' + 'x'.repeat(40));
    http = TestBed.inject(HttpTestingController);
  });

  const thumb = (el: HTMLElement, label: string) =>
    el.querySelector<HTMLButtonElement>(`button[aria-label="${label}"]`)!;

  it('envoie un 👎, puis le retire au second clic', async () => {
    const fixture = TestBed.createComponent(ReviewDetailPage);
    fixture.componentRef.setInput('id', '7');
    TestBed.tick(); // la ressource émet sa requête ; on n'attend pas la stabilité tant qu'elle est en cours
    http.expectOne('https://api.example/api/reviews/7').flush(DETAIL);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;

    thumb(el, 'Verdict faux').click();
    TestBed.tick();
    const put = http.expectOne('https://api.example/api/findings/11/feedback');
    expect(put.request.method).toBe('PUT');
    expect(put.request.body).toEqual({ utile: false, commentaire: null });
    put.flush(null, { status: 204, statusText: 'No Content' });
    await fixture.whenStable();
    expect(thumb(el, 'Verdict faux').getAttribute('aria-pressed')).toBe('true');
    expect(el.querySelector('textarea')).not.toBeNull(); // commentaire proposé

    thumb(el, 'Verdict faux').click();
    TestBed.tick();
    const del = http.expectOne('https://api.example/api/findings/11/feedback');
    expect(del.request.method).toBe('DELETE');
    del.flush(null, { status: 204, statusText: 'No Content' });
    await fixture.whenStable();
    expect(thumb(el, 'Verdict faux').getAttribute('aria-pressed')).toBe('false');
    http.verify();
  });

  it('rétablit l’avis précédent si l’envoi échoue', async () => {
    const fixture = TestBed.createComponent(ReviewDetailPage);
    fixture.componentRef.setInput('id', '7');
    TestBed.tick(); // la ressource émet sa requête ; on n'attend pas la stabilité tant qu'elle est en cours
    http.expectOne('https://api.example/api/reviews/7').flush(DETAIL);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    thumb(el, 'Verdict juste').click();
    TestBed.tick();
    http.expectOne('https://api.example/api/findings/11/feedback').flush('boom', { status: 500, statusText: 'Error' });
    await fixture.whenStable();
    expect(thumb(el, 'Verdict juste').getAttribute('aria-pressed')).toBe('false');
    expect(el.textContent).toContain('Échec de l’envoi');
  });

  it('en mode exemple, aucun appel réseau', async () => {
    const fixture = TestBed.createComponent(ReviewDetailPage);
    fixture.componentRef.setInput('id', 'demo');
    fixture.detectChanges();
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    thumb(el, 'Verdict juste').click();
    await fixture.whenStable();
    http.expectNone(() => true);
    expect(el.textContent).toContain('rien n’est enregistré');
  });
});
