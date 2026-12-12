package com.livingdocs.identity.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SuccessCode {

    OAUTH_STARTED("OAUTH_STARTED", "OAuth started"),
    OAUTH_REAUTHENTICATED("OAUTH_REAUTHENTICATED", "Identity reauthenticated"),
    OAUTH_LINKED("OAUTH_LINKED", "Provider linked"),
    IDENTITY_REGISTERED("IDENTITY_REGISTERED", "Registration completed"),
    LOGIN_SUCCEEDED("LOGIN_SUCCEEDED", "Login completed"),
    SESSION_REFRESHED("SESSION_REFRESHED", "Session refreshed"),
    ACCESS_CONTEXT_LOADED("ACCESS_CONTEXT_LOADED", "Access context loaded"),
    SERVICE_TOKEN_ISSUED("SERVICE_TOKEN_ISSUED", "Service token issued"),
    AUTHORIZATION_EVALUATED("AUTHORIZATION_EVALUATED", "Authorization evaluated"),
    REPOSITORY_GRANT_REQUESTED("REPOSITORY_GRANT_REQUESTED", "Repository grant requested"),
    REPOSITORY_GRANTS_LOADED("REPOSITORY_GRANTS_LOADED", "Repository grants loaded"),
    REPOSITORY_GRANT_LOADED("REPOSITORY_GRANT_LOADED", "Repository grant loaded"),
    REPOSITORY_GRANT_VERIFIED("REPOSITORY_GRANT_VERIFIED", "Repository grant verified"),
    REPOSITORY_GRANT_REVOKED("REPOSITORY_GRANT_REVOKED", "Repository grant revoked"),
    TENANT_PROVISIONED("TENANT_PROVISIONED", "Tenant provisioned"),
    PLATFORM_OVERVIEW_LOADED("PLATFORM_OVERVIEW_LOADED", "Read the S01 Platform overview"),
    PLATFORM_TENANTS_LOADED("PLATFORM_TENANTS_LOADED", "List Platform Tenants"),
    PLATFORM_TENANT_LOADED("PLATFORM_TENANT_LOADED", "Read a Platform Tenant"),
    PLATFORM_TENANT_STATUS_SET("PLATFORM_TENANT_STATUS_SET", "Suspend or reactivate a Tenant"),
    PLATFORM_IDENTITIES_LOADED("PLATFORM_IDENTITIES_LOADED", "List Platform Identities"),
    PLATFORM_IDENTITY_LOADED("PLATFORM_IDENTITY_LOADED", "Read a Platform Identity"),
    PLATFORM_IDENTITY_STATUS_SET("PLATFORM_IDENTITY_STATUS_SET", "Disable or enable an Identity"),
    PLATFORM_ADMIN_ASSIGNMENT_SET("PLATFORM_ADMIN_ASSIGNMENT_SET", "Grant or revoke Platform Admin"),
    PLATFORM_ADMIN_AUDIT_LOADED("PLATFORM_ADMIN_AUDIT_LOADED", "List S01 Platform administrative audit events"),
    PLATFORM_PROVISIONING_REQUESTS_LOADED("PLATFORM_PROVISIONING_REQUESTS_LOADED", "Platform provisioning requests loaded"),
    PLATFORM_PROVISIONING_REQUEST_DECIDED("PLATFORM_PROVISIONING_REQUEST_DECIDED", "Tenant provisioning decision recorded"),
    TENANT_PROVISIONING_REQUEST_CREATED("TENANT_PROVISIONING_REQUEST_CREATED", "Tenant provisioning request submitted"),
    TENANT_PROVISIONING_REQUESTS_LOADED("TENANT_PROVISIONING_REQUESTS_LOADED", "Tenant provisioning requests loaded"),
    TENANT_INVITATION_RECEIVED("TENANT_INVITATION_RECEIVED", "Invitation request received"),
    TENANT_INVITATION_ACCEPTED("TENANT_INVITATION_ACCEPTED", "Tenant invitation accepted"),
    TENANT_INVITATIONS_LOADED("TENANT_INVITATIONS_LOADED", "Tenant invitations loaded"),
    TENANT_MEMBERS_LOADED("TENANT_MEMBERS_LOADED", "Tenant members loaded"),
    WORKSPACES_LOADED("WORKSPACES_LOADED", "Workspaces loaded"),
    WORKSPACE_CREATED("WORKSPACE_CREATED", "Workspace created"),
    WORKSPACE_MEMBERS_LOADED("WORKSPACE_MEMBERS_LOADED", "Workspace members loaded"),
    WORKSPACE_MEMBER_ADDED("WORKSPACE_MEMBER_ADDED", "Workspace member added"),
    WORKSPACE_ROLES_REPLACED("WORKSPACE_ROLES_REPLACED", "Workspace roles replaced"),
    WORKSPACE_ROLE_CATALOG_LOADED("WORKSPACE_ROLE_CATALOG_LOADED", "Workspace roles loaded"),
    USER_PROFILE_LOADED("USER_PROFILE_LOADED", "User profile loaded"),
    USER_PROFILE_UPDATED("USER_PROFILE_UPDATED", "User profile updated"),
    NOTIFICATION_PREFERENCES_LOADED("NOTIFICATION_PREFERENCES_LOADED", "Notification preferences loaded"),
    NOTIFICATION_PREFERENCES_UPDATED("NOTIFICATION_PREFERENCES_UPDATED", "Notification preferences updated");

    private final String wireCode;
    private final String defaultMessage;
}
