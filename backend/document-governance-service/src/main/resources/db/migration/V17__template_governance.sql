-- LIV-209 | S04 - Documentation Templates Core CRUD (API-138..141)
-- Flyway V17: Template sections/placeholders, active scope-name uniqueness, and RLS audits.

ALTER TABLE document.template_versions
    ADD COLUMN IF NOT EXISTS sections JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS placeholders JSONB NOT NULL DEFAULT '[]'::jsonb;

ALTER TABLE document.template_versions
    DROP CONSTRAINT IF EXISTS ck_template_versions_sections_array,
    ADD CONSTRAINT ck_template_versions_sections_array
        CHECK (jsonb_typeof(sections) = 'array');

ALTER TABLE document.template_versions
    DROP CONSTRAINT IF EXISTS ck_template_versions_placeholders_array,
    ADD CONSTRAINT ck_template_versions_placeholders_array
        CHECK (jsonb_typeof(placeholders) = 'array');

CREATE UNIQUE INDEX IF NOT EXISTS uq_active_template_scope_name
    ON document.document_templates (tenant_id, scope_type, scope_ref, lower(btrim(name)))
    WHERE status <> 'RETIRED';

CREATE TABLE IF NOT EXISTS document.template_audits (
    audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    template_id UUID NOT NULL,
    template_version_id UUID NOT NULL,
    scope_type VARCHAR(16) NOT NULL CHECK (scope_type IN ('TENANT', 'WORKSPACE')),
    scope_ref UUID NOT NULL,
    actor_identity_id UUID NOT NULL,
    action VARCHAR(32) NOT NULL CHECK (action IN ('TEMPLATE_CREATED', 'TEMPLATE_UPDATED')),
    correlation_id VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_template_audits_template FOREIGN KEY (tenant_id, template_id)
        REFERENCES document.document_templates (tenant_id, template_id) ON DELETE RESTRICT,
    CONSTRAINT fk_template_audits_version FOREIGN KEY (tenant_id, template_version_id)
        REFERENCES document.template_versions (tenant_id, template_version_id) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS ix_template_audits_template
    ON document.template_audits (tenant_id, template_id, created_at DESC);

ALTER TABLE document.template_audits ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.template_audits FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS template_audits_insert ON document.template_audits;
CREATE POLICY template_audits_insert ON document.template_audits
    FOR INSERT TO ld_s04_app
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

REVOKE ALL ON document.template_audits FROM ld_s04_app;
GRANT INSERT ON document.template_audits TO ld_s04_app;
