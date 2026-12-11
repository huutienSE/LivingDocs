#!/usr/bin/env python3
"""Create a private environment for the real Collection acceptance run."""

import argparse
import getpass
import json
import os
import secrets
import sys
from pathlib import Path
import tempfile
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
import uuid


def request(base, path, *, body=None, token=None, method=None, extra_headers=None):
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
    headers.update(extra_headers or {})
    req = Request(base + path, method=method, headers=headers,
                  data=None if body is None else json.dumps(body).encode())
    try:
        with urlopen(req, timeout=10) as response:
            return None if response.status == 204 else json.load(response).get("data")
    except HTTPError as exc:
        try:
            problem = json.load(exc)
        except ValueError:
            problem = {}
        correlation = problem.get("correlationId") or exc.headers.get("X-Correlation-ID")
        raise SystemExit(f"{path} returned HTTP {exc.code} ({problem.get('code', 'unknown')}, correlation={correlation}).") from None
    except URLError:
        raise SystemExit(f"Could not reach the Gateway at {base}.") from None


def login(base, label):
    email = input(f"{label} email: ").strip()
    password = getpass.getpass(f"{label} password: ")
    token = request(base, "/api/v1/auth/login", body={"email": email, "password": password})["accessToken"]
    return token, request(base, "/api/v1/users/me/access-context", token=token)


def new_identity(base, suffix):
    credentials = {"email": f"liv195-{suffix}-{uuid.uuid4().hex[:10]}@example.test",
                   "password": secrets.token_urlsafe(24) + "Aa1!"}
    request(base, "/api/v1/auth/register", body=credentials)
    return credentials, request(base, "/api/v1/auth/login", body=credentials)["accessToken"]


def idempotency():
    return {"Idempotency-Key": str(uuid.uuid4())}


def provision_fixture(base, admin_token):
    owner, owner_token = new_identity(base, "owner")
    created = request(base, "/api/v1/tenant-provisioning-requests", token=owner_token,
                      body={"organizationName": f"LIV-195 Collections {uuid.uuid4().hex[:10]}"},
                      extra_headers=idempotency())
    identifier = created["requestId"]
    pending = request(base, "/api/v1/platform/tenant-provisioning-requests?status=PENDING&size=100",
                      token=admin_token)
    submitted = next(row for row in pending["items"] if row["requestId"] == identifier)
    approved = request(base, f"/api/v1/platform/tenant-provisioning-requests/{identifier}/decisions",
                       token=admin_token, body={"decision": "APPROVE", "reason": "LIV-195 Collection acceptance",
                                                "expectedVersion": submitted["version"]},
                       extra_headers=idempotency())
    tenant = request(base, "/api/v1/platform/tenants", token=admin_token,
                     body={"approvedProvisionRequestId": identifier, "expectedVersion": approved["version"]},
                     extra_headers=idempotency())["tenantId"]
    tenant_path = f"/api/v1/tenants/{tenant}"
    workspace = request(base, tenant_path + "/workspaces", token=owner_token,
                        body={"name": "Collection acceptance"}, extra_headers=idempotency())["workspaceId"]
    other_workspace = request(base, tenant_path + "/workspaces", token=owner_token,
                              body={"name": "Out-of-scope workspace"}, extra_headers=idempotency())["workspaceId"]
    membership_path = tenant_path + f"/workspaces/{workspace}/memberships"
    actors = {}
    for suffix, role in (("lead", "TECHNICAL_LEAD"), ("member", "DEVELOPER"),
                         ("staff", "STAFF"), ("manager", "MANAGER"), ("roleless", None)):
        credentials, token = new_identity(base, suffix)
        request(base, tenant_path + "/invitations", token=owner_token, body={"email": credentials["email"]})
        invitations = request(base, "/api/v1/users/me/tenant-invitations", token=token)
        invitation = next(item["invitationId"] for item in invitations if item["tenantId"] == tenant)
        membership = request(base, f"/api/v1/users/me/tenant-invitations/{invitation}/accept",
                             method="POST", token=token)["membershipId"]
        workspace_member = request(base, membership_path, token=owner_token,
                                   body={"tenantMembershipId": membership})["workspaceMembershipId"]
        if role:
            request(base, membership_path + f"/{workspace_member}/roles", method="PUT", token=owner_token,
                    body={"roleCodes": [role]}, extra_headers={"If-Match": '"0"'})
        actor_context = request(base, "/api/v1/users/me/access-context", token=token)
        if workspace not in actor_context.get("activeWorkspaceIds", []):
            raise SystemExit(f"API-038 did not return active membership for the {suffix} fixture.")
        actors[suffix] = {"credentials": credentials, "jwt": token, "workspaceMembershipId": workspace_member,
                          "identityId": actor_context["identityId"]}
    return {"tenantId": tenant, "workspaceId": workspace, "outOfScopeWorkspaceId": other_workspace,
            "requestId": identifier, "owner": owner, "ownerJwt": owner_token, "actors": actors}


def private_json(path, document):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as output:
        json.dump(document, output, indent=2)
        output.write("\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace-id", type=uuid.UUID, help="Select a Workspace when both actors share several")
    parser.add_argument("--provision-fixture", action="store_true",
                        help="Use a Platform Admin to create a disposable Tenant and its Workspace over HTTP")
    options = parser.parse_args()
    base = "http://127.0.0.1:8080"
    if not os.isatty(0):
        parser.error("Run in a terminal for hidden password input.")

    fixture = None
    if options.provision_fixture:
        if options.workspace_id:
            parser.error("--provision-fixture and --workspace-id are mutually exclusive.")
        admin_token, admin_context = login(base, "Platform Admin")
        authority = admin_context.get("platformAuthority") or {}
        if not {"PLATFORM_TENANT_PROVISION", "PLATFORM_INITIAL_OWNER_ASSIGN"} <= set(authority.get("permissions", [])):
            parser.error("The existing Admin lacks API-015 permissions.")
        fixture = provision_fixture(base, admin_token)
        workspace, tenant = fixture["workspaceId"], fixture["tenantId"]
        out_of_scope = fixture["outOfScopeWorkspaceId"]
        lead_token = fixture["actors"]["lead"]["jwt"]
        member_token = fixture["actors"]["member"]["jwt"]
    else:
        lead_token, lead = login(base, "Technical Lead")
        member_token, member = login(base, "Workspace member")
        if lead["identityId"] == member["identityId"] or not lead["tenantId"] or lead["tenantId"] != member["tenantId"]:
            parser.error("Use two different identities from the same active Tenant.")
        member_workspaces = set(member.get("activeWorkspaceIds", []))
        member_create = {grant["workspaceId"] for grant in member["workspaceGrants"]
                         if "COLLECTION_CREATE" in grant["permissions"]}
        lead_create = {grant["workspaceId"] for grant in lead["workspaceGrants"]
                       if "COLLECTION_CREATE" in grant["permissions"]}
        shared = (lead_create & member_workspaces) - member_create
        if options.workspace_id:
            shared &= {str(options.workspace_id)}
        if len(shared) != 1:
            parser.error(f"Expected one shared Workspace with distinct permissions. Available: {', '.join(sorted(shared)) or 'none'}.")
        workspace, tenant = next(iter(shared)), lead["tenantId"]
        out_of_scope = str(uuid.uuid4())

    name = f"LIV-195 Collection {uuid.uuid4().hex[:12]}"
    values = {"gatewayUrl": base, "workspaceId": workspace, "tenantId": tenant,
              "outOfScopeWorkspaceId": out_of_scope, "leadJwt": lead_token, "memberJwt": member_token,
              "collectionName": name, "duplicateName": name.lower()}
    path = Path(tempfile.mkdtemp(prefix="liv195-collections-postman-")) / "PRIVATE.postman_environment.json"
    document = {"name": "LIV-195 local private", "_postman_variable_scope": "environment",
                "values": [{"key": key, "value": value, "enabled": True, "type": "secret" if key.endswith("Jwt") else "default"}
                           for key, value in values.items()]}
    private_json(path, document)
    if fixture:
        private_json(path.parent / "PRIVATE.fixture.json", fixture)
        print(f"Tenant/Workspace fixture ready: {tenant} / {workspace}", file=sys.stderr)
    print(path)


if __name__ == "__main__":
    main()
