# LIV-135 — Prometheus + Grafana (local Compose)

Prometheus kéo metrics qua mạng nội bộ Docker. Grafana chỉ đọc Prometheus. Monitoring chết thì request nghiệp vụ vẫn chạy, chỉ có khoảng trống dữ liệu trên dashboard.

| Thành phần | URL trên host | Ghi chú |
| --- | --- | --- |
| Prometheus | http://127.0.0.1:9090 | Chỉ bind localhost, retention mặc định 7 ngày |
| Grafana | http://127.0.0.1:3001 | Bắt buộc đặt `GRAFANA_ADMIN_PASSWORD`; không có admin/admin |
| Gateway metrics | `api-gateway:9091/actuator/prometheus` | Management port. Port 8080 vẫn chặn `/actuator/**` |
| S01–S04 metrics | `9092` / `9093` / `9094` / `9095` `/actuator/prometheus` | `MANAGEMENT_SERVER_PORT` trong Compose; business port 8081–8084 chặn `/actuator/prometheus` |
| S05 metrics | `ai-service:8000/metrics` | prometheus-client; S05 không có route qua Gateway |
| postgres-exporter | `postgres-exporter:9187` | Không publish ra host |

Host vẫn map `127.0.0.1:9091` vì CI `auth-chain-ci` và các runbook đang gọi `http://127.0.0.1:9091/actuator/health`. Mapping này chỉ bind localhost. S01–S04 map tương tự `127.0.0.1:9092–9095` để kiểm tra health trong Compose.

Chạy jar trực tiếp (không Compose) mà không đặt `MANAGEMENT_SERVER_PORT` thì actuator vẫn ở business port như trước, health vẫn mở, nhưng `/actuator/prometheus` bị chặn. Script và test cũ gọi `/actuator/health` trên business port không bị ảnh hưởng.

## 1. Cấu hình `.env`

Trong `infrastructure/docker/.env` (không commit file này):

```text
GRAFANA_ADMIN_USER=ld-admin
GRAFANA_ADMIN_PASSWORD=<mật khẩu riêng>
```

Để trống `GRAFANA_ADMIN_PASSWORD` thì container Grafana dừng ngay với lỗi `GRAFANA_ADMIN_PASSWORD is required`.

## 2. Chạy

Từ `infrastructure/docker`, sau khi stack services + gateway đã chạy như bình thường:

```text
docker compose --profile observability up -d prometheus grafana postgres-exporter
docker compose --profile observability ps prometheus grafana postgres-exporter
```

Lệnh giống nhau trên macOS và Windows PowerShell.

## 3. Kiểm tra

macOS zsh:

```zsh
curl -fsS http://127.0.0.1:9090/-/ready
curl -fsS 'http://127.0.0.1:9090/api/v1/targets' | python3 -c "import json,sys;[print(t['labels']['job'],t['health']) for t in json.load(sys.stdin)['data']['activeTargets']]"
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/actuator/prometheus   # phải là 401/403
```

Windows PowerShell:

```powershell
Invoke-RestMethod http://127.0.0.1:9090/-/ready
(Invoke-RestMethod http://127.0.0.1:9090/api/v1/targets).data.activeTargets | Select-Object @{n='job';e={$_.labels.job}}, health
try { Invoke-WebRequest http://127.0.0.1:8080/actuator/prometheus -UseBasicParsing } catch { $_.Exception.Response.StatusCode.value__ }   # phải là 401/403
```

Đạt khi các target đang chạy đều `up` (Gateway, S01–S05, postgres-exporter). Mở Grafana → folder **LivingDocs**: **System Health**, **API Gateway**, **Database**, **AI Runtime**, **Business Flow**. Event Pipeline và Analysis Processing để DEFERRED (Phase D), không có dashboard số giả.

## 4. Nội dung

| File | Vai trò |
| --- | --- |
| `prometheus/prometheus.yml` | Scrape 15s: Gateway, S01–S05, postgres-exporter |
| `prometheus/alerts.yml` | ServiceDown, GatewaySystemFailureRateHigh (chỉ 5xx), GatewayLatencyP95High, JvmHeapHigh, DbPoolSaturated, LoginFailureSpike |
| `grafana/provisioning/` | Datasource uid `prometheus`, provider dashboard từ file |
| `grafana/dashboards/*.json` | System Health, API Gateway, Database, AI Runtime, Business Flow. Sửa trong repo, không sửa trên UI |

Metric nghiệp vụ (LIV-198):

| Metric | Nhãn | Ý nghĩa |
| --- | --- | --- |
| `livingdocs_auth_requests_total` | `flow` (login/refresh), `outcome` | Kết quả API-001/API-004 theo HTTP status cuối cùng |
| `livingdocs_review_decisions_total` | `stage` (staff/manager), `decision`, `from_state`, `to_state` | Chỉ tăng sau khi transaction ghi quyết định commit; replay và rollback không tính |
| `livingdocs_ai_http_request_duration_seconds` | `method`, `route` (template), `status` | Latency HTTP của S05 |

Các series được đăng ký sẵn ở giá trị 0 để `increase()` tính cả sự kiện đầu tiên sau khi service khởi động.

`postgres-exporter` trong Compose local dùng tài khoản `POSTGRES_USER`. Môi trường thật cần một role riêng có `pg_monitor`.

Quy tắc nhãn: không dùng tenantId, userId, documentId, workspaceId, jobId, SHA, correlationId làm label. `scripts/validate_monitoring_dashboards.py` kiểm tra điều này trong CI.

Ngưỡng alert là giá trị ban đầu cho demo, điều chỉnh theo evidence thực tế. Alert chỉ xem trên Prometheus/Grafana, chưa gửi Discord/email.
