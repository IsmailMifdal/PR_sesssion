package io.prsentinel.webhook;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.prsentinel.privacy.DataPurge;
import java.util.ArrayList;
import java.util.List;
import io.prsentinel.agent.SafeFiles;
import io.prsentinel.config.SentinelProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Réception des webhooks GitHub : signature, filtre d'événements, mise en file. Répond en quelques ms. */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "sentinel.webhook", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private final SentinelProperties props;
    private final JobQueue queue;
    private final ObjectMapper mapper;
    private final DataPurge purge;
    private final CheckLedger checks;

    public WebhookController(SentinelProperties props, JobQueue queue, ObjectMapper mapper, DataPurge purge,
            CheckLedger checks) {
        this.props = props;
        this.queue = queue;
        this.mapper = mapper;
        this.purge = purge;
        this.checks = checks;
        props.webhook().secretBytes(); // échoue au démarrage si le secret est faible ou absent
    }

    @PostMapping("/webhooks/github")
    public ResponseEntity<Map<String, Object>> receive(HttpServletRequest request) throws IOException {
        int limit = props.webhook().maxPayloadBytes();
        if (request.getContentLengthLong() > limit) {
            return error(HttpStatus.PAYLOAD_TOO_LARGE, "payload trop volumineux");
        }
        byte[] body = readBounded(request.getInputStream(), limit);
        if (body == null) {
            return error(HttpStatus.PAYLOAD_TOO_LARGE, "payload trop volumineux");
        }
        if (!WebhookSignature.verify(props.webhook().secretBytes(), body,
                request.getHeader("X-Hub-Signature-256"))) {
            log.warn("webhook rejeté : signature invalide");
            return error(HttpStatus.UNAUTHORIZED, "signature invalide");
        }

        String event = String.valueOf(request.getHeader("X-GitHub-Event"));
        if (event.equals("ping")) {
            return ResponseEntity.ok(Map.of("status", "pong"));
        }
        if (event.equals("installation") || event.equals("installation_repositories")) {
            return uninstall(event, body);
        }
        if (event.equals("check_run") || event.equals("check_suite")) {
            return rerun(event, body);
        }
        if (!event.equals("pull_request")) {
            return accepted(Map.of("status", "ignored"));
        }

        NewJob job;
        try {
            JsonNode payload = mapper.readTree(body);
            var closed = PullRequestEventParser.closed(payload);
            if (closed.isPresent()) {
                // Une PR fermée ne doit plus bloquer celles qui partagent son commit.
                NewJob pr = closed.get();
                return accepted(Map.of("status", checks.oweIfShared(pr.installationId(), pr.repoFullName(), pr.headSha(),
                        pr.prNumber()) ? "check" : "ignored"));
            }
            var parsed = PullRequestEventParser.parse(request.getHeader("X-GitHub-Delivery"), payload);
            if (parsed.isEmpty()) {
                return accepted(Map.of("status", "ignored"));
            }
            job = parsed.get();
        } catch (JacksonException | InvalidPayloadException e) {
            return error(HttpStatus.BAD_REQUEST, "payload invalide");
        }

        JobQueue.EnqueueResult result = queue.enqueue(job, props.queue().maxAttempts());
        if (result.duplicate()) {
            return accepted(Map.of("status", "duplicate"));
        }
        log.info("tâche {} en file pour {}#{} @ {}", result.jobId(), job.repoFullName(), job.prNumber(),
                job.headSha().substring(0, 12));
        return accepted(Map.of("status", "queued", "job_id", result.jobId()));
    }

    /**
     * App désinstallée ou dépôts retirés : les données correspondantes sont effacées aussitôt (RGPD). L'événement
     * est signé par GitHub, comme tous les autres ; les autres actions (installation, ajout) sont ignorées.
     */
    private ResponseEntity<Map<String, Object>> uninstall(String event, byte[] body) {
        JsonNode json;
        try {
            json = mapper.readTree(body);
        } catch (IOException e) {
            return error(HttpStatus.BAD_REQUEST, "payload invalide");
        }
        String action = json.path("action").asText("");
        long installation = json.path("installation").path("id").asLong(0);
        if (event.equals("installation") && action.equals("deleted") && installation > 0) {
            purge.installation(installation);
            return accepted(Map.of("status", "purged"));
        }
        if (event.equals("installation_repositories") && action.equals("removed")) {
            List<String> repos = new ArrayList<>();
            json.path("repositories_removed").forEach(r -> {
                String name = r.path("full_name").asText("");
                if (name.matches("[\\w.-]+/[\\w.-]+")) {
                    repos.add(name);
                }
            });
            purge.repositories(repos);
            return accepted(Map.of("status", "purged"));
        }
        return accepted(Map.of("status", "ignored"));
    }

    /**
     * Bouton « Re-run » de GitHub sur notre check : l'analyse du commit repart. La PR est retrouvée par nos propres
     * tâches (GitHub ne la fournit pas pour les PR venant d'un fork).
     */
    private ResponseEntity<Map<String, Object>> rerun(String event, byte[] body) {
        JsonNode json;
        try {
            json = mapper.readTree(body);
        } catch (IOException e) {
            return error(HttpStatus.BAD_REQUEST, "payload invalide");
        }
        JsonNode target = json.path(event);
        boolean ours = event.equals("check_suite") || props.github().checkName().equals(target.path("name").asText());
        String repo = json.path("repository").path("full_name").asText("");
        String sha = target.path("head_sha").asText("");
        if (!json.path("action").asText().equals("rerequested") || !ours || !sha.matches("[0-9a-f]{40}")) {
            return accepted(Map.of("status", "ignored"));
        }
        int n = queue.rerun(repo, sha, null);
        log.info("relance demandée sur GitHub pour {} @ {} : {} tâche(s)", SafeFiles.displayPath(repo),
                sha.substring(0, 12), n);
        return accepted(Map.of("status", n > 0 ? "queued" : "ignored"));
    }

    /** Lit au plus {@code limit} octets ; {@code null} si le corps est plus gros. */
    static byte[] readBounded(InputStream in, int limit) throws IOException {
        byte[] data = in.readNBytes(limit + 1);
        return data.length > limit ? null : data;
    }

    private static ResponseEntity<Map<String, Object>> accepted(Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String detail) {
        return ResponseEntity.status(status).body(Map.of("detail", detail));
    }
}
