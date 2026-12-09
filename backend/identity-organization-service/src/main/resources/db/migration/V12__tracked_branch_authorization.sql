-- LIV-188 PR1: repository-scoped authority for API-057 and API-058.
-- Neither action inherits REPOSITORY_CONNECT, which also belongs to Developer.
INSERT INTO identity.permission_catalog (permission_code) VALUES
    ('TRACKED_BRANCH_READ'),
    ('TRACKED_BRANCH_CONFIGURE');

INSERT INTO identity.role_permissions (role_code, permission_code) VALUES
    ('TECHNICAL_LEAD', 'TRACKED_BRANCH_READ'),
    ('TECHNICAL_LEAD', 'TRACKED_BRANCH_CONFIGURE');

-- Global catalog changes do not fire tenant-scoped authority triggers. Invalidate
-- existing snapshots and leave a durable audit record for every existing tenant.
WITH revised_tenants AS (
    UPDATE identity.tenants
       SET authz_revision = authz_revision + 1
     RETURNING tenant_id, authz_revision
)
INSERT INTO identity.authorization_audit
    (tenant_id, authz_revision, actor_identity_id, db_actor_name,
     action, target_table, target_id, reason)
SELECT tenant_id, authz_revision, NULL, session_user,
       'CATALOG_CHANGED', 'tenants', tenant_id,
       'V12 TRACKED_BRANCH_READ and TRACKED_BRANCH_CONFIGURE assigned to TECHNICAL_LEAD'
  FROM revised_tenants;
