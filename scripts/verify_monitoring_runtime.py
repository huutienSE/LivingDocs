#!/usr/bin/env python3
"""Collect sanitized LIV-199 evidence using read-only HTTP and local files."""
import argparse
import base64
from collections import Counter
import json
import math
import os
from pathlib import Path
import sys
import time
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

APP_JOBS = {
    "api-gateway", "identity-organization-service", "repository-integration-service",
    "source-intelligence-service", "document-governance-service", "ai-service",
}
INFRA_JOBS = {"prometheus", "postgres-exporter"}
WORKER_JOBS = {"s05-index-worker", "s05-execution-worker"}
GATEWAY = "api-gateway"
S01 = "s01-get-api-038-038"
S04 = "s04-get-api-099-110"
DBS = {"livingdocs", "livingdocs_ai"}
DASHBOARDS = ("system-health", "api-gateway", "database", "business-flow", "ai-runtime")
REQUESTS = {
    "normal / S01 access context": (S01, 200),
    "normal / S04 document read": (S04, 200),
    "negative / unauthenticated S01": ("gateway-auth", 401),
    "negative / unauthenticated S04": ("gateway-auth", 401),
    "downstream / S01 unaffected": (S01, 200),
    "downstream / S04 unavailable": (S04, 503),
    "monitoring / S01 access context": (S01, 200),
    "monitoring / S04 document read": (S04, 200),
}


def read_json(endpoint, path, params=None, headers=None):
    suffix = f"?{urlencode(params)}" if params else ""
    req = Request(f"{endpoint.rstrip('/')}{path}{suffix}", headers=headers or {})
    with urlopen(req, timeout=5) as response:
        return json.load(response)


def prom(endpoint, path, params=None):
    result = read_json(endpoint, f"/api/v1/{path}", params)
    if result["status"] != "success":
        raise ValueError(f"Prometheus {path} failed")
    return result["data"]


def vector(endpoint, expression, at=None):
    params = {"query": expression}
    if at is not None:
        params["time"] = at
    return prom(endpoint, "query", params)["result"]


def number(sample):
    value = float(sample["value"][1])
    if not math.isfinite(value):
        raise ValueError("non-finite required sample")
    return value


def compose_ports():
    services = json.load(sys.stdin)["services"]
    seen = {}
    for name, service in services.items():
        for port in service.get("ports", []):
            if not port.get("published"):
                continue
            key = (port.get("protocol", "tcp"), str(port["published"]))
            host = port.get("host_ip", "0.0.0.0")
            current = seen.setdefault(key, {})
            wildcards = {"0.0.0.0", "::", ""}
            if current and (host in current or host in wildcards or wildcards.intersection(current)):
                raise ValueError(f"host port {key[1]}/{key[0]}: {', '.join(current.values())} and {name}")
            current[host] = name
    print("PASS Compose host port ownership")


def postgres_samples(endpoint):
    up = vector(endpoint, 'pg_up{job="postgres-exporter"}')
    if len(up) != 1 or number(up[0]) != 1:
        raise ValueError("expected pg_up=1 from postgres-exporter")
    names = {}
    for metric in ("pg_database_size_bytes", "pg_stat_database_deadlocks"):
        rows = vector(endpoint, f'{metric}{{job="postgres-exporter",datname=~"livingdocs|livingdocs_ai"}}')
        names[metric] = sorted({row["metric"]["datname"] for row in rows if number(row) >= 0})
        if set(names[metric]) != DBS:
            raise ValueError(f"{metric}: missing Flow 1/Flow 2 database coverage")
    return names


def targets(endpoint, expected, strict):
    samples = vector(endpoint, "scrape_samples_scraped")
    counts = {(row["metric"]["job"], row["metric"]["instance"]): int(number(row)) for row in samples}
    output = []
    for target in prom(endpoint, "targets")["activeTargets"]:
        labels = target["labels"]
        job, instance = labels["job"], labels["instance"]
        if job not in expected:
            if strict and job in APP_JOBS | INFRA_JOBS | WORKER_JOBS:
                raise ValueError(f"unexpected configured job {job}")
            continue
        output.append({"job": job, "health": target["health"],
                       "samples": counts.get((job, instance), 0),
                       "scheme": "https" if target["scrapeUrl"].startswith("https://") else "http"})
    if Counter(row["job"] for row in output) != {job: 1 for job in expected}:
        raise ValueError("expected exactly one active target per declared Compose job")
    failed = [row["job"] for row in output if row["health"] != "up" or row["samples"] <= 0]
    if failed:
        print(json.dumps(sorted(output, key=lambda row: row["job"])))
        raise ValueError(f"targets without successful scrape and samples: {', '.join(failed)}")
    return sorted(output, key=lambda row: row["job"])


def grafana_checks(endpoint):
    headers = {}
    if token := os.environ.get("LIV199_GRAFANA_TOKEN"):
        headers["Authorization"] = f"Bearer {token}"
    elif password := os.environ.get("LIV199_GRAFANA_PASSWORD"):
        user = os.environ.get("LIV199_GRAFANA_USER", "ld-admin")
        value = base64.b64encode(f"{user}:{password}".encode()).decode()
        headers["Authorization"] = f"Basic {value}"
    else:
        raise ValueError("Grafana API requires private viewer credentials")
    datasource = read_json(endpoint, "/api/datasources/uid/prometheus/health", headers=headers)
    if datasource.get("status") != "OK":
        raise ValueError("Grafana provisioned Prometheus datasource unhealthy")
    for name in DASHBOARDS:
        dashboard = read_json(endpoint, f"/api/dashboards/uid/ld-{name}", headers=headers)
        if not dashboard.get("meta", {}).get("provisioned"):
            raise ValueError(f"dashboard ld-{name} is not provisioned")


def gateway_snapshot(endpoint):
    up = '{job="api-gateway"}'
    scrape_times = vector(endpoint, f"timestamp(up{up})")
    if len(scrape_times) != 1:
        raise ValueError("expected a single Gateway sample")
    scraped_at = number(scrape_times[0])
    if scraped_at < time.time() - 30 or number(vector(endpoint, f"up{up}", scraped_at)[0]) != 1:
        raise ValueError("Gateway lacks a recent successful scrape")
    process = vector(endpoint, f"process_start_time_seconds{up}", scraped_at)
    if len(process) != 1:
        raise ValueError("expected a single Gateway process start time")
    total = f'spring_cloud_gateway_requests_seconds_count{{job="api-gateway",routeId=~"{S01}|{S04}"}}'
    before_route = 'http_server_requests_seconds_count{job="api-gateway",status=~"401|403"}'
    counts = {}
    for sample in vector(endpoint, f"sum by(routeId,httpStatusCode) ({total})", scraped_at):
        labels = sample["metric"]
        counts[f'{labels["routeId"]}/{labels["httpStatusCode"]}'] = int(number(sample))
    for sample in vector(endpoint, f"sum by(status) ({before_route})", scraped_at):
        counts[f'gateway-auth/{sample["metric"]["status"]}'] = int(number(sample))
    return {"scraped_at": scraped_at, "process_start": number(process[0]), "counts": counts}


def reconcile(before_file, after_file, report_file, scenario):
    before, after, report = (json.loads(Path(p).read_text()) for p in (before_file, after_file, report_file))
    run = report["run"]
    if run["failures"] or run["stats"]["assertions"]["failed"]:
        raise ValueError("Newman reported failures")
    expected_items = {name for name in REQUESTS if name.startswith(f"{scenario} / ")}
    executions = run["executions"]
    visits = Counter(entry["item"]["name"] for entry in executions)
    iterations = 200 if scenario == "normal" else 1
    if visits != {name: iterations for name in expected_items}:
        raise ValueError("Newman report does not contain exactly the requested scenario and iterations")
    counts = Counter()
    for execution in executions:
        route, status = REQUESTS[execution["item"]["name"]]
        if execution["response"]["code"] != status:
            raise ValueError("unexpected Newman response status")
        counts[f"{route}/{status}"] += 1

    started, completed = (run["timings"][key] / 1000 for key in ("started", "completed"))
    if not before["scraped_at"] <= started <= completed < after["scraped_at"]:
        raise ValueError("counter snapshots do not bracket the Newman run")
    if before["process_start"] != after["process_start"]:
        raise ValueError("Gateway process restarted during the evidence window")
    keys = before["counts"].keys() | after["counts"].keys()
    delta = {key: after["counts"].get(key, 0) - before["counts"].get(key, 0) for key in keys}
    if any(value < 0 for value in delta.values()):
        raise ValueError("Gateway counters regressed during the evidence window")
    # Authentication rejects can be tracked separately from routed status series.
    prefix = "gateway-auth/" if scenario == "negative" else (f"{S01}/", f"{S04}/")
    measured = {key: value for key, value in delta.items() if value and key.startswith(prefix)}
    if measured != counts:
        raise ValueError(f"Newman counts {dict(counts)} differ from gateway delta {measured}")
    print(json.dumps({"scenario": scenario, "iterations": iterations, "started": started,
                      "completed": completed, "before_scrape": before["scraped_at"],
                      "after_scrape": after["scraped_at"], "gateway_delta": measured}, sort_keys=True))


def check_s04(endpoint, expected):
    rows = [x for x in prom(endpoint, "targets")["activeTargets"]
            if x["labels"]["job"] == "document-governance-service"]
    alerts = [a["state"] for a in prom(endpoint, "alerts")["alerts"]
              if a["labels"]["alertname"] == "ServiceDown"
              and a["labels"].get("job") == "document-governance-service"]
    if expected == "firing":
        passed = len(rows) == 1 and rows[0]["health"] == "down" and alerts == ["firing"]
    else:
        passed = len(rows) == 1 and rows[0]["health"] == "up" and not alerts
    if not passed:
        raise ValueError(f"S04 target/alert are not in the expected {expected} state")
    print(json.dumps({"s04": rows[0]["health"], "service_down": expected, "checked_at": time.time()}))


def check_gap(endpoint, start, end):
    interval = 15
    if end - start < 60:
        raise ValueError("monitoring outage window must be at least 60 seconds")
    up = 'up{job="api-gateway"}'
    expression = f"{up} and (timestamp({up}) > time() - 30)"
    series = prom(endpoint, "query_range", {"query": expression, "start": start - 30,
                  "end": end + 45, "step": interval})["result"]
    if len(series) != 1:
        raise ValueError("expected one Gateway series around the Prometheus outage")
    points = [float(timestamp) for timestamp, value in series[0]["values"] if value == "1"]
    if (not any(p < start for p in points) or not any(p >= end for p in points)
            or any(start + 30 <= p < end for p in points)):
        raise ValueError("expected UP before and after a scrape gap in the outage window")
    print(json.dumps({"outage_start": start, "outage_end": end,
                      "last_before": max(p for p in points if p < start),
                      "first_recovered": min(p for p in points if p >= end), "step": interval}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prometheus-url", default="http://127.0.0.1:9090")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("compose-ports")
    check = sub.add_parser("check")
    check.add_argument("--infra-only", action="store_true")
    check.add_argument("--worker", choices=sorted(WORKER_JOBS), action="append", default=[])
    check.add_argument("--require-s02-https", action="store_true")
    check.add_argument("--grafana-url")
    sub.add_parser("snapshot")
    compare = sub.add_parser("reconcile")
    compare.add_argument("before")
    compare.add_argument("after")
    compare.add_argument("newman_json")
    compare.add_argument("--scenario", choices=("normal", "negative", "downstream", "monitoring"), default="normal")
    alert = sub.add_parser("check-s04")
    alert.add_argument("state", choices=("firing", "inactive"))
    gap = sub.add_parser("check-gap")
    gap.add_argument("start", type=int)
    gap.add_argument("end", type=int)
    args = parser.parse_args()
    endpoint = args.prometheus_url
    try:
        if args.command == "compose-ports":
            compose_ports()
        elif args.command == "check":
            expected = INFRA_JOBS if args.infra_only else INFRA_JOBS | APP_JOBS | set(args.worker)
            observed = targets(endpoint, expected, strict=not args.infra_only)
            if args.require_s02_https and not any(row["job"] == "repository-integration-service"
                                                and row["scheme"] == "https" for row in observed):
                raise ValueError("expected trusted HTTPS scrape for S02")
            database_series = postgres_samples(endpoint)
            if args.grafana_url:
                grafana_checks(args.grafana_url)
            print(json.dumps({"targets": observed, "postgres_metrics_databases": database_series,
                              "grafana_provisioned": bool(args.grafana_url)}))
        elif args.command == "snapshot":
            print(json.dumps(gateway_snapshot(endpoint), sort_keys=True))
        elif args.command == "reconcile":
            reconcile(args.before, args.after, args.newman_json, args.scenario)
        elif args.command == "check-s04":
            check_s04(endpoint, args.state)
        elif args.command == "check-gap":
            check_gap(endpoint, args.start, args.end)
    except (ValueError, KeyError, IndexError, URLError, TimeoutError) as error:
        print(f"FAIL {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
