package io.prsentinel.review.api;

import io.prsentinel.activity.ActivityLog;
import io.prsentinel.auth.SessionStore;
import io.prsentinel.auth.Viewer;
import io.prsentinel.webhook.CheckLedger;
import io.prsentinel.webhook.JobQueue;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Décisions humaines sur une alerte. L'agent se trompe parfois : sans moyen de l'écarter, une fausse alerte critique
 * bloquerait la PR sans issue, et l'équipe finirait par retirer le check.
 *
 * <p>Garde-fous : droit d'écriture sur le dépôt GitHub, justification obligatoire, décision visible dans la revue, le
 * check et le journal d'activité, et limitée à ce code précis (elle tombe s'il change). Un risque accepté expire.
 */
@RestController
public class ExceptionController {

    static final Set<String> MOTIFS = Set.of("FAUX_POSITIF", "RISQUE_ACCEPTE", "CODE_DE_TEST");
    static final int MIN_COMMENT = 5;
    static final int MAX_COMMENT = 500;
    /** Un risque accepté n'est pas un risque oublié : il se réexamine tous les trois mois. */
    static final int ACCEPTED_RISK_DAYS = 90;

    private final JdbcClient jdbc;
    private final CheckLedger checks;
    private final SessionStore sessions;
    private final JobQueue queue;
    private final ActivityLog activity;

    public ExceptionController(JdbcClient jdbc, CheckLedger checks, SessionStore sessions, JobQueue queue,
            ActivityLog activity) {
        this.jdbc = jdbc;
        this.checks = checks;
        this.sessions = sessions;
        this.queue = queue;
        this.activity = activity;
    }

    private record Target(long repositoryId, long installationId, String depot, int pr, String outil, String regle,
            String fichier, Integer ligne, String hash, String decision) {}

    /** Alerte d'un dépôt visible ; vide sinon (404, comme si elle n'existait pas). */
    private Optional<Target> target(Viewer viewer, long findingId) {
        return jdbc.sql("""
                SELECT p.id, i.github_installation_id, p.nom_complet, r.pr_numero, f.outil, f.regle, f.fichier, f.ligne,
                       f.contexte_hash, v.decision
                FROM finding f JOIN review r ON r.id = f.review_id JOIN repository p ON p.id = r.repository_id
                JOIN installation i ON i.id = p.installation_id LEFT JOIN verdict v ON v.finding_id = f.id
                WHERE f.id = :id AND """ + DashboardController.VISIBLE)
                .param("id", findingId).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, n) -> new Target(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), (Integer) rs.getObject(8), rs.getString(9), rs.getString(10)))
                .optional();
    }

    public record DismissRequest(String motif, String commentaire) {}

    @PutMapping("/api/findings/{id}/exception")
    @Transactional
    public ResponseEntity<Map<String, String>> dismiss(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @PathVariable long id, @RequestBody DismissRequest req) {
        var found = target(viewer, id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Target t = found.get();
        if (!sessions.canWrite(viewer, t.depot())) {
            return error(403, "ecriture");
        }
        String comment = req.commentaire() == null ? "" : req.commentaire().strip();
        if (req.motif() == null || !MOTIFS.contains(req.motif())) {
            return error(400, "motif");
        }
        if (comment.length() < MIN_COMMENT || comment.length() > MAX_COMMENT) {
            return error(400, "commentaire");
        }
        if (t.hash() == null) {
            return error(409, "ancienne"); // revue antérieure aux exceptions : relancer l'analyse d'abord
        }
        String author = FeedbackController.authorKey(viewer);
        jdbc.sql("""
                INSERT INTO alerte_exception (repository_id, contexte_hash, outil, regle, fichier, ligne, motif,
                                              commentaire, auteur_cle, auteur_login, expire_le)
                VALUES (:repo, :hash, :outil, :regle, :fichier, :ligne, :motif, :commentaire, :cle, :login,
                        CASE WHEN :motif = 'RISQUE_ACCEPTE' THEN now() + make_interval(days => :jours) END)
                ON CONFLICT (repository_id, contexte_hash) DO UPDATE SET motif = excluded.motif,
                    commentaire = excluded.commentaire, auteur_cle = excluded.auteur_cle,
                    auteur_login = excluded.auteur_login, cree_le = now(), expire_le = excluded.expire_le,
                    expiration_traitee = false""")
                .param("repo", t.repositoryId()).param("hash", t.hash()).param("outil", t.outil())
                .param("regle", t.regle()).param("fichier", t.fichier()).param("ligne", t.ligne())
                .param("motif", req.motif()).param("commentaire", comment).param("cle", author)
                .param("login", viewer.login()).param("jours", ACCEPTED_RISK_DAYS).update();
        if (req.motif().equals("FAUX_POSITIF") && t.decision() != null && !t.decision().equals("FAUX_POSITIF")) {
            // Dire « c'est une fausse alerte », c'est aussi dire que l'agent s'est trompé : utile à l'évaluation.
            jdbc.sql("""
                    INSERT INTO verdict_feedback (finding_id, auteur_cle, auteur_login, utile, commentaire)
                    VALUES (?, ?, ?, false, ?)
                    ON CONFLICT (finding_id, auteur_cle) DO UPDATE SET utile = false, commentaire = excluded.commentaire,
                        cree_le = now()""").params(id, author, viewer.login(), comment).update();
        }
        checks.oweForAlert(t.repositoryId(), t.hash());
        activity.record(viewer, t.installationId(), ActivityLog.ALERTE_ECARTEE, detail(t, req.motif()));
        return ResponseEntity.noContent().build();
    }

    /** Rétablit une alerte écartée, depuis la revue ou depuis la liste des exceptions. */
    @DeleteMapping("/api/exceptions/{id}")
    @Transactional
    public ResponseEntity<Map<String, String>> restore(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @PathVariable long id) {
        var found = jdbc.sql("""
                SELECT p.id, i.github_installation_id, p.nom_complet, 0, x.outil, x.regle, x.fichier, x.ligne,
                       x.contexte_hash, x.motif
                FROM alerte_exception x JOIN repository p ON p.id = x.repository_id
                JOIN installation i ON i.id = p.installation_id
                WHERE x.id = :id AND """ + DashboardController.VISIBLE)
                .param("id", id).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, n) -> new Target(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), (Integer) rs.getObject(8), rs.getString(9), rs.getString(10)))
                .optional();
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Target t = found.get();
        if (!sessions.canWrite(viewer, t.depot())) {
            return error(403, "ecriture");
        }
        jdbc.sql("DELETE FROM alerte_exception WHERE id = ?").param(id).update();
        checks.oweForAlert(t.repositoryId(), t.hash());
        activity.record(viewer, t.installationId(), ActivityLog.ALERTE_RETABLIE, detail(t, t.decision()));
        return ResponseEntity.noContent().build();
    }

    public record ExceptionRow(long id, String depot, String outil, String regle, String fichier, Integer ligne,
            String motif, String commentaire, String auteur, OffsetDateTime date, OffsetDateTime expireLe,
            boolean expiree, boolean peutAgir, Long derniereRevue) {}

    /** Toutes les alertes écartées des dépôts visibles : ce qu'un responsable sécurité relit régulièrement. */
    @GetMapping("/api/exceptions")
    public List<ExceptionRow> list(@RequestAttribute(Viewer.ATTR) Viewer viewer) {
        return jdbc.sql("""
                SELECT x.id, p.nom_complet, x.outil, x.regle, x.fichier, x.ligne, x.motif, x.commentaire, x.auteur_login,
                       x.cree_le, x.expire_le, x.expire_le IS NOT NULL AND x.expire_le <= now() AS expiree,
                       :admin OR EXISTS (SELECT 1 FROM user_repo u WHERE u.user_id = :uid AND u.depot = p.nom_complet
                                         AND u.ecriture) AS peut_agir,
                       (SELECT max(f.review_id) FROM finding f JOIN review r ON r.id = f.review_id
                        WHERE f.contexte_hash = x.contexte_hash AND r.repository_id = p.id) AS derniere_revue
                FROM alerte_exception x JOIN repository p ON p.id = x.repository_id
                WHERE """ + DashboardController.VISIBLE + " ORDER BY x.cree_le DESC, x.id DESC LIMIT 500")
                .param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, i) -> new ExceptionRow(rs.getLong("id"), rs.getString("nom_complet"), rs.getString("outil"),
                        rs.getString("regle"), rs.getString("fichier"), (Integer) rs.getObject("ligne"),
                        rs.getString("motif"), rs.getString("commentaire"), rs.getString("auteur_login"),
                        rs.getObject("cree_le", OffsetDateTime.class), rs.getObject("expire_le", OffsetDateTime.class),
                        rs.getBoolean("expiree"), rs.getBoolean("peut_agir"), (Long) rs.getObject("derniere_revue")))
                .list();
    }

    private record ReviewTarget(long installationId, String depot, int pr, String sha, boolean outdated) {}

    /** Relance l'analyse du commit d'une revue (droit d'écriture requis : elle consomme le budget du dépôt). */
    @PostMapping("/api/reviews/{id}/rerun")
    public ResponseEntity<Map<String, String>> rerun(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @PathVariable long id) {
        var found = jdbc.sql("""
                SELECT i.github_installation_id, p.nom_complet, r.pr_numero, r.commit_sha,
                       EXISTS (SELECT 1 FROM scan_job mine JOIN scan_job newer ON newer.repo_full_name = mine.repo_full_name
                                   AND newer.pr_number = mine.pr_number AND newer.generation > mine.generation
                               WHERE mine.repo_full_name = p.nom_complet AND mine.pr_number = r.pr_numero
                                 AND mine.head_sha = r.commit_sha) AS depassee
                FROM review r JOIN repository p ON p.id = r.repository_id JOIN installation i ON i.id = p.installation_id
                WHERE r.id = :id AND """ + DashboardController.VISIBLE)
                .param("id", id).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, n) -> new ReviewTarget(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                        rs.getBoolean(5)))
                .optional();
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        ReviewTarget t = found.get();
        if (!sessions.canWrite(viewer, t.depot())) {
            return error(403, "ecriture");
        }
        if (t.outdated()) {
            return error(409, "depassee"); // un commit plus récent a remplacé celui-ci
        }
        if (queue.rerun(t.depot(), t.sha(), t.pr()) == 0) {
            return error(409, "ancienne"); // tâche purgée après 30 jours : pousser un commit
        }
        activity.record(viewer, t.installationId(), ActivityLog.ANALYSE_RELANCEE,
                Map.of("depot", t.depot(), "pr", t.pr()));
        return ResponseEntity.accepted().build();
    }

    private static Map<String, Object> detail(Target t, String motif) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("depot", t.depot());
        d.put("regle", t.regle());
        d.put("fichier", t.fichier());
        d.put("motif", motif);
        return d;
    }

    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("erreur", code));
    }
}
