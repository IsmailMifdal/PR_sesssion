import { TPipe, t } from '../i18n/i18n';
import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { DatePipe, DecimalPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { Metrics, ReviewSummary, TrendDay } from '../models';
import { SessionService } from '../session.service';
import { GRAVITES, GRAVITE_COLOR, GRAVITE_LABEL, GraviteBadge } from '../ui/gravite';
import { Icon } from '../ui/icon';

@Component({
  selector: 'app-overview',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe, DecimalPipe, DatePipe, RouterLink, GraviteBadge, Icon],
  template: `
    <div class="page">
      <div class="page-head">
        <div>
          <h1>{{ "Vue d'ensemble" | t }}</h1>
          <p>{{ 'Activité de PR Sentinel sur vos dépôts.' | t }}</p>
        </div>
        <a class="btn" routerLink="/console/revues"
          >{{ 'Toutes les revues' | t }} <app-icon name="arrowRight" [size]="16"
        /></a>
      </div>

      @if (metrics.error()) {
        <div class="card card-body error" role="alert">
          {{ "Chargement impossible. Vérifiez l'API et le jeton." | t }}
        </div>
      } @else if (metrics.value(); as m) {
        @if (m.revues === 0) {
          <section class="card welcome">
            <div>
              <h2>{{ 'Bienvenue sur PR Sentinel' | t }}</h2>
              <p class="text-2">
                {{ "Installez l'app, choisissez vos dépôts et ouvrez une pull request de démonstration : le premier verdict arrive en une dizaine de secondes." | t }}
              </p>
            </div>
            <div class="w-actions">
              <a class="btn primary" routerLink="/console/demarrage"
                >{{ 'Commencer' | t }} <app-icon name="arrowRight" [size]="16"
              /></a>
              <a class="btn" routerLink="/console/revues/demo">{{ 'Voir un exemple' | t }}</a>
            </div>
          </section>
        }
        <div class="grid tiles">
          <div class="card tile">
            <span class="label">{{ 'Revues' | t }}</span><span class="value">{{ m.revues }}</span>
            <span class="hint">{{ '{n} alertes analysées' | t: { n: m.alertes } }}</span>
          </div>
          <div class="card tile">
            <span class="label">{{ 'Revues bloquantes' | t }}</span
            ><span class="value">{{ m.revues_bloquantes }}</span>
            <span class="hint">{{ 'fusion bloquée par le check' | t }}</span>
          </div>
          <div class="card tile">
            <span class="label">{{ 'Fausses alertes écartées' | t }}</span
            ><span class="value">{{ m.faux_positifs }}</span>
            <span class="hint">{{ '{p} des alertes' | t: { p: share(m.faux_positifs, m.alertes) } }}</span>
          </div>
          <div class="card tile">
            <span class="label">{{ 'Coût moyen' | t }}</span>
            <span class="value">{{ m.cout_moyen_usd | number: '1.3-3' }} $</span>
            <span class="hint">{{ '{c} $ au total' | t: { c: (m.cout_total_usd | number: '1.2-2') ?? '0' } }}</span>
          </div>
          <div class="card tile">
            <span class="label">{{ 'Durée moyenne' | t }}</span>
            <span class="value">{{
              m.duree_moyenne_s === null ? '—' : (m.duree_moyenne_s | number: '1.0-0') + ' s'
            }}</span>
            <span class="hint">{{ 'webhook → revue publiée' | t }}</span>
          </div>
        </div>

        <section class="card trend">
          <div class="card-head">
            <h2>{{ trendTitle() }}</h2>
            <span class="muted small">{{ '30 derniers jours' | t }}</span>
          </div>
          <div class="card-body">
            @if (trend.value(); as days) {
              <ul class="legend inline">
                @for (s of sevSeries; track s.key) {
                  <li><span [class]="'sev ' + s.key.toLowerCase()"><i aria-hidden="true"></i>{{ s.label }}</span></li>
                }
              </ul>
              <div class="chart" role="img" [attr.aria-label]="trendAria()">
                <div class="grid-lines" aria-hidden="true">
                  <span [style.bottom.%]="100"><b>{{ trendMax() }}</b></span>
                  <span [style.bottom.%]="50"><b>{{ trendMax() / 2 | number: '1.0-1' }}</b></span>
                  <span [style.bottom.%]="0"><b>0</b></span>
                </div>
                <div class="cols">
                  @for (d of days; track d.jour) {
                    <div class="col" tabindex="0" [attr.aria-label]="dayLabel(d)">
                      <div class="stack" [style.height.%]="trendPct(total(d))">
                        @for (s of sevSeries; track s.key) {
                          @if (d[s.field] > 0) {
                            <span [style.flex-grow]="d[s.field]" [style.background]="s.color"></span>
                          }
                        }
                      </div>
                      <div class="tip" aria-hidden="true">
                        <strong>{{ d.jour | date: 'EEE d MMM' }}</strong>
                        <span>{{ '{r} revue(s) · {n} vrai(s) problème(s)' | t: { r: d.revues, n: total(d) } }}</span>
                        <span>{{ '{e} fausse(s) alerte(s) écartée(s)' | t: { e: d.ecartees } }} · {{ d.coutUsd | number: '1.3-3' }}&nbsp;$</span>
                      </div>
                    </div>
                  }
                </div>
              </div>
              <div class="axis" aria-hidden="true">
                <span>{{ days[0].jour | date: 'd MMM' }}</span><span>{{ days[14].jour | date: 'd MMM' }}</span>
                <span>{{ days[days.length - 1].jour | date: 'd MMM' }}</span>
              </div>
              <div class="sums">
                <div><b>{{ sum(days, 'revues') }}</b><span class="muted small">{{ 'revues' | t }}</span></div>
                <div><b>{{ sumIssues(days) }}</b><span class="muted small">{{ 'vrais problèmes' | t }}</span></div>
                <div><b>{{ sum(days, 'ecartees') }}</b><span class="muted small">{{ 'fausses alertes écartées' | t }}</span></div>
                <div><b>{{ sumCost(days) | number: '1.2-2' }} $</b><span class="muted small">{{ 'coût du modèle' | t }}</span></div>
              </div>
              <details class="data">
                <summary>{{ 'Voir les données' | t }}</summary>
                <div class="table-wrap">
                  <table>
                    <thead><tr><th>{{ 'Jour' | t }}</th><th class="num">{{ 'Revues' | t }}</th><th class="num">{{ 'Critiques' | t }}</th><th class="num">{{ 'Hautes' | t }}</th>
                      <th class="num">{{ 'Moyennes' | t }}</th><th class="num">{{ 'Basses' | t }}</th><th class="num">{{ 'Écartées' | t }}</th><th class="num">{{ 'Coût' | t }}</th></tr></thead>
                    <tbody>
                      @for (d of days; track d.jour) {
                        @if (d.revues > 0) {
                          <tr><td>{{ d.jour | date: 'd MMM' }}</td><td class="num">{{ d.revues }}</td><td class="num">{{ d.critique }}</td>
                            <td class="num">{{ d.haute }}</td><td class="num">{{ d.moyenne }}</td><td class="num">{{ d.basse }}</td>
                            <td class="num">{{ d.ecartees }}</td><td class="num">{{ d.coutUsd | number: '1.4-4' }} $</td></tr>
                        }
                      }
                    </tbody>
                  </table>
                </div>
              </details>
            } @else if (trend.error()) {
              <p class="error small">{{ 'Tendance indisponible.' | t }}</p>
            } @else {
              <div class="skeleton" style="height: 180px"></div>
            }
          </div>
        </section>

        <div class="grid two">
          <section class="card">
            <div class="card-head">
              <h2>{{ 'Gravité des vrais problèmes' | t }}</h2>
              <span class="muted small">{{ '{n} au total' | t: { n: sevTotal() } }}</span>
            </div>
            <div class="card-body sev-body">
              @if (sevTotal() > 0) {
                <div class="tallbar" role="img" [attr.aria-label]="sevAria()">
                  @for (s of sevSegments(); track s.key) {
                    @if (s.count > 0) {
                      <span [style.flex-grow]="s.count" [style.background]="s.color">
                        @if (s.count / sevTotal() > 0.12) {
                          <b>{{ s.count }}</b>
                        }
                      </span>
                    }
                  }
                </div>
                <ul class="legend">
                  @for (s of sevSegments(); track s.key) {
                    <li>
                      <span [class]="'sev ' + s.key.toLowerCase()"
                        ><i aria-hidden="true"></i>{{ s.label }}</span
                      >
                      <span class="num">{{ s.count }}</span>
                    </li>
                  }
                </ul>
              } @else {
                <p class="empty">{{ "Aucun vrai problème pour l'instant." | t }}</p>
              }
            </div>
          </section>

          <section class="card">
            <div class="card-head">
              <h2>{{ 'Triage des alertes' | t }}</h2>
              <span class="muted small">{{ '{n} alertes' | t: { n: m.alertes } }}</span>
            </div>
            <div class="card-body triage">
              @for (t of triage(m); track t.label) {
                <div class="t-row">
                  <div class="t-top">
                    <span>{{ t.label }}</span
                    ><span class="num"
                      ><strong>{{ t.count }}</strong>
                      <span class="muted"> · {{ share(t.count, m.alertes) }}</span></span
                    >
                  </div>
                  <div class="meter"><span [style.width.%]="pct(t.count, m.alertes)"></span></div>
                  <p class="muted small">{{ t.hint }}</p>
                </div>
              }
            </div>
          </section>
        </div>

        <section class="card">
          <div class="card-head">
            <h2>{{ 'Revues récentes' | t }}</h2>
            <a routerLink="/console/revues" class="small">{{ 'Tout voir' | t }}</a>
          </div>
          @if (recent.value(); as list) {
            @if (list.length === 0) {
              <div class="empty">
                <p><strong>{{ "Aucune revue pour l'instant." | t }}</strong></p>
                <p>{{ 'Ouvrez une pull request sur un dépôt où la GitHub App est installée.' | t }}</p>
              </div>
            } @else {
              <ul class="recent">
                @for (r of list; track r.id) {
                  <li>
                    <a [routerLink]="['/console/revues', r.id]">
                      <span class="pr"
                        ><strong>{{ r.depot }}</strong> <span class="muted">#{{ r.pr }}</span></span
                      >
                      <app-gravite [value]="r.graviteMax" />
                      <span class="counts muted small"
                        >{{ '{v} vrai(s) · {f} écartée(s)' | t: { v: r.vraisProblemes, f: r.fauxPositifs } }}</span
                      >
                      @if (r.bloquante) {
                        <span class="status fail">{{ 'Bloquante' | t }}</span>
                      } @else {
                        <span class="status ok">{{ 'OK' | t }}</span>
                      }
                      <span class="muted small when">{{ r.debut | date: 'd MMM, HH:mm' }}</span>
                    </a>
                  </li>
                }
              </ul>
            }
          } @else {
            <div class="card-body"><div class="skeleton" style="height: 120px"></div></div>
          }
        </section>
      } @else {
        <div class="grid tiles">
          @for (i of [1, 2, 3, 4, 5]; track i) {
            <div class="card skeleton" style="height: 104px"></div>
          }
        </div>
      }
    </div>
  `,
  styles: `
    .trend .legend.inline { display: flex; flex-wrap: wrap; gap: .4rem 1.2rem; list-style: none; padding: 0; margin: 0 0 .9rem; }
    .chart { position: relative; height: 180px; margin-left: 2rem; }
    .grid-lines span { position: absolute; left: 0; right: 0; border-top: 1px solid var(--border); }
    .grid-lines b { position: absolute; left: -2rem; transform: translateY(-50%); font-size: .72rem; font-weight: 500; color: var(--muted); width: 1.6rem; text-align: right; }
    .cols { position: absolute; inset: 0; display: grid; grid-template-columns: repeat(30, minmax(0, 1fr)); gap: 3px; align-items: end; }
    .col { position: relative; height: 100%; display: flex; align-items: flex-end; border-radius: 4px 4px 0 0; outline-offset: 2px; }
    .col:hover { background: var(--surface-sunken); }
    .stack { width: 100%; display: flex; flex-direction: column-reverse; gap: 2px; min-height: 0; }
    .stack span { flex-basis: 0; min-height: 3px; }
    .stack span:last-child { border-radius: 4px 4px 0 0; }
    .tip { display: none; position: absolute; bottom: calc(100% + 6px); left: 50%; transform: translateX(-50%); z-index: 5; width: max-content;
      max-width: 15rem; background: var(--text); color: var(--bg); padding: .45rem .65rem; border-radius: 7px; font-size: .75rem;
      line-height: 1.4; flex-direction: column; pointer-events: none; }
    .col:hover .tip, .col:focus-visible .tip { display: flex; }
    .col:nth-child(-n+5) .tip { left: 0; transform: none; }
    .col:nth-last-child(-n+5) .tip { left: auto; right: 0; transform: none; }
    .axis { display: flex; justify-content: space-between; margin: .4rem 0 0 2rem; font-size: .75rem; color: var(--muted); }
    .sums { display: grid; grid-template-columns: repeat(auto-fit, minmax(8em, 1fr)); gap: .75rem; margin-top: 1rem; padding-top: .9rem;
      border-top: 1px solid var(--border); }
    .sums div { display: grid; }
    .sums b { font-size: 1.15rem; font-variant-numeric: tabular-nums; }
    .data { margin-top: .9rem; font-size: .85rem; }
    .data summary { cursor: pointer; color: var(--text-2); }
    .small {
      font-size: 0.8rem;
    }
    .welcome {
      padding: 1.3rem 1.4rem;
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 1rem 2rem;
      flex-wrap: wrap;
      background: linear-gradient(120deg, var(--accent-soft), var(--surface) 70%);
    }
    .welcome h2 {
      margin-bottom: 0.3rem;
    }
    .welcome p {
      max-width: 38rem;
    }
    .w-actions {
      display: flex;
      gap: 0.5rem;
      flex-wrap: wrap;
    }
    .sev-body {
      display: grid;
      gap: 1.1rem;
    }
    .tallbar {
      display: flex;
      gap: 2px;
      height: 28px;
      border-radius: 6px;
      overflow: hidden;
    }
    .tallbar span {
      flex-basis: 0;
      min-width: 6px;
      display: grid;
      place-items: center;
    }
    .tallbar b {
      font-size: 0.75rem;
      font-weight: 650;
      color: #0b0b0b;
    }
    .legend {
      list-style: none;
      padding: 0;
      margin: 0;
      display: grid;
      grid-template-columns: repeat(2, 1fr);
      gap: 0.55rem 1.5rem;
    }
    .legend li {
      display: flex;
      justify-content: space-between;
      align-items: center;
      font-size: 0.88rem;
    }
    .triage {
      display: grid;
      gap: 1rem;
    }
    .t-row {
      display: grid;
      gap: 0.35rem;
    }
    .t-top {
      display: flex;
      justify-content: space-between;
      font-size: 0.9rem;
    }
    .recent {
      list-style: none;
      padding: 0;
      margin: 0;
    }
    .recent li + li {
      border-top: 1px solid var(--border);
    }
    .recent a {
      display: grid;
      grid-template-columns: minmax(0, 1.6fr) 110px minmax(0, 1fr) 100px 110px;
      align-items: center;
      gap: 1rem;
      padding: 0.8rem 1.2rem;
      color: var(--text);
      text-decoration: none;
    }
    .recent a:hover {
      background: var(--surface-sunken);
    }
    .pr .muted {
      margin-left: 0.3rem;
    }
    .pr {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
    .when {
      text-align: right;
    }
    @media (max-width: 760px) {
      .recent a {
        grid-template-columns: 1fr auto;
        gap: 0.35rem 0.75rem;
      }
      .counts,
      .when {
        display: none;
      }
    }
  `,
})
export class OverviewPage {
  private readonly session = inject(SessionService);
  protected readonly metrics = httpResource<Metrics>(() => `${this.session.apiUrl()}/api/metrics`);
  protected readonly recent = httpResource<ReviewSummary[]>(() => ({
    url: `${this.session.apiUrl()}/api/reviews`,
    params: { limit: '6' },
  }));

  protected readonly trend = httpResource<TrendDay[]>(() => ({
    url: `${this.session.apiUrl()}/api/metrics/trend`, params: { jours: '30' },
  }));
  protected readonly sevSeries: { key: string; label: string; color: string; field: 'critique' | 'haute' | 'moyenne' | 'basse' }[] = [
    { key: 'CRITIQUE', label: GRAVITE_LABEL['CRITIQUE'], color: GRAVITE_COLOR['CRITIQUE'], field: 'critique' },
    { key: 'HAUTE', label: GRAVITE_LABEL['HAUTE'], color: GRAVITE_COLOR['HAUTE'], field: 'haute' },
    { key: 'MOYENNE', label: GRAVITE_LABEL['MOYENNE'], color: GRAVITE_COLOR['MOYENNE'], field: 'moyenne' },
    { key: 'BASSE', label: GRAVITE_LABEL['BASSE'], color: GRAVITE_COLOR['BASSE'], field: 'basse' },
  ];
  protected readonly trendMax = computed(() => niceMax(Math.max(0, ...(this.trend.value() ?? []).map((d) => this.total(d)))));
  protected readonly trendTitle = computed(() => {
    const days = this.trend.value() ?? [];
    const n = this.sumIssues(days);
    if (n === 0) return t('Aucun vrai problème sur 30 jours');
    const crit = days.reduce((a, d) => a + d.critique, 0);
    return t('{n} vrai(s) problème(s) en 30 jours, dont {c} critique(s)', { n, c: crit });
  });
  protected readonly trendAria = computed(() => t('Vrais problèmes par jour et par gravité sur 30 jours. {s}.', { s: this.trendTitle() }));

  protected total(d: TrendDay): number {
    return d.critique + d.haute + d.moyenne + d.basse;
  }

  protected trendPct(n: number): number {
    return this.trendMax() > 0 ? (n / this.trendMax()) * 100 : 0;
  }

  protected sum(days: TrendDay[], k: 'revues' | 'ecartees'): number {
    return days.reduce((a, d) => a + d[k], 0);
  }

  protected sumIssues(days: TrendDay[]): number {
    return days.reduce((a, d) => a + this.total(d), 0);
  }

  protected sumCost(days: TrendDay[]): number {
    return days.reduce((a, d) => a + Number(d.coutUsd), 0);
  }

  protected dayLabel(d: TrendDay): string {
    return t('{j} : {r} revue(s), {c} critique(s), {h} haute(s), {m} moyenne(s), {b} basse(s), {e} fausse(s) alerte(s) écartée(s)',
      { j: d.jour, r: d.revues, c: d.critique, h: d.haute, m: d.moyenne, b: d.basse, e: d.ecartees });
  }

  protected readonly sevSegments = computed(() => {
    const by = this.metrics.value()?.par_gravite ?? {};
    return GRAVITES.map((k) => ({
      key: k,
      label: GRAVITE_LABEL[k],
      color: GRAVITE_COLOR[k],
      count: by[k] ?? 0,
    }));
  });
  protected readonly sevTotal = computed(() => this.sevSegments().reduce((a, s) => a + s.count, 0));
  protected readonly sevAria = computed(
    () =>
      t('Répartition par gravité : ') +
      this.sevSegments()
        .map((s) => `${s.label} ${s.count}`)
        .join(', '),
  );

  protected triage(m: Metrics) {
    return [
      {
        label: t('Vrais problèmes'),
        count: m.vrais_problemes,
        hint: t('Commentés sur la PR, avec correctif.'),
      },
      {
        label: t('À vérifier'),
        count: m.a_verifier,
        hint: t("L'agent manque de contexte : un humain tranche."),
      },
      {
        label: t('Fausses alertes écartées'),
        count: m.faux_positifs,
        hint: t('Résumées dans la revue, sans commentaire en ligne.'),
      },
    ];
  }

  protected pct(n: number, total: number): number {
    return total > 0 ? Math.round((n / total) * 1000) / 10 : 0;
  }

  protected share(n: number, total: number): string {
    return total > 0 ? t('{p} %', { p: Math.round((n / total) * 100) }) : '—';
  }
}

/** Borne haute « ronde » de l'axe (1, 2, 5, 10, 20…), au moins 2 pour qu'un jour à 1 ne remplisse pas tout. */
export function niceMax(v: number): number {
  if (v <= 2) return 2;
  const p = 10 ** Math.floor(Math.log10(v));
  return [1, 2, 5, 10].map((m) => m * p).find((x) => x >= v) ?? 10 * p;
}
