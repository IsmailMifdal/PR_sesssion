import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { SessionService } from '../session.service';
import { ServiceStatus } from '../models';
import { LangSwitch } from '../i18n/lang-switch';
import { TPipe, t } from '../i18n/i18n';
import { Logo } from '../ui/logo';

export const REFRESH_MS = 30_000;

type Etat = 'OPERATIONNEL' | 'DEGRADE' | 'PANNE';

/** Durée lisible : « 45 s », « 12 min », « 3 h 05 ». */
export function duration(seconds: number): string {
  if (seconds < 60) return `${seconds} s`;
  if (seconds < 3600) return `${Math.floor(seconds / 60)} min`;
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  return `${h} h ${String(m).padStart(2, '0')}`;
}

/** Page publique « Statut » : état de l'API, de la base, de la file d'attente et dernière revue traitée. */
@Component({
  selector: 'app-status',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, DatePipe, TPipe, Logo, LangSwitch],
  template: `
    <header class="top wrap">
      <a routerLink="/" class="plain"><app-logo /></a>
      <app-lang-switch />
    </header>

    <main id="contenu" tabindex="-1" class="wrap">
      <h1>{{ 'Statut du service' | t }}</h1>
      <p class="text-2">{{ 'État en direct de PR Sentinel, actualisé toutes les 30 secondes.' | t }}</p>

      <section class="banner" [class]="'banner ' + cls(overall())" role="status" aria-live="polite">
        <span class="pill" aria-hidden="true"></span>
        <div>
          <strong>{{ headline() }}</strong>
          @if (checkedAt(); as at) {
            <span class="muted small">{{ 'Vérifié à {h}' | t: { h: (at | date: 'HH:mm:ss') ?? '' } }}</span>
          }
        </div>
      </section>

      <section class="card" [attr.aria-label]="'Composants' | t">
        <ul class="components">
          @for (c of components(); track c.name) {
            <li>
              <div>
                <strong>{{ c.name }}</strong>
                <p class="muted small">{{ c.detail }}</p>
              </div>
              <span [class]="'state ' + cls(c.etat)"><i aria-hidden="true"></i>{{ label(c.etat) }}</span>
            </li>
          }
        </ul>
      </section>

      @if (status(); as s) {
        <section class="kpis" [attr.aria-label]="'Indicateurs' | t">
          <div class="kpi">
            <span class="muted">{{ 'En attente' | t }}</span><strong>{{ s.enAttente }}</strong>
          </div>
          <div class="kpi">
            <span class="muted">{{ 'En cours' | t }}</span><strong>{{ s.enCours }}</strong>
          </div>
          <div class="kpi">
            <span class="muted">{{ 'Attente de la plus ancienne' | t }}</span>
            <strong>{{ s.retardS === null ? '—' : dur(s.retardS) }}</strong>
          </div>
          <div class="kpi">
            <span class="muted">{{ 'Dernière revue traitée' | t }}</span>
            <strong>{{ s.derniereRevue ? (s.derniereRevue | date: 'd MMM, HH:mm') : '—' }}</strong>
          </div>
          <div class="kpi">
            <span class="muted">{{ 'Revues sur 24 h' | t }}</span><strong>{{ s.revues24h }}</strong>
          </div>
          <div class="kpi">
            <span class="muted">{{ 'Échecs sur 24 h' | t }}</span><strong>{{ s.echecs24h }}</strong>
          </div>
        </section>
      }

      <p class="muted small">
        {{ 'Aucune donnée de dépôt n’est affichée sur cette page : seulement des compteurs.' | t }}
      </p>
    </main>
  `,
  styles: `
    :host { display: block; min-height: 100dvh; }
    .wrap { max-width: 860px; margin: 0 auto; padding-left: clamp(1rem, 4vw, 2rem); padding-right: clamp(1rem, 4vw, 2rem); }
    .top { display: flex; justify-content: space-between; align-items: center; padding-top: 1.2rem; padding-bottom: 1.2rem; }
    .plain { text-decoration: none; }
    main { display: grid; gap: 1.1rem; padding-bottom: 3rem; }
    h1 { font-size: clamp(1.6rem, 3vw, 2.1rem); margin: .5rem 0 0; }
    .small { font-size: .82rem; }
    .banner { display: flex; align-items: center; gap: .9rem; padding: 1rem 1.2rem; border-radius: 12px;
      border: 1px solid var(--border); background: var(--surface); }
    .banner > div { display: grid; gap: .15rem; }
    .pill { width: 14px; height: 14px; border-radius: 50%; flex: none; background: var(--c); 
      box-shadow: 0 0 0 4px color-mix(in srgb, var(--c) 22%, transparent); }
    .ok { --c: var(--good); } .warn { --c: var(--warning); } .down { --c: var(--critical); } .wait { --c: var(--neutral); }
    .banner.ok { border-color: color-mix(in srgb, var(--good) 40%, var(--border)); }
    .banner.warn { border-color: color-mix(in srgb, var(--warning) 45%, var(--border)); }
    .banner.down { border-color: color-mix(in srgb, var(--critical) 45%, var(--border)); }
    .components { list-style: none; margin: 0; padding: 0; }
    .components li { display: flex; justify-content: space-between; align-items: center; gap: 1rem; padding: .9rem 1.2rem; }
    .components li + li { border-top: 1px solid var(--border); }
    .components p { margin: .15rem 0 0; }
    .state { display: inline-flex; align-items: center; gap: .45rem; font-weight: 600; font-size: .85rem; white-space: nowrap; }
    .state i { width: 9px; height: 9px; border-radius: 50%; background: var(--c); }
    .kpis { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: .75rem; }
    .kpi { display: grid; grid-template-rows: 1fr auto; gap: .3rem; padding: .9rem 1rem; border: 1px solid var(--border); border-radius: 10px;
      background: var(--surface); font-size: .85rem; }
    .kpi strong { font-size: 1.35rem; font-variant-numeric: tabular-nums; }
  `,
})
export class StatusPage {
  private readonly session = inject(SessionService);
  protected readonly status = signal<ServiceStatus | null>(null);
  protected readonly unreachable = signal(false);
  protected readonly checkedAt = signal<Date | null>(null);
  protected readonly dur = duration;
  private apiUrl = this.session.apiUrl();

  protected readonly overall = computed<Etat | 'ATTENTE'>(() =>
    this.unreachable() ? 'PANNE' : (this.status()?.etat ?? 'ATTENTE'),
  );

  protected readonly headline = computed(() => {
    switch (this.overall()) {
      case 'OPERATIONNEL': return t('Tous les services fonctionnent');
      case 'DEGRADE': return t('Service dégradé : les revues peuvent être retardées');
      case 'PANNE': return this.unreachable() ? t('API injoignable') : t('Panne en cours');
      default: return t('Vérification en cours…');
    }
  });

  protected readonly components = computed(() => {
    const s = this.status();
    if (this.unreachable()) {
      return [
        { name: t('API'), etat: 'PANNE', detail: t('L’API ne répond pas.') },
        { name: t('Base de données'), etat: 'ATTENTE', detail: t('État inconnu tant que l’API ne répond pas.') },
        { name: t('File d’attente des revues'), etat: 'ATTENTE', detail: t('État inconnu tant que l’API ne répond pas.') },
      ];
    }
    if (!s) {
      return [t('API'), t('Base de données'), t('File d’attente des revues')].map((name) => ({ name, etat: 'ATTENTE', detail: '…' }));
    }
    return [
      { name: t('API'), etat: s.api.etat, detail: t('L’API répond.') },
      { name: t('Base de données'), etat: s.base.etat,
        detail: s.base.etat === 'PANNE' ? t('La base de données ne répond pas.') : t('La base de données répond.') },
      { name: t('File d’attente des revues'), etat: s.file.etat, detail: this.queueDetail(s) },
    ];
  });

  constructor() {
    const destroyRef = inject(DestroyRef);
    void this.start();
    const timer = setInterval(() => void this.refresh(), REFRESH_MS);
    destroyRef.onDestroy(() => clearInterval(timer));
  }

  private async start(): Promise<void> {
    if (!this.apiUrl) {
      try {
        const r = await fetch('config.json');
        const c = r.ok ? ((await r.json()) as { apiUrl?: string }) : null;
        if (typeof c?.apiUrl === 'string') this.apiUrl = c.apiUrl.replace(/\/+$/, '');
      } catch {
        /* sans configuration, l'API est considérée injoignable */
      }
    }
    await this.refresh();
  }

  async refresh(): Promise<void> {
    if (!this.apiUrl) {
      this.unreachable.set(true);
      return;
    }
    try {
      const r = await fetch(`${this.apiUrl}/status`, { cache: 'no-store' });
      if (!r.ok) throw new Error(String(r.status));
      this.status.set((await r.json()) as ServiceStatus);
      this.unreachable.set(false);
    } catch {
      this.unreachable.set(true);
    }
    this.checkedAt.set(new Date());
  }

  private queueDetail(s: ServiceStatus): string {
    if (s.file.etat === 'PANNE') return t('Les nouvelles pull requests ne peuvent pas être analysées.');
    if (s.file.etat === 'DEGRADE') {
      return s.retardS !== null && s.retardS > 600
        ? t('Des pull requests attendent depuis {d} : les revues sont retardées.', { d: duration(s.retardS) })
        : t('La plupart des revues des dernières 24 heures ont échoué.');
    }
    return s.enAttente + s.enCours === 0
      ? t('Aucune pull request en attente.')
      : t('Les pull requests reçues sont en cours de traitement.');
  }

  protected cls(etat: string): string {
    return ({ OPERATIONNEL: 'ok', DEGRADE: 'warn', PANNE: 'down' } as Record<string, string>)[etat] ?? 'wait';
  }

  protected label(etat: string): string {
    return ({ OPERATIONNEL: t('Opérationnel'), DEGRADE: t('Dégradé'), PANNE: t('En panne') } as Record<string, string>)[etat]
      ?? t('En attente');
  }
}
