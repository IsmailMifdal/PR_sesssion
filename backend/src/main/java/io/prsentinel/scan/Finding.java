package io.prsentinel.scan;

/**
 * Alerte normalisée d'un scanner. {@code line} vaut {@code null} quand l'outil ne donne pas de ligne ;
 * {@code endLine} est la dernière ligne (incluse) du code signalé, ou {@code null} si elle n'est pas connue.
 */
public record Finding(String tool, String ruleId, String severity, String path, Integer line, String message,
        Integer endLine) {

    /**
     * Au-delà, l'outil désigne un bloc entier (classe, ressource Kubernetes…) plutôt qu'une expression : seule sa
     * première ligne compte, sinon toucher une ligne d'un long bloc ferait remonter du code existant.
     */
    public static final int MAX_SPAN = 20;

    public Finding(String tool, String ruleId, String severity, String path, Integer line, String message) {
        this(tool, ruleId, severity, path, line, message, null);
    }

    /** Dernière ligne à prendre en compte ; {@code null} si l'alerte n'a pas de ligne. */
    public Integer lastLine() {
        return line == null || endLine == null || endLine < line || endLine - line >= MAX_SPAN ? line : endLine;
    }
}
