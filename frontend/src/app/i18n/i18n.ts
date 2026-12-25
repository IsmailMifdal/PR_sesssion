import { Injectable, Pipe, PipeTransform, inject } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { RouterStateSnapshot, TitleStrategy } from '@angular/router';
// Dictionnaire en JSON : des données, pas du code (clé = texte français exact, valeur = traduction).
import EN from './en.json';

/**
 * Langue de l'interface : français (texte source) ou anglais. Les textes sont écrits en français dans les
 * gabarits et traduits par le dictionnaire anglais (en.json) ; un texte absent du dictionnaire reste en français.
 *
 * La langue est lue une fois au démarrage (préférence enregistrée) : en changer recharge la page, ce qui met
 * aussi à jour les formats de date et de nombre (LOCALE_ID).
 */
export type Lang = 'fr' | 'en';
export const LANG_KEY = 'sentinel.lang';
export const LANGS: readonly { code: Lang; label: string }[] = [
  { code: 'fr', label: 'Français' },
  { code: 'en', label: 'English' },
];

/**
 * Choix enregistré, sinon langue du navigateur : français dès qu'il figure parmi les langues acceptées (beaucoup de
 * développeurs francophones ont un navigateur en anglais), anglais sinon.
 */
export function storedLang(
  storage: Pick<Storage, 'getItem'> | null = safeLocalStorage(),
  accepted: readonly string[] = typeof navigator === 'undefined' ? [] : navigator.languages,
): Lang {
  let stored: string | null = null;
  try {
    stored = storage?.getItem(LANG_KEY) ?? null;
  } catch {
    /* stockage bloqué : on se fie au navigateur */
  }
  if (stored === 'fr' || stored === 'en') return stored;
  return accepted.length === 0 || accepted.some((l) => l.toLowerCase().startsWith('fr')) ? 'fr' : 'en';
}

export const LANG: Lang = storedLang();

/** Locale Angular des pipes date et number. */
export function localeId(lang: Lang = LANG): string {
  return lang === 'en' ? 'en-US' : 'fr-FR';
}

/**
 * Traduit un texte source français ; {@code {nom}} est remplacé par {@code params.nom}.
 * @param dict dictionnaire à utiliser (tests) ; par défaut celui de la langue courante
 */
export function t(fr: string, params?: Record<string, string | number>, dict: Record<string, string> | null = LANG === 'en' ? EN : null): string {
  const text = (dict && dict[fr]) || fr;
  return params ? text.replace(/\{(\w+)\}/g, (m, k: string) => (k in params ? String(params[k]) : m)) : text;
}

/** {@code {{ 'Revues' | t }}} ou {@code {{ '{n} revues' | t: { n: 3 } }}}. */
@Pipe({ name: 't' })
export class TPipe implements PipeTransform {
  transform(fr: string, params?: Record<string, string | number>): string {
    return t(fr, params);
  }
}

@Injectable({ providedIn: 'root' })
export class I18n {
  readonly lang = LANG;
  readonly langs = LANGS;
  readonly t = t;

  /** Enregistre la préférence et recharge la page dans la nouvelle langue. */
  setLang(lang: Lang): void {
    if (lang === LANG) return;
    try {
      localStorage.setItem(LANG_KEY, lang);
    } catch {
      return; // stockage indisponible : on reste dans la langue actuelle plutôt que de boucler
    }
    location.reload();
  }
}

/** Titres de page traduits (les routes déclarent le titre français). */
@Injectable()
export class I18nTitleStrategy extends TitleStrategy {
  private readonly title = inject(Title);
  override updateTitle(snapshot: RouterStateSnapshot): void {
    const raw = this.buildTitle(snapshot);
    if (raw !== undefined) this.title.setTitle(t(raw));
  }
}

function safeLocalStorage(): Storage | null {
  try {
    return typeof localStorage === 'undefined' ? null : localStorage;
  } catch {
    return null;
  }
}
