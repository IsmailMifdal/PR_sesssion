import { TPipe, t } from '../i18n/i18n';
import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { httpResource } from '@angular/common/http';
import { DatePipe, DecimalPipe } from '@angular/common';
import { Router, RouterLink } from '@angular/router';
import { ApiService } from '../api.service';
import { ReviewSummary } from '../models';
import { SessionService } from '../session.service';
import { GRAVITES, GRAVITE_LABEL, GraviteBadge } from '../ui/gravite';
import { Icon } from '../ui/icon';

export const PAGE_SIZE = 25;

/** Premier jour (inclus) d'une période de {@code jours} jours se terminant aujourd'hui, au format AAAA-MM-JJ. */
export function periodStart(jours: number, today = new Date()): string {
  const d = new Date(
    Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate() - (jours - 1)),
  );
  return d.toISOString().slice(0, 10);
}

/** Vrai si la touche vient d'un champ de saisie (les raccourcis clavier ne doivent pas l'intercepter). */
export function isTyping(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null;
  return !!el && (el.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(el.tagName));
}

@Component({
  selector: 'app-reviews',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe, RouterLink, DatePipe, DecimalPipe, GraviteBadge, Icon],
  host: { '(document:keydown)': 'onKey($event)' },
  template: `
    <div class="page">
      <div class="page-head">
        <div>
          <h1>{{ 'Revues' | t }}</h1>
          <p>{{ 'Chaque pull request analysée, avec son verdict et son coût.' | t }}</p>
        </div>
        <button type="button" class="btn" [disabled]="exporting()" (click)="exportCsv()">
          <app-icon name="arrowRight" [size]="16" />
          {{ (exporting() ? 'Export…' : 'Exporter (CSV)') | t }}
        </button>
      </div>

      <div class="toolbar">
        <label class="search">
          <app-icon name="filter" [size]="16" />
          <span class="sr">{{ 'Rechercher un dépôt ou une PR' | t }}</span>
          <input
            #search
            class="input"
            type="search"
            [placeholder]="'Dépôt ou n° de PR' | t"
            [value]="q()"
            (input)="onSearch($event)"
            (keydown.escape)="clearSearch()"
            aria-describedby="hint"
          />
          <kbd class="key" aria-hidden="true">/</kbd>
        </label>
        <div class="chips" role="group" [attr.aria-label]="'Période' | t">
          @for (p of periods; track p.value) {
            <button
              type="button"
              class="chip"
              [attr.aria-pressed]="periode() === p.value"
              (click)="setPeriod(p.value)"
            >
              {{ p.label | t }}
            </button>
          }
        </div>
      </div>
      <div class="chips" role="group" [attr.aria-label]="'Filtrer par gravité' | t">
        <button
          type="button"
          class="chip"
          [attr.aria-pressed]="gravite() === ''"
          (click)="setGravite('')"
        >
          {{ 'Toutes gravités' | t }}
        </button>
        @for (g of gravites; track g) {
          <button
            type="button"
            class="chip"
            [attr.aria-pressed]="gravite() === g"
            (click)="setGravite(g)"
          >
            <span [class]="'sev ' + g.toLowerCase()"><i aria-hidden="true"></i></span>{{ label(g) }}
          </button>
        }
      </div>
      <p id="hint" class="muted small">
        {{ 'Raccourci :' | t }} <kbd>/</kbd> {{ 'pour rechercher,' | t }} <kbd>{{ 'Échap' | t }}</kbd> {{ 'pour effacer.' | t }}
      </p>

      <section class="card" aria-live="polite">
        @if (reviews.error()) {
          <p class="empty error" role="alert">{{ 'Chargement impossible ({s}).' | t: { s: status() } }}</p>
        } @else if (reviews.isLoading() && !reviews.hasValue()) {
          <div class="card-body"><div class="skeleton" style="height: 220px"></div></div>
        } @else if (rows().length === 0) {
          <div class="empty">
            <p><strong>{{ 'Aucune revue pour ces filtres.' | t }}</strong></p>
            <p>{{ 'Élargissez la période ou effacez la recherche.' | t }}</p>
          </div>
        } @else {
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>{{ 'Pull request' | t }}</th>
                  <th>{{ 'Gravité max.' | t }}</th>
                  <th>{{ 'Check' | t }}</th>
                  <th class="num">{{ 'Vrais' | t }}</th>
                  <th class="num">{{ 'À vérifier' | t }}</th>
                  <th class="num">{{ 'Écartées' | t }}</th>
                  <th class="num">{{ 'Durée' | t }}</th>
                  <th class="num">{{ 'Coût' | t }}</th>
                  <th>{{ 'Date' | t }}</th>
                </tr>
              </thead>
              <tbody>
                @for (r of rows(); track r.id) {
                  <tr class="link" (click)="open(r.id)">
                    <td>
                      <a [routerLink]="['/console/revues', r.id]" (click)="$event.stopPropagation()"
                        ><strong>{{ r.depot }}</strong> #{{ r.pr }}</a
                      >
                      <div class="muted mono">{{ r.commit.slice(0, 10) }}</div>
                    </td>
                    <td><app-gravite [value]="r.graviteMax" /></td>
                    <td>
                      @if (r.bloquante) {
                        <span class="status fail">{{ 'Bloquante' | t }}</span>
                      } @else {
                        <span class="status ok">{{ 'OK' | t }}</span>
                      }
                    </td>
                    <td class="num">{{ r.vraisProblemes }}</td>
                    <td class="num">{{ r.aVerifier }}</td>
                    <td class="num">{{ r.fauxPositifs }}</td>
                    <td class="num">
                      {{ r.dureeS === null ? '—' : (r.dureeS | number: '1.0-0') + ' s' }}
                    </td>
                    <td class="num">{{ r.coutUsd | number: '1.4-4' }} $</td>
                    <td class="muted nowrap">{{ r.debut | date: 'd MMM, HH:mm' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <nav class="pager" [attr.aria-label]="'Pages de résultats' | t">
            <span class="muted small"
              >{{ 'Revues {a} à {b}' | t: { a: page() * pageSize + 1, b: page() * pageSize + rows().length } }}</span
            >
            <div class="pager-btns">
              <button
                type="button"
                class="btn"
                [disabled]="page() === 0"
                (click)="page.set(page() - 1)"
              >
                <app-icon name="arrowLeft" [size]="16" /> {{ 'Précédentes' | t }}
              </button>
              <button
                type="button"
                class="btn"
                [disabled]="!hasNext()"
                (click)="page.set(page() + 1)"
              >
                {{ 'Suivantes' | t }} <app-icon name="arrowRight" [size]="16" />
              </button>
            </div>
          </nav>
        }
      </section>
      @if (exportError()) {
        <p class="error" role="alert">{{ exportError() }}</p>
      }
    </div>
  `,
  styles: `
    .toolbar {
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 0.75rem;
      flex-wrap: wrap;
    }
    .search {
      position: relative;
      display: flex;
      align-items: center;
      width: min(320px, 100%);
    }
    .search app-icon {
      position: absolute;
      left: 0.7rem;
      color: var(--muted);
    }
    .search .input {
      padding-left: 2.1rem;
      padding-right: 2.2rem;
    }
    .key {
      position: absolute;
      right: 0.55rem;
    }
    kbd {
      font: 600 0.75rem var(--mono);
      padding: 0.05rem 0.4rem;
      border: 1px solid var(--border-strong);
      border-bottom-width: 2px;
      border-radius: 5px;
      background: var(--surface-raised);
      color: var(--text-2);
    }
    .chip .sev {
      gap: 0;
    }
    .sr {
      position: absolute;
      width: 1px;
      height: 1px;
      overflow: hidden;
      clip: rect(0 0 0 0);
    }
    .nowrap {
      white-space: nowrap;
    }
    .small {
      font-size: 0.8rem;
      margin-top: -0.4rem;
    }
    td a {
      color: var(--text);
    }
    .pager {
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 0.75rem;
      flex-wrap: wrap;
      padding: 0.8rem 1.2rem;
      border-top: 1px solid var(--border);
    }
    .pager .small {
      margin: 0;
    }
    .pager-btns {
      display: flex;
      gap: 0.5rem;
    }
    @media (max-width: 600px) {
      .key,
      #hint {
        display: none;
      }
    }
  `,
})
export class ReviewsPage {
  private readonly session = inject(SessionService);
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);
  private readonly searchInput = viewChild<ElementRef<HTMLInputElement>>('search');
  protected readonly gravites = GRAVITES;
  protected readonly pageSize = PAGE_SIZE;
  protected readonly periods = [
    { value: '7', label: '7 jours' },
    { value: '30', label: '30 jours' },
    { value: '90', label: '90 jours' },
    { value: '', label: 'Tout' },
  ];
  protected readonly gravite = signal('');
  protected readonly q = signal('');
  protected readonly periode = signal('30');
  protected readonly page = signal(0);
  protected readonly exporting = signal(false);
  protected readonly exportError = signal('');
  private timer: ReturnType<typeof setTimeout> | undefined;

  /** Filtres communs à la liste et à l'export. */
  private readonly filters = computed(() => {
    const params: Record<string, string> = {};
    if (this.gravite()) params['gravite'] = this.gravite();
    if (this.q().trim()) params['q'] = this.q().trim();
    if (this.periode()) params['depuis'] = periodStart(Number(this.periode()));
    return params;
  });

  /** Une ligne de plus que la page : sa présence indique qu'une page suivante existe. */
  protected readonly reviews = httpResource<ReviewSummary[]>(() => ({
    url: `${this.session.apiUrl()}/api/reviews`,
    params: {
      ...this.filters(),
      limit: String(PAGE_SIZE + 1),
      offset: String(this.page() * PAGE_SIZE),
    },
  }));
  protected readonly rows = computed(() => (this.reviews.value() ?? []).slice(0, PAGE_SIZE));
  protected readonly hasNext = computed(() => (this.reviews.value()?.length ?? 0) > PAGE_SIZE);
  protected readonly status = computed(
    () => (this.reviews.error() as { status?: number } | undefined)?.status ?? '?',
  );

  protected label(g: string): string {
    return GRAVITE_LABEL[g] ?? g;
  }

  protected setGravite(g: string): void {
    this.gravite.set(g);
    this.page.set(0);
  }

  protected setPeriod(p: string): void {
    this.periode.set(p);
    this.page.set(0);
  }

  protected onSearch(e: Event): void {
    const v = (e.target as HTMLInputElement).value;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.q.set(v);
      this.page.set(0);
    }, 300);
  }

  protected clearSearch(): void {
    clearTimeout(this.timer);
    const input = this.searchInput()?.nativeElement;
    if (input) input.value = '';
    this.q.set('');
    this.page.set(0);
  }

  /** « / » place le curseur dans la recherche (sauf pendant une saisie). */
  protected onKey(e: KeyboardEvent): void {
    if (e.key === '/' && !e.ctrlKey && !e.metaKey && !e.altKey && !isTyping(e.target)) {
      e.preventDefault();
      this.searchInput()?.nativeElement.focus();
    }
  }

  protected exportCsv(): void {
    this.exporting.set(true);
    this.exportError.set('');
    this.api.exportReviews(this.filters()).subscribe({
      next: (blob) => {
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = t('pr-sentinel-revues.csv');
        a.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
        this.exporting.set(false);
      },
      error: () => {
        this.exporting.set(false);
        this.exportError.set(t('Export impossible pour le moment. Réessayez.'));
      },
    });
  }

  protected open(id: number): void {
    void this.router.navigate(['/console/revues', id]);
  }
}
