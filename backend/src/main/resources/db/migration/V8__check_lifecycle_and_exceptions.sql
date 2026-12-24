-- Cycle de vie du check run, relance d'une analyse, et alertes écartées par une décision humaine.

-- check_run_id : check « en cours » créé au début de la revue, réutilisé par les nouveaux essais et toujours conclu.
-- forcee       : analyse redemandée (bouton Re-run, console, changement de branche cible) : le commit est réanalysé
--                même si une revue a déjà été publiée.
-- relance      : redemandée PENDANT l'analyse ; la tâche repart dès la fin de l'analyse en cours.
ALTER TABLE scan_job
    ADD COLUMN check_run_id bigint,
    ADD COLUMN forcee  boolean NOT NULL DEFAULT false,
    ADD COLUMN relance boolean NOT NULL DEFAULT false;
CREATE INDEX scan_job_repo_sha_idx ON scan_job (repo_full_name, head_sha);

-- De quoi recalculer la conclusion du check sans refaire l'analyse.
ALTER TABLE review
    ADD COLUMN scanners_en_echec integer NOT NULL DEFAULT 0,
    ADD COLUMN conclusion        text,
    ADD COLUMN langue            text NOT NULL DEFAULT 'FR' CHECK (langue IN ('FR', 'EN')),
    ADD COLUMN blocage           text NOT NULL DEFAULT 'CRITIQUE' CHECK (blocage IN ('CRITIQUE', 'HAUTE', 'JAMAIS'));

-- contexte_hash : ligne signalée ET lignes voisines. Une exception ne vaut que pour ce code précis : s'il change,
--                 l'alerte revient (extrait_hash, plus stable, sert à ne pas répéter un commentaire).
-- commentee     : déjà commentée sur la PR, par cette revue ou une précédente.
ALTER TABLE finding
    ADD COLUMN ligne_fin     integer,
    ADD COLUMN contexte_hash text,
    ADD COLUMN commentee     boolean NOT NULL DEFAULT false;
CREATE INDEX finding_contexte_idx ON finding (contexte_hash);

-- Droit d'écriture sur le dépôt GitHub, relevé à la connexion : requis pour écarter une alerte ou relancer.
ALTER TABLE user_repo ADD COLUMN ecriture boolean NOT NULL DEFAULT false;

CREATE TABLE alerte_exception (
    id            bigserial   PRIMARY KEY,
    repository_id bigint      NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
    contexte_hash text        NOT NULL,
    outil         text        NOT NULL,
    regle         text        NOT NULL,
    fichier       text        NOT NULL,
    ligne         integer,
    motif         text        NOT NULL CHECK (motif IN ('FAUX_POSITIF', 'RISQUE_ACCEPTE', 'CODE_DE_TEST')),
    commentaire   text        NOT NULL,
    auteur_cle    text        NOT NULL,
    auteur_login  text,
    cree_le       timestamptz NOT NULL DEFAULT now(),
    expire_le     timestamptz,                       -- un risque accepté se réexamine ; NULL : sans échéance
    UNIQUE (repository_id, contexte_hash)
);

-- Checks à recalculer par le worker (l'API n'a volontairement pas la clé de la GitHub App).
CREATE TABLE check_refresh (
    review_id  bigint      PRIMARY KEY REFERENCES review (id) ON DELETE CASCADE,
    jeton      uuid        NOT NULL DEFAULT gen_random_uuid(),
    run_after  timestamptz NOT NULL DEFAULT now(),
    tentatives integer     NOT NULL DEFAULT 0
);

ALTER TABLE activity DROP CONSTRAINT activity_action_check;
ALTER TABLE activity ADD CONSTRAINT activity_action_check CHECK (action IN (
    'CONNEXION', 'DECONNEXION', 'NOTIFICATIONS_MODIFIEES', 'PAIEMENT_DEMARRE', 'PORTAIL_OUVERT', 'ABONNEMENT',
    'DONNEES_EXPORTEES', 'ALERTE_ECARTEE', 'ALERTE_RETABLIE', 'ANALYSE_RELANCEE'));
