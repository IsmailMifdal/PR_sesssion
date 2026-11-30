package io.prsentinel.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * État public du service, pour la page « Statut » : API, base, file de tâches, dernière revue traitée.
 *
 * <p>Hors de {@code /api} : aucune authentification. Ne renvoie que des compteurs et des dates, jamais de nom
 * de dépôt, de compte ni de message d'erreur. Le calcul est gardé {@value #CACHE_SECONDS} secondes en mémoire
 * pour qu'un appel répété ne charge pas la base.
 */
@RestController
public class StatusController {

    static final int CACHE_SECONDS = 15;
    /** Une tâche prête qui attend plus longtemps signale un worker arrêté ou saturé. */
    static final Duration QUEUE_LAG_LIMIT = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(StatusController.class);

    private final JdbcClient jdbc;
    private final AtomicReference<Cached> cache = new AtomicReference<>();
    Clock clock = Clock.systemUTC();

    public StatusController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** {@code OPERATIONNEL}, {@code DEGRADE} (file en retard, échecs) ou {@code PANNE} (base injoignable). */
    public record Component(String etat, String detail) {}

    public record Status(String etat, Instant verifieLe, Component api, Component base, Component file,
            int enAttente, int enCours, Long retardS, Instant derniereRevue, int revues24h, int echecs24h) {}

    private record Cached(Instant at, Status status) {}

    private record Queue(int enAttente, int enCours, OffsetDateTime plusAncienne) {}

    private record Reviews(OffsetDateTime derniere, int revues, int echecs) {}

    @CrossOrigin(origins = "*", methods = RequestMethod.GET, maxAge = 3600)
    @GetMapping("/status")
    public ResponseEntity<Status> status() {
        Instant now = clock.instant();
        Cached c = cache.get();
        if (c == null || c.at().plusSeconds(CACHE_SECONDS).isBefore(now)) {
            c = new Cached(now, compute(now));
            cache.set(c);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(CACHE_SECONDS)).cachePublic())
                .body(c.status());
    }

    Status compute(Instant now) {
        Component api = new Component("OPERATIONNEL", "L'API répond.");
        try {
            Queue q = jdbc.sql("""
                    SELECT count(*) FILTER (WHERE status = 'queued'),
                           count(*) FILTER (WHERE status = 'running'),
                           min(run_after) FILTER (WHERE status = 'queued' AND run_after <= now())
                    FROM scan_job WHERE status IN ('queued', 'running')""")
                    .query((rs, i) -> new Queue(rs.getInt(1), rs.getInt(2), rs.getObject(3, OffsetDateTime.class)))
                    .single();
            Reviews r = jdbc.sql("""
                    SELECT (SELECT max(fin) FROM review WHERE statut IN ('TERMINEE', 'IGNOREE', 'ECHEC')),
                           count(*) FILTER (WHERE statut IN ('TERMINEE', 'IGNOREE')),
                           count(*) FILTER (WHERE statut = 'ECHEC')
                    FROM review WHERE debut >= now() - interval '24 hours'""")
                    .query((rs, i) -> new Reviews(rs.getObject(1, OffsetDateTime.class), rs.getInt(2), rs.getInt(3)))
                    .single();
            Long retard = q.plusAncienne() == null ? null
                    : Math.max(0, Duration.between(q.plusAncienne().toInstant(), now).toSeconds());

            Component base = new Component("OPERATIONNEL", "La base de données répond.");
            Component file;
            if (retard != null && retard > QUEUE_LAG_LIMIT.toSeconds()) {
                file = new Component("DEGRADE", "Des pull requests attendent depuis plus de "
                        + QUEUE_LAG_LIMIT.toMinutes() + " minutes : les revues sont retardées.");
            } else if (r.echecs() > 0 && r.echecs() >= r.revues()) {
                file = new Component("DEGRADE", "La plupart des revues des dernières 24 heures ont échoué.");
            } else {
                file = new Component("OPERATIONNEL", q.enAttente() + q.enCours() == 0
                        ? "Aucune pull request en attente."
                        : "Les pull requests reçues sont en cours de traitement.");
            }
            return new Status(file.etat(), now, api, base, file, q.enAttente(), q.enCours(), retard,
                    r.derniere() == null ? null : r.derniere().toInstant(), r.revues(), r.echecs());
        } catch (RuntimeException e) {
            log.warn("statut : base injoignable ({})", e.getClass().getSimpleName());
            Component down = new Component("PANNE", "La base de données ne répond pas.");
            Component file = new Component("PANNE", "Les nouvelles pull requests ne peuvent pas être analysées.");
            return new Status("PANNE", now, api, down, file, 0, 0, null, null, 0, 0);
        }
    }
}
