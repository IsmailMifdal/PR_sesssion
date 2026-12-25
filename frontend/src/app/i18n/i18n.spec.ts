// Dictionnaire en JSON : des données, pas du code (clé = texte français exact, valeur = traduction).
import EN from './en.json';
import { localeId, storedLang, t } from './i18n';

describe('i18n', () => {
  it('traduit un texte connu et interpole les paramètres', () => {
    expect(t('Revues', undefined, EN)).toBe('Reviews');
    expect(t('Revues {a} à {b}', { a: 1, b: 25 }, EN)).toBe('Reviews 1 to 25');
  });

  it('garde le français pour un texte absent ou sans dictionnaire', () => {
    expect(t('Texte inconnu', undefined, EN)).toBe('Texte inconnu');
    expect(t('{n} cas', { n: 3 }, null)).toBe('3 cas');
  });

  it('laisse un paramètre manquant tel quel', () => {
    expect(t('{n} cas', {}, null)).toBe('{n} cas');
  });

  it('lit la préférence enregistrée, sinon la langue du navigateur', () => {
    expect(storedLang({ getItem: () => 'en' })).toBe('en');
    expect(storedLang({ getItem: () => 'fr' }, ['en-US'])).toBe('fr'); // le choix prime sur le navigateur
    expect(storedLang({ getItem: () => 'de' }, ['fr-FR'])).toBe('fr');
    expect(storedLang({ getItem: () => { throw new Error('bloqué'); } }, [])).toBe('fr');
    expect(storedLang(null, ['en-US', 'en', 'fr'])).toBe('fr'); // francophone au navigateur anglais
    expect(storedLang(null, ['en-US', 'en'])).toBe('en');
    expect(localeId('en')).toBe('en-US');
    expect(localeId('fr')).toBe('fr-FR');
  });

  it('chaque traduction conserve les paramètres de son texte source', () => {
    for (const [fr, en] of Object.entries(EN)) {
      const params = (s: string) => (s.match(/\{\w+\}/g) ?? []).sort().join(',');
      expect(params(en), fr).toBe(params(fr));
    }
  });
});
