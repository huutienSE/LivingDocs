#!/usr/bin/env python3
"""Obtain real S01 tokens and write a private Newman environment for LIV-130."""
import argparse
import base64
import getpass
import json
import os
from pathlib import Path
import ssl
import tempfile
import uuid
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen


def require_url(url):
    value = urlsplit(url)
    if (not value.hostname or value.username or value.password or value.query or value.fragment
            or value.scheme not in ("http", "https")
            or (value.scheme == "http" and value.hostname not in ("localhost", "127.0.0.1", "::1"))):
        raise SystemExit("Use verified HTTPS or a local loopback HTTP base URL.")


def login(base, path, body, auth=None, ca=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if auth:
        headers["Authorization"] = auth
    request = Request(base.rstrip("/") + path, json.dumps(body).encode(), headers, method="POST")
    try:
        with urlopen(request, timeout=15, context=ssl.create_default_context(cafile=ca)) as reply:
            return json.load(reply)["data"]["accessToken"]
    except HTTPError as error:
        correlation = error.headers.get("X-Correlation-ID")
        raise SystemExit(f"{path}: HTTP {error.code} correlation={correlation}") from None
    except URLError:
        raise SystemExit(f"{path}: dependency unavailable") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway", default="http://127.0.0.1:8080")
    parser.add_argument("--s01", default="http://127.0.0.1:8081")
    parser.add_argument("--s04", default="http://127.0.0.1:8084")
    parser.add_argument("--ca")
    parser.add_argument("--s03-secret", required=True, type=Path)
    parser.add_argument("--tenant", required=True, type=uuid.UUID)
    parser.add_argument("--workspace", required=True, type=uuid.UUID)
    parser.add_argument("--repository", required=True, type=uuid.UUID)
    parser.add_argument("--actor-file", type=Path, help="Private acceptance fixture. Default requests login interactively.")
    parser.add_argument("--actor", default="member", help="Actor key in the private fixture with ANALYSIS_READ.")
    parser.add_argument("--job", type=uuid.UUID)
    parser.add_argument("--head")
    parser.add_argument("--workflow-state", choices=["PREVIEW", "DRAFT_CREATED"])
    parser.add_argument("--draft", type=uuid.UUID)
    args = parser.parse_args()
    for base in (args.gateway, args.s01, args.s04):
        require_url(base)
    if args.workflow_state and not (args.job and args.head and (args.draft or args.workflow_state == "PREVIEW")):
        parser.error("Real positive readback requires the job, Git head and exact Draft ID for the official case.")

    if args.actor_file:
        actor = json.loads(args.actor_file.read_text())["actors"][args.actor]["credentials"]
        credentials = {"email": actor["email"], "password": actor["password"]}
    else:
        credentials = {"email": input("Actor email: ").strip(), "password": getpass.getpass("Actor password: ")}
    user_token = login(args.gateway, "/api/v1/auth/login", credentials, ca=args.ca)
    operation_id = str(uuid.uuid4())
    basic = base64.b64encode(("s03:" + args.s03_secret.read_text().strip()).encode()).decode()
    workload_token = login(args.s01, "/internal/v1/auth/service-tokens",
                           {"audience": "livingdocs-s04-internal", "operation": "document-candidate:read",
                            "method": "GET", "path": f"/internal/v1/document-candidates/{operation_id}",
                            "tenantId": str(args.tenant), "workspaceId": str(args.workspace),
                            "repositoryConnectionId": str(args.repository)}, "Basic " + basic, ca=args.ca)
    values = {"gatewayBase": args.gateway.rstrip("/"), "s04Base": args.s04.rstrip("/"),
              "workloadToken": workload_token, "operationId": operation_id, "userToken": user_token,
              "jobId": str(args.job or ""), "headSha": args.head or "", "workflowState": args.workflow_state or "",
              "draftVersionId": str(args.draft or "")}
    os.umask(0o077)
    path = Path(tempfile.mkdtemp(prefix="liv130-newman-")) / "PRIVATE.postman_environment.json"
    path.write_text(json.dumps({"name": "LIV-130 private local",
                                "values": [{"key": key, "value": value, "enabled": True,
                                            "type": "secret" if key.endswith("Token") else "default"}
                                           for key, value in values.items()]}))
    print(path)


if __name__ == "__main__":
    main()
