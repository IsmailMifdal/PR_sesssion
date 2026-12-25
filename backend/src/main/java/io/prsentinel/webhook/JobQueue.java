package io.prsentinel.webhook;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * File de tâches PostgreSQL : réservation {@code FOR UPDATE SKIP LOCKED}, bail avec jeton
 * (un worker dont le bail a été repris ne peut plus écrire), backoff exponentiel, dead-letter.
 */
@Repository
public class JobQueue {

    public static final int MAX_ERROR_CHARS = 2000;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JobQueue(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public record EnqueueResult(Long jobId, int superseded) {
        public boolean duplicate() {
            return jobId == null;
        }
    }

    /**
     * Met une tâche en file de façon idempotente : même livraison, ou même sha déjà en file ou en cours,
     * donne un doublon ; un sha déjà traité, remplacé ou mort est remis en file ; les tâches en attente
     * plus anciennes de la même PR passent à {@code superseded}.
     *
     * <p>Une tâche {@code force} recommence l'analyse d'un commit déjà revu. Si elle arrive pendant l'analyse de ce
     * même commit, elle n'est pas perdue : la tâche repart dès que l'analyse en cours se termine.
     */
    public EnqueueResult enqueue(NewJob job, int maxAttempts) {
        try {
            return tx.execute(status -> {
                boolean seen = jdbc.sql("SELECT EXISTS (SELECT 1 FROM scan_job WHERE delivery_id = ?)")
                        .param(job.deliveryId()).query(Boolean.class).single();
                if (seen) {
                    return new EnqueueResult(null, 0);
                }
                Optional<long[]> row = jdbc.sql("""
                        INSERT INTO scan_job (delivery_id, installation_id, repo_full_name, pr_number,
                                              head_sha, base_sha, max_attempts, forcee)
                        VALUES (:delivery, :installation, :repo, :pr, :head, :base, :max, :force)
                        ON CONFLICT (repo_full_name, pr_number, head_sha) DO UPDATE
                        SET status = 'queued', attempts = 0, run_after = now(), last_error = NULL,
                            lock_token = NULL, locked_until = NULL,
                            delivery_id = EXCLUDED.delivery_id, installation_id = EXCLUDED.installation_id,
                            base_sha = EXCLUDED.base_sha, max_attempts = EXCLUDED.max_attempts,
                            generation = nextval('scan_job_generation_seq'), received_at = now(), updated_at = now(),
                            forcee = EXCLUDED.forcee, relance = false
                        WHERE scan_job.status IN ('done', 'dead', 'superseded')
                           OR (EXCLUDED.forcee AND scan_job.status = 'queued')
                        RETURNING id, generation""")
                        .param("delivery", job.deliveryId())
                        .param("installation", job.installationId())
                        .param("repo", job.repoFullName())
                        .param("pr", job.prNumber())
                        .param("head", job.headSha())
                        .param("base", job.baseSha())
                        .param("max", maxAttempts)
                        .param("force", job.force())
                        .query((rs, i) -> new long[] {rs.getLong("id"), rs.getLong("generation")})
                        .optional();
                if (row.isEmpty()) {
                    return new EnqueueResult(job.force() ? rerunAfterCurrent(job) : null, 0);
                }
                int superseded = jdbc.sql("""
                        UPDATE scan_job SET status = 'superseded', updated_at = now()
                        WHERE repo_full_name = ? AND pr_number = ? AND status = 'queued' AND generation < ?""")
                        .params(job.repoFullName(), job.prNumber(), row.get()[1]).update();
                return new EnqueueResult(row.get()[0], superseded);
            });
        } catch (DuplicateKeyException e) {
            return new EnqueueResult(null, 0); // même livraison reçue deux fois en parallèle
        }
    }

    /** Commit en cours d'analyse : on note la demande (avec la nouvelle base), prise en compte à la fin. */
    private Long rerunAfterCurrent(NewJob job) {
        return jdbc.sql("""
                UPDATE scan_job SET relance = true, base_sha = ?, updated_at = now()
                WHERE repo_full_name = ? AND pr_number = ? AND head_sha = ? AND status = 'running'
                RETURNING id""")
                .params(job.baseSha(), job.repoFullName(), job.prNumber(), job.headSha())
                .query(Long.class).optional().orElse(null);
    }

    /**
     * Relance l'analyse d'un commit déjà connu (bouton « Re-run » de GitHub, ou console). Pour un commit partagé
     * par plusieurs PR, toutes sont relancées. L'ordre d'arrivée ({@code generation}) ne change pas : relancer un
     * vieux commit ne fait pas annuler l'analyse d'un push plus récent.
     *
     * @param prNumber PR concernée, ou {@code null} pour toutes celles de ce commit
     * @return nombre de tâches relancées
     */
    public int rerun(String repoFullName, String headSha, Integer prNumber) {
        return jdbc.sql("""
                UPDATE scan_job
                SET relance = (status = 'running'),
                    forcee = CASE WHEN status = 'running' THEN forcee ELSE true END,
                    attempts = CASE WHEN status = 'running' THEN attempts ELSE 0 END,
                    run_after = CASE WHEN status = 'running' THEN run_after ELSE now() END,
                    received_at = CASE WHEN status = 'running' THEN received_at ELSE now() END,
                    status = CASE WHEN status = 'running' THEN 'running' ELSE 'queued' END,
                    updated_at = now()
                WHERE repo_full_name = :repo AND head_sha = :sha AND (:pr::int IS NULL OR pr_number = :pr)""")
                .param("repo", repoFullName).param("sha", headSha).param("pr", prNumber).update();
    }

    /**
     * Passe en {@code dead} les tâches au bail expiré qui ont épuisé leurs tentatives, et les renvoie. Si une nouvelle
     * analyse a été demandée entre-temps, la tâche repart à zéro au lieu d'être abandonnée.
     */
    public List<ScanJob> reapExpired() {
        jdbc.sql("""
                UPDATE scan_job
                SET status = 'queued', attempts = 0, received_at = now(), run_after = now(), forcee = true,
                    relance = false, lock_token = NULL, locked_until = NULL, updated_at = now()
                WHERE status = 'running' AND locked_until < now() AND attempts >= max_attempts AND relance""").update();
        return jdbc.sql("""
                UPDATE scan_job
                SET status = 'dead', lock_token = NULL, locked_until = NULL, updated_at = now(),
                    last_error = coalesce(last_error, 'bail expiré après la dernière tentative')
                WHERE status = 'running' AND locked_until < now() AND attempts >= max_attempts AND NOT relance
                RETURNING *""").query(JobQueue::job).list();
    }

    private static ScanJob job(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ScanJob(rs.getLong("id"), rs.getLong("installation_id"), rs.getString("repo_full_name"),
                rs.getInt("pr_number"), rs.getString("head_sha"), rs.getString("base_sha"), rs.getInt("attempts"),
                rs.getInt("max_attempts"), rs.getObject("lock_token", UUID.class), rs.getLong("generation"),
                rs.getObject("received_at", java.time.OffsetDateTime.class),
                rs.getBoolean("forcee"));
    }

    public Optional<ScanJob> claim(Duration lease) {
        return jdbc.sql("""
                WITH next AS (
                    SELECT id FROM scan_job
                    WHERE (status = 'queued' AND run_after <= now())
                       OR (status = 'running' AND locked_until < now() AND attempts < max_attempts)
                    ORDER BY run_after, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE scan_job j
                SET status = 'running', attempts = j.attempts + 1, lock_token = ?,
                    locked_until = now() + make_interval(secs => ?), updated_at = now()
                FROM next WHERE j.id = next.id
                RETURNING j.*""")
                .params(UUID.randomUUID(), (double) lease.toSeconds())
                .query(JobQueue::job)
                .optional();
    }

    /**
     * Reprend les analyses redemandées qu'un worker d'une version antérieure a closes sans les faire (il ne connaît pas
     * {@code forcee}) : pendant un déploiement, l'API peut être à jour avant lui. Le worker actuel remet toujours
     * {@code forcee} à faux en terminant une tâche.
     */
    public int recoverIgnoredRequests() {
        return jdbc.sql("""
                UPDATE scan_job SET status = 'queued', attempts = 0, run_after = now(), updated_at = now()
                WHERE status = 'done' AND forcee""").update();
    }

    /**
     * Termine la tâche, ou la remet aussitôt en file si une nouvelle analyse a été demandée entre-temps.
     * {@code false} si le bail a été repris par un autre worker.
     */
    public boolean complete(ScanJob job) {
        return jdbc.sql("""
                UPDATE scan_job
                SET status = CASE WHEN relance THEN 'queued' ELSE 'done' END,
                    attempts = CASE WHEN relance THEN 0 ELSE attempts END,
                    received_at = CASE WHEN relance THEN now() ELSE received_at END,
                    run_after = CASE WHEN relance THEN now() ELSE run_after END,
                    forcee = relance, relance = false,
                    lock_token = NULL, locked_until = NULL, last_error = NULL, updated_at = now()
                WHERE id = ? AND status = 'running' AND lock_token = ?""")
                .params(job.id(), job.lockToken()).update() == 1;
    }

    public static Duration backoff(int attempts, Duration base, Duration max) {
        long factor = 1L << Math.min(30, Math.max(0, attempts - 1));
        Duration delay = base.multipliedBy(factor);
        return delay.compareTo(max) > 0 ? max : delay;
    }

    /** Replanifie avec backoff, ou passe en {@code dead} ; vide si le bail a été perdu. */
    public Optional<String> fail(ScanJob job, String error, Duration base, Duration max, boolean permanent) {
        String trimmed = error.length() > MAX_ERROR_CHARS ? error.substring(0, MAX_ERROR_CHARS) : error;
        return jdbc.sql("""
                UPDATE scan_job
                SET status = CASE WHEN (? OR attempts >= max_attempts) AND NOT relance THEN 'dead' ELSE 'queued' END,
                    attempts = CASE WHEN relance THEN 0 ELSE attempts END, forcee = forcee OR relance, relance = false,
                    run_after = now() + make_interval(secs => ?),
                    lock_token = NULL, locked_until = NULL, last_error = ?, updated_at = now()
                WHERE id = ? AND status = 'running' AND lock_token = ?
                RETURNING status""")
                .params(permanent, (double) backoff(job.attempts(), base, max).toSeconds(), trimmed, job.id(),
                        job.lockToken())
                .query(String.class).optional();
    }

    /** Prolonge le bail ; {@code false} si la tâche a été reprise par un autre worker (ne plus rien publier). */
    public boolean extendLease(ScanJob job, Duration lease) {
        return jdbc.sql("""
                UPDATE scan_job SET locked_until = now() + make_interval(secs => ?), updated_at = now()
                WHERE id = ? AND status = 'running' AND lock_token = ? AND locked_until > now()""")
                .params((double) lease.toSeconds(), job.id(), job.lockToken()).update() == 1;
    }

    /** Une nouvelle analyse de ce commit a été demandée pendant celle-ci : son résultat est déjà périmé. */
    public boolean rerunRequested(ScanJob job) {
        return jdbc.sql("SELECT relance FROM scan_job WHERE id = ?").param(job.id()).query(Boolean.class).optional()
                .orElse(false);
    }

    /** Vrai si une tâche plus récente et encore utile existe pour la même PR. */
    public boolean hasNewerJob(ScanJob job) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM scan_job
                    WHERE repo_full_name = ? AND pr_number = ? AND generation > ?
                      AND status IN ('queued', 'running', 'done'))""")
                .params(job.repoFullName(), job.prNumber(), job.generation()).query(Boolean.class).single();
    }
}
