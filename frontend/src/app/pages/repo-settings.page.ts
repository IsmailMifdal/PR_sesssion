import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  signal,
} from '@angular/core';
import { HttpClient, httpResource } from '@angular/common/http';
import { DecimalPipe } from '@angular/common';
import { Subscription } from 'rxjs';
import { SessionService } from '../session.service';
import { RepoConfigPreview, RepoConfigRepo } from '../models';
import { LANG, LANGS, Lang, TPipe, t } from '../i18n/i18n';
import { Icon } from '../ui/icon';

export const MAX_PATTERNS = 50;

/** Familles de dossiers qu'on exclut souvent (motifs glob, relatifs à la racine du dépôt). */
export const PRESETS: readonly { id: string; label: string; hint: string; patterns: string[] }[] = [
  {
    id: 'tests',
    label: 'Tests',
    hint: 'Code de test et cas volontairement vulnérables',
    patterns: ['test/**', 'tests/**', 'src/test/**', '**/__tests__/**'],
  },
  {
    id: 'fixtures',
    label: 'Données de test',
    hint: 'Jeux de données, faux secrets d’exemple exclus des alertes de code',
    patterns: ['fixtures/**', '**/fixtures/**'],
  },
  {
    id: 'vendor',
    label: 'Dépendances embarquées',
    hint: 'Code tiers copié dans le dépôt',
    patterns: ['vendor/**', 'third_party/**', 'node_modules/**'],
  },
  {
    id: 'generated',
    label: 'Code généré',
    hint: 'Fichiers produits par un outil, régénérés à chaque build',
    patterns: ['dist/**', 'build/**', '**/generated/**'],
  },
  {
    id: 'docs',
    label: 'Documentation et exemples',
    hint: 'Extraits de code non exécutés en production',
    patterns: ['docs/**', 'examples/**', 'samples/**'],
  },
];

/** Motifs saisis : un par ligne, sans commentaire ni doublon, préfixes « ./ » et « / » retirés. */
export function parsePatterns(text: string): string[] {
  const out: string[] = [];
  for (const line of text.split(/\r?\n/)) {
    const p = line.replace(/#.*$/, '').trim().replace(/^\.\//, '').replace(/^\/+/, '');
    if (p && !out.includes(p)) out.push(p);
  }
  return out;
}

/** À partir de quand le check fait échouer la pull request. */
export type Blocking = 'critique' | 'haute' | 'jamais';
export const BLOCKING: readonly { value: Blocking; label: string; hint: string }[] = [
  {
    value: 'jamais',
    label: 'Observer seulement',
    hint: 'Les failles sont commentées, la fusion n’est jamais bloquée. Idéal pour commencer.',
  },
  {
    value: 'critique',
    label: 'Bloquer les failles critiques',
    hint: 'Réglage par défaut. Bloque aussi quand une alerte grave n’a pas pu être vérifiée.',
  },
  {
    value: 'haute',
    label: 'Bloquer dès la gravité haute',
    hint: 'Pour les dépôts sensibles : paiement, authentification, données personnelles.',
  },
];

/** Contenu du fichier .prsentinel.yml ; chaînes entre guillemets doubles (JSON est du YAML valide). */
export function buildYaml(
  patterns: string[],
  lang: 'fr' | 'en' = LANG,
  blocking: Blocking = 'critique',
  reviews: Lang = 'fr',
): string {
  const head =
    lang === 'en'
      ? [
          '# PR Sentinel settings for this repository.',
          '# Read on the TARGET branch of each pull request: a pull request cannot exclude itself.',
          '# Secrets (Gitleaks) are never excluded.',
        ]
      : [
          '# Réglages PR Sentinel de ce dépôt.',
          '# Lus sur la branche CIBLE de chaque pull request : une PR ne peut pas s’exclure elle-même.',
          '# Les secrets (Gitleaks) ne sont jamais exclus.',
        ];
  // Le réglage par défaut n'est pas écrit : le fichier ne contient que ce que l'équipe a choisi.
  const level = blocking === 'critique' ? [] : [`bloquer: ${blocking}`];
  if (reviews !== 'fr') level.push(`langue: ${reviews}`);
  const ignored =
    patterns.length === 0
      ? ['ignorer: []']
      : ['ignorer:', ...patterns.map((p) => `  - ${JSON.stringify(p)}`)];
  return [...head, ...level, ...ignored, ''].join('\n');
}

/** Réglages du dépôt : génère le .prsentinel.yml et montre ce qu'il aurait exclu des revues passées. */
@Component({
  selector: 'app-repo-settings',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DecimalPipe, TPipe, Icon],
  template: `
    <div class="page">
      <div class="page-head">
        <div>
          <h1>{{ 'Réglages du dépôt' | t }}</h1>
          <p>
            {{
              'Choisissez quand bloquer la fusion et quels dossiers ignorer, puis ajoutez le fichier .prsentinel.yml à la racine du dépôt.'
                | t
            }}
          </p>
        </div>
      </div>

      @if (repos.error()) {
        <p class="error" role="alert">
          {{ 'Chargement impossible. Réessayez dans un instant.' | t }}
        </p>
      } @else if (repos.hasValue() && (repos.value() ?? []).length === 0) {
        <section class="card empty">
          <p>
            <strong>{{ 'Aucun dépôt pour l’instant.' | t }}</strong>
          </p>
          <p>
            {{
              'Installez l’app GitHub sur un dépôt : il apparaîtra ici après sa première revue.' | t
            }}
          </p>
        </section>
      } @else {
        <div class="grid">
          <section class="card">
            <div class="card-body stack">
              <label class="field">
                <span class="lbl">{{ 'Dépôt' | t }}</span>
                <select class="input" [value]="depot()" (change)="depot.set(value($event))">
                  @for (r of repos.value() ?? []; track r.depot) {
                    <option [value]="r.depot">
                      {{ r.depot }} · {{ '{n} alerte(s)' | t: { n: r.alertes } }}
                    </option>
                  }
                </select>
              </label>

              <label class="field">
                <span class="lbl">{{ 'Langue des commentaires sur GitHub' | t }}</span>
                <select class="input" (change)="reviews.set(value($event) === 'en' ? 'en' : 'fr')">
                  @for (l of langs; track l.code) {
                    <option [value]="l.code" [selected]="reviews() === l.code">{{ l.label }}</option>
                  }
                </select>
              </label>

              <fieldset>
                <legend class="lbl">{{ 'Que fait le check quand il trouve une faille ?' | t }}</legend>
                @for (b of blockings; track b.value) {
                  <label class="check">
                    <input
                      type="radio"
                      name="blocking"
                      [checked]="blocking() === b.value"
                      (change)="blocking.set(b.value)"
                    />
                    <span>
                      <strong>{{ b.label | t }}</strong>
                      <span class="muted small">{{ b.hint | t }}</span>
                    </span>
                  </label>
                }
              </fieldset>

              <fieldset>
                <legend class="lbl">{{ 'Dossiers courants à exclure' | t }}</legend>
                @for (p of presets; track p.id) {
                  <label class="check">
                    <input type="checkbox" [checked]="chosen().has(p.id)" (change)="toggle(p.id)" />
                    <span>
                      <strong>{{ p.label | t }}</strong>
                      <span class="muted small"
                        >{{ p.hint | t }} · <code>{{ p.patterns.join(', ') }}</code></span
                      >
                    </span>
                  </label>
                }
              </fieldset>

              <label class="field">
                <span class="lbl">{{ 'Autres motifs (un par ligne)' | t }}</span>
                <textarea
                  class="input mono"
                  rows="4"
                  spellcheck="false"
                  [value]="custom()"
                  (input)="custom.set(value($event))"
                  placeholder="legacy/**&#10;scripts/demo/*.py"
                  aria-describedby="glob-help"
                ></textarea>
                <span id="glob-help" class="muted small">
                  {{
                    '« ** » couvre tous les sous-dossiers, « * » un seul niveau. Chemins relatifs à la racine du dépôt.'
                      | t
                  }}
                </span>
              </label>
              @if (patterns().length > maxPatterns) {
                <p class="error" role="alert">
                  {{ '{n} motifs au plus.' | t: { n: maxPatterns } }}
                </p>
              }
            </div>
          </section>

          <section class="card">
            <div class="card-head">
              <h2><code>.prsentinel.yml</code></h2>
              <div class="actions">
                <button type="button" class="btn" (click)="copy()">
                  <app-icon [name]="copied() ? 'check' : 'code'" [size]="16" />
                  {{ (copied() ? 'Copié' : 'Copier') | t }}
                </button>
                <button type="button" class="btn" (click)="download()">
                  <app-icon name="arrowRight" [size]="16" /> {{ 'Télécharger' | t }}
                </button>
              </div>
            </div>
            <pre class="yaml" tabindex="0" [attr.aria-label]="'Contenu du fichier' | t">{{
              yaml()
            }}</pre>
            <p class="muted small pad">
              {{
                'Commitez ce fichier sur la branche principale : il s’appliquera aux pull requests ouvertes vers elle.'
                  | t
              }}
            </p>
          </section>
        </div>

        <section class="card" aria-live="polite">
          <div class="card-head">
            <h2>{{ 'Aperçu sur les revues passées' | t }}</h2>
          </div>
          <div class="card-body">
            @if (previewError()) {
              <p class="error" role="alert">{{ previewError() }}</p>
            } @else if (preview(); as p) {
              @if (!p.valide) {
                <p class="error" role="alert">
                  {{ 'Fichier refusé par PR Sentinel : {e}.' | t: { e: (p.erreur ?? '?' | t) } }}
                </p>
              } @else {
                <div class="kpis">
                  <div>
                    <span class="muted">{{ 'Alertes relevées' | t }}</span
                    ><strong>{{ p.alertes | number }}</strong>
                  </div>
                  <div>
                    <span class="muted">{{ 'Auraient été exclues' | t }}</span
                    ><strong>{{ p.exclues | number }}</strong>
                  </div>
                  <div>
                    <span class="muted">{{ 'Secrets conservés' | t }}</span
                    ><strong>{{ p.secretsConserves | number }}</strong>
                  </div>
                </div>
                @if (p.secretsConserves > 0) {
                  <p class="note">
                    <app-icon name="alert" [size]="16" />
                    {{
                      '{n} secret(s) se trouvent dans ces dossiers : ils resteront signalés, un secret commité est une fuite où qu’il soit.'
                        | t: { n: p.secretsConserves }
                    }}
                  </p>
                }
                @if (p.fichiers.length) {
                  <table>
                    <thead>
                      <tr>
                        <th>{{ 'Fichier exclu' | t }}</th>
                        <th class="num">{{ 'Alertes' | t }}</th>
                      </tr>
                    </thead>
                    <tbody>
                      @for (f of p.fichiers; track f.fichier) {
                        <tr>
                          <td class="mono">{{ f.fichier }}</td>
                          <td class="num">{{ f.alertes }}</td>
                        </tr>
                      }
                    </tbody>
                  </table>
                } @else if (patterns().length) {
                  <p class="muted">
                    {{ 'Ces motifs n’auraient exclu aucune alerte passée de ce dépôt.' | t }}
                  </p>
                } @else {
                  <p class="muted">
                    {{ 'Choisissez des dossiers pour voir ce qui serait exclu.' | t }}
                  </p>
                }
              }
            } @else {
              <div class="skeleton" style="height: 80px"></div>
            }
          </div>
        </section>
      }
    </div>
  `,
  styles: `
    .grid {
      display: grid;
      grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr);
      gap: 1rem;
      align-items: start;
    }
    .stack {
      display: grid;
      gap: 1.1rem;
    }
    .field {
      display: grid;
      gap: 0.4rem;
    }
    .lbl {
      font-weight: 600;
      font-size: 0.88rem;
    }
    fieldset {
      border: 0;
      margin: 0;
      padding: 0;
      display: grid;
      gap: 0.55rem;
    }
    legend {
      margin-bottom: 0.45rem;
      padding: 0;
    }
    .check {
      display: flex;
      gap: 0.6rem;
      align-items: flex-start;
      cursor: pointer;
    }
    .check input {
      margin-top: 0.25rem;
      accent-color: var(--accent);
    }
    .check > span {
      display: grid;
      gap: 0.1rem;
    }
    .small {
      font-size: 0.8rem;
    }
    code {
      font-family: var(--mono);
      font-size: 0.78rem;
    }
    .mono {
      font-family: var(--mono);
      font-size: 0.82rem;
    }
    textarea {
      height: auto;
      padding: 0.55rem 0.8rem;
      resize: vertical;
    }
    .card-head {
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 0.75rem;
      flex-wrap: wrap;
      padding: 0.9rem 1.2rem;
      border-bottom: 1px solid var(--border);
    }
    .card-head h2 {
      font-size: 1rem;
      margin: 0;
    }
    .actions {
      display: flex;
      gap: 0.5rem;
    }
    .yaml {
      margin: 0;
      padding: 1rem 1.2rem;
      font: 0.82rem/1.6 var(--mono);
      white-space: pre-wrap;
      overflow-wrap: anywhere;
      background: var(--surface-sunken);
    }
    .pad {
      padding: 0.8rem 1.2rem;
      margin: 0;
    }
    .kpis {
      display: grid;
      grid-template-columns: repeat(3, minmax(0, 1fr));
      gap: 0.75rem;
      margin-bottom: 1rem;
    }
    .kpis div {
      display: grid;
      gap: 0.2rem;
      font-size: 0.85rem;
    }
    .kpis strong {
      font-size: 1.4rem;
      font-variant-numeric: tabular-nums;
    }
    .note {
      display: flex;
      gap: 0.5rem;
      align-items: flex-start;
      padding: 0.7rem 0.85rem;
      border-radius: 8px;
      margin: 0 0 1rem;
      background: color-mix(in srgb, var(--warning) 12%, transparent);
      font-size: 0.88rem;
    }
    @media (max-width: 960px) {
      .grid {
        grid-template-columns: 1fr;
      }
    }
    @media (max-width: 520px) {
      .kpis {
        grid-template-columns: 1fr;
      }
    }
  `,
})
export class RepoSettingsPage {
  private readonly session = inject(SessionService);
  private readonly http = inject(HttpClient);
  protected readonly presets = PRESETS;
  protected readonly maxPatterns = MAX_PATTERNS;

  protected readonly repos = httpResource<RepoConfigRepo[]>(
    () => `${this.session.apiUrl()}/api/repo-config`,
  );
  protected readonly depot = signal('');
  /** Langue des commentaires publiés sur GitHub ; proposée d'après celle de la console. */
  protected readonly reviews = signal<Lang>(LANG);
  protected readonly langs = LANGS;
  protected readonly blockings = BLOCKING;
  protected readonly blocking = signal<Blocking>('critique');
  protected readonly chosen = signal(new Set<string>(['tests']));
  protected readonly custom = signal('');
  protected readonly copied = signal(false);
  protected readonly preview = signal<RepoConfigPreview | null>(null);
  protected readonly previewError = signal('');

  protected readonly patterns = computed(() => {
    const fromPresets = PRESETS.filter((p) => this.chosen().has(p.id)).flatMap((p) => p.patterns);
    return parsePatterns([...fromPresets, this.custom()].join('\n'));
  });
  protected readonly yaml = computed(() =>
    buildYaml(this.patterns(), LANG, this.blocking(), this.reviews()),
  );

  constructor() {
    // Premier dépôt choisi par défaut, dès que la liste arrive.
    effect(() => {
      const list = this.repos.value();
      if (list?.length && !this.depot()) this.depot.set(list[0].depot);
    });
    // Aperçu recalculé 400 ms après la dernière modification.
    let timer: ReturnType<typeof setTimeout> | undefined;
    effect(() => {
      const depot = this.depot();
      const yaml = this.yaml();
      clearTimeout(timer);
      if (!depot) return;
      timer = setTimeout(() => this.runPreview(depot, yaml), 400);
    });
    inject(DestroyRef).onDestroy(() => {
      clearTimeout(timer);
      this.pending?.unsubscribe();
    });
  }

  /**
   * Une seule requête d'aperçu à la fois : la précédente est annulée, et une réponse qui ne correspond plus
   * au dépôt et au YAML affichés est ignorée (sinon une réponse tardive afficherait des chiffres périmés).
   */
  protected runPreview(depot: string, yaml: string): void {
    this.pending?.unsubscribe();
    this.pending = this.http
      .post<RepoConfigPreview>(`${this.session.apiUrl()}/api/repo-config/preview`, { depot, yaml })
      .subscribe({
        next: (p) => {
          if (depot !== this.depot() || yaml !== this.yaml()) return;
          this.preview.set(p);
          this.previewError.set('');
        },
        error: () => {
          if (depot !== this.depot() || yaml !== this.yaml()) return;
          this.previewError.set(t('Aperçu indisponible pour le moment.'));
        },
      });
  }

  private pending: Subscription | undefined;

  protected value(e: Event): string {
    return (e.target as HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement).value;
  }

  protected toggle(id: string): void {
    const next = new Set(this.chosen());
    if (next.has(id)) next.delete(id);
    else next.add(id);
    this.chosen.set(next);
  }

  protected async copy(): Promise<void> {
    try {
      await navigator.clipboard.writeText(this.yaml());
      this.copied.set(true);
      setTimeout(() => this.copied.set(false), 2000);
    } catch {
      /* presse-papiers refusé : le contenu reste sélectionnable à l'écran */
    }
  }

  protected download(): void {
    const url = URL.createObjectURL(new Blob([this.yaml()], { type: 'text/yaml' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = '.prsentinel.yml';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
