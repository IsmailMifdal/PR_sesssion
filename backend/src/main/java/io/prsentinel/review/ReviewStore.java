package io.prsentinel.review;

import io.prsentinel.agent.Verdict;
import io.prsentinel.scan.Finding;
import io.prsentinel.webhook.CheckLedger;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistance des revues, alertes et verdicts. */
@Repository
public class ReviewStore {

    private final JdbcClient jdbc;

    public ReviewStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Alerte enregistrée.
     *
     * @param hash empreinte de sa ligne, stable d'un push à l'autre
     * @param context empreinte de la ligne et de ses voisines, ou {@code null} si le code est illisible
     */
    public record StoredFinding(long id, Finding finding, String hash, String context) {
        public Mark mark() {
            return new Mark(hash, context);
        }
    }

    /** Alerte d'une revue précédente. Deux lignes identiques d'un même fichier ont la même empreinte de ligne. */
    public record Mark(String hash, String context) {}

    /** Registre des checks dus. */
    CheckLedger checks() {
        return new CheckLedger(jdbc);
    }

    /** Alerte écartée par une personne : elle n'est ni triée, ni commentée, ni comptée dans le check. */
    public record HumanException(String motif, String auteur) {}

    /**
     * Dernière revue triée et publiée sur la même PR.
     *
     * @param commented alertes déjà commentées sur la PR
     * @param open problèmes confirmés ou à vérifier
     */
    public record PreviousReview(long id, String conclusion, List<Mark> commented, List<Mark> open) {}

    /**
     * Où en est une PR sur un commit.
     *
     * @param lastReview dernière revue publiée, y compris « quota atteint »
     * @param verdictReview dernière revue publiée qui porte un verdict (analyse faite, ou impossible)
     * @param lost analyse abandonnée sans que personne n'ait pu l'enregistrer
     */
    public record Standing(int pr, Long lastReview, Long verdictReview, boolean lost) {}

    /** Alerte écartée, telle qu'on l'annonce sur la PR. */
    public record DismissedAlert(String path, Integer line, HumanException exception) {}

    /**
     * Faits nécessaires pour calculer la conclusion d'une revue publiée.
     *
     * @param note revue sans agent : raison des alertes brutes ; analyse impossible ou quota : texte du check
     */
    public record ReviewFacts(long reviewId, String statut, String conclusion, String note, int failedScanners,
            RepoConfig.Blocking blocking, Lang lang, List<DismissedAlert> dismissed, List<CheckDecision.Alert> alerts) {}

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
            stored.add(new StoredFinding(id, f, hashes.get(i), contextHashes.get(i)));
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
     * Une revue a déjà été publiée pour ce commit : un nouvel essai ne doit pas la republier. Une analyse abandonnée
     * n'en est pas une.
     *
     * @param since ne compter que les revues commencées depuis cette date (analyse redemandée) ; {@code null} : toutes
     */
    public boolean alreadyPublished(String repoFullName, int pr, String sha, OffsetDateTime since) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM review r JOIN repository p ON p.id = r.repository_id
                    WHERE p.nom_complet = ? AND r.pr_numero = ? AND r.commit_sha = ? AND r.publiee AND r.statut <> 'ECHEC'
                      AND (?::timestamptz IS NULL OR r.debut >= ?))""")
                .params(repoFullName, pr, sha, since, since).query(Boolean.class).single();
    }

    public void markPublished(long reviewId) {
        jdbc.sql("UPDATE review SET publiee = true WHERE id = ?").param(reviewId).update();
    }

    // --- D'une revue à la suivante ------------------------------------------------------------------

    public Optional<PreviousReview> previousReview(String repoFullName, int pr, long currentReviewId) {
        // Une revue sans agent (note) ne commente aucune ligne : la prendre comme référence ferait tout répéter.
        return jdbc.sql("""
                SELECT r.id, r.conclusion FROM review r JOIN repository p ON p.id = r.repository_id
                WHERE p.nom_complet = ? AND r.pr_numero = ? AND r.id < ? AND r.publiee AND r.statut = 'TERMINEE'
                  AND r.note IS NULL
                ORDER BY r.id DESC LIMIT 1""")
                .params(repoFullName, pr, currentReviewId)
                .query((rs, i) -> new PreviousReview(rs.getLong("id"), rs.getString("conclusion"), new ArrayList<>(),
                        new ArrayList<>())).optional().map(this::withMarks);
    }

    private PreviousReview withMarks(PreviousReview previous) {
        jdbc.sql("""
                SELECT f.extrait_hash, f.contexte_hash, f.commentee,
                       coalesce(v.decision IN ('VRAI_PROBLEME', 'A_VERIFIER'), false) AS ouverte
                FROM finding f LEFT JOIN verdict v ON v.finding_id = f.id
                WHERE f.review_id = ? AND f.extrait_hash IS NOT NULL ORDER BY f.id""").param(previous.id())
                .query((rs, i) -> {
                    Mark mark = new Mark(rs.getString(1), rs.getString(2));
                    if (rs.getBoolean("commentee")) {
                        previous.commented().add(mark);
                    }
                    if (rs.getBoolean("ouverte")) {
                        previous.open().add(mark);
                    }
                    return mark;
                }).list();
        return previous;
    }

    public void markCommented(List<Long> findingIds) {
        if (!findingIds.isEmpty()) {
            jdbc.sql("UPDATE finding SET commentee = true WHERE id IN (:ids)").param("ids", findingIds).update();
        }
    }

    /** Alertes écartées avant le triage : rétablies plus tard, elles n'ont aucun verdict. */
    public void markDismissed(List<Long> findingIds) {
        if (!findingIds.isEmpty()) {
            jdbc.sql("UPDATE finding SET ecartee = true WHERE id IN (:ids)").param("ids", findingIds).update();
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

    /**
     * La revue est visible sur la PR : on l'enregistre avec de quoi calculer la conclusion du check, que
     * {@link CheckSettler} publiera ensuite.
     */
    public void recordPublished(long reviewId, String title, boolean blocking, long failedScanners,
            RepoConfig.Blocking policy, Lang lang, String note) {
        jdbc.sql("UPDATE review SET publiee = true, conclusion = ?, bloquante = ?, scanners_en_echec = ?, blocage = ?, "
                        + "langue = ?, note = ? WHERE id = ?")
                .params(title, blocking, failedScanners, policy.name(), lang.name(), note, reviewId).update();
    }

    /** Conclusion acceptée par GitHub, pour la revue d'une PR de ce commit. */
    public void recordCheck(long reviewId, String conclusion, boolean blocking, String githubConclusion) {
        jdbc.sql("UPDATE review SET conclusion = ?, bloquante = ?, check_publie = ? WHERE id = ?")
                .params(conclusion, blocking, githubConclusion, reviewId).update();
    }

    public void recordCheck(long reviewId, String githubConclusion) {
        jdbc.sql("UPDATE review SET check_publie = ? WHERE id = ?").params(githubConclusion, reviewId).update();
    }

    /**
     * Les PR dont ce commit est le dernier, avec la revue qui fait foi pour chacune. Une PR passée à un autre commit
     * n'a plus rien à dire sur celui-ci.
     */
    public List<Standing> standings(String repoFullName, String sha) {
        return jdbc.sql("""
                WITH rev AS (
                    SELECT r.id, r.pr_numero, r.commit_sha, r.debut, r.statut FROM review r
                    JOIN repository p ON p.id = r.repository_id WHERE p.nom_complet = :repo AND r.publiee
                ), pr AS (
                    SELECT pr_number AS n FROM scan_job WHERE repo_full_name = :repo AND head_sha = :sha
                    UNION SELECT pr_numero FROM rev WHERE commit_sha = :sha
                )
                SELECT pr.n, last.id AS derniere,
                       (SELECT max(id) FROM rev WHERE pr_numero = pr.n AND commit_sha = :sha AND statut <> 'IGNOREE') AS verdict,
                       coalesce(j.status = 'dead' AND (last.id IS NULL OR last.debut < j.received_at), false) AS perdue
                FROM pr
                LEFT JOIN scan_job j ON j.repo_full_name = :repo AND j.pr_number = pr.n AND j.head_sha = :sha
                LEFT JOIN LATERAL (SELECT id, debut FROM rev WHERE pr_numero = pr.n AND commit_sha = :sha
                                   ORDER BY id DESC LIMIT 1) last ON true
                WHERE (last.id IS NOT NULL OR j.status = 'dead')
                  AND NOT EXISTS (SELECT 1 FROM scan_job n WHERE n.repo_full_name = :repo AND n.pr_number = pr.n
                                  AND n.head_sha <> :sha AND n.generation > coalesce(j.generation, 0))
                  AND (j.id IS NOT NULL OR last.id = (SELECT max(id) FROM rev WHERE pr_numero = pr.n))
                ORDER BY pr.n""").param("repo", repoFullName).param("sha", sha)
                .query((rs, i) -> new Standing(rs.getInt("n"), (Long) rs.getObject("derniere"),
                        (Long) rs.getObject("verdict"), rs.getBoolean("perdue"))).list();
    }

    public ReviewFacts reviewFacts(long reviewId) {
        List<CheckDecision.Alert> alerts = new ArrayList<>();
        List<DismissedAlert> dismissed = new ArrayList<>();
        jdbc.sql("SELECT f.gravite_outil, f.fichier, f.ligne, f.ecartee, v.decision, v.gravite, x.id IS NOT NULL AS exclue, "
                        + "x.motif, x.auteur_login "
                        + "FROM finding f JOIN review r ON r.id = f.review_id LEFT JOIN verdict v ON v.finding_id = f.id "
                        + "LEFT JOIN alerte_exception x ON x.repository_id = r.repository_id "
                        + "AND x.contexte_hash = f.contexte_hash AND " + ACTIVE_EXCEPTION + " WHERE r.id = ? ORDER BY f.id")
                .param(reviewId).query((rs, i) -> {
                    if (rs.getBoolean("exclue")) {
                        return dismissed.add(new DismissedAlert(rs.getString("fichier"), (Integer) rs.getObject("ligne"),
                                new HumanException(rs.getString("motif"), rs.getString("auteur_login"))));
                    }
                    String decision = rs.getString("decision");
                    return alerts.add(new CheckDecision.Alert(rs.getString("gravite_outil"),
                            decision == null ? null : Verdict.Decision.valueOf(decision),
                            decision == null ? null : Verdict.Gravite.valueOf(rs.getString("gravite")),
                            rs.getBoolean("ecartee")));
                }).list();
        return jdbc.sql("SELECT id, statut, conclusion, note, scanners_en_echec, blocage, langue FROM review WHERE id = ?")
                .param(reviewId)
                .query((rs, i) -> new ReviewFacts(rs.getLong("id"), rs.getString("statut"), rs.getString("conclusion"),
                        rs.getString("note"), rs.getInt("scanners_en_echec"),
                        RepoConfig.Blocking.valueOf(rs.getString("blocage")), Lang.valueOf(rs.getString("langue")),
                        dismissed, alerts)).single();
    }

    /** Revues restées EN_COURS au-delà du bail (worker arrêté) : en échec, sauf si elles étaient déjà publiées. */
    public int reapStale(java.time.Duration lease) {
        return jdbc.sql("""
                UPDATE review SET statut = CASE WHEN publiee THEN 'TERMINEE' ELSE 'ECHEC' END, fin = now(),
                       erreur = coalesce(erreur, 'revue interrompue')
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
