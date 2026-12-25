import { ChangeDetectionStrategy, Component, ElementRef, afterNextRender, inject, input, output, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ApiService } from '../api.service';
import { Motif } from '../models';
import { TPipe } from '../i18n/i18n';
import { MOTIFS, MOTIF_CHOICES, actionError } from './motif';

export interface Dismissal {
  motif: Motif;
  commentaire: string;
}

/** Écarter une alerte : motif et justification obligatoires, conséquence annoncée avant de valider. */
@Component({
  selector: 'app-dismiss-form',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe],
  template: `
    <form (submit)="send($event)">
      <fieldset>
        <legend>{{ 'Pourquoi écarter cette alerte ?' | t }}</legend>
        @for (c of choices; track c.value) {
          <label class="opt" [class.on]="motif() === c.value">
            <input type="radio" [name]="'motif-' + findingId()" [value]="c.value" [checked]="motif() === c.value"
                   (change)="motif.set(c.value)" />
            <span><strong>{{ labels[c.value] | t }}</strong><span class="hint">{{ c.hint | t }}</span></span>
          </label>
        }
      </fieldset>
      <label class="why" [for]="'just-' + findingId()">{{ 'Justification, visible par l’équipe' | t }}</label>
      <textarea class="input" [id]="'just-' + findingId()" rows="2" maxlength="500" required
                [placeholder]="'Ex. : la valeur vient d’une énumération fermée, voir Status.java.' | t"
                [value]="comment()" (input)="comment.set(value($event))"></textarea>
      <p class="hint">{{ 'La décision vaut pour ce code précis : si ces lignes changent, l’alerte revient.' | t }}</p>
      @if (error()) { <p class="error small" role="alert">{{ error() | t }}</p> }
      <div class="row">
        <button type="submit" class="btn primary" [disabled]="busy()">{{ 'Écarter l’alerte' | t }}</button>
        <button type="button" class="btn ghost" (click)="cancelled.emit()">{{ 'Annuler' | t }}</button>
      </div>
    </form>
  `,
  styles: `
    form { display: grid; gap: .6rem; padding: 1rem; border: 1px solid var(--border-strong); border-radius: var(--radius);
      background: var(--surface-raised); }
    fieldset { border: 0; margin: 0; padding: 0; display: grid; gap: .4rem; }
    legend { font-weight: 600; font-size: .92rem; padding: 0; margin-bottom: .45rem; }
    .opt { display: flex; gap: .6rem; align-items: flex-start; padding: .55rem .7rem; border: 1px solid var(--border);
      border-radius: 8px; cursor: pointer; }
    .opt.on { border-color: var(--accent); background: var(--accent-soft); }
    .opt input { margin-top: .22rem; accent-color: var(--accent); }
    .opt > span { display: grid; gap: .1rem; font-size: .9rem; }
    .opt strong { font-weight: 580; }
    .hint { font-size: .8rem; color: var(--text-2); }
    .why { font-size: .85rem; font-weight: 560; margin-top: .2rem; }
    textarea { height: auto; padding: .55rem .75rem; resize: vertical; }
    .small { font-size: .85rem; }
    .row { display: flex; gap: .5rem; flex-wrap: wrap; }
  `,
})
export class DismissForm {
  private readonly api = inject(ApiService);
  readonly findingId = input.required<number>();
  /** Exemple public : rien n'est envoyé. */
  readonly demo = input(false);
  readonly done = output<Dismissal>();
  readonly cancelled = output<void>();
  protected readonly choices = MOTIF_CHOICES;
  protected readonly labels = MOTIFS;
  protected readonly motif = signal<Motif>('FAUX_POSITIF');
  protected readonly comment = signal('');
  protected readonly error = signal('');
  protected readonly busy = signal(false);

  constructor() {
    const host = inject<ElementRef<HTMLElement>>(ElementRef);
    afterNextRender(() => host.nativeElement.querySelector<HTMLInputElement>('input:checked')?.focus());
  }

  protected value(e: Event): string {
    return (e.target as HTMLTextAreaElement).value;
  }

  protected send(e: Event): void {
    e.preventDefault();
    const d: Dismissal = { motif: this.motif(), commentaire: this.comment().trim() };
    if (d.commentaire.length < 5) {
      this.error.set(actionError('commentaire'));
      return;
    }
    if (this.demo()) {
      this.done.emit(d);
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.api.dismiss(this.findingId(), d.motif, d.commentaire).subscribe({
      next: () => this.done.emit(d),
      error: (err: HttpErrorResponse) => {
        this.busy.set(false);
        this.error.set(actionError((err.error as { erreur?: string } | null)?.erreur));
      },
    });
  }
}
