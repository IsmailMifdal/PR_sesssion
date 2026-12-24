package io.prsentinel.review;

import static io.prsentinel.review.MarkdownSafety.code;
import static io.prsentinel.review.MarkdownSafety.escape;

import io.prsentinel.agent.Verdict.Decision;
import io.prsentinel.scan.Finding;
import io.prsentinel.scan.ScanResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Corps de la revue GitHub et texte du check run. */
final class ReviewSummary {

    private ReviewSummary() {}

    static long count(List<AgentReviewPublisher.Item> items, Decision d) {
        return items.stream().filter(i -> i.triaged() && i.verdict().decision() == d).count();
    }

    /** @param commented alertes qui ont leur propre commentaire de ligne dans cette revue */
    static String render(ReviewPipeline.ReviewContext ctx, List<AgentReviewPublisher.Item> items,
            Set<AgentReviewPublisher.Item> commented, AgentReviewPublisher.Progress progress, CheckDecision decision) {
        List<ScanResult> results = ctx.results();
        Lang lang = ctx.notes().lang();
        long real = count(items, Decision.VRAI_PROBLEME);
        long check = count(items, Decision.A_VERIFIER);
        long fp = count(items, Decision.FAUX_POSITIF);
        long untriaged = items.stream().filter(i -> !i.triaged()).count();
        List<String> lines = new ArrayList<>();
        lines.add("## 🛡️ PR Sentinel");
        lines.add("");
        String icon = decision.blocking() ? "⛔ " : decision.success() && real == 0 ? "✅ " : "⚠️ ";
        lines.add(icon + "**" + decision.title() + "**"
                + (decision.blocking() ? lang.t(" — la fusion est bloquée par le check.") : "")
                + (decision.outcome() == CheckDecision.Outcome.NEUTRAL ? lang.t(" — mode observation, fusion non bloquée.")
                        : "")
                + " Commit `" + ctx.job().headSha().substring(0, 12) + "`.");
        if (progress.fixed() > 0) {
            lines.add("");
            lines.add(lang.t("🎉 {0} problème(s) signalé(s) précédemment ne sont plus présents.", progress.fixed()));
        }
        var carried = progress.carried();
        if (!carried.isEmpty()) {
            lines.add("");
            lines.add(lang.t("🔁 {0} problème(s) déjà commenté(s) toujours présent(s) : {1}.", carried.size(),
                    carried.stream().limit(10).map(i -> location(i.finding().finding()))
                            .collect(Collectors.joining(", ")) + (carried.size() > 10 ? "…" : "")));
        }
        lines.add("");
        lines.add(lang.t("| Vrais problèmes | À vérifier | Faux positifs écartés | Non triées |"));
        lines.add("|---|---|---|---|");
        lines.add("| " + real + " | " + check + " | " + fp + " | " + untriaged + " |");
        for (ScanResult r : results) {
            if (!r.isOk()) {
                lines.add("");
                lines.add(lang.t("> ⚠️ {0} a échoué : {1}", r.tool(), escape(r.error(), 120)));
            }
        }
        List<AgentReviewPublisher.Item> noLine = items.stream().filter(i -> i.triaged()
                && i.verdict().decision() != Decision.FAUX_POSITIF && !commented.contains(i)
                && !carried.contains(i)).toList();
        if (!noLine.isEmpty()) {
            // Dépendances, fichiers trop gros pour le diff de GitHub, ou lignes refusées : sans cette liste, le check
            // serait rouge sans que personne ne sache où regarder.
            lines.add("");
            lines.add(lang.t("### Sans commentaire de ligne"));
            for (var i : noLine) {
                lines.add("- **" + lang.t(i.verdict().gravite().name()) + "** " + (i.verdict().decision() == Decision.A_VERIFIER
                        ? "(" + lang.t("à vérifier") + ") " : "") + code(i.finding().finding().ruleId(), 120) + " · "
                        + location(i.finding().finding()) + " — " + escape(i.verdict().explication(), 600));
            }
        }
        if (fp > 0) {
            lines.add("");
            lines.add("<details><summary>" + lang.t("Faux positifs écartés ({0})", fp) + "</summary>");
            lines.add("");
            for (var i : items) {
                if (i.triaged() && i.verdict().decision() == Decision.FAUX_POSITIF) {
                    Finding f = i.finding().finding();
                    lines.add("- " + code(f.ruleId(), 120) + " · " + location(f) + " — "
                            + escape(i.verdict().explication()));
                }
            }
            lines.add("");
            lines.add("</details>");
        }
        if (untriaged > 0) {
            lines.add("");
            lines.add("<details><summary>" + lang.t("Alertes non triées ({0}, plafond par PR ou budget atteint)", untriaged)
                    + "</summary>");
            lines.add("");
            for (var i : items) {
                if (!i.triaged()) {
                    Finding f = i.finding().finding();
                    lines.add("- " + escape(f.severity(), 20) + " " + code(f.ruleId(), 120) + " · " + location(f));
                }
            }
            lines.add("");
            lines.add("</details>");
        }
        String notes = notes(ctx.notes());
        if (!notes.isEmpty()) {
            lines.add(notes.substring(1)); // join() ajoute déjà un saut de ligne
        }
        lines.add("");
        lines.add("<sub>" + lang.t("Alertes des lignes modifiées seulement · secrets masqués avant envoi au modèle · coût {0} $",
                String.format(Locale.ROOT, "%.4f", ctx.meter().cost())) + "</sub>");
        String body = String.join("\n", lines);
        return body.length() > RawReportRenderer.MAX_COMMENT_CHARS
                ? body.substring(0, RawReportRenderer.MAX_COMMENT_CHARS - 20) + "\n\n" + lang.t("_(tronqué)_") : body;
    }

    static String location(Finding f) {
        return location(f.path(), f.line());
    }

    static String location(String path, Integer line) {
        return code(path + (line != null ? ":" + line : ""));
    }

    static String reason(ReviewStore.HumanException e, Lang lang) {
        return switch (e.motif()) {
            case "RISQUE_ACCEPTE" -> lang.t("risque accepté");
            case "CODE_DE_TEST" -> lang.t("code de test");
            default -> lang.t("faux positif");
        };
    }

    /** Ce qui n'a pas été commenté, et pourquoi : rien n'est écarté en silence. */
    static String notes(ReviewPipeline.Notes n) {
        List<String> out = new ArrayList<>();
        Lang lang = n.lang();
        if (!n.dismissed().isEmpty()) {
            out.add(lang.t("{0} alerte(s) écartée(s) par décision humaine : {1}.", n.dismissed().size(), n.dismissed().stream()
                    .limit(10).map(d -> location(d.finding().finding()) + " (" + reason(d.exception(), lang) + (d.exception().auteur() == null ? "" : ", " + escape(d.exception().auteur(), 60)) + ")")
                    .collect(Collectors.joining(", ")) + (n.dismissed().size() > 10 ? "…" : "")));
        }
        if (n.preexisting() > 0) {
            out.add(lang.t("{0} vulnérabilité(s) de dépendances déjà présente(s) sur la branche cible : non attribuée(s) à "
                    + "cette PR.", n.preexisting()));
        }
        if (n.ignoredByConfig() > 0) {
            out.add(lang.t("{0} alerte(s) dans des chemins exclus par `{1}` (branche cible) ne sont pas commentées. Les "
                    + "secrets ne sont jamais exclus.", n.ignoredByConfig(), RepoConfig.FILE));
        }
        return out.isEmpty() ? "" : "\n\n" + out.stream().map(l -> "_" + l + "_").collect(Collectors.joining("\n\n"));
    }
}
