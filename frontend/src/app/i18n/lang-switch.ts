import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { I18n, Lang, TPipe } from './i18n';

/** Sélecteur de langue : deux boutons, l'actuel est marqué (aria-pressed). */
@Component({
  selector: 'app-lang-switch',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [TPipe],
  template: `
    <div class="langs" role="group" [attr.aria-label]="'Langue' | t">
      @for (l of i18n.langs; track l.code) {
        <button type="button" [attr.aria-pressed]="i18n.lang === l.code" [attr.lang]="l.code" (click)="set(l.code)">
          {{ l.code.toUpperCase() }}<span class="sr-only"> · {{ l.label }}</span>
        </button>
      }
    </div>
  `,
  styles: `
    .langs { display: inline-flex; border: 1px solid var(--border); border-radius: 7px; overflow: hidden; }
    button { font: 600 .75rem var(--font); padding: .3rem .6rem; border: 0; background: none; color: var(--text-2);
      cursor: pointer; }
    button + button { border-left: 1px solid var(--border); }
    button[aria-pressed='true'] { background: var(--accent-soft); color: var(--text); }
    button:hover { color: var(--text); }
  `,
})
export class LangSwitch {
  protected readonly i18n = inject(I18n);
  protected set(l: Lang): void {
    this.i18n.setLang(l);
  }
}
