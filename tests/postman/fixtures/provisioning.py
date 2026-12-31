"""Platform profiles and explicit, isolated workspace provisioning."""

import argparse
import getpass
import json
import os
from pathlib import Path
import secrets
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlparse
from urllib.request import Request, urlopen
import uuid


def loopback_origin(value):
    candidate = value.rstrip("/")
    url = urlparse(candidate)
    if (
        url.scheme not in {"http", "https"}
        or url.hostname not in {"localhost", "127.0.0.1", "::1"}
        or url.username
        or url.password
        or url.query
        or url.fragment
        or url.path
    ):
        raise argparse.ArgumentTypeError("Expected a loopback HTTP(S) origin")
    return candidate


def fixture_password():
    return secrets.token_urlsafe(24) + "Aa1!"


def ci_admin(gateway):
    email = f"liv191-ci-admin-{uuid.uuid4()}@example.test"
    password = fixture_password()
    request = Request(
        gateway + "/api/v1/auth/register",
        data=json.dumps({"email": email, "password": password}).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urlopen(request, timeout=10) as response:
        identity = str(uuid.UUID(json.load(response)["data"]["identityId"]))
    return email, password, identity


def request(base, path, *, body=None, token=None, method=None, extra_headers=None):
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
    headers.update(extra_headers or {})
    req = Request(
        base + path, method=method, headers=headers, data=None if body is None else json.dumps(body).encode()
    )
    try:
        with urlopen(req, timeout=10) as response:
            return None if response.status == 204 else json.load(response).get("data")
    except HTTPError as exc:
        try:
            problem = json.load(exc)
        except ValueError:
            problem = {}
        correlation = problem.get("correlationId") or exc.headers.get("X-Correlation-ID")
        raise SystemExit(
            f"{path} returned HTTP {exc.code} ({problem.get('code', 'unknown')}, correlation={correlation})."
        ) from None
    except URLError:
        raise SystemExit(f"Could not reach the Gateway at {base}.") from None


def login(base, label):
    email = input(f"{label} email: ").strip()
    password = getpass.getpass(f"{label} password: ")
    token = request(base, "/api/v1/auth/login", body={"email": email, "password": password})["accessToken"]
    return token, request(base, "/api/v1/users/me/access-context", token=token)


def new_identity(base, suffix):
    credentials = {
        "email": f"liv195-{suffix}-{uuid.uuid4().hex[:10]}@example.test",
        "password": secrets.token_urlsafe(24) + "Aa1!",
    }
    request(base, "/api/v1/auth/register", body=credentials)
    return credentials, request(base, "/api/v1/auth/login", body=credentials)["accessToken"]


def idempotency():
    return {"Idempotency-Key": str(uuid.uuid4())}


def provision_fixture(base, admin_token):
    owner, owner_token = new_identity(base, "owner")
    created = request(
        base,
        "/api/v1/tenant-provisioning-requests",
        token=owner_token,
        body={"organizationName": f"LIV-195 Collections {uuid.uuid4().hex[:10]}"},
        extra_headers=idempotency(),
    )
    identifier = created["requestId"]
    pending = request(
        base, "/api/v1/platform/tenant-provisioning-requests?status=PENDING&size=100", token=admin_token
    )
    submitted = next(row for row in pending["items"] if row["requestId"] == identifier)
    approved = request(
        base,
        f"/api/v1/platform/tenant-provisioning-requests/{identifier}/decisions",
        token=admin_token,
        body={
            "decision": "APPROVE",
            "reason": "LIV-195 Collection acceptance",
            "expectedVersion": submitted["version"],
        },
        extra_headers=idempotency(),
    )
    tenant = request(
        base,
        "/api/v1/platform/tenants",
        token=admin_token,
        body={"approvedProvisionRequestId": identifier, "expectedVersion": approved["version"]},
        extra_headers=idempotency(),
    )["tenantId"]
    tenant_path = f"/api/v1/tenants/{tenant}"
    workspace = request(
        base,
        tenant_path + "/workspaces",
        token=owner_token,
        body={"name": "Collection acceptance"},
        extra_headers=idempotency(),
    )["workspaceId"]
    other_workspace = request(
        base,
        tenant_path + "/workspaces",
        token=owner_token,
        body={"name": "Out-of-scope workspace"},
        extra_headers=idempotency(),
    )["workspaceId"]
    membership_path = tenant_path + f"/workspaces/{workspace}/memberships"
    actors = {}
    for suffix, role in (
        ("lead", "TECHNICAL_LEAD"),
        ("member", "DEVELOPER"),
        ("staff", "STAFF"),
        ("manager", "MANAGER"),
        ("roleless", None),
    ):
        credentials, token = new_identity(base, suffix)
        request(base, tenant_path + "/invitations", token=owner_token, body={"email": credentials["email"]})
        invitations = request(base, "/api/v1/users/me/tenant-invitations", token=token)
        invitation = next(item["invitationId"] for item in invitations if item["tenantId"] == tenant)
        membership = request(
            base, f"/api/v1/users/me/tenant-invitations/{invitation}/accept", method="POST", token=token
        )["membershipId"]
        workspace_member = request(
            base, membership_path, token=owner_token, body={"tenantMembershipId": membership}
        )["workspaceMembershipId"]
        if role:
            request(
                base,
                membership_path + f"/{workspace_member}/roles",
                method="PUT",
                token=owner_token,
                body={"roleCodes": [role]},
                extra_headers={"If-Match": '"0"'},
            )
        actor_context = request(base, "/api/v1/users/me/access-context", token=token)
        if workspace not in actor_context.get("activeWorkspaceIds", []):
            raise SystemExit(f"API-038 did not return active membership for the {suffix} fixture.")
        actors[suffix] = {
            "credentials": credentials,
            "jwt": token,
            "workspaceMembershipId": workspace_member,
            "identityId": actor_context["identityId"],
        }
    return {
        "tenantId": tenant,
        "workspaceId": workspace,
        "outOfScopeWorkspaceId": other_workspace,
        "requestId": identifier,
        "owner": owner,
        "ownerJwt": owner_token,
        "actors": actors,
    }


def workspace_collections(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument(
        "--workspace-id", type=uuid.UUID, help="Select a Workspace when both actors share several"
    )
    parser.add_argument(
        "--provision-fixture",
        action="store_true",
        help="Use a Platform Admin to create a disposable Tenant and its Workspace over HTTP",
    )
    parser.add_argument("--gateway-url", type=loopback_origin, default="http://127.0.0.1:8080")
    options = parser.parse_args(argv)
    base = options.gateway_url
    if not os.isatty(0):
        parser.error("Run in a terminal for hidden password input.")

    fixture = None
    if options.provision_fixture:
        if urlparse(base).port in (None, 80, 443, 3000, 8080, 8081, 8082, 8083, 8084):
            parser.error("Use a dedicated fixture gateway port for provisioning")
        if options.workspace_id:
            parser.error("--provision-fixture and --workspace-id are mutually exclusive.")
        admin_token, admin_context = login(base, "Platform Admin")
        authority = admin_context.get("platformAuthority") or {}
        if not {"PLATFORM_TENANT_PROVISION", "PLATFORM_INITIAL_OWNER_ASSIGN"} <= set(
            authority.get("permissions", [])
        ):
            parser.error("The existing Admin lacks API-015 permissions.")
        fixture = provision_fixture(base, admin_token)
        workspace, tenant = fixture["workspaceId"], fixture["tenantId"]
        out_of_scope = fixture["outOfScopeWorkspaceId"]
        lead_token = fixture["actors"]["lead"]["jwt"]
        member_token = fixture["actors"]["member"]["jwt"]
    else:
        lead_token, lead = login(base, "Technical Lead")
        member_token, member = login(base, "Workspace member")
        if (
            lead["identityId"] == member["identityId"]
            or not lead["tenantId"]
            or lead["tenantId"] != member["tenantId"]
        ):
            parser.error("Use two different identities from the same active Tenant.")
        member_workspaces = set(member.get("activeWorkspaceIds", []))
        member_create = {
            grant["workspaceId"]
            for grant in member["workspaceGrants"]
            if "COLLECTION_CREATE" in grant["permissions"]
        }
        lead_create = {
            grant["workspaceId"]
            for grant in lead["workspaceGrants"]
            if "COLLECTION_CREATE" in grant["permissions"]
        }
        shared = (lead_create & member_workspaces) - member_create
        if options.workspace_id:
            shared &= {str(options.workspace_id)}
        if len(shared) != 1:
            parser.error("Expected one shared Workspace with distinct permissions.")
        workspace, tenant = next(iter(shared)), lead["tenantId"]
        out_of_scope = str(uuid.uuid4())

    name = f"LIV-195 Collection {uuid.uuid4().hex[:12]}"
    values = {
        "gatewayUrl": base,
        "workspaceId": workspace,
        "tenantId": tenant,
        "outOfScopeWorkspaceId": out_of_scope,
        "leadJwt": lead_token,
        "memberJwt": member_token,
        "collectionName": name,
        "duplicateName": name.lower(),
    }
    return values, fixture


def platform(profile, argv):
    parser = argparse.ArgumentParser(prog=f"prepare --profile {profile}", allow_abbrev=False)
    if profile == "platform-requests":
        parser.parse_args(argv)
        return {
            "gatewayUrl": "http://127.0.0.1:8080",
            "emailA": f"liv190-a-{uuid.uuid4()}@example.test",
            "emailB": f"liv190-b-{uuid.uuid4()}@example.test",
            "passwordA": secrets.token_urlsafe(24) + "Aa1!",
            "passwordB": secrets.token_urlsafe(24) + "Aa1!",
            "requestKey": str(uuid.uuid4()),
            "secondKey": str(uuid.uuid4()),
        }
    parser.add_argument("--gateway-url", type=loopback_origin, default="http://127.0.0.1:8080")
    if profile == "platform-admin":
        parser.add_argument("--origin", type=loopback_origin, default="http://localhost:3000")
    if profile == "provisioning-decisions":
        parser.add_argument("--ci", action="store_true")
    else:
        parser.add_argument("--admin-environment", type=Path)
    args = parser.parse_args(argv)
    gateway = args.gateway_url
    admin_id = ""
    if getattr(args, "ci", False):
        if os.environ.get("GITHUB_ACTIONS") != "true" or gateway != "http://127.0.0.1:8080":
            parser.error("CI registration requires the isolated Actions fixture")
        email, password, admin_id = ci_admin(gateway)
    elif getattr(args, "admin_environment", None):
        path = args.admin_environment
        if path.is_symlink() or not path.is_file() or path.stat().st_mode & 0o077:
            parser.error("Admin environment must be a regular owner-only file")
        entries = json.loads(path.read_text(encoding="utf-8"))["values"]
        values = {v["key"]: v["value"] for v in entries if v.get("enabled", True)}
        if len(values) != len(entries) or values.get("gatewayUrl", gateway) != gateway:
            parser.error("Ambiguous credentials or incorrect Gateway")
        email, password = values.get("adminEmail"), values.get("adminPassword")
    else:
        with open("/dev/tty", encoding="utf-8") as terminal:
            print("Platform Admin email: ", file=sys.stderr, end="", flush=True)
            email = terminal.readline().strip()
        password = getpass.getpass("Platform Admin password: ")
    if not email or not password:
        parser.error("Platform Admin credentials are required")
    tag = uuid.uuid4().hex[:12]
    if profile == "platform-admin":
        return {
            "gatewayUrl": args.gateway_url,
            "origin": args.origin,
            "adminEmail": email,
            "adminPassword": password,
            "tenantName": f"LIV-194 acceptance {tag}",
            **{
                f"{actor}Email": f"liv194-{actor.lower()}-{tag}@example.test"
                for actor in ("owner", "member", "temporaryAdmin")
            },
            **{
                f"{actor}Password": secrets.token_urlsafe(24) + "Aa1!"
                for actor in ("owner", "member", "temporaryAdmin")
            },
            **{key: str(uuid.uuid4()) for key in ("submitKey", "decisionKey", "provisionKey")},
        }
    if profile == "provision-tenant":
        return {
            "gatewayUrl": gateway,
            "adminEmail": email,
            "adminPassword": password,
            "requesterEmail": f"liv192-requester-{tag}@example.test",
            "requesterPassword": secrets.token_urlsafe(24) + "Aa1!",
            "joinerEmail": f"liv192-joiner-{tag}@example.test",
            "joinerPassword": secrets.token_urlsafe(24) + "Aa1!",
            "tenantName": f"LIV-192 provision {tag}",
            "invalidatedName": f"LIV-192 invalidation {tag}",
            "workspaceName": f"LIV-192 Workspace {tag}",
            **{
                key: str(uuid.uuid4())
                for key in (
                    "submitKey",
                    "approveKey",
                    "provisionKey",
                    "alternateProvisionKey",
                    "invalidSubmitKey",
                    "invalidApproveKey",
                    "invalidProvisionKey",
                    "workspaceKey",
                )
            },
        }
    if profile == "provisioning-decisions":
        return {
            "gatewayUrl": gateway,
            "adminEmail": email,
            "adminPassword": password,
            "adminIdentityId": admin_id,
            "requesterEmail": f"liv191-requester-{tag}@example.test",
            "requesterPassword": fixture_password(),
            "otherEmail": f"liv191-other-{tag}@example.test",
            "otherPassword": fixture_password(),
            "approvalOrganization": f"LIV-191 approval {tag}",
            "rejectionOrganization": f"LIV-191 rejection {tag}",
            **{
                key: str(uuid.uuid4())
                for key in (
                    "adminSubmitKey",
                    "approvalSubmitKey",
                    "approvalDecisionKey",
                    "staleKey",
                    "rejectionSubmitKey",
                    "rejectionDecisionKey",
                    "resubmitKey",
                    "closeResubmissionKey",
                )
            },
        }
    parser.error("Unknown provisioning profile")
