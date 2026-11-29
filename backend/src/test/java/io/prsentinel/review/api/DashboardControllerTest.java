package io.prsentinel.review.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.prsentinel.review.ReviewStore;
import io.prsentinel.scan.Finding;
import io.prsentinel.support.PostgresTestBase;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@AutoConfigureMockMvc
class DashboardControllerTest extends PostgresTestBase {

    static final String TOKEN = "Bearer dashboard-test-token-0123456789abcdef";

    @Autowired
    MockMvc mvc;
    @Autowired
    ReviewStore store;
    long critical;

    @BeforeEach
    void seed() {
        critical = store.startReview(99, "acme/widgets", 7, "a".repeat(40));
        var f = store.saveFindings(critical, List.of(
                new Finding("semgrep", "sqli", "ERROR", "Repo.java", 3, "<script>x</script>"),
                new Finding("gitleaks", "aws", "SECRET", "test/A.java", 5, "clé")), List.of("h1", "h2"));
        store.saveVerdict(f.get(0).id(), "VRAI_PROBLEME", "CRITIQUE", "Injection.", "fix();", 0.93, "gpt-4o");
        store.saveVerdict(f.get(1).id(), "FAUX_POSITIF", "BASSE", "Clé de test.", null, 0.9, "gpt-4o-mini");
        store.finish(critical, "TERMINEE", 2000, 200, new BigDecimal("0.0042"), true, null);

        long clean = store.startReview(99, "acme/other", 2, "b".repeat(40));
        store.finish(clean, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
    }

    MockHttpServletRequestBuilder authed(String url) {
        return get(url).header("Authorization", TOKEN);
    }

    @Test
    void requiresBearerToken() throws Exception {
        mvc.perform(get("/api/reviews")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/reviews").header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void disabledWithoutStrongToken() throws Exception {
        var filter = new DashboardAuthFilter("short");
        var res = new org.springframework.mock.web.MockHttpServletResponse();
        var req = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/reviews");
        req.setServletPath("/api/reviews");
        filter.doFilter(req, res, (a, b) -> {});
        assertThat(res.getStatus()).isEqualTo(503);
    }

    @Test
    void listsReviewsWithCountsAndFilters() throws Exception {
        mvc.perform(authed("/api/reviews")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].depot").value("acme/widgets"))
                .andExpect(jsonPath("$[1].vraisProblemes").value(1))
                .andExpect(jsonPath("$[1].fauxPositifs").value(1))
                .andExpect(jsonPath("$[1].graviteMax").value("CRITIQUE"))
                .andExpect(jsonPath("$[1].bloquante").value(true));
        mvc.perform(authed("/api/reviews?gravite=CRITIQUE")).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(authed("/api/reviews?gravite=BASSE")).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(authed("/api/reviews?depot=acme/other")).andExpect(jsonPath("$[0].pr").value(2));
        mvc.perform(authed("/api/reviews?gravite=DROP")).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void reviewDetailOrdersRealProblemsFirst() throws Exception {
        mvc.perform(authed("/api/reviews/" + critical)).andExpect(status().isOk())
                .andExpect(jsonPath("$.alertes[0].verdict.decision").value("VRAI_PROBLEME"))
                .andExpect(jsonPath("$.alertes[0].verdict.correctif").value("fix();"))
                .andExpect(jsonPath("$.alertes[1].verdict.decision").value("FAUX_POSITIF"));
        mvc.perform(authed("/api/reviews/999999")).andExpect(status().isNotFound());
    }

    @Test
    void metrics() throws Exception {
        mvc.perform(authed("/api/metrics")).andExpect(status().isOk())
                .andExpect(jsonPath("$.revues").value(2))
                .andExpect(jsonPath("$.vrais_problemes").value(1))
                .andExpect(jsonPath("$.faux_positifs").value(1))
                .andExpect(jsonPath("$.par_gravite.CRITIQUE").value(1));
    }

    @Test
    void searchByRepositoryOrPullRequestNumberAndPeriod() throws Exception {
        mvc.perform(authed("/api/reviews?q=widg")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].depot").value("acme/widgets"));
        mvc.perform(authed("/api/reviews").param("q", "#7")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].pr").value(7));
        mvc.perform(authed("/api/reviews?q=2")).andExpect(jsonPath("$.length()").value(1)); // PR #2
        mvc.perform(authed("/api/reviews").param("q", "%")).andExpect(jsonPath("$.length()").value(0)); // joker pris littéralement
        mvc.perform(authed("/api/reviews?q=acme_")).andExpect(jsonPath("$.length()").value(0));
        jdbc.sql("UPDATE review SET debut = now() - interval '40 days' WHERE id = ?").param(critical).update();
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        String old = java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(40).toString();
        mvc.perform(authed("/api/reviews?depuis=" + today)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].depot").value("acme/other"));
        mvc.perform(authed("/api/reviews?jusqu=" + old)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].depot").value("acme/widgets"));
        mvc.perform(authed("/api/reviews?depuis=pas-une-date")).andExpect(status().isBadRequest());
    }

    @Test
    void csvExportUsesTheSameFiltersAndNeutralisesFormulas() throws Exception {
        var res = mvc.perform(authed("/api/reviews/export?q=widgets")).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("text/csv")))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andReturn().getResponse();
        res.setCharacterEncoding("UTF-8");
        String[] lines = res.getContentAsString().split("\r\n");
        assertThat(lines).hasSize(2);
        assertThat(lines[0]).startsWith("\uFEFFid;depot;pr");
        assertThat(lines[1]).contains("\"acme/widgets\";7;").contains(";oui;").endsWith("\"CRITIQUE\"");
        assertThat(DashboardController.cell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(DashboardController.cell("+1")).isEqualTo("\"'+1\"");
        assertThat(DashboardController.cell("@cmd")).isEqualTo("\"'@cmd\"");
        assertThat(DashboardController.cell("acme/app")).isEqualTo("\"acme/app\"");
    }

    @Test
    void dailyTrendCoversEveryDayOfThePeriod() throws Exception {
        String body = mvc.perform(authed("/api/metrics/trend?jours=30")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(30))
                .andExpect(jsonPath("$[29].jour").value(java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()))
                .andExpect(jsonPath("$[29].revues").value(2))
                .andExpect(jsonPath("$[29].critique").value(1))
                .andExpect(jsonPath("$[29].ecartees").value(1))
                .andExpect(jsonPath("$[0].revues").value(0))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"coutUsd\"");
        mvc.perform(authed("/api/metrics/trend?jours=1000")).andExpect(jsonPath("$.length()").value(180));
    }

    @Test
    void onboardingForTheOperator() throws Exception {
        mvc.perform(authed("/api/onboarding")).andExpect(status().isOk())
                .andExpect(jsonPath("$.installUrl").doesNotExist()) // slug non configuré : pas de lien
                .andExpect(jsonPath("$.installations").value(1))
                .andExpect(jsonPath("$.depots").value(2))
                .andExpect(jsonPath("$.revues").value(2))
                .andExpect(jsonPath("$.premiereRevueId").value(critical));
    }

    @Test
    void corsPreflightForConfiguredOrigin() throws Exception {
        mvc.perform(options("/api/reviews").header("Origin", "https://pr-sentinel.example")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://pr-sentinel.example"));
        mvc.perform(options("/api/reviews").header("Origin", "https://evil.example")
                .header("Access-Control-Request-Method", "GET")).andExpect(status().isForbidden());
    }
}
