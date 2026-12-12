import os
import time
from contextlib import asynccontextmanager
from http import HTTPStatus
from uuid import UUID, uuid4

from fastapi import FastAPI, Header, Request, Response, Security
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPBearer
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Histogram, generate_latest
from psycopg import Error as DatabaseError
from psycopg_pool import PoolTimeout

from .context_clients import ContextClients
from .context_contracts import (ContextFailure, IndexSyncRequest, Problem, ScopedRetrievalRequest,
                                ScopedRetrievalResult, SyncReceipt)
from .context_repository import ContextRepository
from .context_service import ContextService
from .workload_auth import INDEX_SYNC, RETRIEVAL, Transport, WorkloadAuth


class Runtime:
    def __init__(self, transport, repository, clients, auth):
        self.transport = transport
        self.repository = repository
        self.clients = clients
        self.auth = auth
        self.service = ContextService(repository, clients, auth)

    def close(self):
        self.repository.close()
        self.transport.close()


def create_runtime(expected_role="ld_s05_app"):
    transport = Transport()
    try:
        auth = WorkloadAuth(transport)
        clients = ContextClients(transport, auth)
        mode = os.getenv("S05_DB_SSLMODE", "verify-full")
        if mode != "verify-full" and not (transport.local_http and mode == "disable"):
            raise RuntimeError("S05 database TLS must verify the server hostname")
        database = os.environ["VECTOR_DB_NAME"]
        if database != "livingdocs_ai":
            raise RuntimeError("S05 context runtime must use livingdocs_ai")
        options = {"host": os.environ["VECTOR_DB_HOST"], "port": os.getenv("VECTOR_DB_PORT", "5432"),
                   "dbname": database, "user": os.environ["VECTOR_DB_USER"],
                   "password": os.environ["VECTOR_DB_PASSWORD"], "sslmode": mode, "connect_timeout": 3}
        if os.getenv("S05_DB_CA_PATH"):
            options["sslrootcert"] = os.environ["S05_DB_CA_PATH"]
        repository = ContextRepository(options)
        try:
            repository.verify_runtime_role(expected_role)
        except Exception:
            repository.close()
            raise
        return Runtime(transport, repository, clients, auth)
    except Exception:
        transport.close()
        raise


@asynccontextmanager
async def lifespan(application):
    runtime = create_runtime() if os.getenv("S05_INDEX_ENABLED", "false") == "true" else None
    application.state.context = runtime
    try:
        yield
    finally:
        if runtime:
            runtime.close()


app = FastAPI(title="LivingDocs AI Service", version="0.1.0", lifespan=lifespan)
health_requests = Counter("livingdocs_ai_health_requests_total", "Total S05 health requests")
http_requests = Histogram(
    "livingdocs_ai_http_request_duration_seconds", "S05 HTTP request latency by route template",
    ["method", "route", "status"], buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30),
)


def problem(request, code, status, detail=""):
    body = Problem(
        type="urn:livingdocs:problem:" + code.lower().replace("_", "-"),
        title=HTTPStatus(status).phrase, status=status, detail=detail or HTTPStatus(status).phrase,
        instance="urn:uuid:" + str(uuid4()), code=code, correlation_id=request.state.correlation,
    )
    return JSONResponse(status_code=status, content=body.model_dump(by_alias=True),
                        media_type="application/problem+json", headers={"Cache-Control": "no-store"})


class BoundedBody:
    """Enforce actual ASGI body bytes, including requests with no Content-Length."""
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["path"] not in (INDEX_SYNC, RETRIEVAL):
            await self.app(scope, receive, send)
            return
        body = bytearray()
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            body.extend(message.get("body", b""))
            if len(body) > 16384:
                request = Request(scope)
                request.state.correlation = str(uuid4())
                await problem(request, "REQUEST_TOO_LARGE", 413)(scope, receive, send)
                return
            if not message.get("more_body", False):
                break
        sent = False

        async def buffered():
            nonlocal sent
            if not sent:
                sent = True
                return {"type": "http.request", "body": bytes(body), "more_body": False}
            return await receive()

        await self.app(scope, buffered, send)


app.add_middleware(BoundedBody)


@app.middleware("http")
async def record_http_metrics(request: Request, call_next):
    started = time.perf_counter()
    status = 500
    try:
        request.state.correlation = str(UUID(request.headers.get("x-correlation-id", "")))
    except ValueError:
        request.state.correlation = str(uuid4())
    try:
        response = await call_next(request)
        status = response.status_code
        response.headers["X-Correlation-Id"] = request.state.correlation
        if request.url.path in (INDEX_SYNC, RETRIEVAL):
            response.headers["Cache-Control"] = "no-store"
        return response
    finally:
        template = getattr(request.scope.get("route"), "path", None) or "unmatched"
        if template != "/metrics":
            http_requests.labels(request.method, template, str(status)).observe(time.perf_counter() - started)


@app.exception_handler(ContextFailure)
async def context_error(request: Request, error: ContextFailure):
    return problem(request, error.code, error.status, error.detail)


@app.exception_handler(RequestValidationError)
async def validation_error(request: Request, error: RequestValidationError):
    # Pydantic's detailed errors include the raw input and are inappropriate here.
    return problem(request, "INVALID_REQUEST", 400)


@app.exception_handler(DatabaseError)
@app.exception_handler(PoolTimeout)
async def database_error(request: Request, error):
    return problem(request, "CONTEXT_STORE_UNAVAILABLE", 503)


def context_runtime(request: Request):
    runtime = request.app.state.context
    if runtime is None:
        raise ContextFailure(503, "CONTEXT_SERVICE_DISABLED")
    return runtime


service_bearer = HTTPBearer(auto_error=False, scheme_name="serviceAuth")
PROBLEMS = {status: {"description": HTTPStatus(status).phrase,
                    "content": {"application/problem+json": {"schema": Problem.model_json_schema(by_alias=True)}}}
            for status in (400, 401, 403, 404, 409, 413, 422, 429, 503)}


@app.post(INDEX_SYNC, operation_id="api169_post", response_model=SyncReceipt, status_code=202,
          dependencies=[Security(service_bearer)],
          responses={**PROBLEMS, 200: {"model": SyncReceipt, "description": "Terminal sync receipt"}})
def index_sync(payload: IndexSyncRequest, request: Request, response: Response,
               idempotency_key: UUID = Header(alias="Idempotency-Key")):
    runtime = context_runtime(request)
    authority = runtime.auth.caller(request, payload.scope)
    receipt = runtime.service.sync(payload, idempotency_key, authority)
    response.status_code = 202 if receipt.status.pending else 200
    return receipt


@app.post(RETRIEVAL, operation_id="api168_post", response_model=ScopedRetrievalResult,
          dependencies=[Security(service_bearer)], responses=PROBLEMS)
def retrieve(payload: ScopedRetrievalRequest, request: Request):
    runtime = context_runtime(request)
    authority = runtime.auth.caller(request, payload.scope)
    return runtime.service.retrieve(payload, authority)


@app.get("/health", tags=["Operations"])
def health():
    health_requests.inc()
    return {"status": "ok", "service": "livingdocs-ai"}


@app.get("/ready", include_in_schema=False)
def ready(request: Request):
    runtime = context_runtime(request)
    with runtime.repository.transaction() as conn:
        result = conn.execute("SELECT to_regclass('ai.index_sync_jobs') IS NOT NULL AS migrated").fetchone()
        if not result["migrated"]:
            raise ContextFailure(503, "CONTEXT_MIGRATION_REQUIRED")
    return {"status": "ok"}


@app.get("/metrics", include_in_schema=False)
def metrics():
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
