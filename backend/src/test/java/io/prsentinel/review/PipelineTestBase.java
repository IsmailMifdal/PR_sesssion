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
/** Dépôt git local, faux GitHub et worker : le décor commun des tests de la revue de bout en bout. */
abstract class PipelineTestBase extends PostgresTestBase {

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
    io.prsentinel.webhook.CheckLedger ledger;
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
        ReviewPipeline.Publisher publisher = model == null ? new RawCommentPublisher(github, store, null)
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

    static final String ISSUE = FakeChatModel.verdict("VRAI_PROBLEME", "CRITIQUE", null, 0.9);

    SentinelProperties.Agent agent(int maxFindings, String budget) {
        var a = props.agent();
        return new SentinelProperties.Agent(true, "gpt-4o-mini", "gpt-4o", maxFindings, 5, new BigDecimal(budget),
                a.inputPricePerMillion(), a.outputPricePerMillion(), a.strongInputPricePerMillion(),
                a.strongOutputPricePerMillion(), a.timeBudget());
    }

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

    void dismiss(String motif) {
        jdbc.sql("""
                INSERT INTO alerte_exception (repository_id, contexte_hash, outil, regle, fichier, ligne, motif,
                                              commentaire, auteur_cle, auteur_login)
                SELECT r.repository_id, f.contexte_hash, f.outil, f.regle, f.fichier, f.ligne, ?, 'validé en réunion',
                       'u:1', 'alice'
                FROM finding f JOIN review r ON r.id = f.review_id ORDER BY f.id DESC LIMIT 1""").param(motif).update();
        jdbc.sql("SELECT r.repository_id, f.contexte_hash FROM finding f JOIN review r ON r.id = f.review_id "
                + "ORDER BY f.id DESC LIMIT 1").query((rs, i) -> ledger.oweForAlert(rs.getLong(1), rs.getString(2)))
                .single();
    }
}
