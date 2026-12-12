package com.livingdocs.repository;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

class SourceGenerationUpgradeTest {
    @Test void upgradePreservesPublishedGenerationsAcrossTenantsUnderForcedRls() throws Exception {
        try(var database=new PostgreSQLContainer("postgres:17").withDatabaseName("upgrade").withUsername("postgres").withPassword("test-only")) {
            database.start();
            try(var admin=DriverManager.getConnection(database.getJdbcUrl(),"postgres","test-only");var sql=admin.createStatement()) {
                sql.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                sql.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                sql.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                sql.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            }
            Flyway.configure().dataSource(database.getJdbcUrl(),"ld_s02_migrator","test-only")
                    .schemas("repository").target("6").load().migrate();
            UUID[] tenants={UUID.randomUUID(),UUID.randomUUID()};
            try(var admin=DriverManager.getConnection(database.getJdbcUrl(),"postgres","test-only");var sql=admin.createStatement()) {
                for(int i=0;i<2;i++) {
                    UUID github=UUID.randomUUID(),connection=UUID.randomUUID(),workspace=UUID.randomUUID();
                    sql.execute("INSERT INTO repository.github_connections(github_connection_id,tenant_id,external_installation_ref,credential_ref,status) VALUES ('"+github+"','"+tenants[i]+"','42','fixture','CONNECTED')");
                    sql.execute("INSERT INTO repository.repository_connections(repository_connection_id,tenant_id,workspace_id,github_connection_id,external_repo_id) VALUES ('"+connection+"','"+tenants[i]+"','"+workspace+"','"+github+"','100')");
                    sql.execute("INSERT INTO repository.source_target_heads(tenant_id,workspace_id,repository_connection_id,target_kind,target_ref,authority_repository_id,head_state,source_repository_id,head_sha,observation_version,source_revision,target_generation) VALUES ('"
                            +tenants[i]+"','"+workspace+"','"+connection+"','BRANCH','refs/heads/main','100','PRESENT','100','"+"a".repeat(40)+"',"
                            +(i==0?"4,3,7":"9,9,4")+")");
                }
            }
            Flyway.configure().dataSource(database.getJdbcUrl(),"ld_s02_migrator","test-only").schemas("repository").load().migrate();
            try(var app=DriverManager.getConnection(database.getJdbcUrl(),"ld_s02_app","test-only");var sql=app.createStatement()) {
                for(int i=0;i<2;i++) {
                    sql.execute("SELECT set_config('app.tenant_id','"+tenants[i]+"',false)");
                    try(var rows=sql.executeQuery("SELECT source_revision,target_generation,observation_version FROM repository.source_target_heads")) {
                        assertTrue(rows.next());assertEquals(i==0?7:9,rows.getLong(1));assertEquals(rows.getLong(1),rows.getLong(2));
                        assertTrue(rows.getLong(3)>=rows.getLong(1));assertFalse(rows.next());
                    }
                }
            }
        }
    }
}
