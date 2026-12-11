-- LIV-124: retain per-scope revision, add one committed authority clock for C1 policyRevision.
-- The clock row serializes policy writes, including writes to different scopes.
CREATE TABLE repository.policy_authority_clock (
    singleton smallint PRIMARY KEY CHECK (singleton = 1),
    last_revision bigint NOT NULL CHECK (last_revision >= 0)
);

ALTER TABLE repository.trigger_policy_revisions ADD COLUMN authority_revision bigint;

WITH ordered AS (
    SELECT policy_revision_id,
           row_number() OVER (ORDER BY created_at, policy_revision_id)::bigint AS authority_revision
    FROM repository.trigger_policy_revisions
)
UPDATE repository.trigger_policy_revisions p
SET authority_revision = ordered.authority_revision
FROM ordered
WHERE p.policy_revision_id = ordered.policy_revision_id;

INSERT INTO repository.policy_authority_clock (singleton, last_revision)
SELECT 1, COALESCE(MAX(authority_revision), 0)
FROM repository.trigger_policy_revisions;

ALTER TABLE repository.trigger_policy_revisions
    ALTER COLUMN authority_revision SET NOT NULL,
    ADD CONSTRAINT ck_trigger_policy_authority_revision CHECK (authority_revision > 0),
    ADD CONSTRAINT uq_trigger_policy_authority_revision UNIQUE (authority_revision);

CREATE FUNCTION repository.assign_policy_authority_revision()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, repository AS $$
BEGIN
    -- UPDATE holds the clock row lock until commit, so a later committed policy
    -- cannot receive an earlier authority revision.
    UPDATE repository.policy_authority_clock
    SET last_revision = last_revision + 1
    WHERE singleton = 1
    RETURNING last_revision INTO STRICT NEW.authority_revision;
    RETURN NEW;
END;
$$;

CREATE TRIGGER assign_policy_authority_revision
    BEFORE INSERT ON repository.trigger_policy_revisions
    FOR EACH ROW EXECUTE FUNCTION repository.assign_policy_authority_revision();

-- Policy history is append-only. A scope reverting to inheritance gets a new
-- revision row with an explicit inherit marker; it does not delete older rows.
REVOKE UPDATE, DELETE ON repository.trigger_policy_revisions FROM ld_s02_app;

-- Safe MVP default: verification remains mandatory; automation needs an
-- explicit policy change by its authorized owner before it runs.
INSERT INTO repository.trigger_policy_revisions
    (tenant_id, scope_type, scope_ref, revision, rules)
SELECT NULL, 'PLATFORM', NULL, 1,
       '{"prVerification":"MANDATORY","prAutomation":false,"commitAutomation":false,"mergeAutomation":false}'::jsonb
WHERE NOT EXISTS (
    SELECT 1 FROM repository.trigger_policy_revisions WHERE scope_type = 'PLATFORM'
);
