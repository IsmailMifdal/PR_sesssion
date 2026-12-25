package io.prsentinel.review;

import io.prsentinel.github.GitHubAppClient;

/**
 * Publication sans IA : un commentaire unique listant les alertes brutes, mis à jour à chaque push, et un
 * check en échec tant qu'il reste des alertes graves non triées (voir {@link CheckSettler}).
 */
public class RawCommentPublisher implements ReviewPipeline.Publisher {

    private final GitHubAppClient github;
    private final ReviewStore store;
    private final String note;

    public RawCommentPublisher(GitHubAppClient github, ReviewStore store, String note) {
        this.github = github;
        this.store = store;
        this.note = note;
    }

    @Override
    public ReviewPipeline.PublishOutcome publish(ReviewPipeline.ReviewContext ctx) {
        String body = RawReportRenderer.render(ctx.results(), ctx.job().headSha(), note, ctx.notes().lang())
                + ReviewSummary.notes(ctx.notes());
        ctx.ensureLeaseOwner().run();
        github.upsertReportComment(ctx.token(), ctx.job().repoFullName(), ctx.job().prNumber(), body);
        String reason = note != null ? note : "Agent IA inactif : alertes brutes, non triées.";
        long failed = ctx.results().stream().filter(r -> !r.isOk()).count();
        CheckDecision decision = CheckDecision.raw(ctx.results().stream().flatMap(r -> r.findings().stream())
                .map(f -> new CheckDecision.Alert(f.severity(), null, null, false)).toList(), failed, reason,
                ctx.notes().dismissed().size(), ctx.notes().blocking(), ctx.notes().lang());
        store.recordPublished(ctx.reviewId(), decision.conclusion(), decision.blocking(), failed, ctx.notes().blocking(),
                ctx.notes().lang(), reason);
        return new ReviewPipeline.PublishOutcome(ctx.meter().tokensIn(), ctx.meter().tokensOut(), ctx.meter().cost(),
                decision.blocking(), true);
    }
}
