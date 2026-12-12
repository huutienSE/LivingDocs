-- No historical origin, actor or hash is inferred. Legacy records stay explicitly unverified.
ALTER TABLE document.document_versions ADD COLUMN origin VARCHAR(32) NOT NULL DEFAULT 'UNVERIFIED'
    CHECK (origin IN ('UNVERIFIED','HUMAN_AUTHORED','AI_GENERATED','EXTERNAL_GIT_IMPORT','SYSTEM_GENERATED'));
ALTER TABLE document.content_revisions
    ALTER COLUMN editor_identity_id DROP NOT NULL,
    ADD COLUMN origin VARCHAR(32) NOT NULL DEFAULT 'UNVERIFIED',
    ADD COLUMN actor_kind VARCHAR(32) NOT NULL DEFAULT 'UNVERIFIED',
    ADD COLUMN actor_ref TEXT,
    ADD COLUMN initiated_by_identity_id UUID,
    ADD COLUMN predecessor_id UUID,
    ADD COLUMN hash_algorithm VARCHAR(40),
    ADD COLUMN content_hash VARCHAR(64),
    ADD COLUMN provenance_verified BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN identity_verified BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN human_contributors JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN provenance_evidence JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD CONSTRAINT ck_content_origin CHECK (origin IN ('UNVERIFIED','HUMAN_AUTHORED','AI_GENERATED','EXTERNAL_GIT_IMPORT','SYSTEM_GENERATED')),
    ADD CONSTRAINT ck_content_actor_kind CHECK (actor_kind IN ('UNVERIFIED','IDENTITY','AI_EXECUTION','EXTERNAL_PRINCIPAL','SYSTEM_OPERATION')),
    ADD CONSTRAINT ck_content_provenance_json CHECK (jsonb_typeof(human_contributors)='array' AND jsonb_typeof(provenance_evidence)='object'),
    ADD CONSTRAINT ck_content_verified CHECK (NOT provenance_verified OR (
        origin <> 'UNVERIFIED' AND actor_kind <> 'UNVERIFIED' AND actor_ref IS NOT NULL AND btrim(actor_ref)<>''
        AND content_text IS NOT NULL AND content_format IS NOT NULL AND hash_algorithm IS NOT NULL
        AND hash_algorithm='LD-CONTENT-v1/SHA-256' AND content_hash IS NOT NULL AND content_hash ~ '^[0-9a-f]{64}$'
        AND ((revision_no=1 AND predecessor_id IS NULL) OR (revision_no>1 AND predecessor_id IS NOT NULL)))),
    ADD CONSTRAINT uq_content_revision_lineage UNIQUE (tenant_id,document_version_id,content_revision_id),
    ADD CONSTRAINT fk_content_predecessor FOREIGN KEY (tenant_id,document_version_id,predecessor_id)
        REFERENCES document.content_revisions (tenant_id,document_version_id,content_revision_id);

ALTER TABLE document.approval_decisions
    ADD COLUMN approved_content_revision_id UUID,
    ADD COLUMN approved_content_hash_algorithm VARCHAR(40),
    ADD COLUMN approved_content_hash VARCHAR(64),
    ADD CONSTRAINT fk_approval_content_revision FOREIGN KEY (tenant_id,document_version_id,approved_content_revision_id)
        REFERENCES document.content_revisions (tenant_id,document_version_id,content_revision_id),
    ADD CONSTRAINT ck_approval_content_snapshot CHECK (
        (approved_content_revision_id IS NULL AND approved_content_hash_algorithm IS NULL AND approved_content_hash IS NULL)
        OR (decision='FINAL_APPROVE' AND approved_content_revision_id IS NOT NULL
            AND approved_content_hash_algorithm IS NOT NULL AND approved_content_hash_algorithm='LD-CONTENT-v1/SHA-256'
            AND approved_content_hash IS NOT NULL AND approved_content_hash ~ '^[0-9a-f]{64}$'));

CREATE FUNCTION document.guard_content_revision() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE version_state TEXT; stage TEXT;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'Content revision history is append-only';
    END IF;
    SELECT state, review_stage INTO version_state, stage FROM document.document_versions
      WHERE tenant_id=NEW.tenant_id AND document_version_id=NEW.document_version_id FOR UPDATE;
    IF version_state IS DISTINCT FROM 'DRAFT' AND NOT (version_state='IN_REVIEW' AND stage='STAFF_REVIEW') THEN
        RAISE EXCEPTION 'Content cannot change on an approved or historical version';
    END IF;
    IF NEW.provenance_verified AND NEW.revision_no>1 AND NOT EXISTS (
        SELECT 1 FROM document.content_revisions p WHERE p.tenant_id=NEW.tenant_id
          AND p.document_version_id=NEW.document_version_id AND p.content_revision_id=NEW.predecessor_id
          AND p.revision_no=NEW.revision_no-1) THEN
        RAISE EXCEPTION 'Content predecessor does not match the preceding revision';
    END IF;
    RETURN NEW;
END $$;
-- Runtime is restricted; DBA fixture/repair access remains explicit and separately privileged.
CREATE TRIGGER content_revision_runtime_guard BEFORE INSERT OR UPDATE OR DELETE ON document.content_revisions
    FOR EACH ROW WHEN (current_user = 'ld_s04_app') EXECUTE FUNCTION document.guard_content_revision();

CREATE OR REPLACE VIEW document.review_history WITH (security_invoker = true) AS
SELECT 'AUDIT:' || a.document_audit_id::text AS event_key,
       a.tenant_id, a.document_version_id AS version_id, 'AUDIT'::text AS origin,
       a.actor_ref::text, a.action::text, a.occurred_at,
       a.previous_state, a.new_state,
       r.review_decision_id AS decision_id, r.decision, r.reason AS feedback,
       s.note, r.round_no AS review_round,
       r.expected_revision, r.resulting_revision, r.resulting_stage,
       NULL::integer AS content_revision_no, a.metadata
FROM document.document_audits a
LEFT JOIN document.review_decisions r
    ON r.tenant_id = a.tenant_id AND r.document_version_id = a.document_version_id
    AND a.metadata ->> 'decisionId' = r.review_decision_id::text
LEFT JOIN document.submit_requests s
    ON s.tenant_id = a.tenant_id AND s.document_version_id = a.document_version_id
    AND a.metadata ->> 'submissionId' = s.submission_id::text
UNION ALL
-- Legacy decisions without a corresponding audit remain visible, once only.
SELECT 'REVIEW_DECISION:' || r.review_decision_id::text,
       r.tenant_id, r.document_version_id, 'REVIEW_DECISION'::text,
       r.reviewer_identity_id::text, 'STAFF_REVIEW_' || r.decision, r.decided_at,
       NULL::varchar(32), r.resulting_state,
       r.review_decision_id, r.decision, r.reason,
       NULL::text, r.round_no, r.expected_revision, r.resulting_revision, r.resulting_stage,
       NULL::integer, '{}'::jsonb
FROM document.review_decisions r
WHERE NOT EXISTS (
    SELECT 1 FROM document.document_audits a
    WHERE a.tenant_id = r.tenant_id AND a.document_version_id = r.document_version_id
      AND a.metadata ->> 'decisionId' = r.review_decision_id::text
)
UNION ALL
-- Content revisions are distinct persisted records, not fabricated audit actions.
-- No association with an edit audit is guessed when no durable link exists.
SELECT 'CONTENT_REVISION:' || c.content_revision_id::text,
       c.tenant_id, c.document_version_id, 'CONTENT_REVISION'::text,
       coalesce(c.actor_ref,c.editor_identity_id::text,'UNVERIFIED'), 'CONTENT_REVISION_CREATED'::text, c.created_at,
       NULL::varchar(32), NULL::varchar(32), NULL::uuid, NULL::varchar(32), NULL::text,
       NULL::text, NULL::integer, NULL::bigint, NULL::bigint, NULL::varchar(32),
       c.revision_no, '{}'::jsonb
FROM document.content_revisions c;
GRANT SELECT ON document.review_history TO ld_s04_app;
