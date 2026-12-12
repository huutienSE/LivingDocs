CREATE TABLE document.template_audits (
    template_audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,

    template_id UUID NOT NULL,
    source_template_id UUID,
    source_template_version_id UUID,
    template_version_id UUID,

    actor_ref VARCHAR(255) NOT NULL,
    action VARCHAR(100) NOT NULL,
    decision_id UUID NOT NULL,
    authz_revision BIGINT NOT NULL,
    correlation_id VARCHAR(128) NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::JSONB,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT ck_template_audits_actor
        CHECK (BTRIM(actor_ref) <> ''),
    CONSTRAINT ck_template_audits_action
        CHECK (BTRIM(action) <> ''),
    CONSTRAINT ck_template_audits_revision
        CHECK (authz_revision >= 0),
    CONSTRAINT ck_template_audits_correlation
        CHECK (BTRIM(correlation_id) <> ''),
    CONSTRAINT ck_template_audits_metadata
        CHECK (jsonb_typeof(metadata) = 'object'),

    CONSTRAINT fk_template_audits_template
        FOREIGN KEY (tenant_id, template_id)
        REFERENCES document.document_templates (tenant_id, template_id)
        ON DELETE RESTRICT,

    CONSTRAINT fk_template_audits_source_template
        FOREIGN KEY (tenant_id, source_template_id)
        REFERENCES document.document_templates (tenant_id, template_id)
        ON DELETE RESTRICT,

    CONSTRAINT fk_template_audits_source_version
        FOREIGN KEY (tenant_id, source_template_version_id)
        REFERENCES document.template_versions (tenant_id, template_version_id)
        ON DELETE RESTRICT,

    CONSTRAINT fk_template_audits_version
        FOREIGN KEY (tenant_id, template_version_id)
        REFERENCES document.template_versions (tenant_id, template_version_id)
        ON DELETE RESTRICT
);

CREATE INDEX ix_template_audits_history
    ON document.template_audits (tenant_id, template_id, occurred_at DESC);

ALTER TABLE document.template_audits ENABLE ROW LEVEL SECURITY;

CREATE POLICY template_audits_tenant_isolation
ON document.template_audits
FOR ALL TO ld_s04_app
USING (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID
)
WITH CHECK (
    tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID
);

GRANT SELECT, INSERT ON document.template_audits TO ld_s04_app;

ALTER TABLE document.template_audits
    ADD CONSTRAINT ck_template_audits_source_pair
    CHECK (
        (source_template_id IS NULL) =
        (source_template_version_id IS NULL)
    );

CREATE UNIQUE INDEX uq_template_versions_tenant_template_version
    ON document.template_versions (tenant_id, template_id, template_version_id);

ALTER TABLE document.template_audits
    ADD CONSTRAINT fk_template_audits_source_template_version
    FOREIGN KEY (tenant_id, source_template_id, source_template_version_id)
    REFERENCES document.template_versions (tenant_id, template_id, template_version_id)
    ON DELETE RESTRICT;

ALTER TABLE document.template_audits
    ADD CONSTRAINT fk_template_audits_target_template_version
    FOREIGN KEY (tenant_id, template_id, template_version_id)
    REFERENCES document.template_versions (tenant_id, template_id, template_version_id)
    ON DELETE RESTRICT;
