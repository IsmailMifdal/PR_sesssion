// Vérifie que tout texte affiché en français a sa traduction anglaise. Un oubli ne casse rien (le français
// reste affiché), donc rien ne le signalerait sans ce contrôle, lancé par la CI.
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

const root = new URL('../src/app', import.meta.url).pathname;
const en = JSON.parse(readFileSync(join(root, 'i18n/en.json'), 'utf8'));
// Documents légaux : rédigés en droit français, volontairement non traduits.
const SKIP = /\.spec\.ts$|legal(\.page)?\.ts$|i18n\/i18n\.ts$|pages\/demo\.ts$/;
const STR = String.raw`(?:'((?:[^'\\\n]|\\.)+)'|"((?:[^"\\\n]|\\.)+)")`;
const missing = new Map();
const used = new Set();

function use(text, file) {
  const key = text.replace(/\\(['"])/g, '$1').replace(/\\u([0-9a-f]{4})/gi, (_, h) => String.fromCharCode(parseInt(h, 16)));
  used.add(key);
  if (!(key in en) && /[A-Za-zÀ-ÿ]{2}/.test(key)) missing.set(key, file);
}

for (const file of readdirSync(root, { recursive: true }).filter((f) => f.endsWith('.ts') && !SKIP.test(f))) {
  const src = readFileSync(join(root, file), 'utf8');
  // 'texte' | t   et   (cond ? 'a' : 'b') | t
  for (const m of src.matchAll(new RegExp(`${STR}\\s*\\|\\s*t\\b`, 'g'))) use(m[1] ?? m[2], file);
  for (const m of src.matchAll(/\(([^()]*\?[^()]*)\)\s*\|\s*t\b/g)) {
    for (const b of m[1].matchAll(new RegExp(`[?:]\\s*${STR}`, 'g'))) use(b[1] ?? b[2], file);
  }
  // t('texte') et t(cond ? 'a' : 'b')
  for (const m of src.matchAll(new RegExp(`(?<![\\w.])t\\(\\s*${STR}`, 'g'))) use(m[1] ?? m[2], file);
  for (const m of src.matchAll(/(?<![\w.])t\(([^()\n]*\?[^()\n]*)\)/g)) {
    for (const b of m[1].matchAll(new RegExp(`[?:]\\s*${STR}`, 'g'))) use(b[1] ?? b[2], file);
  }
  // Libellés déclarés en données puis traduits à l'affichage.
  for (const m of src.matchAll(new RegExp(`\\b(?:label|hint|title|text|q|a|unit|pitch|cta)\\s*:\\s*${STR}`, 'g'))) use(m[1] ?? m[2], file);
  for (const m of src.matchAll(new RegExp(`[eE]rror\\.set\\(\\s*${STR}`, 'g'))) use(m[1] ?? m[2], file);
  for (const m of src.matchAll(/\bitems:\s*\[([^\]]*)\]/g)) {
    for (const b of m[1].matchAll(new RegExp(STR, 'g'))) use(b[1] ?? b[2], file);
  }
}

for (const [key, file] of missing) console.error(`${file} : « ${key} »`);
console.log(`${used.size} textes vérifiés, ${missing.size} sans traduction.`);
process.exit(missing.size ? 1 : 0);
