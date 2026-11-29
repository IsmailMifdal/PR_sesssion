package io.prsentinel.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.prsentinel.auth.GitHubOAuthClient;
import io.prsentinel.auth.SessionStore;
import io.prsentinel.privacy.DataPurge;
import io.prsentinel.support.PostgresTestBase;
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

/** Journal d'activité : cloisonnement, contenu sans données de tiers, export, effacement. */
@AutoConfigureMockMvc
class ActivityTest extends PostgresTestBase {

    @DynamicPropertySource
    static void auth(DynamicPropertyRegistry r) {
        r.add("sentinel.auth.github-client-id", () -> "Iv1.client");
        r.add("sentinel.auth.github-client-secret", () -> "secret");
        r.add("sentinel.auth.public-url", () -> "https://api.example");
        r.add("sentinel.auth.front-url", () -> "https://front.example");
    }

    static final String OPERATOR = "Bearer dashboard-test-token-0123456789abcdef";

    @Autowired
    MockMvc mvc;
    @Autowired
    SessionStore sessions;
    @Autowired
    ActivityLog activity;
    @Autowired
    DataPurge purge;

    long alice;
    long bob;
    long mallory;
    String aliceBearer;
    String bobBearer;

    long user(long githubId, String login, long installation, String account) {
        return sessions.saveLogin(new SessionStore.GitHubUser(githubId, login, null, null),
                new GitHubOAuthClient.Access(List.of(new GitHubOAuthClient.Installation(installation, account)),
                        List.of(account + "/app")));
    }

    String bearer(long uid) {
        return "Bearer " + sessions.createSession(uid, Duration.ofHours(1)).token();
    }

    @BeforeEach
    void seed() {
        alice = user(1, "alice", 42, "acme");
        bob = user(2, "bob", 42, "acme");
        mallory = user(3, "mallory", 7, "evil");
        aliceBearer = bearer(alice);
        bobBearer = bearer(bob);
        activity.record(null, alice, "alice", ActivityLog.CONNEXION, Map.of("depots", 1));
        activity.record(null, mallory, "mallory", ActivityLog.CONNEXION, Map.of("depots", 1));
        activity.record(7L, null, "Stripe", ActivityLog.ABONNEMENT, Map.of("statut", "active"));
    }

    @Test
    void membersOfASharedAccountSeeEachOtherButNotStrangers() throws Exception {
        mvc.perform(put("/api/notifications/42").header("Authorization", aliceBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emails\":[\"dev@acme.example\",\"sec@acme.example\"],\"rapportHebdo\":false}"))
                .andExpect(status().isNoContent());

        String body = mvc.perform(get("/api/activity").header("Authorization", bobBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].action").value("NOTIFICATIONS_MODIFIEES"))
                .andExpect(jsonPath("$[0].acteur").value("alice"))
                .andExpect(jsonPath("$[0].compte").value("acme"))
                .andExpect(jsonPath("$[0].installationId").value(42))
                .andExpect(jsonPath("$[0].detail.emails").value(2))
                .andExpect(jsonPath("$[0].detail.rapportHebdo").value(false))
                .andExpect(jsonPath("$[0].detail.slack").value("inchange"))
                .andExpect(jsonPath("$[1].action").value("CONNEXION"))
                .andExpect(jsonPath("$[1].acteur").value("alice"))
                .andReturn().getResponse().getContentAsString();
        // Les adresses des destinataires n'entrent pas dans le journal ; rien de l'autre compte.
        assertThat(body).doesNotContain("acme.example").doesNotContain("mallory").doesNotContain("Stripe");

        mvc.perform(get("/api/activity").header("Authorization", OPERATOR)).andExpect(jsonPath("$.length()").value(4));
        mvc.perform(get("/api/activity?action=CONNEXION").header("Authorization", OPERATOR))
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/activity?installation=7").header("Authorization", OPERATOR))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/activity?action=DROP&limit=1").header("Authorization", OPERATOR))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/activity")).andExpect(status().isUnauthorized());
    }

    @Test
    void exportIsRecordedAndIncludesTheUsersOwnActivity() throws Exception {
        mvc.perform(get("/api/me/export").header("Authorization", aliceBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activite.length()").value(1))
                .andExpect(jsonPath("$.activite[0].action").value("CONNEXION"));
        assertThat(jdbc.sql("SELECT action FROM activity WHERE user_id = ? ORDER BY id").param(alice)
                .query(String.class).list()).containsExactly("CONNEXION", "DONNEES_EXPORTEES");
    }

    @Test
    void deletingAnAccountErasesPersonalEventsAndAnonymisesSharedOnes() throws Exception {
        activity.record(42L, alice, "alice", ActivityLog.PAIEMENT_DEMARRE, Map.of("sieges", 2));
        mvc.perform(delete("/api/me").header("Authorization", aliceBearer)).andExpect(status().isNoContent());

        mvc.perform(get("/api/activity").header("Authorization", bobBearer))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].action").value("PAIEMENT_DEMARRE"))
                .andExpect(jsonPath("$[0].acteur").doesNotExist());
        assertThat(jdbc.sql("SELECT count(*) FROM activity WHERE acteur = 'alice' OR user_id = ?").param(alice)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void uninstallingTheAppErasesThatAccountsEvents() {
        purge.installation(7);
        assertThat(jdbc.sql("SELECT count(*) FROM activity WHERE github_installation_id = 7")
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM activity").query(Integer.class).single()).isEqualTo(2);
    }
}
