import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { LoginPage, secureUrl } from './login.page';

describe('LoginPage', () => {
  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ imports: [LoginPage], providers: [provideRouter([])] });
  });

  it('explique chaque motif d’échec renvoyé après GitHub', async () => {
    const cases: Record<string, string> = {
      refus: 'Connexion annulée sur GitHub.',
      etat: 'La connexion a expiré',
      github: 'GitHub a refusé la connexion',
    };
    for (const [code, text] of Object.entries(cases)) {
      const fixture = TestBed.createComponent(LoginPage);
      fixture.componentRef.setInput('erreur', code);
      await fixture.whenStable();
      const alert = (fixture.nativeElement as HTMLElement).querySelector('[role=alert]');
      expect(alert?.textContent).toContain(text);
    }
  });

  it('n’affiche rien d’arbitraire pour un motif inconnu', async () => {
    const fixture = TestBed.createComponent(LoginPage);
    fixture.componentRef.setInput('erreur', '<img src=x onerror=alert(1)>');
    await fixture.whenStable();
    expect((fixture.nativeElement as HTMLElement).querySelector('[role=alert]')).toBeNull();
  });

  it('n’accepte une API qu’en HTTPS, sauf en local', () => {
    expect(secureUrl('https://api.example')).toBe(true);
    expect(secureUrl('http://localhost:8080')).toBe(true);
    expect(secureUrl('http://127.0.0.1:8080/')).toBe(true);
    expect(secureUrl('http://api.example')).toBe(false);
    expect(secureUrl('http://localhost.evil.example')).toBe(false);
    expect(secureUrl('javascript:alert(1)')).toBe(false);
    expect(secureUrl('')).toBe(false);
  });
});
