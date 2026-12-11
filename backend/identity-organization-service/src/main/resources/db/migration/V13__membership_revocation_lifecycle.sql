-- LIV-189: repair authority rows left ACTIVE under an inactive membership.
-- Flyway runs as the schema owner. The existing audit trigger records the
-- migration login as DBA, with no human actor and an explicit repair reason.
SELECT set_config('app.actor_identity_id', '', true);
SELECT set_config('app.change_reason', 'LIV-189 V13 system data repair: revoke inactive membership descendants', true);

GRANT UPDATE (status, ended_at, row_version)
    ON identity.tenant_role_assignments TO ld_s01_http_writer;

UPDATE identity.workspace_memberships w
   SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = w.row_version + 1
  FROM identity.tenant_memberships t
 WHERE t.tenant_id = w.tenant_id AND t.membership_id = w.tenant_membership_id
   AND t.status <> 'ACTIVE' AND w.status = 'ACTIVE';

UPDATE identity.repository_grants g
   SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = g.row_version + 1
  FROM identity.workspace_memberships w
 WHERE w.tenant_id = g.tenant_id AND w.workspace_id = g.workspace_id
   AND w.workspace_membership_id = g.workspace_membership_id
   AND w.status <> 'ACTIVE' AND g.status = 'ACTIVE';

-- V9 advances the parent role-set version for each changed assignment.
UPDATE identity.workspace_role_assignments r
   SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = r.row_version + 1
  FROM identity.workspace_memberships w
 WHERE w.tenant_id = r.tenant_id AND w.workspace_id = r.workspace_id
   AND w.workspace_membership_id = r.workspace_membership_id
   AND w.status <> 'ACTIVE' AND r.status = 'ACTIVE';

UPDATE identity.tenant_role_assignments r
   SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = r.row_version + 1
  FROM identity.tenant_memberships t
 WHERE t.tenant_id = r.tenant_id AND t.membership_id = r.tenant_membership_id
   AND t.status <> 'ACTIVE' AND r.status = 'ACTIVE';
