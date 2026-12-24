package io.prsentinel.webhook;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Registre des checks dus : tout ce qui peut changer la conclusion d'un commit (analyse commencée, alerte écartée ou
 * rétablie, échéance passée, PR fermée) inscrit ce commit ici ; seul {@code CheckSettler} l'en retire, une fois la
 * conclusion acceptée par GitHub. Un worker arrêté, une limite de débit ou un push entre deux essais ne laissent donc
 * jamais un check « en cours » derrière eux.
 */
@Repository
public class CheckLedger {

    /** Temps laissé à un worker pour conclure un check avant qu'un autre ne le reprenne. */
    static final Duration IN_FLIGHT = Duration.ofMinutes(2);

    /** Une demande arrivée pendant qu'un worker conclut ce check change le jeton : elle sera traitée ensuite. */
    private static final String AGAIN = """
             ON CONFLICT (depot, commit_sha) DO UPDATE SET jeton = gen_random_uuid(), run_after = now(), tentatives = 0,
                installation_id = excluded.installation_id""";

    private final JdbcClient jdbc;

    public CheckLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param checkRunId check « en cours » à conclure, ou {@code null} pour en publier un nouveau */
    public record Owed(long installationId, String repo, String sha, Long checkRunId, String langue, UUID token,
            int attempts) {}

    public void owe(ScanJob job) {
        jdbc.sql("INSERT INTO check_a_conclure (depot, commit_sha, installation_id) VALUES (?, ?, ?)" + AGAIN)
                .params(job.repoFullName(), job.headSha(), job.installationId()).update();
    }

    /**
     * Une PR vient d'être fermée ou rouverte : les autres PR du même commit partagent son check.
     *
     * @return {@code false} si aucune autre PR n'a été revue sur ce commit : il n'y a rien à recalculer
     */
    public boolean oweIfShared(long installationId, String repo, String sha, int pr) {
        return jdbc.sql("""
                INSERT INTO check_a_conclure (depot, commit_sha, installation_id)
                SELECT :repo, :sha, :installation
                WHERE EXISTS (SELECT 1 FROM review r JOIN repository p ON p.id = r.repository_id
                              WHERE p.nom_complet = :repo AND r.commit_sha = :sha AND r.publiee AND r.pr_numero <> :pr)
                """ + AGAIN).param("repo", repo).param("sha", sha).param("installation", installationId).param("pr", pr)
                .update() == 1;
    }

    /** Une décision humaine a changé : les PR dont le dernier commit revu contient cette alerte sont concernées. */
    public int oweForAlert(long repositoryId, String contextHash) {
        return jdbc.sql("""
                INSERT INTO check_a_conclure (depot, commit_sha, installation_id)
                SELECT DISTINCT p.nom_complet, last.commit_sha, i.github_installation_id
                FROM (SELECT DISTINCT ON (r.pr_numero) r.repository_id, r.commit_sha FROM review r
                      WHERE r.repository_id = :repo AND r.publiee ORDER BY r.pr_numero, r.id DESC) last
                JOIN repository p ON p.id = last.repository_id JOIN installation i ON i.id = p.installation_id
                WHERE EXISTS (SELECT 1 FROM finding f JOIN review r ON r.id = f.review_id
                              WHERE f.contexte_hash = :hash AND r.repository_id = :repo AND r.commit_sha = last.commit_sha)
                """ + AGAIN).param("repo", repositoryId).param("hash", contextHash).update();
    }

    /** Risques acceptés dont l'échéance vient de passer : sans cela, le check resterait vert jusqu'au prochain push. */
    public void oweForExpired() {
        record Expired(long id, long repositoryId, String hash) {}
        List<Expired> expired = jdbc.sql("""
                SELECT id, repository_id, contexte_hash FROM alerte_exception
                WHERE expire_le <= now() AND NOT expiration_traitee ORDER BY expire_le LIMIT 100""")
                .query((rs, i) -> new Expired(rs.getLong(1), rs.getLong(2), rs.getString(3))).list();
        for (Expired e : expired) {
            oweForAlert(e.repositoryId(), e.hash());
            jdbc.sql("UPDATE alerte_exception SET expiration_traitee = true WHERE id = ? AND expire_le <= now()")
                    .param(e.id()).update();
        }
    }

    /** Check « en cours » déjà ouvert sur ce commit (essai précédent, ou autre PR) : on le reprend. */
    public Optional<Long> openRun(ScanJob job) {
        return jdbc.sql("SELECT check_run_id FROM check_a_conclure WHERE depot = ? AND commit_sha = ? "
                        + "AND check_run_id IS NOT NULL")
                .params(job.repoFullName(), job.headSha()).query(Long.class).optional();
    }

    public void attach(ScanJob job, long checkRunId, String langue) {
        jdbc.sql("UPDATE check_a_conclure SET check_run_id = ?, langue = ? WHERE depot = ? AND commit_sha = ?")
                .params(checkRunId, langue, job.repoFullName(), job.headSha()).update();
    }

    /**
     * Réserve un check à conclure. Il n'est exigible que lorsque plus aucune analyse de ce commit n'est en file ou en
     * cours : conclure avant publierait un verdict déjà périmé.
     *
     * @param repo dépôt et commit voulus, ou {@code null} pour le plus ancien
     */
    public Optional<Owed> claim(String repo, String sha) {
        return jdbc.sql("""
                UPDATE check_a_conclure SET tentatives = tentatives + 1, en_vol_jusqu = now() + make_interval(secs => :lease)
                WHERE (depot, commit_sha) = (
                    SELECT o.depot, o.commit_sha FROM check_a_conclure o
                    WHERE (:repo::text IS NULL OR (o.depot = :repo AND o.commit_sha = :sha)) AND o.run_after <= now()
                      AND (o.en_vol_jusqu IS NULL OR o.en_vol_jusqu < now())
                      AND NOT EXISTS (SELECT 1 FROM scan_job j WHERE j.repo_full_name = o.depot
                                      AND j.head_sha = o.commit_sha AND j.status IN ('queued', 'running'))
                    ORDER BY o.run_after LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *""").param("lease", (double) IN_FLIGHT.toSeconds()).param("repo", repo).param("sha", sha)
                .query((rs, i) -> new Owed(rs.getLong("installation_id"), rs.getString("depot"),
                        rs.getString("commit_sha"), (Long) rs.getObject("check_run_id"), rs.getString("langue"),
                        rs.getObject("jeton", UUID.class), rs.getInt("tentatives"))).optional();
    }

    /** Conclusion publiée. Si une demande est arrivée entre-temps, le commit reste dû, avec un nouveau check. */
    public void settled(Owed o) {
        int done = jdbc.sql("DELETE FROM check_a_conclure WHERE depot = ? AND commit_sha = ? AND jeton = ?")
                .params(o.repo(), o.sha(), o.token()).update();
        if (done == 0) {
            jdbc.sql("UPDATE check_a_conclure SET en_vol_jusqu = NULL, check_run_id = nullif(check_run_id, ?) "
                    + "WHERE depot = ? AND commit_sha = ?").params(o.checkRunId(), o.repo(), o.sha()).update();
        }
    }

    public void retryLater(Owed o, Duration delay) {
        jdbc.sql("UPDATE check_a_conclure SET en_vol_jusqu = NULL, run_after = CASE WHEN jeton = ? "
                        + "THEN now() + make_interval(secs => ?) ELSE run_after END WHERE depot = ? AND commit_sha = ?")
                .params(o.token(), (double) delay.toSeconds(), o.repo(), o.sha()).update();
    }
}
