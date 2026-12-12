#!/usr/bin/env python3
"""Validate the provisioned dashboard JSON and optionally parse each query in Prometheus."""
import argparse
import json
from pathlib import Path
import re
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
DASHBOARD_DIR = ROOT / "infrastructure" / "monitoring" / "grafana" / "dashboards"
FORBIDDEN_LABEL = re.compile(
    r"\b((tenant|user|document|workspace|repository|repo|delivery|job|execution|correlation|event)_?id"
    r"|(?:source_?|head_?|base_?)?sha|token|password|authorization|prompt)\b",
    re.IGNORECASE,
)
PROMETHEUS = "prometheus"


def expand_macros(expression):
    for variable, value in (("$__range", "1h"), ("$__rate_interval", "1m"), ("$__interval", "15s")):
        expression = expression.replace(variable, value)
    return expression


def validate_query(endpoint, expression):
    query = urlencode({"query": expand_macros(expression)})
    with urlopen(f"{endpoint.rstrip('/')}/api/v1/query?{query}", timeout=5) as response:
        if json.load(response)["status"] != "success":
            raise ValueError("query failed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prometheus-url", help="parse actual PromQL through this Prometheus")
    args = parser.parse_args()
    errors, uids, titles = [], set(), set()
    files = sorted(DASHBOARD_DIR.glob("*.json"))
    if not files:
        errors.append(f"no dashboards in {DASHBOARD_DIR}")

    for path in files:
        try:
            dashboard = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as error:
            errors.append(f"{path.name}: invalid JSON ({error})")
            continue
        for key, seen in (("uid", uids), ("title", titles)):
            value = dashboard.get(key)
            if not value or value in seen:
                errors.append(f"{path.name}: missing or duplicate {key} {value!r}")
            seen.add(value)

        panels = dashboard.get("panels", [])
        panel_ids = set()
        for panel in panels:
            where = f"{path.name}/{panel.get('title', '?')}"
            panel_id = panel.get("id")
            if panel_id is None or panel_id in panel_ids:
                errors.append(f"{where}: missing or duplicate panel id")
            panel_ids.add(panel_id)
            if panel.get("type") in ("text", "row"):
                continue
            if panel.get("datasource", {}).get("uid") != PROMETHEUS:
                errors.append(f"{where}: expected dashboard datasource {PROMETHEUS}")
            targets = panel.get("targets", [])
            if not targets:
                errors.append(f"{where}: expected at least one query")
            for target in targets:
                if target.get("datasource", {}).get("uid", PROMETHEUS) != PROMETHEUS:
                    errors.append(f"{where}: expected query datasource {PROMETHEUS}")
                expr = target.get("expr", "")
                if not expr.strip() or FORBIDDEN_LABEL.search(expr):
                    errors.append(f"{where}: empty query or prohibited label")
                    continue
                if args.prometheus_url:
                    try:
                        validate_query(args.prometheus_url, expr)
                    except (URLError, TimeoutError, ValueError) as error:
                        errors.append(f"{where}: Prometheus rejected the query ({error})")
        print(f"CHECKED {path.name}: {len(panels)} panels")

    for error in errors:
        print(f"ERROR {error}")
    return bool(errors)


if __name__ == "__main__":
    raise SystemExit(main())
