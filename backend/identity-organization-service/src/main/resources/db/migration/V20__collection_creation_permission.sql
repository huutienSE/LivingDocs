INSERT INTO identity.permission_catalog (permission_code)
VALUES ('COLLECTION_CREATE')
ON CONFLICT (permission_code) DO NOTHING;

-- The approved grant may already exist on a local database that ran the preview.
WITH new_grant AS (
    INSERT INTO identity.role_permissions (role_code, permission_code)
    VALUES ('TECHNICAL_LEAD', 'COLLECTION_CREATE')
    ON CONFLICT (role_code, permission_code) DO NOTHING
    RETURNING permission_code
), revised_tenants AS (
    UPDATE identity.tenants SET authz_revision = authz_revision + 1
    WHERE EXISTS (SELECT 1 FROM new_grant)
    RETURNING tenant_id, authz_revision
)
INSERT INTO identity.authorization_audit
    (tenant_id, authz_revision, actor_identity_id, db_actor_name, action, target_table, target_id, reason)
SELECT tenant_id, authz_revision, NULL, session_user, 'CATALOG_CHANGED', 'tenants', tenant_id,
       'V20 COLLECTION_CREATE assigned to TECHNICAL_LEAD'
  FROM revised_tenants;
