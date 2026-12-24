package io.prsentinel.review;

import io.prsentinel.github.GitHubAppClient;
import io.prsentinel.github.GitHubException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Étapes de publication communes : check run avec quelques essais, marquage « publiée » en base. */
final class Publication {

    private static final Logger log = LoggerFactory.getLogger(Publication.class);
    static final int CHECK_ATTEMPTS = 3;

    private Publication() {}

    /**
     * Le commentaire ou la revue est déjà visible : on marque la revue publiée (un nouvel essai ne la
     * republiera pas), puis on conclut le check run en réessayant sur place les erreurs transitoires.
     */
    static void finishWithCheck(GitHubAppClient github, ReviewStore store, ReviewPipeline.ReviewContext ctx,
            String checkName, CheckDecision decision) {
        store.recordConclusion(ctx.reviewId(), decision.conclusion(), decision.blocking(),
                ctx.results().stream().filter(r -> !r.isOk()).count(), ctx.notes().blocking(),
                ctx.notes().lang());
        store.markPublished(ctx.reviewId());
        conclude(github, ctx.token(), ctx.job().repoFullName(), ctx.notes().checkRunId(), checkName,
                ctx.job().headSha(), decision, ctx.notes().detailsUrl());
    }

    /** {@code false} si le check n'a pas pu être conclu. */
    static boolean conclude(GitHubAppClient github, String token, String repo, Long checkRunId, String checkName,
            String sha, CheckDecision d, String detailsUrl) {
        Long target = checkRunId;
        for (int attempt = 1; attempt <= CHECK_ATTEMPTS; attempt++) {
            try {
                github.concludeCheckRun(token, repo, target, checkName, sha, d.githubConclusion(), d.title(), d.summary(),
                        detailsUrl);
                return true;
            } catch (GitHubException e) {
                if (target != null && e.isPermanent()) {
                    target = null; // le check « en cours » n'existe plus : on en crée un, déjà conclu
                    continue;
                }
                if (e.isPermanent() || attempt == CHECK_ATTEMPTS) {
                    log.error("check run non conclu pour {}@{} : {}", repo, sha, e.getMessage());
                    return false;
                }
                try {
                    Thread.sleep(1000L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }
}
