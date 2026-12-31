"""Real isolated S01/Gateway/S02/PG18/Redis + GitHub App stack for Full Flow 1 Postman & Newman E2E.

Starts real services, registers ONLY the Tenant Owner via HTTP, seeds ONLY the two
pre-API-047 SQL prerequisites (PR1 initial Tenant/Owner + pre-bound S02 repo connection
for WORKSPACE), then generates `PRIVATE.postman_environment.json` for Postman Desktop
or runs `newman` directly with `--newman`.

Postman/Newman executes all of Flow 1 over real HTTP:
  1) LIV-163 Onboarding & Workspace Admin (Register Lead -> Invite -> Accept -> Create Workspace -> Add Member -> Roles)
  2) LIV-151 GitHub Authorization Scopes & Context (API-046 -> start context -> pending -> cancel)
  3) Optional Browser GitHub OAuth Consent (auto-skipped unless contextId is supplied)
  4) LIV-162 + LIV-155 Repo Grant & API-038 / API-039 ALLOW
  5) LIV-122 Authoritative Source SHA via S01 Service JWT -> S02 -> Live GitHub GraphQL
  6) Revocation (Grant revoke -> API-039 DENY -> Workspace Membership DELETE -> API-038/046 denied)

Never prints secrets, tokens, passwords, or private keys.
"""

import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import github_consent_browser  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from postman.run import suite_file

ROOT = Path(__file__).resolve().parents[2]
TARGET = ROOT / "backend/repository-integration-service/target"
CONVENIENCE_DIR = TARGET / "flow1-full-postman"

TENANT = "12200000-0000-4000-8000-000000000001"
WORKSPACE = "12200000-0000-4000-8000-000000000002"
REPO_CONNECTION = "12200000-0000-4000-8000-000000000004"
INSTALLATION_ID = "183597993"
REPOSITORY_ID = "1463763176"

PG = Path(os.environ.get("LIV151_PG_BIN", "C:/Program Files/PostgreSQL/18/bin"))
DB_PORT = "58451"
ADMIN = "liv151_test_admin"
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)
DEFAULT_WAIT_PASSWORD = "Flow1-Full-Postman-E2E-123!"


def java_executable():
    java_home = os.environ.get("JAVA_HOME", "")
    candidate = Path(java_home) / ("bin/java.exe" if os.name == "nt" else "bin/java")
    if java_home and candidate.is_file():
        return candidate
    found = shutil.which("java")
    if found:
        return Path(found)
    raise RuntimeError("Java 21+ is required (set JAVA_HOME)")


def psql_executable():
    name = "psql.exe" if os.name == "nt" else "psql"
    if (PG / name).is_file():
        return PG / name
    found = shutil.which(name)
    if found:
        return Path(found)
    raise RuntimeError("PostgreSQL psql binary not found (set LIV151_PG_BIN)")


def pg_ctl_executable():
    name = "pg_ctl.exe" if os.name == "nt" else "pg_ctl"
    if (PG / name).is_file():
        return PG / name
    found = shutil.which(name)
    if found:
        return Path(found)
    raise RuntimeError("PostgreSQL pg_ctl binary not found (set LIV151_PG_BIN)")


def initdb_executable():
    name = "initdb.exe" if os.name == "nt" else "initdb"
    if (PG / name).is_file():
        return PG / name
    found = shutil.which(name)
    if found:
        return Path(found)
    raise RuntimeError("PostgreSQL initdb binary not found (set LIV151_PG_BIN)")


def openssl_executable():
    env_val = os.environ.get("OPENSSL_BIN")
    if env_val and Path(env_val).is_file():
        return env_val
    for candidate in ("C:/msys64/ucrt64/bin/openssl.exe", shutil.which("openssl")):
        if candidate and Path(candidate).is_file():
            return str(candidate)
    raise RuntimeError("OpenSSL binary not found (set OPENSSL_BIN)")


def run(args, log_dir, **kwargs):
    exe_name = Path(str(args[0])).name
    if exe_name.startswith("pg_ctl"):
        result = subprocess.run(
            [str(x) for x in args],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=HIDDEN,
            **kwargs,
        )
    else:
        result = subprocess.run(
            [str(x) for x in args], capture_output=True, creationflags=HIDDEN, **kwargs
        )
    if result.returncode:
        (log_dir / "runner-error.log").write_bytes(result.stderr or b"")
        raise RuntimeError("Command failed: " + exe_name)
    return result.stdout or b""


def sql(database, statement, log_dir):
    return (
        run(
            [
                psql_executable(),
                "-X",
                "-h",
                "127.0.0.1",
                "-p",
                DB_PORT,
                "-U",
                ADMIN,
                "-d",
                database,
                "-v",
                "ON_ERROR_STOP=1",
                "-At",
            ],
            log_dir,
            input=statement.encode(),
        )
        .decode()
        .strip()
    )


def http(base, path, method="GET", body=None, expected=200):
    headers = {"X-Correlation-ID": "flow1-pm-" + str(uuid.uuid4())}
    data = None if body is None else json.dumps(body).encode()
    if data is not None:
        headers["Content-Type"] = "application/json"
    request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    content = response.read()
    if response.status != expected:
        try:
            code = json.loads(content).get("code", "NO_CODE")
        except ValueError:
            code = "NON_JSON"
        raise AssertionError(f"{method} {path} expected {expected}, got {response.status}/{code}")
    return json.loads(content) if content else {}


def wait_ready(base, child=None):
    end = time.monotonic() + 90
    while time.monotonic() < end:
        if child is not None and child.poll() is not None:
            raise RuntimeError("Service exited before readiness: " + base)
        try:
            http(base, "/actuator/health")
            return
        except Exception:
            time.sleep(0.5)
    raise RuntimeError("Service failed to become healthy: " + base)


def dependencies(module, destination):
    destination.mkdir(parents=True, exist_ok=True)
    build_root = ROOT / module / "target"
    jars = (
        sorted((build_root / "liv151-e2e-build").glob("*.jar"))
        + sorted((build_root / "liv151-build").glob("*.jar"))
        + sorted(build_root.glob("*.jar"))
    )
    for jar in jars:
        try:
            with zipfile.ZipFile(jar) as archive:
                libs = [
                    n
                    for n in archive.namelist()
                    if n.startswith("BOOT-INF/lib/") and n.endswith(".jar")
                ]
                if not libs:
                    continue
                for name in libs:
                    output = destination / Path(name).name
                    if not output.exists():
                        output.write_bytes(archive.read(name))
                return destination
        except zipfile.BadZipFile:
            continue
    raise RuntimeError(
        "Packaged dependency jar required for "
        + module
        + " (run ./tests/e2e/build-flow1-fixtures.ps1 first)"
    )


def class_root(module):
    build_root = ROOT / module / "target"
    for name in ("liv151-e2e-build/classes", "liv151-build/classes", "classes"):
        candidate = build_root / name
        if candidate.is_dir():
            return candidate
    raise RuntimeError("Compiled classes required for " + module)


def resolve_github_config(key_reference):
    public = {}
    env_file = ROOT / "backend/repository-integration-service/.env"
    if env_file.is_file():
        for line in env_file.read_text(encoding="utf-8-sig").splitlines():
            k, _, v = line.partition("=")
            if k.strip() in (
                "LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY",
                "LIVINGDOCS_SOURCE_GITHUB_CLIENTID",
            ):
                public[k.strip()] = v.strip().replace("\\", "/")
    key_dir = Path(
        os.environ.get(
            "LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY",
            public.get("LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY", ""),
        )
    )
    client_id = os.environ.get(
        "LIVINGDOCS_SOURCE_GITHUB_CLIENTID",
        public.get("LIVINGDOCS_SOURCE_GITHUB_CLIENTID", ""),
    )
    if not client_id:
        raise RuntimeError("Missing LIVINGDOCS_SOURCE_GITHUB_CLIENTID in env or .env")
    candidates = sorted(key_dir.glob("*.pem")) if key_dir.is_dir() else []
    selected = key_reference or (candidates[0].name if len(candidates) == 1 else "")
    if not selected or not (key_dir / selected).is_file() or Path(selected).name != selected:
        raise RuntimeError(
            "Select the existing App key filename with --key-reference; no credentials are printed"
        )
    return client_id, key_dir, selected


def resolve_client_secret_path(cli_path):
    raw = cli_path or os.environ.get("LIVINGDOCS_GITHUB_AUTHORIZATION_CLIENT_SECRET_PATH", "")
    if raw and Path(raw).is_file():
        return Path(raw).resolve()
    fallback = TARGET / "liv151-oauth-client-secret.txt"
    if fallback.is_file():
        return fallback.resolve()
    secret_val = os.environ.get("LIVINGDOCS_GITHUB_AUTHORIZATION_CLIENT_SECRET", "").strip()
    env_file = ROOT / "backend/repository-integration-service/.env"
    if not secret_val and env_file.is_file():
        for line in env_file.read_text(encoding="utf-8-sig").splitlines():
            k, _, v = line.partition("=")
            key = k.strip()
            if key == "LIVINGDOCS_GITHUB_AUTHORIZATION_CLIENT_SECRET_PATH" and v.strip() and Path(v.strip()).is_file():
                return Path(v.strip()).resolve()
            if key in ("LIVINGDOCS_GITHUB_AUTHORIZATION_CLIENT_SECRET", "CLIENTSECRECT") and v.strip():
                secret_val = v.strip()
                break
    if secret_val:
        fallback.parent.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            fallback.write_text(secret_val, encoding="utf-8")
        else:
            fd = os.open(fallback, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as stream:
                stream.write(secret_val)
        return fallback.resolve()
    raise RuntimeError(
        "Missing GitHub OAuth client secret file (pass --github-client-secret-path "
        "or create target/liv151-oauth-client-secret.txt)"
    )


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
    report = json.loads(report_path.read_text(encoding="utf-8"))
    run_info = report.get("run", {})
    stats = run_info.get("stats", {})
    failures = [
        {
            "item": (f.get("source") or {}).get("name", "unknown"),
            "test": (f.get("error") or {}).get("test", ""),
            "message": (f.get("error") or {}).get("message", ""),
        }
        for f in run_info.get("failures", [])
    ]
    resolved_sha = ""
    for execution in run_info.get("executions", []):
        if execution.get("item", {}).get("name", "").startswith("5.02"):
            try:
                body = json.loads(
                    bytes(execution.get("response", {}).get("stream", {}).get("data", [])).decode(
                        "utf-8", errors="replace"
                    )
                )
                resolved_sha = body.get("data", {}).get("resolvedSha", "")
            except Exception:
                pass
    return {
        "requestsTotal": stats.get("requests", {}).get("total", 0),
        "requestsFailed": stats.get("requests", {}).get("failed", 0),
        "assertionsTotal": stats.get("assertions", {}).get("total", 0),
        "assertionsFailed": stats.get("assertions", {}).get("failed", 0),
        "resolvedSha": resolved_sha,
        "failures": failures,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--database", default="livingdocs_liv151_flow1_" + time.strftime("%m%d%H%M%S")
    )
    parser.add_argument("--key-reference", default="")
    parser.add_argument("--github-client-secret-path", default="")
    parser.add_argument(
        "--collection",
        default=None,
        help="Path to the Flow 1 or LIV-152 Postman collection JSON",
    )
    parser.add_argument(
        "--newman",
        action="store_true",
        help="Run the selected Postman collection automatically via Newman CLI and exit",
    )
    args = parser.parse_args()
    selected_collection = Path(args.collection).resolve() if args.collection else suite_file("flows", "Onboarding and source access")
    if not selected_collection.is_file():
        raise SystemExit(f"Postman collection not found: {selected_collection}")

    if not args.database.startswith("livingdocs_liv151_flow1_") or not args.database.replace(
        "_", ""
    ).isalnum():
        raise SystemExit("Only a fresh task-specific fixture database is accepted")

    for port in (18480, 18481, 18482, 18491, 58479, 18443):
        with socket.socket() as probe:
            if probe.connect_ex(("127.0.0.1", port)) == 0:
                raise SystemExit(f"Fixture port already in use: {port}")

    java = java_executable()
    pg_ctl = pg_ctl_executable()
    openssl = openssl_executable()
    client_id, key_dir, key_ref = resolve_github_config(args.key_reference)
    oauth_secret_path = resolve_client_secret_path(args.github_client_secret_path)

    out = TARGET / args.database
    out.mkdir(parents=True, exist_ok=False)
    cluster = TARGET / "liv151-postgres-20261127"
    children, streams = [], []
    browser_server = None
    redis_name = args.database.replace("_", "-") + "-redis"
    pg_started = redis_started = False

    base_s01 = "http://127.0.0.1:18481"
    base_s02 = "http://127.0.0.1:18482"
    gateway = "http://127.0.0.1:18480"
    browser_origin = "https://localhost:18443"

    try:
        if not (cluster / "PG_VERSION").is_file():
            cluster.parent.mkdir(parents=True, exist_ok=True)
            run([initdb_executable(), "-D", cluster, "-U", ADMIN, "-A", "trust", "-E", "UTF8"], out)
        status = subprocess.run(
            [str(pg_ctl), "-D", str(cluster), "status"],
            capture_output=True,
            creationflags=HIDDEN,
        )
        if status.returncode == 0:
            raise RuntimeError("Task PostgreSQL cluster is already running; refusing to reuse")
        run(
            [
                pg_ctl,
                "-D",
                cluster,
                "-l",
                out / "postgres.log",
                "-o",
                "-p 58451 -h 127.0.0.1 -c max_connections=100 -c shared_buffers=16MB",
                "-w",
                "start",
            ],
            out,
        )
        pg_started = True

        sql(
            "postgres",
            """
            DO $$ BEGIN
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ld_s02_migrator') THEN
                    CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'liv151-fixture-only' NOSUPERUSER NOBYPASSRLS CREATEDB;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ld_s02_app') THEN
                    CREATE ROLE ld_s02_app LOGIN PASSWORD 'liv151-fixture-only' NOSUPERUSER NOBYPASSRLS;
                END IF;
            END $$;
            """,
            out,
        )
        sql("postgres", "CREATE DATABASE " + args.database + " OWNER ld_s02_migrator;", out)
        sql(
            args.database,
            "CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator; GRANT USAGE ON SCHEMA repository TO ld_s02_app;",
            out,
        )
        if sql("postgres", "SELECT count(*) FROM pg_roles WHERE rolname='ld_s01_app'", out) == "0":
            sql(
                args.database,
                (
                    ROOT
                    / "backend/identity-organization-service/src/test/resources/s01-test-schema.sql"
                )
                .read_text(encoding="utf-8")
                .replace("AUTHORIZATION postgres", "AUTHORIZATION " + ADMIN),
                out,
            )
        else:
            sql(
                args.database,
                f"CREATE SCHEMA identity AUTHORIZATION {ADMIN}; GRANT USAGE ON SCHEMA identity TO ld_s01_app,ld_s01_provisioner,ld_s01_bootstrap;",
                out,
            )
            sql(
                args.database,
                """
                DO $$ BEGIN
                    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ld_s01_http_writer') THEN
                        CREATE ROLE ld_s01_http_writer NOLOGIN NOBYPASSRLS;
                    END IF;
                END $$;
                GRANT ld_s01_http_writer TO ld_s01_app WITH INHERIT FALSE, SET TRUE, ADMIN FALSE;
                """,
                out,
            )

        run(
            [
                "docker",
                "run",
                "--rm",
                "-d",
                "--name",
                redis_name,
                "-p",
                "127.0.0.1:58479:6379",
                "redis:8.2-alpine",
            ],
            out,
        )
        redis_started = True

        s01libs = dependencies("backend/identity-organization-service", out / "s01-libs")
        s02libs = dependencies("backend/repository-integration-service", out / "s02-libs")
        gatewaylibs = dependencies("infrastructure/api-gateway", out / "gateway-libs")

        keys = out / "keys"
        run(
            [str(java), "-cp", str(s01libs / "*"), ROOT / "tests/e2e/Flow1FixtureKeys.java", keys, TENANT],
            out,
        )
        for purpose in ("state", "credential"):
            d = keys / purpose
            d.mkdir()
            (d / "v1.key").write_text(base64.b64encode(secrets.token_bytes(32)).decode())

        common = os.environ.copy()
        common.update(
            DB_URL=f"jdbc:postgresql://127.0.0.1:{DB_PORT}/{args.database}",
            SPRING_PROFILES_ACTIVE="db",
            REDIS_HOST="127.0.0.1",
            REDIS_PORT="58479",
        )

        def launch(name, module, libs, main_class, env, properties):
            stream = (out / (name + ".log")).open("wb")
            streams.append(stream)
            cmd = [
                str(java),
                "-Xmx256m",
                "-cp",
                str(class_root(module)) + os.pathsep + str(libs / "*"),
                main_class,
            ]
            cmd += [f"--{k}={v}" for k, v in properties.items()]
            child = subprocess.Popen(
                cmd,
                cwd=ROOT,
                env=env,
                stdout=stream,
                stderr=subprocess.STDOUT,
                creationflags=HIDDEN,
            )
            children.append(child)
            return child

        s01env = common | dict(
            DB_SCHEMA="identity",
            DB_USERNAME="ld_s01_app",
            DB_PASSWORD="test_app_password",
            FLYWAY_USERNAME=ADMIN,
            FLYWAY_PASSWORD="",
            SERVER_PORT="18481",
            JWT_PRIVATE_KEY_PATH=str(keys / "s01-private.pem"),
            JWT_PUBLIC_KEY_PATH=str(keys / "s01-public.pem"),
            LOGIN_RATE_LIMIT_PEPPER_PATH=str(keys / "pepper"),
            S01_WORKLOAD_REGISTRY_PATH=str(keys / "workloads.json"),
            S01_INTERNAL_ALLOW_INSECURE_TRANSPORT="true",
            S02_BINDING_BASE_URL=base_s02,
            S02_BINDING_ALLOW_HTTP="true",
            S02_BINDING_TIMEOUT_MS="4000",
        )
        s01_child = launch(
            "s01",
            "backend/identity-organization-service",
            s01libs,
            "com.livingdocs.identity.IdentityOrganizationServiceApplication",
            s01env,
            {"spring.config.import": ""},
        )
        wait_ready(base_s01, s01_child)

        s02env = common | dict(
            DB_SCHEMA="repository",
            DB_USERNAME="ld_s02_app",
            DB_PASSWORD="liv151-fixture-only",
            FLYWAY_USERNAME="ld_s02_migrator",
            FLYWAY_PASSWORD="liv151-fixture-only",
            SERVER_PORT="18482",
            LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES="CONNECTED",
            LIVINGDOCS_SOURCE_GITHUB_CLIENTID=client_id,
            LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY=str(key_dir).replace("\\", "/"),
        )
        s02_child = launch(
            "s02",
            "backend/repository-integration-service",
            s02libs,
            "com.livingdocs.RepositoryIntegrationServiceApplication",
            s02env,
            {
                "spring.config.import": "",
                "livingdocs.source.security.service-issuer": "urn:livingdocs:s01",
                "livingdocs.source.security.service-jwks-uri": base_s01 + "/.well-known/jwks.json",
                "livingdocs.source.http.allow-insecure-transport": "true",
                "livingdocs.github.authorization.allow-local-http": "true",
                "livingdocs.github.authorization.s01-base-uri": base_s01,
                "livingdocs.github.authorization.jwk-set-uri": base_s01 + "/.well-known/jwks.json",
                "livingdocs.github.authorization.app-key-reference": key_ref,
                "livingdocs.github.authorization.cleanup-enabled": "false",
                "livingdocs.github.authorization.connect-timeout": "2s",
                "livingdocs.github.authorization.call-timeout": "4s",
                "livingdocs.github.authorization.browser-origin": browser_origin,
                "livingdocs.github.authorization.callback-uri": browser_origin
                + "/api/v1/integrations/github/authorization/callback",
                "livingdocs.github.authorization.completion-uri": browser_origin
                + "/postman/github/complete",
                "livingdocs.github.authorization.state-key-directory": str(keys / "state"),
                "livingdocs.github.authorization.credential-key-directory": str(keys / "credential"),
                "livingdocs.github.authorization.client-secret-path": str(oauth_secret_path),
                "livingdocs.repository.connection.s01-service-token-uri": base_s01 + "/internal/v1/auth/service-tokens",
                "livingdocs.repository.connection.s01-evaluate-uri": base_s01 + "/internal/v1/authorization/evaluate",
                "livingdocs.repository.connection.s01-workload-secret-path": str(keys / "s02.secret"),
                "livingdocs.repository.connection.s01-call-timeout": "4000ms",
                "livingdocs.repository.connection.github-call-timeout": "4000ms",
            },
        )
        wait_ready(base_s02, s02_child)

        fixture = (
            ROOT / "backend/repository-integration-service/src/test/resources/liv122/github-live-fixture.sql"
        ).read_bytes()
        run(
            [
                psql_executable(),
                "-X",
                "-h",
                "127.0.0.1",
                "-p",
                DB_PORT,
                "-U",
                ADMIN,
                "-d",
                args.database,
                "-v",
                f"installation_id={INSTALLATION_ID}",
                "-v",
                f"repository_id={REPOSITORY_ID}",
                "-v",
                f"credential_ref={key_ref}",
            ],
            out,
            input=fixture,
        )

        gw_env = common | dict(
            SPRING_PROFILES_ACTIVE="",
            GATEWAY_PORT="18480",
            GATEWAY_MANAGEMENT_PORT="18491",
            GATEWAY_ALLOWED_ORIGINS=browser_origin,
            S01_SERVICE_URI=base_s01,
            S02_SERVICE_URI=base_s02,
            JWT_ISSUER_URI="urn:livingdocs:s01",
            JWT_AUDIENCE="livingdocs-api",
            JWT_JWK_SET_URI=base_s01 + "/.well-known/jwks.json",
        )
        gw_child = launch(
            "gateway",
            "infrastructure/api-gateway",
            gatewaylibs,
            "com.livingdocs.gateway.GatewayApplication",
            gw_env,
            {"spring.config.import": ""},
        )
        for _ in range(100):
            try:
                http(gateway, "/api/v1/users/me", expected=401)
                break
            except Exception:
                if gw_child.poll() is not None:
                    raise RuntimeError("Gateway exited early")
                time.sleep(0.3)

        # Register ONLY the initial Tenant Owner over real HTTP.
        # Lead registration, invitation, workspace creation, membership and roles are executed by Postman!
        password = DEFAULT_WAIT_PASSWORD
        owner_email = f"owner-{uuid.uuid4().hex}@example.test"
        lead_email = f"lead-{uuid.uuid4().hex}@example.test"
        owner_reg = http(
            gateway,
            "/api/v1/auth/register",
            "POST",
            {"email": owner_email, "password": password},
            expected=201,
        )
        owner_id = owner_reg["data"]["identityId"]
        tm_owner = str(uuid.uuid4())
        sql(
            args.database,
            f"""
            INSERT INTO identity.tenants(tenant_id, name) VALUES ('{TENANT}', 'Flow1 Postman E2E Tenant');
            INSERT INTO identity.tenant_memberships(membership_id, tenant_id, identity_id)
              VALUES ('{tm_owner}', '{TENANT}', '{owner_id}');
            INSERT INTO identity.tenant_role_assignments(tenant_id, tenant_membership_id, role_code)
              VALUES ('{TENANT}', '{tm_owner}', 'TENANT_OWNER');
            INSERT INTO identity.workspaces(workspace_id, tenant_id, name)
              VALUES ('{WORKSPACE}', '{TENANT}', 'Flow1 Repo Workspace');
            """,
            out,
        )

        values = {
            "baseUrl": gateway,
            "s02Url": base_s02,
            "s01Url": base_s01,
            "browserOrigin": browser_origin,
            "ownerEmail": owner_email,
            "leadEmail": lead_email,
            "password": password,
            "ownerJwt": "",
            "leadJwt": "",
            "userJwt": "",
            "tenantId": TENANT,
            "workspaceId": WORKSPACE,
            "repositoryConnectionId": REPO_CONNECTION,
            "installationId": INSTALLATION_ID,
            "installationPage": "1",
            "githubRepositoryId": REPOSITORY_ID,
            "repositoryPage": "1",
            "workspaceCreateKey": str(uuid.uuid4()),
            "grantIdempotencyKey": str(uuid.uuid5(uuid.NAMESPACE_URL, args.database + "/grant")),
            "contextId": "",
            "smokeContextId": "",
            "leadIdentityId": "",
            "invitationId": "",
            "tenantMembershipId": "",
            "createdWorkspaceId": "",
            "workspaceMembershipId": "",
            "grantId": "",
            "actorTokenSha256": "",
            "s04EvalAssertion": "",
            "s03Jwt": "",
            "resolvedSha": "",
            "configRevision": "",
            "staleSha": "",
            "s04Jwt": "",
        }
        for workload in ("s03", "s04"):
            secret = (keys / (workload + ".secret")).read_text()
            values[workload + "WorkloadBasic"] = base64.b64encode(
                (workload + ":" + secret).encode()
            ).decode()

        secret_keys = {
            "password",
            "ownerJwt",
            "leadJwt",
            "userJwt",
            "s03WorkloadBasic",
            "s04WorkloadBasic",
            "s04EvalAssertion",
            "s03Jwt",
            "s04Jwt",
        }
        env_doc = {
            "id": str(uuid.uuid4()),
            "name": "LIV-152 S02 Flow 1 E2E (Isolated Real Stack)",
            "values": [
                {
                    "key": k,
                    "value": v,
                    "enabled": True,
                    "type": "secret" if k in secret_keys else "default",
                }
                for k, v in values.items()
            ],
            "_postman_variable_scope": "environment",
        }
        session_env = out / "PRIVATE.postman_environment.json"
        convenience_env = CONVENIENCE_DIR / "PRIVATE.postman_environment.json"
        write_private_environment(session_env, env_doc)
        write_private_environment(convenience_env, env_doc)

        if args.newman:
            npx_bin = shutil.which("npx.cmd") or shutil.which("npx")
            if not npx_bin:
                raise RuntimeError("npx is required to run newman@6.2.3")
            report_path = out / "newman-report.json"
            newman_proc = subprocess.run(
                [
                    npx_bin,
                    "--yes",
                    "newman@6.2.3",
                    "run",
                    str(selected_collection),
                    "-e",
                    str(session_env),
                    "--reporters",
                    "cli,json",
                    "--reporter-json-export",
                    str(report_path),
                ],
                cwd=ROOT,
                creationflags=HIDDEN,
            )
            summary = summarize_newman(report_path) if report_path.is_file() else {}
            result_doc = {
                "mode": "newman",
                "database": args.database,
                "collection": str(selected_collection),
                "newmanReport": str(report_path),
                "exitCode": newman_proc.returncode,
                "summary": summary,
            }
            (out / "summary.json").write_text(json.dumps(result_doc, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(result_doc, indent=2), flush=True)
            sys.exit(newman_proc.returncode)

        browser_server = github_consent_browser.start(
            TARGET / "liv151-local-https", gateway, lead_email, WORKSPACE, openssl
        )
        stop_path = out / "STOP"
        manifest = {
            "status": "READY",
            "database": args.database,
            "gateway": gateway,
            "s01": base_s01,
            "s02": base_s02,
            "collectionPath": str(selected_collection),
            "environmentPath": str(convenience_env),
            "sessionEnvironmentPath": str(session_env),
            "stopPath": str(stop_path),
            "browserStart": "https://localhost:18443/postman/github/start",
            "notes": [
                "Import the file at collectionPath and PRIVATE.postman_environment.json into Postman Desktop.",
                "Run Folder 1 -> 2 -> (optional 3 after Browser OAuth) -> 4 -> 5 -> 6, or click Run Collection directly.",
                "Create STOP file (or press Ctrl+C) to shut down local Gateway/S01/S02/Redis/PostgreSQL cleanly.",
            ],
        }
        (out / "postman-session.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(manifest, indent=2), flush=True)
        while not stop_path.exists():
            if any(child.poll() is not None for child in children):
                raise RuntimeError("A manual-session service exited; inspect its local log in " + str(out))
            time.sleep(1)
    except KeyboardInterrupt:
        pass
    finally:
        if browser_server is not None:
            browser_server.shutdown()
            browser_server.server_close()
        for child in reversed(children):
            child.terminate()
            try:
                child.wait(timeout=15)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()
        for stream in streams:
            stream.close()
        if redis_started:
            subprocess.run(["docker", "stop", redis_name], capture_output=True, creationflags=HIDDEN)
        if pg_started:
            subprocess.run(
                [str(pg_ctl), "-D", str(cluster), "-m", "fast", "-w", "stop"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=HIDDEN,
            )


if __name__ == "__main__":
    main()
