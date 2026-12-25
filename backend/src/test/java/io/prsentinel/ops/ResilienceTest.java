package io.prsentinel.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.prsentinel.support.PostgresTestBase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Un service externe qui accepte la connexion et ne répond jamais. En production, le port SMTP filtré par l'hébergeur
 * figeait la sonde de santé ; le même silence côté IA aurait figé l'unique worker.
 */
@AutoConfigureMockMvc
class ResilienceTest extends PostgresTestBase {

    static final ServerSocket SILENT = silent();

    static ServerSocket silent() {
        try {
            return new ServerSocket(0, 50, InetAddress.getLoopbackAddress()); // jamais d'accept(), jamais de réponse
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void close() throws IOException {
        SILENT.close();
    }

    @DynamicPropertySource
    static void silentServices(DynamicPropertyRegistry r) {
        r.add("spring.mail.host", () -> "127.0.0.1");
        r.add("spring.mail.port", SILENT::getLocalPort);
        r.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + SILENT.getLocalPort());
        r.add("spring.ai.openai.api-key", () -> "sk-test");
        r.add("spring.ai.retry.max-attempts", () -> "1");
        r.add("spring.http.client.read-timeout", () -> "1s"); // 90 s en production : même réglage, durée réduite
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ChatModel model;
    @Autowired
    Environment env;

    @Test
    void healthDoesNotDependOnTheMailServer() {
        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> mvc.perform(get("/actuator/health")).andExpect(status().isOk()));
    }

    @Test
    void aSilentModelProviderDoesNotFreezeTheWorker() {
        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThatThrownBy(() -> model.call("bonjour")).isInstanceOf(RuntimeException.class));
    }

    @Test
    void smtpHasTimeouts() {
        assertThat(env.getProperty("spring.mail.properties[mail.smtp.connectiontimeout]")).isEqualTo("5000");
        assertThat(env.getProperty("spring.mail.properties[mail.smtp.timeout]")).isEqualTo("10000");
    }
}
