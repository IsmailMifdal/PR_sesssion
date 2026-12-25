import { CheckBadge } from '../ui/check-badge';
import { TPipe, t } from '../i18n/i18n';
import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, computed, effect, inject, input, signal } from '@angular/core';
import { HttpErrorResponse, httpResource } from '@angular/common/http';
import { Observable } from 'rxjs';
import { DatePipe, DecimalPipe, PercentPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { AlertException, FindingView, ReviewDetail } from '../models';
import { SessionService } from '../session.service';
import { GraviteBadge } from '../ui/gravite';
import { DismissForm, Dismissal } from '../ui/dismiss-form';
import { Icon } from '../ui/icon';
import { MOTIFS, actionError } from '../ui/motif';
import { DEMO_REVIEW } from './demo';
import { ApiService } from '../api.service';
import { isTyping } from './reviews.page';

const DECISION: Record<string, { label: string; cls: string }> = {
  VRAI_PROBLEME: { label: t('Vrai problème'), cls: 'd-issue' },
  A_VERIFIER: { label: t('À vérifier'), cls: 'd-check' },
  FAUX_POSITIF: { label: t('Fausse alerte'), cls: 'd-fp' },
};

@Component({
  selector: 'app-review-detail',
  host: { '(document:keydown)': 'onKey($event)' },
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe, RouterLink, DecimalPipe, PercentPipe, DatePipe, GraviteBadge, CheckBadge, Icon, DismissForm],
  template: `
    <div class="page">
      @if (!standalone()) {
        <a routerLink="/console/revues" class="back"><app-icon name="arrowLeft" [size]="16" /> {{ 'Revues' | t }}</a>
      }

      @if (demo()) {
        <div class="demo-note" role="note"><app-icon name="spark" [size]="16" /> {{ 'Exemple de revue, avec des données fictives : voici ce que PR Sentinel publie sur une pull request. Essayez d’écarter une alerte : rien n’est envoyé.' | t }}</div>
      }
      @if (failed()) {
        <div class="card empty error" role="alert">{{ 'Revue introuvable.' | t }}</div>
      } @else if (data(); as d) {
        <div class="page-head">
          <div>
            <h1>{{ d.revue.depot }} <span class="muted">#{{ d.revue.pr }}</span></h1>
            <p class="meta"><span class="mono">{{ d.revue.commit.slice(0, 12) }}</span> · {{ d.revue.debut | date: 'd MMMM y, HH:mm' }}
              · {{ statut(d.revue.statut) }}</p>
          </div>
          <div class="head-actions">
            @if (d.checkEnAttente) { <span class="status wait">{{ 'Check en cours de mise à jour…' | t }}</span> }
            @else { <app-check [review]="d.revue" /> }
            @if (!demo()) {
              @if (d.peutAgir && !d.plusRecente) {
                <button type="button" class="btn" [disabled]="d.enCours || rerunning()" (click)="rerun(d.revue.id)">
                  <app-icon name="scan" [size]="15" /> {{ (d.enCours ? 'Analyse en cours…' : 'Relancer l’analyse') | t }}</button>
              }
              <a class="btn" [href]="prUrl(d.revue.depot, d.revue.pr)" target="_blank" rel="noopener noreferrer">
                {{ 'Voir sur GitHub' | t }} <app-icon name="external" [size]="15" /></a>
            }
          </div>
        </div>

        @if (actionError()) { <p class="error" role="alert">{{ actionError() | t }}</p> }
        @if (d.plusRecente; as next) {
          <div class="info" role="status"><app-icon name="clock" [size]="16" /> {{ 'Cette pull request a été analysée depuis.' | t }}
            <a [routerLink]="['/console/revues', next]">{{ 'Voir la dernière revue' | t }}</a></div>
        }
        @if (reason(d); as why) {
          <div class="banner" role="status"><app-icon name="alert" />
            <div><strong>{{ headline(d) | t }}</strong>
              <p>{{ why | t }}</p></div></div>
        }

        <div class="card strip">
          <div><span class="label">{{ 'Alertes' | t }}</span><span class="v">{{ d.revue.alertes }}</span></div>
          <div><span class="label">{{ 'Vrais problèmes' | t }}</span><span class="v">{{ d.revue.vraisProblemes }}</span></div>
          <div><span class="label">{{ 'À vérifier' | t }}</span><span class="v">{{ d.revue.aVerifier }}</span></div>
          <div><span class="label">{{ 'Écartées' | t }}</span><span class="v">{{ d.revue.fauxPositifs }}</span></div>
          <div><span class="label">{{ 'Durée' | t }}</span><span class="v">{{ d.revue.dureeS === null ? '—' : (d.revue.dureeS | number: '1.0-0') + ' s' }}</span></div>
          <div><span class="label">{{ 'Coût' | t }}</span><span class="v">{{ d.revue.coutUsd | number: '1.4-4' }} $</span>
            <span class="muted small">{{ '{n} jetons' | t: { n: (d.revue.tokens | number) ?? '0' } }}</span></div>
        </div>

        <div class="chips" role="group" [attr.aria-label]="'Filtrer les alertes' | t">
          @for (f of filters; track f.value) {
            <button type="button" class="chip" [attr.aria-pressed]="filter() === f.value" (click)="filter.set(f.value)">
              {{ f.label | t }} <span class="count">{{ count(d.alertes, f.value) }}</span></button>
          }
        </div>

        <p class="muted keys">{{ 'Raccourcis :' | t }} <kbd>j</kbd> {{ 'alerte suivante,' | t }} <kbd>k</kbd> {{ 'alerte précédente.' | t }}</p>
        <div class="findings">
          @for (a of visible(); track a.id) {
            <article [attr.data-id]="a.id" [class]="'card finding ' + sevClass(a) + (exceptionOf(a) ? ' dismissed' : '')" tabindex="-1" [attr.data-i]="$index"
                     [attr.aria-label]="'Alerte {i} sur {n}' | t: { i: $index + 1, n: visible().length }">
              <header>
                <div class="f-title">
                  <app-gravite [value]="a.verdict?.gravite ?? null" />
                  <span [class]="'decision ' + decision(a).cls">{{ decision(a).label }}</span>
                  @if (exceptionOf(a)) { <span class="decision d-human">{{ 'Écartée par l’équipe' | t }}</span> }
                </div>
                @if (!demo() && lineUrl(d.revue.depot, d.revue.commit, a.fichier, a.ligne); as url) {
                  <a class="mono loc" [href]="url" target="_blank" rel="noopener noreferrer"
                     [title]="'Ouvrir cette ligne sur GitHub, au commit analysé' | t">{{ a.fichier }}{{ a.ligne ? ':' + a.ligne : '' }}
                    <app-icon name="external" [size]="13" /></a>
                } @else {
                  <span class="mono loc">{{ a.fichier }}{{ a.ligne ? ':' + a.ligne : '' }}</span>
                }
              </header>
              @if (exceptionOf(a); as x) {
                <div class="exc">
                  <p><strong>{{ motifs[x.motif] | t }}</strong> · {{ x.commentaire }}</p>
                  <p class="muted small">{{ x.auteur ?? ('compte supprimé' | t) }}, {{ x.date | date: 'd MMM y' }}
                    @if (x.expireLe) { · {{ 'à réexaminer le {d}' | t: { d: (x.expireLe | date: 'd MMM y') ?? '' } }} }
                    @if (d.peutAgir) { · <button type="button" class="linkbtn" [disabled]="busy() === a.id" (click)="restore(a, x.id)">{{ 'Rétablir l’alerte' | t }}</button> }</p>
                </div>
              }
              <p class="rule muted"><span class="mono">{{ a.outil }}</span> · <span class="mono">{{ a.regle }}</span> · {{ 'sévérité outil {s}' | t: { s: a.graviteOutil } }}</p>
              @if (a.verdict; as v) {
                <p class="expl">{{ v.explication }}</p>
                @if (v.correctif) {
                  <div class="fix">
                    <div class="fix-head">
                      <span class="fix-label"><app-icon name="code" [size]="15" /> {{ 'Correctif proposé' | t }}</span>
                      <button type="button" class="btn ghost copy" (click)="copy(a.id, v.correctif)">
                        <app-icon [name]="copied() === a.id ? 'check' : 'code'" [size]="14" />
                        {{ (copied() === a.id ? 'Copié' : 'Copier') | t }}</button>
                    </div>
                    <pre class="code"><code>{{ v.correctif }}</code></pre>
                  </div>
                }
                <footer>
                  <div class="conf">
                    <span class="muted small">{{ 'Confiance' | t }}</span>
                    <div class="meter" role="img" [attr.aria-label]="('Confiance' | t) + ' ' + (v.confiance | percent: '1.0-0')">
                      <span [style.width.%]="v.confiance * 100"></span></div>
                    <strong class="small">{{ v.confiance | percent: '1.0-0' }}</strong>
                  </div>
                  <span class="muted small mono">{{ v.modele }}</span>
                </footer>
                <div class="rate">
                  <span class="small text-2">{{ 'Ce verdict est-il juste ?' | t }}</span>
                  <button type="button" class="thumb" [attr.aria-pressed]="avis(a) === true" (click)="rate(a, true)"
                          [attr.aria-label]="'Verdict juste' | t">👍</button>
                  <button type="button" class="thumb" [attr.aria-pressed]="avis(a) === false" (click)="rate(a, false)"
                          [attr.aria-label]="'Verdict faux' | t">👎</button>
                  @if (saved()[a.id]) { <span class="small muted" role="status">{{ saved()[a.id] }}</span> }
                </div>
                @if (avis(a) === false && commenting() === a.id) {
                  <form class="why" (submit)="sendComment(a, $event)">
                    <label class="small text-2" [for]="'why-' + a.id">{{ "Qu'est-ce qui est faux ? (facultatif, aide à améliorer l'agent)" | t }}</label>
                    <textarea class="input" [id]="'why-' + a.id" rows="2" maxlength="500"
                              [placeholder]="'Ex. : l’entrée est déjà validée par le contrôleur.' | t"
                              [value]="draft()" (input)="draft.set(value($event))"></textarea>
                    <div class="why-actions">
                      <button type="submit" class="btn">{{ 'Envoyer' | t }}</button>
                      <button type="button" class="btn ghost" (click)="commenting.set(null)">{{ 'Plus tard' | t }}</button>
                    </div>
                  </form>
                }
              } @else {
                <p class="expl">{{ a.message }}</p>
                <p class="muted small">{{ 'Alerte non triée (agent inactif, plafond ou budget atteint) : elle compte comme bloquante si l’outil la juge grave.' | t }}</p>
              }
              @if (canDismiss(a, d.peutAgir)) {
                @if (dismissing() === a.id) {
                  <app-dismiss-form [findingId]="a.id" [demo]="demo()" (done)="dismissed(a, $event)" (cancelled)="cancelDismiss(a)" />
                } @else if (a.ecartable) {
                  <button type="button" class="btn small-btn open-dismiss" (click)="dismissing.set(a.id)">
                    <app-icon name="filter" [size]="14" /> {{ 'Écarter cette alerte' | t }}</button>
                } @else {
                  <p class="muted small">{{ 'Cette alerte ne peut pas être écartée : le code signalé n’a pas pu être relu, ou cette revue date d’une version antérieure. Relancez l’analyse pour réessayer.' | t }}</p>
                }
              }
            </article>
          } @empty {
            <div class="card empty">{{ 'Aucune alerte dans cette catégorie.' | t }}</div>
          }
        </div>
      } @else {
        <div class="skeleton" style="height: 60px"></div>
        <div class="skeleton" style="height: 240px"></div>
      }
    </div>
  `,
  styles: `
    .back { display: inline-flex; align-items: center; gap: .35rem; color: var(--text-2); font-size: .88rem; width: fit-content; }
    .demo-note { display: flex; align-items: center; gap: .5rem; padding: .7rem 1rem; border-radius: var(--radius);
      background: var(--accent-soft); font-size: .88rem; }
    .demo-note app-icon { color: var(--accent); }
    .meta { color: var(--muted); font-size: .86rem; }
    .head-actions { display: flex; align-items: center; gap: .75rem; flex-wrap: wrap; }
    .banner { display: flex; align-items: center; gap: .6rem; padding: .8rem 1rem; border-radius: var(--radius);
      background: var(--critical-soft); border: 1px solid color-mix(in srgb, var(--critical) 35%, transparent); font-size: .9rem; }
    .banner app-icon { color: var(--critical); }
    .strip { display: grid; grid-template-columns: repeat(auto-fit, minmax(120px, 1fr)); }
    .strip > div { padding: .9rem 1.1rem; display: grid; gap: .15rem; border-right: 1px solid var(--border); }
    .strip > div:last-child { border-right: 0; }
    .label { font-size: .78rem; color: var(--text-2); }
    .v { font-size: 1.25rem; font-weight: 620; font-variant-numeric: tabular-nums; }
    .small { font-size: .78rem; }
    .count { font-variant-numeric: tabular-nums; color: var(--muted); font-size: .75rem; }
    .findings { display: grid; gap: .85rem; }
    .finding { padding: 1.1rem 1.2rem; display: grid; gap: .6rem; border-left: 3px solid var(--border-strong); }
    .finding.s-critique { border-left-color: var(--critical); }
    .finding.s-haute { border-left-color: var(--serious); }
    .finding.s-moyenne { border-left-color: var(--warning); }
    .finding.s-fp { opacity: .85; }
    header { display: flex; justify-content: space-between; align-items: center; gap: .5rem 1rem; flex-wrap: wrap; }
    .f-title { display: flex; align-items: center; gap: .75rem; }
    .decision { font-size: .76rem; font-weight: 600; padding: .12rem .5rem; border-radius: 5px; border: 1px solid var(--border); }
    .d-issue { background: var(--critical-soft); border-color: transparent; }
    .d-check { background: color-mix(in srgb, var(--warning) 18%, transparent); border-color: transparent; }
    .d-fp { color: var(--text-2); }
    .loc { font-size: .8rem; color: var(--text-2); overflow-wrap: anywhere; }
    .rule { font-size: .78rem; overflow-wrap: anywhere; }
    .expl { line-height: 1.6; }
    .fix { display: grid; gap: .4rem; }
    .fix-head { display: flex; justify-content: space-between; align-items: center; gap: .5rem; }
    .copy { height: 28px; font-size: .78rem; padding: 0 .55rem; }
    a.loc { display: inline-flex; align-items: center; gap: .3rem; color: var(--text-2); }
    a.loc:hover { color: var(--accent); }
    .finding:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
    .keys { font-size: .8rem; }
    .keys kbd { font: 600 .75rem var(--mono); padding: .05rem .4rem; border: 1px solid var(--border-strong); border-bottom-width: 2px;
      border-radius: 5px; background: var(--surface-raised); }
    @media (max-width: 600px) { .keys { display: none; } }
    .fix-label { display: inline-flex; align-items: center; gap: .35rem; font-size: .8rem; font-weight: 560; color: var(--text-2); }
    .rate { display: flex; align-items: center; gap: .4rem; flex-wrap: wrap; border-top: 1px solid var(--border);
      padding-top: .7rem; }
    .thumb { width: 34px; height: 30px; border-radius: 7px; border: 1px solid var(--border); background: var(--surface);
      cursor: pointer; font-size: .95rem; filter: grayscale(1); opacity: .75; }
    .thumb:hover { opacity: 1; filter: none; }
    .thumb[aria-pressed="true"] { filter: none; opacity: 1; background: var(--accent-soft); border-color: var(--accent); }
    .why { display: grid; gap: .45rem; }
    .why textarea { height: auto; padding: .55rem .75rem; resize: vertical; }
    .why-actions { display: flex; gap: .5rem; }
    footer { display: flex; justify-content: space-between; align-items: center; gap: 1rem; flex-wrap: wrap; padding-top: .2rem; }
    .conf { display: flex; align-items: center; gap: .6rem; }
    .conf .meter { width: 120px; }
    .banner { align-items: flex-start; }
    .banner app-icon { margin-top: .1rem; }
    .banner p { color: var(--text-2); margin-top: .15rem; }
    .info { display: flex; align-items: center; gap: .5rem; padding: .7rem 1rem; border-radius: var(--radius);
      background: var(--accent-soft); font-size: .9rem; flex-wrap: wrap; }
    .status.wait { background: var(--accent-soft); }
    .finding.dismissed { border-left-color: var(--border-strong); }
    .finding.dismissed > .expl, .finding.dismissed > .fix, .finding.dismissed > footer { opacity: .65; }
    .d-human { background: var(--good-soft); border-color: transparent; }
    .exc { padding: .65rem .85rem; border-radius: 8px; background: var(--surface-sunken); display: grid; gap: .2rem; font-size: .9rem; }
    .linkbtn { background: none; border: 0; padding: 0; font: inherit; color: var(--accent); cursor: pointer; }
    .linkbtn:hover { text-decoration: underline; }
    .small-btn { height: 32px; font-size: .84rem; width: fit-content; }
    @media (max-width: 600px) { .strip > div { border-right: 0; border-bottom: 1px solid var(--border); } }
  `,
})
export class ReviewDetailPage {
  private readonly session = inject(SessionService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  readonly id = input.required<string>();
  /** Affichée hors de la console (exemple public) : pas de lien vers la liste des revues. */
  readonly standalone = input(false);
  protected readonly filters = [
    { value: 'TOUT', label: 'Toutes' },
    { value: 'CRITIQUE', label: 'Critiques' },
    { value: 'VRAI_PROBLEME', label: 'Vrais problèmes' },
    { value: 'A_VERIFIER', label: 'À vérifier' },
    { value: 'FAUX_POSITIF', label: 'Écartées par l’agent' },
    { value: 'EXCEPTION', label: 'Écartées par l’équipe' },
  ];
  protected readonly filter = signal('TOUT');

  protected readonly detail = httpResource<ReviewDetail>(() => {
    const id = Number(this.id());
    return Number.isInteger(id) && id > 0 ? `${this.session.apiUrl()}/api/reviews/${id}` : undefined;
  });

  private readonly api = inject(ApiService);
  /** Avis modifiés dans cette page (priment sur ceux chargés avec la revue). */
  private readonly localAvis = signal<Record<number, boolean | null>>({});
  protected readonly saved = signal<Record<number, string>>({});
  protected readonly commenting = signal<number | null>(null);
  protected readonly draft = signal('');
  protected readonly demo = computed(() => this.id() === 'demo');
  protected readonly data = computed(() => (this.demo() ? this.demoData() : this.detail.value()));
  private readonly demoData = computed<ReviewDetail>(() => {
    const open = DEMO_REVIEW.alertes.filter((a) => a.verdict?.decision === 'VRAI_PROBLEME' && !this.demoExceptions()[a.id]);
    return { ...DEMO_REVIEW, revue: { ...DEMO_REVIEW.revue, vraisProblemes: open.length,
      bloquante: open.some((a) => a.verdict?.gravite === 'CRITIQUE') } };
  });
  protected readonly failed = computed(() => !this.demo() && !!this.detail.error());
  protected readonly visible = computed(() => this.pick(this.data()?.alertes ?? [], this.filter()));

  protected count(all: FindingView[], f: string): number {
    return this.pick(all, f).length;
  }

  private pick(all: FindingView[], f: string): FindingView[] {
    return select(all.map((a) => ({ ...a, exception: this.exceptionOf(a) })), f);
  }

  // --- Décisions humaines et relance ------------------------------------------------------------------

  protected readonly motifs = MOTIFS;
  protected readonly dismissing = signal<number | null>(null);
  protected readonly busy = signal<number | null>(null);
  protected readonly rerunning = signal(false);
  protected readonly actionError = signal('');
  /** Exemple public : décisions gardées dans la page, jamais envoyées. */
  private readonly demoExceptions = signal<Record<number, AlertException>>({});

  constructor() {
    // Le check est recalculé par le worker, et une relance prend une dizaine de secondes : on relit la revue tant
    // que quelque chose est en cours, avec un délai croissant (au plus une dizaine de minutes).
    let tries = 0;
    effect((onCleanup) => {
      const d = this.demo() ? undefined : this.data();
      if (!d?.enCours && !d?.checkEnAttente) {
        tries = 0;
        return;
      }
      if (tries >= 40) return;
      const timer = setTimeout(() => this.detail.reload(), Math.min(2000 + 500 * tries++, 20_000));
      onCleanup(() => clearTimeout(timer));
    });
  }

  protected exceptionOf(a: FindingView): AlertException | null {
    return this.demoExceptions()[a.id] ?? a.exception ?? null;
  }

  /** Une fausse alerte déjà écartée par l'agent n'a pas besoin de l'être une seconde fois. */
  protected canDismiss(a: FindingView, allowed: boolean | undefined): boolean {
    return !!allowed && !this.exceptionOf(a) && a.verdict?.decision !== 'FAUX_POSITIF';
  }

  /** Titre du bandeau : le verdict de cette PR, sauf s'il contredirait le check (bloqué ou neutralisé par une autre PR). */
  protected headline(d: ReviewDetail): string {
    const { statut, check, bloquante, vraisProblemes, aVerifier } = d.revue;
    if (statut === 'TERMINEE' && !bloquante) {
      if (check === 'failure') return 'Check en échec';
      if (vraisProblemes + aVerifier === 0) return 'Check non bloquant';
    }
    return d.conclusion ?? 'Check en échec';
  }

  /** Ce qu'il faut savoir quand le check n'est pas vert, et quoi faire ; null s'il n'y a rien à expliquer. */
  protected reason(d: ReviewDetail): string | null {
    if (d.checkEnAttente || d.enCours) return null;
    const { statut, check, bloquante } = d.revue;
    if (statut === 'ECHEC' && check === 'neutral') return 'Le code n’a pas été vérifié. Relancez l’analyse.';
    if (statut === 'ECHEC') return 'Le code n’a pas été vérifié, et la fusion n’est pas autorisée par défaut. Relancez l’analyse.';
    if (bloquante) {
      return d.peutAgir ? 'La fusion est bloquée. Corrigez le code, ou écartez l’alerte si l’agent se trompe.'
        : 'La fusion est bloquée tant que le code n’est pas corrigé, ou qu’une personne ayant le droit d’écriture n’a pas écarté l’alerte.';
    }
    if (check === 'failure') return 'Une autre pull request, ou une revue précédente du même commit, bloque la fusion : un check GitHub est commun à tout le commit.';
    if (statut === 'IGNOREE') return 'Cette pull request n’a pas été analysée. L’absence d’alerte n’est pas un feu vert.';
    if (check === 'neutral') return 'Ce résultat ne bloque pas la fusion : le dépôt, ou une autre pull request du même commit, est en mode observation ou n’a pas été analysé.';
    return null;
  }

  /** Le formulaire disparaît avec le focus : on le rend à l'élément voulu de l'alerte, pour le clavier et le lecteur d'écran. */
  private focusIn(a: FindingView, selector: string): void {
    afterNextRender(() => {
      const card = this.host.nativeElement.querySelector<HTMLElement>(`[data-id="${a.id}"]`);
      (card?.querySelector<HTMLElement>(selector) ?? card)?.focus();
    }, { injector: this.injector });
  }

  protected cancelDismiss(a: FindingView): void {
    this.dismissing.set(null);
    this.focusIn(a, '.open-dismiss');
  }

  protected dismissed(a: FindingView, d: Dismissal): void {
    this.dismissing.set(null);
    this.focusIn(a, '.open-dismiss');
    if (this.demo()) {
      const date = new Date();
      this.demoExceptions.update((m) => ({ ...m, [a.id]: { id: a.id, ...d, auteur: t('vous'), date: date.toISOString(),
        expireLe: d.motif === 'RISQUE_ACCEPTE' ? new Date(date.getTime() + 90 * 864e5).toISOString() : null } }));
      return;
    }
    this.detail.reload();
  }

  protected restore(a: FindingView, exceptionId: number): void {
    if (this.demo()) {
      this.demoExceptions.update(({ [a.id]: _, ...rest }) => rest);
      return;
    }
    this.busy.set(a.id);
    this.run(this.api.restore(exceptionId), () => this.busy.set(null));
  }

  protected rerun(reviewId: number): void {
    this.rerunning.set(true);
    this.run(this.api.rerun(reviewId), () => this.rerunning.set(false));
  }

  private run(action: Observable<void>, settled: () => void): void {
    this.actionError.set('');
    action.subscribe({
      next: () => {
        settled();
        this.detail.reload();
      },
      error: (err: HttpErrorResponse) => {
        settled();
        this.actionError.set(actionError((err.error as { erreur?: string } | null)?.erreur));
      },
    });
  }

  protected decision(a: FindingView) {
    return DECISION[a.verdict?.decision ?? ''] ?? { label: t('Non triée'), cls: 'd-check' };
  }

  protected sevClass(a: FindingView): string {
    if (a.verdict?.decision === 'FAUX_POSITIF') return 's-fp';
    return 's-' + (a.verdict?.gravite ?? 'basse').toLowerCase();
  }

  protected statut(s: string): string {
    return t(({ TERMINEE: 'Terminée', EN_COURS: 'En cours', ECHEC: 'En échec', IGNOREE: 'Non analysée' } as Record<string, string>)[s] ?? s.toLowerCase());
  }

  protected avis(a: FindingView): boolean | null {
    const local = this.localAvis();
    return a.id in local ? local[a.id] : (a.monAvis ?? null);
  }

  /** Un second clic sur le même pouce retire l'avis. */
  protected rate(a: FindingView, utile: boolean): void {
    const next = this.avis(a) === utile ? null : utile;
    const previous = this.avis(a);
    this.localAvis.update((m) => ({ ...m, [a.id]: next }));
    this.commenting.set(next === false ? a.id : null);
    this.draft.set('');
    if (this.demo()) {
      this.note(a.id, next === null ? '' : t('Merci (exemple : rien n’est enregistré)'));
      return;
    }
    const call = next === null ? this.api.withdrawFeedback(a.id) : this.api.feedback(a.id, next);
    call.subscribe({
      next: () => this.note(a.id, t(next === null ? 'Avis retiré' : 'Merci pour votre retour')),
      error: () => {
        this.localAvis.update((m) => ({ ...m, [a.id]: previous }));
        this.note(a.id, t('Échec de l’envoi, réessayez'));
      },
    });
  }

  protected sendComment(a: FindingView, e: Event): void {
    e.preventDefault();
    const text = this.draft().trim();
    this.commenting.set(null);
    if (!text || this.demo()) return;
    this.api.feedback(a.id, false, text).subscribe({
      next: () => this.note(a.id, t('Commentaire envoyé, merci')),
      error: () => this.note(a.id, t('Échec de l’envoi, réessayez')),
    });
  }

  protected value(e: Event): string {
    return (e.target as HTMLTextAreaElement).value;
  }

  private note(id: number, msg: string): void {
    this.saved.update((m) => ({ ...m, [id]: msg }));
  }

  protected readonly copied = signal<number | null>(null);
  private cursor = -1;

  /** Lien vers la ligne au commit analysé : le code reste chez GitHub, lu avec les droits de la personne. */
  protected lineUrl(depot: string, commit: string, fichier: string, ligne: number | null): string | null {
    return githubLineUrl(depot, commit, fichier, ligne);
  }

  protected copy(id: number, text: string): void {
    void navigator.clipboard?.writeText(text).then(() => {
      this.copied.set(id);
      setTimeout(() => this.copied.set(null), 2000);
    });
  }

  /** j / k : alerte suivante / précédente (hors saisie). */
  protected onKey(e: KeyboardEvent): void {
    if ((e.key !== 'j' && e.key !== 'k') || e.ctrlKey || e.metaKey || e.altKey || isTyping(e.target)) return;
    const cards = Array.from(document.querySelectorAll<HTMLElement>('article.finding'));
    if (cards.length === 0) return;
    e.preventDefault();
    const current = cards.findIndex((c) => c === document.activeElement);
    const from = current >= 0 ? current : this.cursor;
    this.cursor = Math.max(0, Math.min(cards.length - 1, e.key === 'j' ? from + 1 : from - 1));
    cards[this.cursor].focus();
    cards[this.cursor].scrollIntoView({ block: 'center', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' });
  }

  protected prUrl(depot: string, pr: number): string | null {
    return /^[\w.-]+\/[\w.-]+$/.test(depot) ? `https://github.com/${depot}/pull/${pr}` : null;
  }
}

function select(all: FindingView[], f: string): FindingView[] {
  if (f === 'TOUT') return all;
  if (f === 'EXCEPTION') return all.filter((a) => a.exception);
  all = all.filter((a) => !a.exception); // une alerte écartée par l'équipe ne compte plus dans les autres filtres
  if (f === 'CRITIQUE') return all.filter((a) => a.verdict?.gravite === 'CRITIQUE' && a.verdict.decision !== 'FAUX_POSITIF');
  return all.filter((a) => a.verdict?.decision === f);
}

/** URL GitHub d'une ligne à un commit précis ; {@code null} si une donnée n'a pas la forme attendue. */
export function githubLineUrl(depot: string, commit: string, fichier: string, ligne: number | null): string | null {
  if (!/^[\w.-]+\/[\w.-]+$/.test(depot) || !/^[0-9a-f]{40}$/.test(commit) || !fichier || fichier.includes('..')) return null;
  const path = fichier.replace(/^\/+/, '').split('/').map(encodeURIComponent).join('/');
  return `https://github.com/${depot}/blob/${commit}/${path}` + (ligne && ligne > 0 ? `#L${ligne}` : '');
}
