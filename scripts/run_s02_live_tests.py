#!/usr/bin/env python3
"""Run the two real GitHub tests using a fresh DB and an existing real test binding.

Only the selected binding metadata is copied. The source database and .env are not
modified. Requires Python 3, Docker, Java 21 and the existing S02 .env/private key.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.parse import urlsplit
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / "backend" / "repository-integration-service"


def command(args, *, input_text=None, env=None, log=None):
    if log:
        with log.open("w", encoding="utf-8") as output:
            result = subprocess.run(args, cwd=MODULE, env=env, stdout=output,
                                    stderr=subprocess.STDOUT, check=False)
        if result.returncode:
            raise RuntimeError(f"Maven failed. Read {log}")
        return ""
    result = subprocess.run(args, input=input_text, text=True, encoding="utf-8",
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
    if result.returncode:
        # Do not echo arbitrary subprocess output: it can contain private configuration.
        raise RuntimeError(f"{args[0]} operation failed (exit {result.returncode})")
    return result.stdout.strip()


def settings():
    values = dict(os.environ)
    for line in (MODULE / ".env").read_text(encoding="utf-8-sig").splitlines():
        if line.strip() and not line.lstrip().startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip()
    required = ["DB_URL", "DB_SCHEMA", "DB_USERNAME", "DB_PASSWORD", "FLYWAY_USERNAME", "FLYWAY_PASSWORD",
                "LIVINGDOCS_SOURCE_GITHUB_CLIENTID", "LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY",
                "LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES", "LIV122_TEST_TENANT_ID", "LIV122_TEST_WORKSPACE_ID",
                "LIV122_TEST_OTHER_WORKSPACE_ID", "LIV122_TEST_CONNECTION_ID", "LIV122_TEST_REF", "LIV122_TEST_EXPECTED_SHA"]
    missing = [key for key in required if not values.get(key)]
    if missing:
        raise RuntimeError("Missing .env values: " + ", ".join(missing))
    for key in ["LIV122_TEST_TENANT_ID", "LIV122_TEST_WORKSPACE_ID", "LIV122_TEST_OTHER_WORKSPACE_ID", "LIV122_TEST_CONNECTION_ID"]:
        values[key] = str(uuid.UUID(values[key]))
    if values["LIV122_TEST_WORKSPACE_ID"] == values["LIV122_TEST_OTHER_WORKSPACE_ID"]:
        raise RuntimeError("The two workspace IDs must differ")
    if not re.fullmatch(r"[0-9a-fA-F]{40}", values["LIV122_TEST_EXPECTED_SHA"]):
        raise RuntimeError("LIV122_TEST_EXPECTED_SHA must be the current full branch HEAD")
    if (values["DB_SCHEMA"], values["DB_USERNAME"], values["FLYWAY_USERNAME"]) != ("repository", "ld_s02_app", "ld_s02_migrator"):
        raise RuntimeError("Use the documented S02 schema and least-privilege roles")
    if not Path(values["LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY"]).is_dir():
        raise RuntimeError("GitHub private key directory does not exist on this computer")
    return values


def source_server(container, suffix):
    original = json.loads(command(["docker", "inspect", container]))[0]
    if original["State"]["Running"]:
        return container, None
    mounts = [m for m in original["Mounts"] if m["Destination"] == "/var/lib/postgresql/data" and m["Type"] == "volume"]
    if len(mounts) != 1:
        raise RuntimeError("Start the source PostgreSQL container first; automatic proxy requires a named PGDATA volume")
    volume = mounts[0]["Name"]
    running = command(["docker", "ps", "--filter", f"volume={volume}", "--format", "{{.Names}}"] ).splitlines()
    if len(running) == 1:
        return running[0], None
    if running:
        raise RuntimeError("Multiple running containers share the source data volume")
    if json.loads(command(["docker", "inspect", container]))[0]["State"]["Running"]:
        return container, None
    proxy = f"livingdocs-live-source-{suffix}"
    command(["docker", "run", "--detach", "--rm", "--name", proxy, "--publish", "127.0.0.1::5432",
             "--mount", f"type=volume,source={volume},target=/var/lib/postgresql/data", original["Image"]])
    return proxy, proxy


def psql(container, database, sql, variables=None):
    args = ["docker", "exec", "-i", container, "psql", "-X", "-qAt", "-U", "postgres", "-d", database, "-v", "ON_ERROR_STOP=1"]
    for key, value in (variables or {}).items():
        args += ["-v", f"{key}={value}"]
    return command(args, input_text=sql)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-container", default="livingdocs-postgres-1")
    parser.add_argument("--keep-database", action="store_true", help="Keep only the newly created test DB for inspection")
    parser.add_argument("--verify", action="store_true", help="After the two live tests, run the full Maven verify gate on the same isolated DB")
    options = parser.parse_args()
    values = settings()
    suffix = uuid.uuid4().hex[:12]
    database = "s02_live_" + suffix
    output = MODULE / "target" / ("live-demo-" + suffix)
    output.mkdir(parents=True)
    container = proxy = None
    created = False
    try:
        command(["docker", "info", "--format", "{{.ServerVersion}}"])
        container, proxy = source_server(options.source_container, suffix)
        for attempt in range(30):
            try:
                command(["docker", "exec", container, "pg_isready", "-U", "postgres"])
                break
            except RuntimeError:
                if attempt == 29:
                    raise RuntimeError("PostgreSQL did not become ready") from None
                time.sleep(1)
        source_database = urlsplit(values["DB_URL"].removeprefix("jdbc:")).path.lstrip("/")
        binding = psql(container, source_database, """
            SELECT json_build_object('tenant',r.tenant_id,'workspace',r.workspace_id,'repository',r.repository_connection_id,
              'github',g.github_connection_id,'installation',g.external_installation_ref,'external',r.external_repo_id,
              'credential',g.credential_ref,'githubStatus',g.status,'defaultBranch',r.default_branch,'ref',b.ref_name)
            FROM repository.repository_connections r JOIN repository.github_connections g
              ON g.tenant_id=r.tenant_id AND g.github_connection_id=r.github_connection_id
            JOIN repository.tracked_branches b ON b.tenant_id=r.tenant_id AND b.repository_connection_id=r.repository_connection_id
            WHERE r.tenant_id=:'tenant'::uuid AND r.workspace_id=:'workspace'::uuid AND r.repository_connection_id=:'connection'::uuid
              AND r.status='ACTIVE' AND b.active AND b.ref_name=:'ref';
            """, {"tenant": values["LIV122_TEST_TENANT_ID"], "workspace": values["LIV122_TEST_WORKSPACE_ID"],
                   "connection": values["LIV122_TEST_CONNECTION_ID"], "ref": values["LIV122_TEST_REF"]})
        if not binding:
            raise RuntimeError("Active test connection/tracked ref not found in source DB; check LIV122_TEST_* values")
        item = json.loads(binding)
        if item["githubStatus"] not in values["LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES"].split(","):
            raise RuntimeError("GitHub connection is not in a configured ready status")
        port = command(["docker", "port", container, "5432"]).splitlines()[0].rsplit(":", 1)[-1]
        if not port.isdigit():
            raise RuntimeError("Source PostgreSQL has no published host port")
        psql(container, "postgres", f'CREATE DATABASE "{database}";')
        created = True
        psql(container, database, "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator; GRANT USAGE ON SCHEMA repository TO ld_s02_app;")
        values["DB_URL"] = f"jdbc:postgresql://127.0.0.1:{port}/{database}"
        values["SPRING_PROFILES_ACTIVE"] = "db"
        wrapper = str(MODULE / ("mvnw.cmd" if os.name == "nt" else "mvnw"))
        common = [wrapper, "-B", "-ntp", f"-Dlivingdocs.build.directory={output}"]
        print("Preparing a fresh test DB with the normal Flyway migrator role...", flush=True)
        command(common + ["-Dtest=RepositoryIntegrationServiceApplicationTests", "test"], env=values, log=output / "bootstrap.log")
        psql(container, database, """
            BEGIN; SET LOCAL ROLE ld_s02_app;
            SELECT set_config('app.tenant_id',:'tenant',true);
            WITH x AS (SELECT :'fixture'::jsonb b)
            INSERT INTO repository.github_connections(github_connection_id,tenant_id,external_installation_ref,credential_ref,status)
              SELECT (b->>'github')::uuid,(b->>'tenant')::uuid,b->>'installation',b->>'credential',b->>'githubStatus' FROM x;
            WITH x AS (SELECT :'fixture'::jsonb b)
            INSERT INTO repository.repository_connections(repository_connection_id,tenant_id,workspace_id,github_connection_id,external_repo_id,default_branch,status)
              SELECT (b->>'repository')::uuid,(b->>'tenant')::uuid,(b->>'workspace')::uuid,(b->>'github')::uuid,b->>'external',b->>'defaultBranch','ACTIVE' FROM x;
            WITH x AS (SELECT :'fixture'::jsonb b)
            INSERT INTO repository.tracked_branches(tenant_id,repository_connection_id,ref_name,active)
              SELECT (b->>'tenant')::uuid,(b->>'repository')::uuid,b->>'ref',true FROM x;
            COMMIT;
            """, {"tenant": item["tenant"], "fixture": binding})
        print("Running exactly two real GitHub tests (no source DB mutation)...", flush=True)
        command(common + ["-Dlivingdocs.github.live=true", "-Dtest=GitHubLiveIntegrationTests", "test"], env=values, log=output / "live.log")
        report = ET.parse(output / "surefire-reports" / "TEST-com.livingdocs.service.GitHubLiveIntegrationTests.xml").getroot()
        actual = {key: int(report.get(key, "0")) for key in ("tests", "failures", "errors", "skipped")}
        if actual != {"tests": 2, "failures": 0, "errors": 0, "skipped": 0}:
            raise RuntimeError(f"Live tests did not execute both cases: {actual}")
        print("LIVE PASS: 2 tests, 0 failures, 0 errors, 0 skips", flush=True)
        print("Ref:", values["LIV122_TEST_REF"], "Expected HEAD:", values["LIV122_TEST_EXPECTED_SHA"], flush=True)
        print("Reports:", output / "surefire-reports", flush=True)
        if options.verify:
            print("Running the full Maven verify gate with live tests enabled...", flush=True)
            command(common + ["-Dlivingdocs.github.live=true", "-DreuseForks=false", "verify"],
                    env=values, log=output / "verify.log")
            reports = list((output / "surefire-reports").glob("TEST-*.xml"))
            totals = {key: 0 for key in ("tests", "failures", "errors", "skipped")}
            for path in reports:
                suite = ET.parse(path).getroot()
                for key in totals:
                    totals[key] += int(suite.get(key, "0"))
            if not reports or totals["failures"] or totals["errors"] or totals["skipped"]:
                raise RuntimeError(f"Full verify did not pass cleanly: {totals}")
            print(f"FULL VERIFY PASS: {totals['tests']} tests, 0 failures, 0 errors, 0 skips", flush=True)
    finally:
        try:
            if created and not options.keep_database:
                if not re.fullmatch(r"s02_live_[0-9a-f]{12}", database):
                    raise RuntimeError("Refusing to drop an unexpected database name")
                psql(container, "postgres", f'DROP DATABASE "{database}" WITH (FORCE);')
            elif created:
                print("Kept isolated test DB:", database, flush=True)
        finally:
            if proxy:
                command(["docker", "stop", proxy])


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError) as failure:
        print(f"ERROR: {failure}", file=sys.stderr)
        sys.exit(1)
