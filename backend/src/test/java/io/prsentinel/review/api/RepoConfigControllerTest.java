package io.prsentinel.review.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.prsentinel.auth.GitHubOAuthClient;
import io.prsentinel.auth.SessionStore;
import io.prsentinel.review.ReviewStore;
import io.prsentinel.scan.Finding;
import io.prsentinel.support.PostgresTestBase;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Aperçu d'un .prsentinel.yml sur les alertes passées du dépôt, avec le même analyseur qu'en revue. */
@AutoConfigureMockMvc
class RepoConfigControllerTest extends PostgresTestBase {

    @DynamicPropertySource
    static void auth(DynamicPropertyRegistry r) {
        r.add("sentinel.auth.github-client-id", () -> "Iv1.client");
        r.add("sentinel.auth.github-client-secret", () -> "secret");
        r.add("sentinel.auth.public-url", () -> "https://api.example");
        r.add("sentinel.auth.front-url", () -> "https://front.example");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ReviewStore store;
    @Autowired
    SessionStore sessions;
    final ObjectMapper json = new ObjectMapper();
    String bearer;

    @BeforeEach
    void seed() {
        long r = store.startReview(42, "acme/widgets", 7, "a".repeat(40));
        store.saveFindings(r, List.of(
                new Finding("semgrep", "sqli", "ERROR", "src/Repo.java", 3, "x"),
                new Finding("semgrep", "xss", "ERROR", "test/fixtures/Bad.java", 1, "x"),
                new Finding("semgrep", "xss", "ERROR", "test/fixtures/Bad.java", 9, "x"),
                new Finding("trivy", "CVE-1", "HIGH", "test/pom.xml", null, "x"),
                new Finding("gitleaks", "aws", "SECRET", "test/fixtures/keys.env", 1, "x")),
                List.of("h1", "h2", "h3", "h4", "h5"));
        store.finish(r, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
        long other = store.startReview(7, "evil/secret", 1, "b".repeat(40));
        store.finish(other, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
        long uid = sessions.saveLogin(new SessionStore.GitHubUser(1, "octocat", null, null),
                new GitHubOAuthClient.Access(List.of(new GitHubOAuthClient.Installation(42, "acme")),
                        List.of("acme/widgets")));
        bearer = "Bearer " + sessions.createSession(uid, Duration.ofHours(1)).token();
    }

    ResultActions preview(String depot, String yaml) throws Exception {
        return mvc.perform(post("/api/repo-config/preview").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("depot", depot, "yaml", yaml))));
    }

    @Test
    void listsOnlyVisibleRepositoriesWithTheirAlertCount() throws Exception {
        mvc.perform(get("/api/repo-config").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].depot").value("acme/widgets"))
                .andExpect(jsonPath("$[0].alertes").value(5));
    }

    @Test
    void previewShowsExcludedFilesAndKeepsSecrets() throws Exception {
        preview("acme/widgets", "ignorer:\n  - \"test/**\"\n").andExpect(status().isOk())
                .andExpect(jsonPath("$.valide").value(true))
                .andExpect(jsonPath("$.motifs[0]").value("test/**"))
                .andExpect(jsonPath("$.alertes").value(5))
                .andExpect(jsonPath("$.exclues").value(3))
                .andExpect(jsonPath("$.secretsConserves").value(1))
                .andExpect(jsonPath("$.fichiers[0].fichier").value("test/fixtures/Bad.java"))
                .andExpect(jsonPath("$.fichiers[0].alertes").value(2))
                .andExpect(jsonPath("$.fichiers[1].fichier").value("test/pom.xml"));
        preview("acme/widgets", "").andExpect(jsonPath("$.valide").value(true)).andExpect(jsonPath("$.exclues").value(0));
    }

    @Test
    void invalidYamlIsReportedWithTheReviewParsersMessage() throws Exception {
        preview("acme/widgets", "ignorer: \"test/**\"\n").andExpect(status().isOk())
                .andExpect(jsonPath("$.valide").value(false))
                .andExpect(jsonPath("$.erreur").isNotEmpty());
        preview("acme/widgets", "ignorer: [unterminated").andExpect(jsonPath("$.valide").value(false));
    }

    @Test
    void otherAccountsRepositoriesAreNotFound() throws Exception {
        preview("evil/secret", "ignorer: []").andExpect(status().isNotFound());
        preview("nope/nope", "ignorer: []").andExpect(status().isNotFound());
    }
}
