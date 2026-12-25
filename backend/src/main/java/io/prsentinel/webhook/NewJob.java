package io.prsentinel.webhook;

/**
 * Tâche de scan à créer à partir d'un événement {@code pull_request}.
 *
 * @param force réanalyser même si ce commit a déjà été revu (la branche cible a changé : le diff n'est plus le même)
 */
public record NewJob(String deliveryId, long installationId, String repoFullName, int prNumber, String headSha,
        String baseSha, boolean force) {

    public NewJob(String deliveryId, long installationId, String repoFullName, int prNumber, String headSha,
            String baseSha) {
        this(deliveryId, installationId, repoFullName, prNumber, headSha, baseSha, false);
    }
}
