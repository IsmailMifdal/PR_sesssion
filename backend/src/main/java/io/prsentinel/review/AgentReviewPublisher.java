package io.prsentinel.review;

import static io.prsentinel.review.MarkdownSafety.code;
import static io.prsentinel.review.MarkdownSafety.escape;

import io.prsentinel.agent.Triage;
import io.prsentinel.agent.TriageAgent;
import io.prsentinel.agent.TriageSession;
import io.prsentinel.agent.Verdict;
import io.prsentinel.agent.Verdict.Decision;
import io.prsentinel.config.SentinelProperties;
import io.prsentinel.github.GitHubAppClient;
import io.prsentinel.github.GitHubException;
import io.prsentinel.scan.Finding;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Triage IA puis publication : revue GitHub (résumé, commentaires sur les lignes, blocs suggestion) et
 * check run en échec s'il reste une faille critique. Plafonds : alertes par PR et coût quotidien par dépôt ;
 * au-delà, alertes brutes.
 */
public class AgentReviewPublisher implements ReviewPipeline.Publisher {

    private static final Logger log = LoggerFactory.getLogger(AgentReviewPublisher.class);
    /** Une alerte et son verdict (absent si non triée). */
    public record Item(ReviewStore.StoredFinding finding, Triage triage) {
        boolean triaged() {
            return triage != null;
        }

        Verdict verdict() {
            return triage.verdict();
        }
    }

    private final SentinelProperties props;
    private final GitHubAppClient github;
    private final ReviewStore store;
    private final TriageAgent agent;

    public AgentReviewPublisher(SentinelProperties props, GitHubAppClient github, ReviewStore store,
            TriageAgent agent) {
        this.props = props;
        this.github = github;
        this.store = store;
        this.agent = agent;
    }

    @Override
    public ReviewPipeline.PublishOutcome publish(ReviewPipeline.ReviewContext ctx) {
        var cfg = props.agent();
        String repo = ctx.job().repoFullName();
        BigDecimal spent = store.costToday(repo);
        if (spent.compareTo(cfg.dailyBudgetUsdPerRepo()) >= 0) {
            log.info("budget IA quotidien atteint pour {} : alertes brutes", repo);
            return new RawCommentPublisher(github, store,
                    "Budget IA quotidien atteint pour ce dépôt : alertes brutes, non triées.").publish(ctx);
        }

        List<ReviewStore.StoredFinding> ordered = ctx.findings().stream()
                .sorted((a, b) -> RawReportRenderer.bySeverity().compare(a.finding(), b.finding())).toList();
        TriageSession.Result session = new TriageSession(cfg, agent).run(
                ordered.stream().map(ReviewStore.StoredFinding::finding).toList(), ctx.source(), ctx.diff(),
                cfg.dailyBudgetUsdPerRepo().subtract(spent), ctx.meter(), ctx.notes().lang() == Lang.EN);
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            ReviewStore.StoredFinding sf = ordered.get(i);
            Triage t = session.triages().get(i);
            if (t != null) {
                Verdict v = t.verdict();
                store.saveVerdict(sf.id(), v.decision().name(), v.gravite().name(), v.explication(), v.correctif(),
                        v.confiance(), t.model());
            }
            items.add(new Item(sf, t));
        }

        CheckDecision decision = CheckDecision.of(items, ctx.results(), ctx.notes().dismissed().size(),
                ctx.notes().blocking(), ctx.notes().lang());
        Progress progress = Progress.since(ctx.notes().previous(), items, ctx);
        ctx.ensureLeaseOwner().run(); // ne jamais publier si un autre worker a repris la tâche
        if (progress.worthPublishing(decision)) {
            publishReview(ctx, items, progress, decision);
        } else {
            log.info("{}#{} : rien de nouveau depuis la revue précédente, check mis à jour sans nouvelle revue", repo,
                    ctx.job().prNumber());
        }
        store.markCommented(List.copyOf(progress.commented()));
        store.recordPublished(ctx.reviewId(), decision.conclusion(), decision.blocking(),
                ctx.results().stream().filter(r -> !r.isOk()).count(), ctx.notes().blocking(), ctx.notes().lang(), null);
        return new ReviewPipeline.PublishOutcome(ctx.meter().tokensIn(), ctx.meter().tokensOut(), ctx.meter().cost(),
                decision.blocking(), progress.hasNewIssues());
    }

    /**
     * Ce qui a changé depuis la dernière revue de la PR. Sans cela, chaque push répéterait les mêmes commentaires
     * sur les mêmes lignes et une PR relue dix fois deviendrait illisible.
     */
    record Progress(ReviewStore.PreviousReview previous, List<Item> open, Set<Long> commented, Set<Long> known, int fixed) {

        static Progress since(ReviewStore.PreviousReview previous, List<Item> items, ReviewPipeline.ReviewContext ctx) {
            List<Item> open = items.stream().filter(i -> i.triaged() && i.verdict().decision() != Decision.FAUX_POSITIF)
                    .toList();
            if (previous == null) {
                return new Progress(null, open, Set.of(), Set.of(), 0);
            }
            List<ReviewStore.StoredFinding> present = new ArrayList<>(items.stream().map(Item::finding).toList());
            ctx.notes().dismissed().forEach(d -> present.add(d.finding()));
            Set<Long> known = matching(present, previous.open());
            // Un scanner en échec ne prouve rien : on n'annonce une correction que si tous ont répondu.
            boolean complete = ctx.results().stream().allMatch(io.prsentinel.scan.ScanResult::isOk);
            return new Progress(previous, open, matching(present, previous.commented()), known,
                    complete ? previous.open().size() - known.size() : 0);
        }

        /**
         * Alertes présentes qui étaient déjà dans la revue précédente. Chaque ancienne alerte n'en couvre qu'une : une
         * seconde ligne identique dans le même fichier est un nouveau problème. À ligne égale, le même voisinage gagne.
         */
        static Set<Long> matching(List<ReviewStore.StoredFinding> present, List<ReviewStore.Mark> before) {
            List<ReviewStore.Mark> left = new ArrayList<>(before);
            Set<Long> found = new HashSet<>();
            present.stream().filter(f -> left.remove(f.mark())).forEach(f -> found.add(f.id()));
            for (var f : present) {
                if (!found.contains(f.id())) {
                    left.stream().filter(m -> m.hash().equals(f.hash())).findFirst().ifPresent(m -> {
                        left.remove(m);
                        found.add(f.id());
                    });
                }
            }
            return found;
        }

        /** Le fil de discussion existe déjà sur la PR ; GitHub le garde ancré à la ligne. */
        boolean alreadyCommented(Item i) {
            return i.triaged() && i.verdict().decision() != Decision.FAUX_POSITIF && commented.contains(i.finding().id());
        }

        List<Item> carried() {
            return open.stream().filter(this::alreadyCommented).toList();
        }

        boolean hasNewIssues() {
            return previous == null || open.stream().anyMatch(i -> !known.contains(i.finding().id()));
        }

        boolean worthPublishing(CheckDecision decision) {
            return hasNewIssues() || fixed > 0 || !decision.conclusion().equals(previous.conclusion());
        }
    }

    private void publishReview(ReviewPipeline.ReviewContext ctx, List<Item> items, Progress progress,
            CheckDecision decision) {
        String repo = ctx.job().repoFullName();
        List<Item> fresh = items.stream().filter(i -> !progress.alreadyCommented(i)).toList();
        Inline inline = lineComments(fresh, ctx);
        String summary = ReviewSummary.render(ctx, items, inline.covered(), progress, decision);
        try {
            github.createReview(ctx.token(), repo, ctx.job().prNumber(), ctx.job().headSha(), summary,
                    inline.comments());
            store.markCommented(inline.covered().stream().map(i -> i.finding().id()).toList());
        } catch (GitHubException e) {
            if (!Integer.valueOf(422).equals(e.status()) || inline.comments().isEmpty()) {
                throw e;
            }
            // Une seule ligne refusée (diff recalculé, fichier renommé…) fait rejeter toute la revue. Mieux vaut les
            // mêmes constats dans le corps de la revue que rien du tout.
            log.warn("{}#{} : commentaires de ligne refusés par GitHub, publiés dans le corps de la revue", repo,
                    ctx.job().prNumber());
            github.createReview(ctx.token(), repo, ctx.job().prNumber(), ctx.job().headSha(),
                    ReviewSummary.render(ctx, items, Set.of(), progress, decision), List.of());
        }
    }

    /** Bloc de lignes [début, fin] que remplace un correctif publiable en suggestion. */
    record FixBlock(int start, int end, String code) {}

    /**
     * Le correctif n'est proposé en bloc {@code suggestion} (applicable en un clic) que si l'on sait exactement
     * quelles lignes il remplace et qu'elles sont toutes modifiées par la PR : sinon, appliquer la
     * suggestion pourrait laisser l'ancienne ligne voisine et casser le code.
     */
    static java.util.Optional<FixBlock> fixBlock(Item item, ReviewPipeline.ReviewContext ctx) {
        Finding f = item.finding().finding();
        Verdict v = item.verdict();
        if (v.decision() != Decision.VRAI_PROBLEME || f.line() == null || v.correctif() == null) {
            return java.util.Optional.empty();
        }
        var code = SuggestionPolicy.accept(v.correctif());
        if (code.isEmpty()) {
            return java.util.Optional.empty();
        }
        int start;
        int end;
        if (v.correctifLigneDebut() != null) {
            start = v.correctifLigneDebut();
            end = v.correctifLigneFin();
        } else if (!code.get().contains("\n")) {
            start = f.line(); // correctif d'une ligne sans bloc précisé : il remplace la ligne signalée
            end = f.line();
        } else {
            return java.util.Optional.empty(); // plusieurs lignes sans bloc précisé : on ne devine pas
        }
        boolean nearFinding = f.lastLine() >= start - Verdict.MAX_REPLACED_LINES
                && f.line() <= end + Verdict.MAX_REPLACED_LINES;
        for (int n = start; n <= end; n++) {
            if (!ctx.diff().commentable(f.path(), n)) {
                return java.util.Optional.empty();
            }
        }
        if (!nearFinding) {
            return java.util.Optional.empty();
        }
        String indent = io.prsentinel.agent.SafeFiles.resolve(ctx.source(), f.path())
                .flatMap(io.prsentinel.agent.SafeFiles::readLines)
                .filter(lines -> start <= lines.size())
                .map(lines -> leadingWhitespace(lines.get(start - 1))).orElse("");
        return java.util.Optional.of(new FixBlock(start, end, reindent(code.get(), indent)));
    }

    static String leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        return line.substring(0, i);
    }

    /**
     * Les modèles rognent souvent l'indentation (de la 1re ligne, ou de tout le bloc) : on la rétablit à
     * partir de la ligne d'origine, pour que la suggestion appliquée reste correctement indentée.
     */
    static String reindent(String fix, String originalIndent) {
        if (originalIndent.isEmpty()) {
            return fix;
        }
        String[] lines = fix.split("\n", -1);
        boolean allFlush = java.util.Arrays.stream(lines).filter(l -> !l.isBlank())
                .allMatch(l -> leadingWhitespace(l).isEmpty());
        for (int i = 0; i < lines.length; i++) {
            boolean firstTrimmed = i == 0 && leadingWhitespace(lines[0]).isEmpty();
            if (!lines[i].isBlank() && (allFlush || firstTrimmed)) {
                lines[i] = originalIndent + lines[i];
            }
        }
        return String.join("\n", lines);
    }

    /** Commentaires à poster, et alertes dont ils parlent. */
    record Inline(List<GitHubAppClient.ReviewComment> comments, Set<Item> covered) {}

    /** Commentaires de ligne : vrais problèmes et alertes à vérifier, sur les lignes modifiées. */
    static Inline lineComments(List<Item> items, ReviewPipeline.ReviewContext ctx) {
        List<GitHubAppClient.ReviewComment> comments = new ArrayList<>();
        Set<Item> covered = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        for (Item item : items) {
            Finding f = item.finding().finding();
            var anchor = ctx.diff().firstCommentable(f.path(), f.line(), f.lastLine());
            if (!item.triaged() || item.verdict().decision() == Decision.FAUX_POSITIF || anchor.isEmpty()) {
                continue;
            }
            covered.add(item);
            // Deux règles du même outil sur la même ligne partagent un seul triage : un seul commentaire suffit.
            if (!seen.add(f.tool() + "|" + f.path() + "|" + f.line())) {
                continue;
            }
            var block = fixBlock(item, ctx);
            if (block.isPresent()) { // ancré sur le bloc remplacé, pour que la suggestion s'applique proprement
                comments.add(new GitHubAppClient.ReviewComment(f.path(), block.get().start(), block.get().end(),
                        lineComment(item, block, ctx.notes().lang(), ctx.notes().detailsUrl())));
            } else {
                comments.add(new GitHubAppClient.ReviewComment(f.path(), anchor.get(), lineComment(item, block, ctx.notes().lang(), ctx.notes().detailsUrl())));
            }
        }
        return new Inline(comments, covered);
    }

    static String lineComment(Item item, java.util.Optional<FixBlock> block, Lang lang, String detailsUrl) {
        Finding f = item.finding().finding();
        Verdict v = item.verdict();
        StringBuilder sb = new StringBuilder();
        sb.append("**").append(lang.t(v.gravite().name())).append("**")
                .append(v.decision() == Decision.A_VERIFIER ? " · " + lang.t("à vérifier") : "")
                .append(" · ").append(code(f.ruleId(), 120)).append(" · ").append(code(f.path() + ":" + f.line()))
                .append("\n\n").append(escape(v.explication(), Verdict.MAX_EXPLANATION_CHARS)).append("\n");
        boolean hasFix = v.decision() == Decision.VRAI_PROBLEME && v.correctif() != null && !v.correctif().isBlank();
        if (block.isPresent()) {
            sb.append("\n").append(lang.t("_Correctif proposé par l'IA (lignes {0} à {1}), à relire avant de l'appliquer :_",
                    block.get().start(), block.get().end())).append("\n")
                    .append(MarkdownSafety.fencedSuggestion(block.get().code())).append("\n");
        } else if (hasFix && SuggestionPolicy.accept(v.correctif()).isPresent()) {
            // Correctif sûr mais bloc à remplacer incertain : montré pour inspiration, pas applicable en un clic.
            sb.append("\n").append(lang.t("_Piste de correctif (non applicable en un clic : à adapter à la main) :_"))
                    .append("\n")
                    .append(MarkdownSafety.fencedCode(v.correctif())).append("\n");
        } else if (hasFix) {
            sb.append("\n").append(lang.t("_Correctif non publié : il ne passe pas le contrôle de sécurité des suggestions._"))
                    .append("\n");
        }
        sb.append("\n<sub>").append(f.tool()).append(" · ")
                .append(lang.t("confiance {0}", String.format(lang.locale(), "%.2f", v.confiance()))).append(" · ")
                .append(item.triage().model());
        if (detailsUrl != null) { // l'issue est indiquée là où le développeur est bloqué, pas dans une documentation
            sb.append(" · ").append(lang.t("Fausse alerte ? [Écartez-la avec une justification]({0})", detailsUrl));
        }
        sb.append("</sub>");
        return sb.toString();
    }
}
