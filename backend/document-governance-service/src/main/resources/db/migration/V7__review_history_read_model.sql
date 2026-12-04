-- LIV-146: read existing records as the application role; do not copy or rewrite history.
CREATE INDEX ix_audit_version_history ON document.document_audits
    (tenant_id, document_version_id, occurred_at, document_audit_id);
CREATE INDEX ix_decision_version_history ON document.review_decisions
    (tenant_id, document_version_id, decided_at, review_decision_id);
CREATE INDEX ix_content_version_history ON document.content_revisions
    (tenant_id, document_version_id, created_at, content_revision_id);

CREATE VIEW document.review_history WITH (security_invoker = true) AS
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
       c.editor_identity_id::text, 'CONTENT_REVISION_CREATED'::text, c.created_at,
       NULL::varchar(32), NULL::varchar(32), NULL::uuid, NULL::varchar(32), NULL::text,
       NULL::text, NULL::integer, NULL::bigint, NULL::bigint, NULL::varchar(32),
       c.revision_no, '{}'::jsonb
FROM document.content_revisions c;
GRANT SELECT ON document.review_history TO ld_s04_app;
