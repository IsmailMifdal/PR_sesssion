import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { ThemeService } from './ui/theme.service';
import { TPipe } from './i18n/i18n';

@Component({
  selector: 'app-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterOutlet, TPipe],
  template: `
    <a class="skip" href="#contenu" (click)="skip($event)">{{ 'Aller au contenu' | t }}</a>
    <router-outlet />
    <!-- Annonce le titre de la nouvelle page aux lecteurs d'écran (navigation sans rechargement). -->
    <p class="sr-only" aria-live="polite" aria-atomic="true">{{ announced() }}</p>
  `,
})
export class App {
  // Applique le thème dès le démarrage, sur toutes les pages.
  private readonly theme = inject(ThemeService);
  protected readonly announced = signal('');

  constructor() {
    const sub = inject(Router).events.pipe(filter((e) => e instanceof NavigationEnd)).subscribe(() => {
      // Le titre de la route est posé juste après la navigation.
      setTimeout(() => this.announced.set(document.title), 0);
    });
    inject(DestroyRef).onDestroy(() => sub.unsubscribe());
  }

  /** Va au contenu principal sans changer l'URL (le routeur ignorerait sinon le fragment). */
  protected skip(e: Event): void {
    e.preventDefault();
    const target = document.getElementById('contenu');
    if (target) {
      if (!target.hasAttribute('tabindex')) target.setAttribute('tabindex', '-1');
      target.focus();
      target.scrollIntoView();
    }
  }
}
