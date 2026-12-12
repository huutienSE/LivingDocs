#!/usr/bin/env python3
"""Generate a private Newman environment for a Published fixture in livingdocs.

Document and version IDs identify records only. Tests still authenticate to S01,
enforce S04 authority, and perform sync/retrieval through the real service APIs.
"""
import argparse
import base64
import json
import os
from pathlib import Path
import subprocess
from uuid import UUID


def credentials(path, workload):
    secret = Path(path).read_bytes().strip()
    if not secret or len(secret) > 1024:
        raise SystemExit(f"Invalid {workload} credential file")
    return base64.b64encode(workload.encode() + b":" + secret).decode()


def fixture(document, version):
    sql = """
        BEGIN READ ONLY;
        SELECT json_build_object('tenantId',d.tenant_id,'workspaceId',c.workspace_id,
            'repositoryConnectionId',d.repository_connection_id,'documentId',d.document_id,
            'documentVersionId',v.document_version_id)::text
        FROM document.documents d
        JOIN document.document_collections c USING (tenant_id,collection_id)
        JOIN document.document_versions v USING (tenant_id,document_id)
        WHERE d.document_id=:'document'::uuid AND v.document_version_id=:'version'::uuid
            AND v.state='PUBLISHED' AND d.repository_connection_id IS NOT NULL;
        ROLLBACK;
    """
    result = subprocess.check_output([
        "docker", "exec", "-i", "livingdocs-postgres-1", "sh", "-c",
        'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"',
        "psql", "-v", f"document={document}", "-v", f"version={version}",
    ], input=sql, text=True).strip()
    if not result:
        raise SystemExit("The requested repo-bound Published document/version was not found")
    return json.loads(result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--document-id", required=True, type=UUID)
    parser.add_argument("--version-id", required=True, type=UUID)
    parser.add_argument("--s03-secret-file", required=True)
    parser.add_argument("--s05-secret-file", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--query", default="retry policy and instructions")
    args = parser.parse_args()
    values = fixture(args.document_id, args.version_id)
    values.update({
        "s01BaseUrl": "http://127.0.0.1:8081",
        "s04BaseUrl": "http://127.0.0.1:8084",
        "s05BaseUrl": "http://127.0.0.1:8000",
        "gatewayBaseUrl": "http://127.0.0.1:8080",
        "queryText": json.dumps(args.query),
        "s03Basic": credentials(args.s03_secret_file, "s03"),
        "s05Basic": credentials(args.s05_secret_file, "s05"),
    })
    os.umask(0o077)
    with args.output.open("x", encoding="utf-8") as handle:
        json.dump({
            "name": "LIV-129 private", "_postman_variable_scope": "environment",
            "values": [{"key": key, "value": value, "type": "secret" if key.endswith("Basic") else "default",
                        "enabled": True} for key, value in values.items()],
        }, handle)
    print(f"Private environment created: {args.output}")


if __name__ == "__main__":
    main()
