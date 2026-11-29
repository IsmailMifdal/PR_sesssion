import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { ReviewSummary } from '../models';
import { SessionService } from '../session.service';
import { PAGE_SIZE, ReviewsPage } from './reviews.page';

const row = (id: number): ReviewSummary => ({ id, depot: 'acme/app', pr: id, commit: 'a'.repeat(40), statut: 'TERMINEE',
  debut: '2026-11-24T10:00:00Z', dureeS: 9, coutUsd: 0.004, tokens: 900, bloquante: false, alertes: 0, vraisProblemes: 0,
  aVerifier: 0, fauxPositifs: 0, graviteMax: null });

describe('ReviewsPage', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      imports: [ReviewsPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    TestBed.inject(SessionService).connect('https://api.example', 'pss_' + 'x'.repeat(40));
    http = TestBed.inject(HttpTestingController);
  });

  it('pagine par 25 en demandant une ligne de plus pour savoir s’il reste une page', async () => {
    const fixture = TestBed.createComponent(ReviewsPage);
    TestBed.tick();
    const first = http.expectOne((r) => r.url === 'https://api.example/api/reviews');
    expect(first.request.params.get('limit')).toBe(String(PAGE_SIZE + 1));
    expect(first.request.params.get('offset')).toBe('0');
    expect(first.request.params.get('depuis')).toMatch(/^\d{4}-\d{2}-\d{2}$/); // 30 jours par défaut
    first.flush(Array.from({ length: PAGE_SIZE + 1 }, (_, i) => row(i + 1)));
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('tbody tr').length).toBe(PAGE_SIZE);
    const next = Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.includes('Suivantes'))!;
    expect(next.disabled).toBe(false);
    next.click();
    TestBed.tick();
    const second = http.expectOne((r) => r.url === 'https://api.example/api/reviews');
    expect(second.request.params.get('offset')).toBe(String(PAGE_SIZE));
    second.flush([row(99)]);
    await fixture.whenStable();
    expect(el.querySelectorAll('tbody tr').length).toBe(1);
    expect(Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.includes('Suivantes'))!.disabled).toBe(true);
  });

  it('« / » place le curseur dans la recherche', async () => {
    const fixture = TestBed.createComponent(ReviewsPage);
    TestBed.tick();
    http.expectOne((r) => r.url === 'https://api.example/api/reviews').flush([]);
    await fixture.whenStable();
    document.dispatchEvent(new KeyboardEvent('keydown', { key: '/' }));
    expect(document.activeElement).toBe((fixture.nativeElement as HTMLElement).querySelector('input[type=search]'));
  });
});
