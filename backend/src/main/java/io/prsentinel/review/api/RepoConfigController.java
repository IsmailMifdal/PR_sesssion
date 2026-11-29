package io.prsentinel.review.api;

import io.prsentinel.auth.Viewer;
import io.prsentinel.review.RepoConfig;
import io.prsentinel.scan.Finding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Page « Réglages du dépôt » : aperçu d'un {@code .prsentinel.yml} avant de le commiter. Le YAML est lu par le
 * même analyseur que pendant une revue ({@link RepoConfig#parse}), puis appliqué aux alertes déjà relevées sur ce
 * dépôt : on voit ce qui aurait été exclu. Rien n'est écrit, ni ici ni sur GitHub.
 */
@RestController
public class RepoConfigController {

    static final int MAX_FILES = 100;

    private final JdbcClient jdbc;

    public RepoConfigController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Repo(String depot, int alertes) {}

    @GetMapping("/api/repo-config")
    public List<Repo> repositories(@RequestAttribute(Viewer.ATTR) Viewer viewer) {
        return jdbc.sql("""
                SELECT p.nom_complet, count(f.id)
                FROM repository p
                LEFT JOIN review r ON r.repository_id = p.id
                LEFT JOIN finding f ON f.review_id = r.id
                WHERE """ + DashboardController.VISIBLE + """
                GROUP BY p.nom_complet ORDER BY p.nom_complet""")
                .param("admin", viewer.admin()).param("uid", viewer.userId())
                .query((rs, i) -> new Repo(rs.getString(1), rs.getInt(2))).list();
    }

    public record PreviewRequest(String depot, String yaml) {}

    public record ExcludedFile(String fichier, int alertes) {}

    public record Preview(boolean valide, String erreur, List<String> motifs, int alertes, int exclues,
            int secretsConserves, List<ExcludedFile> fichiers) {}

    private record Group(String fichier, String outil, int alertes) {}

    @PostMapping("/api/repo-config/preview")
    public ResponseEntity<Preview> preview(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @RequestBody PreviewRequest req) {
        if (req == null || req.depot() == null || !visible(viewer, req.depot())) {
            return ResponseEntity.notFound().build(); // même réponse qu'un dépôt inexistant
        }
        RepoConfig config;
        try {
            config = RepoConfig.parse(req.yaml());
        } catch (RepoConfig.InvalidConfigException e) {
            return ResponseEntity.ok(new Preview(false, e.getMessage(), List.of(), 0, 0, 0, List.of()));
        }
        // Un passage par (fichier, outil) : le nombre d'alertes suffit, sans relire chaque ligne.
        List<Group> groups = jdbc.sql("""
                SELECT f.fichier, f.outil, count(*)
                FROM finding f JOIN review r ON r.id = f.review_id JOIN repository p ON p.id = r.repository_id
                WHERE p.nom_complet = ?
                GROUP BY f.fichier, f.outil""")
                .param(req.depot()).query((rs, i) -> new Group(rs.getString(1), rs.getString(2), rs.getInt(3))).list();

        int total = 0;
        int excluded = 0;
        int secretsKept = 0;
        Map<String, Integer> perFile = new LinkedHashMap<>();
        for (Group g : groups) {
            total += g.alertes();
            if (config.ignores(new Finding(g.outil(), "", "", g.fichier(), null, ""))) {
                excluded += g.alertes();
                perFile.merge(g.fichier(), g.alertes(), Integer::sum);
            } else if ("gitleaks".equals(g.outil())
                    && config.ignores(new Finding("semgrep", "", "", g.fichier(), null, ""))) {
                secretsKept += g.alertes(); // dans un chemin exclu, mais un secret n'est jamais ignoré
            }
        }
        List<ExcludedFile> files = new ArrayList<>(perFile.entrySet().stream()
                .map(e -> new ExcludedFile(e.getKey(), e.getValue())).toList());
        files.sort(Comparator.comparingInt(ExcludedFile::alertes).reversed().thenComparing(ExcludedFile::fichier));
        return ResponseEntity.ok(new Preview(true, null, config.ignore(), total, excluded, secretsKept,
                files.size() > MAX_FILES ? files.subList(0, MAX_FILES) : files));
    }

    private boolean visible(Viewer viewer, String depot) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM repository p WHERE p.nom_complet = :depot AND "
                        + DashboardController.VISIBLE + ")")
                .param("depot", depot).param("admin", viewer.admin()).param("uid", viewer.userId())
                .query(Boolean.class).single();
    }
}
