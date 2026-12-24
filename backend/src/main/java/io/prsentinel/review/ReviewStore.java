package io.prsentinel.review;

import io.prsentinel.agent.Verdict;
import io.prsentinel.scan.Finding;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistance des revues, alertes et verdicts. */
@Repository
public class ReviewStore {

    private final JdbcClient jdbc;

    public ReviewStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Alerte enregistrée, avec son identifiant en base et l'empreinte de sa ligne (stable d'un push à l'autre). */
    public record StoredFinding(long id, Finding finding, String hash) {}

    /** Alerte écartée par une personne : elle n'est ni triée, ni commentée, ni comptée dans le check. */
    public record HumanException(String motif, String auteur) {}

    /**
     * Dernière revue publiée sur la même PR.
     *
     * @param commented empreintes déjà commentées sur la PR
     * @param open empreintes des problèmes confirmés ou à vérifier
     */
    public record PreviousReview(long id, String conclusion, Set<String> commented, Set<String> open) {}

    /** Check à recalculer ; {@code token} distingue cette demande d'une plus récente. */
    public record CheckRefresh(long reviewId, UUID token, int attempts) {}

    /** Faits nécessaires pour recalculer la conclusion d'une revue publiée. */
    public record ReviewFacts(long installationId, String repo, int pr, String sha, int failedScanners,
            RepoConfig.Blocking blocking, Lang lang, int dismissed, List<CheckDecision.Alert> alerts) {}

    public long startReview(long githubInstallationId, String repoFullName, int pr, String sha) {
        long installation = jdbc.sql("""
                INSERT INTO installation (github_installation_id, compte) VALUES (?, ?)
                ON CONFLICT (github_installation_id) DO UPDATE SET compte = EXCLUDED.compte
                RETURNING id""")
                .params(githubInstallationId, repoFullName.substring(0, repoFullName.indexOf('/')))
                .query(Long.class).single();
        long repository = jdbc.sql("""
                INSERT INTO repository (installation_id, nom_complet) VALUES (?, ?)
                ON CONFLICT (nom_complet) DO UPDATE SET installation_id = EXCLUDED.installation_id
                RETURNING id""").params(installation, repoFullName).query(Long.class).single();
        return jdbc.sql("""
                INSERT INTO review (repository_id, pr_numero, commit_sha) VALUES (?, ?, ?) RETURNING id""")
                .params(repository, pr, sha).query(Long.class).single();
    }

    public List<StoredFinding> saveFindings(long reviewId, List<Finding> findings, List<String> hashes) {
        return saveFindings(reviewId, findings, hashes, hashes);
    }

    public List<StoredFinding> saveFindings(long reviewId, List<Finding> findings, List<String> hashes,
            List<String> contextHashes) {
        List<StoredFinding> stored = new ArrayList<>();
        for (int i = 0; i < findings.size(); i++) {
            Finding f = findings.get(i);
            long id = jdbc.sql("""
                    INSERT INTO finding (review_id, outil, regle, fichier, ligne, gravite_outil, message, extrait_hash,
                                         ligne_fin, contexte_hash)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                    .params(reviewId, f.tool(), f.ruleId(), f.path(), f.line(), f.severity(), f.message(),
                            hashes.get(i), f.lastLine(), contextHashes.get(i))
                    .query(Long.class).single();
            stored.add(new StoredFinding(id, f, hashes.get(i)));
        }
        return stored;
    }

    public void saveVerdict(long findingId, String decision, String gravite, String explication, String correctif,
            double confiance, String modele) {
        jdbc.sql("""
                INSERT INTO verdict (finding_id, decision, gravite, explication, correctif, confiance, modele)
                VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(findingId, decision, gravite, explication, correctif, BigDecimal.valueOf(confiance), modele)
                .update();
    }

    public void finish(long reviewId, String statut, long tokensIn, long tokensOut, BigDecimal costUsd,
            boolean blocking, String error) {
        jdbc.sql("""
                UPDATE review SET statut = ?, fin = now(), tokens_entree = ?, tokens_sortie = ?, cout_usd = ?,
                       bloquante = ?, erreur = ?
                WHERE id = ?""")
                .params(statut, tokensIn, tokensOut, costUsd, blocking, error, reviewId).update();
    }

    /**
     * Une revue a déjà été publiée pour ce commit : un nouvel essai ne doit pas la republier.
     *
     * @param since ne compter que les revues commencées depuis cette date (analyse redemandée) ; {@code null} : toutes
     */
    public boolean alreadyPublished(String repoFullName, int pr, String sha, OffsetDateTime since) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM review r JOIN repository p ON p.id = r.repository_id
                    WHERE p.nom_complet = ? AND r.pr_numero = ? AND r.commit_sha = ? AND r.publiee
                      AND (?::timestamptz IS NULL OR r.debut >= ?))""")
                .params(repoFullName, pr, sha, since, since).query(Boolean.class).single();
    }

    public void markPublished(long reviewId) {
        jdbc.sql("UPDATE review SET publiee = true WHERE id = ?").param(reviewId).update();
    }

    // --- D'une revue à la suivante ------------------------------------------------------------------

    public Optional<PreviousReview> previousReview(String repoFullName, int pr, long currentReviewId) {
        return jdbc.sql("""
                SELECT r.id, r.conclusion,
                       coalesce(array_agg(f.extrait_hash) FILTER (WHERE f.commentee), '{}') AS commentees,
                       coalesce(array_agg(f.extrait_hash)
                                FILTER (WHERE v.decision IN ('VRAI_PROBLEME', 'A_VERIFIER')), '{}') AS ouvertes
                FROM review r JOIN repository p ON p.id = r.repository_id
                LEFT JOIN finding f ON f.review_id = r.id LEFT JOIN verdict v ON v.finding_id = f.id
                WHERE p.nom_complet = ? AND r.pr_numero = ? AND r.id < ? AND r.publiee AND r.statut = 'TERMINEE'
                GROUP BY r.id ORDER BY r.id DESC LIMIT 1""")
                .params(repoFullName, pr, currentReviewId)
                .query((rs, i) -> new PreviousReview(rs.getLong("id"), rs.getString("conclusion"),
                        strings(rs, "commentees"), strings(rs, "ouvertes"))).optional();
    }

    private static Set<String> strings(ResultSet rs, String column) throws SQLException {
        Set<String> out = new HashSet<>();
        for (String s : (String[]) rs.getArray(column).getArray()) {
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    public void markCommented(List<Long> findingIds) {
        if (!findingIds.isEmpty()) {
            jdbc.sql("UPDATE finding SET commentee = true WHERE id IN (:ids)").param("ids", findingIds).update();
        }
    }

    // --- Alertes écartées et recalcul du check --------------------------------------------------------

    /** Exception en vigueur (table {@code x}) : non expirée. */
    public static final String ACTIVE_EXCEPTION = "(x.expire_le IS NULL OR x.expire_le > now())";

    /** Exceptions en vigueur du dépôt, par empreinte de contexte. */
    public Map<String, HumanException> activeExceptions(String repoFullName) {
        Map<String, HumanException> out = new HashMap<>();
        jdbc.sql("SELECT x.contexte_hash, x.motif, x.auteur_login FROM alerte_exception x JOIN repository p "
                        + "ON p.id = x.repository_id WHERE p.nom_complet = ? AND " + ACTIVE_EXCEPTION)
                .param(repoFullName)
                .query((rs, i) -> out.put(rs.getString(1), new HumanException(rs.getString(2), rs.getString(3)))).list();
        return out;
    }

    /** Enregistre la conclusion publiée, et de quoi la recalculer. */
    public void recordConclusion(long reviewId, String title, boolean blocking, long failedScanners,
            RepoConfig.Blocking policy, Lang lang) {
        jdbc.sql("UPDATE review SET conclusion = ?, bloquante = ?, scanners_en_echec = ?, blocage = ?, "
                        + "langue = ? WHERE id = ?")
                .params(title, blocking, failedScanners, policy.name(), lang.name(), reviewId).update();
    }

    /**
     * Demande le recalcul du check des PR (activité de moins de 30 jours) dont la dernière revue contient cette
     * alerte. Le worker s'en charge : l'API n'a pas la clé de la GitHub App.
     */
    public int requestCheckRefresh(long repositoryId, String contextHash) {
        return jdbc.sql("""
                INSERT INTO check_refresh (review_id)
                SELECT last.id FROM (
                    SELECT DISTINCT ON (r.pr_numero) r.id FROM review r
                    WHERE r.repository_id = :repo AND r.publiee AND r.statut = 'TERMINEE'
                      AND r.debut > now() - interval '30 days'
                    ORDER BY r.pr_numero, r.id DESC) last
                WHERE EXISTS (SELECT 1 FROM finding f WHERE f.review_id = last.id AND f.contexte_hash = :hash)
                ON CONFLICT (review_id) DO UPDATE SET jeton = gen_random_uuid(), run_after = now(), tentatives = 0""")
                .param("repo", repositoryId).param("hash", contextHash).update();
    }

    /** Réserve une demande ; en cas d'échec elle redevient visible après un délai croissant. */
    public Optional<CheckRefresh> claimCheckRefresh() {
        return jdbc.sql("""
                UPDATE check_refresh SET tentatives = tentatives + 1,
                       run_after = now() + make_interval(secs => 30 * power(2, tentatives))
                WHERE review_id = (SELECT review_id FROM check_refresh WHERE run_after <= now()
                                   ORDER BY run_after LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING review_id, jeton, tentatives""")
                .query((rs, i) -> new CheckRefresh(rs.getLong(1), rs.getObject(2, UUID.class), rs.getInt(3)))
                .optional();
    }

    /** Sans effet si une demande plus récente est arrivée entre-temps (jeton différent). */
    public void finishCheckRefresh(CheckRefresh r) {
        jdbc.sql("DELETE FROM check_refresh WHERE review_id = ? AND jeton = ?").params(r.reviewId(), r.token()).update();
    }

    public Optional<ReviewFacts> reviewFacts(long reviewId) {
        List<CheckDecision.Alert> alerts = new ArrayList<>();
        int[] dismissed = {0};
        jdbc.sql("SELECT f.gravite_outil, v.decision, v.gravite, x.id IS NOT NULL AS ecartee "
                        + "FROM finding f JOIN review r ON r.id = f.review_id LEFT JOIN verdict v ON v.finding_id = f.id "
                        + "LEFT JOIN alerte_exception x ON x.repository_id = r.repository_id "
                        + "AND x.contexte_hash = f.contexte_hash AND " + ACTIVE_EXCEPTION + " WHERE r.id = ?")
                .param(reviewId).query((rs, i) -> {
                    if (rs.getBoolean("ecartee")) {
                        return dismissed[0]++;
                    }
                    String decision = rs.getString("decision");
                    return alerts.add(new CheckDecision.Alert(rs.getString("gravite_outil"),
                            decision == null ? null : Verdict.Decision.valueOf(decision),
                            decision == null ? null : Verdict.Gravite.valueOf(rs.getString("gravite"))));
                }).list();
        return jdbc.sql("""
                SELECT i.github_installation_id, p.nom_complet, r.pr_numero, r.commit_sha, r.scanners_en_echec, r.blocage,
                       r.langue
                FROM review r JOIN repository p ON p.id = r.repository_id JOIN installation i ON i.id = p.installation_id
                WHERE r.id = ? AND r.publiee""").param(reviewId)
                .query((rs, i) -> new ReviewFacts(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                        rs.getInt(5), RepoConfig.Blocking.valueOf(rs.getString(6)), Lang.valueOf(rs.getString(7)), dismissed[0], alerts)).optional();
    }

    /** Revues restées EN_COURS au-delà du bail (worker arrêté) : passées en ECHEC. */
    public int reapStale(java.time.Duration lease) {
        return jdbc.sql("""
                UPDATE review SET statut = 'ECHEC', fin = now(), erreur = coalesce(erreur, 'revue interrompue')
                WHERE statut = 'EN_COURS' AND debut < now() - make_interval(secs => ?)""")
                .param((double) lease.toSeconds()).update();
    }

    /** Coût IA déjà dépensé aujourd'hui (UTC) pour ce dépôt : sert au plafond quotidien. */
    public BigDecimal costToday(String repoFullName) {
        return jdbc.sql("""
                SELECT coalesce(sum(r.cout_usd), 0) FROM review r JOIN repository p ON p.id = r.repository_id
                WHERE p.nom_complet = ? AND r.debut >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'
                """).param(repoFullName).query(BigDecimal.class).single();
    }
}
