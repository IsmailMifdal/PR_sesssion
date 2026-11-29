package io.prsentinel.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Envoi d'e-mails par l'API HTTPS de Brevo ({@code POST /v3/smtp/email}). Sert quand l'hébergeur bloque le SMTP
 * sortant (ports 25/465/587 fermés sur les offres Free, Trial et Hobby de Railway). Les destinataires sont en copie
 * cachée, comme pour l'envoi SMTP : aucun ne voit l'adresse des autres.
 */
public class BrevoMailer implements Mailer {

    private final String apiUrl;
    private final String apiKey;
    private final String from;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    /** @param apiUrl {@code https://api.brevo.com/v3/smtp/email} en production */
    public BrevoMailer(String apiUrl, String apiKey, String from, HttpClient http) {
        this.apiUrl = apiUrl;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.from = from == null ? "" : from.trim();
        this.http = http;
    }

    @Override
    public boolean enabled() {
        return !apiKey.isEmpty() && !from.isEmpty();
    }

    @Override
    public void send(List<String> to, String subject, String text) {
        if (!enabled()) {
            throw new IllegalStateException("e-mail non configuré");
        }
        Map<String, Object> body = Map.of(
                "sender", Map.of("email", from, "name", "PR Sentinel"),
                "to", List.of(Map.of("email", from)),
                "bcc", to.stream().map(a -> Map.of("email", a)).toList(),
                "subject", subject,
                "textContent", text);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(apiUrl)).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                // Le corps de l'erreur Brevo ne contient pas la clé ; on le tronque pour les journaux.
                String detail = res.body() == null ? "" : res.body();
                throw new IllegalStateException("Brevo a répondu " + res.statusCode() + " : "
                        + detail.substring(0, Math.min(200, detail.length())));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Brevo injoignable : " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrompu", e);
        }
    }
}
