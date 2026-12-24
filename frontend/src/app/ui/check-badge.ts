import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TPipe, t } from '../i18n/i18n';
import { ReviewSummary } from '../models';

type Shown = Pick<ReviewSummary, 'statut' | 'bloquante' | 'check'>;

/** @property short libellé des tableaux, où la colonne dit déjà « Check » */
interface Badge { label: string; short: string; cls: string }

const badge = (label: string, cls: string, short = label): Badge => ({ label, short, cls });

const BY_CHECK: Record<string, Badge> = {
  failure: badge(t('Check en échec'), 'fail', t('En échec')),
  success: badge(t('Check réussi'), 'ok', t('Réussi')),
  neutral: badge(t('Check non bloquant'), 'warn', t('Non bloquant')),
  cancelled: badge(t('Remplacée'), 'none'),
};

/**
 * Ce que GitHub affiche vraiment. « Réussi » n'apparaît que si GitHub a reçu un succès : une revue refusée, impossible
 * ou en mode observation n'est pas un feu vert.
 */
export function checkBadge(r: Shown): Badge {
  if (r.statut === 'IGNOREE' && r.check !== 'failure') return badge(t('Non analysée'), 'warn');
  if (r.statut === 'ECHEC') return badge(t('Analyse impossible'), 'fail', t('Non vérifiée'));
  // API antérieure à ce champ (le front peut être déployé avant elle) : on se fie au verdict de la revue.
  const check = r.check === undefined && r.statut === 'TERMINEE' ? (r.bloquante ? 'failure' : 'success') : r.check;
  if (check) return BY_CHECK[check];
  return r.statut === 'EN_COURS' ? badge(t('Analyse en cours'), 'none', t('En cours'))
    : badge(t('Check pas encore publié'), 'none', t('En attente'));
}

@Component({
  selector: 'app-check',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe],
  template: `<span [class]="'status ' + shown().cls">{{ (short() ? shown().short : shown().label) | t }}</span>`,
})
export class CheckBadge {
  readonly review = input.required<Shown>();
  readonly short = input(false);
  protected readonly shown = computed(() => checkBadge(this.review()));
}
