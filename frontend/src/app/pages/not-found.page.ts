import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { SessionService } from '../session.service';
import { Icon } from '../ui/icon';
import { Logo } from '../ui/logo';
import { TPipe } from '../i18n/i18n';

/** Adresse inconnue : une vraie page, plutôt qu'une redirection silencieuse vers l'accueil. */
@Component({
  selector: 'app-not-found',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink, Icon, Logo, TPipe],
  template: `
    <main id="contenu" tabindex="-1" class="nf">
      <a routerLink="/" class="plain"><app-logo /></a>
      <div class="box">
        <p class="code" aria-hidden="true">404</p>
        <h1>{{ "Cette page n'existe pas" | t }}</h1>
        <p class="text-2">
          {{ "Le lien est peut-être ancien ou mal recopié. Rien n'est cassé de votre côté." | t }}
        </p>
        <div class="actions">
          @if (session.connected()) {
            <a class="btn primary" routerLink="/console"
              >{{ 'Ouvrir la console' | t }} <app-icon name="arrowRight" [size]="16"
            /></a>
            <a class="btn" routerLink="/console/revues">{{ 'Voir les revues' | t }}</a>
          } @else {
            <a class="btn primary" routerLink="/"
              >{{ "Retour à l'accueil" | t }} <app-icon name="arrowRight" [size]="16"
            /></a>
            <a class="btn" routerLink="/connexion">{{ 'Se connecter' | t }}</a>
          }
        </div>
      </div>
    </main>
  `,
  styles: `
    .nf {
      min-height: 100dvh;
      display: grid;
      grid-template-rows: auto 1fr;
      padding: 1.5rem max(5vw, 16px);
    }
    .plain {
      text-decoration: none;
      width: fit-content;
    }
    .box {
      align-self: center;
      justify-self: center;
      text-align: center;
      display: grid;
      gap: 0.75rem;
      justify-items: center;
      max-width: 34rem;
      padding-bottom: 10vh;
    }
    .code {
      font-size: clamp(64px, 14vw, 120px);
      font-weight: 800;
      letter-spacing: -0.05em;
      line-height: 1;
      color: var(--accent);
      margin: 0;
    }
    h1 {
      font-size: clamp(24px, 4vw, 32px);
    }
    .actions {
      display: flex;
      gap: 0.6rem;
      flex-wrap: wrap;
      justify-content: center;
      margin-top: 0.5rem;
    }
  `,
})
export class NotFoundPage {
  protected readonly session = inject(SessionService);
}
