# LIV-135 — Prometheus + Grafana (local Compose)

Prometheus kéo metrics qua mạng nội bộ Docker. Grafana chỉ đọc Prometheus. Monitoring chết thì request nghiệp vụ vẫn chạy, chỉ có khoảng trống dữ liệu trên dashboard.

| Thành phần | URL trên host | Ghi chú |
| --- | --- | --- |
| Prometheus | http://127.0.0.1:9090 | Chỉ bind localhost, retention mặc định 7 ngày |
| Grafana | http://127.0.0.1:3001 | Bắt buộc đặt `GRAFANA_ADMIN_PASSWORD`; không có admin/admin |
| Gateway metrics | `api-gateway:9091/actuator/prometheus` | Management port. Port 8080 vẫn chặn `/actuator/**` |

Host vẫn map `127.0.0.1:9091` vì CI `auth-chain-ci` và các runbook đang gọi `http://127.0.0.1:9091/actuator/health`. Mapping này chỉ bind localhost.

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
docker compose --profile observability up -d prometheus grafana
docker compose --profile observability ps prometheus grafana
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

Đạt khi `api-gateway` và `prometheus` đều `up`. Mở Grafana → folder **LivingDocs** → dashboard **System Health** và **API Gateway**.

## 4. Nội dung

| File | Vai trò |
| --- | --- |
| `prometheus/prometheus.yml` | Scrape 15s; job `api-gateway`. S01–S05 bổ sung ở PR Service Monitoring |
| `prometheus/alerts.yml` | ServiceDown, GatewaySystemFailureRateHigh (chỉ 5xx), GatewayLatencyP95High, JvmHeapHigh |
| `grafana/provisioning/` | Datasource uid `prometheus`, provider dashboard từ file |
| `grafana/dashboards/*.json` | System Health, API Gateway. Sửa trong repo, không sửa trên UI |

Quy tắc nhãn: không dùng tenantId, userId, documentId, workspaceId, jobId, SHA, correlationId làm label. `scripts/validate_monitoring_dashboards.py` kiểm tra điều này trong CI.

Ngưỡng alert là giá trị ban đầu cho demo, điều chỉnh theo evidence thực tế. Alert chỉ xem trên Prometheus/Grafana, chưa gửi Discord/email.
