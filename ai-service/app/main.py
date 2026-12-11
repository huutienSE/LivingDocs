import time

from fastapi import FastAPI, Request
from fastapi.responses import Response
from prometheus_client import (
    CONTENT_TYPE_LATEST,
    Counter,
    Histogram,
    generate_latest,
)

# khởi tạo spring boot application
app = FastAPI(
    title = "LivingDocs AI Service",
    version = "0.1.0"
)

health_requests = Counter(
    "livingdocs_ai_health_requests_total",
    "Total S05 health requests",
)

# LIV-135 AI Runtime: latency HTTP theo route template (khong dung path that), method, status.
http_requests = Histogram(
    "livingdocs_ai_http_request_duration_seconds",
    "S05 HTTP request latency by route template",
    ["method", "route", "status"],
    buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30),
)


@app.middleware("http")
async def record_http_metrics(request: Request, call_next):
    started = time.perf_counter()
    status = 500
    try:
        response = await call_next(request)
        status = response.status_code
        return response
    finally:
        route = request.scope.get("route")
        template = getattr(route, "path", None) or "unmatched"
        if template != "/metrics":
            http_requests.labels(request.method, template, str(status)).observe(time.perf_counter() - started)

# @GetMapping("/health")
@app.get("/health", tags=["Operations"])
def health(): # method xu ly request
    # tra ve JSON response
    health_requests.inc()
    return{
        "status": "ok",
        "service": "livingdocs-ai"
    }

# prometheus metrics
@app.get("/metrics", include_in_schema=False)
def metrics():
    return Response(
        content=generate_latest(),
        media_type=CONTENT_TYPE_LATEST,
    )
