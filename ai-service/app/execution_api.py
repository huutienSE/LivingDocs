"""Internal C3 execution routes for S03."""
from http import HTTPStatus
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Header, Request, Response, Security
from fastapi.security import HTTPBearer

from .context_contracts import ContextFailure, Problem
from .execution_contracts import Cancellation, ExecutionRequest, ExecutionResult, ExecutionView
from .workload_auth import EXECUTIONS

router = APIRouter(prefix=EXECUTIONS, tags=["S05 Internal"])
bearer = Security(HTTPBearer(auto_error=False, scheme_name="serviceAuth"))
problems = {status: {"description": HTTPStatus(status).phrase,
                     "content": {"application/problem+json": {"schema": Problem.model_json_schema(by_alias=True)}}}
            for status in (400, 401, 403, 404, 409, 413, 422, 503)}


def runtime(request):
    value = request.app.state.context
    if value is None or value.executions is None:
        raise ContextFailure(503, "EXECUTION_SERVICE_DISABLED")
    return value


@router.post("", operation_id="api164_post", status_code=202, response_model=ExecutionView,
             responses={**problems, 200: {"model": ExecutionView, "description": "Terminal execution replay"}},
             dependencies=[bearer])
def admit(payload: ExecutionRequest, request: Request, response: Response,
          idempotency_key: Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=128,
                                                pattern=r"^[A-Za-z0-9._:-]+$")]):
    value = runtime(request)
    authority = value.auth.execution_caller(request, "ai:execution:create", payload.scope)
    receipt = value.executions.admit(payload, idempotency_key, authority, request.state.correlation)
    response.status_code = 202 if receipt.status.pending else 200
    return receipt


@router.get("/{executionId}", operation_id="api165_get", response_model=ExecutionView,
            responses=problems, dependencies=[bearer])
def status(executionId: UUID, request: Request):
    value = runtime(request)
    scope, authority = value.auth.execution_caller(request, "ai:execution:status")
    return value.executions.status(scope, executionId, authority)


@router.get("/{executionId}/result", operation_id="api166_get", response_model=ExecutionResult,
            responses=problems, dependencies=[bearer])
def result(executionId: UUID, request: Request):
    value = runtime(request)
    scope, authority = value.auth.execution_caller(request, "ai:execution:result")
    return value.executions.result(scope, executionId, authority)


@router.post("/{executionId}/cancel", operation_id="api167_post", response_model=ExecutionView,
             responses=problems, dependencies=[bearer])
def cancel(executionId: UUID, payload: Cancellation, request: Request):
    value = runtime(request)
    scope, authority = value.auth.execution_caller(request, "ai:execution:cancel")
    return value.executions.cancel(scope, executionId, authority, payload.reason)
