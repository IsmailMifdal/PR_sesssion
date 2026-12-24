import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { ReviewDetail } from '../models';
import { SessionService } from '../session.service';
import { ExamplePage } from './example.page';
import { ExceptionsPage } from './exceptions.page';
import { ReviewDetailPage } from './review-detail.page';

const API = 'https://api.example/api';
const detail = (over: Partial<ReviewDetail> = {}, exception: ReviewDetail['alertes'][0]['exception'] = null): ReviewDetail => ({
  revue: { id: 7, depot: 'acme/app', pr: 3, commit: 'a'.repeat(40), statut: 'TERMINEE', debut: '2026-12-20T10:00:00Z',
    dureeS: 9, coutUsd: 0.004, tokens: 900, bloquante: true, alertes: 1, vraisProblemes: 1, aVerifier: 0, fauxPositifs: 0,
    graviteMax: 'CRITIQUE' },
  conclusion: 'Faille critique détectée', peutAgir: true,
  alertes: [{ id: 11, outil: 'semgrep', regle: 'sqli', fichier: 'A.java', ligne: 3, graviteOutil: 'ERROR', message: 'm',
    monAvis: null, ecartable: true, exception,
    verdict: { decision: 'VRAI_PROBLEME', gravite: 'CRITIQUE', explication: 'Injection.', correctif: null, confiance: 0.9, modele: 'gpt-4o' } }],
  ...over,
});

describe('Écarter une alerte', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).connect('https://api.example', 'pss_' + 'x'.repeat(40));
    http = TestBed.inject(HttpTestingController);
  });

  const button = (el: HTMLElement, text: string) =>
    Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.includes(text));

  async function open(d: ReviewDetail, id = '7') {
    const fixture = TestBed.createComponent(ReviewDetailPage);
    fixture.componentRef.setInput('id', id);
    TestBed.tick();
    if (id !== 'demo') http.expectOne(`${API}/reviews/7`).flush(d);
    await fixture.whenStable();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  it('exige une justification, envoie la décision, puis recharge la revue', async () => {
    const { fixture, el } = await open(detail());
    button(el, 'Écarter cette alerte')!.click();
    await fixture.whenStable();
    const form = el.querySelector<HTMLFormElement>('app-dismiss-form form')!;
    form.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
    expect(el.querySelector('app-dismiss-form [role=alert]')?.textContent).toContain('5 à 500');
    http.expectNone(`${API}/findings/11/exception`);

    const area = form.querySelector('textarea')!;
    area.value = 'énumération fermée';
    area.dispatchEvent(new Event('input'));
    form.querySelector<HTMLInputElement>('input[value=RISQUE_ACCEPTE]')!.dispatchEvent(new Event('change'));
    form.dispatchEvent(new Event('submit'));
    const put = http.expectOne(`${API}/findings/11/exception`);
    expect(put.request.body).toEqual({ motif: 'RISQUE_ACCEPTE', commentaire: 'énumération fermée' });
    put.flush(null, { status: 204, statusText: 'No Content' });
    TestBed.tick();
    http.expectOne(`${API}/reviews/7`).flush(detail({ checkEnAttente: true }, { id: 5, motif: 'RISQUE_ACCEPTE',
      commentaire: 'énumération fermée', auteur: 'alice', date: '2026-12-20T11:00:00Z', expireLe: '2027-03-20T11:00:00Z' }));
    await fixture.whenStable();
    expect(el.textContent).toContain('Check en cours de mise à jour');
    expect(el.textContent).toContain('alice');
    expect(el.querySelector('.banner')).toBeNull(); // plus de « fusion bloquée » pendant le recalcul
    expect(button(el, 'Rétablir l’alerte')).toBeTruthy();
    fixture.destroy();
  });

  it('explique un refus de droits sans perdre la saisie', async () => {
    const { fixture, el } = await open(detail());
    button(el, 'Écarter cette alerte')!.click();
    await fixture.whenStable();
    const area = el.querySelector<HTMLTextAreaElement>('app-dismiss-form textarea')!;
    area.value = 'liste blanche';
    area.dispatchEvent(new Event('input'));
    el.querySelector('app-dismiss-form form')!.dispatchEvent(new Event('submit'));
    http.expectOne(`${API}/findings/11/exception`).flush({ erreur: 'ecriture' }, { status: 403, statusText: 'Forbidden' });
    await fixture.whenStable();
    expect(el.querySelector('app-dismiss-form [role=alert]')?.textContent).toContain('droit d’écriture');
    expect(area.value).toBe('liste blanche');
  });

  it('ne propose aucune action sans droit d’écriture, ni sur une revue dépassée', async () => {
    const { el } = await open(detail({ peutAgir: false, plusRecente: 9 }));
    expect(button(el, 'Écarter cette alerte')).toBeUndefined();
    expect(button(el, 'Relancer l’analyse')).toBeUndefined();
    expect(el.querySelector('a[href="/console/revues/9"]')).not.toBeNull();
    expect(el.querySelector('.banner')?.textContent).toContain('une personne ayant le droit d’écriture');
  });

  it('dans l’exemple public, écarter la faille critique débloque le check sans rien envoyer', async () => {
    const { fixture, el } = await open(detail(), 'demo');
    expect(el.querySelector('.banner')).not.toBeNull();
    button(el, 'Écarter cette alerte')!.click();
    await fixture.whenStable();
    const area = el.querySelector<HTMLTextAreaElement>('app-dismiss-form textarea')!;
    area.value = 'juste pour voir';
    area.dispatchEvent(new Event('input'));
    el.querySelector('app-dismiss-form form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
    expect(el.querySelector('.banner')).toBeNull();
    http.verify();
  });

  it('montre l’exemple public sans compte ni appel à l’API', async () => {
    TestBed.inject(SessionService).disconnect();
    const fixture = TestBed.createComponent(ExamplePage);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('article.finding').length).toBe(4);
    expect(el.querySelector('a[href^="/console"]')).toBeNull();
    http.verify();
  });

  it('liste les exceptions, signale celles qui ont expiré et en rétablit une', async () => {
    const fixture = TestBed.createComponent(ExceptionsPage);
    TestBed.tick();
    const row = { id: 5, depot: 'acme/app', outil: 'semgrep', regle: 'java.lang.sqli', fichier: 'A.java', ligne: 3,
      motif: 'FAUX_POSITIF', commentaire: 'liste blanche', auteur: null, date: '2026-12-20T11:00:00Z', expireLe: null,
      expiree: false, peutAgir: true, derniereRevue: 7 };
    http.expectOne(`${API}/exceptions`).flush([row, { ...row, id: 6, motif: 'RISQUE_ACCEPTE', expiree: true,
      expireLe: '2026-12-01T00:00:00Z', peutAgir: false }]);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('compte supprimé');
    expect(el.textContent).toContain('l’alerte compte à nouveau');
    expect(el.querySelectorAll('li button').length).toBe(1);
    button(el, 'Rétablir l’alerte')!.click();
    expect(http.expectOne(`${API}/exceptions/5`).request.method).toBe('DELETE');
  });
});
