-- Journal d'activité : qui a fait quoi, et quand (connexions, réglages, paiements).
-- Visible par l'utilisateur concerné et par les membres des comptes GitHub (installations) qu'il partage.
CREATE TABLE activity (
    id                     bigserial   PRIMARY KEY,
    cree_le                timestamptz NOT NULL DEFAULT now(),
    github_installation_id bigint,                                   -- NULL : action personnelle (connexion…)
    user_id                bigint      REFERENCES app_user (id) ON DELETE SET NULL,
    acteur                 text,                                     -- login GitHub, « Stripe » ou « opérateur »
    action                 text        NOT NULL CHECK (action IN (
                               'CONNEXION', 'DECONNEXION', 'NOTIFICATIONS_MODIFIEES', 'PAIEMENT_DEMARRE',
                               'PORTAIL_OUVERT', 'ABONNEMENT', 'DONNEES_EXPORTEES')),
    -- Faits utiles à l'affichage (statut, nombre de sièges…) : jamais de secret ni d'adresse e-mail.
    detail                 jsonb       NOT NULL DEFAULT '{}'
);
CREATE INDEX activity_installation_idx ON activity (github_installation_id, cree_le DESC);
CREATE INDEX activity_user_idx ON activity (user_id, cree_le DESC);
CREATE INDEX activity_date_idx ON activity (cree_le);
