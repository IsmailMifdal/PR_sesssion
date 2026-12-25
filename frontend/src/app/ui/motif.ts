import { Motif } from '../models';

/** Libellés courts des motifs (texte source, à traduire à l'affichage). */
export const MOTIFS: Record<string, string> = {
  FAUX_POSITIF: 'Faux positif',
  CODE_DE_TEST: 'Code de test',
  RISQUE_ACCEPTE: 'Risque accepté',
};

export const MOTIF_CHOICES: readonly { value: Motif; hint: string }[] = [
  { value: 'FAUX_POSITIF', hint: 'Ce code n’est pas exploitable. Compte aussi comme un avis négatif sur le verdict de l’agent.' },
  { value: 'CODE_DE_TEST', hint: 'Jeu de données, exemple ou test, jamais exécuté en production.' },
  { value: 'RISQUE_ACCEPTE', hint: 'La faille est réelle et assumée. L’alerte revient dans 90 jours pour être réexaminée.' },
];

/** Message pour un refus de l'API (code « erreur »), sinon un message générique. */
export function actionError(code: string | undefined): string {
  return (
    {
      ecriture: 'Il faut le droit d’écriture sur ce dépôt GitHub. S’il vient de vous être donné, reconnectez-vous.',
      commentaire: 'Expliquez en 5 à 500 caractères pourquoi cette alerte peut être écartée.',
      ancienne: 'Cette analyse est trop ancienne pour cette action : poussez un commit sur la pull request.',
      depassee: 'Un commit plus récent a remplacé celui-ci : ouvrez la dernière revue de la pull request.',
    } as Record<string, string>
  )[code ?? ''] ?? 'Action impossible pour le moment. Réessayez dans un instant.';
}
