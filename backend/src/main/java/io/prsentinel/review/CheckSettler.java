package io.prsentinel.review;

import static io.prsentinel.review.MarkdownSafety.escape;

import io.prsentinel.github.GitHubAppClient;
import io.prsentinel.github.GitHubException;
import io.prsentinel.webhook.CheckLedger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Seul endroit qui conclut un check GitHub. La conclusion se calcule ici, au moment de publier, d'après l'état de la
 * base : dernière revue de chaque PR ouverte sur ce commit, exceptions en vigueur, analyses impossibles. Personne ne
 * publie donc un verdict gardé en mémoire et périmé depuis.
 *
 * <p>Un check appartient à un commit et non à une PR. Quand plusieurs PR partagent ce commit, le résultat le plus
 * strict l'emporte : sinon, ouvrir une seconde PR vers une branche moins exigeante effacerait un check rouge.
 */
final class CheckSettler {

    private static final Logger log = LoggerFactory.getLogger(CheckSettler.class);
    static final Duration MAX_DELAY = Duration.ofHours(1);
    /** Environ 30 heures : une panne de GitHub est couverte. */
    static final int MAX_ATTEMPTS = 40;
    /** Droits retirés, dépôt supprimé : insister ne sert à rien. */
    static final int MAX_PERMANENT_ATTEMPTS = 5;
    static final int MAX_LISTED = 20;

    private final CheckLedger ledger;
    private final ReviewStore store;
    private final GitHubAppClient github;
    private final String checkName;
    private final String consoleUrl;
    private final String billingUrl;

    CheckSettler(CheckLedger ledger, ReviewStore store, GitHubAppClient github, String checkName, String consoleUrl,
            String billingUrl) {
        this.ledger = ledger;
        this.store = store;
        this.github = github;
        this.checkName = checkName;
        this.consoleUrl = consoleUrl;
        this.billingUrl = billingUrl;
    }

    /** Verdict d'une PR sur ce commit. {@code facts} est {@code null} pour une analyse perdue sans trace. */
    private record Verdict(int pr, Long lastReview, ReviewStore.ReviewFacts facts, CheckDecision decision, Lang lang,
            String author) {}

    /** @return {@code false} s'il n'y avait aucun check à conclure */
    boolean settleNext() {
        var owed = ledger.claim(null, null);
        owed.ifPresent(this::settle);
        return owed.isPresent();
    }

    void settle(String repo, String sha) {
        ledger.claim(repo, sha).ifPresent(this::settle);
    }

    private void settle(CheckLedger.Owed owed) {
        try {
            publish(owed);
            ledger.settled(owed);
        } catch (GitHubException e) {
            if (e.isUnauthorized()) {
                github.invalidateToken(owed.installationId(), owed.repo());
            }
            if (owed.attempts() >= (e.isPermanent() ? MAX_PERMANENT_ATTEMPTS : MAX_ATTEMPTS)) {
                log.error("check de {}@{} abandonné après {} essais : {}", owed.repo(), owed.sha(), owed.attempts(),
                        e.getMessage());
                ledger.settled(owed);
                return;
            }
            Duration delay = delay(owed.attempts());
            log.warn("check de {}@{} non conclu, nouvel essai dans {} s : {}", owed.repo(), owed.sha(),
                    delay.toSeconds(), e.getMessage());
            ledger.retryLater(owed, delay);
        }
    }

    static Duration delay(int attempts) {
        Duration d = Duration.ofSeconds(10L << Math.clamp(attempts - 1, 0, 20));
        return d.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : d;
    }

    private void publish(CheckLedger.Owed owed) {
        String token = github.installationToken(owed.installationId(), owed.repo());
        List<Verdict> open = new ArrayList<>();
        List<Verdict> closed = new ArrayList<>();
        for (var s : store.standings(owed.repo(), owed.sha())) {
            var pr = github.pullRequest(token, owed.repo(), s.pr());
            (pr.map(GitHubAppClient.PullRequest::closed).orElse(false) ? closed : open)
                    .add(verdict(s, pr.map(GitHubAppClient.PullRequest::author).orElse("")));
        }
        if (open.isEmpty() && owed.checkRunId() == null) {
            return; // PR fermées entre-temps : leur check reste tel qu'il était
        }
        List<Verdict> all = open.isEmpty() ? closed : open;
        if (all.isEmpty()) { // chaque PR est passée à un autre commit : on ne laisse pas un check tourner pour rien
            Lang lang = Lang.valueOf(owed.langue());
            conclude(token, owed, "cancelled", lang.t("Remplacée par une analyse plus récente"),
                    lang.t("Un push ou une demande plus récente a remplacé cette analyse."), null);
            return;
        }
        Verdict worst = all.stream().min(Comparator.comparingInt(v -> strictness(v.decision()))).orElseThrow();
        String conclusion = worst.decision().githubConclusion();
        conclude(token, owed, conclusion, worst.decision().title(), summary(worst, all), detailsUrl(worst));
        for (Verdict v : all) {
            if (v.facts() != null) {
                store.recordCheck(v.facts().reviewId(), v.decision().conclusion(),
                        v.decision().blocking() && v.facts().statut().equals("TERMINEE"), conclusion);
            }
            if (v.lastReview() != null && (v.facts() == null || v.facts().reviewId() != v.lastReview())) {
                store.recordCheck(v.lastReview(), conclusion); // revue refusée faute de quota : la console montre le vrai check
            }
        }
        log.info("check de {}@{} : {} ({} PR)", owed.repo(), owed.sha(), conclusion, all.size());
    }

    private static int strictness(CheckDecision d) {
        return switch (d.outcome()) {
            case FAILURE -> 0;
            case NEUTRAL -> 1;
            case SUCCESS -> 2;
        };
    }

    private Verdict verdict(ReviewStore.Standing s, String author) {
        if (s.lost()) {
            return new Verdict(s.pr(), s.lastReview(), null, CheckDecision.failed(RepoConfig.Blocking.CRITIQUE, Lang.FR,
                    ReviewPipeline.NOT_CHECKED, Lang.FR.t(ReviewPipeline.HOW_TO_RETRY,
                            "Une erreur interne a interrompu la revue.")), Lang.FR, author);
        }
        ReviewStore.ReviewFacts last = store.reviewFacts(s.lastReview());
        CheckDecision decision = CheckDecision.of(last);
        if (last.statut().equals("IGNOREE") && s.verdictReview() != null) {
            // Quota atteint : ne pas réanalyser ne lève pas un blocage déjà prononcé sur ce même commit.
            ReviewStore.ReviewFacts before = store.reviewFacts(s.verdictReview());
            CheckDecision kept = CheckDecision.of(before);
            if (kept.blocking()) {
                return new Verdict(s.pr(), s.lastReview(), before, kept, before.lang(), author);
            }
        }
        return new Verdict(s.pr(), s.lastReview(), last, decision, last.lang(), author);
    }

    private String summary(Verdict worst, List<Verdict> all) {
        Lang lang = worst.lang();
        StringBuilder out = new StringBuilder(worst.decision().summary());
        if (all.size() > 1) {
            out.append("\n\n").append(lang.t("Plusieurs pull requests partagent ce commit, donc ce check : le résultat le "
                    + "plus strict s'applique."));
            all.stream().limit(MAX_LISTED).forEach(v -> out.append("\n- #").append(v.pr()).append(" : ")
                    .append(v.decision().title()));
        }
        // Une alerte écartée change la couleur du check : la personne qui relit la PR doit voir laquelle, et par qui.
        List<String> dismissed = all.stream().filter(v -> v.facts() != null)
                .flatMap(v -> v.facts().dismissed().stream().map(d -> dismissal(d, v.author(), lang))).distinct().toList();
        if (!dismissed.isEmpty()) {
            out.append("\n\n**").append(lang.t("Écartées par décision humaine")).append("**\n")
                    .append(dismissed.stream().limit(MAX_LISTED).map(d -> "- " + d).collect(Collectors.joining("\n")))
                    .append(dismissed.size() > MAX_LISTED ? "\n- …" : "");
        }
        return out.toString();
    }

    private static String dismissal(ReviewStore.DismissedAlert d, String prAuthor, Lang lang) {
        String by = d.exception().auteur();
        return ReviewSummary.location(d.path(), d.line()) + " — " + ReviewSummary.reason(d.exception(), lang)
                + (by == null ? "" : ", " + escape(by, 60))
                + (by != null && by.equalsIgnoreCase(prAuthor) ? " ⚠️ " + lang.t("écartée par l'auteur de cette PR") : "");
    }

    private String detailsUrl(Verdict v) {
        if (v.facts() != null && v.facts().statut().equals("IGNOREE")) {
            return billingUrl;
        }
        return consoleUrl == null || v.facts() == null ? null : consoleUrl + "/console/revues/" + v.facts().reviewId();
    }

    private void conclude(String token, CheckLedger.Owed owed, String conclusion, String title, String summary, String url) {
        Long run = owed.checkRunId() != null ? owed.checkRunId()
                : github.latestCheckRun(token, owed.repo(), checkName, owed.sha()).orElse(null);
        if (run != null) {
            try {
                github.concludeCheckRun(token, owed.repo(), run, checkName, owed.sha(), conclusion, title,
                        summary, url);
                return;
            } catch (GitHubException e) {
                if (!e.isPermanent()) {
                    throw e;
                }
                log.warn("check {} refusé par GitHub ({}) : on en publie un nouveau", run, e.getMessage());
            }
        }
        github.concludeCheckRun(token, owed.repo(), null, checkName, owed.sha(), conclusion, title, summary, url);
    }
}
