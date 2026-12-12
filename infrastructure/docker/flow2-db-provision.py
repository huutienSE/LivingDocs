#!/usr/bin/env python3
"""Provision Flow 2 database foundations through Docker psql (Python 3.10+).

No application tables or Flyway migrations are created here. Passwords come
from private environment variables or an interactive hidden prompt.
"""

import argparse
import getpass
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path


ROLE_NAMES = ("ld_s03_app", "ld_s03_migrator", "ld_s05_app", "ld_s05_migrator")
FLOW1_CONNECT = (
    "ld_s01_app", "ld_s01_migrator", "ld_s02_app", "ld_s02_migrator",
    "ld_s03_app", "ld_s03_migrator", "ld_s04_app", "ld_s04_migrator",
)
# Canonical S01 NOLOGIN privilege groups; active operators/bootstrap logins
# inherit CONNECT through membership granted by S01 DBA scripts.
S01_GROUP_CONNECT = ("ld_s01_provisioner", "ld_s01_bootstrap")
REQUIRED_VECTOR_VERSION = "0.8.7"
PSQL_TIMEOUT_SECONDS = 60
DUMP_TIMEOUT_SECONDS = 600
PASSWORD_ENV = {
    "ld_s03_app": "FLOW2_S03_DB_PASSWORD",
    "ld_s03_migrator": "FLOW2_S03_FLYWAY_PASSWORD",
    "ld_s05_app": "FLOW2_S05_APP_PASSWORD",
    "ld_s05_migrator": "FLOW2_S05_MIGRATOR_PASSWORD",
    "ld_s05_index_worker": "FLOW2_S05_INDEX_WORKER_PASSWORD",
    "ld_s05_execution_worker": "FLOW2_S05_EXECUTION_WORKER_PASSWORD",
}
PRIVATE_CONFIG = {}


def sql_string(value):
    if "\x00" in value:
        raise ValueError("NUL is not allowed in a password")
    return "'" + value.replace("'", "''") + "'"


def psql(container, admin, database, sql, timeout=PSQL_TIMEOUT_SECONDS):
    result = subprocess.run(
        ["docker", "exec", "-i", container, "psql", "-U", admin, "-d", database,
         "-X", "-A", "-t", "-v", "ON_ERROR_STOP=1"],
        input=sql, text=True, capture_output=True, check=False, timeout=timeout,
    )
    if result.returncode:
        # psql stderr may contain SQL context; never print it when SQL carries a password.
        raise RuntimeError(f"psql failed in database {database}; exit={result.returncode}")
    return result.stdout.strip()


def docker_bytes(args, data=None, timeout=DUMP_TIMEOUT_SECONDS):
    result = subprocess.run(["docker", "exec", "-i", *args], input=data,
                            capture_output=True, check=False, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"Docker PostgreSQL command failed; exit={result.returncode}")
    return result.stdout


def safe_backup_file(target, filename):
    if Path(filename).name != filename or filename in ("", ".", ".."):
        raise RuntimeError(f"Unsafe backup filename in manifest: {filename}")
    candidate = (target / filename).resolve()
    if candidate.parent != target:
        raise RuntimeError(f"Manifest path escapes backup directory: {filename}")
    return candidate


def backup(container, admin, directory):
    target = Path(directory).expanduser().resolve()
    if target.exists() and any(target.iterdir()):
        raise RuntimeError("Backup directory is not empty; refusing overwrite")
    target.mkdir(mode=0o700, parents=True, exist_ok=True)
    target.chmod(0o700)
    names = psql(container, admin, "postgres",
                 "SELECT datname FROM pg_database WHERE datallowconn "
                 "AND datname NOT LIKE 'template%' ORDER BY datname;").splitlines()
    if not names or "postgres" not in names:
        raise RuntimeError("Unexpected database inventory")
    payloads = {"globals.sql": docker_bytes([container, "pg_dumpall", "-U", admin,
                                               "--globals-only"])}
    manifest = {"databases": names, "sha256": {}}
    for index, name in enumerate(names):
        payloads[f"db-{index}.full.dump"] = docker_bytes(
            [container, "pg_dump", "-U", admin, "-Fc", "-d", name])
    for filename, data in payloads.items():
        path = target / filename
        path.write_bytes(data)
        path.chmod(0o600)
        manifest["sha256"][filename] = hashlib.sha256(data).hexdigest()
        if filename.endswith(".dump"):
            docker_bytes([container, "pg_restore", "-l"], data)
    path = target / "manifest.json"
    path.write_text(json.dumps(manifest, indent=2) + "\n")
    path.chmod(0o600)
    print(f"Backup PASS: {len(names)} databases, globals, integrity checks")


def restore(container, admin, directory):
    target = Path(directory).expanduser().resolve()
    manifest = json.loads((target / "manifest.json").read_text(encoding="utf-8"))
    names = manifest["databases"]
    if not isinstance(names, list) or "postgres" not in names:
        raise RuntimeError("Backup does not contain postgres database")
    expected_files = {"globals.sql"} | {f"db-{index}.full.dump" for index in range(len(names))}
    if set(manifest.get("sha256", {}).keys()) != expected_files:
        raise RuntimeError("Backup manifest sha256 entries do not match expected archives")
    for filename, expected in manifest["sha256"].items():
        data = safe_backup_file(target, filename).read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise RuntimeError(f"Backup checksum mismatch: {filename}")
    present = psql(container, admin, "postgres",
                   "SELECT datname FROM pg_database WHERE datallowconn "
                   "AND datname NOT LIKE 'template%' ORDER BY datname;").splitlines()
    if present != ["postgres"]:
        raise RuntimeError("Restore target must contain only postgres database")
    if "livingdocs_ai" in names:
        verify_pgvector_available(container, admin)
    source = (target / "globals.sql").read_text(encoding="utf-8")
    lines = [line for line in source.splitlines()
             if not (line.startswith(f"CREATE ROLE {admin};")
                     or line.startswith(f"ALTER ROLE {admin} "))]
    if len(source.splitlines()) - len(lines) != 2:
        raise RuntimeError("Bootstrap admin conflict cannot be resolved safely")
    docker_bytes([container, "psql", "-U", admin, "-d", "postgres", "-X", "-q",
                  "-v", "ON_ERROR_STOP=1"], ("\n".join(lines) + "\n").encode("utf-8"))
    for index, name in enumerate(names):
        data = safe_backup_file(target, f"db-{index}.full.dump").read_bytes()
        args = [container, "pg_restore", "-U", admin, "--exit-on-error"]
        if name != "postgres":
            args += ["--create"]
        docker_bytes(args + ["-d", "postgres"], data)
    print(f"Restore PASS: {len(names)} databases and globals; compare data before cutover")


def one(container, admin, database, sql):
    return psql(container, admin, database, sql).splitlines()[-1]


def verify_pgvector_available(container, admin):
    available = psql(
        container, admin, "postgres",
        "SELECT default_version FROM pg_available_extensions WHERE name='vector';",
    )
    if available != REQUIRED_VECTOR_VERSION:
        raise RuntimeError(
            f"Required pgvector extension {REQUIRED_VECTOR_VERSION} is unavailable "
            f"(found: {available or 'missing'})"
        )


def role_state(container, admin, name):
    value = psql(container, admin, "postgres",
                 "SELECT rolcanlogin,rolsuper,rolbypassrls,rolcreaterole,rolcreatedb,rolreplication "
                 f"FROM pg_roles WHERE rolname={sql_string(name)};")
    if not value:
        return None
    if value != "t|f|f|f|f|f":
        raise RuntimeError(f"Unexpected privileges or disabled login for {name}: {value}")
    if name.startswith("ld_s03_") or name.startswith("ld_s05_"):
        memberships = psql(container, admin, "postgres",
                           "SELECT count(*) FROM pg_auth_members WHERE "
                           f"member=(SELECT oid FROM pg_roles WHERE rolname={sql_string(name)});")
        if memberships != "0":
            try:
                bootstrap_membership = (name == "ld_s05_migrator" and memberships == "1"
                    and psql(container, admin, "postgres", """
                        SELECT pg_get_userbyid(roleid), inherit_option, set_option, admin_option
                        FROM pg_auth_members WHERE member = 'ld_s05_migrator'::regrole
                        """) == "ld_s05_queue_definer|f|t|f")
            except RuntimeError:
                bootstrap_membership = False
            if not bootstrap_membership:
                raise RuntimeError(f"Unexpected role membership for {name}")
    return value


def group_role_state(container, admin, name):
    value = psql(container, admin, "postgres",
                 "SELECT rolcanlogin,rolsuper,rolbypassrls,rolcreaterole,rolcreatedb,rolreplication "
                 f"FROM pg_roles WHERE rolname={sql_string(name)};")
    if not value:
        return None
    if value != "f|f|f|f|f|f":
        raise RuntimeError(f"Unexpected privileges on group role {name}: {value}")
    return value


def schema_owner(container, admin, database, schema):
    return psql(container, admin, database,
                "SELECT pg_get_userbyid(nspowner) FROM pg_namespace "
                f"WHERE nspname={sql_string(schema)};")


def password_for(role):
    value = os.environ.get(PASSWORD_ENV[role]) or PRIVATE_CONFIG.get(PASSWORD_ENV[role])
    if value is None and sys.stdin.isatty():
        value = getpass.getpass(f"New password for {role}: ")
    if not value or len(value) < 16:
        raise RuntimeError(f"New {role} requires a private password of at least 16 characters")
    return value


def provision_s05(args):
    """Provision the isolated S05 database without touching Flow 1 or S03."""
    verify_pgvector_available(args.container, args.admin_user)
    def run(database, sql):
        return psql(args.container, args.admin_user, database, sql)

    roles = ("ld_s05_app", "ld_s05_migrator", "ld_s05_index_worker")
    if args.s05_execution:
        roles += ("ld_s05_execution_worker",)
    states = {role: role_state(args.container, args.admin_user, role) for role in roles}
    queue = "ld_s05_queue_definer"
    group_present = group_role_state(args.container, args.admin_user, queue)
    if group_present and run("postgres", """
        SELECT count(*) FROM pg_auth_members
        WHERE member = 'ld_s05_queue_definer'::regrole
           OR (roleid = 'ld_s05_queue_definer'::regrole AND
               (pg_get_userbyid(member) <> 'ld_s05_migrator' OR inherit_option OR NOT set_option OR admin_option))
        """) != "0":
        raise RuntimeError("Unexpected queue definer membership")
    owner = run("postgres", "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='livingdocs_ai';")
    if owner and owner != "ld_s05_migrator":
        raise RuntimeError("Unexpected livingdocs_ai database owner")
    if owner:
        schema = schema_owner(args.container, args.admin_user, "livingdocs_ai", "ai")
        if schema and schema != "ld_s05_migrator":
            raise RuntimeError("Unexpected ai schema owner")
    print("S05 DB:", "exists" if owner else "missing")
    if not args.apply:
        return

    passwords = {role: password_for(role) for role in roles if states[role] is None}
    for role, password in passwords.items():
        run("postgres", f"CREATE ROLE {role} LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB "
            f"NOCREATEROLE NOREPLICATION PASSWORD {sql_string(password)};")
    if not group_present:
        run("postgres", "CREATE ROLE ld_s05_queue_definer NOLOGIN NOSUPERUSER NOBYPASSRLS "
            "NOCREATEDB NOCREATEROLE NOREPLICATION;")
    run("postgres", "GRANT ld_s05_queue_definer TO ld_s05_migrator WITH ADMIN FALSE, INHERIT FALSE, SET TRUE;")
    if not owner:
        run("postgres", "CREATE DATABASE livingdocs_ai OWNER ld_s05_migrator TEMPLATE template0;")
    run("livingdocs_ai", """
        BEGIN;
        REVOKE ALL ON DATABASE livingdocs_ai FROM PUBLIC;
        GRANT CONNECT ON DATABASE livingdocs_ai TO ld_s05_app, ld_s05_index_worker;
        CREATE SCHEMA IF NOT EXISTS ai AUTHORIZATION ld_s05_migrator;
        REVOKE CREATE ON SCHEMA public FROM PUBLIC;
        CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
        GRANT USAGE ON SCHEMA ai TO ld_s05_app, ld_s05_index_worker, ld_s05_queue_definer;
        COMMIT;
        """)
    if args.s05_execution:
        run("livingdocs_ai", """
            GRANT CONNECT ON DATABASE livingdocs_ai TO ld_s05_execution_worker;
            GRANT USAGE ON SCHEMA ai TO ld_s05_execution_worker;
            """)
    extension = run("livingdocs_ai", "SELECT extversion || '|' || n.nspname FROM pg_extension e "
                    "JOIN pg_namespace n ON n.oid=e.extnamespace WHERE extname='vector';")
    if extension != REQUIRED_VECTOR_VERSION + "|public":
        raise RuntimeError("Unexpected S05 vector extension")
    print("S05-only database foundation applied; existing credentials unchanged")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--container", default="livingdocs-postgres-1")
    parser.add_argument("--admin-user", default="livingdocs_admin")
    parser.add_argument("--env-file", help="private Compose .env; parsed, never executed")
    parser.add_argument("--s05-only", action="store_true", help="inspect/provision only the S05 database and roles")
    parser.add_argument("--s05-execution", action="store_true",
                        help="include the separate S05 execution worker role in --s05-only")
    parser.add_argument("--apply", action="store_true", help="create missing foundations")
    parser.add_argument("--backup-dir", help="new private directory for globals and all user DBs")
    parser.add_argument("--restore-dir", help="restore into an empty candidate server")
    parser.add_argument("--candidate-env-out", help="write private Docker env for an isolated restore")
    args = parser.parse_args()
    local_config = {}
    if args.env_file:
        with open(args.env_file, encoding="utf-8") as source:
            for line in source:
                stripped = line.rstrip("\r\n").strip()
                if "=" not in stripped or stripped.startswith("#"):
                    continue
                key, value = stripped.split("=", 1)
                key = key.strip()
                value = value.strip()
                if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
                    value = value[1:-1]
                local_config[key] = value
                if key in PASSWORD_ENV.values():
                    PRIVATE_CONFIG[key] = local_config[key]
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", args.container):
        raise RuntimeError("Invalid container name")
    if not re.fullmatch(r"[a-z_][a-z0-9_]*", args.admin_user):
        raise RuntimeError("Invalid admin user")
    if sum(bool(x) for x in (args.apply, args.backup_dir, args.restore_dir,
                             args.candidate_env_out)) > 1:
        raise RuntimeError("Choose one action at a time")
    if args.s05_execution and not args.s05_only:
        parser.error("--s05-execution requires --s05-only")
    if args.s05_only:
        if args.backup_dir or args.restore_dir or args.candidate_env_out:
            raise RuntimeError("--s05-only supports inspection and --apply")
        return provision_s05(args)
    if args.candidate_env_out:
        admin_name = local_config.get("POSTGRES_USER")
        admin_password = local_config.get("POSTGRES_PASSWORD")
        if not admin_name or not admin_password or "\n" in admin_password:
            raise RuntimeError("Private .env needs POSTGRES_USER and POSTGRES_PASSWORD")
        locale = one(args.container, admin_name, "postgres",
                     "SELECT datcollate FROM pg_database WHERE datname='livingdocs';")
        if not re.fullmatch(r"[a-zA-Z0-9_.@-]+", locale):
            raise RuntimeError("Unexpected database locale")
        output = Path(args.candidate_env_out).expanduser().resolve()
        if output.exists():
            raise RuntimeError("Candidate env already exists; refusing overwrite")
        output.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        output.write_text(f"POSTGRES_USER={admin_name}\nPOSTGRES_DB=postgres\n"
                          f"POSTGRES_PASSWORD={admin_password}\n"
                          f"POSTGRES_INITDB_ARGS=--locale={locale}\n")
        output.chmod(0o600)
        print("Private candidate env created; value not displayed")
        return
    if args.backup_dir:
        backup(args.container, args.admin_user, args.backup_dir)
        return
    if args.restore_dir:
        restore(args.container, args.admin_user, args.restore_dir)
        return

    server_version = int(one(args.container, args.admin_user, "postgres",
                             "SHOW server_version_num;"))
    if server_version < 170000:
        raise RuntimeError(f"PostgreSQL 17+ required (found server_version_num={server_version})")
    has_livingdocs = psql(args.container, args.admin_user, "postgres",
                          "SELECT 1 FROM pg_database WHERE datname='livingdocs';")
    if has_livingdocs != "1":
        raise RuntimeError("Target server is missing required 'livingdocs' database")
    verify_pgvector_available(args.container, args.admin_user)

    existing = {role: role_state(args.container, args.admin_user, role) for role in ROLE_NAMES}
    intelligence_owner = schema_owner(args.container, args.admin_user, "livingdocs", "intelligence")
    if intelligence_owner and intelligence_owner != "ld_s03_migrator":
        raise RuntimeError("Unexpected intelligence schema owner")
    if intelligence_owner and existing["ld_s03_app"]:
        s03_can_create = psql(args.container, args.admin_user, "livingdocs",
                              "SELECT has_schema_privilege('ld_s03_app','intelligence','CREATE');")
        if s03_can_create != "f":
            raise RuntimeError("S03 app unexpectedly can CREATE in intelligence schema")
    if existing["ld_s03_app"]:
        s03_public_create = psql(args.container, args.admin_user, "livingdocs",
                                 "SELECT has_schema_privilege('ld_s03_app','public','CREATE');")
        if s03_public_create != "f":
            raise RuntimeError("S03 app unexpectedly can CREATE in public schema")
    ai_db = psql(args.container, args.admin_user, "postgres",
                 "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='livingdocs_ai';")
    if ai_db and ai_db != "ld_s05_migrator":
        raise RuntimeError("Unexpected livingdocs_ai database owner")
    if ai_db:
        ai_owner = schema_owner(args.container, args.admin_user, "livingdocs_ai", "ai")
        if ai_owner and ai_owner != "ld_s05_migrator":
            raise RuntimeError("Unexpected ai schema owner")
        if ai_owner and existing["ld_s05_app"]:
            can_create = psql(args.container, args.admin_user, "livingdocs_ai",
                              "SELECT has_schema_privilege('ld_s05_app','ai','CREATE');")
            if can_create != "f":
                raise RuntimeError("S05 app unexpectedly can CREATE in ai schema")
        if existing["ld_s05_app"]:
            s05_public_create = psql(args.container, args.admin_user, "livingdocs_ai",
                                     "SELECT has_schema_privilege('ld_s05_app','public','CREATE');")
            if s05_public_create != "f":
                raise RuntimeError("S05 app unexpectedly can CREATE in public schema")
        vector_version = psql(args.container, args.admin_user, "livingdocs_ai",
                              "SELECT extversion FROM pg_extension WHERE extname='vector';")
        if vector_version and vector_version != REQUIRED_VECTOR_VERSION:
            raise RuntimeError("Unexpected vector extension version")
    print("existing roles:", ", ".join(k for k, v in existing.items() if v) or "none")
    print("intelligence schema:", intelligence_owner or "missing")
    print("livingdocs_ai database:", ai_db or "missing")
    if not args.apply:
        return

    # Acquire secrets before any mutation. Existing role passwords are never rotated.
    new_passwords = {role: password_for(role) for role, state in existing.items() if state is None}
    for role, secret in new_passwords.items():
        psql(args.container, args.admin_user, "postgres",
             f"CREATE ROLE {role} LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB "
             f"NOCREATEROLE NOREPLICATION PASSWORD {sql_string(secret)};")
    if not intelligence_owner:
        psql(args.container, args.admin_user, "livingdocs",
             "CREATE SCHEMA intelligence AUTHORIZATION ld_s03_migrator;")
    psql(args.container, args.admin_user, "livingdocs",
         "REVOKE CREATE ON SCHEMA public FROM PUBLIC; "
         "GRANT USAGE ON SCHEMA intelligence TO ld_s03_app;")
    if not ai_db:
        psql(args.container, args.admin_user, "postgres",
             "CREATE DATABASE livingdocs_ai OWNER ld_s05_migrator TEMPLATE template0 "
             "ENCODING 'UTF8';")
    if not schema_owner(args.container, args.admin_user, "livingdocs_ai", "ai"):
        psql(args.container, args.admin_user, "livingdocs_ai",
             "CREATE SCHEMA ai AUTHORIZATION ld_s05_migrator;")
    psql(args.container, args.admin_user, "livingdocs_ai",
         "CREATE EXTENSION IF NOT EXISTS vector; "
         "REVOKE CREATE ON SCHEMA public FROM PUBLIC; "
         "GRANT USAGE ON SCHEMA ai TO ld_s05_app;")
    psql(args.container, args.admin_user, "postgres",
         "REVOKE ALL ON DATABASE livingdocs_ai FROM PUBLIC; "
         "GRANT CONNECT ON DATABASE livingdocs_ai TO ld_s05_app,ld_s05_migrator;")

    # Preserve approved Flow 1 service logins and canonical S01 NOLOGIN privilege
    # groups (ld_s01_provisioner, ld_s01_bootstrap); active operators inherit CONNECT
    # via S01 group membership without hardcoding operator names or enabling revoked logins.
    grants = [role for role in FLOW1_CONNECT
              if role_state(args.container, args.admin_user, role)]
    for group_role in S01_GROUP_CONNECT:
        if group_role_state(args.container, args.admin_user, group_role):
            grants.append(group_role)
    if grants:
        psql(args.container, args.admin_user, "postgres",
             "GRANT CONNECT ON DATABASE livingdocs TO " + ",".join(grants) + "; "
             "REVOKE CONNECT ON DATABASE livingdocs FROM PUBLIC;")
    if one(args.container, args.admin_user, "livingdocs_ai",
           "SELECT extversion FROM pg_extension WHERE extname='vector';") != REQUIRED_VECTOR_VERSION:
        raise RuntimeError("vector extension verification failed")
    print("Flow 2 database foundation applied; existing credentials unchanged")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        sys.exit(1)
