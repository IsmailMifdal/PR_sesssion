package io.prsentinel.review.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.prsentinel.auth.GitHubOAuthClient;
import io.prsentinel.auth.SessionStore;
import io.prsentinel.review.ReviewStore;
import io.prsentinel.scan.Finding;
import io.prsentinel.support.PostgresTestBase;
import io.prsentinel.webhook.JobQueue;
import io.prsentinel.webhook.NewJob;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Écarter, rétablir, relancer : droits d'écriture, justification, cloisonnement, effets sur le check. */
@AutoConfigureMockMvc
class ExceptionControllerTest extends PostgresTestBase {

    @DynamicPropertySource
    static void auth(DynamicPropertyRegistry r) {
        r.add("sentinel.auth.github-client-id", () -> "Iv1.client");
        r.add("sentinel.auth.github-client-secret", () -> "secret");
        r.add("sentinel.auth.public-url", () -> "https://api.example");
        r.add("sentinel.auth.front-url", () -> "https://front.example");
    }

    static final String REPO = "acme/widgets";
    static final String SHA = "a".repeat(40);

    @Autowired
    MockMvc mvc;
    @Autowired
    ReviewStore store;
    @Autowired
    SessionStore sessions;
    @Autowired
    JobQueue queue;
    String writer;
    String reader;
    String stranger;
    long review;
    long finding;

    String login(long id, String name, String repo, boolean write) {
        long uid = sessions.saveLogin(new SessionStore.GitHubUser(id, name, null, null),
                new GitHubOAuthClient.Access(List.of(new GitHubOAuthClient.Installation(42, "acme")), List.of(repo),
                        write ? Set.of(repo) : Set.of()));
        return "Bearer " + sessions.createSession(uid, Duration.ofHours(1)).token();
    }

    @BeforeEach
    void seed() {
        writer = login(1, "alice", REPO, true);
        reader = login(2, "bob", REPO, false);
        stranger = login(3, "mallory", "evil/other", true);
        queue.enqueue(new NewJob("d-1", 42, REPO, 7, SHA, "0".repeat(40)), 3);
        jdbc.sql("UPDATE scan_job SET status = 'done'").update();
        review = store.startReview(42, REPO, 7, SHA);
        finding = store.saveFindings(review, List.of(new Finding("semgrep", "sqli", "ERROR", "Repo.java", 3, "m")),
                List.of("ligne"), List.of("contexte")).getFirst().id();
        store.saveVerdict(finding, "VRAI_PROBLEME", "CRITIQUE", "Injection.", null, 0.9, "gpt-4o");
        store.finish(review, "TERMINEE", 0, 0, BigDecimal.ZERO, true, null);
        store.markPublished(review);
    }

    ResultActions call(MockHttpServletRequestBuilder req, String who) throws Exception {
        return mvc.perform(req.header("Authorization", who).contentType(MediaType.APPLICATION_JSON));
    }

    ResultActions dismiss(String who, String motif, String comment) throws Exception {
        return call(put("/api/findings/" + finding + "/exception").content(
                "{\"motif\":\"" + motif + "\",\"commentaire\":\"" + comment + "\"}"), who);
    }

    int refreshes() {
        return jdbc.sql("SELECT count(*) FROM check_a_conclure").query(Integer.class).single();
    }

    @Test
    void onlyPeopleWhoCanWriteToTheRepositoryMayDismiss() throws Exception {
        dismiss(stranger, "FAUX_POSITIF", "liste blanche").andExpect(status().isNotFound());
        dismiss(reader, "FAUX_POSITIF", "liste blanche").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.erreur").value("ecriture"));
        call(post("/api/reviews/" + review + "/rerun"), reader).andExpect(status().isForbidden());
        call(post("/api/reviews/" + review + "/rerun"), stranger).andExpect(status().isNotFound());
        assertThat(refreshes()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM alerte_exception").query(Integer.class).single()).isZero();
        call(get("/api/reviews/" + review), reader).andExpect(jsonPath("$.peutAgir").value(false));
        call(get("/api/reviews/" + review), writer).andExpect(jsonPath("$.peutAgir").value(true));
    }

    @Test
    void aReasonIsMandatory() throws Exception {
        dismiss(writer, "FAUX_POSITIF", "  ok ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.erreur").value("commentaire"));
        dismiss(writer, "PARCE_QUE", "une vraie raison").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.erreur").value("motif"));
    }

    @Test
    void dismissThenRestore() throws Exception {
        dismiss(writer, "FAUX_POSITIF", "énumération fermée").andExpect(status().isNoContent());
        assertThat(refreshes()).isEqualTo(1);
        // Dire « fausse alerte » vaut un avis négatif sur le verdict de l'agent.
        assertThat(jdbc.sql("SELECT utile FROM verdict_feedback").query(Boolean.class).single()).isFalse();
        call(get("/api/reviews/" + review), reader).andExpect(status().isOk())
                .andExpect(jsonPath("$.checkEnAttente").value(true))
                .andExpect(jsonPath("$.revue.vraisProblemes").value(0))
                .andExpect(jsonPath("$.revue.ecarteesHumain").value(1))
                .andExpect(jsonPath("$.revue.graviteMax").doesNotExist())
                .andExpect(jsonPath("$.alertes[0].exception.motif").value("FAUX_POSITIF"))
                .andExpect(jsonPath("$.alertes[0].exception.auteur").value("alice"))
                .andExpect(jsonPath("$.alertes[0].exception.expireLe").doesNotExist());
        call(get("/api/reviews?gravite=CRITIQUE"), writer).andExpect(jsonPath("$.length()").value(0));

        long id = jdbc.sql("SELECT id FROM alerte_exception").query(Long.class).single();
        call(get("/api/exceptions"), writer).andExpect(jsonPath("$[0].depot").value(REPO))
                .andExpect(jsonPath("$[0].peutAgir").value(true)).andExpect(jsonPath("$[0].derniereRevue").value(review));
        call(get("/api/exceptions"), reader).andExpect(jsonPath("$[0].peutAgir").value(false));
        call(get("/api/exceptions"), stranger).andExpect(jsonPath("$.length()").value(0));

        call(delete("/api/exceptions/" + id), stranger).andExpect(status().isNotFound());
        call(delete("/api/exceptions/" + id), reader).andExpect(status().isForbidden());
        call(delete("/api/exceptions/" + id), writer).andExpect(status().isNoContent());
        call(get("/api/reviews/" + review), writer).andExpect(jsonPath("$.revue.vraisProblemes").value(1));
        call(get("/api/activity"), writer).andExpect(jsonPath("$[0].action").value("ALERTE_RETABLIE"))
                .andExpect(jsonPath("$[1].action").value("ALERTE_ECARTEE"))
                .andExpect(jsonPath("$[1].detail.regle").value("sqli"));
    }

    @Test
    void anAcceptedRiskExpiresAndThenCountsAgain() throws Exception {
        dismiss(writer, "RISQUE_ACCEPTE", "service interne seulement").andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT expire_le BETWEEN now() + interval '89 days' AND now() + interval '91 days' "
                + "FROM alerte_exception").query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM verdict_feedback").query(Integer.class).single()).isZero();
        jdbc.sql("UPDATE alerte_exception SET expire_le = now() - interval '1 second'").update();
        call(get("/api/reviews/" + review), writer).andExpect(jsonPath("$.revue.vraisProblemes").value(1))
                .andExpect(jsonPath("$.alertes[0].exception").doesNotExist());
        call(get("/api/exceptions"), writer).andExpect(jsonPath("$[0].expiree").value(true));
    }

    @Test
    void aReviewOlderThanTheFeatureAsksForANewAnalysis() throws Exception {
        jdbc.sql("UPDATE finding SET contexte_hash = NULL").update();
        dismiss(writer, "FAUX_POSITIF", "liste blanche").andExpect(status().isConflict())
                .andExpect(jsonPath("$.erreur").value("ancienne"));
        call(get("/api/reviews/" + review), writer).andExpect(jsonPath("$.alertes[0].ecartable").value(false));
    }

    @Test
    void rerunFromTheConsole() throws Exception {
        call(post("/api/reviews/" + review + "/rerun"), writer).andExpect(status().isAccepted());
        assertThat(jdbc.sql("SELECT status || '/' || forcee FROM scan_job").query(String.class).single())
                .isEqualTo("queued/true");
        call(get("/api/reviews/" + review), writer).andExpect(jsonPath("$.enCours").value(true));

        queue.enqueue(new NewJob("d-2", 42, REPO, 7, "b".repeat(40), "0".repeat(40)), 3);
        call(post("/api/reviews/" + review + "/rerun"), writer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.erreur").value("depassee"));
    }

    @Test
    void deletingTheAccountKeepsTheDecisionButNotTheName() throws Exception {
        dismiss(writer, "CODE_DE_TEST", "jeu de données de test").andExpect(status().isNoContent());
        call(get("/api/me/export"), writer).andExpect(jsonPath("$.alertesEcartees[0].motif").value("CODE_DE_TEST"));
        call(delete("/api/me"), writer).andExpect(status().isNoContent());
        call(get("/api/exceptions"), reader).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].auteur").doesNotExist());
    }
}
