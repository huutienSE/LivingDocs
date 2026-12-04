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
OPERATOR_CONNECT = ("ld_operator_flow1_a", "ld_operator_flow1_b", "ld_operator_flow1_c")
PASSWORD_ENV = {
    "ld_s03_app": "FLOW2_S03_DB_PASSWORD",
    "ld_s03_migrator": "FLOW2_S03_FLYWAY_PASSWORD",
    "ld_s05_app": "FLOW2_S05_APP_PASSWORD",
    "ld_s05_migrator": "FLOW2_S05_MIGRATOR_PASSWORD",
}
PRIVATE_CONFIG = {}


def sql_string(value):
    if "\x00" in value:
        raise ValueError("NUL is not allowed in a password")
    return "'" + value.replace("'", "''") + "'"


def psql(container, admin, database, sql):
    result = subprocess.run(
        ["docker", "exec", "-i", container, "psql", "-U", admin, "-d", database,
         "-X", "-A", "-t", "-v", "ON_ERROR_STOP=1"],
        input=sql, text=True, capture_output=True, check=False,
    )
    if result.returncode:
        # psql stderr may contain SQL context; never print it when SQL carries a password.
        raise RuntimeError(f"psql failed in database {database}; exit={result.returncode}")
    return result.stdout.strip()


def docker_bytes(args, data=None):
    result = subprocess.run(["docker", "exec", "-i", *args], input=data,
                            capture_output=True, check=False)
    if result.returncode:
        raise RuntimeError(f"Docker PostgreSQL command failed; exit={result.returncode}")
    return result.stdout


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
    manifest = json.loads((target / "manifest.json").read_text())
    names = manifest["databases"]
    if "postgres" not in names:
        raise RuntimeError("Backup does not contain postgres database")
    for filename, expected in manifest["sha256"].items():
        data = (target / filename).read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise RuntimeError(f"Backup checksum mismatch: {filename}")
    present = psql(container, admin, "postgres",
                   "SELECT datname FROM pg_database WHERE datallowconn "
                   "AND datname NOT LIKE 'template%' ORDER BY datname;").splitlines()
    if present != ["postgres"]:
        raise RuntimeError("Restore target must contain only postgres database")
    source = (target / "globals.sql").read_text()
    lines = [line for line in source.splitlines()
             if not (line.startswith(f"CREATE ROLE {admin};")
                     or line.startswith(f"ALTER ROLE {admin} "))]
    if len(source.splitlines()) - len(lines) != 2:
        raise RuntimeError("Bootstrap admin conflict cannot be resolved safely")
    docker_bytes([container, "psql", "-U", admin, "-d", "postgres", "-X", "-q",
                  "-v", "ON_ERROR_STOP=1"], ("\n".join(lines) + "\n").encode())
    for index, name in enumerate(names):
        data = (target / f"db-{index}.full.dump").read_bytes()
        args = [container, "pg_restore", "-U", admin, "--exit-on-error"]
        if name != "postgres":
            args += ["--create"]
        docker_bytes(args + ["-d", "postgres"], data)
    print(f"Restore PASS: {len(names)} databases and globals; compare data before cutover")


def one(container, admin, database, sql):
    return psql(container, admin, database, sql).splitlines()[-1]


def role_state(container, admin, name):
    value = psql(container, admin, "postgres",
                 f"SELECT rolcanlogin,rolsuper,rolbypassrls,rolcreaterole,rolcreatedb "
                 f"FROM pg_roles WHERE rolname={sql_string(name)};")
    if not value:
        return None
    if value != "t|f|f|f|f":
        raise RuntimeError(f"Unexpected privileges or disabled login for {name}: {value}")
    if name.startswith("ld_s05_"):
        memberships = psql(container, admin, "postgres",
                           "SELECT count(*) FROM pg_auth_members WHERE "
                           f"member=(SELECT oid FROM pg_roles WHERE rolname={sql_string(name)});")
        if memberships != "0":
            raise RuntimeError(f"Unexpected role membership for {name}")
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--container", default="livingdocs-postgres-1")
    parser.add_argument("--admin-user", default="livingdocs_admin")
    parser.add_argument("--env-file", help="private Compose .env; parsed, never executed")
    parser.add_argument("--apply", action="store_true", help="create missing foundations")
    parser.add_argument("--backup-dir", help="new private directory for globals and all user DBs")
    parser.add_argument("--restore-dir", help="restore into an empty candidate server")
    parser.add_argument("--candidate-env-out", help="write private Docker env for an isolated restore")
    args = parser.parse_args()
    local_config = {}
    if args.env_file:
        with open(args.env_file, encoding="utf-8") as source:
            for line in source:
                if "=" not in line or line.lstrip().startswith("#"):
                    continue
                key, value = line.strip().split("=", 1)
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

    existing = {role: role_state(args.container, args.admin_user, role) for role in ROLE_NAMES}
    intelligence_owner = schema_owner(args.container, args.admin_user, "livingdocs", "intelligence")
    if intelligence_owner and intelligence_owner != "ld_s03_migrator":
        raise RuntimeError("Unexpected intelligence schema owner")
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
        vector_version = psql(args.container, args.admin_user, "livingdocs_ai",
                              "SELECT extversion FROM pg_extension WHERE extname='vector';")
        if vector_version and vector_version != "0.8.7":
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

    # Preserve only approved Flow 1 service logins and the three named, active
    # operator logins. Do not enable or grant a disabled operator.
    grants = [role for role in FLOW1_CONNECT
              if role_state(args.container, args.admin_user, role)]
    for role in OPERATOR_CONNECT:
        if role_state(args.container, args.admin_user, role):
            grants.append(role)
    psql(args.container, args.admin_user, "postgres",
         "GRANT CONNECT ON DATABASE livingdocs TO " + ",".join(grants) + "; "
         "REVOKE CONNECT ON DATABASE livingdocs FROM PUBLIC;")
    if one(args.container, args.admin_user, "livingdocs_ai",
           "SELECT extversion FROM pg_extension WHERE extname='vector';") != "0.8.7":
        raise RuntimeError("vector extension verification failed")
    print("Flow 2 database foundation applied; existing credentials unchanged")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        sys.exit(1)
