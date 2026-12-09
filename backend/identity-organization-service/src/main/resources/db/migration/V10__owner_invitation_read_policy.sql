-- LIV-187: allow the active Tenant Owner to read pending invitations in that tenant.
-- Keep the recipient-only policy from V8 unchanged.
CREATE POLICY invitation_owner_read ON identity.tenant_invitations
    FOR SELECT TO ld_s01_app
    USING (
        current_user = 'ld_s01_app'
        AND tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities actor
            JOIN identity.tenant_memberships member
              ON member.identity_id = actor.identity_id
             AND member.tenant_id = tenant_invitations.tenant_id
             AND member.status = 'ACTIVE'
            JOIN identity.tenant_role_assignments role
              ON role.tenant_id = member.tenant_id
             AND role.tenant_membership_id = member.membership_id
             AND role.status = 'ACTIVE'
             AND role.role_code = 'TENANT_OWNER'
            JOIN identity.tenants tenant ON tenant.tenant_id = member.tenant_id
            WHERE actor.identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
              AND actor.status = 'ACTIVE'
              AND tenant.status = 'ACTIVE'
        )
    );

CREATE INDEX idx_tenant_invitation_owner_queue
    ON identity.tenant_invitations(tenant_id, created_at DESC, invitation_id DESC);
