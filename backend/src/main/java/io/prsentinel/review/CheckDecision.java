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
 */
public record CheckDecision(Outcome outcome, String title, String summary) {

    /** {@code NEUTRAL} : même constat qu'un échec, mais le dépôt a choisi de ne pas bloquer la fusion. */
    public enum Outcome { SUCCESS, FAILURE, NEUTRAL }

    /** Une alerte encore ouverte ; {@code decision} et {@code gravite} sont {@code null} si elle n'est pas triée. */
    record Alert(String toolSeverity, Decision decision, Gravite gravite) {}

    public boolean success() {
        return outcome == Outcome.SUCCESS;
    }

    public boolean blocking() {
        return outcome == Outcome.FAILURE;
    }

    /** Valeur attendue par l'API GitHub. */
    public String conclusion() {
        return outcome.name().toLowerCase(java.util.Locale.ROOT);
    }

    static CheckDecision of(List<AgentReviewPublisher.Item> items, List<ScanResult> results, int dismissed,
            Blocking blocking) {
        return evaluate(items.stream().map(i -> new Alert(i.finding().finding().severity(),
                i.triaged() ? i.verdict().decision() : null, i.triaged() ? i.verdict().gravite() : null)).toList(),
                results.stream().filter(r -> !r.isOk()).count(), dismissed, blocking);
    }

    static CheckDecision evaluate(List<Alert> alerts, long failedScanners, long dismissed, Blocking blocking) {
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
                && TriageSession.HIGH_TOOL_SEVERITIES.contains(a.toolSeverity())).count();

        String summary = real + " vrai(s) problème(s), " + toCheck + " à vérifier, " + dismissedByAgent
                + " faux positif(s) écarté(s), " + untriaged + " non triée(s)."
                + (dismissed > 0 ? " " + dismissed + " alerte(s) écartée(s) par décision humaine." : "")
                + (failedScanners > 0 ? " " + failedScanners + " scanner(s) en échec." : "");
        if (critical > 0) {
            return failed(blocking, "Faille critique détectée", summary);
        }
        if (high > 0 && blocking == Blocking.HAUTE) {
            return failed(blocking, "Faille grave détectée", summary);
        }
        if (untriagedSerious > 0 || doubtful > 0 || failedScanners > 0) {
            return failed(blocking, "Revue de sécurité incomplète : vérification humaine requise", summary);
        }
        if (real > 0) {
            return new CheckDecision(Outcome.SUCCESS, real + " problème(s) de sécurité à corriger"
                    + (high > 0 ? " (dont " + high + " grave(s))" : ""), summary);
        }
        return new CheckDecision(Outcome.SUCCESS, untriaged > 0 ? "Alertes mineures non triées"
                : "Aucun problème de sécurité confirmé", summary);
    }

    /** Mode sans IA (agent inactif ou budget atteint) : échec s'il reste des alertes graves ou un scanner en échec. */
    static CheckDecision raw(List<ScanResult> results, String reason, int dismissed, Blocking blocking) {
        long serious = results.stream().flatMap(r -> r.findings().stream()).filter(TriageSession::isHighSeverity).count();
        long failed = results.stream().filter(r -> !r.isOk()).count();
        long total = results.stream().mapToLong(r -> r.findings().size()).sum();
        String summary = reason + " " + total + " alerte(s) brute(s), dont " + serious + " grave(s) ; "
                + failed + " scanner(s) en échec."
                + (dismissed > 0 ? " " + dismissed + " alerte(s) écartée(s) par décision humaine." : "");
        return serious > 0 || failed > 0
                ? failed(blocking, "Alertes graves non triées : vérification humaine requise", summary)
                : new CheckDecision(Outcome.SUCCESS, total == 0 ? "Aucune alerte" : "Alertes mineures uniquement", summary);
    }

    static CheckDecision failed(Blocking blocking, String title, String summary) {
        return blocking == Blocking.JAMAIS
                ? new CheckDecision(Outcome.NEUTRAL, title, summary
                        + " Mode observation (`bloquer: jamais`) : la fusion n'est pas bloquée.")
                : new CheckDecision(Outcome.FAILURE, title, summary);
    }
}
