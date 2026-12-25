import { buildYaml, parsePatterns } from './repo-settings.page';
import { describe as describeEntry } from './activity.page';
import { duration } from './status.page';

describe('réglages du dépôt', () => {
  it('nettoie les motifs saisis', () => {
    expect(parsePatterns('./test/**\n/vendor/**\n\n# commentaire\ntest/**\nlegacy/** # vieux')).toEqual([
      'test/**',
      'vendor/**',
      'legacy/**',
    ]);
  });

  it('génère un YAML que PR Sentinel sait lire', () => {
    expect(buildYaml(['test/**', 'a "b"/**'], 'fr')).toContain('ignorer:\n  - "test/**"\n  - "a \\"b\\"/**"\n');
    expect(buildYaml([], 'en')).toContain('ignorer: []');
    expect(buildYaml([], 'en')).toContain('# PR Sentinel settings');
    expect(buildYaml(['a/**'], 'fr', 'jamais')).toContain('\nbloquer: jamais\nignorer:\n');
    expect(buildYaml(['a/**'], 'fr', 'critique')).not.toContain('bloquer');
    expect(buildYaml([], 'en', 'haute', 'en')).toContain('\nbloquer: haute\nlangue: en\nignorer: []'); // réglage par défaut : rien à écrire
  });
});

describe('journal d’activité', () => {
  it('résume les faits sans exposer de donnée imprévue', () => {
    expect(describeEntry({ action: 'NOTIFICATIONS_MODIFIEES', detail: { slack: 'ajoute', emails: 2, rapportHebdo: false, autre: 'x' } }))
      .toEqual(['Slack ajouté', '2 destinataire(s) e-mail', 'rapport hebdomadaire désactivé']);
    expect(describeEntry({ action: 'ABONNEMENT', detail: { statut: 'trialing', sieges: 3 } }))
      .toEqual(['statut : en essai', '3 siège(s)']);
    expect(describeEntry({ action: 'DECONNEXION', detail: {} })).toEqual([]);
  });
});

describe('statut', () => {
  it('formate les durées', () => {
    expect(duration(45)).toBe('45 s');
    expect(duration(720)).toBe('12 min');
    expect(duration(3 * 3600 + 5 * 60)).toBe('3 h 05');
  });
});
