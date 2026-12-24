import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse, httpResource } from '@angular/common/http';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService } from '../api.service';
import { ExceptionRow } from '../models';
import { SessionService } from '../session.service';
import { TPipe } from '../i18n/i18n';
import { MOTIFS, actionError } from '../ui/motif';

/** Alertes écartées par l'équipe : qui a décidé quoi, pourquoi, et jusqu'à quand. */
@Component({
  selector: 'app-exceptions',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DatePipe, RouterLink, TPipe],
  template: `
    <div class="page">
      <div class="page-head">
        <div>
          <h1>{{ 'Exceptions' | t }}</h1>
          <p>{{ 'Les alertes que votre équipe a écartées. Elles ne bloquent plus la fusion tant que le code concerné ne change pas.' | t }}</p>
        </div>
      </div>

      @if (counts().total > 0) {
        <div class="chips" role="group" [attr.aria-label]="'Filtrer les exceptions' | t">
          @for (f of filters; track f.value) {
            <button type="button" class="chip" [attr.aria-pressed]="filter() === f.value" (click)="filter.set(f.value)">
              {{ f.label | t }} <span class="count">{{ count(f.value) }}</span></button>
          }
        </div>
      }
      @if (error()) { <p class="error" role="alert">{{ error() | t }}</p> }

      <section class="card" aria-live="polite">
        @if (rows.error()) {
          <p class="empty error" role="alert">{{ 'Chargement impossible. Réessayez dans un instant.' | t }}</p>
        } @else if (rows.isLoading() && !rows.hasValue()) {
          <div class="card-body"><div class="skeleton" style="height: 180px"></div></div>
        } @else if (counts().total === 0) {
          <div class="empty">
            <p><strong>{{ 'Aucune alerte écartée.' | t }}</strong></p>
            <p>{{ 'Si l’agent se trompe, ouvrez la revue et choisissez « Écarter cette alerte » : la fusion se débloque et la décision est gardée ici.' | t }}</p>
          </div>
        } @else {
          <ul>
            @for (x of visible(); track x.id) {
              <li [class.off]="x.expiree">
                <div class="main">
                  <p class="top">
                    <span class="motif">{{ labels[x.motif] | t }}</span>
                    @if (x.expiree) {
                      <span class="due over">{{ 'Expirée le {d} : l’alerte compte à nouveau' | t: { d: (x.expireLe | date: 'd MMM y') ?? '' } }}</span>
                    } @else if (x.expireLe) {
                      <span class="due">{{ 'Jusqu’au {d}' | t: { d: (x.expireLe | date: 'd MMM y') ?? '' } }}</span>
                    }
                  </p>
                  <p class="why">{{ x.commentaire }}</p>
                  <p class="where"><span class="mono">{{ x.fichier }}{{ x.ligne ? ':' + x.ligne : '' }}</span> · <span class="mono">{{ rule(x.regle) }}</span></p>
                  <p class="muted small">{{ x.depot }} · {{ x.auteur ?? ('compte supprimé' | t) }} · <time [attr.datetime]="x.date">{{ x.date | date: 'd MMM y, HH:mm' }}</time></p>
                </div>
                <div class="acts">
                  @if (x.derniereRevue) {
                    <a class="btn ghost" [routerLink]="['/console/revues', x.derniereRevue]">{{ 'Voir la revue' | t }}</a>
                  }
                  @if (x.peutAgir) {
                    <button type="button" class="btn" [disabled]="busy() === x.id" (click)="restore(x)">
                      {{ (x.expiree ? 'Supprimer' : 'Rétablir l’alerte') | t }}</button>
                  }
                </div>
              </li>
            } @empty {
              <li class="none muted">{{ 'Aucune exception de ce type.' | t }}</li>
            }
          </ul>
        }
      </section>
    </div>
  `,
  styles: `
    .count { font-variant-numeric: tabular-nums; color: var(--muted); font-size: .75rem; }
    ul { list-style: none; margin: 0; padding: 0; }
    li { display: flex; justify-content: space-between; gap: 1rem; padding: 1rem 1.2rem; align-items: flex-start; }
    li + li { border-top: 1px solid var(--border); }
    .main { display: grid; gap: .3rem; min-width: 0; }
    .top { display: flex; align-items: center; gap: .6rem; flex-wrap: wrap; }
    .motif { font-size: .78rem; font-weight: 600; padding: .12rem .5rem; border-radius: 5px; border: 1px solid var(--border-strong); }
    .due { font-size: .8rem; color: var(--text-2); }
    .due.over { color: var(--critical); font-weight: 560; }
    .why { max-width: 70ch; }
    .off .why, .off .where { color: var(--text-2); }
    .where { font-size: .82rem; color: var(--text-2); overflow-wrap: anywhere; }
    .small { font-size: .8rem; }
    .acts { display: flex; gap: .4rem; flex: none; flex-wrap: wrap; justify-content: flex-end; }
    .none { justify-content: center; }
    @media (max-width: 700px) { li { flex-direction: column; } .acts { justify-content: flex-start; } }
  `,
})
export class ExceptionsPage {
  private readonly session = inject(SessionService);
  private readonly api = inject(ApiService);
  protected readonly labels = MOTIFS;
  protected readonly filters = [
    { value: 'TOUT', label: 'Toutes' },
    { value: 'FAUX_POSITIF', label: 'Faux positif' },
    { value: 'CODE_DE_TEST', label: 'Code de test' },
    { value: 'RISQUE_ACCEPTE', label: 'Risque accepté' },
    { value: 'EXPIREE', label: 'Expirées' },
  ];
  protected readonly filter = signal('TOUT');
  protected readonly busy = signal<number | null>(null);
  protected readonly error = signal('');
  protected readonly rows = httpResource<ExceptionRow[]>(() => `${this.session.apiUrl()}/api/exceptions`);
  private readonly all = computed(() => (this.rows.hasValue() ? (this.rows.value() ?? []) : []));
  protected readonly counts = computed(() => ({ total: this.all().length }));
  protected readonly visible = computed(() => this.select(this.filter()));

  private select(f: string): ExceptionRow[] {
    return this.all().filter((x) => f === 'TOUT' || (f === 'EXPIREE' ? x.expiree : x.motif === f));
  }

  protected count(f: string): number {
    return this.select(f).length;
  }

  /** Les règles Semgrep sont des chemins : seule la fin est parlante. */
  protected rule(r: string): string {
    return r.split('.').at(-1) || r;
  }

  protected restore(x: ExceptionRow): void {
    this.busy.set(x.id);
    this.error.set('');
    this.api.restore(x.id).subscribe({
      next: () => {
        this.busy.set(null);
        this.rows.reload();
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(null);
        this.error.set(actionError((err.error as { erreur?: string } | null)?.erreur));
      },
    });
  }
}
