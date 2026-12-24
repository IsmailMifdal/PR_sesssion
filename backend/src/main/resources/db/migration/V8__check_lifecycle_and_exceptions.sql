-- Cycle de vie du check run, relance d'une analyse, et alertes écartées par une décision humaine.

-- forcee       : analyse redemandée (bouton Re-run, console, changement de branche cible) : le commit est réanalysé
--                même si une revue a déjà été publiée.
-- relance      : redemandée PENDANT l'analyse ; la tâche repart dès la fin de l'analyse en cours.
ALTER TABLE scan_job
    ADD COLUMN forcee  boolean NOT NULL DEFAULT false,
    ADD COLUMN relance boolean NOT NULL DEFAULT false;
CREATE INDEX scan_job_repo_sha_idx ON scan_job (repo_full_name, head_sha);

-- De quoi recalculer la conclusion du check sans refaire l'analyse.
-- note        : revue sans agent (TERMINEE) : raison des alertes brutes ; ECHEC et IGNOREE : texte du check.
-- check_publie: conclusion du check telle que GitHub l'a acceptée. Elle peut différer de « bloquante », qui ne parle que
--               de cette PR : un check appartient à un commit, que plusieurs PR peuvent partager.
ALTER TABLE review
    ADD COLUMN note              text,
    ADD COLUMN check_publie      text CHECK (check_publie IN ('success', 'failure', 'neutral', 'cancelled')),
    ADD COLUMN scanners_en_echec integer NOT NULL DEFAULT 0,
    ADD COLUMN conclusion        text,
    ADD COLUMN langue            text NOT NULL DEFAULT 'FR' CHECK (langue IN ('FR', 'EN')),
    ADD COLUMN blocage           text NOT NULL DEFAULT 'CRITIQUE' CHECK (blocage IN ('CRITIQUE', 'HAUTE', 'JAMAIS'));

-- Revues antérieures : la conclusion publiée se déduit de ce qu'on savait déjà.
UPDATE review SET check_publie = CASE WHEN statut = 'IGNOREE' THEN 'neutral' WHEN bloquante THEN 'failure' ELSE 'success' END
WHERE publiee;

-- contexte_hash : ligne signalée ET lignes voisines. Une exception ne vaut que pour ce code précis : s'il change,
--                 l'alerte revient (extrait_hash, plus stable, sert à ne pas répéter un commentaire).
--                 NULL : code illisible, l'alerte ne peut pas être écartée.
-- commentee     : déjà commentée sur la PR, par cette revue ou une précédente.
-- ecartee       : écartée au moment de l'analyse, donc jamais triée.
ALTER TABLE finding
    ADD COLUMN ligne_fin     integer,
    ADD COLUMN contexte_hash text,
    ADD COLUMN commentee     boolean NOT NULL DEFAULT false,
    ADD COLUMN ecartee       boolean NOT NULL DEFAULT false;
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
    expiration_traitee boolean NOT NULL DEFAULT false, -- les checks concernés ont été remis à jour après l'échéance
    UNIQUE (repository_id, contexte_hash)
);

CREATE INDEX alerte_exception_echeance_idx ON alerte_exception (expire_le) WHERE NOT expiration_traitee;

-- Checks dus : un commit y figure dès que son analyse commence, ou qu'une décision change, et n'en sort que lorsque
-- GitHub a accepté la conclusion. Un seul programme (CheckSettler, dans le worker) conclut les checks.
-- check_run_id : check « en cours » ouvert sur ce commit ; en_vol_jusqu : un worker est en train de le conclure.
CREATE TABLE check_a_conclure (
    depot           text        NOT NULL,
    commit_sha      text        NOT NULL,
    installation_id bigint      NOT NULL,
    check_run_id    bigint,
    langue          text        NOT NULL DEFAULT 'FR' CHECK (langue IN ('FR', 'EN')),
    jeton           uuid        NOT NULL DEFAULT gen_random_uuid(),
    run_after       timestamptz NOT NULL DEFAULT now(),
    tentatives      integer     NOT NULL DEFAULT 0,
    en_vol_jusqu    timestamptz,
    PRIMARY KEY (depot, commit_sha)
);

ALTER TABLE activity DROP CONSTRAINT activity_action_check;
ALTER TABLE activity ADD CONSTRAINT activity_action_check CHECK (action IN (
    'CONNEXION', 'DECONNEXION', 'NOTIFICATIONS_MODIFIEES', 'PAIEMENT_DEMARRE', 'PORTAIL_OUVERT', 'ABONNEMENT',
    'DONNEES_EXPORTEES', 'ALERTE_ECARTEE', 'ALERTE_RETABLIE', 'ANALYSE_RELANCEE'));
