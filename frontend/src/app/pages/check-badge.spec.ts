import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { SessionService } from '../session.service';
import { checkBadge } from '../ui/check-badge';
import { ReviewDetailPage } from './review-detail.page';

const API = 'https://api.example/api';
const detail = (revue: object, conclusion: string | null = null) => ({
  revue: { id: 7, depot: 'acme/app', pr: 3, commit: 'a'.repeat(40), statut: 'TERMINEE', debut: '2026-12-20T10:00:00Z', dureeS: 9,
    coutUsd: 0, tokens: 0, bloquante: false, alertes: 1, vraisProblemes: 1, aVerifier: 0, fauxPositifs: 0, graviteMax: 'CRITIQUE', ...revue },
  conclusion, peutAgir: true, enCours: false, checkEnAttente: false, plusRecente: null,
  alertes: [{ id: 11, outil: 'semgrep', regle: 'sqli', fichier: 'A.java', ligne: 3, graviteOutil: 'ERROR', message: 'm', monAvis: null,
    ecartable: true, exception: null, verdict: { decision: 'VRAI_PROBLEME', gravite: 'CRITIQUE', explication: 'x', correctif: null,
      confiance: 0.9, modele: 'm' } }],
});

describe('état du check', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(SessionService).connect('https://api.example', 'pss_' + 'x'.repeat(40));
    http = TestBed.inject(HttpTestingController);
  });

  async function open(d: object) {
    const f = TestBed.createComponent(ReviewDetailPage);
    document.body.appendChild(f.nativeElement);
    f.componentRef.setInput('id', '7');
    TestBed.tick();
    http.expectOne(`${API}/reviews/7`).flush(d);
    await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('n’annonce un succès que si GitHub en affiche un', () => {
    const label = (statut: string, check: 'success' | 'failure' | 'neutral' | null | undefined, bloquante = false) =>
      checkBadge({ statut, check, bloquante }).label;
    expect(label('TERMINEE', 'success')).toBe('Check réussi');
    expect(label('TERMINEE', 'neutral')).toBe('Check non bloquant');
    expect(label('TERMINEE', null)).toBe('Check pas encore publié');
    expect(label('IGNOREE', 'neutral')).toBe('Non analysée');
    expect(label('IGNOREE', 'failure')).toBe('Check en échec');
    expect(label('ECHEC', 'failure')).toBe('Analyse impossible');
    // API plus ancienne que le front : le champ manque.
    expect(label('TERMINEE', undefined, true)).toBe('Check en échec');
    expect(label('TERMINEE', undefined)).toBe('Check réussi');
    expect(label('IGNOREE', undefined)).toBe('Non analysée');
  });

  it('explique un blocage qui vient d’une autre PR du même commit', async () => {
    const { el } = await open(detail({ check: 'failure', graviteMax: null, vraisProblemes: 0 }, 'Aucun problème de sécurité confirmé'));
    expect(el.querySelector('.head-actions')!.textContent).toContain('Check en échec');
    expect(el.querySelector('.banner')!.textContent).toContain('Une autre pull request');
    expect(el.querySelector('.banner strong')!.textContent).toBe('Check en échec');
  });

  it('annuler rend le focus au bouton « Écarter »', async () => {
    const { f, el } = await open(detail({ check: 'failure', bloquante: true }, 'Faille critique détectée'));
    const b = (text: string) => Array.from(el.querySelectorAll('button')).find((x) => x.textContent!.includes(text))!;
    b('Écarter cette alerte').click();
    await f.whenStable();
    b('Annuler').click();
    await f.whenStable();
    expect(document.activeElement).toBe(b('Écarter cette alerte'));
  });
});
