package io.prsentinel.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.prsentinel.diff.PullRequestDiff;
import io.prsentinel.diff.UnifiedDiffParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Client GitHub App : JWT, jetons d'installation limités, fichiers de PR, commentaire, revue, check run. */
public class GitHubAppClient {

    public static final String MARKER = "<!-- pr-sentinel:report -->";
    /** Permissions minimales du jeton d'installation (limité en plus au seul dépôt de la PR). */
    public static final Map<String, String> TOKEN_PERMISSIONS = Map.of("contents", "read", "pull_requests",
            "write", "checks", "write", "metadata", "read");
    static final int MAX_PAGES = 30;
    private static final Duration TOKEN_SAFETY_MARGIN = Duration.ofMinutes(5);
    private static final Pattern NEXT_LINK = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    private final long appId;
    private final RSAPrivateKey key;
    private final String api;
    private final HttpClient http;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, CachedToken> tokens = new ConcurrentHashMap<>();

    private record CachedToken(String value, Instant expiresAt) {}

    public GitHubAppClient(long appId, String privateKeyPem, String apiUrl, HttpClient http, Clock clock) {
        if (appId <= 0) {
            throw new IllegalStateException("SENTINEL_GITHUB_APP_ID est requis");
        }
        this.appId = appId;
        this.key = PemKeys.readRsaPrivateKey(privateKeyPem);
        this.api = apiUrl.replaceAll("/+$", "");
        this.http = http;
        this.clock = clock;
    }

    public long appId() {
        return appId;
    }

    // --- Authentification ----------------------------------------------------------------------

    public String appJwt() {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(String.valueOf(appId))
                .issueTime(Date.from(now.minusSeconds(60))).expirationTime(Date.from(now.plusSeconds(9 * 60)))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("signature du JWT impossible", e);
        }
    }

    /** Jeton d'installation limité à {@code repo} et aux permissions minimales, mis en cache. */
    public String installationToken(long installationId, String repo) {
        String cacheKey = installationId + "|" + repo;
        CachedToken cached = tokens.get(cacheKey);
        if (cached != null && cached.expiresAt().minus(TOKEN_SAFETY_MARGIN).isAfter(clock.instant())) {
            return cached.value();
        }
        Map<String, Object> body = Map.of("repositories", List.of(repo.substring(repo.indexOf('/') + 1)),
                "permissions", TOKEN_PERMISSIONS);
        JsonNode data = send("POST", "/app/installations/" + installationId + "/access_tokens", appJwt(), body)
                .json();
        String token = data.path("token").asText("");
        if (token.isEmpty()) {
            throw new GitHubException("réponse de jeton d'installation invalide", null);
        }
        Instant expires;
        try {
            expires = OffsetDateTime.parse(data.path("expires_at").asText()).toInstant();
        } catch (RuntimeException e) {
            expires = clock.instant().plus(Duration.ofHours(1)); // durée de vie documentée
        }
        tokens.put(cacheKey, new CachedToken(token, expires));
        return token;
    }

    public void invalidateToken(long installationId, String repo) {
        tokens.remove(installationId + "|" + repo);
    }

    // --- Fichier du dépôt à un commit donné ---------------------------------------------------------

    /** Contenu texte d'un fichier à un commit précis ; vide s'il n'existe pas (404) ou dépasse {@code maxBytes}. */
    public Optional<String> fileAt(String token, String repo, String path, String ref, int maxBytes) {
        try {
            JsonNode f = send("GET", "/repos/" + repo + "/contents/" + path + "?ref=" + ref, token, null).json();
            if (!"file".equals(f.path("type").asText()) || f.path("size").asInt(0) > maxBytes) {
                return Optional.empty();
            }
            byte[] bytes = java.util.Base64.getMimeDecoder().decode(f.path("content").asText(""));
            return Optional.of(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        } catch (GitHubException e) {
            if (Integer.valueOf(404).equals(e.status())) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** @param author identifiant GitHub de l'auteur de la PR */
    public record PullRequest(boolean closed, String author) {}

    /** État actuel d'une PR ; vide si GitHub ne la connaît pas. */
    public Optional<PullRequest> pullRequest(String token, String repo, int pr) {
        try {
            JsonNode p = send("GET", "/repos/" + repo + "/pulls/" + pr, token, null).json();
            return Optional.of(new PullRequest("closed".equals(p.path("state").asText()),
                    p.path("user").path("login").asText("")));
        } catch (GitHubException e) {
            if (Integer.valueOf(404).equals(e.status())) {
                return Optional.empty();
            }
            throw e;
        }
    }

    // --- Diff de la PR ---------------------------------------------------------------------------

    /** Lignes ajoutées par la PR, fichier par fichier (fichiers supprimés exclus). */
    public PullRequestDiff pullRequestDiff(String token, String repo, int pr) {
        Map<String, Set<Integer>> lines = new LinkedHashMap<>();
        Map<String, String> patches = new LinkedHashMap<>();
        Set<String> wholeFiles = new java.util.LinkedHashSet<>();
        String url = api + "/repos/" + repo + "/pulls/" + pr + "/files?per_page=100";
        for (int page = 0; page < MAX_PAGES && url != null; page++) {
            Response resp = send("GET", url, token, null);
            for (JsonNode file : resp.json()) {
                if ("removed".equals(file.path("status").asText())) {
                    continue;
                }
                String name = file.path("filename").asText();
                String patch = file.path("patch").isTextual() ? file.path("patch").asText() : null;
                if (patch == null) {
                    // Diff trop gros pour l'API : on ne sait pas quelles lignes ont changé, on garde tout.
                    wholeFiles.add(name);
                } else {
                    lines.put(name, UnifiedDiffParser.addedLines(patch));
                    patches.put(name, patch);
                }
            }
            url = resp.next();
        }
        return new PullRequestDiff(lines, patches, wholeFiles);
    }

    // --- Commentaire unique (mode alertes brutes) ------------------------------------------------

    public Optional<Long> findReportComment(String token, String repo, int pr) {
        String url = api + "/repos/" + repo + "/issues/" + pr + "/comments?per_page=100";
        for (int page = 0; page < MAX_PAGES && url != null; page++) {
            Response resp = send("GET", url, token, null);
            for (JsonNode c : resp.json()) {
                if (c.path("performed_via_github_app").path("id").asLong() == appId
                        && c.path("body").asText("").contains(MARKER)) {
                    return Optional.of(c.path("id").asLong());
                }
            }
            url = resp.next();
        }
        return Optional.empty();
    }

    public long upsertReportComment(String token, String repo, int pr, String body) {
        Optional<Long> existing = findReportComment(token, repo, pr);
        Response resp = existing.isPresent()
                ? send("PATCH", "/repos/" + repo + "/issues/comments/" + existing.get(), token, Map.of("body", body))
                : send("POST", "/repos/" + repo + "/issues/" + pr + "/comments", token, Map.of("body", body));
        return resp.json().path("id").asLong();
    }

    // --- Revue et check run -----------------------------------------------------------------------

    /** Commentaire de revue sur une ligne, ou un bloc [startLine, line], du nouveau fichier. */
    public record ReviewComment(String path, Integer startLine, int line, String body) {
        public ReviewComment(String path, int line, String body) {
            this(path, null, line, body);
        }
    }

    public long createReview(String token, String repo, int pr, String commitSha, String body,
            List<ReviewComment> comments) {
        List<Map<String, Object>> payloadComments = comments.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", c.path());
            if (c.startLine() != null && c.startLine() < c.line()) { // commentaire sur plusieurs lignes
                m.put("start_line", c.startLine());
                m.put("start_side", "RIGHT");
            }
            m.put("line", c.line());
            m.put("side", "RIGHT");
            m.put("body", c.body());
            return m;
        }).toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("commit_id", commitSha);
        payload.put("event", "COMMENT");
        payload.put("body", body);
        payload.put("comments", payloadComments);
        return send("POST", "/repos/" + repo + "/pulls/" + pr + "/reviews", token, payload).json().path("id").asLong();
    }

    public long createCheckRun(String token, String repo, String name, String headSha, boolean success,
            String title, String summary) {
        return createCheckRun(token, repo, name, headSha, success ? "success" : "failure", title, summary);
    }

    /** @param conclusion {@code success}, {@code failure} ou {@code neutral} (revue non effectuée, ex. quota) */
    public long createCheckRun(String token, String repo, String name, String headSha, String conclusion,
            String title, String summary) {
        return concludeCheckRun(token, repo, null, name, headSha, conclusion, title, summary, null);
    }

    /**
     * Dernier check de ce nom publié par l'app sur ce commit. On le met à jour au lieu d'en empiler un second : GitHub
     * regroupe tous les checks d'une app sur un commit, et un ancien échec pourrait y masquer le nouveau résultat.
     */
    public Optional<Long> latestCheckRun(String token, String repo, String name, String headSha) {
        JsonNode runs = send("GET", "/repos/" + repo + "/commits/" + headSha + "/check-runs?filter=latest&per_page=1&app_id="
                + appId + "&check_name=" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"), token, null).json();
        JsonNode id = runs.path("check_runs").path(0).path("id");
        return id.isIntegralNumber() ? Optional.of(id.asLong()) : Optional.empty();
    }

    /** Check « en cours », visible sur la PR dès le début de l'analyse : celui du commit est repris s'il existe. */
    public long startCheckRun(String token, String repo, String name, String headSha, String title, String summary) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("status", "in_progress");
        payload.put("output", Map.of("title", title, "summary", summary));
        Optional<Long> existing = latestCheckRun(token, repo, name, headSha);
        if (existing.isPresent()) {
            try {
                JsonNode run = send("PATCH", "/repos/" + repo + "/check-runs/" + existing.get(), token, payload).json();
                if ("in_progress".equals(run.path("status").asText())) {
                    return existing.get();
                }
            } catch (GitHubException e) {
                if (!e.isPermanent()) {
                    throw e;
                }
            }
        }
        payload.put("head_sha", headSha); // aucun check, ou GitHub refuse de le rouvrir
        return send("POST", "/repos/" + repo + "/check-runs", token, payload).json().path("id").asLong();
    }

    /**
     * Conclut un check run.
     *
     * @param checkRunId check « en cours » à conclure ; {@code null} pour en créer un directement conclu
     * @param detailsUrl lien « Details » (revue dans la console), ou {@code null}
     */
    public long concludeCheckRun(String token, String repo, Long checkRunId, String name, String headSha,
            String conclusion, String title, String summary, String detailsUrl) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("status", "completed");
        payload.put("conclusion", conclusion);
        payload.put("output", Map.of("title", title, "summary", summary));
        if (detailsUrl != null) {
            payload.put("details_url", detailsUrl);
        }
        if (checkRunId != null) {
            return send("PATCH", "/repos/" + repo + "/check-runs/" + checkRunId, token, payload).json().path("id")
                    .asLong();
        }
        payload.put("head_sha", headSha);
        return send("POST", "/repos/" + repo + "/check-runs", token, payload).json().path("id").asLong();
    }

    // --- Transport --------------------------------------------------------------------------------

    record Response(int status, JsonNode json, String next) {}

    private Response send(String method, String pathOrUrl, String bearer, Object body) {
        String url = pathOrUrl.startsWith("http") ? pathOrUrl : api + pathOrUrl;
        if (!url.startsWith(api + "/")) {
            throw new GitHubException("URL hors de l'API GitHub configurée", null);
        }
        String shortPath = url.substring(api.length());
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + bearer).header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "pr-sentinel");
        try {
            if (body == null) {
                req.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                req.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            }
            HttpResponse<byte[]> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 400) {
                boolean limited = rateLimited(resp);
                throw new GitHubException(method + " " + shortPath + " : HTTP " + resp.statusCode()
                        + (limited ? " (limite de débit)" : ""), resp.statusCode(), limited);
            }
            JsonNode json = resp.body().length == 0 ? mapper.createObjectNode() : mapper.readTree(resp.body());
            String next = resp.headers().firstValue("Link").map(GitHubAppClient::nextLink).orElse(null);
            return new Response(resp.statusCode(), json, next);
        } catch (IOException e) {
            throw new GitHubException(method + " " + shortPath + " : " + e.getClass().getSimpleName(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitHubException(method + " " + shortPath + " : interrompu", null);
        }
    }

    /** Limite de débit primaire (quota épuisé) ou secondaire ({@code Retry-After}, message explicite). */
    private static boolean rateLimited(HttpResponse<byte[]> resp) {
        if (resp.statusCode() == 429) {
            return true;
        }
        return resp.statusCode() == 403 && (resp.headers().firstValue("Retry-After").isPresent()
                || resp.headers().firstValue("X-RateLimit-Remaining").filter("0"::equals).isPresent()
                || new String(resp.body(), java.nio.charset.StandardCharsets.UTF_8).contains("rate limit"));
    }

    static String nextLink(String header) {
        Matcher m = NEXT_LINK.matcher(header);
        return m.find() ? m.group(1) : null;
    }
}
