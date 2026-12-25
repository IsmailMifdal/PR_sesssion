package io.prsentinel.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Faux serveur GitHub (API REST minimale) pour les tests. */
public class FakeGitHub implements AutoCloseable {

    public record Request(String method, String path, String query, String authorization, JsonNode body) {}

    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final KeyPair KEYS = generateKeys();

    private final HttpServer server;
    public final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    public final List<ObjectNode> comments = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> reviews = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> checkRuns = Collections.synchronizedList(new ArrayList<>());
    /** Fichiers de la PR : nom → patch unifié. */
    public final Map<String, String> prFiles = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Nombre de mises à jour de check à refuser (403, limite de débit). */
    public final AtomicInteger limitCheckPatches = new AtomicInteger();
    public final java.util.Set<Integer> closedPulls = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Si vrai, un check conclu ne peut plus repasser « en cours ». */
    public volatile boolean refuseReopening;
    public volatile String pullAuthor = "carol";
    public final AtomicInteger tokenCalls = new AtomicInteger();
    public volatile String expiresAt = "2099-01-01T00:00:00Z";
    /** Fichiers du dépôt par « chemin@ref » (API contents). */
    public final Map<String, String> repoFiles = Collections.synchronizedMap(new LinkedHashMap<>());
    /** Si non nul, toute requête hors jeton renvoie ce code. */
    public volatile Integer failWith;
    /** Si vrai, une revue avec des commentaires de ligne est refusée (422), comme quand une ligne sort du diff. */
    public volatile boolean rejectLineComments;
    /** Conclusions successives des checks, dans l'ordre (un check « en cours » n'y figure pas). */
    public final List<String> conclusions = Collections.synchronizedList(new ArrayList<>());

    public FakeGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public static String privateKeyPem() {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(KEYS.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    private static KeyPair generateKeys() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery();
        byte[] raw = ex.getRequestBody().readAllBytes();
        JsonNode body = raw.length == 0 ? null : MAPPER.readTree(raw);
        requests.add(new Request(method, path, query, ex.getRequestHeaders().getFirst("Authorization"), body));

        if (path.endsWith("/access_tokens") && method.equals("POST")) {
            int n = tokenCalls.incrementAndGet();
            respond(ex, 201, MAPPER.createObjectNode().put("token", "ghs_inst_" + n).put("expires_at", expiresAt), null);
            return;
        }
        if (failWith != null) {
            respond(ex, failWith, MAPPER.createObjectNode().put("message", "boom"), null);
            return;
        }
        if (path.matches("/repos/[^/]+/[^/]+/contents/.+") && method.equals("GET")) {
            String file = path.replaceFirst("^/repos/[^/]+/[^/]+/contents/", "");
            String ref = query == null ? "" : query.replaceFirst(".*ref=([^&]+).*", "$1");
            String content = repoFiles.get(file + "@" + ref);
            if (content == null) {
                respond(ex, 404, MAPPER.createObjectNode().put("message", "Not Found"), null);
            } else {
                respond(ex, 200, MAPPER.createObjectNode().put("type", "file").put("size", content.length())
                        .put("encoding", "base64").put("content", Base64.getMimeEncoder().encodeToString(
                                content.getBytes(StandardCharsets.UTF_8))), null);
            }
            return;
        }
        if (path.matches("/repos/.+/pulls/\\d+") && method.equals("GET")) {
            ObjectNode pr = MAPPER.createObjectNode().put("state",
                    closedPulls.contains(Integer.valueOf(path.substring(path.lastIndexOf('/') + 1))) ? "closed" : "open");
            pr.putObject("user").put("login", pullAuthor);
            respond(ex, 200, pr, null);
            return;
        }
        if (path.matches("/repos/.+/pulls/\\d+/files") && method.equals("GET")) {
            ArrayNode files = MAPPER.createArrayNode();
            prFiles.forEach((name, patch) -> {
                ObjectNode f = files.addObject().put("filename", name).put("status", "modified");
                if (!patch.isEmpty()) { // patch vide : GitHub l'omet (diff trop gros)
                    f.put("patch", patch);
                }
            });
            respond(ex, 200, files, null);
            return;
        }
        if (path.matches("/repos/.+/issues/\\d+/comments")) {
            if (method.equals("GET")) {
                ArrayNode arr = MAPPER.createArrayNode();
                synchronized (comments) {
                    comments.forEach(arr::add);
                }
                respond(ex, 200, arr, null);
            } else {
                ObjectNode c = MAPPER.createObjectNode().put("id", 500 + comments.size()).put("body",
                        body.path("body").asText());
                c.putObject("performed_via_github_app").put("id", 42);
                comments.add(c);
                respond(ex, 201, c, null);
            }
            return;
        }
        if (path.matches("/repos/.+/issues/comments/\\d+") && method.equals("PATCH")) {
            long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
            synchronized (comments) {
                for (ObjectNode c : comments) {
                    if (c.path("id").asLong() == id) {
                        c.put("body", body.path("body").asText());
                        respond(ex, 200, c, null);
                        return;
                    }
                }
            }
        }
        if (path.matches("/repos/.+/pulls/\\d+/reviews") && method.equals("POST")) {
            if (rejectLineComments && !body.path("comments").isEmpty()) {
                respond(ex, 422, MAPPER.createObjectNode().put("message", "line must be part of the diff"), null);
                return;
            }
            reviews.add(body);
            respond(ex, 200, MAPPER.createObjectNode().put("id", 900 + reviews.size()), null);
            return;
        }
        if (path.matches("/repos/.+/commits/[^/]+/check-runs") && method.equals("GET")) {
            String wanted = path.replaceFirst(".*/commits/([^/]+)/check-runs", "$1");
            ArrayNode found = MAPPER.createArrayNode();
            for (int i = checkRuns.size() - 1; i >= 0 && found.isEmpty(); i--) {
                if (checkRuns.get(i).path("head_sha").asText().equals(wanted)
                        && query.contains("check_name=" + checkRuns.get(i).path("name").asText())) {
                    found.addObject().put("id", 701 + i);
                }
            }
            respond(ex, 200, MAPPER.createObjectNode().put("total_count", found.size()).set("check_runs", found), null);
            return;
        }
        if (path.matches("/repos/.+/check-runs") && method.equals("POST")) {
            checkRuns.add(body);
            if (body.has("conclusion")) {
                conclusions.add(body.path("conclusion").asText());
            }
            respond(ex, 201, MAPPER.createObjectNode().put("id", 700 + checkRuns.size()), null);
            return;
        }
        if (path.matches("/repos/.+/check-runs/\\d+") && method.equals("PATCH")) {
            int index = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1)) - 701;
            if (limitCheckPatches.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                ex.getResponseHeaders().add("Retry-After", "60");
                respond(ex, 403, MAPPER.createObjectNode().put("message", "secondary rate limit"), null);
                return;
            }
            if (index >= 0 && index < checkRuns.size()) {
                ObjectNode run = (ObjectNode) checkRuns.get(index); // même objet : état courant du check
                if (body.has("conclusion")) {
                    conclusions.add(body.path("conclusion").asText());
                } else if (refuseReopening) {
                    respond(ex, 200, MAPPER.createObjectNode().put("id", 701 + index).put("status", "completed"), null);
                    return;
                } else {
                    run.remove("conclusion");
                }
                run.setAll((ObjectNode) body);
                respond(ex, 200, MAPPER.createObjectNode().put("id", 701 + index)
                        .put("status", body.path("status").asText()), null);
                return;
            }
        }
        respond(ex, 404, MAPPER.createObjectNode().put("message", "Not Found"), null);
    }

    private static void respond(HttpExchange ex, int status, JsonNode json, String link) throws IOException {
        byte[] bytes = MAPPER.writeValueAsString(json).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        if (link != null) {
            ex.getResponseHeaders().add("Link", link);
        }
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
