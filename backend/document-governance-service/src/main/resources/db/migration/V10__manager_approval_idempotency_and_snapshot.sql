-- LIV-180: preserve V1-V9 history; runtime ld_s04_app retains append-only SELECT/INSERT grants and RLS.
ALTER TABLE document.approval_decisions
    ADD COLUMN idempotency_key VARCHAR(128),
    ADD COLUMN expected_revision BIGINT,
    ADD COLUMN resulting_revision BIGINT,
    ADD COLUMN resulting_state VARCHAR(32),
    ADD COLUMN resulting_stage VARCHAR(32),
    ADD COLUMN evidence_refs JSONB NOT NULL DEFAULT '[]'::JSONB,
    ADD COLUMN response_snapshot JSONB,
    ADD CONSTRAINT ck_approval_decisions_evidence CHECK (jsonb_typeof(evidence_refs) = 'array'),
    ADD CONSTRAINT ck_approval_response_snapshot CHECK (response_snapshot IS NULL OR jsonb_typeof(response_snapshot) = 'object'),
    ADD CONSTRAINT ck_approval_decisions_result CHECK (
        (idempotency_key IS NULL AND expected_revision IS NULL AND resulting_revision IS NULL
            AND resulting_state IS NULL AND resulting_stage IS NULL)
        OR (idempotency_key IS NOT NULL AND BTRIM(idempotency_key) <> ''
            AND expected_revision IS NOT NULL AND expected_revision >= 0
            AND resulting_revision IS NOT NULL AND resulting_revision = expected_revision + 1
            AND resulting_state IS NOT NULL
            AND ((decision = 'FINAL_APPROVE' AND resulting_state = 'APPROVED' AND resulting_stage IS NULL)
                OR (decision = 'RETURN_TO_STAFF' AND resulting_state = 'IN_REVIEW'
                    AND resulting_stage IS NOT NULL AND resulting_stage = 'STAFF_REVIEW')
                OR (decision = 'RETURN_TO_DEVELOPER' AND resulting_state = 'DRAFT' AND resulting_stage IS NULL)
                OR (decision = 'REJECT' AND resulting_state = 'REJECTED' AND resulting_stage IS NULL)))
    ),
    ADD CONSTRAINT uq_approval_decisions_request
        UNIQUE (tenant_id, document_version_id, approver_identity_id, idempotency_key),
    ADD CONSTRAINT uq_approval_decisions_revision
        UNIQUE (tenant_id, document_version_id, resulting_revision);

CREATE INDEX ix_approval_decisions_history
    ON document.approval_decisions (tenant_id, document_version_id, round_no ASC, decided_at ASC, approval_decision_id ASC);
