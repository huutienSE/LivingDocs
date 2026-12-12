-- LIV-159 | S02 API-051: Extend append-only repository_connection_audits for REPOSITORY_REAUTHORIZE.
-- Schema owner: ld_s02_migrator
-- Runtime role: ld_s02_app

ALTER TABLE repository.repository_connection_audits
    DROP CONSTRAINT ck_repo_conn_audits_action,
    DROP CONSTRAINT ck_repo_conn_audits_outcome;

ALTER TABLE repository.repository_connection_audits
    ADD CONSTRAINT ck_repo_conn_audits_action CHECK (
        (action = 'REPOSITORY_CONNECT'
            AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NULL AND config_revision_after IS NULL
            AND status_before IS NULL AND status_after IS NULL AND reason IS NULL)
        OR
        (action = 'TRACKED_BRANCH_CONFIGURE'
            AND COALESCE(jsonb_typeof(before_refs) = 'array', false)
            AND COALESCE(jsonb_typeof(after_refs) = 'array', false)
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL
            AND status_before IS NULL AND status_after IS NULL AND reason IS NULL)
        OR
        (action = 'REPOSITORY_DISCONNECT'
            AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL
            AND status_before IN ('ACTIVE', 'INACTIVE', 'REAUTHORIZATION_REQUIRED')
            AND status_after = 'DISCONNECTED'
            AND (reason IS NULL OR BTRIM(reason) <> ''))
        OR
        (action = 'REPOSITORY_REAUTHORIZE'
            AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL
            AND status_before IN ('ACTIVE', 'INACTIVE', 'REAUTHORIZATION_REQUIRED', 'DISCONNECTED')
            AND status_after = 'ACTIVE'
            AND reason IS NULL)
    ),
    ADD CONSTRAINT ck_repo_conn_audits_outcome CHECK (
        (action = 'REPOSITORY_CONNECT' AND outcome IN ('CREATED', 'REUSED'))
        OR (action = 'TRACKED_BRANCH_CONFIGURE' AND outcome = 'UPDATED')
        OR (action = 'REPOSITORY_DISCONNECT' AND outcome = 'DISCONNECTED')
        OR (action = 'REPOSITORY_REAUTHORIZE' AND outcome = 'REAUTHORIZED')
    );
