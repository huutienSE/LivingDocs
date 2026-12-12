#!/usr/bin/env python3
"""LIV-135: kiem tra dashboard Grafana provision tu repo.

- JSON hop le, uid/title duy nhat.
- Moi panel dung datasource uid "prometheus" (khop provisioning/datasources).
- Khong query nao group/filter theo nhan chua ID (tenantId, userId, documentId, ...).
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
DASH_DIR = ROOT / "infrastructure" / "monitoring" / "grafana" / "dashboards"
FORBIDDEN = re.compile(r"\b(tenant_?id|user_?id|document_?id|workspace_?id|job_?id|correlation_?id|source_?sha)\b", re.I)


def main() -> int:
    errors, uids = [], set()
    files = sorted(DASH_DIR.glob("*.json"))
    if not files:
        errors.append(f"no dashboards in {DASH_DIR}")
    for path in files:
        try:
            dash = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            errors.append(f"{path.name}: invalid JSON ({exc})")
            continue
        uid = dash.get("uid")
        if not uid or uid in uids:
            errors.append(f"{path.name}: missing or duplicate uid {uid!r}")
        uids.add(uid)
        for panel in dash.get("panels", []):
            if panel.get("type") in ("text", "row"):
                continue
            if panel.get("datasource", {}).get("uid") != "prometheus":
                errors.append(f"{path.name}: panel {panel.get('title')!r} datasource is not 'prometheus'")
            for target in panel.get("targets", []):
                expr = target.get("expr", "")
                if not expr.strip():
                    errors.append(f"{path.name}: panel {panel.get('title')!r} has an empty query")
                if FORBIDDEN.search(expr):
                    errors.append(f"{path.name}: panel {panel.get('title')!r} uses an ID label: {expr}")
        print(f"OK {path.name}: {len(dash.get('panels', []))} panels")
    for err in errors:
        print(f"ERROR {err}", file=sys.stderr)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
