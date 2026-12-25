import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { SessionService } from '../session.service';
import { ActivityEntry } from '../models';
import { TPipe, t } from '../i18n/i18n';
import { Icon } from '../ui/icon';
import { MOTIFS } from '../ui/motif';

export const ACTIVITY_PAGE = 50;

const ACTIONS: Record<string, { label: string; icon: string }> = {
  CONNEXION: { label: 'Connexion à la console', icon: 'lock' },
  DECONNEXION: { label: 'Déconnexion', icon: 'logout' },
  NOTIFICATIONS_MODIFIEES: { label: 'Réglages de notification modifiés', icon: 'bell' },
  PAIEMENT_DEMARRE: { label: 'Paiement ouvert', icon: 'card' },
  PORTAIL_OUVERT: { label: 'Portail de facturation ouvert', icon: 'card' },
  ABONNEMENT: { label: 'Abonnement mis à jour', icon: 'coin' },
  ALERTE_ECARTEE: { label: 'Alerte écartée', icon: 'filter' },
  ALERTE_RETABLIE: { label: 'Alerte rétablie', icon: 'alert' },
  ANALYSE_RELANCEE: { label: 'Analyse relancée', icon: 'scan' },
  DONNEES_EXPORTEES: { label: 'Données personnelles exportées', icon: 'external' },
};

const STRIPE_STATUS: Record<string, string> = {
  active: 'actif', trialing: 'en essai', canceled: 'résilié', past_due: 'paiement en retard', unpaid: 'impayé',
  paused: 'en pause', incomplete: 'incomplet', incomplete_expired: 'expiré',
};

/** Résumé lisible des faits d'une entrée (jamais de donnée brute non prévue). */
export function describe(e: Pick<ActivityEntry, 'action' | 'detail'>): string[] {
  const d = e.detail ?? {};
  const out: string[] = [];
  switch (e.action) {
    case 'CONNEXION':
      if (typeof d['depots'] === 'number') out.push(t('{n} dépôt(s) visibles', { n: d['depots'] }));
      break;
    case 'NOTIFICATIONS_MODIFIEES': {
      const slack = ({ ajoute: 'Slack ajouté', retire: 'Slack retiré', remplace: 'Slack remplacé' } as Record<string, string>)[String(d['slack'])];
      if (slack) out.push(t(slack));
      if (d['niveau'] === 'CRITIQUE') out.push(t('alertes Slack : critiques seulement'));
      if (d['niveau'] === 'VRAI_PROBLEME') out.push(t('alertes Slack : tous les vrais problèmes'));
      if (typeof d['emails'] === 'number') out.push(t('{n} destinataire(s) e-mail', { n: d['emails'] }));
      if (typeof d['rapportHebdo'] === 'boolean') out.push(t(d['rapportHebdo'] ? 'rapport hebdomadaire activé' : 'rapport hebdomadaire désactivé'));
      break;
    }
    case 'ALERTE_ECARTEE':
    case 'ALERTE_RETABLIE':
      if (typeof d['depot'] === 'string') out.push(d['depot']);
      if (typeof d['regle'] === 'string') out.push(d['regle'].split('.').at(-1) ?? '');
      if (typeof d['fichier'] === 'string') out.push(d['fichier']);
      if (MOTIFS[String(d['motif'])]) out.push(t(MOTIFS[String(d['motif'])]));
      break;
    case 'ANALYSE_RELANCEE':
      if (typeof d['depot'] === 'string') out.push(`${d['depot']} #${d['pr'] ?? '?'}`);
      break;
    case 'PAIEMENT_DEMARRE':
      if (typeof d['sieges'] === 'number') out.push(t('{n} siège(s)', { n: d['sieges'] }));
      if (d['essai'] === true) out.push(t('avec période d’essai'));
      break;
    case 'ABONNEMENT': {
      const s = STRIPE_STATUS[String(d['statut'])];
      out.push(s ? t('statut : {s}', { s: t(s) }) : t('statut : {s}', { s: String(d['statut'] ?? '?') }));
      if (typeof d['sieges'] === 'number') out.push(t('{n} siège(s)', { n: d['sieges'] }));
      if (d['annulationFinPeriode'] === true) out.push(t('résiliation à la fin de la période'));
      break;
    }
  }
  return out;
}

/** Journal d'activité : connexions, changements de réglages, paiements. */
@Component({
  selector: 'app-activity',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, TPipe, Icon],
  template: `
    <div class="page">
      <div class="page-head">
        <div>
          <h1>{{ 'Journal d’activité' | t }}</h1>
          <p>{{ 'Qui a fait quoi, et quand : connexions, réglages, paiements. Pour vos comptes GitHub et les personnes qui les partagent.' | t }}</p>
        </div>
        <label class="filter">
          <span class="sr-only">{{ 'Type d’action' | t }}</span>
          <select class="input" [value]="action()" (change)="setAction($event)">
            <option value="">{{ 'Toutes les actions' | t }}</option>
            @for (a of actionList; track a.code) {
              <option [value]="a.code">{{ a.label | t }}</option>
            }
          </select>
        </label>
      </div>

      <section class="card" aria-live="polite">
        @if (entries.error()) {
          <p class="empty error" role="alert">{{ 'Chargement impossible. Réessayez dans un instant.' | t }}</p>
        } @else if (entries.isLoading() && !entries.hasValue()) {
          <div class="card-body"><div class="skeleton" style="height: 220px"></div></div>
        } @else if (rows().length === 0) {
          <div class="empty">
            <p><strong>{{ 'Aucune activité pour l’instant.' | t }}</strong></p>
            <p>{{ 'Les connexions, changements de réglages et paiements apparaîtront ici.' | t }}</p>
          </div>
        } @else {
          <ol class="feed">
            @for (e of rows(); track e.id) {
              <li>
                <span class="ico" aria-hidden="true"><app-icon [name]="icon(e.action)" [size]="16" /></span>
                <div class="what">
                  <p>
                    <strong>{{ actionLabel(e.action) }}</strong>
                    @if (e.compte) { <span class="tag">{{ e.compte }}</span> }
                  </p>
                  @if (facts(e).length) {
                    <p class="muted small">{{ facts(e).join(' · ') }}</p>
                  }
                </div>
                <div class="who">
                  <span>{{ e.acteur ?? ('compte supprimé' | t) }}</span>
                  <time class="muted small" [attr.datetime]="e.date">{{ e.date | date: 'd MMM y, HH:mm' }}</time>
                </div>
              </li>
            }
          </ol>
          <nav class="pager" [attr.aria-label]="'Pages du journal' | t">
            <button type="button" class="btn" [disabled]="page() === 0" (click)="page.set(page() - 1)">
              <app-icon name="arrowLeft" [size]="16" /> {{ 'Plus récentes' | t }}
            </button>
            <button type="button" class="btn" [disabled]="!hasNext()" (click)="page.set(page() + 1)">
              {{ 'Plus anciennes' | t }} <app-icon name="arrowRight" [size]="16" />
            </button>
          </nav>
        }
      </section>
    </div>
  `,
  styles: `
    .filter select { min-width: 230px; }
    .feed { list-style: none; margin: 0; padding: 0; }
    .feed li { display: grid; grid-template-columns: auto 1fr auto; gap: .9rem; align-items: start; padding: .85rem 1.2rem; }
    .feed li + li { border-top: 1px solid var(--border); }
    .ico { width: 30px; height: 30px; border-radius: 8px; display: grid; place-items: center; background: var(--surface-sunken);
      color: var(--text-2); }
    .what p { margin: 0; }
    .what p + p { margin-top: .2rem; }
    .tag { margin-left: .4rem; font-size: .75rem; padding: .05rem .45rem; border-radius: 999px; border: 1px solid var(--border);
      color: var(--text-2); }
    .who { display: grid; justify-items: end; gap: .15rem; font-size: .85rem; text-align: right; }
    .small { font-size: .8rem; }
    .pager { display: flex; justify-content: flex-end; gap: .5rem; padding: .8rem 1.2rem; border-top: 1px solid var(--border); }
    @media (max-width: 600px) {
      .feed li { grid-template-columns: auto 1fr; }
      .who { grid-column: 2; justify-items: start; text-align: left; }
    }
  `,
})
export class ActivityPage {
  private readonly session = inject(SessionService);
  protected readonly action = signal('');
  protected readonly page = signal(0);
  protected readonly actionList = Object.entries(ACTIONS).map(([code, a]) => ({ code, label: a.label }));

  protected readonly entries = httpResource<ActivityEntry[]>(() => ({
    url: `${this.session.apiUrl()}/api/activity`,
    params: {
      ...(this.action() ? { action: this.action() } : {}),
      limit: String(ACTIVITY_PAGE + 1),
      offset: String(this.page() * ACTIVITY_PAGE),
    },
  }));
  protected readonly rows = computed(() => (this.entries.value() ?? []).slice(0, ACTIVITY_PAGE));
  protected readonly hasNext = computed(() => (this.entries.value()?.length ?? 0) > ACTIVITY_PAGE);

  protected setAction(e: Event): void {
    this.action.set((e.target as HTMLSelectElement).value);
    this.page.set(0);
  }

  protected actionLabel(a: string): string {
    return t(ACTIONS[a]?.label ?? a);
  }

  protected icon(a: string): string {
    return ACTIONS[a]?.icon ?? 'clock';
  }

  protected facts(e: ActivityEntry): string[] {
    return describe(e);
  }
}
