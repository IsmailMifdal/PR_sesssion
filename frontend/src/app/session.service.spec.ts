import { TestBed } from '@angular/core/testing';
import { SessionService } from './session.service';

describe('SessionService', () => {
  let session: SessionService;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({});
    session = TestBed.inject(SessionService);
  });

  it('normalise l’URL de l’API et oublie le jeton à la déconnexion', () => {
    session.connect('https://api.example///', '  jeton  ');
    expect(session.apiUrl()).toBe('https://api.example');
    expect(session.token()).toBe('jeton');
    expect(session.connected()).toBe(true);
    session.disconnect();
    expect(session.connected()).toBe(false);
    expect(sessionStorage.getItem('sentinel.token')).toBeNull();
    expect(session.apiUrl()).toBe('https://api.example'); // l’API reste mémorisée
  });

  it('ne redirige après connexion que vers une page de la console', () => {
    session.setNext('/console/demarrage');
    expect(session.takeNext()).toBe('/console/demarrage');
    expect(session.takeNext()).toBe('/console'); // usage unique
    for (const evil of ['https://evil.example', '//evil.example', '/console/../../x', 'javascript:alert(1)', '/autre']) {
      session.setNext(evil);
      expect(session.takeNext()).toBe('/console');
    }
  });
});
