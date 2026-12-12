"""S01-issued workload credentials and current authority comparison."""
import os
import ssl
from dataclasses import dataclass
from pathlib import Path
from threading import Lock
from time import monotonic
from urllib.parse import urlsplit

import httpx
import jwt
from fastapi import Request

from .context_contracts import ContextFailure, Scope

RETRIEVAL = "/internal/v1/ai/context/retrieval"
INDEX_SYNC = "/internal/v1/ai/index-sync"
S04_CONTEXT = "/internal/v1/documents/context"
S05_AUDIENCE = "livingdocs-s05-internal"
S04_AUDIENCE = "livingdocs-s04-internal"
S01_TOKEN_PATH = "/internal/v1/auth/service-tokens"
EXECUTIONS = "/internal/v1/ai/executions"
OPERATIONS = {RETRIEVAL: "ai:context:retrieve", INDEX_SYNC: "ai:index-sync"}


@dataclass(frozen=True)
class Authority:
    binding_revision: int
    authz_revision: int

    @classmethod
    def from_claims(cls, claims):
        binding, authz = claims.get("binding_revision"), claims.get("authz_revision")
        if type(binding) is not int or binding < 1 or type(authz) is not int or authz < 0:
            raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
        return cls(binding, authz)

    def require_current(self, fresh):
        # Both stamps come from S01's background grant issuance in the same scope.
        if self != fresh:
            raise ContextFailure(409, "AUTHORITY_CHANGED", "Request a fresh workload token or start a new sync.")


class Transport:
    def __init__(self):
        self.local_http = os.getenv("S05_LOCAL_HTTP_ALLOWED", "false") == "true"
        ca = os.getenv("S05_TRUST_CA_PATH")
        self.ssl_context = ssl.create_default_context(cafile=ca or None)
        self.http = httpx.Client(verify=self.ssl_context, timeout=httpx.Timeout(7, connect=3),
                                 follow_redirects=False, trust_env=False)

    def trusted_url(self, url: str) -> str:
        parsed = urlsplit(url)
        allowed = {"http", "https"} if self.local_http else {"https"}
        if (parsed.scheme not in allowed or not parsed.hostname or parsed.username is not None
                or parsed.password is not None or parsed.fragment or parsed.query):
            raise RuntimeError("Configure trusted S05 upstream endpoints")
        return url

    def close(self):
        self.http.close()


class WorkloadAuth:
    def __init__(self, transport: Transport):
        self.transport = transport
        self.issuer = os.environ["S05_S01_ISSUER"]
        self.identity_url = transport.trusted_url(os.environ["S05_S01_BASE_URL"]).rstrip("/")
        self.jwks_url = transport.trusted_url(os.environ["S05_S01_JWKS_URI"])
        self.keys = {}
        self.keys_until = 0.0
        self.keys_lock = Lock()
        self.secret_path = Path(os.environ["S05_WORKLOAD_SECRET_PATH"])

    def signing_key(self, token):
        header = jwt.get_unverified_header(token)
        kid = header.get("kid")
        if header.get("alg") != "RS256" or not isinstance(kid, str) or not kid or len(kid) > 256:
            raise jwt.InvalidTokenError("Invalid signing key header")
        with self.keys_lock:
            if monotonic() >= self.keys_until:
                try:
                    response = self.transport.http.get(self.jwks_url, timeout=3)
                    response.raise_for_status()
                    if len(response.content) > 65536:
                        raise ValueError("Oversized JWKS")
                    jwks = jwt.PyJWKSet.from_dict(response.json())
                    self.keys = {key.key_id: key.key for key in jwks.keys
                                 if key.key_id and key.algorithm_name == "RS256"
                                 and key.public_key_use in (None, "sig")}
                    self.keys_until = monotonic() + 15
                except (httpx.HTTPError, ValueError, TypeError, jwt.PyJWTError) as error:
                    raise ContextFailure(503, "AUTHORITY_UNAVAILABLE") from error
            key = self.keys.get(kid)
            if key is None:
                raise jwt.InvalidTokenError("Unknown signing key")
            return key

    def decode(self, token, audience, subject, operation, path, scope=None, method="POST"):
        try:
            claims = jwt.decode(token, self.signing_key(token), algorithms=["RS256"], audience=audience,
                                issuer=self.issuer, options={"require": ["exp", "nbf", "iat", "jti", "sub", "aud"]})
        except jwt.PyJWTError as error:
            raise ContextFailure(401, "INVALID_WORKLOAD_TOKEN") from error
        # Nimbus serializes a single audience as a string; JWT also permits a list.
        if (claims.get("sub") != subject or claims.get("token_use") != "service"
                or claims.get("aud") not in (audience, [audience]) or claims.get("operation") != operation
                or claims.get("http_method") != method or claims.get("http_path") != path
                or "action" in claims or "actor_token_sha256" in claims):
            raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
        values = tuple(claims.get(key) for key in ("tenant_id", "workspace_id", "repository_connection_id"))
        if scope is not None:
            if values != tuple(map(str, scope.keys())):
                raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
            return Authority.from_claims(claims)
        try:
            signed_scope = Scope(tenant_id=values[0], workspace_id=values[1], repository_connection_id=values[2])
        except ValueError as error:
            raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED") from error
        if values != tuple(map(str, signed_scope.keys())):
            raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
        return signed_scope, Authority.from_claims(claims)

    def caller(self, request: Request, scope: Scope):
        return self.execution_caller(request, OPERATIONS[request.url.path], scope)

    def execution_caller(self, request: Request, operation: str, scope: Scope | None = None):
        prefix, _, access_token = request.headers.get("authorization", "").partition(" ")
        if prefix.lower() != "bearer" or not access_token or len(access_token) > 8192:
            raise ContextFailure(401, "WORKLOAD_TOKEN_REQUIRED")
        path = request.url.path
        if path.startswith(EXECUTIONS):
            raw_path = request.scope.get("raw_path")
            if (raw_path is not None and raw_path != path.encode("utf-8")) or request.url.query:
                raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
        return self.decode(access_token, S05_AUDIENCE, "workload:s03", operation, path, scope,
                           method=request.method)

    def current(self, scope: Scope):
        try:
            secret = self.secret_path.read_text(encoding="utf-8").strip()
            if not secret or len(secret) > 1024:
                raise ContextFailure(503, "WORKLOAD_CREDENTIAL_UNAVAILABLE")
            result = self.transport.http.post(
                self.identity_url + S01_TOKEN_PATH, auth=("s05", secret),
                json={"audience": S04_AUDIENCE, "operation": "document-context:read",
                      "method": "POST", "path": S04_CONTEXT, **scope.model_dump(by_alias=True, mode="json")})
            if result.status_code == 403:
                raise ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
            if result.status_code != 200:
                raise ContextFailure(503, "AUTHORITY_UNAVAILABLE")
            token = result.json()["data"]["accessToken"]
        except (OSError, UnicodeError, httpx.HTTPError, TypeError, KeyError, ValueError) as error:
            raise ContextFailure(503, "AUTHORITY_UNAVAILABLE") from error
        return token, self.decode(token, S04_AUDIENCE, "workload:s05", "document-context:read", S04_CONTEXT, scope)
