-- LivingDocs F2A Database Foundation & Isolation Verification
-- Read-only assertions only; never mutates roles, grants, schemas, or business data.
-- Execute via: psql -X -v ON_ERROR_STOP=1 -f tests/infrastructure/verify-flow2-db.sql

\set ON_ERROR_STOP on

DO $cluster_checks$
DECLARE
    v_server_version INTEGER := current_setting('server_version_num')::INTEGER;
    v_ai_owner TEXT;
    v_ai_encoding TEXT;
    v_role RECORD;
    v_member_count BIGINT;
    v_missing TEXT[];
BEGIN
    IF v_server_version < 170000 THEN
        RAISE EXCEPTION 'FAIL: PostgreSQL 17+ required, got server_version_num=%', v_server_version;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'livingdocs') THEN
        RAISE EXCEPTION 'FAIL: Missing required database livingdocs';
    END IF;

    SELECT pg_get_userbyid(datdba), pg_encoding_to_char(encoding)
    INTO v_ai_owner, v_ai_encoding
    FROM pg_database
    WHERE datname = 'livingdocs_ai';

    IF v_ai_owner IS NULL THEN
        RAISE EXCEPTION 'FAIL: Missing required database livingdocs_ai';
    END IF;
    IF v_ai_owner <> 'ld_s05_migrator' THEN
        RAISE EXCEPTION 'FAIL: livingdocs_ai owner expected ld_s05_migrator, got %', v_ai_owner;
    END IF;
    IF v_ai_encoding <> 'UTF8' THEN
        RAISE EXCEPTION 'FAIL: livingdocs_ai encoding expected UTF8, got %', v_ai_encoding;
    END IF;

    IF has_database_privilege('public', 'livingdocs', 'CONNECT') THEN
        RAISE EXCEPTION 'FAIL: PUBLIC still holds CONNECT on livingdocs';
    END IF;
    IF has_database_privilege('public', 'livingdocs_ai', 'CONNECT') THEN
        RAISE EXCEPTION 'FAIL: PUBLIC still holds CONNECT on livingdocs_ai';
    END IF;

    SELECT array_agg(req.rolname ORDER BY req.rolname)
    INTO v_missing
    FROM (VALUES ('ld_s03_app'), ('ld_s03_migrator'), ('ld_s05_app'), ('ld_s05_migrator')) AS req(rolname)
    WHERE NOT EXISTS (SELECT 1 FROM pg_roles r WHERE r.rolname = req.rolname);

    IF v_missing IS NOT NULL THEN
        RAISE EXCEPTION 'FAIL: Missing required Flow 2 roles: %', array_to_string(v_missing, ', ');
    END IF;

    FOR v_role IN
        SELECT rolname, rolcanlogin, rolsuper, rolbypassrls, rolcreaterole, rolcreatedb, rolreplication
        FROM pg_roles
        WHERE rolname IN (
            'ld_s01_app', 'ld_s01_migrator',
            'ld_s02_app', 'ld_s02_migrator',
            'ld_s03_app', 'ld_s03_migrator',
            'ld_s04_app', 'ld_s04_migrator',
            'ld_s05_app', 'ld_s05_migrator'
        )
    LOOP
        IF NOT v_role.rolcanlogin
           OR v_role.rolsuper
           OR v_role.rolbypassrls
           OR v_role.rolcreaterole
           OR v_role.rolcreatedb
           OR v_role.rolreplication
        THEN
            RAISE EXCEPTION 'FAIL: Role % violates least-privilege login attributes (login=%, super=%, bypassrls=%, createrole=%, createdb=%, repl=%)',
                v_role.rolname, v_role.rolcanlogin, v_role.rolsuper, v_role.rolbypassrls,
                v_role.rolcreaterole, v_role.rolcreatedb, v_role.rolreplication;
        END IF;

        IF v_role.rolname LIKE 'ld_s03_%' OR v_role.rolname LIKE 'ld_s05_%' THEN
            SELECT count(*) INTO v_member_count
            FROM pg_auth_members m
            JOIN pg_roles r ON r.oid = m.member
            WHERE r.rolname = v_role.rolname;

            IF v_member_count <> 0 THEN
                RAISE EXCEPTION 'FAIL: Role % unexpectedly holds % role memberships', v_role.rolname, v_member_count;
            END IF;
        END IF;
    END LOOP;

    -- Cross-database CONNECT isolation matrix
    FOR v_role IN
        SELECT rolname
        FROM pg_roles
        WHERE rolname IN (
            'ld_s01_app', 'ld_s01_migrator',
            'ld_s02_app', 'ld_s02_migrator',
            'ld_s03_app', 'ld_s03_migrator',
            'ld_s04_app', 'ld_s04_migrator'
        )
    LOOP
        IF NOT has_database_privilege(v_role.rolname, 'livingdocs', 'CONNECT') THEN
            RAISE EXCEPTION 'FAIL: Role % lacks CONNECT on livingdocs', v_role.rolname;
        END IF;
        IF has_database_privilege(v_role.rolname, 'livingdocs_ai', 'CONNECT') THEN
            RAISE EXCEPTION 'FAIL: Flow 1/S03 role % unexpectedly has CONNECT on livingdocs_ai', v_role.rolname;
        END IF;
    END LOOP;

    FOR v_role IN
        SELECT rolname
        FROM pg_roles
        WHERE rolname IN ('ld_s05_app', 'ld_s05_migrator')
    LOOP
        IF NOT has_database_privilege(v_role.rolname, 'livingdocs_ai', 'CONNECT') THEN
            RAISE EXCEPTION 'FAIL: Role % lacks CONNECT on livingdocs_ai', v_role.rolname;
        END IF;
        IF has_database_privilege(v_role.rolname, 'livingdocs', 'CONNECT') THEN
            RAISE EXCEPTION 'FAIL: S05 role % unexpectedly has CONNECT on livingdocs', v_role.rolname;
        END IF;
    END LOOP;

    -- Canonical S01 NOLOGIN group roles must remain least-privilege and retain livingdocs CONNECT
    FOR v_role IN
        SELECT rolname, rolcanlogin, rolsuper, rolbypassrls, rolcreaterole, rolcreatedb, rolreplication
        FROM pg_roles
        WHERE rolname IN ('ld_s01_provisioner', 'ld_s01_bootstrap', 'ld_s01_http_writer')
    LOOP
        IF v_role.rolcanlogin
           OR v_role.rolsuper
           OR v_role.rolbypassrls
           OR v_role.rolcreaterole
           OR v_role.rolcreatedb
           OR v_role.rolreplication
        THEN
            RAISE EXCEPTION 'FAIL: Group role % has unexpected privileges or LOGIN', v_role.rolname;
        END IF;

        IF v_role.rolname IN ('ld_s01_provisioner', 'ld_s01_bootstrap') THEN
            IF NOT has_database_privilege(v_role.rolname, 'livingdocs', 'CONNECT') THEN
                RAISE EXCEPTION 'FAIL: Group role % lost CONNECT on livingdocs', v_role.rolname;
            END IF;
            IF has_database_privilege(v_role.rolname, 'livingdocs_ai', 'CONNECT') THEN
                RAISE EXCEPTION 'FAIL: Group role % unexpectedly has CONNECT on livingdocs_ai', v_role.rolname;
            END IF;
        END IF;
    END LOOP;

    -- No operator login may hold elevated server flags
    FOR v_role IN
        SELECT rolname, rolsuper, rolbypassrls, rolcreaterole, rolcreatedb, rolreplication
        FROM pg_roles
        WHERE rolname LIKE 'ld_operator_%'
    LOOP
        IF v_role.rolsuper OR v_role.rolbypassrls OR v_role.rolcreaterole OR v_role.rolcreatedb OR v_role.rolreplication THEN
            RAISE EXCEPTION 'FAIL: Operator role % holds prohibited server privilege', v_role.rolname;
        END IF;
    END LOOP;

    RAISE NOTICE 'PASS: Cluster roles, ownership, and database CONNECT isolation verified';
END
$cluster_checks$;

\connect livingdocs

DO $livingdocs_checks$
DECLARE
    v_owner TEXT;
    v_schema_pair RECORD;
    v_other_role TEXT;
    v_failed_migrations BIGINT;
    v_success_migrations BIGINT;
    v_op RECORD;
    v_op_login RECORD;
BEGIN
    SELECT pg_get_userbyid(nspowner)
    INTO v_owner
    FROM pg_namespace
    WHERE nspname = 'intelligence';

    IF v_owner IS NULL THEN
        RAISE EXCEPTION 'FAIL: Schema intelligence missing in livingdocs';
    END IF;
    IF v_owner <> 'ld_s03_migrator' THEN
        RAISE EXCEPTION 'FAIL: Schema intelligence owner expected ld_s03_migrator, got %', v_owner;
    END IF;

    IF NOT has_schema_privilege('ld_s03_app', 'intelligence', 'USAGE') THEN
        RAISE EXCEPTION 'FAIL: ld_s03_app lacks USAGE on intelligence';
    END IF;
    IF has_schema_privilege('ld_s03_app', 'intelligence', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: ld_s03_app unexpectedly has CREATE on intelligence';
    END IF;
    IF has_schema_privilege('public', 'public', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: PUBLIC unexpectedly has CREATE on livingdocs.public';
    END IF;
    IF has_schema_privilege('ld_s03_app', 'public', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: ld_s03_app unexpectedly has CREATE on livingdocs.public';
    END IF;

    -- S05 roles must have no schema access inside livingdocs
    FOR v_other_role IN SELECT unnest(ARRAY['ld_s05_app', 'ld_s05_migrator'])
    LOOP
        IF has_schema_privilege(v_other_role, 'intelligence', 'USAGE')
           OR has_schema_privilege(v_other_role, 'intelligence', 'CREATE')
        THEN
            RAISE EXCEPTION 'FAIL: S05 role % has privileges on intelligence schema', v_other_role;
        END IF;
    END LOOP;

    -- Cross-schema isolation and Flyway checks for schemas that exist in livingdocs
    FOR v_schema_pair IN
        SELECT s.schema_name, s.migrator_role, s.app_role
        FROM (VALUES
            ('identity', 'ld_s01_migrator', 'ld_s01_app'),
            ('repository', 'ld_s02_migrator', 'ld_s02_app'),
            ('intelligence', 'ld_s03_migrator', 'ld_s03_app'),
            ('document', 'ld_s04_migrator', 'ld_s04_app')
        ) AS s(schema_name, migrator_role, app_role)
        WHERE EXISTS (SELECT 1 FROM pg_namespace n WHERE n.nspname = s.schema_name)
    LOOP
        SELECT pg_get_userbyid(nspowner) INTO v_owner
        FROM pg_namespace WHERE nspname = v_schema_pair.schema_name;

        IF v_owner <> v_schema_pair.migrator_role THEN
            RAISE EXCEPTION 'FAIL: Schema % owner expected %, got %',
                v_schema_pair.schema_name, v_schema_pair.migrator_role, v_owner;
        END IF;

        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = v_schema_pair.app_role) THEN
            IF NOT has_schema_privilege(v_schema_pair.app_role, v_schema_pair.schema_name, 'USAGE') THEN
                RAISE EXCEPTION 'FAIL: % lacks USAGE on %', v_schema_pair.app_role, v_schema_pair.schema_name;
            END IF;
            IF has_schema_privilege(v_schema_pair.app_role, v_schema_pair.schema_name, 'CREATE') THEN
                RAISE EXCEPTION 'FAIL: % unexpectedly has CREATE on %', v_schema_pair.app_role, v_schema_pair.schema_name;
            END IF;
        END IF;

        -- Deny cross-service schema USAGE
        FOR v_other_role IN
            SELECT rolname
            FROM pg_roles
            WHERE rolname IN (
                'ld_s01_app', 'ld_s01_migrator',
                'ld_s02_app', 'ld_s02_migrator',
                'ld_s03_app', 'ld_s03_migrator',
                'ld_s04_app', 'ld_s04_migrator',
                'ld_s05_app', 'ld_s05_migrator'
            )
              AND rolname NOT IN (v_schema_pair.app_role, v_schema_pair.migrator_role)
        LOOP
            IF has_schema_privilege(v_other_role, v_schema_pair.schema_name, 'USAGE') THEN
                RAISE EXCEPTION 'FAIL: Cross-service role % has USAGE on schema %',
                    v_other_role, v_schema_pair.schema_name;
            END IF;
        END LOOP;

        IF to_regclass(format('%I.flyway_schema_history', v_schema_pair.schema_name)) IS NOT NULL THEN
            EXECUTE format(
                'SELECT count(*) FILTER (WHERE NOT success), count(*) FILTER (WHERE success) FROM %I.flyway_schema_history',
                v_schema_pair.schema_name
            ) INTO v_failed_migrations, v_success_migrations;

            IF v_failed_migrations <> 0 THEN
                RAISE EXCEPTION 'FAIL: %.flyway_schema_history has % failed migrations',
                    v_schema_pair.schema_name, v_failed_migrations;
            END IF;
            IF v_success_migrations < 1 THEN
                RAISE EXCEPTION 'FAIL: %.flyway_schema_history has 0 successful migrations',
                    v_schema_pair.schema_name;
            END IF;
        END IF;
    END LOOP;

    -- Canonical S01 operator group-role authorization verification (when V4 table exists)
    IF to_regclass('identity.operator_principals') IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ld_s01_provisioner') THEN
            RAISE EXCEPTION 'FAIL: identity.operator_principals exists but ld_s01_provisioner role is missing';
        END IF;

        FOR v_op IN
            SELECT p.db_login_name, p.status, r.rolcanlogin, r.rolsuper, r.rolbypassrls,
                   r.rolcreaterole, r.rolcreatedb, r.rolreplication
            FROM identity.operator_principals p
            LEFT JOIN pg_roles r ON r.rolname = p.db_login_name
        LOOP
            IF v_op.status = 'ACTIVE' THEN
                IF v_op.rolcanlogin IS NULL OR NOT v_op.rolcanlogin THEN
                    RAISE EXCEPTION 'FAIL: ACTIVE operator % missing or NOLOGIN', v_op.db_login_name;
                END IF;
                IF v_op.rolsuper OR v_op.rolbypassrls OR v_op.rolcreaterole OR v_op.rolcreatedb OR v_op.rolreplication THEN
                    RAISE EXCEPTION 'FAIL: ACTIVE operator % holds prohibited flags', v_op.db_login_name;
                END IF;
                IF NOT pg_has_role(v_op.db_login_name, 'ld_s01_provisioner', 'member') THEN
                    RAISE EXCEPTION 'FAIL: ACTIVE operator % lacks ld_s01_provisioner membership', v_op.db_login_name;
                END IF;
                IF NOT has_database_privilege(v_op.db_login_name, 'livingdocs', 'CONNECT') THEN
                    RAISE EXCEPTION 'FAIL: ACTIVE operator % lacks effective CONNECT on livingdocs via group membership', v_op.db_login_name;
                END IF;
            ELSIF v_op.status = 'REVOKED' AND v_op.rolcanlogin IS NOT NULL THEN
                IF v_op.rolcanlogin THEN
                    RAISE EXCEPTION 'FAIL: REVOKED operator % still has LOGIN enabled', v_op.db_login_name;
                END IF;
                IF pg_has_role(v_op.db_login_name, 'ld_s01_provisioner', 'member') THEN
                    RAISE EXCEPTION 'FAIL: REVOKED operator % still member of ld_s01_provisioner', v_op.db_login_name;
                END IF;
                IF has_database_privilege(v_op.db_login_name, 'livingdocs', 'CONNECT') THEN
                    RAISE EXCEPTION 'FAIL: REVOKED operator % still holds CONNECT on livingdocs', v_op.db_login_name;
                END IF;
            END IF;
        END LOOP;

        -- Ensure no active ld_operator_% login exists outside ACTIVE operator_principals
        FOR v_op_login IN
            SELECT rolname
            FROM pg_roles
            WHERE rolname LIKE 'ld_operator_%' AND rolcanlogin
        LOOP
            IF NOT EXISTS (
                SELECT 1 FROM identity.operator_principals
                WHERE db_login_name = v_op_login.rolname AND status = 'ACTIVE'
            ) THEN
                RAISE EXCEPTION 'FAIL: Active login % is not ACTIVE in identity.operator_principals', v_op_login.rolname;
            END IF;
        END LOOP;
    END IF;

    RAISE NOTICE 'PASS: livingdocs schema ownership, cross-schema isolation, Flyway history, and operator policies verified';
END
$livingdocs_checks$;

\connect livingdocs_ai

DO $ai_db_checks$
DECLARE
    v_owner TEXT;
    v_ext_version TEXT;
    v_failed_migrations BIGINT;
    v_other_role TEXT;
BEGIN
    SELECT pg_get_userbyid(nspowner)
    INTO v_owner
    FROM pg_namespace
    WHERE nspname = 'ai';

    IF v_owner IS NULL THEN
        RAISE EXCEPTION 'FAIL: Schema ai missing in livingdocs_ai';
    END IF;
    IF v_owner <> 'ld_s05_migrator' THEN
        RAISE EXCEPTION 'FAIL: Schema ai owner expected ld_s05_migrator, got %', v_owner;
    END IF;

    IF NOT has_schema_privilege('ld_s05_app', 'ai', 'USAGE') THEN
        RAISE EXCEPTION 'FAIL: ld_s05_app lacks USAGE on ai';
    END IF;
    IF has_schema_privilege('ld_s05_app', 'ai', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: ld_s05_app unexpectedly has CREATE on ai';
    END IF;
    IF has_schema_privilege('ld_s05_app', 'public', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: ld_s05_app unexpectedly has CREATE on livingdocs_ai.public';
    END IF;
    IF has_schema_privilege('public', 'public', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: PUBLIC unexpectedly has CREATE on livingdocs_ai.public';
    END IF;
    IF has_database_privilege('ld_s05_app', 'livingdocs_ai', 'CREATE') THEN
        RAISE EXCEPTION 'FAIL: ld_s05_app unexpectedly has CREATE on database livingdocs_ai';
    END IF;

    FOR v_other_role IN
        SELECT rolname
        FROM pg_roles
        WHERE rolname IN (
            'ld_s01_app', 'ld_s01_migrator',
            'ld_s02_app', 'ld_s02_migrator',
            'ld_s03_app', 'ld_s03_migrator',
            'ld_s04_app', 'ld_s04_migrator'
        )
    LOOP
        IF has_schema_privilege(v_other_role, 'ai', 'USAGE') THEN
            RAISE EXCEPTION 'FAIL: Non-S05 role % has USAGE on ai schema', v_other_role;
        END IF;
    END LOOP;

    SELECT extversion INTO v_ext_version
    FROM pg_extension
    WHERE extname = 'vector';

    IF v_ext_version IS NULL THEN
        RAISE EXCEPTION 'FAIL: pgvector extension is not installed in livingdocs_ai';
    END IF;
    IF v_ext_version <> '0.8.7' THEN
        RAISE EXCEPTION 'FAIL: pgvector version expected 0.8.7, got %', v_ext_version;
    END IF;

    IF to_regclass('ai.flyway_schema_history') IS NOT NULL THEN
        SELECT count(*) FILTER (WHERE NOT success) INTO v_failed_migrations
        FROM ai.flyway_schema_history;
        IF v_failed_migrations <> 0 THEN
            RAISE EXCEPTION 'FAIL: ai.flyway_schema_history has % failed migrations', v_failed_migrations;
        END IF;
    END IF;

    RAISE NOTICE 'PASS: livingdocs_ai ownership, least privilege, and pgvector 0.8.7 verified';
END
$ai_db_checks$;
