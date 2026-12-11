-- LIV-202: repository-scoped S03 intelligence and drift authority for API-038 and API-039.
INSERT INTO identity.permission_catalog (permission_code) VALUES
    ('ANALYSIS_READ'),
    ('ANALYSIS_TRIGGER'),
    ('DRIFT_READ'),
    ('DRIFT_DISMISS'),
    ('DRIFT_SUGGESTION_DECIDE'),
    ('DRIFT_POLICY_CONFIGURE');

INSERT INTO identity.role_permissions (role_code, permission_code) VALUES
    ('DEVELOPER', 'ANALYSIS_READ'),
    ('DEVELOPER', 'ANALYSIS_TRIGGER'),
    ('DEVELOPER', 'DRIFT_READ'),
    ('STAFF', 'ANALYSIS_READ'),
    ('STAFF', 'DRIFT_READ'),
    ('MANAGER', 'ANALYSIS_READ'),
    ('MANAGER', 'DRIFT_READ'),
    ('MANAGER', 'DRIFT_DISMISS'),
    ('MANAGER', 'DRIFT_SUGGESTION_DECIDE'),
    ('TECHNICAL_LEAD', 'ANALYSIS_READ'),
    ('TECHNICAL_LEAD', 'ANALYSIS_TRIGGER'),
    ('TECHNICAL_LEAD', 'DRIFT_READ'),
    ('TECHNICAL_LEAD', 'DRIFT_DISMISS'),
    ('TECHNICAL_LEAD', 'DRIFT_SUGGESTION_DECIDE'),
    ('TECHNICAL_LEAD', 'DRIFT_POLICY_CONFIGURE');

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
       'V18 S03 intelligence and drift permissions assigned to workspace roles'
  FROM revised_tenants;
