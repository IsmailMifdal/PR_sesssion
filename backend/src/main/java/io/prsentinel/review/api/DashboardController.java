package io.prsentinel.review.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.prsentinel.auth.SessionStore;
import io.prsentinel.auth.Viewer;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API en lecture seule du tableau de bord : revues, détail d'une PR, métriques et dernière évaluation.
 * Un utilisateur connecté par GitHub ne voit que les dépôts relevés à sa connexion ; l'opérateur voit tout.
 */
@RestController
@RequestMapping("/api")
public class DashboardController {

    static final Set<String> GRAVITES = Set.of("CRITIQUE", "HAUTE", "MOYENNE", "BASSE");

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Path evalReport;
    private final SessionStore sessions;

    public DashboardController(JdbcClient jdbc, ObjectMapper mapper, SessionStore sessions,
            @Value("${sentinel.dashboard.eval-report:eval/report.json}") String evalReport) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.sessions = sessions;
        this.evalReport = Path.of(evalReport);
    }

    /**
     * @param bloquante verdict de cette PR seule
     * @param check conclusion acceptée par GitHub (commune à toutes les PR du commit), ou {@code null}
     */
    public record ReviewSummary(long id, String depot, int pr, String commit, String statut, OffsetDateTime debut,
            Double dureeS, BigDecimal coutUsd, long tokens, boolean bloquante, int alertes, int vraisProblemes,
            int aVerifier, int fauxPositifs, String graviteMax, int ecarteesHumain, String check) {}

    public record VerdictView(String decision, String gravite, String explication, String correctif,
            BigDecimal confiance, String modele) {}

    /** @param monAvis retour de la personne connectée sur ce verdict : vrai (juste), faux (erroné), null (aucun) */
    public record FindingView(long id, String outil, String regle, String fichier, Integer ligne, String graviteOutil,
            String message, VerdictView verdict, Boolean monAvis, ExceptionView exception, boolean ecartable) {}

    /** Décision humaine qui écarte l'alerte (motif, justification, auteur, échéance éventuelle). */
    public record ExceptionView(long id, String motif, String commentaire, String auteur, OffsetDateTime date,
            OffsetDateTime expireLe) {}

    /**
     * @param conclusion titre du check publié sur GitHub ({@code null} pour les revues antérieures)
     * @param peutAgir la personne a le droit d'écriture sur le dépôt GitHub
     * @param enCours une analyse de cette PR est en file ou en cours
     * @param checkEnAttente une décision vient de changer : le check va être recalculé
     * @param plusRecente dernière revue de la même PR, si ce n'est pas celle-ci
     */
    public record ReviewDetail(ReviewSummary revue, List<FindingView> alertes, String conclusion, boolean peutAgir,
            boolean enCours, boolean checkEnAttente, Long plusRecente) {}

    private static final String SUMMARY_SQL = """
            SELECT r.id, p.nom_complet AS depot, r.pr_numero, r.commit_sha, r.statut, r.debut,
                   extract(epoch FROM r.fin - r.debut) AS duree, r.cout_usd, r.tokens_entree + r.tokens_sortie AS tokens,
                   r.bloquante, r.check_publie,
                   count(f.id) AS alertes,
                   count(v.id) FILTER (WHERE v.decision = 'VRAI_PROBLEME' AND x.id IS NULL) AS vrais,
                   count(v.id) FILTER (WHERE v.decision = 'A_VERIFIER' AND x.id IS NULL) AS a_verifier,
                   count(v.id) FILTER (WHERE v.decision = 'FAUX_POSITIF' AND x.id IS NULL) AS faux,
                   count(x.id) AS ecartees_humain,
                   (array_agg(v.gravite ORDER BY CASE v.gravite WHEN 'CRITIQUE' THEN 0 WHEN 'HAUTE' THEN 1
                        WHEN 'MOYENNE' THEN 2 ELSE 3 END) FILTER (WHERE v.decision <> 'FAUX_POSITIF' AND x.id IS NULL))[1] AS gravite_max
            FROM review r
            JOIN repository p ON p.id = r.repository_id
            LEFT JOIN finding f ON f.review_id = r.id
            LEFT JOIN verdict v ON v.finding_id = f.id
            LEFT JOIN alerte_exception x ON x.repository_id = p.id AND x.contexte_hash = f.contexte_hash
                 AND (x.expire_le IS NULL OR x.expire_le > now())
            """;

    /** Condition de visibilité sur le dépôt {@code p} (paramètres {@code :admin} et {@code :uid}). */
    static final String VISIBLE = """
            (:admin OR p.nom_complet IN (SELECT depot FROM user_repo WHERE user_id = :uid))""";

    private ReviewSummary summary(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        double duree = rs.getDouble("duree");
        return new ReviewSummary(rs.getLong("id"), rs.getString("depot"), rs.getInt("pr_numero"),
                rs.getString("commit_sha"), rs.getString("statut"), rs.getObject("debut", OffsetDateTime.class),
                rs.wasNull() ? null : duree, rs.getBigDecimal("cout_usd"), rs.getLong("tokens"), rs.getBoolean("bloquante"),
                rs.getInt("alertes"), rs.getInt("vrais"), rs.getInt("a_verifier"), rs.getInt("faux"),
                rs.getString("gravite_max"), rs.getInt("ecartees_humain"), rs.getString("check_publie"));
    }

    /** Filtres de la liste des revues : recherche (dépôt ou numéro de PR), gravité, période (dates UTC incluses). */
    record Filters(String depot, String gravite, String q, LocalDate depuis, LocalDate jusqu) {

        String grav() {
            return gravite != null && GRAVITES.contains(gravite) ? gravite : null;
        }

        /** Motif ILIKE où les jokers saisis (%, _) sont pris littéralement. */
        String like() {
            return q == null || q.isBlank() ? null
                    : "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        }

        /** « 42 » ou « #42 » : recherche aussi par numéro de PR. */
        Integer prNumber() {
            String t = q == null ? "" : q.strip().replaceFirst("^#", "");
            return t.matches("\\d{1,9}") ? Integer.valueOf(t) : null;
        }
    }

    private List<ReviewSummary> filtered(Viewer viewer, Filters f, int limit, int offset) {
        return jdbc.sql(SUMMARY_SQL + """
                WHERE """ + VISIBLE + """
                  AND (:depot::text IS NULL OR p.nom_complet = :depot)
                  AND (:gravite::text IS NULL OR EXISTS (SELECT 1 FROM finding f2 JOIN verdict v2 ON v2.finding_id = f2.id
                       WHERE f2.review_id = r.id AND v2.gravite = :gravite AND v2.decision <> 'FAUX_POSITIF'
                         AND NOT EXISTS (SELECT 1 FROM alerte_exception x2 WHERE x2.repository_id = p.id
                             AND x2.contexte_hash = f2.contexte_hash AND (x2.expire_le IS NULL OR x2.expire_le > now()))))
                  AND (:qlike::text IS NULL OR p.nom_complet ILIKE :qlike OR r.pr_numero = :qnum)
                  AND (:depuis::date IS NULL OR r.debut >= :depuis::date)
                  AND (:jusqu::date IS NULL OR r.debut < :jusqu::date + 1)
                GROUP BY r.id, p.nom_complet
                ORDER BY r.debut DESC, r.id DESC
                LIMIT :limit OFFSET :offset""")
                .param("admin", viewer.admin()).param("uid", viewer.userId())
                .param("depot", f.depot()).param("gravite", f.grav())
                .param("qlike", f.like()).param("qnum", f.prNumber())
                .param("depuis", f.depuis()).param("jusqu", f.jusqu())
                .param("limit", limit).param("offset", Math.max(0, offset))
                .query(this::summary).list();
    }

    @GetMapping("/reviews")
    public List<ReviewSummary> reviews(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @RequestParam(required = false) String depot, @RequestParam(required = false) String gravite,
            @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate depuis,
            @RequestParam(required = false) LocalDate jusqu, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return filtered(viewer, new Filters(depot, gravite, q, depuis, jusqu), Math.clamp(limit, 1, 200), offset);
    }

    static final int EXPORT_MAX = 5000;

    /** Export CSV des revues (mêmes filtres), pour un tableur. */
    @GetMapping("/reviews/export")
    public ResponseEntity<String> export(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @RequestParam(required = false) String depot, @RequestParam(required = false) String gravite,
            @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate depuis,
            @RequestParam(required = false) LocalDate jusqu) {
        var rows = filtered(viewer, new Filters(depot, gravite, q, depuis, jusqu), EXPORT_MAX, 0);
        StringBuilder csv = new StringBuilder("\uFEFF"); // BOM : accents corrects dans Excel
        csv.append("id;depot;pr;commit;statut;debut_utc;duree_s;cout_usd;bloquante;alertes;vrais_problemes;a_verifier;"
                + "fausses_alertes;gravite_max\r\n");
        for (var r : rows) {
            csv.append(String.join(";", List.of(String.valueOf(r.id()), cell(r.depot()), String.valueOf(r.pr()),
                    cell(r.commit()), cell(r.statut()), r.debut() == null ? "" : r.debut().toInstant().toString(),
                    r.dureeS() == null ? "" : String.valueOf(Math.round(r.dureeS())),
                    r.coutUsd() == null ? "" : r.coutUsd().toPlainString(), r.bloquante() ? "oui" : "non",
                    String.valueOf(r.alertes()), String.valueOf(r.vraisProblemes()), String.valueOf(r.aVerifier()),
                    String.valueOf(r.fauxPositifs()), cell(r.graviteMax())))).append("\r\n");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"pr-sentinel-revues.csv\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(csv.toString());
    }

    /**
     * Cellule CSV sûre : guillemets doublés, et une apostrophe devant =, +, -, @, tabulation ou retour chariot pour
     * qu'un tableur n'exécute jamais de formule venue d'un nom de dépôt ou de fichier.
     */
    static String cell(String v) {
        if (v == null) {
            return "";
        }
        String s = v;
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    public record TrendDay(LocalDate jour, int revues, int critique, int haute, int moyenne, int basse, int ecartees,
            BigDecimal coutUsd) {}

    /** Tendance par jour (UTC) sur les {@code jours} derniers jours, jours vides compris. */
    @GetMapping("/metrics/trend")
    public List<TrendDay> trend(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @RequestParam(defaultValue = "30") int jours) {
        int n = Math.clamp(jours, 7, 180);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate first = today.minusDays(n - 1L);
        Map<LocalDate, int[]> counts = new LinkedHashMap<>();
        Map<LocalDate, BigDecimal> cost = new LinkedHashMap<>();
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            counts.put(d, new int[6]);
            cost.put(d, BigDecimal.ZERO);
        }
        jdbc.sql("""
                SELECT (r.debut AT TIME ZONE 'UTC')::date AS jour, count(*) AS n, coalesce(sum(r.cout_usd), 0) AS cout
                FROM review r JOIN repository p ON p.id = r.repository_id
                WHERE r.statut <> 'IGNOREE' AND r.debut >= :first::date AND """ + VISIBLE + " GROUP BY 1")
                .param("first", first).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, i) -> {
                    LocalDate d = rs.getObject("jour", LocalDate.class);
                    if (counts.containsKey(d)) {
                        counts.get(d)[0] = rs.getInt("n");
                        cost.put(d, rs.getBigDecimal("cout"));
                    }
                    return null;
                }).list();
        jdbc.sql("""
                SELECT (r.debut AT TIME ZONE 'UTC')::date AS jour,
                       count(*) FILTER (WHERE v.decision <> 'FAUX_POSITIF' AND v.gravite = 'CRITIQUE') AS c,
                       count(*) FILTER (WHERE v.decision <> 'FAUX_POSITIF' AND v.gravite = 'HAUTE') AS h,
                       count(*) FILTER (WHERE v.decision <> 'FAUX_POSITIF' AND v.gravite = 'MOYENNE') AS m,
                       count(*) FILTER (WHERE v.decision <> 'FAUX_POSITIF' AND v.gravite = 'BASSE') AS b,
                       count(*) FILTER (WHERE v.decision = 'FAUX_POSITIF') AS fp
                FROM verdict v JOIN finding f ON f.id = v.finding_id JOIN review r ON r.id = f.review_id
                JOIN repository p ON p.id = r.repository_id
                WHERE r.debut >= :first::date AND """ + VISIBLE + " GROUP BY 1")
                .param("first", first).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, i) -> {
                    int[] c = counts.get(rs.getObject("jour", LocalDate.class));
                    if (c != null) {
                        c[1] = rs.getInt("c");
                        c[2] = rs.getInt("h");
                        c[3] = rs.getInt("m");
                        c[4] = rs.getInt("b");
                        c[5] = rs.getInt("fp");
                    }
                    return null;
                }).list();
        return counts.entrySet().stream().map(e -> {
            int[] c = e.getValue();
            return new TrendDay(e.getKey(), c[0], c[1], c[2], c[3], c[4], c[5], cost.get(e.getKey()));
        }).toList();
    }

    @GetMapping("/reviews/{id}")
    public ResponseEntity<ReviewDetail> review(@RequestAttribute(Viewer.ATTR) Viewer viewer, @PathVariable long id) {
        // Revue d'un dépôt non visible : 404, comme si elle n'existait pas.
        var summary = jdbc.sql(SUMMARY_SQL + " WHERE r.id = :id AND " + VISIBLE + " GROUP BY r.id, p.nom_complet")
                .param("id", id).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query(this::summary).optional();
        if (summary.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        List<FindingView> findings = jdbc.sql("""
                SELECT f.id, f.outil, f.regle, f.fichier, f.ligne, f.gravite_outil, f.message,
                       v.decision, v.gravite, v.explication, v.correctif, v.confiance, v.modele, fb.utile AS mon_avis,
                       f.contexte_hash IS NOT NULL AS ecartable, x.id AS x_id, x.motif, x.commentaire, x.auteur_login,
                       x.cree_le AS x_date, x.expire_le
                FROM finding f JOIN review r ON r.id = f.review_id LEFT JOIN verdict v ON v.finding_id = f.id
                LEFT JOIN alerte_exception x ON x.repository_id = r.repository_id AND x.contexte_hash = f.contexte_hash
                     AND (x.expire_le IS NULL OR x.expire_le > now())
                LEFT JOIN verdict_feedback fb ON fb.finding_id = f.id AND fb.auteur_cle = :auteur
                WHERE f.review_id = :id
                ORDER BY CASE WHEN x.id IS NULL THEN 0 ELSE 1 END, CASE v.decision WHEN 'VRAI_PROBLEME' THEN 0 WHEN 'A_VERIFIER' THEN 1 WHEN 'FAUX_POSITIF' THEN 3
                         ELSE 2 END,
                         CASE v.gravite WHEN 'CRITIQUE' THEN 0 WHEN 'HAUTE' THEN 1 WHEN 'MOYENNE' THEN 2 ELSE 3 END, f.id""")
                .param("id", id).param("auteur", FeedbackController.authorKey(viewer))
                .query((rs, i) -> new FindingView(rs.getLong("id"), rs.getString("outil"), rs.getString("regle"),
                        rs.getString("fichier"), (Integer) rs.getObject("ligne"), rs.getString("gravite_outil"),
                        rs.getString("message"), rs.getString("decision") == null ? null
                                : new VerdictView(rs.getString("decision"), rs.getString("gravite"),
                                        rs.getString("explication"), rs.getString("correctif"),
                                        rs.getBigDecimal("confiance"), rs.getString("modele")),
                        (Boolean) rs.getObject("mon_avis"), rs.getObject("x_id") == null ? null
                                : new ExceptionView(rs.getLong("x_id"), rs.getString("motif"),
                                        rs.getString("commentaire"), rs.getString("auteur_login"),
                                        rs.getObject("x_date", OffsetDateTime.class),
                                        rs.getObject("expire_le", OffsetDateTime.class)),
                        rs.getBoolean("ecartable")))
                .list();
        var s = summary.get();
        return jdbc.sql("""
                SELECT r.conclusion,
                       EXISTS (SELECT 1 FROM scan_job j WHERE j.repo_full_name = :depot AND j.pr_number = :pr
                               AND j.status IN ('queued', 'running')) AS en_cours,
                       EXISTS (SELECT 1 FROM check_a_conclure c WHERE c.depot = :depot AND c.commit_sha = r.commit_sha)
                         AS check_en_attente,
                       (SELECT max(n.id) FROM review n WHERE n.repository_id = r.repository_id AND n.pr_numero = r.pr_numero
                          AND n.id > r.id AND n.publiee) AS plus_recente
                FROM review r WHERE r.id = :id""").param("depot", s.depot()).param("pr", s.pr()).param("id", id)
                .query((rs, i) -> ResponseEntity.ok(new ReviewDetail(s, findings, rs.getString("conclusion"),
                        sessions.canWrite(viewer, s.depot()), rs.getBoolean("en_cours"),
                        rs.getBoolean("check_en_attente"), (Long) rs.getObject("plus_recente")))).single();
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics(@RequestAttribute(Viewer.ATTR) Viewer viewer) {
        Map<String, Object> m = new LinkedHashMap<>(jdbc.sql("""
                SELECT count(*) AS revues,
                       coalesce(avg(r.cout_usd), 0) AS cout_moyen_usd,
                       avg(extract(epoch FROM r.fin - r.debut)) FILTER (WHERE r.fin IS NOT NULL) AS duree_moyenne_s,
                       count(*) FILTER (WHERE r.bloquante) AS revues_bloquantes,
                       coalesce(sum(r.cout_usd), 0) AS cout_total_usd
                FROM review r JOIN repository p ON p.id = r.repository_id
                WHERE """ + VISIBLE).param("admin", viewer.admin()).param("uid", viewer.userId()).query().singleRow());
        m.putAll(jdbc.sql("""
                SELECT count(f.id) AS alertes,
                       count(v.id) FILTER (WHERE v.decision = 'VRAI_PROBLEME') AS vrais_problemes,
                       count(v.id) FILTER (WHERE v.decision = 'A_VERIFIER') AS a_verifier,
                       count(v.id) FILTER (WHERE v.decision = 'FAUX_POSITIF') AS faux_positifs
                FROM finding f JOIN review r ON r.id = f.review_id JOIN repository p ON p.id = r.repository_id
                LEFT JOIN verdict v ON v.finding_id = f.id
                WHERE """ + VISIBLE).param("admin", viewer.admin()).param("uid", viewer.userId()).query().singleRow());
        m.putAll(jdbc.sql("""
                SELECT count(*) FILTER (WHERE fb.utile) AS avis_justes,
                       count(*) FILTER (WHERE NOT fb.utile) AS avis_errones
                FROM verdict_feedback fb JOIN finding f ON f.id = fb.finding_id JOIN review r ON r.id = f.review_id
                JOIN repository p ON p.id = r.repository_id
                WHERE """ + VISIBLE).param("admin", viewer.admin()).param("uid", viewer.userId()).query().singleRow());
        Map<String, Object> parGravite = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT v.gravite, count(*) AS n
                FROM verdict v JOIN finding f ON f.id = v.finding_id JOIN review r ON r.id = f.review_id
                JOIN repository p ON p.id = r.repository_id
                WHERE v.decision <> 'FAUX_POSITIF' AND """ + VISIBLE + " GROUP BY v.gravite")
                .param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, i) -> parGravite.put(rs.getString("gravite"), rs.getLong("n"))).list();
        m.put("par_gravite", parGravite);
        m.put("evaluation", latestEvaluation());
        return m;
    }

    /** Qui est connecté, et quels dépôts il voit. */
    @GetMapping("/me")
    public Map<String, Object> me(@RequestAttribute(Viewer.ATTR) Viewer viewer) {
        Map<String, Object> me = new LinkedHashMap<>();
        me.put("login", viewer.login());
        me.put("nom", viewer.nom());
        me.put("avatarUrl", viewer.avatarUrl());
        me.put("admin", viewer.admin());
        me.put("depots", viewer.depots());
        return me;
    }

    private JsonNode latestEvaluation() {
        try {
            return Files.isRegularFile(evalReport) ? mapper.readTree(evalReport.toFile()) : null;
        } catch (IOException e) {
            return null;
        }
    }
}
