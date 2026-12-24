package io.prsentinel.activity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.prsentinel.auth.Viewer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Journal d'activité. L'écriture ne lève jamais d'exception : une panne du journal ne doit pas empêcher une
 * connexion ou un paiement (l'échec est tracé dans les journaux techniques).
 *
 * <p>Visibilité : l'opérateur voit tout ; un utilisateur voit ses propres actions, celles des comptes GitHub
 * (installations) auxquels il a accès, et celles des personnes avec qui il partage au moins un de ces comptes.
 */
@Repository
public class ActivityLog {

    public static final String CONNEXION = "CONNEXION";
    public static final String DECONNEXION = "DECONNEXION";
    public static final String NOTIFICATIONS_MODIFIEES = "NOTIFICATIONS_MODIFIEES";
    public static final String PAIEMENT_DEMARRE = "PAIEMENT_DEMARRE";
    public static final String PORTAIL_OUVERT = "PORTAIL_OUVERT";
    public static final String ABONNEMENT = "ABONNEMENT";
    public static final String DONNEES_EXPORTEES = "DONNEES_EXPORTEES";
    public static final String ALERTE_ECARTEE = "ALERTE_ECARTEE";
    public static final String ALERTE_RETABLIE = "ALERTE_RETABLIE";
    public static final String ANALYSE_RELANCEE = "ANALYSE_RELANCEE";
    public static final Set<String> ACTIONS = Set.of(CONNEXION, DECONNEXION, NOTIFICATIONS_MODIFIEES,
            PAIEMENT_DEMARRE, PORTAIL_OUVERT, ABONNEMENT, DONNEES_EXPORTEES, ALERTE_ECARTEE, ALERTE_RETABLIE,
            ANALYSE_RELANCEE);

    private static final Logger log = LoggerFactory.getLogger(ActivityLog.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Condition de visibilité ; paramètres {@code :admin} et {@code :uid}. */
    static final String VISIBLE = """
            (:admin
             OR a.user_id = :uid
             OR a.github_installation_id IN (SELECT github_installation_id FROM user_installation WHERE user_id = :uid)
             OR a.user_id IN (SELECT o.user_id FROM user_installation o
                              JOIN user_installation me ON me.github_installation_id = o.github_installation_id
                              WHERE me.user_id = :uid))""";

    private final JdbcClient jdbc;

    public ActivityLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Entry(long id, OffsetDateTime date, Long installationId, String compte, String acteur,
            String action, Map<String, Object> detail) {}

    /** Action d'une personne connectée (ou de l'opérateur). */
    public void record(Viewer viewer, Long githubInstallationId, String action, Map<String, ?> detail) {
        Long userId = viewer.admin() ? null : viewer.userId();
        write(githubInstallationId, userId, viewer.admin() ? "opérateur" : viewer.login(), action, detail);
    }

    /** Action sans session (callback OAuth, webhook Stripe). */
    public void record(Long githubInstallationId, Long userId, String acteur, String action, Map<String, ?> detail) {
        write(githubInstallationId, userId, acteur, action, detail);
    }

    private void write(Long installation, Long userId, String acteur, String action, Map<String, ?> detail) {
        try {
            jdbc.sql("""
                    INSERT INTO activity (github_installation_id, user_id, acteur, action, detail)
                    VALUES (?, ?, ?, ?, CAST(? AS jsonb))""")
                    .params(installation, userId, acteur, action,
                            JSON.writeValueAsString(detail == null ? Map.of() : detail))
                    .update();
        } catch (JsonProcessingException | RuntimeException e) {
            log.error("journal d'activité : {} non enregistrée ({})", action, e.getClass().getSimpleName());
        }
    }

    public List<Entry> list(Viewer viewer, String action, Long installationId, int limit, int offset) {
        return jdbc.sql("""
                SELECT a.id, a.cree_le, a.github_installation_id,
                       COALESCE(i.compte, (SELECT ui.compte FROM user_installation ui
                                           WHERE ui.github_installation_id = a.github_installation_id LIMIT 1)),
                       a.acteur, a.action, a.detail::text
                FROM activity a
                LEFT JOIN installation i ON i.github_installation_id = a.github_installation_id
                WHERE """ + VISIBLE + """
                  AND (CAST(:action AS text) IS NULL OR a.action = :action)
                  AND (CAST(:inst AS bigint) IS NULL OR a.github_installation_id = :inst)
                ORDER BY a.cree_le DESC, a.id DESC
                LIMIT :limit OFFSET :offset""")
                .param("admin", viewer.admin()).param("uid", viewer.userId())
                .param("action", action).param("inst", installationId)
                .param("limit", limit).param("offset", offset)
                .query((rs, i) -> new Entry(rs.getLong(1), rs.getObject(2, OffsetDateTime.class),
                        (Long) rs.getObject(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        parse(rs.getString(7))))
                .list();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        try {
            return JSON.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
