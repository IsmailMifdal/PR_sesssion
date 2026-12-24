package io.prsentinel.review;

import io.prsentinel.agent.TriageSession;
import io.prsentinel.agent.Verdict.Decision;
import io.prsentinel.agent.Verdict.Gravite;
import io.prsentinel.review.RepoConfig.Blocking;
import io.prsentinel.scan.ScanResult;
import java.util.List;

/**
 * Conclusion du check run, fermée par défaut : la fusion est bloquée si une faille critique est confirmée,
 * mais aussi tant que la revue est incomplète sur des alertes graves (non triées, à vérifier, scanner en
 * échec). Un attaquant ne peut donc pas « passer » en saturant le plafond ou le budget.
 *
 * <p>La décision ne dépend que de faits enregistrés en base : elle peut être recalculée quand une alerte est
 * écartée ou rétablie, sans refaire l'analyse.
 *
 * @param conclusion titre en français, gardé en base : la console le traduit, et il se compare d'une revue à l'autre
 * @param title titre publié, dans la langue du dépôt
 */
public record CheckDecision(Outcome outcome, String conclusion, String title, String summary) {

    /** {@code NEUTRAL} : même constat qu'un échec, mais le dépôt a choisi de ne pas bloquer la fusion. */
    public enum Outcome { SUCCESS, FAILURE, NEUTRAL }

    /**
     * Une alerte encore ouverte ; {@code decision} et {@code gravite} sont {@code null} si elle n'est pas triée.
     *
     * @param restored écartée pendant l'analyse puis rétablie : personne ne l'a jugée, elle compte comme grave
     */
    record Alert(String toolSeverity, Decision decision, Gravite gravite, boolean restored) {
        boolean seriousTool() {
            return TriageSession.HIGH_TOOL_SEVERITIES.contains(toolSeverity);
        }
    }

    public boolean success() {
        return outcome == Outcome.SUCCESS;
    }

    public boolean blocking() {
        return outcome == Outcome.FAILURE;
    }

    /** Valeur attendue par l'API GitHub. */
    public String githubConclusion() {
        return outcome.name().toLowerCase(java.util.Locale.ROOT);
    }

    static CheckDecision of(List<AgentReviewPublisher.Item> items, List<ScanResult> results, int dismissed,
            Blocking blocking, Lang lang) {
        return evaluate(items.stream().map(i -> new Alert(i.finding().finding().severity(),
                i.triaged() ? i.verdict().decision() : null, i.triaged() ? i.verdict().gravite() : null, false)).toList(),
                results.stream().filter(r -> !r.isOk()).count(), dismissed, blocking, lang);
    }

    static CheckDecision evaluate(List<Alert> alerts, long failedScanners, long dismissed, Blocking blocking,
            Lang lang) {
        long real = alerts.stream().filter(a -> a.decision() == Decision.VRAI_PROBLEME).count();
        long critical = alerts.stream()
                .filter(a -> a.decision() == Decision.VRAI_PROBLEME && a.gravite() == Gravite.CRITIQUE).count();
        long high = alerts.stream()
                .filter(a -> a.decision() == Decision.VRAI_PROBLEME && a.gravite() == Gravite.HAUTE).count();
        long toCheck = alerts.stream().filter(a -> a.decision() == Decision.A_VERIFIER).count();
        long doubtful = alerts.stream().filter(a -> a.decision() == Decision.A_VERIFIER
                && (a.gravite() == Gravite.CRITIQUE || a.gravite() == Gravite.HAUTE)).count();
        long dismissedByAgent = alerts.stream().filter(a -> a.decision() == Decision.FAUX_POSITIF).count();
        long untriaged = alerts.stream().filter(a -> a.decision() == null).count();
        long untriagedSerious = alerts.stream().filter(a -> a.decision() == null
                && (a.seriousTool() || a.restored())).count();

        String summary = lang.t("{0} vrai(s) problème(s), {1} à vérifier, {2} faux positif(s) écarté(s), {3} non triée(s).",
                real, toCheck, dismissedByAgent, untriaged)
                + (dismissed > 0 ? lang.t(" {0} alerte(s) écartée(s) par décision humaine.", dismissed) : "")
                + (failedScanners > 0 ? lang.t(" {0} scanner(s) en échec.", failedScanners) : "");
        if (critical > 0) {
            return failed(blocking, lang, "Faille critique détectée", summary);
        }
        if (high > 0 && blocking == Blocking.HAUTE) {
            return failed(blocking, lang, "Faille grave détectée", summary);
        }
        if (untriagedSerious > 0 || doubtful > 0 || failedScanners > 0) {
            return failed(blocking, lang, "Revue de sécurité incomplète : vérification humaine requise", summary);
        }
        if (real > 0) {
            return high > 0
                    ? passed(lang, summary, "{0} problème(s) de sécurité à corriger (dont {1} grave(s))", real, high)
                    : passed(lang, summary, "{0} problème(s) de sécurité à corriger", real);
        }
        return passed(lang, summary, untriaged > 0 ? "Alertes mineures non triées" : "Aucun problème de sécurité confirmé");
    }

    /** Mode sans IA (agent inactif ou budget atteint) : échec s'il reste des alertes graves ou un scanner en échec. */
    static CheckDecision raw(List<Alert> alerts, long failed, String reason, long dismissed, Blocking blocking, Lang lang) {
        long serious = alerts.stream().filter(Alert::seriousTool).count();
        long total = alerts.size();
        String summary = lang.t("{0} {1} alerte(s) brute(s), dont {2} grave(s) ; {3} scanner(s) en échec.", lang.t(reason),
                total, serious, failed)
                + (dismissed > 0 ? lang.t(" {0} alerte(s) écartée(s) par décision humaine.", dismissed) : "");
        return serious > 0 || failed > 0
                ? failed(blocking, lang, "Alertes graves non triées : vérification humaine requise", summary)
                : passed(lang, summary, total == 0 ? "Aucune alerte" : "Alertes mineures uniquement");
    }

    /** Conclusion d'une revue publiée, d'après la base : exceptions en vigueur maintenant, et non pendant l'analyse. */
    static CheckDecision of(ReviewStore.ReviewFacts f) {
        return switch (f.statut()) {
            case "ECHEC" -> failed(f.blocking(), f.lang(), f.conclusion(), f.note());
            case "IGNOREE" -> new CheckDecision(Outcome.NEUTRAL, f.conclusion(), f.lang().t(f.conclusion()), f.note());
            default -> f.note() != null
                    ? raw(f.alerts(), f.failedScanners(), f.note(), f.dismissed().size(), f.blocking(), f.lang())
                    : evaluate(f.alerts(), f.failedScanners(), f.dismissed().size(), f.blocking(), f.lang());
        };
    }

    private static CheckDecision passed(Lang lang, String summary, String title, Object... args) {
        return new CheckDecision(Outcome.SUCCESS, Lang.FR.t(title, args), lang.t(title, args), summary);
    }

    /** @param summary déjà dans la langue du dépôt */
    static CheckDecision failed(Blocking blocking, Lang lang, String title, String summary) {
        return blocking == Blocking.JAMAIS
                ? new CheckDecision(Outcome.NEUTRAL, title, lang.t(title), summary
                        + lang.t(" Mode observation (`bloquer: jamais`) : la fusion n'est pas bloquée."))
                : new CheckDecision(Outcome.FAILURE, title, lang.t(title), summary);
    }
}
