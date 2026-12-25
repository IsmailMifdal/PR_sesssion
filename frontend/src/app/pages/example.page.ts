import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { SessionService } from '../session.service';
import { LangSwitch } from '../i18n/lang-switch';
import { TPipe } from '../i18n/i18n';
import { Icon } from '../ui/icon';
import { Logo } from '../ui/logo';
import { ReviewDetailPage } from './review-detail.page';

/** Exemple public : une vraie page de revue, manipulable sans compte ni appel à l'API. */
@Component({
  selector: 'app-example',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, LangSwitch, TPipe, Icon, Logo, ReviewDetailPage],
  template: `
    <header>
      <a routerLink="/" class="home" [attr.aria-label]="'PR Sentinel, accueil' | t"><app-logo /></a>
      <nav [attr.aria-label]="'Navigation du site' | t">
        <app-lang-switch />
        <a class="btn primary" [routerLink]="session.connected() ? '/console' : '/connexion'">
          {{ 'Essayer sur un dépôt' | t }} <app-icon name="arrowRight" [size]="16" /></a>
      </nav>
    </header>
    <main id="contenu" tabindex="-1"><app-review-detail id="demo" [standalone]="true" /></main>
  `,
  styles: `
    :host { display: block; max-width: 1040px; margin: 0 auto; padding: 0 clamp(1rem, 4vw, 2rem) 3rem; }
    header { display: flex; align-items: center; justify-content: space-between; gap: .75rem; padding: 1rem 0 1.5rem; }
    nav { display: flex; align-items: center; gap: .75rem; }
    .home { text-decoration: none; }
    @media (max-width: 480px) { nav { gap: .5rem; } nav .btn { padding: 0 .65rem; font-size: .8rem; gap: .25rem; } .home ::ng-deep .name { display: none; } }
  `,
})
export class ExamplePage {
  protected readonly session = inject(SessionService);
}
