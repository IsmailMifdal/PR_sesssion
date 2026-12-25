package io.prsentinel.review;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Langue des textes publiés sur GitHub ({@code langue: fr | en} dans {@code .prsentinel.yml}). Le texte français est
 * la source et sert de clé ; {@code {0}}, {@code {1}}… sont remplacés par les arguments. Un texte sans traduction
 * reste en français ({@code LangTest} vérifie qu'il n'y en a pas).
 */
public enum Lang {
    FR, EN;

    public String t(String fr, Object... args) {
        String text = this == EN ? ENGLISH.getOrDefault(fr, fr) : fr;
        for (int i = 0; i < args.length; i++) {
            text = text.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return text;
    }

    Locale locale() {
        return this == EN ? Locale.ENGLISH : Locale.FRANCE;
    }

    static final Map<String, String> ENGLISH = new HashMap<>();

    private static void en(String fr, String english) {
        ENGLISH.put(fr, english);
    }

    static {
        // Gravités et décisions
        en("CRITIQUE", "CRITICAL");
        en("HAUTE", "HIGH");
        en("MOYENNE", "MEDIUM");
        en("BASSE", "LOW");
        en("à vérifier", "to check");
        en("faux positif", "false positive");
        en("risque accepté", "accepted risk");
        en("code de test", "test code");
        // Check
        en("{0} vrai(s) problème(s), {1} à vérifier, {2} faux positif(s) écarté(s), {3} non triée(s).",
                "{0} real issue(s), {1} to check, {2} false positive(s) dismissed, {3} untriaged.");
        en(" {0} alerte(s) écartée(s) par décision humaine.", " {0} alert(s) dismissed by a human decision.");
        en(" {0} scanner(s) en échec.", " {0} scanner(s) failed.");
        en("Faille critique détectée", "Critical vulnerability found");
        en("Faille grave détectée", "Serious vulnerability found");
        en("Revue de sécurité incomplète : vérification humaine requise",
                "Security review incomplete: a human needs to check");
        en("Alertes graves non triées : vérification humaine requise",
                "Serious alerts not triaged: a human needs to check");
        en("{0} problème(s) de sécurité à corriger", "{0} security issue(s) to fix");
        en("{0} problème(s) de sécurité à corriger (dont {1} grave(s))", "{0} security issue(s) to fix ({1} serious)");
        en("Alertes mineures non triées", "Minor untriaged alerts");
        en("Aucun problème de sécurité confirmé", "No confirmed security issue");
        en("Aucune alerte", "No alerts");
        en("Alertes mineures uniquement", "Minor alerts only");
        en(" Mode observation (`bloquer: jamais`) : la fusion n'est pas bloquée.",
                " Observe mode (`bloquer: jamais`): the merge is not blocked.");
        en("{0} {1} alerte(s) brute(s), dont {2} grave(s) ; {3} scanner(s) en échec.",
                "{0} {1} raw alert(s), {2} serious; {3} scanner(s) failed.");
        en("Agent IA inactif : alertes brutes, non triées.", "AI agent off: raw, untriaged alerts.");
        en("Budget IA quotidien atteint pour ce dépôt : alertes brutes, non triées.",
                "Daily AI budget reached for this repository: raw, untriaged alerts.");
        en("Analyse de sécurité en cours", "Security analysis in progress");
        en("Semgrep, Gitleaks et Trivy, puis triage des alertes.", "Semgrep, Gitleaks and Trivy, then alert triage.");
        en("Plusieurs pull requests partagent ce commit, donc ce check : le résultat le plus strict s'applique.",
                "Several pull requests share this commit, and therefore this check: the strictest result applies.");
        en("Écartées par décision humaine", "Dismissed by a human decision");
        en("écartée par l'auteur de cette PR", "dismissed by the author of this PR");
        en("Remplacée par une analyse plus récente", "Replaced by a newer analysis");
        en("Un push ou une demande plus récente a remplacé cette analyse.",
                "A newer push or request has replaced this analysis.");
        en("Analyse impossible : cette PR n'a pas été vérifiée", "Analysis failed: this PR has not been checked");
        en("{0} Relancez l'analyse avec le bouton « Re-run » de ce check, ou poussez un nouveau commit.",
                "{0} Use this check's “Re-run” button to try again, or push a new commit.");
        en("L'analyse a été interrompue plusieurs fois.", "The analysis was interrupted several times.");
        en("Aucun scanner n'a pu terminer.", "None of the scanners could finish.");
        en("Le commit n'a pas pu être récupéré.", "The commit could not be fetched.");
        en("GitHub a refusé une étape de la revue.", "GitHub refused a step of the review.");
        en("Une erreur interne a interrompu la revue.", "An internal error interrupted the review.");
        en("Non analysée : quota mensuel atteint", "Not analysed: monthly quota reached");
        en("Cette pull request **n'a pas été analysée** : les {0} revues mensuelles de l'offre Découverte sont utilisées. "
                + "L'analyse reprendra le 1er du mois prochain, ou dès le passage à l'offre Équipe (revues illimitées).",
                "This pull request **was not analysed**: the {0} monthly reviews of the Free plan are used up. "
                + "Analysis resumes on the 1st of next month, or as soon as you move to the Team plan (unlimited reviews).");
        en("Gérer l'offre", "Manage your plan");
        // Résumé de la revue
        en(" — la fusion est bloquée par le check.", " — the check blocks the merge.");
        en(" — mode observation, fusion non bloquée.", " — observe mode, the merge is not blocked.");
        en("🎉 {0} problème(s) signalé(s) précédemment ne sont plus présents.",
                "🎉 {0} previously reported issue(s) are gone.");
        en("🔁 {0} problème(s) déjà commenté(s) toujours présent(s) : {1}.",
                "🔁 {0} issue(s) already commented are still there: {1}.");
        en("| Vrais problèmes | À vérifier | Faux positifs écartés | Non triées |",
                "| Real issues | To check | False positives dismissed | Untriaged |");
        en("> ⚠️ {0} a échoué : {1}", "> ⚠️ {0} failed.");
        en("### Sans commentaire de ligne", "### Without a line comment");
        en("Faux positifs écartés ({0})", "False positives dismissed ({0})");
        en("Alertes non triées ({0}, plafond par PR ou budget atteint)", "Untriaged alerts ({0}, per-PR cap or budget reached)");
        en("Alertes des lignes modifiées seulement · secrets masqués avant envoi au modèle · coût {0} $",
                "Alerts on changed lines only · secrets masked before anything reaches the model · cost ${0}");
        en("_(tronqué)_", "_(truncated)_");
        en("{0} alerte(s) écartée(s) par décision humaine : {1}.", "{0} alert(s) dismissed by a human decision: {1}.");
        en("{0} vulnérabilité(s) de dépendances déjà présente(s) sur la branche cible : non attribuée(s) à cette PR.",
                "{0} dependency vulnerabilit(y/ies) already on the target branch: not attributed to this PR.");
        en("{0} alerte(s) dans des chemins exclus par `{1}` (branche cible) ne sont pas commentées. Les secrets ne sont "
                + "jamais exclus.",
                "{0} alert(s) in paths excluded by `{1}` (target branch) are not commented. Secrets are never excluded.");
        // Commentaire de ligne
        en("_Correctif proposé par l'IA (lignes {0} à {1}), à relire avant de l'appliquer :_",
                "_Fix suggested by AI (lines {0} to {1}), review it before applying:_");
        en("_Piste de correctif (non applicable en un clic : à adapter à la main) :_",
                "_Idea for a fix (not one-click: adapt it by hand):_");
        en("_Correctif non publié : il ne passe pas le contrôle de sécurité des suggestions._",
                "_Fix withheld: it does not pass the safety check for suggestions._");
        en("confiance {0}", "confidence {0}");
        en("Fausse alerte ? [Écartez-la avec une justification]({0})", "False alarm? [Dismiss it with a reason]({0})");
        // Alertes brutes
        en("## 🛡️ PR Sentinel — alertes brutes", "## 🛡️ PR Sentinel — raw alerts");
        en("Commit analysé : `{0}` · {1} alerte(s) sur les lignes modifiées, **non triées**.",
                "Analysed commit: `{0}` · {1} alert(s) on changed lines, **untriaged**.");
        en("| Outil | Résultat |", "| Tool | Result |");
        en("| Sévérité | Règle | Emplacement | Message |", "| Severity | Rule | Location | Message |");
        en("{0} alerte(s)", "{0} alert(s)");
        en("✅ aucune alerte", "✅ no alerts");
        en("⚠️ échec : {0}", "⚠️ failed");
        en("_… {0} alerte(s) supplémentaire(s) non affichée(s) (limite de taille des commentaires GitHub)._",
                "_… {0} more alert(s) not shown (GitHub comment size limit)._");
        en("Les secrets détectés sont masqués : seuls la règle et l'emplacement sont indiqués. "
                + "Ce commentaire est mis à jour à chaque push.",
                "Detected secrets are masked: only the rule and location are shown. This comment is updated on every push.");
    }
}
