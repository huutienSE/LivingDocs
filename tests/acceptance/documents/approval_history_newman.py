"""Isolated real-stack Postman & Newman runner for LIV-180 (API-124 & API-125).

Starts disposable Docker PostgreSQL 17 + Redis 8.2, bootstraps schemas, runs real
S01 + S02 + S04 + API Gateway JARs on ephemeral loopback ports, registers 6 real
S01 identities, seeds controlled SQL fixtures (tenants, grants, and 6 document
versions covering every happy/negative scenario), and serves a loopback HTTPS TLS
endpoint bridging S04 -> S01 service-tokens and S02 API-070 (/internal/v1/source/validate).

Modes:
  - Manual Postman Desktop (default): writes
      backend/document-governance-service/target/liv180-postman/PRIVATE.postman_environment.json
    and prints READY JSON manifest until STOP file is created or Ctrl+C is pressed.
  - Automated Newman (`--newman`): runs the isolated suite exported by the Postman CLI
    and exits with Newman's exit code after cleanup.

Never prints passwords, JWTs, or workload secrets.
"""
import argparse
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file

ROOT = Path(__file__).resolve().parents[3]
S01 = ROOT / "backend/identity-organization-service"
S02 = ROOT / "backend/repository-integration-service"
S04 = ROOT / "backend/document-governance-service"
GATEWAY = ROOT / "infrastructure/api-gateway"
CONVENIENCE_DIR = S04 / "target/liv180-postman"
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


def keytool_executable(java_path):
    exe = "keytool.exe" if os.name == "nt" else "keytool"
    candidate = Path(java_path).parent / exe
    if candidate.is_file():
        return str(candidate)
    found = shutil.which("keytool")
    if found:
        return found
    raise RuntimeError("Cannot locate JDK keytool executable")


def openssl_executable():
    env_val = os.environ.get("OPENSSL_BIN")
    if env_val and Path(env_val).is_file():
        return env_val
    for candidate in ("C:/msys64/ucrt64/bin/openssl.exe", shutil.which("openssl")):
        if candidate and Path(candidate).is_file():
            return str(candidate)
    raise RuntimeError("OpenSSL binary not found (set OPENSSL_BIN)")


def command(*args, data=None):
    result = subprocess.run(args, input=data, text=True, encoding="utf-8", capture_output=True, creationflags=HIDDEN)
    if result.returncode:
        raise RuntimeError(f"{args[0]} failed: {result.stderr[-2000:]}")
    return result.stdout.strip()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def request(base, path, token=None, payload=None, headers=None):
    actual = {"Accept": "application/json", **(headers or {})}
    if token:
        actual["Authorization"] = "Bearer " + token
    if payload is not None:
        actual["Content-Type"] = "application/json"
    req = Request(base + path, data=None if payload is None else json.dumps(payload).encode("utf-8"), headers=actual)
    try:
        response = urlopen(req, timeout=15)
    except HTTPError as error:
        response = error
    with response:
        body = response.read().decode("utf-8")
        return response.status, dict(response.headers), json.loads(body) if body else None


def write_private_environment(path, doc):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass


def start_tls_bridge(tls_port, s01_base, cert_file, key_file, tenant_id, workspace_id):
    """Serve HTTPS endpoints on loopback for S01 service-tokens and S02 API-070 source validation."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format, *args):
            # Never log headers/bodies that could contain tokens.
            pass

        def _send_json(self, status, content_type, body_bytes):
            self.close_connection = True
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.send_header("Content-Length", str(len(body_bytes)))
            self.end_headers()
            self.wfile.write(body_bytes)

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0") or "0")
            raw_body = self.rfile.read(length) if length > 0 else b""

            if self.path == "/internal/v1/auth/service-tokens":
                fwd_headers = {}
                for h in ("Authorization", "Content-Type", "Accept", "X-Correlation-ID"):
                    if self.headers.get(h):
                        fwd_headers[h] = self.headers.get(h)
                req = Request(s01_base + "/internal/v1/auth/service-tokens", data=raw_body, headers=fwd_headers, method="POST")
                try:
                    resp = urlopen(req, timeout=10)
                except HTTPError as err:
                    resp = err
                with resp:
                    resp_body = resp.read()
                    ct = resp.headers.get("Content-Type", "application/json")
                    self._send_json(resp.status, ct, resp_body)
                return

            if self.path == "/internal/v1/source/validate":
                auth = self.headers.get("Authorization", "")
                if not auth.startswith("Bearer ") or len(auth[7:].strip().split(".")) != 3:
                    problem = json.dumps({
                        "type": "https://livingdocs.example/problems/unauthenticated",
                        "title": "Unauthorized",
                        "status": 401,
                        "detail": "Service bearer token required.",
                        "instance": self.path,
                        "code": "UNAUTHENTICATED",
                    }).encode("utf-8")
                    self._send_json(401, "application/problem+json", problem)
                    return

                payload = json.loads(raw_body.decode("utf-8"))
                bound_sha = payload.get("boundHeadSha", "")
                if bound_sha.lower() == "b" * 40:
                    problem = json.dumps({
                        "type": "https://livingdocs.example/problems/stale-sha",
                        "title": "Conflict",
                        "status": 409,
                        "detail": "Bound source SHA no longer matches current branch head.",
                        "instance": self.path,
                        "code": "STALE_SHA",
                    }).encode("utf-8")
                    self._send_json(409, "application/problem+json", problem)
                    return

                now = datetime.now(timezone.utc)
                checked_at = (now - timedelta(seconds=1)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
                expires_at = (now + timedelta(seconds=20)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
                receipt = json.dumps({
                    "code": "SOURCE_VALIDATED",
                    "message": "Source validated",
                    "data": {
                        "validationId": str(uuid4()),
                        "validationStatus": "PASS",
                        "reason": "CURRENT",
                        "tenantId": tenant_id,
                        "workspaceId": workspace_id,
                        "repositoryConnectionId": payload["repositoryConnectionId"],
                        "targetKind": payload["targetKind"],
                        "targetRef": payload["targetRef"],
                        "validatedHeadSha": bound_sha,
                        "configRevision": payload["configRevision"],
                        "sourceRevision": "1",
                        "checkedAt": checked_at,
                        "expiresAt": expires_at,
                    },
                }).encode("utf-8")
                self._send_json(200, "application/json", receipt)
                return

            self._send_json(404, "application/json", b'{"code":"NOT_FOUND"}')

    server = ThreadingHTTPServer(("127.0.0.1", tls_port), Handler)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile=str(cert_file), keyfile=str(key_file))
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server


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
            "request": f.get("source", {}).get("name"),
            "assertion": f.get("error", {}).get("test"),
            "message": f.get("error", {}).get("message"),
        }
        for f in raw.get("failures", [])
    ]
    return {
        "requests": stats.get("requests", {}).get("total", 0),
        "failedRequests": stats.get("requests", {}).get("failed", 0),
        "assertions": stats.get("assertions", {}).get("total", 0),
        "failedAssertions": stats.get("assertions", {}).get("failed", 0),
        "skippedAssertions": skipped,
        "failures": failures,
    }


def main():
    collection_path = suite_file("approval", "Manager decision history")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--newman", action="store_true", help="Run Newman against the isolated stack and exit")
    parser.add_argument("--output-dir", type=Path, default=CONVENIENCE_DIR, help="Directory for PRIVATE.postman_environment.json & logs")
    args = parser.parse_args()

    jars = [
        S01 / "target/identity-organization-service-0.0.1-SNAPSHOT.jar",
        S02 / "target/repository-integration-service-0.0.1-SNAPSHOT.jar",
        S04 / "target/document-governance-service-0.0.1-SNAPSHOT.jar",
        GATEWAY / "target/api-gateway-0.0.1-SNAPSHOT.jar",
    ]
    missing = [str(p) for p in jars if not p.is_file()]
    if missing:
        raise SystemExit("Missing service JAR(s); build with mvn -B -ntp -DskipTests package first:\n  " + "\n  ".join(missing))

    java = java_executable()
    keytool = keytool_executable(java)
    openssl = openssl_executable()

    run_id = uuid4().hex[:10]
    out_dir = args.output_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.TemporaryDirectory(prefix="ld-liv180-")
    temp = Path(temporary.name)
    pg_password = secrets.token_hex(24)

    containers = []
    processes = []
    log_streams = []
    tls_server = None

    def sql(text):
        return command(
            "docker", "exec", "-i", containers[0],
            "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
            "-U", "postgres", "-d", "livingdocs",
            data=text,
        )

    try:
        # 1. Start disposable PostgreSQL 17 & Redis 8.2
        pg_name = f"ld-liv180-{run_id}-pg"
        redis_name = f"ld-liv180-{run_id}-redis"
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
        sql((S04 / "src/test/resources/db/bootstrap.sql").read_text(encoding="utf-8"))
        sql(
            "CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only';\n"
            "CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only';\n"
            "GRANT CONNECT ON DATABASE livingdocs TO ld_s02_migrator, ld_s02_app;\n"
            "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;\n"
            "GRANT USAGE ON SCHEMA repository TO ld_s02_app;\n"
        )

        # 2. Generate ephemeral keys, secrets, BCrypt workload hash, self-signed TLS cert & truststore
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
        private_pem, public_pem, pepper = temp / "private.pem", temp / "public.pem", temp / "pepper"
        command(java, str(key_gen_java), str(private_pem), str(public_pem))
        pepper.write_text(secrets.token_hex(32), encoding="ascii")

        workload_secret = temp / "s04.secret"
        workload_hash = temp / "s04.hash"
        workload_secret.write_text(secrets.token_urlsafe(32), encoding="ascii")
        with zipfile.ZipFile(jars[0]) as archive:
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
        command(java, "--class-path", str(crypto_jar), str(hasher_java), str(workload_secret), str(workload_hash))

        tls_cert = temp / "tls-cert.pem"
        tls_key = temp / "tls-key.pem"
        tls_conf = temp / "tls-openssl.cnf"
        tls_conf.write_text(
            "[req]\n"
            "distinguished_name = dn\n"
            "x509_extensions = v3_ext\n"
            "prompt = no\n"
            "[dn]\n"
            "CN = 127.0.0.1\n"
            "[v3_ext]\n"
            "subjectAltName = IP:127.0.0.1,DNS:localhost\n",
            encoding="ascii",
        )
        truststore = temp / "truststore.p12"
        command(
            openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes",
            "-config", str(tls_conf),
            "-keyout", str(tls_key), "-out", str(tls_cert),
            "-days", "1",
        )
        command(
            keytool, "-importcert", "-noprompt", "-alias", "liv180-local",
            "-file", str(tls_cert), "-keystore", str(truststore),
            "-storetype", "PKCS12", "-storepass", "changeit",
        )

        # Pre-allocate tenant & scope UUIDs so S01 workload registry includes both tenants up front.
        tenant = str(uuid4())
        workspace = str(uuid4())
        repository = str(uuid4())
        other_tenant = str(uuid4())
        other_workspace = str(uuid4())
        other_repository = str(uuid4())

        registry = temp / "workloads.json"
        registry.write_text(
            json.dumps([
                {
                    "id": "s04",
                    "secretHash": workload_hash.read_text(encoding="utf-8").strip(),
                    "audiences": ["livingdocs-s01-internal", "livingdocs-s02-internal"],
                    "operations": ["authorization:evaluate", "source:validate"],
                    "tenantIds": [tenant, other_tenant],
                }
            ]),
            encoding="utf-8",
        )

        # 3. Allocate ports and start HTTPS bridge for S02 API-070 + S01 service-tokens
        s01_port, s02_port, s04_port, gateway_port, gateway_mgmt_port, tls_port = [free_port() for _ in range(6)]
        s01_base = f"http://127.0.0.1:{s01_port}"
        s02_base = f"http://127.0.0.1:{s02_port}"
        s04_base = f"http://127.0.0.1:{s04_port}"
        gateway_base = f"http://127.0.0.1:{gateway_port}"
        tls_base = f"https://127.0.0.1:{tls_port}"

        tls_server = start_tls_bridge(tls_port, s01_base, tls_cert, tls_key, tenant, workspace)

        # 4. Launch S01, S02, S04, API Gateway
        common_opts = {
            "spring.profiles.active": "db",
            "server.address": "127.0.0.1",
            "DB_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/livingdocs",
            "spring.config.import": "",
            "spring.jpa.hibernate.ddl-auto": "validate",
            "user.timezone": "UTC",
        }

        def start_service(jar_index, name, options, extra_jvm_args=()):
            logfile = out_dir / f"liv180-{name}.log"
            stream = logfile.open("w", encoding="utf-8")
            log_streams.append(stream)
            clean_env = {
                k: v for k, v in os.environ.items()
                if k != "JAVA_TOOL_OPTIONS"
                and not k.startswith(("DB_", "FLYWAY_", "SPRING_", "S01_", "S02_", "S04_", "JWT_", "REDIS_", "LOGIN_RATE_", "LIVINGDOCS_"))
            }
            proc = subprocess.Popen(
                [java, "-Duser.timezone=UTC", *extra_jvm_args, "-jar", str(jars[jar_index]),
                 *[f"--{k}={v}" for k, v in {**common_opts, **options}.items()]],
                cwd=temp, env=clean_env, stdout=stream, stderr=subprocess.STDOUT, creationflags=HIDDEN,
            )
            processes.append(proc)
            base = [s01_base, s02_base, s04_base, gateway_base][jar_index]
            health_path = "/api/v1/users/me/access-context" if jar_index == 3 else "/actuator/health"
            expected_status = 401 if jar_index == 3 else 200
            for _ in range(180):
                if proc.poll() is not None:
                    raise RuntimeError(f"Service {name} exited early; inspect {logfile}")
                try:
                    if request(base, health_path)[0] == expected_status:
                        return proc
                except (URLError, TimeoutError, ConnectionError, OSError):
                    pass
                time.sleep(0.5)
            raise RuntimeError(f"Service {name} startup timed out; inspect {logfile}")

        start_service(0, "s01", {
            "server.port": s01_port,
            "DB_SCHEMA": "identity",
            "DB_USERNAME": "ld_s01_app",
            "DB_PASSWORD": "test_app_password",
            "FLYWAY_USERNAME": "postgres",
            "FLYWAY_PASSWORD": pg_password,
            "JWT_ISSUER": "urn:livingdocs:s01",
            "JWT_AUDIENCE": "livingdocs-api",
            "JWT_PRIVATE_KEY_PATH": private_pem,
            "JWT_PUBLIC_KEY_PATH": public_pem,
            "LOGIN_RATE_LIMIT_PEPPER_PATH": pepper,
            "REDIS_HOST": "127.0.0.1",
            "REDIS_PORT": redis_port,
            "livingdocs.security.workloads.registry-path": registry,
            "livingdocs.security.workloads.allow-insecure-transport": "true",
            "S02_BINDING_BASE_URL": s02_base,
            "S02_BINDING_ALLOW_HTTP": "true",
            "S02_BINDING_TIMEOUT_MS": "5000",
        })

        start_service(1, "s02", {
            "server.port": s02_port,
            "DB_SCHEMA": "repository",
            "DB_USERNAME": "ld_s02_app",
            "DB_PASSWORD": "test-only",
            "FLYWAY_USERNAME": "ld_s02_migrator",
            "FLYWAY_PASSWORD": "test-only",
            "LIVINGDOCS_SOURCE_SERVICE_ISSUER": "urn:livingdocs:s01",
            "LIVINGDOCS_SOURCE_SERVICE_JWKS_URI": s01_base + "/.well-known/jwks.json",
            "livingdocs.source.http.allow-insecure-transport": "true",
            "LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES": "ACTIVE",
        })

        start_service(2, "s04", {
            "server.port": s04_port,
            "DB_SCHEMA": "document",
            "DB_USERNAME": "ld_s04_app",
            "DB_PASSWORD": "test-only",
            "FLYWAY_USERNAME": "ld_s04_migrator",
            "FLYWAY_PASSWORD": "test-only",
            "S01_ISSUER_URI": "urn:livingdocs:s01",
            "S01_JWK_SET_URI": s01_base + "/.well-known/jwks.json",
            "S04_TOKEN_AUDIENCE": "livingdocs-api",
            "S01_REVIEW_ACCESS_CONTEXT_URI": s01_base + "/api/v1/users/me/access-context",
            "S01_REVIEW_SERVICE_TOKEN_URI": s01_base + "/internal/v1/auth/service-tokens",
            "S01_REVIEW_AUTHORIZATION_URI": s01_base + "/internal/v1/authorization/evaluate",
            "S04_REVIEW_WORKLOAD_SECRET_PATH": workload_secret,
            "S04_REVIEW_ALLOW_INSECURE_HTTP": "true",
            "S01_AUTHORIZATION_SERVICE_TOKEN_URI": s01_base + "/internal/v1/auth/service-tokens",
            "S01_AUTHORIZATION_EVALUATION_URI": s01_base + "/internal/v1/authorization/evaluate",
            "S04_AUTHORIZATION_WORKLOAD_SECRET_PATH": workload_secret,
            "S04_AUTHORIZATION_ALLOW_INSECURE_HTTP": "true",
            "S01_READ_ACCESS_CONTEXT_URI": s01_base + "/api/v1/users/me/access-context",
            "S04_READ_ALLOW_INSECURE_HTTP": "true",
            "S01_APPROVAL_ACCESS_CONTEXT_URI": s01_base + "/api/v1/users/me/access-context",
            "S04_APPROVAL_ALLOW_INSECURE_HTTP": "true",
            "S01_SUBMIT_ACCESS_CONTEXT_URI": s01_base + "/api/v1/users/me/access-context",
            "S04_SUBMIT_ALLOW_INSECURE_HTTP": "true",
            "S04_SOURCE_VALIDATION_ENABLED": "true",
            "S01_SOURCE_SERVICE_TOKEN_URI": tls_base + "/internal/v1/auth/service-tokens",
            "S02_SOURCE_VALIDATION_URI": tls_base + "/internal/v1/source/validate",
            "S04_SOURCE_WORKLOAD_SECRET_PATH": workload_secret,
            "S04_SOURCE_TIMEOUT_SECONDS": "17",
        }, extra_jvm_args=[
            f"-Djavax.net.ssl.trustStore={truststore}",
            "-Djavax.net.ssl.trustStorePassword=changeit",
            "-Djavax.net.ssl.trustStoreType=PKCS12",
        ])

        start_service(3, "gateway", {
            "server.port": gateway_port,
            "management.server.port": gateway_mgmt_port,
            "spring.profiles.active": "",
            "JWT_ISSUER_URI": "urn:livingdocs:s01",
            "JWT_JWK_SET_URI": s01_base + "/.well-known/jwks.json",
            "JWT_AUDIENCE": "livingdocs-api",
            "S01_SERVICE_URI": s01_base,
            "S02_SERVICE_URI": s02_base,
            "S04_SERVICE_URI": s04_base,
        })

        # 5. Register 6 real identities via S01 HTTP
        actors = {}
        for role_key in ("manager", "staff", "selfAuthorManager", "developerReader", "crossTenant", "noReadPerm"):
            email = f"{role_key.lower()}-{run_id}@example.test"
            password = secrets.token_urlsafe(24) + "aA1!"
            status, _, body = request(s01_base, "/api/v1/auth/register", payload={"email": email, "password": password})
            if status != 201 or not body.get("data", {}).get("identityId"):
                raise RuntimeError(f"Failed registering {role_key}: HTTP {status}")
            actors[role_key] = {"email": email, "password": password, "id": body["data"]["identityId"]}

        # 6. Seed controlled SQL fixtures (tenants, workspaces, S02 repo bindings, grants, and 6 versions)
        sql(
            f"INSERT INTO identity.tenants(tenant_id, name) VALUES ('{tenant}', 'LIV-180 Primary Tenant'), ('{other_tenant}', 'LIV-180 Foreign Tenant');\n"
            f"INSERT INTO identity.workspaces(workspace_id, tenant_id, name) VALUES ('{workspace}', '{tenant}', 'LIV-180 Workspace'), ('{other_workspace}', '{other_tenant}', 'LIV-180 Foreign Workspace');\n"
        )
        gh_conn_1, gh_conn_2 = str(uuid4()), str(uuid4())
        sql(
            f"INSERT INTO repository.github_connections(github_connection_id, tenant_id, external_installation_ref, credential_ref, status, config_revision) "
            f"VALUES ('{gh_conn_1}', '{tenant}', 'inst-1', 'cred-1', 'ACTIVE', 1), ('{gh_conn_2}', '{other_tenant}', 'inst-2', 'cred-2', 'ACTIVE', 1);\n"
            f"INSERT INTO repository.repository_connections(repository_connection_id, tenant_id, workspace_id, github_connection_id, external_repo_id, status, config_revision, binding_revision, binding_parent_revision) "
            f"VALUES ('{repository}', '{tenant}', '{workspace}', '{gh_conn_1}', 'livingdocs/primary-repo', 'ACTIVE', 1, 1, 1), "
            f"('{other_repository}', '{other_tenant}', '{other_workspace}', '{gh_conn_2}', 'livingdocs/foreign-repo', 'ACTIVE', 1, 1, 1);\n"
        )
        binding_revs = {}
        for r_uuid in (repository, other_repository):
            rev = sql(
                f"SELECT CASE WHEN r.binding_parent_revision = g.config_revision THEN r.binding_revision ELSE 0 END "
                f"FROM repository.repository_connections r JOIN repository.github_connections g "
                f"ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id "
                f"WHERE r.repository_connection_id = '{r_uuid}';"
            )
            if not rev.isdigit() or int(rev) <= 0:
                raise RuntimeError(f"Unexpected binding_revision from S02 for {r_uuid}: {rev}")
            binding_revs[r_uuid] = int(rev)

        for actor_key, t_id, w_id, r_id, role_code in (
            ("manager", tenant, workspace, repository, "MANAGER"),
            ("staff", tenant, workspace, repository, "STAFF"),
            ("selfAuthorManager", tenant, workspace, repository, "MANAGER"),
            ("developerReader", tenant, workspace, repository, "DEVELOPER"),
            ("crossTenant", other_tenant, other_workspace, other_repository, "MANAGER"),
        ):
            m_id, wm_id = str(uuid4()), str(uuid4())
            a_id = actors[actor_key]["id"]
            sql(
                f"INSERT INTO identity.tenant_memberships(membership_id, tenant_id, identity_id) VALUES ('{m_id}', '{t_id}', '{a_id}');\n"
                f"INSERT INTO identity.workspace_memberships(workspace_membership_id, tenant_id, workspace_id, tenant_membership_id, identity_id) "
                f"VALUES ('{wm_id}', '{t_id}', '{w_id}', '{m_id}', '{a_id}');\n"
                f"INSERT INTO identity.workspace_role_assignments(tenant_id, workspace_id, workspace_membership_id, role_code) "
                f"VALUES ('{t_id}', '{w_id}', '{wm_id}', '{role_code}');\n"
                f"INSERT INTO identity.repository_grants(tenant_id, workspace_id, workspace_membership_id, repository_connection_id, provenance, operator_identity_id, verification_status, verification_source, verified_at, verified_binding_revision) "
                f"VALUES ('{t_id}', '{w_id}', '{wm_id}', '{r_id}', 'CONTROLLED SQL FIXTURE FOR LIV-180 POSTMAN SUITE', '{a_id}', 'VERIFIED', 'S02', now(), {binding_revs[r_id]});\n"
            )

        # Warm S01 -> S02 binding verification once for both primary and foreign tenants
        manager_warmup_jwt = None
        for warmup_key in ("manager", "crossTenant"):
            login_res = request(s01_base, "/api/v1/auth/login", payload={"email": actors[warmup_key]["email"], "password": actors[warmup_key]["password"]})
            if login_res[0] != 200:
                raise RuntimeError(f"{warmup_key} login failed during warmup: HTTP {login_res[0]}")
            tok = login_res[2]["data"]["accessToken"]
            if warmup_key == "manager":
                manager_warmup_jwt = tok
            request(s01_base, "/api/v1/users/me/access-context", token=tok)

        second_workspace = str(uuid4())
        second_repo = str(uuid4())
        sql(
            f"INSERT INTO identity.workspaces(workspace_id, tenant_id, name) VALUES ('{second_workspace}', '{tenant}', 'LIV-180 Secondary Workspace');\n"
        )
        collection_id = str(uuid4())
        second_collection = str(uuid4())
        sql(
            f"INSERT INTO document.document_collections(collection_id, tenant_id, workspace_id, name) VALUES "
            f"('{collection_id}', '{tenant}', '{workspace}', 'LIV-180 Postman Collection'), "
            f"('{second_collection}', '{tenant}', '{second_workspace}', 'LIV-180 Secondary Collection');"
        )

        version_id = str(uuid4())
        return_dev_version_id = str(uuid4())
        reject_version_id = str(uuid4())
        wrong_state_version_id = str(uuid4())
        repo_free_version_id = str(uuid4())
        stale_source_version_id = str(uuid4())
        absent_version_id = str(uuid4())
        other_workspace_version_id = str(uuid4())
        other_repo_version_id = str(uuid4())
        minor_edit_self_version_id = str(uuid4())
        missing_sha_version_id = str(uuid4())
        evidence_id = str(uuid4())
        foreign_evidence_id = str(uuid4())

        def insert_version(vid, repo_id, title, state, stage, rev, sha, author_id, staff_pass=True, evidence_uuid=None, col_id=collection_id):
            doc_id = str(uuid4())
            repo_lit = "NULL" if repo_id is None else f"'{repo_id}'"
            stage_lit = "NULL" if stage is None else f"'{stage}'"
            sha_lit = "NULL" if sha is None else f"'{sha}'"
            tk_lit = "NULL" if repo_id is None else "'TRACKED_BRANCH'"
            tr_lit = "NULL" if repo_id is None else "'refs/heads/main'"
            cr_lit = "NULL" if repo_id is None else "'1'"
            ca_lit = "NULL" if repo_id is None else "now()"
            sql(
                f"INSERT INTO document.documents(document_id, tenant_id, collection_id, repository_connection_id, title, ownership_ref) "
                f"VALUES ('{doc_id}', '{tenant}', '{col_id}', {repo_lit}, '{title}', 'liv180-fixture');\n"
                f"INSERT INTO document.document_versions("
                f"document_version_id, tenant_id, document_id, version_no, state, review_stage, "
                f"source_sha, source_target_kind, source_target_ref, source_config_revision, source_captured_at, "
                f"creator_actor_ref, initiated_by_identity_id, revision"
                f") VALUES ("
                f"'{vid}', '{tenant}', '{doc_id}', 1, '{state}', {stage_lit}, "
                f"{sha_lit}, {tk_lit}, {tr_lit}, {cr_lit}, {ca_lit}, "
                f"'{author_id}', '{author_id}', {rev}"
                f");\n"
                f"INSERT INTO document.content_revisions(tenant_id, document_version_id, revision_no, content_ref, editor_identity_id) "
                f"VALUES ('{tenant}', '{vid}', 1, 's3://liv180/{vid}/v1.md', '{author_id}');\n"
            )
            if staff_pass:
                sql(
                    f"INSERT INTO document.review_decisions(tenant_id, document_version_id, reviewer_identity_id, decision, decided_at, round_no) "
                    f"VALUES ('{tenant}', '{vid}', '{actors['staff']['id']}', 'PASS', now() - interval '15 minutes', 1);\n"
                )
            if evidence_uuid:
                sql(
                    f"INSERT INTO document.document_evidence_refs(document_evidence_id, tenant_id, document_version_id, evidence_type, source_ref) "
                    f"VALUES ('{evidence_uuid}', '{tenant}', '{vid}', 'SOURCE', 'https://github.com/livingdocs/primary-repo/commit/{'c' * 40}');\n"
                )

        # versionId: authored by selfAuthorManager so 02.7 Self-Approval returns 403 SELF_APPROVAL_FORBIDDEN
        insert_version(version_id, repository, "LIV-180 Primary Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 2, "c" * 40, actors["selfAuthorManager"]["id"], staff_pass=True, evidence_uuid=evidence_id)
        # returnDevVersionId: carries foreignEvidenceId (valid evidence belonging to a different version, so 03.8 on versionId yields 422 REVIEW_EVIDENCE_INVALID)
        insert_version(return_dev_version_id, repository, "LIV-180 Return-To-Dev Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=True, evidence_uuid=foreign_evidence_id)
        insert_version(reject_version_id, repository, "LIV-180 Reject Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=True)
        insert_version(wrong_state_version_id, repository, "LIV-180 Wrong-State Staff Review", "IN_REVIEW", "STAFF_REVIEW", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=False)
        insert_version(repo_free_version_id, None, "LIV-180 Repo-Free Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, None, actors["developerReader"]["id"], staff_pass=True)
        insert_version(stale_source_version_id, repository, "LIV-180 Stale-SHA Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "b" * 40, actors["developerReader"]["id"], staff_pass=True)
        insert_version(other_workspace_version_id, repository, "LIV-180 Other-Workspace Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=True, col_id=second_collection)
        insert_version(other_repo_version_id, second_repo, "LIV-180 Other-Repo Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=True)
        insert_version(minor_edit_self_version_id, repository, "LIV-180 Minor-Edit Self Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, "c" * 40, actors["developerReader"]["id"], staff_pass=True)
        sql(
            f"INSERT INTO document.content_revisions(tenant_id, document_version_id, revision_no, content_ref, editor_identity_id) "
            f"VALUES ('{tenant}', '{minor_edit_self_version_id}', 2, 's3://liv180/{minor_edit_self_version_id}/v2-minor-edit.md', '{actors['selfAuthorManager']['id']}');"
        )
        insert_version(missing_sha_version_id, repository, "LIV-180 Missing-SHA Candidate", "IN_REVIEW", "MANAGER_APPROVAL", 0, None, actors["developerReader"]["id"], staff_pass=True)

        # Warm S04 -> S01 API-039 -> TLS Bridge -> S02 API-070 path without mutating DB state.
        warmup_status, warmup_body = None, None
        for attempt in range(3):
            warmup_status, _, warmup_body = request(
                gateway_base,
                f"/api/v1/document-versions/{stale_source_version_id}/manager-decisions",
                token=manager_warmup_jwt,
                payload={"decision": "FINAL_APPROVE"},
                headers={
                    "If-Match": f'"{stale_source_version_id}:revision-0"',
                    "Idempotency-Key": f"liv180-warmup-stale-{run_id}-{attempt}",
                    "X-Correlation-ID": f"liv180-warmup-{attempt}",
                },
            )
            if warmup_status != 503:
                break
            time.sleep(0.5)
        if warmup_status != 409 or (warmup_body or {}).get("code") != "SOURCE_CHANGED_REVALIDATION_REQUIRED":
            raise RuntimeError(f"API-070 warmup failed: expected 409 SOURCE_CHANGED_REVALIDATION_REQUIRED, got HTTP {warmup_status} ({warmup_body})")

        # 7. Write Postman environment JSON (matching liv180-manager-approval-history.postman_environment.json keys)
        env_values = {
            "gatewayUrl": gateway_base,
            "directS04Url": s04_base,
            "s01Url": s01_base,
            "managerEmail": actors["manager"]["email"],
            "managerPassword": actors["manager"]["password"],
            "managerToken": "",
            "staffEmail": actors["staff"]["email"],
            "staffPassword": actors["staff"]["password"],
            "staffToken": "",
            "selfAuthorManagerEmail": actors["selfAuthorManager"]["email"],
            "selfAuthorManagerPassword": actors["selfAuthorManager"]["password"],
            "selfAuthorManagerToken": "",
            "developerReaderEmail": actors["developerReader"]["email"],
            "developerReaderPassword": actors["developerReader"]["password"],
            "developerReaderToken": "",
            "crossTenantEmail": actors["crossTenant"]["email"],
            "crossTenantPassword": actors["crossTenant"]["password"],
            "crossTenantToken": "",
            "noReadPermEmail": actors["noReadPerm"]["email"],
            "noReadPermPassword": actors["noReadPerm"]["password"],
            "noReadPermToken": "",
            "versionId": version_id,
            "evidenceId": evidence_id,
            "foreignEvidenceId": foreign_evidence_id,
            "absentVersionId": absent_version_id,
            "returnDevVersionId": return_dev_version_id,
            "rejectVersionId": reject_version_id,
            "wrongStateVersionId": wrong_state_version_id,
            "repoFreeVersionId": repo_free_version_id,
            "staleSourceVersionId": stale_source_version_id,
            "otherWorkspaceVersionId": other_workspace_version_id,
            "otherRepoVersionId": other_repo_version_id,
            "minorEditSelfVersionId": minor_edit_self_version_id,
            "missingShaVersionId": missing_sha_version_id,
            "runNonce": "",
            "currentEtag": "",
            "initialRevision": "",
            "round1OriginalEtag": "",
            "round1ResultEtag": "",
            "round1Body": "",
            "afterStaffPassEtag": "",
            "finalApproveEtag": "",
            "finalApproveBody": "",
            "returnDevEtag": "",
            "rejectEtag": "",
            "histItem0Id": "",
        }
        secret_keys = {k for k in env_values if k.endswith(("Password", "Token"))}
        env_doc = {
            "id": str(uuid4()),
            "name": "LIV-180 S04 Manager Approval & History (Isolated Real Stack)",
            "values": [
                {"key": k, "value": v, "type": "secret" if k in secret_keys else "default", "enabled": True}
                for k, v in env_values.items()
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
                    npx_bin, "--yes", "newman@6.2.3", "run", str(collection_path),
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
                "collection": str(collection_path),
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
            "gateway": gateway_base,
            "directS04": s04_base,
            "s01": s01_base,
            "collectionPath": str(collection_path),
            "environmentPath": str(convenience_env),
            "stopPath": str(stop_path),
            "notes": [
                "Import the file at collectionPath and PRIVATE.postman_environment.json into Postman Desktop.",
                "Click Run Collection directly; all 00-07 folders execute sequentially with zero manual token copy/paste.",
                "Create the STOP file (or press Ctrl+C) to shut down all services and disposable Docker containers cleanly.",
            ],
        }
        (out_dir / "postman-session.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(manifest, indent=2), flush=True)

        while not stop_path.exists():
            if any(p.poll() is not None for p in processes):
                raise RuntimeError(f"A local service exited unexpectedly; inspect logs in {out_dir}")
            time.sleep(1)

    except KeyboardInterrupt:
        pass
    finally:
        if tls_server is not None:
            tls_server.shutdown()
            tls_server.server_close()
        for proc in reversed(processes):
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
        for stream in log_streams:
            stream.close()
        for cname in reversed(containers):
            subprocess.run(["docker", "rm", "-f", cname], capture_output=True, creationflags=HIDDEN)
        temporary.cleanup()


if __name__ == "__main__":
    main()
