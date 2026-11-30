import { TestBed } from '@angular/core/testing';
import { WritableSignal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { RepoConfigPreview } from '../models';
import { SessionService } from '../session.service';
import { RepoSettingsPage } from './repo-settings.page';

type Internals = {
  runPreview(depot: string, yaml: string): void;
  depot: WritableSignal<string>;
  custom: WritableSignal<string>;
  yaml: () => string;
  preview: () => RepoConfigPreview | null;
};

const result = (exclues: number): RepoConfigPreview => ({
  valide: true,
  erreur: null,
  motifs: [],
  alertes: 10,
  exclues,
  secretsConserves: 0,
  fichiers: [],
});
const PREVIEW = 'https://api.example/api/repo-config/preview';

describe('RepoSettingsPage', () => {
  let http: HttpTestingController;
  let page: Internals;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      imports: [RepoSettingsPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).connect('https://api.example', 'pss_' + 'x'.repeat(40));
    http = TestBed.inject(HttpTestingController);
    page = TestBed.createComponent(RepoSettingsPage).componentInstance as unknown as Internals;
    page.depot.set('acme/app');
  });

  it('annule la requête précédente et n’affiche que la réponse des réglages courants', () => {
    const oldYaml = page.yaml();
    page.runPreview('acme/app', oldYaml);
    page.custom.set('legacy/**');
    page.runPreview('acme/app', page.yaml());

    const [first, second] = http.match((r) => r.url === PREVIEW);
    expect(first.cancelled).toBe(true);
    expect(second.request.body.yaml).toContain('legacy/**');
    second.flush(result(7));
    expect(page.preview()?.exclues).toBe(7);
  });

  it('ignore une réponse arrivée pour des réglages qui ne sont plus affichés', () => {
    const oldYaml = page.yaml();
    page.runPreview('acme/app', oldYaml);
    page.custom.set('legacy/**'); // l'utilisateur a changé les motifs pendant la requête

    http.match((r) => r.url === PREVIEW)[0].flush(result(3));
    expect(page.preview()).toBeNull();
  });
});
