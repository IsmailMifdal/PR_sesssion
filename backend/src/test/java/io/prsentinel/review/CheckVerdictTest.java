package io.prsentinel.review;

import static io.prsentinel.support.LocalGit.git;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.prsentinel.agent.TriageAgent;
import io.prsentinel.billing.QuotaPolicy;
import io.prsentinel.config.SentinelProperties;
import io.prsentinel.scan.Finding;
import io.prsentinel.scan.GitCheckout;
import io.prsentinel.support.FakeChatModel;
import io.prsentinel.webhook.NewJob;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Le check publié dit la vérité quoi qu'il arrive entre l'analyse et la fusion : autre PR sur le même commit, décision
 * changée en cours de route, GitHub indisponible, worker arrêté. Chaque cas a d'abord été un défaut constaté.
 */
class CheckVerdictTest extends PipelineTestBase {

    static final String BASE_2 = "1".repeat(40);

    void agentWorker() {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
    }

    /** Une première revue publiée, avec une faille critique : check rouge. */
    void reviewed() {
        agentWorker();
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(lastCheck(sha).path("conclusion").asText()).isEqualTo("failure");
    }

    /** Tout ce qui attend un délai devient exigible, puis le worker vide ses files. */
    void drain() {
        for (int i = 0; i < 20; i++) {
            jdbc.sql("UPDATE scan_job SET run_after = now()").update();
            jdbc.sql("UPDATE check_a_conclure SET run_after = now()").update();
            if (!worker.runOnce()) {
                return;
            }
        }
        throw new AssertionError("le worker ne s'arrête pas");
    }

    /** Dernier check créé sur ce commit : celui que GitHub retient pour autoriser la fusion. */
    JsonNode lastCheck(String commit) {
        return fake.checkRuns.stream().filter(c -> c.path("head_sha").asText().equals(commit)).toList().getLast();
    }

    void assertVerdict(String commit, String conclusion) {
        assertThat(lastCheck(commit).path("status").asText()).isEqualTo("completed");
        assertThat(lastCheck(commit).path("conclusion").asText()).isEqualTo(conclusion);
        assertThat(jdbc.sql("SELECT count(*) FROM check_a_conclure").query(Integer.class).single()).isZero();
    }

    String emptyCommit() throws Exception {
        git(repo, "commit", "--quiet", "--allow-empty", "-m", "vide");
        return git(repo, "rev-parse", "HEAD");
    }

    void secondPullRequest() {
        queue.enqueue(new NewJob("d-pr8", 99, "acme/widgets", 8, sha, BASE_2), 3);
        worker.runOnce();
    }

    void noChange() {
        fake.prFiles.clear();
        fake.prFiles.put("README.md", "@@ -1 +1 @@\n+x");
    }

    // --- Plusieurs PR sur le même commit ---------------------------------------------------------------------

    @Test
    void aSecondPullRequestOnTheSameCommitCannotEraseARedCheck() {
        reviewed();
        noChange(); // vers une branche qui contient déjà la faille : rien à signaler
        secondPullRequest();
        assertVerdict(sha, "failure");
        assertThat(lastCheck(sha).path("output").path("summary").asText())
                .contains("Plusieurs pull requests partagent ce commit", "- #7 : Faille critique", "- #8 : Aucun problème");
        // La console distingue le verdict de chaque PR et l'état du check commun.
        assertThat(jdbc.sql("SELECT pr_numero || '/' || bloquante || '/' || check_publie FROM review ORDER BY id")
                .query(String.class).list()).containsExactly("7/true/failure", "8/false/failure");
    }

    /** Sans aucun droit d'écriture : une vieille branche encore en « jamais » suffisait, depuis un fork. */
    @Test
    void aPullRequestTowardsAnObservationBranchCannotNeutraliseTheSharedCheck() {
        reviewed();
        fake.repoFiles.put(".prsentinel.yml@" + BASE_2, "bloquer: jamais\n");
        secondPullRequest();
        assertVerdict(sha, "failure");
    }

    @Test
    void aClosedPullRequestStopsBlockingTheOthers() {
        reviewed();
        noChange();
        secondPullRequest();
        fake.closedPulls.add(7);
        assertThat(ledger.oweIfShared(99, "acme/widgets", sha, 7)).isTrue();
        drain();
        assertVerdict(sha, "success");
        fake.closedPulls.clear(); // rouverte : même commit, déjà revu, mais elle compte de nouveau
        enqueue("d-reopened", sha);
        drain();
        assertVerdict(sha, "failure");
    }

    /** GitHub regroupe les checks d'une app sur un commit : un ancien échec laissé à côté pourrait bloquer la fusion. */
    @Test
    void dismissingTurnsTheSameCheckGreenInsteadOfAddingOne() {
        reviewed();
        dismiss("FAUX_POSITIF");
        drain();
        assertThat(fake.conclusions).containsExactly("failure", "success");
        assertThat(fake.checkRuns).singleElement()
                .satisfies(c -> assertThat(c.path("conclusion").asText()).isEqualTo("success"));
    }

    @Test
    void aRerunReopensTheSameCheck() {
        reviewed();
        queue.rerun("acme/widgets", sha, 7);
        drain();
        assertThat(fake.conclusions).containsExactly("failure", "failure");
        assertThat(fake.checkRuns).hasSize(1);
        assertThat(fake.requests).anySatisfy(r -> {
            assertThat(r.method()).isEqualTo("PATCH");
            assertThat(r.body().path("status").asText()).isEqualTo("in_progress");
        });
    }

    @Test
    void aRerunOpensANewCheckWhenGitHubKeepsTheOldOneClosed() {
        reviewed();
        fake.refuseReopening = true;
        queue.rerun("acme/widgets", sha, 7);
        drain();
        assertThat(fake.checkRuns).hasSize(2)
                .allSatisfy(c -> assertThat(c.path("status").asText()).isEqualTo("completed"));
    }

    @Test
    void aPullRequestThatMovedOnNoLongerCountsOnItsOldCommit() throws Exception {
        reviewed();
        String next = push("class App {\n  // DANGER ancien\n  void f() { ok(); }\n}\n",
                "@@ -1,3 +1,4 @@\n class App {\n   // DANGER ancien\n+  void f() { ok(); }\n }");
        enqueue("d-2", next);
        worker.runOnce();
        noChange();
        secondPullRequest();
        assertVerdict(sha, "success");
        assertVerdict(next, "success");
    }

    // --- Décisions humaines ------------------------------------------------------------------------------------

    @Test
    void dismissingAfterAFailedReanalysisDoesNotReviveTheOldVerdict() {
        reviewed();
        worker = workerWith(List.of(new BrokenScanner("semgrep")), always(ISSUE), agent(30, "1.00"));
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, BASE_2, true), 1);
        worker.runOnce();
        dismiss("FAUX_POSITIF");
        drain();
        assertVerdict(sha, "failure");
        assertThat(lastCheck(sha).path("output").path("title").asText()).contains("n'a pas été vérifiée");
    }

    @Test
    void dismissingWhileAReanalysisIsPendingWaitsForItsResult() {
        reviewed();
        worker = workerWith(List.of(new BrokenScanner("semgrep")), always(ISSUE), agent(30, "1.00"));
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, BASE_2, true), 3);
        worker.runOnce(); // échec passager, nouvel essai planifié
        dismiss("FAUX_POSITIF");
        assertThat(worker.runOnce()).isFalse();
        assertThat(lastCheck(sha).path("status").asText()).isEqualTo("in_progress");
        agentWorker();
        drain();
        assertVerdict(sha, "success"); // l'analyse a abouti, et la seule alerte est écartée
    }

    /** La personne rétablit l'alerte pendant que le même code est réanalysé : l'alerte n'a donc aucun verdict. */
    @Test
    void anAlertRestoredDuringAnAnalysisBlocksAgain() throws Exception {
        reviewed();
        dismiss("FAUX_POSITIF");
        drain();
        assertVerdict(sha, "success");
        var g = props.github();
        var testProps = new SentinelProperties(props.webhook(), new SentinelProperties.Github(42, null, fake.url(),
                "file://" + tmp.resolve("git"), g.checkName()), props.scan(), props.queue(), agent(30, "1.00"));
        var real = new AgentReviewPublisher(testProps, github, store, new TriageAgent(always(ISSUE)));
        ReviewPipeline.Publisher slow = ctx -> {
            jdbc.sql("DELETE FROM alerte_exception").update();
            return real.publish(ctx);
        };
        pipeline = new ReviewPipeline(testProps, queue, store, github,
                new GitCheckout(Duration.ofSeconds(30), List.of("file")),
                List.of(new GrepScanner("semgrep", "DANGER", seen)), slow);
        worker = new ReviewWorker(queue, pipeline, store, testProps);
        String next = emptyCommit();
        enqueue("d-2", next);
        drain();
        assertVerdict(next, "failure");
    }

    @Test
    void anExpiredAcceptedRiskTurnsTheCheckRedWithoutAnyPush() {
        reviewed();
        dismiss("RISQUE_ACCEPTE");
        drain();
        assertVerdict(sha, "success");
        jdbc.sql("UPDATE alerte_exception SET expire_le = now() - interval '1 second'").update();
        drain();
        assertVerdict(sha, "failure");
        int published = fake.conclusions.size();
        drain();
        assertThat(fake.conclusions).hasSize(published); // signalée une fois, pas à chaque passage
    }

    /** Ce que voit la personne qui relit la PR après une alerte écartée, surtout par l'auteur lui-même. */
    @Test
    void theCheckSaysWhatWasDismissedAndByWhom() {
        reviewed();
        dismiss("RISQUE_ACCEPTE");
        drain();
        String summary = lastCheck(sha).path("output").path("summary").asText();
        assertThat(summary).contains("`App.java:3` — risque accepté, alice").doesNotContain("auteur de cette PR")
                .doesNotContain("validé en réunion"); // la justification reste dans la console
        fake.pullAuthor = "Alice";
        ledger.oweForAlert(jdbc.sql("SELECT repository_id FROM alerte_exception").query(Long.class).single(),
                jdbc.sql("SELECT contexte_hash FROM alerte_exception").query(String.class).single());
        drain();
        assertThat(lastCheck(sha).path("output").path("summary").asText()).contains("écartée par l'auteur de cette PR");
    }

    // --- Rien ne reste « en cours » ------------------------------------------------------------------------------

    @Test
    void aRateLimitedConclusionIsRetriedUntilGitHubAcceptsIt() {
        agentWorker();
        fake.limitCheckPatches.set(6);
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("done/1");
        assertThat(lastCheck(sha).path("status").asText()).isEqualTo("in_progress");
        assertThat(worker.runOnce()).isFalse(); // on attend avant de réessayer
        drain();
        assertVerdict(sha, "failure");
        assertThat(fake.checkRuns).hasSize(1);
        assertThat(fake.reviews).hasSize(1);
    }

    @Test
    void aWorkerThatDiedBetweenTheReviewAndTheCheckIsMadeUpFor() {
        agentWorker();
        fake.limitCheckPatches.set(1); // tient lieu de l'arrêt du processus juste après la publication
        enqueue("d-1", sha);
        worker.runOnce();
        jdbc.sql("UPDATE scan_job SET status = 'running', attempts = 3, lock_token = gen_random_uuid(), "
                + "locked_until = now() - interval '1 minute'").update();
        drain();
        assertThat(jobStatus()).isEqualTo("dead/3");
        assertVerdict(sha, "failure");
        assertThat(lastCheck(sha).path("output").path("title").asText()).contains("Faille critique"); // la revue existe
        assertThat(fake.reviews).hasSize(1);
    }

    @Test
    void aPushBetweenTwoAttemptsClosesTheCheckOfTheOldCommit() throws Exception {
        worker = workerWith(List.of(new BrokenScanner("semgrep")));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(lastCheck(sha).path("status").asText()).isEqualTo("in_progress");
        agentWorker();
        String next = emptyCommit();
        enqueue("d-2", next);
        drain();
        assertVerdict(sha, "cancelled");
        assertVerdict(next, "failure");
    }

    @Test
    void retargetingOverQuotaDoesNotLiftABlock() {
        reviewed();
        var testProps = new SentinelProperties(props.webhook(), new SentinelProperties.Github(42, null, fake.url(),
                "file://" + tmp.resolve("git"), props.github().checkName()), props.scan(), props.queue(), agent(30, "1.00"));
        pipeline = new ReviewPipeline(testProps, queue, store, github,
                new GitCheckout(Duration.ofSeconds(30), List.of("file")), List.of(),
                new RawCommentPublisher(github, store, null), id -> new QuotaPolicy.Quota(false, 50, 50), null);
        worker = new ReviewWorker(queue, pipeline, store, testProps);
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, BASE_2, true), 3);
        drain();
        assertVerdict(sha, "failure");
        assertThat(jdbc.sql("SELECT statut || '/' || check_publie FROM review ORDER BY id").query(String.class).list())
                .containsExactly("TERMINEE/failure", "IGNOREE/failure");
    }

    /** Pendant un déploiement, l'ancien worker peut clore sans la faire une analyse demandée par la nouvelle API. */
    @Test
    void anAnalysisIgnoredByAnOlderWorkerIsPickedUp() {
        reviewed();
        assertThat(queue.recoverIgnoredRequests()).isZero();
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, BASE_2, true), 3);
        jdbc.sql("UPDATE scan_job SET status = 'done'").update();
        assertThat(queue.recoverIgnoredRequests()).isEqualTo(1);
        drain();
        assertThat(seen).hasSize(2);
        assertVerdict(sha, "failure");
    }

    // --- Quel code une décision couvre ---------------------------------------------------------------------------

    String context(Path dir, int line) {
        return new Fingerprints(dir).context(new Finding("semgrep", "sqli", "ERROR", "A.java", line, "m"));
    }

    @Test
    void aDismissalFollowsTheCodeWhateverItsEncoding() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("latin"));
        Files.write(dir.resolve("A.java"), "// café\nx\nsafe(CONST);\n".getBytes(StandardCharsets.ISO_8859_1));
        String before = context(dir, 3);
        Files.write(dir.resolve("A.java"), "// café\nx\nexec(input);\n".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(context(dir, 3)).isNotNull().isNotEqualTo(before);
        assertThat(context(dir, 99)).isNull(); // introuvable : on ne peut pas l'écarter
        Files.delete(dir.resolve("A.java"));
        assertThat(context(dir, 3)).isNull();
    }

    @Test
    void copyingADismissedBlockBringsBothAlertsBack() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("copy"));
        String block = "a\nb\nc\nexec(q);\nd\ne\nf\n";
        Files.writeString(dir.resolve("A.java"), "guard();\n" + block);
        String dismissed = context(dir, 5);
        Files.writeString(dir.resolve("A.java"), "open();\n" + block + "guard();\n" + block);
        // Même placée AVANT l'originale, la copie n'hérite pas de la décision.
        assertThat(List.of(context(dir, 5), context(dir, 13))).doesNotContain(dismissed).doesNotHaveDuplicates();
    }

    @Test
    void movingTheLineOutOfItsBlockIsAChange() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("indent"));
        Files.writeString(dir.resolve("A.java"), "if admin:\n    exec(q)\n");
        String before = context(dir, 2);
        Files.writeString(dir.resolve("A.java"), "if admin:\nexec(q)\n");
        assertThat(context(dir, 2)).isNotEqualTo(before);
    }

    // --- Commentaires ------------------------------------------------------------------------------------------------

    @Test
    void aSecondCopyOfACommentedLineIsANewProblem() throws Exception {
        reviewed();
        String second = push("class App {\n  // DANGER ancien\n  void f() { run(); } // DANGER\n}\nclass Admin {\n  int a;\n"
                + "  void f() { run(); } // DANGER\n}\n", "@@ -1,3 +1,8 @@\n class App {\n   // DANGER ancien\n"
                + "+  void f() { run(); } // DANGER\n }\n+class Admin {\n+  int a;\n+  void f() { run(); } // DANGER\n+}");
        enqueue("d-2", second);
        worker.runOnce();
        assertThat(fake.reviews).hasSize(2);
        assertThat(fake.reviews.getLast().path("comments")).hasSize(1);
        enqueue("d-3", emptyCommit());
        worker.runOnce();
        assertThat(fake.reviews).hasSize(2); // les deux sont maintenant connues
    }

    @Test
    void aReviewWithoutTheAgentInBetweenDoesNotRepeatEveryComment() throws Exception {
        reviewed();
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "0.00"));
        enqueue("d-2", emptyCommit()); // budget du jour atteint : alertes brutes
        worker.runOnce();
        assertThat(fake.comments).hasSize(1);
        agentWorker();
        enqueue("d-3", emptyCommit());
        worker.runOnce();
        assertThat(fake.reviews.stream().mapToInt(r -> r.path("comments").size()).sum()).isEqualTo(1);
    }

    @Test
    void anAbandonedAnalysisShowsInTheConsoleButIsNeitherBilledNorCountedAsAFlaw() {
        worker = workerWith(List.of(new BrokenScanner("semgrep")));
        enqueue("d-1", sha);
        drain();
        assertVerdict(sha, "failure");
        assertThat(jdbc.sql("SELECT statut || '/' || check_publie || '/' || bloquante FROM review").query(String.class)
                .list()).containsExactly("ECHEC/failure/false");
        assertThat(subscriptions.reviewsThisMonth(99)).isZero();
        // Un nouvel essai demandé par un simple « reopened » n'est pas pris pour une revue déjà faite.
        agentWorker();
        enqueue("d-2", sha);
        drain();
        assertThat(fake.reviews).hasSize(1);
    }

    @org.springframework.beans.factory.annotation.Autowired
    io.prsentinel.billing.SubscriptionStore subscriptions;
}
