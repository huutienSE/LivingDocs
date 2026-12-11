"""Isolated real-stack Postman & Newman runner for LIV-152 (S02 API-047 + Flow 1).

Starts disposable Docker PostgreSQL 17 + Redis 8.2, runs real S01 + S02 + API Gateway
JARs on ephemeral loopback ports alongside a loopback GitHub HTTP fixture server,
registers 5 real S01 identities, creates real AES-256-GCM-sealed GitHub authorization
contexts through S02's HTTP endpoints, warms up routes, and generates a ready-to-run
PRIVATE.postman_environment.json for one-click Postman Desktop or Newman execution.

Modes:
  - Manual Postman Desktop (default): writes
      backend/repository-integration-service/target/liv152-postman/PRIVATE.postman_environment.json
    and prints READY JSON manifest until STOP file is created or Ctrl+C is pressed.
  - Automated Newman (`--newman`): runs
      tests/postman/liv152-repository-connection.postman_collection.json
    and exits with Newman's exit code after cleaning up all processes/containers.

Never prints passwords, JWTs, or workload secrets.
"""
import argparse
import base64
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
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
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener, urlopen
from uuid import uuid4
import zipfile

ROOT = Path(__file__).resolve().parents[1]
S01 = ROOT / "backend/identity-organization-service"
S02 = ROOT / "backend/repository-integration-service"
GATEWAY = ROOT / "infrastructure/api-gateway"
COLLECTION = ROOT / "tests/postman/liv152-repository-connection.postman_collection.json"
CONVENIENCE_DIR = S02 / "target/liv152-postman"
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)

APP_ID = 152
APP_SLUG = "livingdocs-liv152"
APP_NAME = "LivingDocs LIV-152"
CLIENT_ID = "Iv1.liv152fixture"
INSTALL_VALID = "183597993"
INSTALL_CONFLICT = "183597994"
INSTALL_INSUFFICIENT = "183597995"
INSTALL_SUSPENDED = "183597996"
REPO_ID = "1463763176"
REPO_FULL_NAME = "livingdocs-org/livingdocs-core"
REPO_ID_ALT = "1463763177"
REPO_ALT_FULL_NAME = "livingdocs-org/livingdocs-docs"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


NO_REDIRECT_OPENER = build_opener(NoRedirect())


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
        "Run ./tests/e2e/build-flow1-fixtures.ps1 or mvn -B -ntp -DskipTests package first."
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


def http_call(base, path, method="GET", token=None, payload=None, headers=None, follow_redirects=True):
    actual = {"Accept": "application/json", **(headers or {})}
    if token:
        actual["Authorization"] = "Bearer " + token
    body = None
    if payload is not None:
        actual.setdefault("Content-Type", "application/json")
        body = json.dumps(payload).encode("utf-8")
    req = Request(base + path, data=body, headers=actual, method=method)
    opener = urlopen if follow_redirects else NO_REDIRECT_OPENER.open
    try:
        with opener(req, timeout=20) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, resp.headers, json.loads(raw) if raw else None
    except HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            parsed = raw
        return err.code, err.headers, parsed


def wait_health(base, proc, name):
    for _ in range(180):
        if proc.poll() is not None:
            raise RuntimeError(f"{name} exited prematurely with code {proc.returncode}")
        try:
            status, _, _ = http_call(base, "/actuator/health")
            if status == 200:
                return
        except (URLError, OSError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"{name} did not become healthy at {base}")


def start_github_fixture(port):
    full_perms = {
        "metadata": "read",
        "contents": "write",
        "pull_requests": "write",
        "checks": "write",
    }
    insufficient_perms = {
        "metadata": "read",
        "contents": "write",
        "pull_requests": "write",
    }
    installations = {
        INSTALL_VALID: {
            "id": int(INSTALL_VALID),
            "app_id": APP_ID,
            "app_slug": APP_SLUG,
            "repository_selection": "selected",
            "suspended_at": None,
            "account": {"id": 700152, "login": "livingdocs-org"},
            "permissions": full_perms,
        },
        INSTALL_CONFLICT: {
            "id": int(INSTALL_CONFLICT),
            "app_id": APP_ID,
            "app_slug": APP_SLUG,
            "repository_selection": "selected",
            "suspended_at": None,
            "account": {"id": 700153, "login": "livingdocs-alt"},
            "permissions": full_perms,
        },
        INSTALL_INSUFFICIENT: {
            "id": int(INSTALL_INSUFFICIENT),
            "app_id": APP_ID,
            "app_slug": APP_SLUG,
            "repository_selection": "selected",
            "suspended_at": None,
            "account": {"id": 700154, "login": "livingdocs-limited"},
            "permissions": insufficient_perms,
        },
        INSTALL_SUSPENDED: {
            "id": int(INSTALL_SUSPENDED),
            "app_id": APP_ID,
            "app_slug": APP_SLUG,
            "repository_selection": "selected",
            "suspended_at": "2026-12-01T00:00:00Z",
            "account": {"id": 700155, "login": "livingdocs-suspended"},
            "permissions": full_perms,
        },
    }

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format, *args):
            return

        def _send(self, code, obj):
            data = json.dumps(obj).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            parts = urlsplit(self.path)
            path = parts.path
            query = parse_qs(parts.query)
            if path == "/app":
                return self._send(200, {
                    "id": APP_ID,
                    "slug": APP_SLUG,
                    "name": APP_NAME,
                    "client_id": CLIENT_ID,
                    "permissions": full_perms,
                    "events": ["push", "pull_request"],
                })
            if path == "/user":
                auth = self.headers.get("Authorization", "")
                suffix = auth.rsplit("_", 1)[-1] if "_" in auth else "1"
                uid = 900100 + (abs(hash(suffix)) % 900)
                return self._send(200, {"id": uid, "login": f"liv152-user-{uid}"})
            if path == "/user/installations":
                page = int(query.get("page", ["1"])[0])
                items = list(installations.values()) if page == 1 else []
                return self._send(200, {"total_count": len(installations), "installations": items})
            match = re.fullmatch(r"/user/installations/([1-9][0-9]*)/repositories", path)
            if match:
                inst_id = match.group(1)
                page = int(query.get("page", ["1"])[0])
                if inst_id in installations and page == 1:
                    repo_id = int(REPO_ID_ALT if inst_id == INSTALL_INSUFFICIENT else REPO_ID)
                    repo_name = REPO_ALT_FULL_NAME if inst_id == INSTALL_INSUFFICIENT else REPO_FULL_NAME
                    repos = [{
                        "id": repo_id,
                        "full_name": repo_name,
                        "default_branch": "main",
                        "permissions": {"pull": True},
                    }]
                    return self._send(200, {"total_count": 1, "repositories": repos})
                return self._send(200, {"total_count": 1 if inst_id in installations else 0, "repositories": []})
            match_inst = re.fullmatch(r"/app/installations/([1-9][0-9]*)", path)
            if match_inst:
                inst = installations.get(match_inst.group(1))
                if not inst:
                    return self._send(404, {"message": "Not Found"})
                return self._send(200, inst)
            if path == "/installation/repositories":
                return self._send(200, {
                    "total_count": 1,
                    "repositories": [{
                        "id": int(REPO_ID),
                        "full_name": REPO_FULL_NAME,
                        "default_branch": "main",
                        "archived": False,
                        "disabled": False,
                    }],
                })
            return self._send(404, {"message": "Not Found"})

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length).decode("utf-8", errors="replace") if length > 0 else ""
            path = urlsplit(self.path).path
            if path == "/login/oauth/access_token":
                form = parse_qs(raw)
                code_val = form.get("code", ["default"])[0]
                token = f"ghu_liv152_{re.sub(r'[^A-Za-z0-9]', '', code_val)[:16]}_{secrets.token_hex(8)}"
                return self._send(200, {
                    "access_token": token,
                    "token_type": "bearer",
                    "scope": "",
                    "expires_in": 28800,
                })
            match_tok = re.fullmatch(r"/app/installations/([1-9][0-9]*)/access_tokens", path)
            if match_tok:
                inst_id = match_tok.group(1)
                if inst_id not in installations:
                    return self._send(404, {"message": "Not Found"})
                if inst_id == INSTALL_INSUFFICIENT:
                    return self._send(403, {"message": "The permissions requested are not granted to this installation."})
                expires = (datetime.now(timezone.utc) + timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%SZ")
                return self._send(201, {
                    "token": f"ghs_liv152_{inst_id}_{secrets.token_hex(10)}",
                    "expires_at": expires,
                    "permissions": {
                        "contents": "read",
                        "pull_requests": "read",
                        "metadata": "read",
                    },
                })
            return self._send(404, {"message": "Not Found"})

    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server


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
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--newman", action="store_true", help="Run Newman against the isolated stack and exit")
    parser.add_argument("--output-dir", type=Path, default=CONVENIENCE_DIR, help="Directory for PRIVATE.postman_environment.json & logs")
    args = parser.parse_args()

    s01_jar = find_jar(S01, "identity-organization-service-0.0.1-SNAPSHOT.jar")
    s02_jar = find_jar(S02, "repository-integration-service-0.0.1-SNAPSHOT.jar")
    gw_jar = find_jar(GATEWAY, "api-gateway-0.0.1-SNAPSHOT.jar")

    java = java_executable()
    run_id = uuid4().hex[:10]
    out_dir = args.output_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.TemporaryDirectory(prefix="ld-liv152-")
    temp = Path(temporary.name)
    pg_password = secrets.token_hex(24)

    containers = []
    processes = []
    log_streams = []
    gh_server = None

    def sql(text):
        return command(
            "docker", "exec", "-i", containers[0],
            "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
            "-U", "postgres", "-d", "livingdocs",
            data=text,
        )

    try:
        # 1. Start disposable PostgreSQL 17 & Redis 8.2
        pg_name = f"ld-liv152-{run_id}-pg"
        redis_name = f"ld-liv152-{run_id}-redis"
        command("docker", "run", "--rm", "-d", "--name", pg_name, "-p", "127.0.0.1::5432",
                "-e", "POSTGRES_DB=livingdocs", "-e", f"POSTGRES_PASSWORD={pg_password}", "postgres:17")
        containers.append(pg_name)
        command("docker", "run", "--rm", "-d", "--name", redis_name, "-p", "127.0.0.1::6379", "redis:8.2-alpine")
        containers.append(redis_name)

        pg_port = int(command("docker", "port", pg_name, "5432/tcp").rsplit(":", 1)[1])
        redis_port = int(command("docker", "port", redis_name, "6379/tcp").rsplit(":", 1)[1])

        for _ in range(120):
            if subprocess.run(["docker", "exec", pg_name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "livingdocs"],
                              capture_output=True, creationflags=HIDDEN).returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise RuntimeError("Disposable PostgreSQL did not become ready")

        for _ in range(60):
            if subprocess.run(["docker", "exec", redis_name, "redis-cli", "ping"],
                              capture_output=True, creationflags=HIDDEN).returncode == 0:
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("Disposable Redis did not become ready")

        # Bootstrap database roles & schemas
        sql((S01 / "src/test/resources/s01-test-schema.sql").read_text(encoding="utf-8"))
        sql(
            "CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only' NOSUPERUSER NOBYPASSRLS;\n"
            "GRANT CONNECT ON DATABASE livingdocs TO ld_s02_migrator, ld_s02_app;\n"
            "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;\n"
            "GRANT USAGE ON SCHEMA repository TO ld_s02_app;\n"
        )

        # 2. Generate ephemeral RSA keys (S01 JWT + GitHub App key), AES-GCM keys, workload secrets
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
        app_pem, app_pub = app_key_dir / "liv152-app.pem", temp / "app-public.pem"
        command(java, str(key_gen_java), str(app_pem), str(app_pub))

        pepper = temp / "pepper"
        pepper.write_text(secrets.token_hex(32), encoding="ascii")

        oauth_secret_file = temp / "oauth-client-secret.txt"
        oauth_secret_file.write_text("liv152_oauth_" + secrets.token_hex(16), encoding="ascii")

        for purpose in ("state", "credential"):
            d = temp / purpose
            d.mkdir()
            (d / "v1.key").write_text(base64.b64encode(secrets.token_bytes(32)).decode("ascii"), encoding="ascii")

        # Hash s02 & s04 workload secrets with BCrypt from S01 JAR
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
        other_tenant = str(uuid4())
        other_workspace = str(uuid4())

        s02_secret_file = temp / "s02.secret"
        s02_hash_file = temp / "s02.hash"
        s02_secret_file.write_text(secrets.token_urlsafe(32), encoding="ascii")
        command(java, "--class-path", str(crypto_jar), str(hasher_java), str(s02_secret_file), str(s02_hash_file))

        s04_secret_file = temp / "s04.secret"
        s04_hash_file = temp / "s04.hash"
        s04_secret_val = secrets.token_urlsafe(32)
        s04_secret_file.write_text(s04_secret_val, encoding="ascii")
        command(java, "--class-path", str(crypto_jar), str(hasher_java), str(s04_secret_file), str(s04_hash_file))

        registry = temp / "workloads.json"
        registry.write_text(
            json.dumps([
                {
                    "id": "s02",
                    "secretHash": s02_hash_file.read_text(encoding="utf-8").strip(),
                    "audiences": ["livingdocs-s01-internal"],
                    "operations": ["authorization:evaluate"],
                    "tenantIds": [tenant, other_tenant],
                },
                {
                    "id": "s04",
                    "secretHash": s04_hash_file.read_text(encoding="utf-8").strip(),
                    "audiences": ["livingdocs-s01-internal", "livingdocs-s02-internal"],
                    "operations": ["authorization:evaluate", "source:validate"],
                    "tenantIds": [tenant, other_tenant],
                },
            ]),
            encoding="utf-8",
        )

        # 3. Allocate ports and start loopback GitHub fixture
        s01_port, s02_port, gw_port, gw_mgmt_port, gh_port = [free_port() for _ in range(5)]
        s01_base = f"http://127.0.0.1:{s01_port}"
        s02_base = f"http://127.0.0.1:{s02_port}"
        gw_base = f"http://127.0.0.1:{gw_port}"
        gh_base = f"http://127.0.0.1:{gh_port}"
        browser_origin = "https://livingdocs.local"

        gh_server = start_github_fixture(gh_port)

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
                "LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES": "CONNECTED",
                "LIVINGDOCS_SOURCE_GITHUB_CLIENTID": CLIENT_ID,
                "LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY": str(app_key_dir).replace("\\", "/"),
            },
            {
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
                "livingdocs.github.authorization.app-key-reference": "liv152-app.pem",
                "livingdocs.github.authorization.api-base-uri": gh_base,
                "livingdocs.github.authorization.oauth-base-uri": gh_base,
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
                "livingdocs.repository.connection.s01-call-timeout": "4000ms",
                "livingdocs.repository.connection.github-call-timeout": "4000ms",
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
                st, _, _ = http_call(gw_base, "/api/v1/users/me")
                if st == 401:
                    break
            except (URLError, OSError):
                pass
            time.sleep(0.5)
        else:
            raise RuntimeError("Gateway did not become ready")

        # 4. Register 5 real S01 accounts over HTTP & seed Tenants/Workspaces/Memberships/Roles
        def register_and_login(prefix):
            email = f"{prefix}-{run_id}@example.test"
            pwd = "Liv152-" + secrets.token_urlsafe(18) + "!9"
            st, _, reg = http_call(gw_base, "/api/v1/auth/register", "POST", payload={"email": email, "password": pwd})
            if st != 201:
                raise RuntimeError(f"Register {prefix} failed: {st} {reg}")
            st, _, login = http_call(gw_base, "/api/v1/auth/login", "POST", payload={"email": email, "password": pwd})
            if st != 200:
                raise RuntimeError(f"Login {prefix} failed: {st} {login}")
            return email, pwd, reg["data"]["identityId"], login["data"]["accessToken"]

        owner_email, owner_pwd, owner_id, owner_jwt = register_and_login("owner")
        lead_email, lead_pwd, lead_id, lead_jwt = register_and_login("lead")
        lead2_email, lead2_pwd, lead2_id, lead2_jwt = register_and_login("lead2")
        lead3_email, lead3_pwd, lead3_id, lead3_jwt = register_and_login("lead3")
        cross_email, cross_pwd, cross_id, cross_jwt = register_and_login("crosstenant")

        tm_owner, tm_lead, tm_lead2, tm_lead3, tm_cross = [str(uuid4()) for _ in range(5)]
        wm_lead, wm_lead2, wm_lead3, wm_cross = [str(uuid4()) for _ in range(4)]

        sql(f"""
        INSERT INTO identity.tenants(tenant_id, name) VALUES
            ('{tenant}', 'LIV-152 Tenant'),
            ('{other_tenant}', 'LIV-152 Other Tenant');
        INSERT INTO identity.tenant_memberships(membership_id, tenant_id, identity_id) VALUES
            ('{tm_owner}', '{tenant}', '{owner_id}'),
            ('{tm_lead}', '{tenant}', '{lead_id}'),
            ('{tm_lead2}', '{tenant}', '{lead2_id}'),
            ('{tm_lead3}', '{tenant}', '{lead3_id}'),
            ('{tm_cross}', '{other_tenant}', '{cross_id}');
        INSERT INTO identity.tenant_role_assignments(tenant_id, tenant_membership_id, role_code) VALUES
            ('{tenant}', '{tm_owner}', 'TENANT_OWNER');
        INSERT INTO identity.workspaces(workspace_id, tenant_id, name) VALUES
            ('{workspace}', '{tenant}', 'LIV-152 Workspace'),
            ('{other_workspace}', '{other_tenant}', 'LIV-152 Foreign Workspace');
        INSERT INTO identity.workspace_memberships(workspace_membership_id, tenant_id, workspace_id, tenant_membership_id, identity_id) VALUES
            ('{wm_lead}', '{tenant}', '{workspace}', '{tm_lead}', '{lead_id}'),
            ('{wm_lead2}', '{tenant}', '{workspace}', '{tm_lead2}', '{lead2_id}'),
            ('{wm_lead3}', '{tenant}', '{workspace}', '{tm_lead3}', '{lead3_id}'),
            ('{wm_cross}', '{other_tenant}', '{other_workspace}', '{tm_cross}', '{cross_id}');
        INSERT INTO identity.workspace_role_assignments(tenant_id, workspace_id, workspace_membership_id, role_code) VALUES
            ('{tenant}', '{workspace}', '{wm_lead}', 'DEVELOPER'),
            ('{tenant}', '{workspace}', '{wm_lead}', 'TECHNICAL_LEAD'),
            ('{tenant}', '{workspace}', '{wm_lead2}', 'DEVELOPER'),
            ('{tenant}', '{workspace}', '{wm_lead2}', 'TECHNICAL_LEAD'),
            ('{tenant}', '{workspace}', '{wm_lead3}', 'DEVELOPER'),
            ('{tenant}', '{workspace}', '{wm_lead3}', 'TECHNICAL_LEAD'),
            ('{other_tenant}', '{other_workspace}', '{wm_cross}', 'DEVELOPER'),
            ('{other_tenant}', '{other_workspace}', '{wm_cross}', 'TECHNICAL_LEAD');
        """)

        # Warm up S02 JWKS + S01 authority lookup before creating the 10 contexts
        http_call(
            gw_base,
            f"/api/v1/integrations/github/authorization?workspaceId={workspace}",
            "GET",
            token=lead_jwt,
        )

        # 5. Create REAL S02 authorization contexts via real HTTP endpoints (respecting <= 3 active cap per actor)
        def create_context(jwt_token, complete=True, cancel=False, code_tag="ok"):
            st, hdrs, body = http_call(
                gw_base,
                "/api/v1/integrations/github/authorization-contexts",
                "POST",
                token=jwt_token,
                payload={"workspaceId": workspace},
                headers={"Origin": browser_origin},
            )
            if st != 201:
                raise RuntimeError(f"Create context failed: {st} {body}")
            ctx_id = body["data"]["contextId"]
            if complete:
                auth_url = body["data"]["authorizationUrl"]
                state = parse_qs(urlsplit(auth_url).query)["state"][0]
                cookies = hdrs.get_all("Set-Cookie") or []
                cookie_pair = next(c.split(";", 1)[0] for c in cookies if f"__Secure-ld-gh-{ctx_id}=" in c)
                cb_st, _, cb_body = http_call(
                    s02_base,
                    f"/api/v1/integrations/github/authorization/callback?state={state}&code=code_{code_tag}_{ctx_id[:8]}&iss=https%3A%2F%2Fgithub.com%2Flogin%2Foauth",
                    "GET",
                    headers={"Cookie": cookie_pair},
                    follow_redirects=False,
                )
                if cb_st != 303:
                    raise RuntimeError(f"Callback failed for {ctx_id}: {cb_st} {cb_body}")
            if cancel:
                del_st, _, del_body = http_call(
                    gw_base,
                    f"/api/v1/integrations/github/authorization-contexts/{ctx_id}",
                    "DELETE",
                    token=jwt_token,
                    headers={"Origin": browser_origin},
                )
                if del_st != 204:
                    raise RuntimeError(f"Cancel failed for {ctx_id}: {del_st} {del_body}")
            return ctx_id

        # Lead: 1 cancelled (does not count toward cap) + 3 active (connect1, connect2, pending)
        cancelled_ctx = create_context(lead_jwt, complete=False, cancel=True, code_tag="cancel")
        connect_ctx_1 = create_context(lead_jwt, complete=True, code_tag="conn1")
        connect_ctx_2 = create_context(lead_jwt, complete=True, code_tag="conn2")
        pending_ctx = create_context(lead_jwt, complete=False, code_tag="pend")

        # Lead2: 3 active (insufficient, suspended, conflict)
        insufficient_ctx = create_context(lead2_jwt, complete=True, code_tag="insuf")
        suspended_ctx = create_context(lead2_jwt, complete=True, code_tag="susp")
        conflict_ctx = create_context(lead2_jwt, complete=True, code_tag="conf")

        # Lead3: 3 active (staleRepo, otherUser, postRevoke)
        stale_repo_ctx = create_context(lead3_jwt, complete=True, code_tag="stale")
        other_user_ctx = create_context(lead3_jwt, complete=True, code_tag="other")
        post_revoke_ctx = create_context(lead3_jwt, complete=True, code_tag="rev")

        # Warm up API-047 & S01 evaluate path (using a benign 404 unknown context so zero mutations occur)
        warm_st, _, _ = http_call(
            gw_base,
            f"/api/v1/workspaces/{workspace}/repository-connections",
            "POST",
            token=lead_jwt,
            payload={
                "authorizationContextId": str(uuid4()),
                "installationId": INSTALL_VALID,
                "installationPage": 1,
                "githubRepositoryId": REPO_ID,
                "repositoryPage": 1,
            },
        )
        if warm_st != 404:
            raise RuntimeError(f"Warmup check expected 404, got {warm_st}")

        s04_basic = base64.b64encode(f"s04:{s04_secret_val}".encode("utf-8")).decode("ascii")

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
            ("lead2Email", lead2_email, "default"),
            ("lead2Password", lead2_pwd, "secret"),
            ("lead2Token", "", "secret"),
            ("lead3Email", lead3_email, "default"),
            ("lead3Password", lead3_pwd, "secret"),
            ("lead3Token", "", "secret"),
            ("crossTenantEmail", cross_email, "default"),
            ("crossTenantPassword", cross_pwd, "secret"),
            ("crossTenantToken", "", "secret"),
            ("tenantId", tenant, "default"),
            ("workspaceId", workspace, "default"),
            ("leadWorkspaceMembershipId", wm_lead, "default"),
            ("lead3WorkspaceMembershipId", wm_lead3, "default"),
            ("installationId", INSTALL_VALID, "default"),
            ("conflictInstallationId", INSTALL_CONFLICT, "default"),
            ("insufficientInstallationId", INSTALL_INSUFFICIENT, "default"),
            ("suspendedInstallationId", INSTALL_SUSPENDED, "default"),
            ("installationPage", "1", "default"),
            ("githubRepositoryId", REPO_ID, "default"),
            ("insufficientGithubRepositoryId", REPO_ID_ALT, "default"),
            ("repositoryPage", "1", "default"),
            ("connectContextId1", connect_ctx_1, "default"),
            ("connectContextId2", connect_ctx_2, "default"),
            ("pendingContextId", pending_ctx, "default"),
            ("cancelledContextId", cancelled_ctx, "default"),
            ("insufficientContextId", insufficient_ctx, "default"),
            ("suspendedContextId", suspended_ctx, "default"),
            ("staleRepoContextId", stale_repo_ctx, "default"),
            ("conflictContextId", conflict_ctx, "default"),
            ("otherUserContextId", other_user_ctx, "default"),
            ("postRevokeContextId", post_revoke_ctx, "default"),
            ("absentContextId", str(uuid4()), "default"),
            ("grantIdempotencyKey", str(uuid4()), "default"),
            ("s04WorkloadBasic", s04_basic, "secret"),
            ("repositoryConnectionId", "", "default"),
            ("grantId", "", "default"),
            ("s04EvalAssertion", "", "secret"),
        ]
        env_doc = {
            "id": str(uuid4()),
            "name": "LIV-152 S02 Connect GitHub Repository · Flow 1 E2E (Isolated Real Stack)",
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
                    npx_bin, "--yes", "newman@6.2.3", "run", str(COLLECTION),
                    "-e", str(session_env),
                    "--reporters", "cli,json",
                    "--reporter-json-export", str(report_path),
                ],
                cwd=ROOT,
                creationflags=HIDDEN,
            )
            summary = summarize_newman(report_path) if report_path.is_file() else {}
            result_doc = {
                "mode": "newman",
                "collection": str(COLLECTION),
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
            "collectionPath": str(COLLECTION),
            "environmentPath": str(convenience_env),
            "stopPath": str(stop_path),
            "notes": [
                "Import liv152-repository-connection.postman_collection.json and PRIVATE.postman_environment.json into Postman Desktop.",
                "Click Run Collection directly; all 00-06 folders execute sequentially with zero manual config or browser copy/paste.",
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
        if gh_server is not None:
            gh_server.shutdown()
            gh_server.server_close()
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
