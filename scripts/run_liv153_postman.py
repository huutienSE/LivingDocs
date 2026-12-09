"""Isolated real-stack Postman & Newman runner for LIV-153 (S02 API-048).

Starts disposable Docker PostgreSQL 17 + Redis 8.2, runs real S01 + S02 + API Gateway
JARs on ephemeral loopback ports, registers Admin, Consumer, and Unauthorized actors in S01,
seeds S01 tenants/workspaces/roles/repository_grants and S02 repository connections
(ACTIVE, INACTIVE, DELETED), writes
backend/repository-integration-service/target/liv153-postman/PRIVATE.postman_environment.json,
and runs Newman (`--newman`) or waits in manual mode.

Never prints passwords, JWTs, or workload secrets.
"""
import argparse
import base64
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
import zipfile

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
    match = re.search(r"^\s*java\.home\s*=\s*(.+)$", result.stderr, re.MULTILINE)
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


def wait_health(base_url, proc, label):
    for _ in range(120):
        if proc.poll() is not None:
            raise RuntimeError(f"{label} exited prematurely with code {proc.returncode}")
        try:
            st, body = http_call(base_url, "/actuator/health")
            if st == 200 and isinstance(body, dict) and body.get("status") == "UP":
                return
        except (URLError, OSError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"{label} did not become healthy at {base_url}")


def write_private_environment(path, doc):
    path.write_text(json.dumps(doc, indent=2) + "\n", encoding="utf-8")
    if os.name != "nt":
        os.chmod(path, 0o600)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--newman", action="store_true", help="Run Newman collection and exit")
    args = parser.parse_args()

    s01_jar = find_jar(S01, "identity-organization-service-0.0.1-SNAPSHOT.jar")
    s02_jar = find_jar(S02, "repository-integration-service-0.0.1-SNAPSHOT.jar")
    gw_jar = find_jar(GATEWAY, "api-gateway-0.0.1-SNAPSHOT.jar")
    java = java_executable()

    run_id = uuid4().hex[:8]
    pg_name = f"liv153-pg-{run_id}"
    redis_name = f"liv153-redis-{run_id}"
    out_dir = CONVENIENCE_DIR
    out_dir.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.TemporaryDirectory(prefix="liv153-postman-")
    temp = Path(temporary.name)

    containers = []
    processes = []
    log_streams = []

    def sql(statement):
        return command(
            "docker", "exec", "-i", pg_name,
            "psql", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", "livingdocs",
            data=statement,
        )

    try:
        pg_password = secrets.token_urlsafe(16)
        command(
            "docker", "run", "--rm", "-d", "--name", pg_name,
            "-e", f"POSTGRES_PASSWORD={pg_password}",
            "-e", "POSTGRES_DB=livingdocs",
            "-p", "127.0.0.1::5432", "postgres:17",
        )
        containers.append(pg_name)
        command("docker", "run", "--rm", "-d", "--name", redis_name, "-p", "127.0.0.1::6379", "redis:8.2-alpine")
        containers.append(redis_name)

        pg_port = int(command("docker", "port", pg_name, "5432/tcp").rsplit(":", 1)[1])
        redis_port = int(command("docker", "port", redis_name, "6379/tcp").rsplit(":", 1)[1])

        for _ in range(120):
            if subprocess.run(
                ["docker", "exec", pg_name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "livingdocs"],
                capture_output=True, creationflags=HIDDEN,
            ).returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise RuntimeError("Disposable PostgreSQL did not become ready")

        for _ in range(60):
            if subprocess.run(
                ["docker", "exec", redis_name, "redis-cli", "ping"],
                capture_output=True, creationflags=HIDDEN,
            ).returncode == 0:
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("Disposable Redis did not become ready")

        sql((S01 / "src/test/resources/s01-test-schema.sql").read_text(encoding="utf-8"))
        sql(
            "CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "GRANT CONNECT ON DATABASE livingdocs TO ld_s02_migrator, ld_s02_app;\n"
            "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;\n"
            "GRANT USAGE ON SCHEMA repository TO ld_s02_app;\n"
        )

        key_gen_java = temp / "TestKeys.java"
        key_gen_java.write_text(
            '''import java.nio.file.*; import java.security.*; import java.util.*;
class TestKeys { public static void main(String[] a) throws Exception {
var g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048); var p = g.generateKeyPair();
Files.writeString(Path.of(a[0]), "-----BEGIN PRIVATE KEY-----\\n" + Base64.getMimeEncoder().encodeToString(p.getPrivate().getEncoded()) + "\\n-----END PRIVATE KEY-----\\n");
Files.writeString(Path.of(a[1]), "-----BEGIN PUBLIC KEY-----\\n" + Base64.getMimeEncoder().encodeToString(p.getPublic().getEncoded()) + "\\n-----END PUBLIC KEY-----\\n");
}}''',
            encoding="utf-8",
        )
        private_pem, public_pem = temp / "s01-private.pem", temp / "s01-public.pem"
        command(java, str(key_gen_java), str(private_pem), str(public_pem))

        pepper = temp / "pepper"
        pepper.write_text(secrets.token_hex(32), encoding="ascii")

        for purpose in ("state", "credential"):
            d = temp / purpose
            d.mkdir()
            (d / "v1.key").write_text(base64.b64encode(secrets.token_bytes(32)).decode("ascii"), encoding="ascii")

        oauth_secret_file = temp / "oauth-client-secret.txt"
        oauth_secret_file.write_text("liv153_oauth_" + secrets.token_hex(16), encoding="ascii")

        with zipfile.ZipFile(s01_jar) as archive:
            entry = next(name for name in archive.namelist() if name.startswith("BOOT-INF/lib/spring-security-crypto-"))
            crypto_jar = temp / Path(entry).name
            crypto_jar.write_bytes(archive.read(entry))
        hasher_java = temp / "HashWorkload.java"
        hasher_java.write_text(
            '''import java.nio.file.*; import org.springframework.security.crypto.bcrypt.BCrypt;
class HashWorkload { public static void main(String[] a) throws Exception {
Files.writeString(Path.of(a[1]), BCrypt.hashpw(Files.readString(Path.of(a[0])), BCrypt.gensalt())); }}''',
            encoding="utf-8",
        )

        tenant = str(uuid4())
        workspace = str(uuid4())
        missing_workspace = str(uuid4())

        s02_secret_file = temp / "s02.secret"
        s02_hash_file = temp / "s02.hash"
        s02_secret_file.write_text(secrets.token_urlsafe(32), encoding="ascii")
        command(java, "--class-path", str(crypto_jar), str(hasher_java), str(s02_secret_file), str(s02_hash_file))

        registry = temp / "workloads.json"
        registry.write_text(
            json.dumps([{
                "id": "s02",
                "secretHash": s02_hash_file.read_text(encoding="utf-8").strip(),
                "audiences": ["livingdocs-s01-internal"],
                "operations": ["authorization:evaluate"],
                "tenantIds": [tenant],
            }]),
            encoding="utf-8",
        )

        s01_port, s02_port, gw_port, gw_mgmt_port = [free_port() for _ in range(4)]
        s01_base = f"http://127.0.0.1:{s01_port}"
        s02_base = f"http://127.0.0.1:{s02_port}"
        gw_base = f"http://127.0.0.1:{gw_port}"
        browser_origin = "https://livingdocs.local"

        def launch(name, jar_path, env_overrides, jvm_props=None):
            log_path = out_dir / f"{name}.log"
            stream = log_path.open("wb")
            log_streams.append(stream)
            cmd = [java, "-Xmx384m", "-jar", str(jar_path), "--spring.config.import="]
            for k, v in (jvm_props or {}).items():
                cmd.append(f"--{k}={v}")
            env = os.environ.copy()
            env.update(env_overrides)
            proc = subprocess.Popen(cmd, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT, creationflags=HIDDEN)
            processes.append(proc)
            return proc

        db_url = f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs"
        base_common = {
            "DB_URL": db_url,
            "SPRING_PROFILES_ACTIVE": "db",
            "REDIS_HOST": "127.0.0.1",
            "REDIS_PORT": str(redis_port),
        }

        s01_proc = launch(
            "s01",
            s01_jar,
            base_common | {
                "DB_SCHEMA": "identity",
                "DB_USERNAME": "ld_s01_app",
                "DB_PASSWORD": "test_app_password",
                "FLYWAY_USERNAME": "postgres",
                "FLYWAY_PASSWORD": pg_password,
                "SERVER_PORT": str(s01_port),
                "JWT_PRIVATE_KEY_PATH": str(private_pem),
                "JWT_PUBLIC_KEY_PATH": str(public_pem),
                "LOGIN_RATE_LIMIT_PEPPER_PATH": str(pepper),
                "S01_WORKLOAD_REGISTRY_PATH": str(registry),
                "S01_INTERNAL_ALLOW_INSECURE_TRANSPORT": "true",
                "S02_BINDING_BASE_URL": s02_base,
                "S02_BINDING_ALLOW_HTTP": "true",
                "S02_BINDING_TIMEOUT_MS": "4000",
            },
        )
        wait_health(s01_base, s01_proc, "S01")

        s02_proc = launch(
            "s02",
            s02_jar,
            base_common | {
                "DB_SCHEMA": "repository",
                "DB_USERNAME": "ld_s02_app",
                "DB_PASSWORD": "test-only",
                "FLYWAY_USERNAME": "ld_s02_migrator",
                "FLYWAY_PASSWORD": "test-only",
                "SERVER_PORT": str(s02_port),
            },
            {
                "livingdocs.source.security.service-issuer": "urn:livingdocs:s01",
                "livingdocs.source.security.service-jwks-uri": s01_base + "/.well-known/jwks.json",
                "livingdocs.source.http.allow-insecure-transport": "true",
                "livingdocs.github.authorization.allow-local-http": "true",
                "livingdocs.github.authorization.s01-base-uri": s01_base,
                "livingdocs.github.authorization.jwk-set-uri": s01_base + "/.well-known/jwks.json",
                "livingdocs.github.authorization.state-key-directory": str(temp / "state"),
                "livingdocs.github.authorization.credential-key-directory": str(temp / "credential"),
                "livingdocs.github.authorization.client-secret-path": str(oauth_secret_file),
                "livingdocs.github.authorization.cleanup-enabled": "false",
                "livingdocs.repository.connection.s01-workload-secret-path": str(s02_secret_file),
            },
        )
        wait_health(s02_base, s02_proc, "S02")

        gw_proc = launch(
            "gateway",
            gw_jar,
            {
                "SPRING_PROFILES_ACTIVE": "",
                "GATEWAY_PORT": str(gw_port),
                "GATEWAY_MANAGEMENT_PORT": str(gw_mgmt_port),
                "GATEWAY_ALLOWED_ORIGINS": browser_origin,
                "S01_SERVICE_URI": s01_base,
                "S02_SERVICE_URI": s02_base,
                "JWT_ISSUER_URI": "urn:livingdocs:s01",
                "JWT_AUDIENCE": "livingdocs-api",
                "JWT_JWK_SET_URI": s01_base + "/.well-known/jwks.json",
            },
        )
        for _ in range(120):
            if gw_proc.poll() is not None:
                raise RuntimeError(f"Gateway exited prematurely with code {gw_proc.returncode}")
            try:
                st, _ = http_call(gw_base, "/api/v1/users/me")
                if st == 401:
                    break
            except (URLError, OSError):
                pass
            time.sleep(0.5)
        else:
            raise RuntimeError("Gateway did not become ready")

        def register_and_login(prefix):
            email = f"{prefix}-{run_id}@example.test"
            pwd = "Liv153-" + secrets.token_urlsafe(18) + "!9"
            st, reg = http_call(gw_base, "/api/v1/auth/register", "POST", payload={"email": email, "password": pwd})
            if st != 201:
                raise RuntimeError(f"Register {prefix} failed: {st} {reg}")
            st, login = http_call(gw_base, "/api/v1/auth/login", "POST", payload={"email": email, "password": pwd})
            if st != 200:
                raise RuntimeError(f"Login {prefix} failed: {st} {login}")
            return reg["data"]["identityId"], login["data"]["accessToken"]

        admin_id, admin_token = register_and_login("admin153")
        consumer_id, consumer_token = register_and_login("consumer153")
        unauth_id, unauth_token = register_and_login("unauth153")

        tm_admin, tm_consumer, tm_unauth = [str(uuid4()) for _ in range(3)]
        wm_admin, wm_consumer = [str(uuid4()) for _ in range(2)]
        gh_conn_id = str(uuid4())
        repo_active_id = str(uuid4())
        repo_inactive_id = str(uuid4())
        repo_deleted_id = str(uuid4())
        grant_id = str(uuid4())

        # Seed S02 repository connections first so S01 API-038 binding callback verifies repo_active_id
        sql(f"""
        BEGIN;
        SELECT set_config('app.tenant_id', '{tenant}', true);
        INSERT INTO repository.github_connections
          (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
        VALUES ('{gh_conn_id}', '{tenant}', '153999', 'fixture.pem', 'CONNECTED');
        INSERT INTO repository.repository_connections
          (repository_connection_id, tenant_id, workspace_id, github_connection_id,
           external_repo_id, repository_full_name, default_branch, status)
        VALUES
          ('{repo_active_id}', '{tenant}', '{workspace}', '{gh_conn_id}', '15301', 'livingdocs-org/alpha-active', 'main', 'ACTIVE'),
          ('{repo_inactive_id}', '{tenant}', '{workspace}', '{gh_conn_id}', '15302', 'livingdocs-org/beta-inactive', 'main', 'INACTIVE'),
          ('{repo_deleted_id}', '{tenant}', '{workspace}', '{gh_conn_id}', '15303', 'livingdocs-org/gamma-deleted', 'main', 'DELETED');
        COMMIT;
        """)

        # Seed S01 tenant, workspace, memberships, roles, and verified repository_grant for consumer
        sql(f"""
        INSERT INTO identity.tenants(tenant_id, name) VALUES ('{tenant}', 'LIV-153 Tenant');
        INSERT INTO identity.tenant_memberships(membership_id, tenant_id, identity_id) VALUES
            ('{tm_admin}', '{tenant}', '{admin_id}'),
            ('{tm_consumer}', '{tenant}', '{consumer_id}'),
            ('{tm_unauth}', '{tenant}', '{unauth_id}');
        INSERT INTO identity.tenant_role_assignments(tenant_id, tenant_membership_id, role_code) VALUES
            ('{tenant}', '{tm_admin}', 'TENANT_OWNER');
        INSERT INTO identity.workspaces(workspace_id, tenant_id, name) VALUES
            ('{workspace}', '{tenant}', 'LIV-153 Workspace');
        INSERT INTO identity.workspace_memberships(workspace_membership_id, tenant_id, workspace_id, tenant_membership_id, identity_id) VALUES
            ('{wm_admin}', '{tenant}', '{workspace}', '{tm_admin}', '{admin_id}'),
            ('{wm_consumer}', '{tenant}', '{workspace}', '{tm_consumer}', '{consumer_id}');
        INSERT INTO identity.workspace_role_assignments(tenant_id, workspace_id, workspace_membership_id, role_code) VALUES
            ('{tenant}', '{workspace}', '{wm_admin}', 'TECHNICAL_LEAD'),
            ('{tenant}', '{workspace}', '{wm_consumer}', 'DEVELOPER');
        INSERT INTO identity.repository_grants(
            grant_id, tenant_id, workspace_id, workspace_membership_id, repository_connection_id,
            status, verification_status, verification_source, provenance, operator_identity_id, verified_at)
        VALUES (
            '{grant_id}', '{tenant}', '{workspace}', '{wm_consumer}', '{repo_active_id}',
            'ACTIVE', 'VERIFIED', 'S02', 'liv153-postman-seed', '{admin_id}', CURRENT_TIMESTAMP);
        """)

        env_doc = {
            "id": str(uuid4()),
            "name": "LIV-153 S02 API-048 Local Real Stack",
            "values": [
                {"key": "gatewayBaseUrl", "value": gw_base, "type": "default", "enabled": True},
                {"key": "workspaceId", "value": workspace, "type": "default", "enabled": True},
                {"key": "missingWorkspaceId", "value": missing_workspace, "type": "default", "enabled": True},
                {"key": "adminAccessToken", "value": admin_token, "type": "secret", "enabled": True},
                {"key": "consumerAccessToken", "value": consumer_token, "type": "secret", "enabled": True},
                {"key": "unauthorizedAccessToken", "value": unauth_token, "type": "secret", "enabled": True},
            ],
            "_postman_variable_scope": "environment",
        }
        session_env = temp / "PRIVATE.postman_environment.json"
        convenience_env = out_dir / "PRIVATE.postman_environment.json"
        write_private_environment(session_env, env_doc)
        write_private_environment(convenience_env, env_doc)

        if args.newman:
            newman_bin = shutil.which("newman") or shutil.which("newman.cmd")
            if newman_bin:
                cmd = [newman_bin, "run", str(COLLECTION), "-e", str(session_env)]
            else:
                npx_bin = shutil.which("npx.cmd") or shutil.which("npx")
                if not npx_bin:
                    raise RuntimeError("Neither newman nor npx is available in PATH")
                cmd = [npx_bin, "--yes", "newman@6.2.3", "run", str(COLLECTION), "-e", str(session_env)]
            res = subprocess.run(cmd, cwd=ROOT, creationflags=HIDDEN)
            sys.exit(res.returncode)

        stop_path = out_dir / "STOP"
        if stop_path.exists():
            stop_path.unlink()
        manifest = {
            "status": "READY",
            "gateway": gw_base,
            "directS02": s02_base,
            "s01": s01_base,
            "collectionPath": str(COLLECTION),
            "environmentPath": str(convenience_env),
            "stopPath": str(stop_path),
        }
        print(json.dumps(manifest, indent=2), flush=True)
        while not stop_path.exists():
            if any(p.poll() is not None for p in processes):
                raise RuntimeError("A service exited prematurely; inspect logs in " + str(out_dir))
            time.sleep(1)
    except KeyboardInterrupt:
        pass
    finally:
        for p in reversed(processes):
            p.terminate()
            try:
                p.wait(timeout=15)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()
        for s in log_streams:
            s.close()
        for cname in reversed(containers):
            subprocess.run(["docker", "stop", cname], capture_output=True, creationflags=HIDDEN)
        temporary.cleanup()


if __name__ == "__main__":
    main()
