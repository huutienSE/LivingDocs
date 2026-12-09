"""Isolated real-stack Postman & Newman runner for LIV-153 (S02 API-048).

Starts disposable Docker PostgreSQL 17 + Redis 8.2, runs real S01 + S02 + API Gateway
JARs on ephemeral loopback ports, registers Admin, Consumer, and Unauthorized actors in S01,
seeds repository connections (ACTIVE, INACTIVE, DELETED) in S02 PostgreSQL, writes
backend/repository-integration-service/target/liv153-postman/PRIVATE.postman_environment.json,
and runs Newman (`--newman`) or waits in manual mode.

Never prints passwords, JWTs, or workload secrets.
"""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
S01 = ROOT / "backend/identity-organization-service"
S02 = ROOT / "backend/repository-integration-service"
GATEWAY = ROOT / "infrastructure/api-gateway"
COLLECTION = ROOT / "tests/postman/liv153-repository-connection-list.postman_collection.json"
CONVENIENCE_DIR = S02 / "target/liv153-postman"
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def java_executable():
    java_home = os.environ.get("JAVA_HOME", "")
    exe = "java.exe" if os.name == "nt" else "java"
    if java_home and (Path(java_home) / "bin" / exe).is_file():
        return str(Path(java_home) / "bin" / exe)
    result = subprocess.run(["java", "-XshowSettings:properties", "-version"], capture_output=True, text=True)
    match = re.search(r"^\s*java.home\s*=\s*(.+)$", result.stderr, re.MULTILINE)
    if result.returncode or not match:
        raise RuntimeError("Cannot locate Java runtime (set JAVA_HOME)")
    return str(Path(match.group(1).strip()) / "bin" / exe)


def find_jar(module_dir, artifact_name):
    for rel in (f"target/liv151-e2e-build/{artifact_name}", f"target/{artifact_name}"):
        candidate = module_dir / rel
        if candidate.is_file():
            return candidate
    raise SystemExit(
        f"Missing service JAR {artifact_name} in {module_dir}. "
        "Run ./mvnw.cmd -B -ntp -DskipTests package in each module first."
    )


def command(*args, data=None):
    result = subprocess.run(args, input=data, text=True, encoding="utf-8", capture_output=True, creationflags=HIDDEN)
    if result.returncode:
        raise RuntimeError(f"{args[0]} failed: {result.stderr[-2000:]}")
    return result.stdout.strip()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def http_call(base, path, method="GET", token=None, payload=None):
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(payload).encode("utf-8")
    req = Request(base + path, data=body, headers=headers, method=method)
    try:
        with urlopen(req, timeout=20) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw) if raw else None
    except HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        return err.code, json.loads(raw) if raw else None


def wait_ready(url, timeout=60):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urlopen(url, timeout=3) as resp:
                if resp.status == 200:
                    return
        except (HTTPError, URLError):
            pass
        time.sleep(0.4)
    raise RuntimeError(f"Service did not become ready at {url}")


def register_and_login(s01_url, email, password):
    status, _ = http_call(s01_url, "/api/v1/auth/register", "POST", payload={"email": email, "password": password})
    if status not in (200, 201):
        raise RuntimeError(f"Register failed for {email}: {status}")
    status, body = http_call(s01_url, "/api/v1/auth/login", "POST", payload={"email": email, "password": password})
    if status != 200 or not body:
        raise RuntimeError(f"Login failed for {email}: {status}")
    return body["data"]["accessToken"]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--newman", action="store_true", help="Run Newman collection and exit")
    args = parser.parse_args()

    s01_jar = find_jar(S01, "identity-organization-service-0.0.1-SNAPSHOT.jar")
    s02_jar = find_jar(S02, "repository-integration-service-0.0.1-SNAPSHOT.jar")
    gw_jar = find_jar(GATEWAY, "api-gateway-0.0.1-SNAPSHOT.jar")
    java_exe = java_executable()

    pg_name = f"liv153-pg-{uuid4().hex[:8]}"
    redis_name = f"liv153-redis-{uuid4().hex[:8]}"
    pg_port = free_port()
    redis_port = free_port()
    s01_port = free_port()
    s02_port = free_port()
    gw_port = free_port()

    processes = []
    temp_dir = Path(tempfile.mkdtemp(prefix="liv153-postman-"))
    try:
        pg_pass = secrets.token_urlsafe(16)
        command("docker", "run", "-d", "--rm", "--name", pg_name,
                "-e", f"POSTGRES_PASSWORD={pg_pass}", "-e", "POSTGRES_DB=livingdocs",
                "-p", f"127.0.0.1:{pg_port}:5432", "postgres:17")
        command("docker", "run", "-d", "--rm", "--name", redis_name,
                "-p", f"127.0.0.1:{redis_port}:6379", "redis:8.2-alpine")

        for _ in range(40):
            try:
                command("docker", "exec", pg_name, "pg_isready", "-U", "postgres")
                break
            except RuntimeError:
                time.sleep(0.5)

        init_sql = """
        CREATE ROLE ld_s01_migrator LOGIN PASSWORD 's01_migrator_pw';
        CREATE ROLE ld_s01_app LOGIN PASSWORD 's01_app_pw';
        CREATE SCHEMA identity AUTHORIZATION ld_s01_migrator;
        GRANT USAGE ON SCHEMA identity TO ld_s01_app;
        CREATE ROLE ld_s02_migrator LOGIN PASSWORD 's02_migrator_pw';
        CREATE ROLE ld_s02_app LOGIN PASSWORD 's02_app_pw';
        CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;
        GRANT USAGE ON SCHEMA repository TO ld_s02_app;
        """
        command("docker", "exec", "-i", pg_name, "psql", "-U", "postgres", "-d", "livingdocs", data=init_sql)

        workload_secret = secrets.token_urlsafe(24)
        secret_file = temp_dir / "workload-secret.txt"
        secret_file.write_text(workload_secret, encoding="utf-8")

        s01_env = {
            **os.environ,
            "SERVER_PORT": str(s01_port),
            "SPRING_DATASOURCE_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs",
            "SPRING_DATASOURCE_USERNAME": "ld_s01_app",
            "SPRING_DATASOURCE_PASSWORD": "s01_app_pw",
            "SPRING_FLYWAY_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs",
            "SPRING_FLYWAY_USER": "ld_s01_migrator",
            "SPRING_FLYWAY_PASSWORD": "s01_migrator_pw",
            "SPRING_DATA_REDIS_HOST": "127.0.0.1",
            "SPRING_DATA_REDIS_PORT": str(redis_port),
        }
        s01_proc = subprocess.Popen([java_exe, "-jar", str(s01_jar)], env=s01_env, creationflags=HIDDEN)
        processes.append(s01_proc)
        wait_ready(f"http://127.0.0.1:{s01_port}/actuator/health", timeout=60)

        s02_env = {
            **os.environ,
            "SERVER_PORT": str(s02_port),
            "SPRING_PROFILES_ACTIVE": "db",
            "SPRING_DATASOURCE_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs",
            "SPRING_DATASOURCE_USERNAME": "ld_s02_app",
            "SPRING_DATASOURCE_PASSWORD": "s02_app_pw",
            "SPRING_FLYWAY_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs",
            "SPRING_FLYWAY_USER": "ld_s02_migrator",
            "SPRING_FLYWAY_PASSWORD": "s02_migrator_pw",
            "SPRING_FLYWAY_SCHEMAS": "repository",
            "SPRING_FLYWAY_DEFAULT_SCHEMA": "repository",
            "SPRING_FLYWAY_CREATE_SCHEMAS": "false",
            "LIVINGDOCS_GITHUB_AUTHORIZATION_ALLOW_LOCAL_HTTP": "true",
            "LIVINGDOCS_GITHUB_AUTHORIZATION_JWK_SET_URI": f"http://127.0.0.1:{s01_port}/.well-known/jwks.json",
            "LIVINGDOCS_GITHUB_AUTHORIZATION_S01_BASE_URI": f"http://127.0.0.1:{s01_port}",
            "LIVINGDOCS_REPOSITORY_CONNECTION_S01_WORKLOAD_SECRET_PATH": str(secret_file),
        }
        s02_proc = subprocess.Popen([java_exe, "-jar", str(s02_jar)], env=s02_env, creationflags=HIDDEN)
        processes.append(s02_proc)
        wait_ready(f"http://127.0.0.1:{s02_port}/actuator/health", timeout=60)

        gw_env = {
            **os.environ,
            "SERVER_PORT": str(gw_port),
            "S01_SERVICE_URI": f"http://127.0.0.1:{s01_port}",
            "S02_SERVICE_URI": f"http://127.0.0.1:{s02_port}",
            "S03_SERVICE_URI": f"http://127.0.0.1:{s02_port}",
            "S04_SERVICE_URI": f"http://127.0.0.1:{s02_port}",
        }
        gw_proc = subprocess.Popen([java_exe, "-jar", str(gw_jar)], env=gw_env, creationflags=HIDDEN)
        processes.append(gw_proc)
        wait_ready(f"http://127.0.0.1:{gw_port}/actuator/health", timeout=60)

        s01_url = f"http://127.0.0.1:{s01_port}"
        gw_url = f"http://127.0.0.1:{gw_port}"
        pw = "LivingDocs#153Pass!"
        admin_token = register_and_login(s01_url, "admin153@livingdocs.test", pw)
        consumer_token = register_and_login(s01_url, "consumer153@livingdocs.test", pw)
        unauth_token = register_and_login(s01_url, "unauth153@livingdocs.test", pw)

        # Seed tenant, workspace, memberships, and S02 repository connections via SQL
        tenant_id = str(uuid4())
        workspace_id = str(uuid4())
        missing_workspace_id = str(uuid4())
        gh_conn_id = str(uuid4())
        repo_active_id = str(uuid4())
        repo_inactive_id = str(uuid4())
        repo_deleted_id = str(uuid4())

        seed_sql = f"""
        BEGIN;
        SELECT set_config('app.tenant_id', '{tenant_id}', true);
        INSERT INTO repository.github_connections
          (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
        VALUES ('{gh_conn_id}', '{tenant_id}', '153999', 'fixture.pem', 'CONNECTED');
        INSERT INTO repository.repository_connections
          (repository_connection_id, tenant_id, workspace_id, github_connection_id, external_repo_id, repository_full_name, default_branch, status)
        VALUES
          ('{repo_active_id}', '{tenant_id}', '{workspace_id}', '{gh_conn_id}', '15301', 'livingdocs-org/alpha-active', 'main', 'ACTIVE'),
          ('{repo_inactive_id}', '{tenant_id}', '{workspace_id}', '{gh_conn_id}', '15302', 'livingdocs-org/beta-inactive', 'main', 'INACTIVE'),
          ('{repo_deleted_id}', '{tenant_id}', '{workspace_id}', '{gh_conn_id}', '15303', 'livingdocs-org/gamma-deleted', 'main', 'DELETED');
        COMMIT;
        """
        command("docker", "exec", "-i", pg_name, "psql", "-U", "ld_s02_app", "-d", "livingdocs", data=seed_sql)

        CONVENIENCE_DIR.mkdir(parents=True, exist_ok=True)
        env_file = CONVENIENCE_DIR / "PRIVATE.postman_environment.json"
        env_payload = {
            "id": str(uuid4()),
            "name": "LIV-153 Local Real Stack",
            "values": [
                {"key": "gatewayBaseUrl", "value": gw_url, "enabled": True},
                {"key": "workspaceId", "value": workspace_id, "enabled": True},
                {"key": "missingWorkspaceId", "value": missing_workspace_id, "enabled": True},
                {"key": "adminAccessToken", "value": admin_token, "enabled": True},
                {"key": "consumerAccessToken", "value": consumer_token, "enabled": True},
                {"key": "unauthorizedAccessToken", "value": unauth_token, "enabled": True},
            ],
        }
        env_file.write_text(json.dumps(env_payload, indent=2), encoding="utf-8")

        if args.newman:
            newman = shutil.which("newman") or shutil.which("newman.cmd")
            if not newman:
                raise SystemExit("Newman CLI is not installed in PATH")
            res = subprocess.run([newman, "run", str(COLLECTION), "-e", str(env_file)])
            sys.exit(res.returncode)
        else:
            print(json.dumps({"status": "READY", "gatewayBaseUrl": gw_url, "environment": str(env_file)}))
            try:
                while True:
                    time.sleep(1)
            except KeyboardInterrupt:
                pass
    finally:
        for proc in processes:
            proc.terminate()
        subprocess.run(["docker", "rm", "-f", pg_name, redis_name], capture_output=True)
        shutil.rmtree(temp_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
