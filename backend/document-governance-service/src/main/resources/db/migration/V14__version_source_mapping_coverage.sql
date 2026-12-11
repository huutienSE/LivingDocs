ALTER TABLE document.source_links DROP CONSTRAINT uq_source_links;
ALTER TABLE document.source_links ADD CONSTRAINT uq_source_links UNIQUE NULLS NOT DISTINCT
    (tenant_id, document_id, document_version_id, source_path, symbol, section_ref);

-- Absence of an assessment means INCOMPLETE; legacy zero rows are never backfilled as UNMAPPED.
CREATE TABLE document.source_mapping_assessments (
    tenant_id UUID NOT NULL,
    document_id UUID NOT NULL,
    document_version_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    completeness VARCHAR(16) NOT NULL CHECK (completeness IN ('COMPLETE', 'UNMAPPED', 'INCOMPLETE')),
    assessed_by_identity_id UUID NOT NULL,
    authorization_decision_id UUID NOT NULL,
    assessed_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, document_version_id),
    FOREIGN KEY (tenant_id, document_id, document_version_id)
        REFERENCES document.document_versions (tenant_id, document_id, document_version_id) ON DELETE RESTRICT
);
ALTER TABLE document.source_mapping_assessments ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.source_mapping_assessments FORCE ROW LEVEL SECURITY;
CREATE POLICY source_mapping_assessments_tenant_isolation ON document.source_mapping_assessments
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
GRANT SELECT, INSERT, UPDATE ON document.source_mapping_assessments TO ld_s04_app;

-- Serialize mapping writes with workflow changes and retain mapping on every historical version.
CREATE FUNCTION document.guard_source_mapping_write() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE item RECORD; version_state TEXT; connection_id UUID;
BEGIN
    IF TG_OP = 'DELETE' THEN item := OLD; ELSE item := NEW; END IF;
    SELECT v.state, d.repository_connection_id INTO version_state, connection_id
    FROM document.document_versions v JOIN document.documents d
      ON d.tenant_id=v.tenant_id AND d.document_id=v.document_id
    WHERE v.tenant_id=item.tenant_id AND v.document_id=item.document_id
      AND v.document_version_id=item.document_version_id FOR UPDATE OF v;
    IF version_state IS DISTINCT FROM 'DRAFT'
       OR connection_id IS DISTINCT FROM item.repository_connection_id THEN
        RAISE EXCEPTION 'Source mapping requires the exact Draft and repository scope';
    END IF;
    RETURN item;
END $$;
CREATE TRIGGER source_links_draft_only BEFORE INSERT OR UPDATE OR DELETE ON document.source_links
    FOR EACH ROW EXECUTE FUNCTION document.guard_source_mapping_write();
CREATE TRIGGER source_mapping_assessments_draft_only BEFORE INSERT OR UPDATE OR DELETE ON document.source_mapping_assessments
    FOR EACH ROW EXECUTE FUNCTION document.guard_source_mapping_write();
