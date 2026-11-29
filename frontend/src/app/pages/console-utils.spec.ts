import { githubLineUrl } from './review-detail.page';
import { isTyping, periodStart } from './reviews.page';
import { niceMax } from './overview.page';

describe('outils de la console', () => {
  it('calcule le premier jour d’une période (UTC, jour courant inclus)', () => {
    const today = new Date('2026-11-29T23:30:00Z');
    expect(periodStart(1, today)).toBe('2026-11-29');
    expect(periodStart(7, today)).toBe('2026-11-23');
    expect(periodStart(30, today)).toBe('2026-10-31');
  });

  it('ne déclenche pas de raccourci pendant une saisie', () => {
    expect(isTyping(document.createElement('input'))).toBe(true);
    expect(isTyping(document.createElement('textarea'))).toBe(true);
    expect(isTyping(document.createElement('div'))).toBe(false);
    expect(isTyping(null)).toBe(false);
  });

  it('construit le lien GitHub d’une ligne au commit analysé, et rien d’autre', () => {
    const sha = 'a'.repeat(40);
    expect(githubLineUrl('acme/app', sha, 'src/main/A B.java', 17))
      .toBe(`https://github.com/acme/app/blob/${sha}/src/main/A%20B.java#L17`);
    expect(githubLineUrl('acme/app', sha, 'pom.xml', null)).toBe(`https://github.com/acme/app/blob/${sha}/pom.xml`);
    expect(githubLineUrl('acme/app', sha, 'a/../../x', 1)).toBeNull();
    expect(githubLineUrl('evil.example/x/y', sha, 'a', 1)).toBeNull();
    expect(githubLineUrl('acme/app', 'main', 'a', 1)).toBeNull();
    expect(githubLineUrl('acme/app', sha, '', 1)).toBeNull();
  });

  it('choisit une borne d’axe ronde', () => {
    expect(niceMax(0)).toBe(2);
    expect(niceMax(1)).toBe(2);
    expect(niceMax(3)).toBe(5);
    expect(niceMax(7)).toBe(10);
    expect(niceMax(11)).toBe(20);
    expect(niceMax(130)).toBe(200);
  });
});
