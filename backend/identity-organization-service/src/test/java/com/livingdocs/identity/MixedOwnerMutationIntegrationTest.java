package com.livingdocs.identity;

import com.livingdocs.identity.provisioning.ProvisioningManifest;
import com.livingdocs.identity.provisioning.ProvisioningService;
import com.livingdocs.identity.exception.AdminPreconditionException;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.TenantAdministrationService;
import com.livingdocs.identity.service.WorkspaceMembershipAdministrationService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real PostgreSQL race between the named CLI operator and the human HTTP writer. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("db") @Testcontainers
class MixedOwnerMutationIntegrationTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");

    @DynamicPropertySource static void properties(DynamicPropertyRegistry p) {
        p.add("DB_URL", DB::getJdbcUrl); p.add("DB_SCHEMA", () -> "identity");
        p.add("DB_USERNAME", () -> "ld_s01_app"); p.add("DB_PASSWORD", () -> "test_app_password");
        p.add("FLYWAY_USERNAME", DB::getUsername); p.add("FLYWAY_PASSWORD", DB::getPassword);
    }
    @Autowired RegistrationService registration;
    @Autowired TenantAdministrationService httpAdmin;
    @Autowired WorkspaceMembershipAdministrationService workspaceAdmin;

    @Test void cliAndHttpOwnerRevocationsCannotRemoveBothOwners() throws Exception {
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),
                "postgres", "postgres"));
        UUID operator = registration.registerLocal("operator-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
        UUID human = registration.registerLocal("human-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), operatorMember = UUID.randomUUID(), humanMember = UUID.randomUUID();
        admin.update("INSERT INTO identity.operator_principals(db_login_name,identity_id,status) VALUES ('ld_operator_test',?,'ACTIVE') ON CONFLICT (db_login_name) DO UPDATE SET identity_id=EXCLUDED.identity_id,status='ACTIVE'",
                operator);
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Mixed owner race')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                operatorMember, tenant, operator);
        admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                humanMember, tenant, human);
        admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                tenant, operatorMember);
        admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                tenant, humanMember);
        long revision = admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant);

        try (var operatorContext = new SpringApplicationBuilder(IdentityOrganizationServiceApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("db")
                .run("--DB_URL=" + DB.getJdbcUrl(), "--DB_SCHEMA=identity",
                        "--DB_USERNAME=ld_operator_test", "--DB_PASSWORD=test_operator_password",
                        "--FLYWAY_USERNAME=postgres", "--FLYWAY_PASSWORD=postgres")) {
            ProvisioningService cli = operatorContext.getBean(ProvisioningService.class);
            ProvisioningManifest revokeHuman = new ProvisioningManifest();
            revokeHuman.setOperationId(UUID.randomUUID());
            revokeHuman.setTenantId(tenant);
            revokeHuman.setOperatorIdentityId(operator);
            revokeHuman.setType("REVOKE_TENANT_MEMBER");
            revokeHuman.setTargetId(humanMember);
            revokeHuman.setReason("Concurrent CLI owner revocation");
            CountDownLatch start = new CountDownLatch(1);
            try (var workers = Executors.newFixedThreadPool(2)) {
                var cliResult = workers.submit(() -> {
                    start.await();
                    try {
                        return cli.apply(revokeHuman, "a".repeat(64));
                    } catch (RuntimeException ex) {
                        return "REJECTED";
                    }
                });
                var httpResult = workers.submit(() -> {
                    start.await();
                    try {
                        httpAdmin.revokeMember(human, tenant, operatorMember);
                        return "APPLIED";
                    } catch (RuntimeException ex) {
                        return "REJECTED";
                    }
                });
                start.countDown();
                List<String> outcomes = List.of(
                        cliResult.get(20, TimeUnit.SECONDS), httpResult.get(20, TimeUnit.SECONDS));
                assertThat(outcomes).containsExactlyInAnyOrder("APPLIED", "REJECTED");
            }
        }
        assertThat(admin.queryForObject("""
                SELECT count(*) FROM identity.tenant_role_assignments a
                JOIN identity.tenant_memberships m ON m.tenant_id=a.tenant_id
                  AND m.membership_id=a.tenant_membership_id
                WHERE a.tenant_id=? AND a.status='ACTIVE' AND m.status='ACTIVE'
                  AND a.role_code='TENANT_OWNER'
                """, Integer.class, tenant)).isEqualTo(1);
        assertThat(admin.queryForObject("SELECT authz_revision FROM identity.tenants WHERE tenant_id=?",
                Long.class, tenant)).isEqualTo(revision + 2);
        assertThat(admin.queryForList("""
                SELECT target_table FROM identity.authorization_audit
                WHERE tenant_id=? AND authz_revision>? AND action='UPDATE'
                """, String.class, tenant, revision))
                .containsExactlyInAnyOrder("tenant_memberships", "tenant_role_assignments");
    }

    @Test void cliRoleChangeInvalidatesHttpIfMatchToken() {
        JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),
                "postgres", "postgres"));
        UUID operator = registration.registerLocal("role-operator-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
        UUID human = registration.registerLocal("role-human-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
        UUID member = registration.registerLocal("role-member-" + UUID.randomUUID() + "@example.com",
                "A-secure-password-123");
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), workspaceMember = UUID.randomUUID();
        UUID operatorMember = UUID.randomUUID(), humanMember = UUID.randomUUID(), memberParent = UUID.randomUUID();
        admin.update("INSERT INTO identity.operator_principals(db_login_name,identity_id,status) VALUES ('ld_operator_test',?,'ACTIVE') ON CONFLICT (db_login_name) DO UPDATE SET identity_id=EXCLUDED.identity_id,status='ACTIVE'",
                operator);
        admin.update("INSERT INTO identity.tenants(tenant_id,name) VALUES (?,'Role version race')", tenant);
        for (UUID[] pair : new UUID[][]{
                {operatorMember, operator}, {humanMember, human}, {memberParent, member}}) {
            admin.update("INSERT INTO identity.tenant_memberships(membership_id,tenant_id,identity_id) VALUES (?,?,?)",
                    pair[0], tenant, pair[1]);
        }
        for (UUID owner : new UUID[]{operatorMember, humanMember}) {
            admin.update("INSERT INTO identity.tenant_role_assignments(tenant_id,tenant_membership_id,role_code) VALUES (?,?,'TENANT_OWNER')",
                    tenant, owner);
        }
        admin.update("INSERT INTO identity.workspaces(workspace_id,tenant_id,name) VALUES (?,?,'Role version')",
                workspace, tenant);
        admin.update("""
                INSERT INTO identity.workspace_memberships(
                    workspace_membership_id,tenant_id,workspace_id,tenant_membership_id,identity_id)
                VALUES (?,?,?,?,?)
                """, workspaceMember, tenant, workspace, memberParent, member);
        try (var operatorContext = new SpringApplicationBuilder(IdentityOrganizationServiceApplication.class)
                .web(WebApplicationType.NONE).profiles("db")
                .run("--DB_URL=" + DB.getJdbcUrl(), "--DB_SCHEMA=identity",
                        "--DB_USERNAME=ld_operator_test", "--DB_PASSWORD=test_operator_password",
                        "--FLYWAY_USERNAME=postgres", "--FLYWAY_PASSWORD=postgres")) {
            ProvisioningManifest assign = new ProvisioningManifest();
            assign.setOperationId(UUID.randomUUID());
            assign.setTenantId(tenant);
            assign.setOperatorIdentityId(operator);
            assign.setType("ASSIGN_WORKSPACE_ROLE");
            assign.setWorkspaceId(workspace);
            assign.setWorkspaceMembershipId(workspaceMember);
            assign.setRoleCode("TECHNICAL_LEAD");
            assign.setReason("CLI changes role set version");
            assertThat(operatorContext.getBean(ProvisioningService.class)
                    .apply(assign, "b".repeat(64))).startsWith("APPLIED");
        }
        assertThat(admin.queryForObject("""
                SELECT role_set_version FROM identity.workspace_memberships
                WHERE workspace_membership_id=?
                """, Long.class, workspaceMember)).isEqualTo(1L);
        assertThatThrownBy(() -> workspaceAdmin.replaceRoles(human, tenant, workspace,
                workspaceMember, 0, List.of("DEVELOPER")))
                .isInstanceOf(AdminPreconditionException.class);
        var replaced = workspaceAdmin.replaceRoles(human, tenant, workspace,
                workspaceMember, 1, List.of("DEVELOPER"));
        assertThat(replaced.getRoleSetVersion()).isEqualTo(4L);
        assertThat(replaced.getRoleCodes()).containsExactly("DEVELOPER");
    }
}
