package io.prsentinel.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BrevoMailerTest {

    private HttpServer server;
    private final AtomicReference<String> key = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 201;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/smtp/email", ex -> {
            key.set(ex.getRequestHeaders().getFirst("api-key"));
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = (status == 201 ? "{\"messageId\":\"<x>\"}" : "{\"code\":\"unauthorized\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private BrevoMailer mailer(String apiKey, String from) {
        return new BrevoMailer("http://127.0.0.1:" + server.getAddress().getPort() + "/v3/smtp/email", apiKey, from,
                HttpClient.newHttpClient());
    }

    @Test
    void sendsPlainTextWithRecipientsInBcc() throws Exception {
        mailer("cle-test", "rapport@acme.example").send(List.of("a@acme.example", "b@acme.example"), "Sujet",
                "Corps");
        assertThat(key.get()).isEqualTo("cle-test");
        JsonNode json = new ObjectMapper().readTree(body.get());
        assertThat(json.at("/sender/email").asText()).isEqualTo("rapport@acme.example");
        assertThat(json.at("/to/0/email").asText()).isEqualTo("rapport@acme.example");
        assertThat(json.at("/bcc/0/email").asText()).isEqualTo("a@acme.example");
        assertThat(json.at("/bcc/1/email").asText()).isEqualTo("b@acme.example");
        assertThat(json.at("/subject").asText()).isEqualTo("Sujet");
        assertThat(json.at("/textContent").asText()).isEqualTo("Corps");
        assertThat(json.has("htmlContent")).isFalse();
    }

    @Test
    void errorStatusIsReported() {
        status = 401;
        assertThatThrownBy(() -> mailer("mauvaise", "rapport@acme.example").send(List.of("a@acme.example"), "s", "t"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("401");
    }

    @Test
    void disabledWithoutKeyOrSender() {
        assertThat(mailer("", "rapport@acme.example").enabled()).isFalse();
        assertThat(mailer("cle", " ").enabled()).isFalse();
        assertThat(mailer("cle", "rapport@acme.example").enabled()).isTrue();
    }
}
