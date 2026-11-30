package io.prsentinel.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.prsentinel.review.ReviewStore;
import io.prsentinel.support.PostgresTestBase;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class StatusControllerTest extends PostgresTestBase {

    @Autowired
    MockMvc mvc;
    @Autowired
    StatusController controller;
    @Autowired
    ReviewStore store;

    void job(String delivery, String status, String runAfter) {
        jdbc.sql("""
                INSERT INTO scan_job (delivery_id, installation_id, repo_full_name, pr_number, head_sha, status, run_after)
                VALUES (?, 1, 'acme/secret-repo', 1, ?, ?, now() - CAST(? AS interval))""")
                .params(delivery, delivery.repeat(40).substring(0, 40), status, runAfter).update();
    }

    @Test
    void publicWithoutTokenAndRevealsNoRepositoryName() throws Exception {
        long id = store.startReview(9, "acme/secret-repo", 3, "c".repeat(40));
        store.finish(id, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
        String body = mvc.perform(get("/status").header("Origin", "https://n-importe-ou.example"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "*"))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("max-age=15")))
                .andExpect(jsonPath("$.api.etat").value("OPERATIONNEL"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("acme").doesNotContain("secret-repo");
    }

    @Test
    void idleServiceIsOperationalWithLastReview() {
        long id = store.startReview(9, "acme/app", 3, "c".repeat(40));
        store.finish(id, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
        var s = controller.compute(Instant.now());
        assertThat(s.etat()).isEqualTo("OPERATIONNEL");
        assertThat(s.base().etat()).isEqualTo("OPERATIONNEL");
        assertThat(s.enAttente()).isZero();
        assertThat(s.retardS()).isNull();
        assertThat(s.derniereRevue()).isNotNull();
        assertThat(s.revues24h()).isEqualTo(1);
    }

    @Test
    void lateQueueIsDegraded() {
        job("a", "queued", "2 minutes");
        job("b", "running", "0 seconds");
        var ok = controller.compute(Instant.now());
        assertThat(ok.etat()).isEqualTo("OPERATIONNEL");
        assertThat(ok.enAttente()).isEqualTo(1);
        assertThat(ok.enCours()).isEqualTo(1);

        job("c", "queued", "25 minutes");
        var late = controller.compute(Instant.now());
        assertThat(late.etat()).isEqualTo("DEGRADE");
        assertThat(late.file().etat()).isEqualTo("DEGRADE");
        assertThat(late.retardS()).isGreaterThan(StatusController.QUEUE_LAG_LIMIT.toSeconds());
    }

    @Test
    void retriesScheduledLaterAreNotCountedAsLag() {
        job("d", "queued", "-30 minutes"); // nouvelle tentative prévue dans 30 minutes
        var s = controller.compute(Instant.now());
        assertThat(s.etat()).isEqualTo("OPERATIONNEL");
        assertThat(s.retardS()).isNull();
    }

    @Test
    void mostlyFailingReviewsAreDegraded() {
        long ok = store.startReview(9, "acme/app", 3, "c".repeat(40));
        store.finish(ok, "TERMINEE", 0, 0, BigDecimal.ZERO, false, null);
        long ko = store.startReview(9, "acme/app", 4, "d".repeat(40));
        store.finish(ko, "ECHEC", 0, 0, BigDecimal.ZERO, false, "boom");
        var s = controller.compute(Instant.now());
        assertThat(s.etat()).isEqualTo("DEGRADE");
        assertThat(s.echecs24h()).isEqualTo(1);
    }

    @Test
    void aFailedReviewStillCountsAsLastProcessed() {
        long ko = store.startReview(9, "acme/app", 5, "e".repeat(40));
        store.finish(ko, "ECHEC", 0, 0, BigDecimal.ZERO, false, "boom");
        var s = controller.compute(Instant.now());
        assertThat(s.derniereRevue()).isNotNull();
        assertThat(s.revues24h()).isZero();
        assertThat(s.echecs24h()).isEqualTo(1);
    }
}
