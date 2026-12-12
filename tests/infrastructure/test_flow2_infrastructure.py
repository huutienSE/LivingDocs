#!/usr/bin/env python3
"""Automated Flow 2 Phase A (F2A) infrastructure & security verification runner.

Supports ``--mode local`` (full platform + Ollama + PostgreSQL/pgvector + isolation)
and ``--mode ci`` (ephemeral Compose platform + DB/vector/isolation checks without
downloading LLM models).

Read-only with respect to business data and Flyway migrations: never starts stopped
business services, never mutates roles/grants, and cleans up only its own temporary
Kafka smoke topic.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from datetime import datetime, timezone
import json
import math
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request


ROOT = Path(__file__).resolve().parents[2]
DEFAULT_COMPOSE_FILE = ROOT / "infrastructure/docker/compose.yaml"
DEFAULT_ENV_FILE = ROOT / "infrastructure/docker/.env"
DB_VERIFY_SQL = Path(__file__).resolve().parent / "verify-flow2-db.sql"
VECTOR_VERIFY_SQL = Path(__file__).resolve().parent / "verify-flow2-vector.sql"

ALL_PROFILES = ("platform", "ai", "services", "gateway")
STATUS_VALUES = ("PASS", "FAIL", "PARTIAL", "BLOCKED", "NOT RUN")
SERVICE_MIGRATION_DIRS = {
    "identity": ROOT / "backend/identity-organization-service/src/main/resources/db/migration",
    "repository": ROOT / "backend/repository-integration-service/src/main/resources/db/migration",
    "document": ROOT / "backend/document-governance-service/src/main/resources/db/migration",
}


@dataclass
class GateResult:
    gate_id: str
    name: str
    status: str
    duration_ms: float
    detail: str
    limitations: list[str] = field(default_factory=list)


def parse_env_file(path: Path) -> dict[str, str]:
    """Parse a dotenv file safely without executing shell commands."""
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, val = line.split("=", 1)
        key = key.strip()
        val = val.strip()
        if len(val) >= 2 and val[0] == val[-1] and val[0] in ("'", '"'):
            val = val[1:-1]
        if key:
            values[key] = val
    return values


def collect_secrets(config: dict[str, str]) -> list[str]:
    """Collect sensitive strings that must never appear in console or JSON output."""
    secret_keys = (
        "POSTGRES_PASSWORD",
        "FLOW2_S03_DB_PASSWORD",
        "FLOW2_S03_FLYWAY_PASSWORD",
        "FLOW2_S05_APP_PASSWORD",
        "FLOW2_S05_MIGRATOR_PASSWORD",
        "S01_DB_PASSWORD",
        "S01_FLYWAY_PASSWORD",
        "S02_DB_PASSWORD",
        "S02_FLYWAY_PASSWORD",
        "S04_DB_PASSWORD",
        "S04_FLYWAY_PASSWORD",
        "S01_OPERATOR_DB_PASSWORD",
        "DB_PASSWORD",
        "FLYWAY_PASSWORD",
    )
    non_secret_identifiers = {
        "CHANGE_ME_POSTGRES_PASSWORD",
        "config_only",
        "ci_config_only",
        "livingdocs",
        "livingdocs_ai",
        "livingdocs_admin",
        "postgres",
    }
    items: list[str] = []
    for key in secret_keys:
        for source in (config, os.environ):
            val = source.get(key, "")
            if val and len(val) >= 6 and val not in non_secret_identifiers:
                items.append(val)
    return sorted(set(items), key=len, reverse=True)


def sanitize_text(text: str, secrets_list: list[str]) -> str:
    cleaned = text
    for secret in secrets_list:
        if secret in cleaned:
            cleaned = cleaned.replace(secret, "[REDACTED]")
    return cleaned.strip()


def run_cmd(
    args: list[str],
    *,
    cwd: Path | None = None,
    env: dict[str, str] | None = None,
    input_text: str | None = None,
    timeout: float = 30.0,
    secrets_list: list[str] | None = None,
) -> subprocess.CompletedProcess[str]:
    try:
        return subprocess.run(
            args,
            cwd=str(cwd) if cwd else None,
            env=env,
            input=input_text,
            text=True,
            capture_output=True,
            check=False,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(f"Command timed out after {timeout}s: {' '.join(args[:4])}") from exc
    except OSError as exc:
        msg = sanitize_text(str(exc), secrets_list or [])
        raise RuntimeError(f"Failed executing {args[0]}: {msg}") from exc


def build_compose_base(compose_file: Path, env_file: Path | None, profiles: tuple[str, ...] = ()) -> list[str]:
    cmd = ["docker", "compose", "-f", str(compose_file)]
    if env_file and env_file.is_file():
        cmd += ["--env-file", str(env_file)]
    for profile in profiles:
        cmd += ["--profile", profile]
    return cmd


def compose_env(config: dict[str, str]) -> dict[str, str]:
    merged = dict(os.environ)
    for k, v in config.items():
        merged.setdefault(k, v)
    # Inactive operator profile still interpolates these variables during compose config/ps.
    merged.setdefault("S01_OPERATOR_DB_LOGIN", "config_only")
    merged.setdefault("S01_OPERATOR_DB_PASSWORD", "config_only")
    return merged


def resolve_container_id(
    compose_file: Path,
    env_file: Path | None,
    env: dict[str, str],
    service: str,
    timeout: float,
) -> str | None:
    cmd = build_compose_base(compose_file, env_file, ALL_PROFILES) + ["ps", "-q", service]
    res = run_cmd(cmd, cwd=compose_file.parent, env=env, timeout=timeout)
    if res.returncode != 0:
        return None
    lines = [line.strip() for line in res.stdout.splitlines() if line.strip()]
    return lines[0] if lines else None


def inspect_container(container_id: str, timeout: float) -> dict:
    res = run_cmd(["docker", "inspect", container_id], timeout=timeout)
    if res.returncode != 0:
        raise RuntimeError(f"docker inspect failed for {container_id}")
    data = json.loads(res.stdout)
    if not data:
        raise RuntimeError(f"Empty docker inspect result for {container_id}")
    return data[0]


def docker_psql(
    container_id: str,
    user: str,
    database: str,
    sql_text: str,
    *,
    timeout: float = 30.0,
    secrets_list: list[str] | None = None,
) -> str:
    res = run_cmd(
        [
            "docker", "exec", "-i", container_id,
            "psql", "-U", user, "-d", database,
            "-X", "-A", "-t", "-v", "ON_ERROR_STOP=1",
        ],
        input_text=sql_text,
        timeout=timeout,
        secrets_list=secrets_list,
    )
    if res.returncode != 0:
        err = sanitize_text(res.stderr or res.stdout, secrets_list or [])
        raise RuntimeError(f"psql failed on {database} (exit={res.returncode}): {err}")
    return res.stdout.strip()


def run_ai_container_python(
    ai_container_id: str,
    script: str,
    payload: dict,
    *,
    timeout: float = 30.0,
    secrets_list: list[str] | None = None,
) -> dict:
    """Execute Python inside ai-service passing sensitive payload strictly via stdin JSON."""
    res = run_cmd(
        ["docker", "exec", "-i", ai_container_id, "python", "-c", script],
        input_text=json.dumps(payload),
        timeout=timeout,
        secrets_list=secrets_list,
    )
    if res.returncode != 0:
        err = sanitize_text(res.stderr or res.stdout, secrets_list or [])
        raise RuntimeError(f"ai-service python check failed (exit={res.returncode}): {err}")
    try:
        return json.loads(res.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError("Invalid JSON output from ai-service helper") from exc


def http_json(
    url: str,
    *,
    method: str = "GET",
    body: dict | None = None,
    timeout: float = 15.0,
) -> tuple[int, str, dict | None]:
    headers: dict[str, str] = {}
    data: bytes | None = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            status = resp.status
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        status = err.code
    except urllib.error.URLError as err:
        raise RuntimeError(f"HTTP request failed for {url}: {err.reason}") from err

    parsed = None
    try:
        parsed = json.loads(raw)
    except json.JSONDecodeError:
        parsed = None
    return status, raw, parsed


def validate_structured_json_payload(raw_text: str) -> dict:
    """Strict parser used by INF-07 positive and negative assertions."""
    try:
        doc = json.loads(raw_text)
    except (TypeError, json.JSONDecodeError) as exc:
        raise ValueError("Response is not valid JSON") from exc
    if not isinstance(doc, dict):
        raise ValueError("Structured response must be a JSON object")
    if doc.get("status") != "ok":
        raise ValueError(f"Expected status='ok', got {doc.get('status')!r}")
    count = doc.get("count")
    if isinstance(count, bool) or count != 1:
        raise ValueError(f"Expected integer count=1, got {count!r}")
    return doc


def git_metadata() -> dict[str, str | bool]:
    head_res = run_cmd(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, timeout=5.0)
    branch_res = run_cmd(["git", "branch", "--show-current"], cwd=ROOT, timeout=5.0)
    status_res = run_cmd(["git", "status", "--porcelain"], cwd=ROOT, timeout=5.0)
    return {
        "gitHead": head_res.stdout.strip() if head_res.returncode == 0 else "unknown",
        "gitBranch": branch_res.stdout.strip() if branch_res.returncode == 0 else "unknown",
        "workingTreeDirty": bool(status_res.stdout.strip()) if status_res.returncode == 0 else True,
    }


def resolve_setting(key: str, config: dict[str, str], default: str = "") -> str:
    return os.environ.get(key) or config.get(key) or default


def resolve_s03_passwords(config: dict[str, str]) -> tuple[str, str]:
    app_pw = resolve_setting("FLOW2_S03_DB_PASSWORD", config)
    mig_pw = resolve_setting("FLOW2_S03_FLYWAY_PASSWORD", config)
    if app_pw and mig_pw:
        return app_pw, mig_pw
    s03_env = parse_env_file(ROOT / "backend/source-intelligence-service/.env")
    app_pw = app_pw or s03_env.get("DB_PASSWORD", "")
    mig_pw = mig_pw or s03_env.get("FLYWAY_PASSWORD", "")
    return app_pw, mig_pw


def check_inf01_compose(
    compose_file: Path,
    env_file: Path | None,
    env: dict[str, str],
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    matrix: list[tuple[str, tuple[str, ...]]] = [
        ("default", ()),
        ("platform", ("platform",)),
        ("platform+ai", ("platform", "ai")),
        ("services+gateway", ("services", "gateway")),
        ("operator", ("operator",)),
    ]
    for label, profiles in matrix:
        cmd = build_compose_base(compose_file, env_file, profiles) + ["config", "--quiet"]
        res = run_cmd(cmd, cwd=compose_file.parent, env=env, timeout=timeout, secrets_list=secrets_list)
        if res.returncode != 0:
            err = sanitize_text(res.stderr or res.stdout, secrets_list)
            return GateResult(
                "INF-01", "Compose", "FAIL",
                round((time.perf_counter() - started) * 1000, 1),
                f"Profile '{label}' failed compose config: {err}",
            )
    return GateResult(
        "INF-01", "Compose", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        "Validated default, platform, platform+ai, services+gateway, and operator profiles",
    )


def check_inf02_postgres(
    pg_container: str | None,
    admin_user: str,
    timeout: float,
    secrets_list: list[str],
    runtime_info: dict,
) -> GateResult:
    started = time.perf_counter()
    if not pg_container:
        return GateResult("INF-02", "PostgreSQL runtime", "BLOCKED", 0.0, "postgres container is not running")
    try:
        info = inspect_container(pg_container, timeout)
        state = info.get("State", {})
        health = state.get("Health", {}).get("Status", state.get("Status", "unknown"))
        if not state.get("Running") or (state.get("Health") and health != "healthy"):
            return GateResult(
                "INF-02", "PostgreSQL runtime", "FAIL",
                round((time.perf_counter() - started) * 1000, 1),
                f"postgres container state={state.get('Status')} health={health}",
            )
        mounts = [
            m.get("Name") or m.get("Source")
            for m in info.get("Mounts", [])
            if m.get("Destination") == "/var/lib/postgresql/data"
        ]
        runtime_info["postgresImage"] = info.get("Config", {}).get("Image", "unknown")
        runtime_info["postgresVolume"] = mounts[0] if mounts else "unknown"
        runtime_info["postgresHealth"] = health

        pg_ver = docker_psql(pg_container, admin_user, "postgres", "SHOW server_version;",
                             timeout=timeout, secrets_list=secrets_list)
        dbs = docker_psql(
            pg_container, admin_user, "postgres",
            "SELECT string_agg(datname, ',' ORDER BY datname) FROM pg_database "
            "WHERE datallowconn AND datname NOT LIKE 'template%';",
            timeout=timeout, secrets_list=secrets_list,
        )
        runtime_info["postgresVersion"] = pg_ver
        db_list = dbs.split(",") if dbs else []
        if "livingdocs" not in db_list or "livingdocs_ai" not in db_list:
            return GateResult(
                "INF-02", "PostgreSQL runtime", "FAIL",
                round((time.perf_counter() - started) * 1000, 1),
                f"Expected databases missing; found {db_list}",
            )
        # Verify existing Flyway history has no failed migrations without mutating schemas
        docker_psql(
            pg_container, admin_user, "livingdocs",
            "DO $$ DECLARE s TEXT; cnt BIGINT; BEGIN "
            "FOR s IN SELECT unnest(ARRAY['identity','repository','document','intelligence']) LOOP "
            "IF to_regclass(format('%I.flyway_schema_history', s)) IS NOT NULL THEN "
            "EXECUTE format('SELECT count(*) FROM %I.flyway_schema_history WHERE NOT success', s) INTO cnt; "
            "IF cnt <> 0 THEN RAISE EXCEPTION 'Found % failed Flyway migration(s) in %', cnt, s; END IF; "
            "END IF; END LOOP; END $$;",
            timeout=timeout, secrets_list=secrets_list,
        )
    except RuntimeError as exc:
        return GateResult(
            "INF-02", "PostgreSQL runtime", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            sanitize_text(str(exc), secrets_list),
        )

    return GateResult(
        "INF-02", "PostgreSQL runtime", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"PostgreSQL {pg_ver} healthy; volume={runtime_info['postgresVolume']}; databases={dbs}",
        limitations=[
            "Live runtime check validates current DB state and Flyway consistency; "
            "pre/post cutover data parity is inherited from cutover evidence, not re-run here."
        ],
    )


def check_inf03_kafka(
    kafka_container: str | None,
    include_restart: bool,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if not kafka_container:
        return GateResult("INF-03", "Kafka message round-trip", "BLOCKED", 0.0, "kafka container is not running")

    topic = f"f2a.smoke.{int(time.time())}.{secrets.token_hex(4)}"
    payload = f"f2a-{secrets.token_hex(8)}"
    bootstrap = "kafka:19092"
    cleanup_error = ""
    try:
        create_res = run_cmd(
            [
                "docker", "exec", kafka_container,
                "/opt/kafka/bin/kafka-topics.sh",
                "--bootstrap-server", bootstrap,
                "--create", "--topic", topic,
                "--partitions", "1", "--replication-factor", "1",
            ],
            timeout=timeout, secrets_list=secrets_list,
        )
        if create_res.returncode != 0:
            raise RuntimeError(f"Topic create failed: {create_res.stderr or create_res.stdout}")

        prod_res = run_cmd(
            [
                "docker", "exec", "-i", kafka_container,
                "/opt/kafka/bin/kafka-console-producer.sh",
                "--bootstrap-server", bootstrap,
                "--topic", topic,
            ],
            input_text=payload + "\n",
            timeout=timeout, secrets_list=secrets_list,
        )
        if prod_res.returncode != 0:
            raise RuntimeError(f"Producer failed: {prod_res.stderr or prod_res.stdout}")

        cons_cmd = [
            "docker", "exec", kafka_container,
            "/opt/kafka/bin/kafka-console-consumer.sh",
            "--bootstrap-server", bootstrap,
            "--topic", topic,
            "--from-beginning", "--max-messages", "1",
            "--timeout-ms", "15000",
        ]
        cons_res = run_cmd(cons_cmd, timeout=max(timeout, 25.0), secrets_list=secrets_list)
        if cons_res.returncode != 0 or payload not in cons_res.stdout.splitlines():
            raise RuntimeError("Kafka consumer did not receive expected smoke payload")

        if include_restart:
            rst = run_cmd(["docker", "restart", kafka_container], timeout=max(timeout, 60.0), secrets_list=secrets_list)
            if rst.returncode != 0:
                raise RuntimeError("Kafka restart failed")
            deadline = time.monotonic() + max(timeout, 60.0)
            while time.monotonic() < deadline:
                probe = run_cmd(
                    [
                        "docker", "exec", kafka_container,
                        "/opt/kafka/bin/kafka-broker-api-versions.sh",
                        "--bootstrap-server", "localhost:19092",
                    ],
                    timeout=10.0, secrets_list=secrets_list,
                )
                if probe.returncode == 0:
                    break
                time.sleep(2.0)
            else:
                raise RuntimeError("Kafka broker did not become ready after restart")

            cons_after = run_cmd(cons_cmd, timeout=max(timeout, 25.0), secrets_list=secrets_list)
            if cons_after.returncode != 0 or payload not in cons_after.stdout.splitlines():
                raise RuntimeError("Kafka message did not persist across broker restart")

    except RuntimeError as exc:
        return GateResult(
            "INF-03", "Kafka message round-trip", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            sanitize_text(str(exc), secrets_list),
        )
    finally:
        del_res = run_cmd(
            [
                "docker", "exec", kafka_container,
                "/opt/kafka/bin/kafka-topics.sh",
                "--bootstrap-server", bootstrap,
                "--delete", "--topic", topic,
            ],
            timeout=timeout, secrets_list=secrets_list,
        )
        if del_res.returncode != 0:
            cleanup_error = f" (warning: temp topic cleanup failed for {topic})"

    mode_note = "with broker restart persistence" if include_restart else "single round-trip (broker restart skipped by default)"
    return GateResult(
        "INF-03", "Kafka message round-trip", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"Temporary topic {topic} produced, consumed, and deleted; {mode_note}{cleanup_error}",
    )


def check_inf04_redis(redis_container: str | None, timeout: float, secrets_list: list[str]) -> GateResult:
    started = time.perf_counter()
    if not redis_container:
        return GateResult("INF-04", "Redis", "BLOCKED", 0.0, "redis container is not running")
    res = run_cmd(["docker", "exec", redis_container, "redis-cli", "ping"], timeout=timeout, secrets_list=secrets_list)
    if res.returncode != 0 or res.stdout.strip() != "PONG":
        return GateResult(
            "INF-04", "Redis", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            f"Unexpected Redis response: {res.stdout.strip() or res.stderr.strip()}",
        )
    return GateResult("INF-04", "Redis", "PASS", round((time.perf_counter() - started) * 1000, 1), "PONG")


def check_inf05_s05(ai_port: str, timeout: float, secrets_list: list[str]) -> GateResult:
    started = time.perf_counter()
    base = f"http://127.0.0.1:{ai_port}"
    try:
        st, _, data = http_json(f"{base}/health", timeout=timeout)
        if st != 200 or not isinstance(data, dict) or data.get("status") != "ok":
            return GateResult("INF-05", "S05 health", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"/health returned status={st}")
        st_oa, _, oa = http_json(f"{base}/openapi.json", timeout=timeout)
        if st_oa != 200 or not isinstance(oa, dict) or "paths" not in oa:
            return GateResult("INF-05", "S05 health", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"/openapi.json invalid (status={st_oa})")
        st_m, raw_m, _ = http_json(f"{base}/metrics", timeout=timeout)
        if st_m != 200 or "livingdocs_ai_health_requests_total" not in raw_m:
            return GateResult("INF-05", "S05 health", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"/metrics missing expected counter (status={st_m})")
    except RuntimeError as exc:
        return GateResult("INF-05", "S05 health", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                          sanitize_text(str(exc), secrets_list))

    return GateResult(
        "INF-05", "S05 health", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"/health 200 (status=ok), /openapi.json valid, /metrics exposes livingdocs_ai_health_requests_total on port {ai_port}",
    )


def check_inf06_models(
    mode: str,
    ollama_container: str | None,
    ollama_port: str,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if mode == "ci":
        return GateResult(
            "INF-06", "Models", "NOT RUN", 0.0,
            "Excluded in CI mode (BGE-M3 and Qwen models are not pulled in CI)",
            limitations=["CI does not run live Ollama model inference"],
        )
    if not ollama_container:
        return GateResult("INF-06", "Models", "BLOCKED", 0.0, "ollama container is not running (--profile ai)")

    list_res = run_cmd(["docker", "exec", ollama_container, "ollama", "list"], timeout=timeout, secrets_list=secrets_list)
    if list_res.returncode != 0:
        return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                          "ollama list failed")
    listed = list_res.stdout
    for model in ("bge-m3", "qwen2.5-coder:7b-instruct"):
        if model not in listed:
            return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"Required model missing from ollama list: {model}")

    base = f"http://127.0.0.1:{ollama_port}"
    try:
        st_emb, _, emb_doc = http_json(
            f"{base}/api/embed",
            method="POST",
            body={"model": "bge-m3", "input": "LivingDocs source change", "keep_alive": "0"},
            timeout=max(timeout, 90.0),
        )
        if st_emb != 200 or not isinstance(emb_doc, dict) or not emb_doc.get("embeddings"):
            return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"/api/embed failed with HTTP {st_emb}")
        vec = emb_doc["embeddings"][0]
        if not isinstance(vec, list) or len(vec) != 1024:
            return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"Expected 1024 embedding dimensions, got {len(vec) if isinstance(vec, list) else type(vec).__name__}")
        if any(isinstance(x, bool) or not isinstance(x, (int, float)) or not math.isfinite(x) for x in vec):
            return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              "Embedding contains non-numeric or non-finite values")

        st_gen, _, gen_doc = http_json(
            f"{base}/api/generate",
            method="POST",
            body={
                "model": "qwen2.5-coder:7b-instruct",
                "prompt": "Reply with OK.",
                "stream": False,
                "options": {"num_predict": 16},
            },
            timeout=max(timeout, 90.0),
        )
        text = gen_doc.get("response", "").strip() if isinstance(gen_doc, dict) else ""
        if st_gen != 200 or not text:
            return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                              f"Qwen generation failed (HTTP {st_gen})")
    except RuntimeError as exc:
        return GateResult("INF-06", "Models", "FAIL", round((time.perf_counter() - started) * 1000, 1),
                          sanitize_text(str(exc), secrets_list))

    return GateResult(
        "INF-06", "Models", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        "bge-m3 returned 1024 finite dimensions; qwen2.5-coder:7b-instruct generated non-empty response",
    )


def check_inf07_structured_json(
    mode: str,
    ollama_container: str | None,
    ollama_port: str,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if mode == "ci":
        return GateResult(
            "INF-07", "Structured output", "NOT RUN", 0.0,
            "Excluded in CI mode (live LLM inference excluded)",
            limitations=["CI does not run structured Qwen inference"],
        )
    if not ollama_container:
        return GateResult("INF-07", "Structured output", "BLOCKED", 0.0, "ollama container is not running")

    # Negative validation: malformed or mismatched JSON must always be rejected.
    for bad_payload in ("{not-json", "[]", '{"status":"ok"}', '{"status":"ok","count":true}'):
        try:
            validate_structured_json_payload(bad_payload)
            return GateResult("INF-07", "Structured output", "FAIL",
                              round((time.perf_counter() - started) * 1000, 1),
                              "Structured JSON validator accepted invalid payload")
        except ValueError:
            pass

    try:
        st, _, doc = http_json(
            f"http://127.0.0.1:{ollama_port}/api/generate",
            method="POST",
            body={
                "model": "qwen2.5-coder:7b-instruct",
                "prompt": 'Return only JSON with status "ok" and count 1.',
                "format": "json",
                "stream": False,
                "keep_alive": "0",
                "options": {"num_predict": 64},
            },
            timeout=max(timeout, 90.0),
        )
        if st != 200 or not isinstance(doc, dict):
            return GateResult("INF-07", "Structured output", "FAIL",
                              round((time.perf_counter() - started) * 1000, 1),
                              f"Ollama structured generate returned HTTP {st}")
        parsed = validate_structured_json_payload(doc.get("response", ""))
    except (RuntimeError, ValueError) as exc:
        return GateResult("INF-07", "Structured output", "FAIL",
                          round((time.perf_counter() - started) * 1000, 1),
                          sanitize_text(str(exc), secrets_list))

    return GateResult(
        "INF-07", "Structured output", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"Parsed valid JSON {parsed} and rejected malformed/schema-invalid test payloads",
    )


def check_inf08_pgvector(
    pg_container: str | None,
    s05_app_password: str,
    s05_db_name: str,
    s05_db_user: str,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if not pg_container:
        return GateResult("INF-08", "pgvector", "BLOCKED", 0.0, "postgres container is not running")
    if not s05_app_password:
        return GateResult("INF-08", "pgvector", "BLOCKED", 0.0, "Missing FLOW2_S05_APP_PASSWORD for authenticated pgvector SQL check")

    vector_sql = VECTOR_VERIFY_SQL.read_text(encoding="utf-8")
    exec_env = dict(os.environ)
    exec_env["PGPASSWORD"] = s05_app_password
    res = run_cmd(
        [
            "docker", "exec", "-i",
            "-e", "PGPASSWORD",
            pg_container,
            "psql", "-h", "127.0.0.1", "-U", s05_db_user, "-d", s05_db_name,
            "-X", "-v", "ON_ERROR_STOP=1",
        ],
        env=exec_env,
        input_text=vector_sql,
        timeout=timeout,
        secrets_list=secrets_list,
    )
    if res.returncode != 0:
        err = sanitize_text(res.stderr or res.stdout, secrets_list)
        return GateResult(
            "INF-08", "pgvector", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            f"verify-flow2-vector.sql failed: {err}",
        )
    return GateResult(
        "INF-08", "pgvector", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"verify-flow2-vector.sql passed as {s05_db_user} on {s05_db_name} (vector 0.8.7, 1024-dim ranking 1,3,2)",
    )


def check_inf09_connectivity(
    mode: str,
    ai_container: str | None,
    s05_db_name: str,
    s05_db_user: str,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if not ai_container:
        return GateResult("INF-09", "Connectivity", "BLOCKED", 0.0, "ai-service container is not running")

    script = (
        "import json, os, sys, urllib.request, psycopg\n"
        "cfg = json.load(sys.stdin)\n"
        "host = os.environ['VECTOR_DB_HOST']\n"
        "port = int(os.environ['VECTOR_DB_PORT'])\n"
        "dbname = os.environ['VECTOR_DB_NAME']\n"
        "user = os.environ['VECTOR_DB_USER']\n"
        "password = os.environ['VECTOR_DB_PASSWORD']\n"
        "with psycopg.connect(host=host, port=port, dbname=dbname, user=user, password=password, connect_timeout=10) as conn:\n"
        "    with conn.cursor() as cur:\n"
        "        cur.execute('SELECT current_database(), current_user')\n"
        "        db, usr = cur.fetchone()\n"
        "        assert db == cfg['expected_db'] and usr == cfg['expected_user'], (db, usr)\n"
        "        try:\n"
        "            cur.execute('CREATE TABLE ai.f2a_neg_ddl(id int)')\n"
        "        except psycopg.errors.InsufficientPrivilege:\n"
        "            conn.rollback()\n"
        "        else:\n"
        "            raise AssertionError('S05 app unexpectedly created table in ai schema')\n"
        "try:\n"
        "    psycopg.connect(host=host, port=port, dbname='livingdocs', user=user, password=password, connect_timeout=10)\n"
        "except psycopg.OperationalError as exc:\n"
        "    assert 'permission denied for database' in str(exc), str(exc)\n"
        "else:\n"
        "    raise AssertionError('S05 app unexpectedly connected to livingdocs')\n"
        "ollama_ok = None\n"
        "if cfg['check_ollama']:\n"
        "    with urllib.request.urlopen(os.environ['OLLAMA_BASE_URL'].rstrip('/') + '/api/tags', timeout=10) as resp:\n"
        "        assert resp.status == 200\n"
        "        ollama_ok = json.loads(resp.read().decode()).get('models', [])\n"
        "        ollama_ok = len(ollama_ok)\n"
        "print(json.dumps({'db': db, 'user': usr, 'ollamaModels': ollama_ok}))\n"
    )
    try:
        out = run_ai_container_python(
            ai_container,
            script,
            {
                "expected_db": s05_db_name,
                "expected_user": s05_db_user,
                "check_ollama": mode == "local",
            },
            timeout=timeout,
            secrets_list=secrets_list,
        )
    except RuntimeError as exc:
        return GateResult(
            "INF-09", "Connectivity", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            sanitize_text(str(exc), secrets_list),
        )

    ollama_desc = f"; internal Ollama /api/tags HTTP 200 ({out['ollamaModels']} models)" if mode == "local" else "; Ollama skipped in CI mode"
    return GateResult(
        "INF-09", "Connectivity", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"S05 authenticated as {out['user']} on {out['db']}; DDL & livingdocs denied{ollama_desc}",
    )


def check_inf10_s03_and_db_foundation(
    pg_container: str | None,
    ai_container: str | None,
    admin_user: str,
    s03_app_pw: str,
    s03_mig_pw: str,
    s05_mig_pw: str,
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if not pg_container:
        return GateResult("INF-10", "S03 & DB foundation", "BLOCKED", 0.0, "postgres container is not running")

    try:
        sql_script = DB_VERIFY_SQL.read_text(encoding="utf-8")
        docker_psql(pg_container, admin_user, "postgres", sql_script, timeout=timeout, secrets_list=secrets_list)
    except RuntimeError as exc:
        return GateResult(
            "INF-10", "S03 & DB foundation", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            f"verify-flow2-db.sql failed: {sanitize_text(str(exc), secrets_list)}",
        )

    if not ai_container:
        return GateResult(
            "INF-10", "S03 & DB foundation", "BLOCKED",
            round((time.perf_counter() - started) * 1000, 1),
            "ai-service container is required for authenticated psycopg TCP connection tests",
        )

    missing_creds = [
        name for name, val in (
            ("FLOW2_S03_DB_PASSWORD", s03_app_pw),
            ("FLOW2_S03_FLYWAY_PASSWORD", s03_mig_pw),
        ) if not val
    ]
    if missing_creds:
        return GateResult(
            "INF-10", "S03 & DB foundation", "BLOCKED",
            round((time.perf_counter() - started) * 1000, 1),
            f"verify-flow2-db.sql PASS, but missing credentials for authenticated S03 test: {', '.join(missing_creds)}",
        )

    auth_script = (
        "import json, os, sys, psycopg\n"
        "cfg = json.load(sys.stdin)\n"
        "host = os.environ['VECTOR_DB_HOST']\n"
        "port = int(os.environ['VECTOR_DB_PORT'])\n"
        "def assert_denied(user, password, db):\n"
        "    try:\n"
        "        psycopg.connect(host=host, port=port, dbname=db, user=user, password=password, connect_timeout=10)\n"
        "    except psycopg.OperationalError as exc:\n"
        "        assert 'permission denied for database' in str(exc), str(exc)\n"
        "    else:\n"
        "        raise AssertionError(f'{user} unexpectedly connected to {db}')\n"
        "# S03 app positive & negative checks\n"
        "with psycopg.connect(host=host, port=port, dbname='livingdocs', user='ld_s03_app', password=cfg['s03_app'], connect_timeout=10) as conn:\n"
        "    with conn.cursor() as cur:\n"
        "        cur.execute('SELECT current_user')\n"
        "        assert cur.fetchone()[0] == 'ld_s03_app'\n"
        "        try:\n"
        "            cur.execute('CREATE TABLE intelligence.f2a_neg_ddl(id int)')\n"
        "        except psycopg.errors.InsufficientPrivilege:\n"
        "            conn.rollback()\n"
        "        else:\n"
        "            raise AssertionError('ld_s03_app unexpectedly created table in intelligence')\n"
        "        cur.execute(\"SELECT 1 FROM pg_namespace WHERE nspname = 'identity'\")\n"
        "        if cur.fetchone():\n"
        "            try:\n"
        "                cur.execute('SELECT 1 FROM identity.identities LIMIT 1')\n"
        "            except psycopg.errors.InsufficientPrivilege:\n"
        "                conn.rollback()\n"
        "            else:\n"
        "                raise AssertionError('ld_s03_app unexpectedly read identity.identities')\n"
        "assert_denied('ld_s03_app', cfg['s03_app'], 'livingdocs_ai')\n"
        "# S03 migrator positive & negative checks\n"
        "with psycopg.connect(host=host, port=port, dbname='livingdocs', user='ld_s03_migrator', password=cfg['s03_mig'], connect_timeout=10) as conn:\n"
        "    with conn.cursor() as cur:\n"
        "        cur.execute('SELECT current_user')\n"
        "        assert cur.fetchone()[0] == 'ld_s03_migrator'\n"
        "assert_denied('ld_s03_migrator', cfg['s03_mig'], 'livingdocs_ai')\n"
        "checked = ['ld_s03_app', 'ld_s03_migrator']\n"
        "if cfg.get('s05_mig'):\n"
        "    with psycopg.connect(host=host, port=port, dbname='livingdocs_ai', user='ld_s05_migrator', password=cfg['s05_mig'], connect_timeout=10) as conn:\n"
        "        with conn.cursor() as cur:\n"
        "            cur.execute('SELECT current_user')\n"
        "            assert cur.fetchone()[0] == 'ld_s05_migrator'\n"
        "    assert_denied('ld_s05_migrator', cfg['s05_mig'], 'livingdocs')\n"
        "    checked.append('ld_s05_migrator')\n"
        "print(json.dumps({'checked': checked}))\n"
    )
    # Run S03 checks independently from optional S05 migrator so per-role status is explicit
    try:
        res = run_ai_container_python(
            ai_container,
            auth_script,
            {"s03_app": s03_app_pw, "s03_mig": s03_mig_pw, "s05_mig": ""},
            timeout=timeout,
            secrets_list=secrets_list,
        )
    except RuntimeError as exc:
        return GateResult(
            "INF-10", "S03 & DB foundation", "FAIL",
            round((time.perf_counter() - started) * 1000, 1),
            sanitize_text(str(exc), secrets_list),
        )

    limitations = ["LIV-127 business migrations intentionally not applied in F2A"]
    checked = list(res["checked"])
    if s05_mig_pw:
        try:
            s05_res = run_ai_container_python(
                ai_container,
                auth_script,
                {"s03_app": s03_app_pw, "s03_mig": s03_mig_pw, "s05_mig": s05_mig_pw},
                timeout=timeout,
                secrets_list=secrets_list,
            )
            checked = list(s05_res["checked"])
        except RuntimeError as exc:
            err_msg = sanitize_text(str(exc), secrets_list)
            return GateResult(
                "INF-10", "S03 & DB foundation", "FAIL",
                round((time.perf_counter() - started) * 1000, 1),
                f"verify-flow2-db.sql PASS; S03 auth PASS ({', '.join(checked)}), "
                f"but ld_s05_migrator failed using FLOW2_S05_MIGRATOR_PASSWORD: {err_msg}",
                limitations=limitations,
            )
    else:
        limitations.append("FLOW2_S05_MIGRATOR_PASSWORD not set; ld_s05_migrator password not tested")

    return GateResult(
        "INF-10", "S03 & DB foundation", "PASS",
        round((time.perf_counter() - started) * 1000, 1),
        f"verify-flow2-db.sql PASS; authenticated positive/negative checks PASS for {', '.join(checked)}",
        limitations=limitations,
    )


def check_inf11_regression(
    mode: str,
    pg_container: str | None,
    ai_container: str | None,
    admin_user: str,
    config: dict[str, str],
    timeout: float,
    secrets_list: list[str],
) -> GateResult:
    started = time.perf_counter()
    if mode == "ci":
        return GateResult(
            "INF-11", "Business runtime regression", "NOT RUN", 0.0,
            "CI platform-compose job covers fresh platform only; S01/S02/S04 API regression runs in backend-ci / auth-chain-ci",
        )
    if not pg_container:
        return GateResult("INF-11", "Business runtime regression", "BLOCKED", 0.0, "postgres container is not running")

    limitations: list[str] = []
    notes: list[str] = []

    # Check Flow 1 service DB auth where credentials exist in private .env
    flow1_creds = {}
    for svc, user, env_key in (
        ("S01", "ld_s01_app", "S01_DB_PASSWORD"),
        ("S02", "ld_s02_app", "S02_DB_PASSWORD"),
        ("S04", "ld_s04_app", "S04_DB_PASSWORD"),
    ):
        pw = resolve_setting(env_key, config)
        if pw and pw != "CHANGE_ME_POSTGRES_PASSWORD":
            flow1_creds[svc] = {"user": user, "pw": pw}
        else:
            limitations.append(f"{env_key} not set or placeholder; skipped {svc} DB auth check")

    if flow1_creds and ai_container:
        f1_script = (
            "import json, os, sys, psycopg\n"
            "creds = json.load(sys.stdin)\n"
            "host = os.environ['VECTOR_DB_HOST']\n"
            "port = int(os.environ['VECTOR_DB_PORT'])\n"
            "ok = []\n"
            "for svc, item in creds.items():\n"
            "    with psycopg.connect(host=host, port=port, dbname='livingdocs', user=item['user'], password=item['pw'], connect_timeout=10) as conn:\n"
            "        with conn.cursor() as cur:\n"
            "            cur.execute('SELECT current_user')\n"
            "            assert cur.fetchone()[0] == item['user']\n"
            "    try:\n"
            "        psycopg.connect(host=host, port=port, dbname='livingdocs_ai', user=item['user'], password=item['pw'], connect_timeout=10)\n"
            "    except psycopg.OperationalError as exc:\n"
            "        assert 'permission denied for database' in str(exc), str(exc)\n"
            "    else:\n"
            "        raise AssertionError(f'{item[\"user\"]} unexpectedly connected to livingdocs_ai')\n"
            "    ok.append(svc)\n"
            "print(json.dumps({'ok': ok}))\n"
        )
        try:
            res = run_ai_container_python(ai_container, f1_script, flow1_creds, timeout=timeout, secrets_list=secrets_list)
            notes.append(f"Flow 1 DB auth & isolation PASS ({', '.join(res['ok'])})")
        except RuntimeError as exc:
            return GateResult("INF-11", "Business runtime regression", "FAIL",
                              round((time.perf_counter() - started) * 1000, 1),
                              sanitize_text(str(exc), secrets_list))

    # Compare installed Flyway migration count vs repo migration files (without mutating DB)
    migration_gaps: list[str] = []
    for schema, mig_dir in SERVICE_MIGRATION_DIRS.items():
        repo_count = len(list(mig_dir.glob("V*.sql"))) if mig_dir.is_dir() else 0
        installed_raw = docker_psql(
            pg_container, admin_user, "livingdocs",
            f"SELECT CASE WHEN to_regclass('{schema}.flyway_schema_history') IS NOT NULL "
            f"THEN (SELECT count(*) FROM {schema}.flyway_schema_history WHERE success) ELSE -1 END;",
            timeout=timeout, secrets_list=secrets_list,
        )
        installed = int(installed_raw)
        if installed < 0:
            migration_gaps.append(f"{schema}: schema not migrated yet (0/{repo_count} source files)")
        elif installed < repo_count:
            migration_gaps.append(f"{schema}: DB at {installed}/{repo_count} source migrations (pending business migrations not applied)")
        else:
            notes.append(f"{schema} Flyway {installed}/{repo_count}")

    # Check live S01 / S02 / S04 HTTP health only if already listening (never start stopped containers)
    # LIV-135: Compose dat actuator tren management port rieng (S01 9092, S02 9093, S04 9095).
    for svc, port in (("S01", 9092), ("S02", 9093), ("S04", 9095)):
        try:
            st, _, doc = http_json(f"http://127.0.0.1:{port}/actuator/health", timeout=3.0)
            if st != 200 or not isinstance(doc, dict) or doc.get("status") != "UP":
                return GateResult("INF-11", "Business runtime regression", "FAIL",
                                  round((time.perf_counter() - started) * 1000, 1),
                                  f"{svc} actuator health returned HTTP {st}")
            if svc == "S01":
                st_jwks, _, jwks = http_json("http://127.0.0.1:8081/.well-known/jwks.json", timeout=3.0)
                if st_jwks != 200 or not isinstance(jwks, dict) or not jwks.get("keys"):
                    return GateResult("INF-11", "Business runtime regression", "FAIL",
                                      round((time.perf_counter() - started) * 1000, 1),
                                      f"S01 JWKS invalid (HTTP {st_jwks})")
                notes.append("S01 health & JWKS UP")
            else:
                notes.append(f"{svc} health UP")
        except RuntimeError:
            limitations.append(f"{svc} on 127.0.0.1:{port} is not running (not started to avoid mutating DB)")

    if migration_gaps:
        limitations.extend(migration_gaps)
        status = "PARTIAL"
    elif limitations:
        status = "PARTIAL"
    else:
        status = "PASS"

    return GateResult(
        "INF-11", "Business runtime regression", status,
        round((time.perf_counter() - started) * 1000, 1),
        "; ".join(notes) if notes else "Compose profiles compatible; no infrastructure regression detected",
        limitations=limitations,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("local", "ci"), default="local")
    parser.add_argument("--compose-file", type=Path, default=DEFAULT_COMPOSE_FILE)
    parser.add_argument("--env-file", type=Path, default=DEFAULT_ENV_FILE)
    parser.add_argument("--admin-user", help="PostgreSQL bootstrap admin user (defaults to POSTGRES_USER)")
    parser.add_argument("--include-kafka-restart", action="store_true", help="Opt-in Kafka broker restart persistence test")
    parser.add_argument("--timeout-scale", type=float, default=1.0, help="Multiplier for command and HTTP timeouts")
    parser.add_argument("--evidence-out", type=Path, help="Optional JSON path for sanitized verification evidence")
    args = parser.parse_args()

    if not shutil.which("docker"):
        print("ERROR: docker CLI not found on PATH", file=sys.stderr)
        return 1
    if not args.compose_file.is_file():
        print(f"ERROR: Compose file not found: {args.compose_file}", file=sys.stderr)
        return 1

    env_file = args.env_file if args.env_file.is_file() else None
    config = parse_env_file(env_file) if env_file else {}
    secrets_list = collect_secrets(config)
    env = compose_env(config)
    scale = max(args.timeout_scale, 0.25)
    timeout = 30.0 * scale

    admin_user = args.admin_user or resolve_setting("POSTGRES_USER", config, "postgres")
    s05_db_name = resolve_setting("FLOW2_S05_DB_NAME", config, "livingdocs_ai")
    s05_db_user = resolve_setting("FLOW2_S05_DB_USER", config, "ld_s05_app")
    s05_app_pw = resolve_setting("FLOW2_S05_APP_PASSWORD", config)
    s05_mig_pw = resolve_setting("FLOW2_S05_MIGRATOR_PASSWORD", config)
    s03_app_pw, s03_mig_pw = resolve_s03_passwords(config)
    ai_port = resolve_setting("AI_SERVICE_HOST_PORT", config, "8000")
    ollama_port = resolve_setting("FLOW2_OLLAMA_HOST_PORT", config, "11434")

    pg_container = resolve_container_id(args.compose_file, env_file, env, "postgres", timeout)
    kafka_container = resolve_container_id(args.compose_file, env_file, env, "kafka", timeout)
    redis_container = resolve_container_id(args.compose_file, env_file, env, "redis", timeout)
    ai_container = resolve_container_id(args.compose_file, env_file, env, "ai-service", timeout)
    ollama_container = resolve_container_id(args.compose_file, env_file, env, "ollama", timeout)

    runtime_info: dict = {
        "mode": args.mode,
        "platform": sys.platform,
        "adminUser": admin_user,
    }

    results = [
        check_inf01_compose(args.compose_file, env_file, env, timeout, secrets_list),
        check_inf02_postgres(pg_container, admin_user, timeout, secrets_list, runtime_info),
        check_inf03_kafka(kafka_container, args.include_kafka_restart, timeout, secrets_list),
        check_inf04_redis(redis_container, timeout, secrets_list),
        check_inf05_s05(ai_port, timeout, secrets_list),
        check_inf06_models(args.mode, ollama_container, ollama_port, timeout, secrets_list),
        check_inf07_structured_json(args.mode, ollama_container, ollama_port, timeout, secrets_list),
        check_inf08_pgvector(pg_container, s05_app_pw, s05_db_name, s05_db_user, timeout, secrets_list),
        check_inf09_connectivity(args.mode, ai_container, s05_db_name, s05_db_user, timeout, secrets_list),
        check_inf10_s03_and_db_foundation(
            pg_container, ai_container, admin_user,
            s03_app_pw, s03_mig_pw, s05_mig_pw, timeout, secrets_list,
        ),
        check_inf11_regression(args.mode, pg_container, ai_container, admin_user, config, timeout, secrets_list),
    ]

    mandatory_ids = (
        {"INF-01", "INF-02", "INF-03", "INF-04", "INF-05", "INF-08", "INF-09", "INF-10"}
        if args.mode == "ci"
        else {"INF-01", "INF-02", "INF-03", "INF-04", "INF-05", "INF-06", "INF-07", "INF-08", "INF-09", "INF-10"}
    )

    overall_fail = False
    for item in results:
        if item.gate_id in mandatory_ids and item.status != "PASS":
            overall_fail = True
        if item.gate_id == "INF-11" and item.status in ("FAIL", "BLOCKED"):
            overall_fail = True

    counts = {s: sum(1 for r in results if r.status == s) for s in STATUS_VALUES}

    print(f"LivingDocs F2A Infrastructure Verification (mode={args.mode})")
    print()
    for item in results:
        print(f"[{item.status}] {item.gate_id} {item.name} ({item.duration_ms} ms) — {item.detail}")
        for lim in item.limitations:
            print(f"       limitation: {lim}")
    print()
    print(
        "Summary: "
        + ", ".join(f"{k}={v}" for k, v in counts.items() if v > 0)
        + f" | overall={'FAIL' if overall_fail else 'PASS'}"
    )

    if args.evidence_out:
        evidence = {
            "timestampUtc": datetime.now(timezone.utc).isoformat(),
            **git_metadata(),
            "runtime": runtime_info,
            "overall": "FAIL" if overall_fail else "PASS",
            "summary": counts,
            "results": [
                {
                    "gateId": r.gate_id,
                    "name": r.name,
                    "status": r.status,
                    "durationMs": r.duration_ms,
                    "detail": sanitize_text(r.detail, secrets_list),
                    "limitations": [sanitize_text(x, secrets_list) for x in r.limitations],
                }
                for r in results
            ],
        }
        args.evidence_out.parent.mkdir(parents=True, exist_ok=True)
        args.evidence_out.write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
        print(f"Evidence written to {args.evidence_out}")

    return 1 if overall_fail else 0


if __name__ == "__main__":
    sys.exit(main())
