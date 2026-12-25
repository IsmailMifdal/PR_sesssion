package io.prsentinel.github;

import java.util.Set;

/** Erreur de l'API GitHub. Jamais de jeton dans le message. */
public class GitHubException extends RuntimeException {

    /** Erreurs qu'un nouvel essai ne corrigera pas (app désinstallée, dépôt supprimé, droits manquants). */
    public static final Set<Integer> PERMANENT_STATUSES = Set.of(403, 404, 410, 422);

    private final Integer status;
    private final boolean rateLimited;

    public GitHubException(String message, Integer status) {
        this(message, status, false);
    }

    /** @param rateLimited GitHub répond 403 (et non 429) quand une limite de débit est atteinte : c'est passager */
    public GitHubException(String message, Integer status, boolean rateLimited) {
        super(message);
        this.status = status;
        this.rateLimited = rateLimited;
    }

    public Integer status() {
        return status;
    }

    public boolean isRateLimited() {
        return rateLimited;
    }

    public boolean isPermanent() {
        return !rateLimited && status != null && PERMANENT_STATUSES.contains(status);
    }

    public boolean isUnauthorized() {
        return status != null && status == 401;
    }
}
