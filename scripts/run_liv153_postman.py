"""Isolated real-stack Postman & Newman runner for LIV-153 (S02 API-048).

Starts disposable Docker PostgreSQL 17 + Redis 8.2, runs real S01 + S02 + API Gateway
JARs on ephemeral loopback ports, registers 7 real S01 actors, seeds S02 repository
connections (all canonical statuses, nullable metadata, DELETED, foreign tenant) and S01
tenants/workspaces/roles, creates and verifies initial repository grants through real
S01 <-> S02 HTTP calls, warms up routes, writes
backend/repository-integration-service/target/liv153-postman/PRIVATE.postman_environment.json,
and runs Newman (`--newman`) or waits in manual Postman Desktop mode.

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
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
S01 = ROOT / "backend/identity-organization-service"
S02 = ROOT / "backend/repository-integration-service"
GATEWAY = ROOT / "infrastructure/api-gateway"
COLLECTION = ROOT / "tests/postman/liv153-repository-connection-list.postman_collection.json"
TRACKED_COLLECTION = ROOT / "tests/postman/liv160-161-tracked-branches.postman_collection.json"
CONVENIENCE_DIR = S02 / "target/liv153-postman"
TRACKED_DIR = S02 / "target/liv160-161-postman"
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)

APP_ID = 153
APP_SLUG = "livingdocs-liv153"
APP_NAME = "LivingDocs LIV-153"
CLIENT_ID = "Iv1.liv153fixture"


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


def http_call(base, path, method="GET", token=None, payload=None, headers=None):
    actual = {"Accept": "application/json", **(headers or {})}
    if token:
        actual["Authorization"] = "Bearer " + token
    body = None
    if payload is not None:
        actual.setdefault("Content-Type", "application/json")
        body = json.dumps(payload).encode("utf-8")
    req = Request(base + path, data=body, headers=actual, method=method)
    try:
        with urlopen(req, timeout=20) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, resp.headers, json.loads(raw) if raw else None
    except HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            parsed = raw
        return err.code, err.headers, parsed


def wait_health(base_url, proc, label):
    for _ in range(180):
        if proc.poll() is not None:
            raise RuntimeError(f"{label} exited prematurely with code {proc.returncode}")
        try:
            st, _, body = http_call(base_url, "/actuator/health")
            if st == 200 and isinstance(body, dict) and body.get("status") == "UP":
                return
        except (URLError, OSError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"{label} did not become healthy at {base_url}")


def write_private_environment(path, document):
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(document, ensure_ascii=False, indent=2) + "\n"
    if os.name == "nt":
        path.write_text(text, encoding="utf-8")
    else:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            stream.write(text)


def summarize_newman(report_path):
    raw = json.loads(report_path.read_text(encoding="utf-8")).get("run", {})
    stats = raw.get("stats", {})
    executions = raw.get("executions", [])
    skipped = sum(
        bool(a.get("skipped"))
        for ex in executions
        for a in ex.get("assertions", [])
    )
    failures = [
        {
            "item": (f.get("source") or {}).get("name", "unknown"),
            "test": (f.get("error") or {}).get("test", ""),
            "message": (f.get("error") or {}).get("message", ""),
        }
        for f in raw.get("failures", [])
    ]
    return {
        "requestsTotal": stats.get("requests", {}).get("total", 0),
        "requestsFailed": stats.get("requests", {}).get("failed", 0),
        "assertionsTotal": stats.get("assertions", {}).get("total", 0),
        "assertionsFailed": stats.get("assertions", {}).get("failed", 0),
        "assertionsSkipped": skipped,
        "failures": failures,
    }


def main():
    description = "Real GitHub API-057/058 acceptance on isolated S01/S02/Gateway" if "--tracked-live" in sys.argv else __doc__
    parser = argparse.ArgumentParser(description=description, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--newman", action="store_true", help="Run Newman against the isolated stack and exit")
    parser.add_argument("--output-dir", type=Path, default=CONVENIENCE_DIR, help="Directory for PRIVATE.postman_environment.json & logs")
    parser.add_argument("--tracked-live", action="store_true", help="Run API-057/058 against a real GitHub App and an isolated stack")
    parser.add_argument("--source-container", default="livingdocs-postgres-1", help="Container holding the read-only live test binding")
    args = parser.parse_args()
    if args.tracked_live and args.output_dir == CONVENIENCE_DIR:
        args.output_dir = TRACKED_DIR

    collection = TRACKED_COLLECTION if args.tracked_live else COLLECTION
    live_values = live_binding = None
    source_proxy = None

    s01_jar = (S01 / "target/identity-organization-service-0.0.1-SNAPSHOT.jar") if args.tracked_live else find_jar(S01, "identity-organization-service-0.0.1-SNAPSHOT.jar")
    s02_jar = (S02 / "target/liv160-acceptance/repository-integration-service-0.0.1-SNAPSHOT.jar") if args.tracked_live else find_jar(S02, "repository-integration-service-0.0.1-SNAPSHOT.jar")
    gw_jar = (GATEWAY / "target/api-gateway-0.0.1-SNAPSHOT.jar") if args.tracked_live else find_jar(GATEWAY, "api-gateway-0.0.1-SNAPSHOT.jar")
    if not all(path.is_file() for path in (s01_jar, s02_jar, gw_jar)):
        raise RuntimeError("Build current S01, S02 and Gateway JARs before the tracked live run")
    java = java_executable()

    run_id = uuid4().hex[:10]
    out_dir = args.output_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.TemporaryDirectory(prefix="ld-liv153-")
    temp = Path(temporary.name)
    pg_password = secrets.token_hex(24)

    containers = []
    processes = []
    log_streams = []

    def sql(statement):
        return command(
            "docker", "exec", "-i", containers[0],
            "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
            "-U", "postgres", "-d", "livingdocs",
            data=statement,
        )

    try:
        if args.tracked_live:
            from run_s02_live_tests import settings, source_server, psql
            live_values = settings()
            source_container, source_proxy = source_server(args.source_container, run_id)
            source_database = urlsplit(live_values["DB_URL"].removeprefix("jdbc:")).path.lstrip("/")
            raw_binding = psql(source_container, source_database, """
                SELECT json_build_object('installation',g.external_installation_ref,
                    'external',r.external_repo_id,'credential',g.credential_ref,
                    'fullName',r.repository_full_name,'defaultBranch',r.default_branch,
                    'githubStatus',g.status)
                FROM repository.repository_connections r JOIN repository.github_connections g
                  ON g.tenant_id=r.tenant_id AND g.github_connection_id=r.github_connection_id
                WHERE r.tenant_id=:'tenant'::uuid AND r.workspace_id=:'workspace'::uuid
                  AND r.repository_connection_id=:'connection'::uuid AND r.status='ACTIVE';
                """, {"tenant": live_values["LIV122_TEST_TENANT_ID"],
                      "workspace": live_values["LIV122_TEST_WORKSPACE_ID"],
                      "connection": live_values["LIV122_TEST_CONNECTION_ID"]})
            if not raw_binding:
                raise RuntimeError("The selected real GitHub test binding is missing or inactive")
            live_binding = json.loads(raw_binding)
            if live_binding["githubStatus"] not in ("CONNECTED", "ACTIVE"):
                raise RuntimeError("The selected real GitHub installation is not connected")
            key_file = Path(live_values["LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY"]) / live_binding["credential"]
            if not key_file.is_file():
                raise RuntimeError("The selected real GitHub App key is unavailable")
            if not live_binding["external"]:
                raise RuntimeError("The selected real GitHub repository ID is missing")
            if not live_values["LIV122_TEST_REF"].startswith("refs/heads/"):
                raise RuntimeError("LIV122_TEST_REF must be an exact branch ref")

        # 1. Start disposable PostgreSQL 17 & Redis 8.2
        pg_name = f"ld-liv153-{run_id}-pg"
        redis_name = f"ld-liv153-{run_id}-redis"
        command(
            "docker", "run", "--rm", "-d", "--name", pg_name,
            "-p", "127.0.0.1::5432",
            "-e", "POSTGRES_DB=livingdocs",
            "-e", f"POSTGRES_PASSWORD={pg_password}",
            "postgres:17",
        )
        containers.append(pg_name)
        command(
            "docker", "run", "--rm", "-d", "--name", redis_name,
            "-p", "127.0.0.1::6379",
            "redis:8.2-alpine",
        )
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

        # Bootstrap database roles & schemas (NOSUPERUSER NOBYPASSRLS)
        sql((S01 / "src/test/resources/s01-test-schema.sql").read_text(encoding="utf-8"))
        sql(
            "CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "GRANT CONNECT ON DATABASE livingdocs TO ld_s02_migrator, ld_s02_app;\n"
            "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;\n"
            "GRANT USAGE ON SCHEMA repository TO ld_s02_app;\n"
        )

        # 2. Generate ephemeral RSA keys, AES-GCM keys, and BCrypt workload secrets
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

        app_key_dir = temp / "app-keys"
        app_key_dir.mkdir()
        app_pem, app_pub = app_key_dir / "liv153-app.pem", temp / "app-public.pem"
        command(java, str(key_gen_java), str(app_pem), str(app_pub))

        pepper = temp / "pepper"
        pepper.write_text(secrets.token_hex(32), encoding="ascii")

        oauth_secret_file = temp / "oauth-client-secret.txt"
        oauth_secret_file.write_text("liv153_oauth_" + secrets.token_hex(16), encoding="ascii")

        for purpose in ("state", "credential"):
            d = temp / purpose
            d.mkdir()
            (d / "v1.key").write_text(base64.b64encode(secrets.token_bytes(32)).decode("ascii"), encoding="ascii")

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
        other_tenant = str(uuid4())
        other_workspace = str(uuid4())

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
                "tenantIds": [tenant, other_tenant],
            }]),
            encoding="utf-8",
        )

        # 3. Allocate ephemeral loopback ports and launch real S01, S02, and API Gateway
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

        s02_env = base_common | {
                "DB_SCHEMA": "repository",
                "DB_USERNAME": "ld_s02_app",
                "DB_PASSWORD": "test-only",
                "FLYWAY_USERNAME": "ld_s02_migrator",
                "FLYWAY_PASSWORD": "test-only",
                "SERVER_PORT": str(s02_port),
                "LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES": "CONNECTED",
                "LIVINGDOCS_SOURCE_GITHUB_CLIENTID": live_values["LIVINGDOCS_SOURCE_GITHUB_CLIENTID"] if args.tracked_live else CLIENT_ID,
                "LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY": live_values["LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY"] if args.tracked_live else str(app_key_dir).replace("\\", "/"),
            }
        s02_props = {
                "livingdocs.source.security.service-issuer": "urn:livingdocs:s01",
                "livingdocs.source.security.service-jwks-uri": s01_base + "/.well-known/jwks.json",
                "livingdocs.source.http.allow-insecure-transport": "true",
                "livingdocs.github.authorization.allow-local-http": "true",
                "livingdocs.github.authorization.s01-base-uri": s01_base,
                "livingdocs.github.authorization.jwk-set-uri": s01_base + "/.well-known/jwks.json",
                "livingdocs.github.authorization.app-id": str(APP_ID),
                "livingdocs.github.authorization.app-slug": APP_SLUG,
                "livingdocs.github.authorization.app-name": APP_NAME,
                "livingdocs.github.authorization.client-id": CLIENT_ID,
                "livingdocs.github.authorization.app-key-reference": "liv153-app.pem",
                "livingdocs.github.authorization.browser-origin": browser_origin,
                "livingdocs.github.authorization.callback-uri": browser_origin + "/api/v1/integrations/github/authorization/callback",
                "livingdocs.github.authorization.completion-uri": browser_origin + "/settings/integrations/github/complete",
                "livingdocs.github.authorization.state-key-directory": str(temp / "state"),
                "livingdocs.github.authorization.credential-key-directory": str(temp / "credential"),
                "livingdocs.github.authorization.client-secret-path": str(oauth_secret_file),
                "livingdocs.github.authorization.cleanup-enabled": "false",
                "livingdocs.github.authorization.connect-timeout": "4s",
                "livingdocs.github.authorization.call-timeout": "8s",
                "livingdocs.repository.connection.s01-service-token-uri": s01_base + "/internal/v1/auth/service-tokens",
                "livingdocs.repository.connection.s01-evaluate-uri": s01_base + "/internal/v1/authorization/evaluate",
                "livingdocs.repository.connection.s01-workload-secret-path": str(s02_secret_file),
                "livingdocs.repository.connection.list.s01-connect-timeout": "1500ms",
                "livingdocs.repository.connection.list.s01-call-timeout": "3000ms",
            }
        s02_proc = launch("s02", s02_jar, s02_env, s02_props)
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
        for _ in range(180):
            if gw_proc.poll() is not None:
                raise RuntimeError(f"Gateway exited prematurely with code {gw_proc.returncode}")
            try:
                st, _, _ = http_call(gw_base, "/api/v1/users/me")
                if st == 401:
                    break
            except (URLError, OSError):
                pass
            time.sleep(0.5)
        else:
            raise RuntimeError("Gateway did not become ready")

        # 4. Register 7 real S01 accounts via Gateway HTTP
        def register_and_login(prefix):
            email = f"{prefix}-{run_id}@example.test"
            pwd = "Liv153-" + secrets.token_urlsafe(18) + "!9"
            st, _, reg = http_call(gw_base, "/api/v1/auth/register", "POST", payload={"email": email, "password": pwd})
            if st != 201:
                raise RuntimeError(f"Register {prefix} failed: {st} {reg}")
            st, _, login = http_call(gw_base, "/api/v1/auth/login", "POST", payload={"email": email, "password": pwd})
            if st != 200:
                raise RuntimeError(f"Login {prefix} failed: {st} {login}")
            return email, pwd, reg["data"]["identityId"], login["data"]["accessToken"]

        owner_email, owner_pwd, owner_id, owner_jwt = register_and_login("owner")
        verifier_email, verifier_pwd, verifier_id, verifier_jwt = register_and_login("verifier")
        lead_email, lead_pwd, lead_id, lead_jwt = register_and_login("lead")
        consumer_email, consumer_pwd, consumer_id, consumer_jwt = register_and_login("consumer")
        zero_email, zero_pwd, zero_id, zero_jwt = register_and_login("zerogrant")
        dyn_email, dyn_pwd, dyn_id, dyn_jwt = register_and_login("dynamic")
        non_member_email, non_member_pwd, non_member_id, non_member_jwt = register_and_login("nonmember")
        cross_email, cross_pwd, cross_id, cross_jwt = register_and_login("crosstenant")

        tm_owner, tm_verifier, tm_lead, tm_consumer, tm_zero, tm_dyn, tm_non_member, tm_cross = [str(uuid4()) for _ in range(8)]
        wm_owner, wm_lead, wm_consumer, wm_zero, wm_dyn, wm_cross = [str(uuid4()) for _ in range(6)]

        gh_conn_id = str(uuid4())
        other_gh_conn_id = str(uuid4())
        repo_alpha = str(uuid4())
        repo_beta = str(uuid4())
        repo_gamma = str(uuid4())
        repo_delta = str(uuid4())
        repo_epsilon = str(uuid4())
        repo_nullable = str(uuid4())
        repo_deleted = str(uuid4())
        repo_foreign = str(uuid4())

        # 5. Seed S02 repository connections (primary tenant + foreign tenant) and S01 org/role structure
        def quoted(value):
            return str(value).replace("'", "''")

        alpha_installation = quoted(live_binding["installation"]) if args.tracked_live else "153999"
        alpha_credential = quoted(live_binding["credential"]) if args.tracked_live else "fixture.pem"
        alpha_external = quoted(live_binding["external"]) if args.tracked_live else "15301"
        alpha_name = quoted(live_binding["fullName"] or "live-test/repository") if args.tracked_live else "livingdocs-org/01-alpha-active"
        alpha_default = quoted(live_binding["defaultBranch"] or live_values["LIV122_TEST_REF"].removeprefix("refs/heads/")) if args.tracked_live else "main"
        sql(f"""
        BEGIN;
        SELECT set_config('app.tenant_id', '{tenant}', true);
        INSERT INTO repository.github_connections
          (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
        VALUES ('{gh_conn_id}', '{tenant}', '{alpha_installation}', '{alpha_credential}', 'CONNECTED');
        INSERT INTO repository.repository_connections
          (repository_connection_id, tenant_id, workspace_id, github_connection_id,
           external_repo_id, repository_full_name, default_branch, status)
        VALUES
          ('{repo_alpha}', '{tenant}', '{workspace}', '{gh_conn_id}', '{alpha_external}', '{alpha_name}', '{alpha_default}', 'ACTIVE'),
          ('{repo_beta}', '{tenant}', '{workspace}', '{gh_conn_id}', '15302', 'livingdocs-org/02-beta-ungranted-active', 'main', 'ACTIVE'),
          ('{repo_gamma}', '{tenant}', '{workspace}', '{gh_conn_id}', '15303', 'livingdocs-org/03-gamma-inactive', 'main', 'INACTIVE'),
          ('{repo_delta}', '{tenant}', '{workspace}', '{gh_conn_id}', '15304', 'livingdocs-org/04-delta-reauth', 'main', 'REAUTHORIZATION_REQUIRED'),
          ('{repo_epsilon}', '{tenant}', '{workspace}', '{gh_conn_id}', '15305', 'livingdocs-org/05-epsilon-disconnected', 'main', 'DISCONNECTED'),
          ('{repo_nullable}', '{tenant}', '{workspace}', '{gh_conn_id}', '15306', NULL, NULL, 'ACTIVE'),
          ('{repo_deleted}', '{tenant}', '{workspace}', '{gh_conn_id}', '15307', 'livingdocs-org/00-deleted', 'main', 'DELETED');
        SELECT set_config('app.tenant_id', '{other_tenant}', true);
        INSERT INTO repository.github_connections
          (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
        VALUES ('{other_gh_conn_id}', '{other_tenant}', '153888', 'fixture.pem', 'CONNECTED');
        INSERT INTO repository.repository_connections
          (repository_connection_id, tenant_id, workspace_id, github_connection_id,
           external_repo_id, repository_full_name, default_branch, status)
        VALUES
          ('{repo_foreign}', '{other_tenant}', '{other_workspace}', '{other_gh_conn_id}', '15399', 'foreign-org/foreign-repo', 'main', 'ACTIVE');
        COMMIT;
        """)

        sql(f"""
        INSERT INTO identity.tenants(tenant_id, name) VALUES
            ('{tenant}', 'LIV-153 Tenant'),
            ('{other_tenant}', 'LIV-153 Other Tenant');
        INSERT INTO identity.tenant_memberships(membership_id, tenant_id, identity_id) VALUES
            ('{tm_owner}', '{tenant}', '{owner_id}'),
            ('{tm_verifier}', '{tenant}', '{verifier_id}'),
            ('{tm_lead}', '{tenant}', '{lead_id}'),
            ('{tm_consumer}', '{tenant}', '{consumer_id}'),
            ('{tm_zero}', '{tenant}', '{zero_id}'),
            ('{tm_dyn}', '{tenant}', '{dyn_id}'),
            ('{tm_non_member}', '{tenant}', '{non_member_id}'),
            ('{tm_cross}', '{other_tenant}', '{cross_id}');
        INSERT INTO identity.tenant_role_assignments(tenant_id, tenant_membership_id, role_code) VALUES
            ('{tenant}', '{tm_owner}', 'TENANT_OWNER'),
            ('{tenant}', '{tm_verifier}', 'TENANT_OWNER');
        INSERT INTO identity.workspaces(workspace_id, tenant_id, name) VALUES
            ('{workspace}', '{tenant}', 'LIV-153 Workspace'),
            ('{other_workspace}', '{other_tenant}', 'LIV-153 Foreign Workspace');
        INSERT INTO identity.workspace_memberships(workspace_membership_id, tenant_id, workspace_id, tenant_membership_id, identity_id) VALUES
            ('{wm_owner}', '{tenant}', '{workspace}', '{tm_owner}', '{owner_id}'),
            ('{wm_lead}', '{tenant}', '{workspace}', '{tm_lead}', '{lead_id}'),
            ('{wm_consumer}', '{tenant}', '{workspace}', '{tm_consumer}', '{consumer_id}'),
            ('{wm_zero}', '{tenant}', '{workspace}', '{tm_zero}', '{zero_id}'),
            ('{wm_dyn}', '{tenant}', '{workspace}', '{tm_dyn}', '{dyn_id}'),
            ('{wm_cross}', '{other_tenant}', '{other_workspace}', '{tm_cross}', '{cross_id}');
        INSERT INTO identity.workspace_role_assignments(tenant_id, workspace_id, workspace_membership_id, role_code) VALUES
            ('{tenant}', '{workspace}', '{wm_owner}', 'TECHNICAL_LEAD'),
            ('{tenant}', '{workspace}', '{wm_lead}', 'TECHNICAL_LEAD'),
            ('{tenant}', '{workspace}', '{wm_consumer}', 'DEVELOPER'),
            ('{tenant}', '{workspace}', '{wm_zero}', 'DEVELOPER'),
            ('{tenant}', '{workspace}', '{wm_dyn}', 'TECHNICAL_LEAD'),
            ('{other_tenant}', '{other_workspace}', '{wm_cross}', 'DEVELOPER');
        """)

        # 6. Seed verified repository grants via REAL S01 <-> S02 HTTP APIs (populates verified_binding_revision)
        def grant_and_verify(wm_id, repo_id):
            st, _, created = http_call(
                gw_base,
                f"/api/v1/tenants/{tenant}/workspaces/{workspace}/repository-grants",
                "POST",
                token=owner_jwt,
                headers={"Idempotency-Key": str(uuid4())},
                payload={
                    "workspaceMembershipId": wm_id,
                    "repositoryConnectionId": repo_id,
                    "provenance": "LIV-153 runner seed",
                },
            )
            if st != 201:
                raise RuntimeError(f"Grant create failed for {wm_id}/{repo_id}: {st} {created}")
            gid = created["data"]["grantId"]
            vst, _, verified = http_call(
                gw_base,
                f"/api/v1/tenants/{tenant}/workspaces/{workspace}/repository-grants/{gid}/verify",
                "POST",
                token=verifier_jwt,
            )
            if vst != 200 or verified["data"].get("verificationStatus") != "VERIFIED" or not verified["data"].get("effective"):
                raise RuntimeError(f"Grant verify failed for {gid}: {vst} {verified}")

        grant_and_verify(wm_owner, repo_alpha)
        grant_and_verify(wm_lead, repo_alpha)
        grant_and_verify(wm_consumer, repo_alpha)
        grant_and_verify(wm_consumer, repo_nullable)

        # 7. Mandatory warmup through Gateway (Admin + Consumer) to avoid cold-JVM 503
        warm_admin_st, _, warm_admin_body = http_call(
            gw_base,
            f"/api/v1/workspaces/{workspace}/repository-connections",
            "GET",
            token=owner_jwt,
        )
        if warm_admin_st != 200 or warm_admin_body["data"]["totalElements"] != 6:
            raise RuntimeError(f"Admin warmup expected 200 totalElements=6, got {warm_admin_st} {warm_admin_body}")

        warm_cons_st, _, warm_cons_body = http_call(
            gw_base,
            f"/api/v1/workspaces/{workspace}/repository-connections",
            "GET",
            token=consumer_jwt,
        )
        if warm_cons_st != 200 or warm_cons_body["data"]["totalElements"] != 2:
            raise RuntimeError(f"Consumer warmup expected 200 totalElements=2, got {warm_cons_st} {warm_cons_body}")

        # 8. Write PRIVATE.postman_environment.json
        values = [
            ("gatewayUrl", gw_base, "default"),
            ("directS02Url", s02_base, "default"),
            ("s01Url", s01_base, "default"),
            ("browserOrigin", browser_origin, "default"),
            ("ownerEmail", owner_email, "default"),
            ("ownerPassword", owner_pwd, "secret"),
            ("ownerToken", "", "secret"),
            ("leadEmail", lead_email, "default"),
            ("leadPassword", lead_pwd, "secret"),
            ("leadToken", "", "secret"),
            ("consumerEmail", consumer_email, "default"),
            ("consumerPassword", consumer_pwd, "secret"),
            ("consumerToken", "", "secret"),
            ("zeroGrantConsumerEmail", zero_email, "default"),
            ("zeroGrantConsumerPassword", zero_pwd, "secret"),
            ("zeroGrantConsumerToken", "", "secret"),
            ("dynamicConsumerEmail", dyn_email, "default"),
            ("dynamicConsumerPassword", dyn_pwd, "secret"),
            ("dynamicConsumerToken", "", "secret"),
            ("nonMemberEmail", non_member_email, "default"),
            ("nonMemberPassword", non_member_pwd, "secret"),
            ("nonMemberToken", "", "secret"),
            ("crossTenantEmail", cross_email, "default"),
            ("crossTenantPassword", cross_pwd, "secret"),
            ("crossTenantToken", "", "secret"),
            ("tenantId", tenant, "default"),
            ("workspaceId", workspace, "default"),
            ("missingWorkspaceId", missing_workspace, "default"),
            ("dynamicConsumerWorkspaceMembershipId", wm_dyn, "default"),
            ("repoAlphaId", repo_alpha, "default"),
            ("repoBetaId", repo_beta, "default"),
            ("repoGammaId", repo_gamma, "default"),
            ("repoNullableId", repo_nullable, "default"),
            ("runNonce", "", "default"),
            ("missing404Type", "", "default"),
            ("missing404Title", "", "default"),
            ("missing404Detail", "", "default"),
            ("dynamicGrantIdempotencyKey", "", "default"),
            ("dynamicGrantId", "", "default"),
        ]
        if args.tracked_live:
            values.extend([
                ("trackedRef", live_values["LIV122_TEST_REF"], "default"),
                ("missingRef", "refs/heads/liv160-absent-" + run_id, "default"),
            ])
        env_doc = {
            "id": str(uuid4()),
            "name": "LIV-160/161 API-057/058 real GitHub acceptance" if args.tracked_live else "LIV-153 S02 API-048 Repository Connections List (Isolated Real Stack)",
            "values": [
                {"key": k, "value": v, "type": t, "enabled": True}
                for k, v, t in values
            ],
            "_postman_variable_scope": "environment",
        }
        session_env = temp / "PRIVATE.postman_environment.json"
        convenience_env = out_dir / "PRIVATE.postman_environment.json"
        write_private_environment(session_env, env_doc)
        write_private_environment(convenience_env, env_doc)

        if args.newman:
            npx_bin = shutil.which("npx.cmd") or shutil.which("npx")
            if not npx_bin:
                raise RuntimeError("npx is required to run newman@6.2.3")
            report_path = out_dir / "newman-report.json"
            proc = subprocess.run(
                [
                    npx_bin, "--yes", "newman@6.2.3", "run", str(collection),
                    "-e", str(session_env),
                    "--reporters", "cli,json",
                    "--reporter-json-export", str(report_path),
                ],
                cwd=ROOT,
                creationflags=HIDDEN,
            )
            summary = summarize_newman(report_path) if report_path.is_file() else {}
            if args.tracked_live and proc.returncode == 0:
                audits = sql(f"SELECT count(*) FROM repository.repository_connection_audits WHERE repository_connection_id='{repo_alpha}' AND action='TRACKED_BRANCH_CONFIGURE';")
                if audits != "2":
                    raise RuntimeError(f"Expected 2 committed tracked configuration audits, found {audits}")
                read_st, _, read_body = http_call(gw_base, f"/api/v1/repositories/{repo_alpha}/tracked-branches", token=lead_jwt)
                if read_st != 200 or read_body["data"]["trackedBranches"]:
                    raise RuntimeError("Final tracked configuration was not persisted as empty")
                s02_proc.terminate()
                s02_proc.wait(timeout=15)
                s02_proc = launch("s02-restart", s02_jar, s02_env, s02_props)
                wait_health(s02_base, s02_proc, "S02 after restart")
                read_st, _, read_body = http_call(gw_base, f"/api/v1/repositories/{repo_alpha}/tracked-branches", token=lead_jwt)
                if read_st != 200 or read_body["data"]["trackedBranches"]:
                    raise RuntimeError("Tracked configuration changed across S02 restart")
            result_doc = {
                "mode": "newman",
                "collection": str(collection),
                "newmanReport": str(report_path),
                "exitCode": proc.returncode,
                "summary": summary,
            }
            (out_dir / "summary.json").write_text(json.dumps(result_doc, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(result_doc, indent=2), flush=True)
            sys.exit(proc.returncode)

        stop_path = out_dir / "STOP"
        if stop_path.exists():
            stop_path.unlink()
        manifest = {
            "status": "READY",
            "gateway": gw_base,
            "directS02": s02_base,
            "s01": s01_base,
            "collectionPath": str(collection),
            "environmentPath": str(convenience_env),
            "stopPath": str(stop_path),
            "notes": [
                f"Import {collection.name} and PRIVATE.postman_environment.json into Postman Desktop.",
                "Click Run Collection once; requests execute sequentially with no token copying.",
                "Create STOP file (or press Ctrl+C) to shut down all services and disposable Docker containers cleanly.",
            ],
        }
        (out_dir / "postman-session.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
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
        if source_proxy:
            subprocess.run(["docker", "stop", source_proxy], capture_output=True, creationflags=HIDDEN)
        temporary.cleanup()


if __name__ == "__main__":
    main()
