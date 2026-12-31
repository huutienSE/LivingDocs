"""Exercise SQL migrations and a logical restore on a new, networkless fixture only."""
import argparse
import hashlib
import json
import re
import os
from pathlib import Path
import subprocess as sp
import time
from core_release import ROOT, preflight, require, run

IMAGE = "pgvector/pgvector@sha256:b513c48566e4777cd3370451400000c78eda6a08131d68f4c31d4a76f27bd8fd"
SCHEMAS = ("identity", "repository", "intelligence", "document", "ai")
ROLES = ("ld_s01_bootstrap", "ld_s01_http_writer", "ld_s01_platform_provision_writer",
         "ld_s01_provisioner", "ld_s05_queue_definer", "ld_s05_index_worker", "ld_s05_execution_worker")


FLYWAY = "redgate/flyway@sha256:e0631903e07f70a9e4fa841919ff41770f67d78675180d913fc9c7c05d5f8edf"


def flyway(cid, directory, schema, role, db, action):
    print(action, schema, flush=True)
    sp.run(["docker", "run", "--rm", "--platform=linux/amd64", "--memory=512m",
            "--network", "container:"+cid, "-v", f"{directory}:/flyway/sql:ro",
            FLYWAY, "-url=jdbc:postgresql://127.0.0.1:5432/"+db, "-user="+role,
            "-schemas="+schema, "-cleanDisabled=true", "-connectRetries=2", action],
           check=True, timeout=100)


def smoke_images(cid, out):
    """Run one service at a time against restored synthetic data, never the host DB."""
    import tempfile
    import secrets
    from core_release import validate, verify_archive, SERVICES
    verify_archive(out)
    manifest = json.loads((out/"manifest.json").read_text())
    validate(manifest)
    require(manifest["revision"] == run("git", "rev-parse", "HEAD"), "Revision mismatch")
    images = manifest["images"]
    client = images["ai-service"]["id"]
    script = """
import sys,time,urllib.request
for _ in range(65):
    try:
        if urllib.request.urlopen(sys.argv[1],timeout=2).status==200:
            sys.exit(0)
    except OSError:
        pass
    time.sleep(1)
sys.exit(1)
"""
    failures = []
    for i, (schema, name) in enumerate(zip(SCHEMAS, list(SERVICES)[2:]), 1):
        preflight()
        helpers = []
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            try:
                args = ["docker", "run", "--rm", "-d", "--network", "container:"+cid,
                        "--memory", "768m", "--log-driver", "local"]
                env = {
                    "SPRING_PROFILES_ACTIVE": "db", "SERVER_PORT": str(8080+i),
                    "MANAGEMENT_SERVER_PORT": "9100", "MANAGEMENT_SERVER_ADDRESS": "127.0.0.1",
                    "DB_URL": "jdbc:postgresql://127.0.0.1:5432/restored",
                    "DB_SCHEMA": schema, "DB_USERNAME": f"ld_s0{i}_app", "DB_PASSWORD": "fixture",
                    "FLYWAY_USERNAME": f"ld_s0{i}_migrator", "FLYWAY_PASSWORD": "fixture",
                    "JWT_ISSUER_URI": "urn:livingdocs:s01", "JWT_AUDIENCE": "livingdocs-api",
                    "JWT_JWK_SET_URI": "http://127.0.0.1:8081/.well-known/jwks.json",
                    "JAVA_TOOL_OPTIONS": "-XX:ActiveProcessorCount=2 -XX:MaxRAMPercentage=55",
                }
                if schema == "identity":
                    key = str(path/"key")
                    sp.run(["openssl", "genpkey", "-algorithm", "RSA", "-out", key,
                            "-pkeyopt", "rsa_keygen_bits:2048"], check=True, stderr=sp.DEVNULL)
                    run("openssl", "pkey", "-in", key, "-pubout", "-out", str(path/"pub"))
                    (path/"pepper").write_text(secrets.token_hex(32))
                    helpers.append(run("docker", "run", "--rm", "-d", "--network", "container:"+cid,
                                       "--tmpfs", "/data", "redis:8.2-alpine", "redis-server",
                                       "--bind", "127.0.0.1", "--save", ""))
                    # Keep the fixture directory owner-only and match the JVM user to its UID.
                    args.extend(["--user", str(os.getuid()), "-v", f"{path}:/fixture:ro"])
                    env.update(JWT_PRIVATE_KEY_PATH="/fixture/key", JWT_PUBLIC_KEY_PATH="/fixture/pub",
                               LOGIN_RATE_LIMIT_PEPPER_PATH="/fixture/pepper",
                               S01_SESSION_COOKIE_SECURE="false", S01_SESSION_ALLOWED_ORIGINS="http://localhost:3000")
                if schema == "ai":
                    env = {"S05_INDEX_ENABLED": "false", "S05_EXECUTION_ENABLED": "false"}
                for k, v in env.items():
                    args.extend(["-e", k+"="+v])
                service = run(*args, images[name]["id"])
                helpers.append(service)
                capture = sp.Popen(["docker", "logs", "-f", service], stdout=sp.PIPE, stderr=sp.STDOUT)
                url = "http://127.0.0.1:" + ("8000/health" if schema == "ai" else "9100/actuator/health")
                check = sp.Popen(["docker", "run", "--rm", "--network", "container:"+cid,
                                  client, "python", "-c", script, url])
                if check.wait() != 0:
                    failures.append(name)
                    capture.terminate()
                    logs = capture.communicate()[0]
                    causes = re.findall(rb"Caused by: ([a-zA-Z0-9.]+)", logs)
                    print("FAILED", name, causes[-3:], flush=True)
                else:
                    capture.terminate()
                    capture.communicate()
                    print("PASS service health", name, flush=True)
            finally:
                for helper in reversed(helpers):
                    sp.run(["docker", "stop", "-t", "8", helper], stdout=sp.DEVNULL)
    require(not failures, "Service readiness failed: "+str(failures))


def verify(out):
    preflight()
    cid = run("docker", "run", "-d", "--rm", "--network", "none", "--memory=768m",
              "--tmpfs", "/var/lib/postgresql/data:size=512m", "--label", "io.livingdocs.fixture=restore",
              "-e", "POSTGRES_HOST_AUTH_METHOD=trust", IMAGE, "-c", "listen_addresses=127.0.0.1")
    require(re.fullmatch("[a-f0-9]{64}", cid), "Invalid fixture ID")

    def execute(*args, data=b""):
        return sp.check_output(["docker", "exec", "-i", cid, *args], input=data, timeout=90)

    def sql(query, db="fixture"):
        require(db in {"postgres", "fixture", "restored"}, "Invalid fixture database")
        return execute("psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", db,
                       data=("SET client_min_messages=warning;\n"+query).encode()).decode().strip()

    try:
        state = json.loads(run("docker", "inspect", cid))[0]
        require(state["HostConfig"]["NetworkMode"] == "none" and
                all(m["Type"] == "tmpfs" for m in state["Mounts"]), "Fixture must be isolated")
        for _ in range(60):
            if run("docker", "exec", cid, "cat", "/proc/1/comm") == "postgres":
                if sp.call(["docker", "exec", cid, "pg_isready", "-U", "postgres"],
                           stdout=sp.DEVNULL) == 0:
                    break
            time.sleep(1)
        else:
            raise RuntimeError("Fixture startup timed out")
        sql("CREATE DATABASE fixture; CREATE DATABASE restored;", "postgres")
        for role in ROLES:
            sql(f"CREATE ROLE {role} NOLOGIN;")
        sql("CREATE EXTENSION vector;")
        paths = sorted((ROOT/"backend").glob("*/src/main/resources/db/migration"))
        paths = [next(d for d in paths if d.parents[4].name.startswith(key))
                 for key in ("identity", "repository", "source", "document")] + [ROOT/"ai-service/migrations"]
        for i, (schema, directory) in enumerate(zip(SCHEMAS, paths), 1):
            role = f"ld_s0{i}_migrator"
            sql(f"CREATE ROLE {role} LOGIN; CREATE ROLE ld_s0{i}_app LOGIN; "
                f"CREATE SCHEMA {schema} AUTHORIZATION {role};")
            if schema == "identity":
                for file in ("http-writer-role.sql", "platform-provisioning-writer-role.sql"):
                    sql((ROOT/"infrastructure/database/roles"/file).read_text())
            if schema == "ai":
                sql(f"GRANT ld_s05_queue_definer TO {role};")
            flyway(cid, directory, schema, role, "fixture", "migrate")
        sql("INSERT INTO ai.document_indexes (tenant_id,workspace_id,repository_id,document_id,desired_generation) "
            "SELECT gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),n "
            "FROM generate_series(1,3) n;")
        probe = """SELECT count(*), md5(string_agg(row_to_json(i)::text,',' ORDER BY desired_generation))
                       FROM ai.document_indexes i;

                   SELECT count(*) FROM pg_class WHERE relrowsecurity;
                   SELECT count(*) FROM pg_policies;
                   SELECT extversion FROM pg_extension WHERE extname='vector';"""
        for s in SCHEMAS:
            probe += (f"SELECT '{s}',max(version::int),count(*),"
                      f"md5(string_agg(checksum::text,',' ORDER BY installed_rank)) "
                      f"FROM {s}.flyway_schema_history WHERE success;")
        before = sql(probe)
        require(before.startswith("3|"), "Synthetic data missing")
        dump = execute("pg_dump", "-U", "postgres", "-Fc", "fixture")
        started = time.monotonic()
        execute("pg_restore", "--exit-on-error", "--single-transaction", "-U", "postgres",
                "-d", "restored", data=dump)
        require(before == sql(probe, "restored"), "Restore mismatch")
        elapsed = time.monotonic()-started
        for i, (schema, directory) in enumerate(zip(SCHEMAS, paths), 1):
            flyway(cid, directory, schema, f"ld_s0{i}_migrator", "restored", "validate")
        print("PASS SQL and fixture fingerprint", hashlib.sha256(dump).hexdigest(), len(dump),
              "restore seconds", round(elapsed, 2))
        print([line.split("|")[:3] for line in before.splitlines()[-5:]])
        if out:
            smoke_images(cid, out)
    finally:
        run("docker", "stop", "-t", "15", cid)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--images", type=Path)
    args = parser.parse_args()
    if args.apply:
        verify(args.images)
    else:
        print("Dry run. --apply uses an ephemeral pgvector fixture without network access.")
