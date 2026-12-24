package io.prsentinel.review;

import static io.prsentinel.support.LocalGit.git;
import static org.assertj.core.api.Assertions.assertThat;

import io.prsentinel.agent.TriageAgent;
import io.prsentinel.config.SentinelProperties;
import io.prsentinel.support.FakeChatModel;
import java.math.BigDecimal;
import io.prsentinel.github.GitHubAppClient;
import io.prsentinel.scan.Finding;
import io.prsentinel.scan.GitCheckout;
import io.prsentinel.scan.ScanResult;
import io.prsentinel.scan.Scanner;
import io.prsentinel.support.FakeGitHub;
import io.prsentinel.support.PostgresTestBase;
import io.prsentinel.webhook.JobQueue;
import io.prsentinel.webhook.NewJob;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/** Bout en bout : file PostgreSQL → worker → clone réel → scanners → filtre du diff → base → GitHub. */
class ReviewPipelineTest extends PostgresTestBase {

    /** Scanner factice : signale chaque ligne contenant {@code needle} dans le code cloné. */
    record GrepScanner(String name, String needle, List<Path> seenSources) implements Scanner {
        @Override
        public ScanResult scan(Path source, Path workdir) {
            seenSources.add(source);
            try (Stream<Path> files = Files.walk(source)) {
                List<Finding> found = new ArrayList<>();
                for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                    List<String> lines = Files.readAllLines(p);
                    for (int i = 0; i < lines.size(); i++) {
                        if (lines.get(i).contains(needle)) {
                            found.add(new Finding(name, "needle", "HIGH", source.relativize(p).toString(), i + 1,
                                    lines.get(i).strip()));
                        }
                    }
                }
                return ScanResult.ok(name, found);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    record BrokenScanner(String name) implements Scanner {
        @Override
        public ScanResult scan(Path source, Path workdir) {
            throw new IllegalStateException("bug");
        }
    }

    @Autowired
    JobQueue queue;
    @Autowired
    ReviewStore store;
    @Autowired
    SentinelProperties props;

    @TempDir
    Path tmp;
    FakeGitHub fake;
    Path repo;
    String sha;
    List<Path> seen = new ArrayList<>();
    ReviewWorker worker;
    ReviewPipeline pipeline;
    GitHubAppClient github;

    @BeforeEach
    void setUp() throws Exception {
        fake = new FakeGitHub();
        repo = Files.createDirectories(tmp.resolve("git/acme/widgets.git"));
        git(repo, "init", "--quiet", "-b", "main");
        Files.writeString(repo.resolve("App.java"), "class App {\n  // DANGER ancien\n  void f() { run(); } // DANGER\n}\n");
        Files.writeString(repo.resolve(".gitleaksignore"), "App.java\n");
        git(repo, "add", ".");
        git(repo, "commit", "--quiet", "-m", "pr");
        sha = git(repo, "rev-parse", "HEAD");
        // La PR ne modifie que la ligne 3 : l'alerte de la ligne 2 (code existant) doit être écartée.
        fake.prFiles.put("App.java", "@@ -1,3 +1,4 @@\n class App {\n   // DANGER ancien\n+  void f() { run(); } // DANGER\n }");
        github = new GitHubAppClient(42, FakeGitHub.privateKeyPem(), fake.url(), HttpClient.newHttpClient(),
                Clock.systemUTC());
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen), new BrokenScanner("trivy")));
    }

    ReviewWorker workerWith(List<Scanner> scanners) {
        return workerWith(scanners, null, props.agent());
    }

    ReviewWorker workerWith(List<Scanner> scanners, FakeChatModel model, SentinelProperties.Agent agent) {
        var g = props.github();
        var testProps = new SentinelProperties(props.webhook(),
                new SentinelProperties.Github(42, null, fake.url(), "file://" + tmp.resolve("git"), g.checkName()),
                props.scan(), props.queue(), agent);
        ReviewPipeline.Publisher publisher = model == null ? new RawCommentPublisher(github, store, "PR Sentinel", null)
                : new AgentReviewPublisher(testProps, github, store, new TriageAgent(model));
        pipeline = new ReviewPipeline(testProps, queue, store, github,
                new GitCheckout(Duration.ofSeconds(30), List.of("file")), scanners, publisher);
        return new ReviewWorker(queue, pipeline, store, testProps);
    }

    @AfterEach
    void tearDown() {
        fake.close();
    }

    void enqueue(String delivery, String headSha) {
        queue.enqueue(new NewJob(delivery, 99, "acme/widgets", 7, headSha, "0".repeat(40)), 3);
    }

    String jobStatus() {
        return jdbc.sql("SELECT status || '/' || attempts FROM scan_job ORDER BY id DESC LIMIT 1").query(String.class)
                .single();
    }

    @Test
    void webhookJobToRawComment() {
        enqueue("d-1", sha);
        assertThat(worker.runOnce()).isTrue();
        assertThat(worker.runOnce()).isFalse();

        assertThat(fake.comments).hasSize(1);
        String body = fake.comments.getFirst().path("body").asText();
        assertThat(body).startsWith(GitHubAppClient.MARKER).contains(sha.substring(0, 12))
                .contains("| HIGH | `needle` | `App.java:3` |").doesNotContain("App.java:2")
                .contains("| trivy | ⚠️ échec : erreur interne \\(IllegalStateException\\) |");
        assertThat(jobStatus()).isEqualTo("done/1");
        assertThat(jdbc.sql("SELECT statut FROM review").query(String.class).single()).isEqualTo("TERMINEE");
        // Mode brut : check run en échec (alerte HIGH non triée + scanner en échec).
        assertThat(fake.checkRuns).hasSize(1);
        assertThat(fake.checkRuns.getFirst().path("conclusion").asText()).isEqualTo("failure");
        assertThat(jdbc.sql("SELECT fichier || ':' || ligne || ':' || length(extrait_hash) FROM finding")
                .query(String.class).list()).containsExactly("App.java:3:64");
        // Overrides supprimés avant le scan, dossier de travail supprimé après.
        assertThat(seen).hasSize(1);
        assertThat(seen.getFirst()).doesNotExist();
    }

    @Test
    void overQuotaPostsNeutralCheckWithoutScanning() {
        var g = props.github();
        var testProps = new SentinelProperties(props.webhook(),
                new SentinelProperties.Github(42, null, fake.url(), "file://" + tmp.resolve("git"), g.checkName()),
                props.scan(), props.queue(), props.agent());
        List<Path> scanned = new java.util.ArrayList<>();
        pipeline = new ReviewPipeline(testProps, queue, store, github,
                new GitCheckout(Duration.ofSeconds(30), List.of("file")),
                List.of(new GrepScanner("semgrep", "DANGER", scanned)),
                new RawCommentPublisher(github, store, "PR Sentinel", null),
                id -> new io.prsentinel.billing.QuotaPolicy.Quota(false, 50, 50), "https://front.example/console/facturation");
        worker = new ReviewWorker(queue, pipeline, store, testProps);
        enqueue("d-1", sha);
        assertThat(worker.runOnce()).isTrue();

        assertThat(scanned).isEmpty(); // ni clone ni scan
        assertThat(fake.comments).isEmpty();
        assertThat(fake.checkRuns).singleElement().satisfies(c -> {
            assertThat(c.path("conclusion").asText()).isEqualTo("neutral");
            assertThat(c.path("output").path("summary").asText()).contains("n'a pas été analysée")
                    .contains("https://front.example/console/facturation");
        });
        assertThat(jdbc.sql("SELECT statut FROM review").query(String.class).single()).isEqualTo("IGNOREE");
        assertThat(jobStatus()).isEqualTo("done/1");
        // Un nouvel essai du même commit ne republie rien.
        enqueue("d-2", sha);
        worker.runOnce();
        assertThat(fake.checkRuns).hasSize(1);
    }

    @Test
    void pathsIgnoredByTheBaseBranchConfigAreNotReported() {
        // Fichier de la branche cible : App.java ignoré.
        fake.repoFiles.put(".prsentinel.yml@" + "0".repeat(40), "ignorer:\n  - \"App.java\"\n");
        enqueue("d-1", sha);
        assertThat(worker.runOnce()).isTrue();
        String body = fake.comments.getFirst().path("body").asText();
        assertThat(body).doesNotContain("App.java:3").contains("1 alerte(s) dans des chemins exclus par `.prsentinel.yml`");
    }

    @Test
    void aConfigAddedByThePullRequestItselfIsNotTrusted() {
        // Même fichier, mais seulement à la tête de la PR : sans effet.
        fake.repoFiles.put(".prsentinel.yml@" + sha, "ignorer:\n  - \"**\"\n");
        enqueue("d-1", sha);
        assertThat(worker.runOnce()).isTrue();
        assertThat(fake.comments.getFirst().path("body").asText()).contains("App.java:3").doesNotContain("chemins exclus");
    }

    @Test
    void anInvalidConfigIgnoresNothing() {
        fake.repoFiles.put(".prsentinel.yml@" + "0".repeat(40), "ignorer: [\"App.java\"\n");
        enqueue("d-1", sha);
        assertThat(worker.runOnce()).isTrue();
        assertThat(fake.comments.getFirst().path("body").asText()).contains("App.java:3");
    }

    @Test
    void secondPushUpdatesSameComment() throws Exception {
        enqueue("d-1", sha);
        worker.runOnce();
        Files.writeString(repo.resolve("App.java"), "class App {\n  void f() { ok(); }\n}\n");
        git(repo, "commit", "--quiet", "-am", "fix");
        String fixed = git(repo, "rev-parse", "HEAD");
        enqueue("d-2", fixed);
        worker.runOnce();
        assertThat(fake.comments).hasSize(1);
        assertThat(fake.comments.getFirst().path("body").asText()).contains(fixed.substring(0, 12))
                .doesNotContain("needle");
        assertThat(fake.requests).anyMatch(r -> r.method().equals("PATCH"));
    }

    @Test
    void transientGitHubFailureRequeuesPermanentGoesDead() {
        enqueue("d-1", sha);
        fake.failWith = 500;
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("queued/1");

        jdbc.sql("UPDATE scan_job SET run_after = now()").update();
        fake.failWith = 404;
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("dead/2");
    }

    @Test
    void unauthorizedInvalidatesCachedToken() {
        enqueue("d-1", sha);
        fake.failWith = 401;
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("queued/1");
        jdbc.sql("UPDATE scan_job SET run_after = now()").update();
        fake.failWith = null;
        int before = fake.tokenCalls.get();
        worker.runOnce();
        assertThat(fake.tokenCalls.get()).isGreaterThan(before);
        assertThat(jobStatus()).isEqualTo("done/2");
    }

    @Test
    void allScannersFailingIsRetriedWithoutReview() {
        worker = workerWith(List.of(new BrokenScanner("semgrep"), new BrokenScanner("trivy")));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("queued/1");
        assertThat(jdbc.sql("SELECT last_error FROM scan_job").query(String.class).single())
                .startsWith("AllScannersFailedException");
        assertThat(jdbc.sql("SELECT count(*) FROM review").query(Integer.class).single()).isZero();
        assertThat(fake.comments).isEmpty();
    }

    @Test
    void checkoutFailureIsRetried() {
        enqueue("d-1", "f".repeat(40));
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("queued/1");
        assertThat(jdbc.sql("SELECT last_error FROM scan_job").query(String.class).single()).startsWith("CheckoutException");
    }

    @Test
    void staleJobSkippedBeforeCloning() throws Exception {
        enqueue("d-1", sha);
        var job = queue.claim(Duration.ofSeconds(60)).orElseThrow();
        enqueue("d-2", "c".repeat(40)); // push plus récent pendant que la tâche attend
        pipeline.process(job);
        assertThat(seen).isEmpty();
        assertThat(fake.comments).isEmpty();
        assertThat(fake.tokenCalls.get()).isZero();
    }

    // --- Agent IA : revue GitHub et check run ---------------------------------------------------

    SentinelProperties.Agent agent(int maxFindings, String budget) {
        var a = props.agent();
        return new SentinelProperties.Agent(true, "gpt-4o-mini", "gpt-4o", maxFindings, 5, new BigDecimal(budget),
                a.inputPricePerMillion(), a.outputPricePerMillion(), a.strongInputPricePerMillion(),
                a.strongOutputPricePerMillion(), a.timeBudget());
    }

    @Test
    void criticalFindingGetsStrongModelSecondOpinionSuggestionAndBlockingCheck() {
        FakeChatModel model = new FakeChatModel()
                .reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE", "  void f() { runSafe(); } // ok", 0.9), 1000, 100)
                .reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE", "  void f() { runSafe(); }", 0.95), 1200, 120);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();

        assertThat(model.prompts).hasSize(2);
        assertThat(model.model(0)).isEqualTo("gpt-4o-mini");
        assertThat(model.model(1)).isEqualTo("gpt-4o");
        var review = fake.reviews.getFirst();
        assertThat(review.path("commit_id").asText()).isEqualTo(sha);
        assertThat(review.path("body").asText()).contains("Faille critique détectée", "| 1 | 0 | 0 | 0 |");
        var comment = review.path("comments").get(0);
        assertThat(comment.path("path").asText()).isEqualTo("App.java");
        assertThat(comment.path("line").asInt()).isEqualTo(3);
        assertThat(comment.path("body").asText()).startsWith("**CRITIQUE**")
                .contains("```suggestion\n  void f() { runSafe(); }\n```")
                .contains("confiance 0,95", "gpt-4o");
        assertThat(fake.checkRuns.getFirst().path("conclusion").asText()).isEqualTo("failure");
        assertThat(fake.checkRuns.getFirst().path("name").asText()).isEqualTo("PR Sentinel");
        assertThat(jdbc.sql("SELECT decision || '/' || gravite || '/' || modele FROM verdict").query(String.class)
                .single()).isEqualTo("VRAI_PROBLEME/CRITIQUE/gpt-4o");
        assertThat(jdbc.sql("SELECT bloquante AND cout_usd > 0 AND tokens_entree = 2200 AND tokens_sortie = 220 FROM review")
                .query(Boolean.class).single()).isTrue();
        assertThat(fake.comments).isEmpty(); // pas de commentaire brut quand l'agent a publié
        // Le secret du dépôt n'a jamais été envoyé au modèle.
        assertThat(model.prompts.getFirst().getContents()).contains("<<<EXTRAIT DU CODE").contains("> 3:");
    }

    @Test
    void falsePositiveNotCommentedAndCheckPasses() {
        // Alerte HIGH écartée par le petit modèle : le modèle fort doit confirmer avant qu'elle soit écartée.
        FakeChatModel model = new FakeChatModel().reply(FakeChatModel.verdict("FAUX_POSITIF", "BASSE", null, 0.9), 500, 50)
                .reply(FakeChatModel.verdict("FAUX_POSITIF", "BASSE", null, 0.92), 600, 60);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(model.prompts).hasSize(2);
        assertThat(model.model(1)).isEqualTo("gpt-4o");
        var review = fake.reviews.getFirst();
        assertThat(review.path("comments")).isEmpty();
        assertThat(review.path("body").asText()).contains("Faux positifs écartés (1)", "Aucun problème de sécurité confirmé");
        assertThat(fake.checkRuns.getFirst().path("conclusion").asText()).isEqualTo("success");
    }

    @Test
    void dailyBudgetReachedFallsBackToRawAlerts() {
        FakeChatModel model = new FakeChatModel();
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "0.01"));
        long installation = jdbc.sql("INSERT INTO installation (github_installation_id) VALUES (99) RETURNING id")
                .query(Long.class).single();
        long repoId = jdbc.sql("INSERT INTO repository (installation_id, nom_complet) VALUES (?, 'acme/widgets') RETURNING id")
                .param(installation).query(Long.class).single();
        jdbc.sql("INSERT INTO review (repository_id, pr_numero, commit_sha, cout_usd) VALUES (?, 1, ?, 0.02)")
                .params(repoId, "d".repeat(40)).update();
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(model.prompts).isEmpty();
        assertThat(fake.reviews).isEmpty();
        assertThat(fake.comments.getFirst().path("body").asText()).contains("Budget IA quotidien atteint");
    }

    @Test
    void findingsBeyondCapAreListedUntriaged() throws Exception {
        Files.writeString(repo.resolve("App.java"), "class App {\n  a(); // DANGER\n  b(); // DANGER\n}\n");
        git(repo, "commit", "--quiet", "-am", "two");
        String two = git(repo, "rev-parse", "HEAD");
        fake.prFiles.put("App.java", "@@ -1,1 +1,4 @@\n class App {\n+  a(); // DANGER\n+  b(); // DANGER\n }");
        FakeChatModel model = new FakeChatModel().reply(FakeChatModel.verdict("A_VERIFIER", "MOYENNE", null, 0.4), 10, 10);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(1, "1.00"));
        enqueue("d-1", two);
        worker.runOnce();
        assertThat(model.prompts).hasSize(1);
        var review = fake.reviews.getFirst();
        assertThat(review.path("body").asText()).contains("Alertes non triées (1", "| 0 | 1 | 0 | 1 |");
        assertThat(review.path("comments").get(0).path("body").asText()).contains("à vérifier")
                .doesNotContain("suggestion");
    }

    @Test
    void modelOutageRetriesTheJob() {
        FakeChatModel model = new FakeChatModel(); // aucune réponse : le modèle « tombe »
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("queued/1");
        assertThat(jdbc.sql("SELECT statut FROM review").query(String.class).single()).isEqualTo("ECHEC");
        assertThat(fake.reviews).isEmpty();
    }

    // --- Régressions des revues -------------------------------------------------------------------

    @Test
    void leaseLostBeforePublishPublishesNothing() throws Exception {
        enqueue("d-1", sha);
        var job = queue.claim(Duration.ofSeconds(60)).orElseThrow();
        jdbc.sql("UPDATE scan_job SET lock_token = gen_random_uuid()").update(); // un autre worker a repris la tâche
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> pipeline.process(job))
                .isInstanceOf(ReviewPipeline.LeaseLostException.class);
        assertThat(fake.comments).isEmpty();
        assertThat(fake.checkRuns).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM review").query(Integer.class).single()).isZero();
    }

    @Test
    void retryOfAlreadyPublishedCommitDoesNotRepublish() {
        FakeChatModel model = new FakeChatModel();
        model.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("A_VERIFIER", "MOYENNE", null, 0.5), 10, 1);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        enqueue("d-2", sha); // même commit : livraison « reopened », la tâche terminée est remise en file
        worker.runOnce();
        assertThat(fake.reviews).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM review").query(Integer.class).single()).isEqualTo(1);
        assertThat(jobStatus()).isEqualTo("done/1");
    }

    @Test
    void untriagedSeriousFindingFailsTheCheck() {
        // Réponses invalides du petit modèle puis du modèle fort.
        FakeChatModel model = new FakeChatModel().reply("pas du json", 10, 1).reply("{}", 10, 1)
                .reply("pas du json", 10, 1).reply("{}", 10, 1);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.checkRuns.getFirst().path("conclusion").asText()).isEqualTo("failure");
        assertThat(fake.checkRuns.getFirst().path("output").path("title").asText()).contains("incomplète");
        assertThat(jdbc.sql("SELECT cout_usd > 0 FROM review").query(Boolean.class).single()).isTrue();
    }

    @Test
    void fileWithoutPatchKeepsFindingsWithoutLineComments() {
        fake.prFiles.put("App.java", ""); // diff trop gros : GitHub ne fournit pas le patch
        FakeChatModel model = new FakeChatModel();
        model.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("VRAI_PROBLEME", "HAUTE", null, 0.8), 10, 1);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        // Les deux lignes DANGER sont gardées (on ne sait pas ce qui a changé) mais aucune n'est commentable.
        assertThat(jdbc.sql("SELECT count(*) FROM finding").query(Integer.class).single()).isEqualTo(2);
        assertThat(fake.reviews.getFirst().path("comments")).isEmpty();
    }

    @Test
    void dangerousSuggestionIsNotPublished() {
        FakeChatModel model = new FakeChatModel();
        model.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("VRAI_PROBLEME", "HAUTE",
                "  void f() { Runtime.getRuntime().exec(cmd); }", 0.8), 10, 1);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        String body = fake.reviews.getFirst().path("comments").get(0).path("body").asText();
        assertThat(body).doesNotContain("```suggestion").contains("Correctif non publié");
    }

    @Test
    void staleInProgressReviewsAreReaped() {
        long installation = jdbc.sql("INSERT INTO installation (github_installation_id) VALUES (5) RETURNING id")
                .query(Long.class).single();
        long repoId = jdbc.sql("INSERT INTO repository (installation_id, nom_complet) VALUES (?, 'a/b') RETURNING id")
                .param(installation).query(Long.class).single();
        jdbc.sql("INSERT INTO review (repository_id, pr_numero, commit_sha, debut) VALUES (?, 1, ?, now() - interval '2 hours')")
                .params(repoId, "e".repeat(40)).update();
        assertThat(store.reapStale(Duration.ofMinutes(30))).isEqualTo(1);
        assertThat(jdbc.sql("SELECT statut FROM review").query(String.class).single()).isEqualTo("ECHEC");
    }

    // --- Régressions du test réel sur la PR #3 ---------------------------------------------------

    /** Reproduit la PR #3 : la requête est construite ligne 2, Semgrep signale l'appel ligne 3. */
    String sqliCommit() throws Exception {
        Files.writeString(repo.resolve("UserRepository.java"), """
                class UserRepository {
                    List<String> find(String email) { String sql = "SELECT name FROM users WHERE email = '" + email + "'";
                        return jdbc.queryForList(sql, String.class); } // SINK
                }
                """);
        git(repo, "add", ".");
        git(repo, "commit", "--quiet", "-m", "sqli");
        fake.prFiles.clear();
        fake.prFiles.put("UserRepository.java", "@@ -0,0 +1,4 @@\n+class UserRepository {\n+    List<String> find(String email) "
                + "{ String sql = \"...\";\n+        return jdbc.queryForList(sql, String.class); } // SINK\n+}");
        return git(repo, "rev-parse", "HEAD");
    }

    @Test
    void underratedHighIssueEscalatedToStrongModelAndBlocks() throws Exception {
        String sqli = sqliCommit();
        String fix = "    List<String> find(String email) { String sql = \"SELECT name FROM users WHERE email = ?\";\n"
                + "        return jdbc.queryForList(sql, String.class, email); }";
        FakeChatModel model = new FakeChatModel()
                .reply(FakeChatModel.verdict("VRAI_PROBLEME", "HAUTE", fix, 0.8, 2, 3), 1000, 100)
                .reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE", fix, 0.95, 2, 3), 1200, 120);
        worker = workerWith(List.of(new GrepScanner("semgrep", "SINK", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sqli);
        worker.runOnce();

        assertThat(model.prompts).hasSize(2);
        assertThat(model.model(1)).isEqualTo("gpt-4o"); // HAUTE sur alerte grave : second avis
        assertThat(fake.checkRuns.getFirst().path("conclusion").asText()).isEqualTo("failure");
        var comment = fake.reviews.getFirst().path("comments").get(0);
        // La suggestion couvre exactement les lignes 2 et 3 : l'appliquer ne laisse pas l'ancienne requête.
        assertThat(comment.path("start_line").asInt()).isEqualTo(2);
        assertThat(comment.path("line").asInt()).isEqualTo(3);
        assertThat(comment.path("start_side").asText()).isEqualTo("RIGHT");
        assertThat(comment.path("body").asText()).contains("```suggestion\n" + fix + "\n```", "(lignes 2 à 3)");

        // Indentation rétablie quand le modèle a rogné la 1re ligne.
        FakeChatModel trimmed = new FakeChatModel();
        trimmed.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE",
                fix.stripLeading(), 0.95, 2, 3), 10, 1);
        Files.writeString(repo.resolve("UserRepository.java"), Files.readString(repo.resolve("UserRepository.java")) + "\n");
        git(repo, "commit", "--quiet", "-am", "touch");
        worker = workerWith(List.of(new GrepScanner("semgrep", "SINK", seen)), trimmed, agent(30, "1.00"));
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 8, git(repo, "rev-parse", "HEAD"), "0".repeat(40)), 3);
        worker.runOnce();
        assertThat(fake.reviews.get(1).path("comments").get(0).path("body").asText())
                .contains("```suggestion\n" + fix + "\n```");
    }

    @Test
    void multiLineFixWithoutBlockIsShownButNotApplicable() throws Exception {
        String sqli = sqliCommit();
        FakeChatModel model = new FakeChatModel();
        model.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE",
                "String sql = \"SELECT name FROM users WHERE email = ?\";\nreturn jdbc.queryForList(sql, String.class, email);",
                0.9), 10, 1);
        worker = workerWith(List.of(new GrepScanner("semgrep", "SINK", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sqli);
        worker.runOnce();
        var comment = fake.reviews.getFirst().path("comments").get(0);
        assertThat(comment.has("start_line")).isFalse();
        assertThat(comment.path("line").asInt()).isEqualTo(3);
        assertThat(comment.path("body").asText()).doesNotContain("```suggestion").contains("Piste de correctif");
    }

    @Test
    void fixBlockOutsideChangedLinesIsNotApplicable() throws Exception {
        String sqli = sqliCommit();
        fake.prFiles.put("UserRepository.java", "@@ -1,3 +1,4 @@\n class UserRepository {\n     List<String> find(String email) "
                + "{ String sql = \"...\";\n+        return jdbc.queryForList(sql, String.class); } // SINK\n }");
        FakeChatModel model = new FakeChatModel();
        model.fallback = new FakeChatModel.Reply(FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE",
                "a();\nb();", 0.9, 2, 3), 10, 1); // la ligne 2 n'est pas modifiée par la PR
        worker = workerWith(List.of(new GrepScanner("semgrep", "SINK", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sqli);
        worker.runOnce();
        assertThat(fake.reviews.getFirst().path("comments").get(0).path("body").asText())
                .doesNotContain("```suggestion").contains("Piste de correctif");
    }

    // --- Cycle de vie du check ---------------------------------------------------------------------

    static final String ISSUE = FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE", null, 0.9);

    static FakeChatModel always(String verdict) {
        FakeChatModel m = new FakeChatModel();
        m.fallback = new FakeChatModel.Reply(verdict, 10, 1);
        return m;
    }

    String push(String content, String patch) throws Exception {
        Files.writeString(repo.resolve("App.java"), content);
        git(repo, "commit", "--quiet", "--allow-empty", "-am", "push");
        fake.prFiles.put("App.java", patch);
        return git(repo, "rev-parse", "HEAD");
    }

    @Test
    void theCheckIsVisibleDuringTheAnalysisAndConcludedOnTheSameRun() {
        List<String> statusDuringScan = new ArrayList<>();
        Scanner spy = new Scanner() {
            @Override
            public String name() {
                return "semgrep";
            }

            @Override
            public ScanResult scan(Path source, Path workdir) {
                statusDuringScan.add(fake.checkRuns.getFirst().path("status").asText());
                return ScanResult.ok("semgrep", List.of());
            }
        };
        worker = workerWith(List.of(spy), new FakeChatModel(), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(statusDuringScan).containsExactly("in_progress");
        assertThat(fake.checkRuns).hasSize(1);
        assertThat(fake.checkRuns.getFirst().path("status").asText()).isEqualTo("completed");
        assertThat(fake.conclusions).containsExactly("success");
    }

    @Test
    void anAbandonedAnalysisFailsTheCheckInsteadOfStayingSilent() {
        worker = workerWith(List.of(new BrokenScanner("semgrep")));
        enqueue("d-1", sha);
        for (int i = 0; i < 3; i++) {
            worker.runOnce();
            jdbc.sql("UPDATE scan_job SET run_after = now()").update();
        }
        assertThat(jobStatus()).isEqualTo("dead/3");
        assertThat(fake.checkRuns).hasSize(1); // les trois essais partagent le même check
        assertThat(fake.conclusions).containsExactly("failure");
        var output = fake.checkRuns.getFirst().path("output");
        assertThat(output.path("title").asText()).contains("n'a pas été vérifiée");
        assertThat(output.path("summary").asText()).contains("Re-run").doesNotContain("IllegalState");
    }

    @Test
    void aWorkerThatDiedOnItsLastAttemptIsReportedToo() {
        enqueue("d-1", sha);
        jdbc.sql("UPDATE scan_job SET status = 'running', attempts = 3, lock_token = gen_random_uuid(), "
                + "locked_until = now() - interval '1 minute'").update();
        worker.runOnce();
        assertThat(jobStatus()).isEqualTo("dead/3");
        assertThat(fake.conclusions).containsExactly("failure");
    }

    @Test
    void aRefusedLineCommentStillPublishesTheFindings() {
        fake.rejectLineComments = true;
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.reviews).hasSize(1);
        assertThat(fake.reviews.getFirst().path("comments")).isEmpty();
        assertThat(fake.reviews.getFirst().path("body").asText()).contains("Sans commentaire de ligne", "App.java:3");
        assertThat(jobStatus()).isEqualTo("done/1");
        assertThat(fake.conclusions).containsExactly("failure");
    }

    @Test
    void aRetargetedPullRequestIsAnalysedAgain() {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        fake.prFiles.clear(); // vers une branche qui contient déjà le code : rien à signaler
        fake.prFiles.put("README.md", "@@ -1 +1 @@\n+x");
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.conclusions).containsExactly("success");

        fake.prFiles.put("App.java", "@@ -0,0 +1,4 @@\n+a\n+b\n+c\n+d"); // vers main : tout le fichier est nouveau
        queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, "1".repeat(40), true), 3);
        worker.runOnce();
        assertThat(fake.conclusions).containsExactly("success", "failure");
        // Un nouvel essai de cette même demande ne republie pas.
        jdbc.sql("UPDATE scan_job SET status = 'queued'").update();
        worker.runOnce();
        assertThat(fake.conclusions).hasSize(2);
    }

    @Test
    void aRetargetDuringTheAnalysisInvalidatesItsResult() {
        boolean[] done = {false};
        Scanner retargets = new Scanner() {
            @Override
            public String name() {
                return "semgrep";
            }

            @Override
            public ScanResult scan(Path source, Path workdir) {
                if (!done[0]) {
                    done[0] = true;
                    queue.enqueue(new NewJob("d-2", 99, "acme/widgets", 7, sha, "1".repeat(40), true), 3);
                }
                return ScanResult.ok("semgrep", List.of());
            }
        };
        worker = workerWith(List.of(retargets), new FakeChatModel(), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.reviews).isEmpty();
        assertThat(fake.conclusions).containsExactly("cancelled"); // jamais « success » pour l'ancienne base
        assertThat(jdbc.sql("SELECT base_sha FROM scan_job").query(String.class).single()).startsWith("1");
        worker.runOnce();
        assertThat(fake.conclusions).containsExactly("cancelled", "success");
        assertThat(jobStatus()).isEqualTo("done/1");
    }

    @Test
    void rerunReanalysesAnAlreadyReviewedCommitWithoutRepeatingComments() {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(queue.rerun("acme/widgets", sha, null)).isEqualTo(1);
        worker.runOnce();
        assertThat(seen).hasSize(2);
        assertThat(fake.reviews).hasSize(1);
        assertThat(fake.conclusions).containsExactly("failure", "failure");
        assertThat(queue.rerun("acme/widgets", "9".repeat(40), null)).isZero();
    }

    // --- Bruit --------------------------------------------------------------------------------------

    @Test
    void aSecondPushDoesNotRepeatCommentsAndAFixIsAnnounced() throws Exception {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.reviews.getFirst().path("comments")).hasSize(1);

        // Même faille, décalée d'une ligne : ni nouvelle revue, ni nouveau commentaire, mais un check à jour.
        String second = push("class App {\n  // DANGER ancien\n  int x;\n  void f() { run(); } // DANGER\n}\n",
                "@@ -1,3 +1,5 @@\n class App {\n   // DANGER ancien\n+  int x;\n+  void f() { run(); } // DANGER\n }");
        enqueue("d-2", second);
        worker.runOnce();
        assertThat(fake.reviews).hasSize(1);
        assertThat(fake.conclusions).containsExactly("failure", "failure");
        assertThat(fake.checkRuns.getLast().path("head_sha").asText()).isEqualTo(second);

        // Une nouvelle faille : seule la nouvelle est commentée, l'ancienne est rappelée dans le résumé.
        String third = push("class App {\n  // DANGER ancien\n  void g() { bad(); } // DANGER\n  void f() { run(); } // DANGER\n}\n",
                "@@ -1,3 +1,5 @@\n class App {\n   // DANGER ancien\n+  void g() { bad(); } // DANGER\n+  void f() { run(); } // DANGER\n }");
        enqueue("d-3", third);
        worker.runOnce();
        assertThat(fake.reviews).hasSize(2);
        assertThat(fake.reviews.get(1).path("comments")).hasSize(1);
        assertThat(fake.reviews.get(1).path("comments").get(0).path("line").asInt()).isEqualTo(3);
        assertThat(fake.reviews.get(1).path("body").asText()).contains("1 problème(s) déjà commenté(s)", "App.java:4");

        // Tout est corrigé : on le dit, une fois.
        String fixed = push("class App {\n  // DANGER ancien\n  void f() { ok(); }\n}\n",
                "@@ -1,3 +1,4 @@\n class App {\n   // DANGER ancien\n+  void f() { ok(); }\n }");
        enqueue("d-4", fixed);
        worker.runOnce();
        assertThat(fake.reviews).hasSize(3);
        assertThat(fake.reviews.get(2).path("body").asText()).contains("2 problème(s) signalé(s) précédemment ne sont plus");
        assertThat(fake.conclusions.getLast()).isEqualTo("success");
    }

    @Test
    void aFailedScannerNeverCountsAsAFix() {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        worker = workerWith(List.of(new BrokenScanner("semgrep"), new GrepScanner("trivy", "RIEN", seen)), always(ISSUE),
                agent(30, "1.00"));
        queue.rerun("acme/widgets", sha, null);
        worker.runOnce();
        assertThat(fake.reviews.getLast().path("body").asText()).doesNotContain("ne sont plus présents")
                .contains("semgrep a échoué");
    }

    @Test
    void twoRulesOnTheSameLineGiveOneComment() {
        worker = workerWith(List.of((new Scanner() {
            @Override
            public String name() {
                return "semgrep";
            }

            @Override
            public ScanResult scan(Path source, Path workdir) {
                return ScanResult.ok("semgrep", List.of(new Finding("semgrep", "sqli-a", "ERROR", "App.java", 3, "m"),
                        new Finding("semgrep", "sqli-b", "ERROR", "App.java", 3, "m")));
            }
        })), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.reviews.getFirst().path("comments")).hasSize(1);
        assertThat(fake.reviews.getFirst().path("body").asText()).contains("| 2 | 0 | 0 | 0 |")
                .doesNotContain("Sans commentaire de ligne");
    }

    // --- Dépendances ----------------------------------------------------------------------------------

    /** Scanner de dépendances : une alerte sans ligne par ligne de {@code deps.txt}. */
    record DepsScanner() implements Scanner {
        @Override
        public String name() {
            return "trivy";
        }

        @Override
        public boolean comparesWithBase() {
            return true;
        }

        @Override
        public ScanResult scan(Path source, Path workdir) {
            try {
                return ScanResult.ok("trivy", Files.readAllLines(source.resolve("deps.txt")).stream()
                        .map(l -> new Finding("trivy", "CVE-" + l, "CRITICAL", "deps.txt", null, l)).toList());
            } catch (IOException e) {
                return ScanResult.failed("trivy", "illisible");
            }
        }
    }

    String[] dependencyChange() throws Exception {
        Files.writeString(repo.resolve("deps.txt"), "vieille\n");
        git(repo, "add", ".");
        git(repo, "commit", "--quiet", "-m", "base");
        String base = git(repo, "rev-parse", "HEAD");
        Files.writeString(repo.resolve("deps.txt"), "vieille\nnouvelle\n");
        git(repo, "commit", "--quiet", "-am", "ajoute une dépendance");
        fake.prFiles.clear();
        fake.prFiles.put("deps.txt", "@@ -1 +1,2 @@\n vieille\n+nouvelle");
        return new String[] {base, git(repo, "rev-parse", "HEAD")};
    }

    @Test
    void onlyDependenciesIntroducedByThePullRequestAreReported() throws Exception {
        String[] shas = dependencyChange();
        worker = workerWith(List.of(new DepsScanner()), always(ISSUE), agent(30, "1.00"));
        queue.enqueue(new NewJob("d-1", 99, "acme/widgets", 7, shas[1], shas[0]), 3);
        worker.runOnce();
        assertThat(jdbc.sql("SELECT regle FROM finding").query(String.class).list()).containsExactly("CVE-nouvelle");
        assertThat(fake.reviews.getFirst().path("body").asText()).contains("CVE-nouvelle")
                .contains("1 vulnérabilité(s) de dépendances déjà présente(s) sur la branche cible");
    }

    @Test
    void anUnreadableBaseKeepsEveryDependencyAlert() throws Exception {
        String[] shas = dependencyChange();
        worker = workerWith(List.of(new DepsScanner()), always(ISSUE), agent(30, "1.00"));
        queue.enqueue(new NewJob("d-1", 99, "acme/widgets", 7, shas[1], "0".repeat(40)), 3);
        worker.runOnce();
        assertThat(jdbc.sql("SELECT regle FROM finding ORDER BY regle").query(String.class).list())
                .containsExactly("CVE-nouvelle", "CVE-vieille");
    }

    // --- Décisions humaines et niveau de blocage ----------------------------------------------------------

    void dismiss(String motif) {
        jdbc.sql("""
                INSERT INTO alerte_exception (repository_id, contexte_hash, outil, regle, fichier, ligne, motif,
                                              commentaire, auteur_cle, auteur_login)
                SELECT r.repository_id, f.contexte_hash, f.outil, f.regle, f.fichier, f.ligne, ?, 'validé en réunion',
                       'u:1', 'alice'
                FROM finding f JOIN review r ON r.id = f.review_id ORDER BY f.id DESC LIMIT 1""").param(motif).update();
        jdbc.sql("SELECT r.repository_id, f.contexte_hash FROM finding f JOIN review r ON r.id = f.review_id "
                + "ORDER BY f.id DESC LIMIT 1").query((rs, i) -> store.requestCheckRefresh(rs.getLong(1), rs.getString(2)))
                .single();
    }

    @Test
    void dismissingTheOnlyCriticalAlertUnblocksTheCheckWithoutAnotherAnalysis() {
        FakeChatModel model = always(ISSUE);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.conclusions).containsExactly("failure");
        int calls = model.prompts.size();

        dismiss("FAUX_POSITIF");
        assertThat(worker.runOnce()).isTrue();
        assertThat(fake.conclusions).containsExactly("failure", "success");
        assertThat(fake.checkRuns.getLast().path("output").path("summary").asText())
                .contains("1 alerte(s) écartée(s) par décision humaine");
        assertThat(jdbc.sql("SELECT bloquante FROM review").query(Boolean.class).single()).isFalse();
        assertThat(model.prompts).hasSize(calls); // ni modèle, ni scan
        assertThat(seen).hasSize(1);
        assertThat(worker.runOnce()).isFalse();

        // Rétablie : le check redevient rouge.
        long repoId = jdbc.sql("SELECT repository_id FROM alerte_exception").query(Long.class).single();
        String hash = jdbc.sql("SELECT contexte_hash FROM alerte_exception").query(String.class).single();
        jdbc.sql("DELETE FROM alerte_exception").update();
        store.requestCheckRefresh(repoId, hash);
        worker.runOnce();
        assertThat(fake.conclusions.getLast()).isEqualTo("failure");
    }

    @Test
    void aDismissedAlertIsNotSentToTheModelAgainUntilTheCodeAroundItChanges() throws Exception {
        FakeChatModel model = always(ISSUE);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), model, agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        dismiss("RISQUE_ACCEPTE");
        worker.runOnce();
        int calls = model.prompts.size();

        queue.rerun("acme/widgets", sha, null);
        worker.runOnce();
        assertThat(model.prompts).hasSize(calls);
        assertThat(fake.conclusions.getLast()).isEqualTo("success");
        assertThat(fake.reviews).hasSize(1); // rien de nouveau : pas de revue de plus

        // Une autre faille plus loin : la revue suivante rappelle ce qui a été écarté, et par qui.
        String more = push("class App {\n  // DANGER ancien\n  void f() { run(); } // DANGER\n}\n\n\n\nclass B { void g() { x(); } } // DANGER\n",
                "@@ -1,3 +1,8 @@\n class App {\n   // DANGER ancien\n+  void f() { run(); } // DANGER\n }\n+\n+\n+\n+class B { void g() { x(); } } // DANGER");
        jdbc.sql("UPDATE alerte_exception SET contexte_hash = ?").param(ReviewPipeline.contextHash(repo,
                new Finding("semgrep", "needle", "HIGH", "App.java", 3, "m"))).update();
        enqueue("d-1b", more);
        worker.runOnce();
        assertThat(fake.reviews.getLast().path("comments")).hasSize(1);
        assertThat(fake.reviews.getLast().path("body").asText()).contains("écartée(s) par décision humaine")
                .contains("risque accepté, alice");
        calls = model.prompts.size();

        // La même ligne dans un autre contexte n'est pas couverte par la décision.
        String moved = push("class App {\n  // DANGER ancien\n  @PublicEndpoint\n  void f() { run(); } // DANGER\n}\n",
                "@@ -1,3 +1,5 @@\n class App {\n   // DANGER ancien\n+  @PublicEndpoint\n+  void f() { run(); } // DANGER\n }");
        enqueue("d-2", moved);
        worker.runOnce();
        assertThat(model.prompts.size()).isGreaterThan(calls);
        assertThat(fake.conclusions.getLast()).isEqualTo("failure");
    }

    @Test
    void anExpiredExceptionNoLongerApplies() {
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        dismiss("RISQUE_ACCEPTE");
        jdbc.sql("UPDATE alerte_exception SET expire_le = now() - interval '1 day'").update();
        worker.runOnce();
        assertThat(fake.conclusions.getLast()).isEqualTo("failure");
    }

    /** Tout ce qui est publié suit la langue du dépôt, y compris un check recalculé plus tard ; la base garde le français. */
    @Test
    void aRepositorySetToEnglishGetsEnglishReviews() {
        fake.repoFiles.put(".prsentinel.yml@" + "0".repeat(40), "langue: en\n");
        FakeChatModel model = always(ISSUE);
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen), new BrokenScanner("trivy")), model,
                agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(model.prompts.getFirst().getContents()).contains("« explication » en anglais");
        var review = fake.reviews.getFirst();
        assertThat(review.path("body").asText()).contains("Critical vulnerability found", "the check blocks the merge",
                "| Real issues |", "trivy failed").doesNotContain("vrai", "alerte", "fusion");
        assertThat(review.path("comments").get(0).path("body").asText()).startsWith("**CRITICAL**").contains("confidence 0.");
        assertThat(jdbc.sql("SELECT conclusion || '/' || langue FROM review").query(String.class).single())
                .isEqualTo("Faille critique détectée/EN");
        dismiss("FAUX_POSITIF");
        worker.runOnce();
        assertThat(fake.checkRuns.getLast().path("output").path("summary").asText())
                .contains("dismissed by a human decision").doesNotContain("alerte");
    }

    @Test
    void observationModeReportsWithoutBlockingAndHighModeBlocksEarlier() {
        String high = FakeChatModel.verdict("VRAI_PROBLEME", "HAUTE", null, 0.9);
        fake.repoFiles.put(".prsentinel.yml@" + "0".repeat(40), "bloquer: jamais\n");
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(ISSUE), agent(30, "1.00"));
        enqueue("d-1", sha);
        worker.runOnce();
        assertThat(fake.conclusions).containsExactly("neutral");
        assertThat(fake.reviews.getFirst().path("body").asText()).contains("mode observation")
                .doesNotContain("la fusion est bloquée");

        fake.repoFiles.put(".prsentinel.yml@" + "0".repeat(40), "bloquer: haute\n");
        worker = workerWith(List.of(new GrepScanner("semgrep", "DANGER", seen)), always(high), agent(30, "1.00"));
        queue.rerun("acme/widgets", sha, null);
        worker.runOnce();
        assertThat(fake.conclusions.getLast()).isEqualTo("failure");
        // Par défaut, une faille HAUTE est signalée sans bloquer.
        fake.repoFiles.clear();
        queue.rerun("acme/widgets", sha, null);
        worker.runOnce();
        assertThat(fake.conclusions.getLast()).isEqualTo("success");
    }
}
