package io.prsentinel.review;

import io.prsentinel.agent.SafeFiles;
import io.prsentinel.scan.Finding;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/** Empreintes SHA-256 du code signalé : on le reconnaît d'une revue à l'autre sans jamais le stocker. */
final class Fingerprints {

    /** Lignes prises en compte de part et d'autre de l'alerte pour {@link #context}. */
    static final int CONTEXT_LINES = 3;

    private final Path source;
    /** Dernier fichier lu : les alertes d'un même fichier se suivent. */
    private String cachedPath;
    private List<String> cachedLines;

    Fingerprints(Path source) {
        this.source = source;
    }

    /** Lignes du fichier, ou {@code null} s'il est illisible ou trop gros. */
    private List<String> lines(String path) {
        if (!path.equals(cachedPath)) {
            cachedPath = path;
            cachedLines = SafeFiles.resolve(source, path).flatMap(SafeFiles::readRawLines)
                    .map(l -> l.stream().map(String::stripTrailing).toList()).orElse(null);
        }
        return cachedLines;
    }

    /** Ligne signalée seule : stable quand le code bouge autour, elle évite de répéter un commentaire. */
    String excerpt(Finding f) {
        String material = f.tool() + "|" + f.ruleId() + "|" + f.path();
        if (f.line() != null) {
            List<String> lines = lines(f.path());
            material += "|" + (lines == null || f.line() > lines.size() ? f.line() : lines.get(f.line() - 1).strip());
        }
        return sha256(material);
    }

    /**
     * Ligne signalée avec ses voisines : c'est elle que vise une alerte écartée. Copier la même ligne ailleurs, ou
     * modifier le code autour (indentation comprise), donne une autre empreinte et l'alerte revient. Si le bloc existe
     * en plusieurs exemplaires dans le fichier, leur nombre et le rang de celui-ci comptent : en ajouter un fait revenir
     * l'alerte. Pour une dépendance, le message contient la version : en changer la fait revenir aussi.
     *
     * @return {@code null} si le code ne peut pas être lu : on n'écarte pas ce qu'on ne reconnaîtrait pas
     */
    String context(Finding f) {
        String material = "ctx|" + f.tool() + "|" + f.ruleId() + "|" + f.path() + "|";
        if (f.line() == null) {
            return sha256(material + f.message());
        }
        List<String> lines = lines(f.path());
        if (lines == null || f.line() < 1 || f.line() > lines.size()) {
            return null;
        }
        int extra = Math.max(0, f.lastLine() - f.line());
        List<String> block = block(lines, f.line() - 1, extra);
        String first = lines.get(f.line() - 1);
        int rank = 0;
        int copies = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).equals(first) && block(lines, i, extra).equals(block)) {
                copies++;
                rank = i < f.line() ? copies : rank;
            }
        }
        return sha256(material + block.stream().collect(Collectors.joining("\n"))
                + (copies > 1 ? "|" + rank + "/" + copies : ""));
    }

    private static List<String> block(List<String> lines, int index, int extra) {
        return lines.subList(Math.max(0, index - CONTEXT_LINES),
                Math.min(lines.size(), index + extra + 1 + CONTEXT_LINES));
    }

    private static String sha256(String material) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
