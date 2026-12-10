# LIV-192 · Flow 1 — Platform Admin provision Tenant

API-015 nhận `approvedProvisionRequestId`, `expectedVersion` và UUID `Idempotency-Key`. S01 lấy tên Tenant và Initial Owner từ request đã được duyệt. Platform Admin cần đồng thời `PLATFORM_TENANT_PROVISION` và `PLATFORM_INITIAL_OWNER_ASSIGN`, kể cả khi replay.

| Kết quả | HTTP | Dữ liệu đã commit |
| --- | --- | --- |
| Provision thành công | `201` | Tenant, membership, `TENANT_OWNER`, request `PROVISIONED`, receipt và audit |
| Replay kết quả provision | `200` | Trả lại kết quả từ receipt |
| Requester mất eligibility | `409` | Request `INVALIDATED`, receipt và audit, giữ approval ban đầu |
| Replay kết quả invalidation | `409` | Trả lại cùng outcome từ receipt |
| Sai version, key trùng với payload khác hoặc lỗi authority | Theo problem code | Transaction không ghi outcome |

## Nâng cấp stack `livingdocs`

Yêu cầu PostgreSQL 17, PostgreSQL và Redis đang chạy, `.env` hiện tại hợp lệ và một Platform Admin ACTIVE có hai permission ở trên. Lấy đúng các Compose file đang dùng trước khi rebuild. Các lệnh bên dưới dùng project `livingdocs` và giữ nguyên DB volume.

```bash
cd infrastructure/docker
export S01_OPERATOR_DB_LOGIN=config_only
export S01_OPERATOR_DB_PASSWORD=config_only

liv192_s01_container="$(docker compose -p livingdocs --profile services ps -q identity-organization-service)"
liv192_compose_files="$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project.config_files" }}' "$liv192_s01_container")" &&
  test -n "$liv192_compose_files" &&
  export COMPOSE_FILE="${liv192_compose_files//,/:}" &&
  docker compose -p livingdocs --profile services --profile gateway config --quiet
```

Chạy preflight bằng DBA hiện có trước khi cập nhật S01. Với cài mới, tạo app/migrator và existing HTTP writer trước theo [Docker README](../../../infrastructure/docker/README.md).

```bash
docker compose -p livingdocs exec -T postgres sh -c \
  'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
  < platform-provisioning-writer-role.sql &&
docker compose -p livingdocs --profile services --profile gateway \
  up -d --build --no-deps identity-organization-service api-gateway
docker compose -p livingdocs --profile services --profile gateway ps
```

Sau khi S01 lên, kiểm tra Flyway. Version `16` phải có `success = t` và `installed_by = ld_s01_migrator`.

```bash
docker compose -p livingdocs exec -T postgres sh -c \
  'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
SELECT installed_rank, version, description, installed_by, success
FROM identity.flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 3;
SQL
```

## Newman và Postman trên Gateway thật

Từ root repository, chạy helper và nhập email/mật khẩu của Platform Admin hiện có. Helper sinh fixture riêng cho mỗi lần chạy, lưu file JSON quyền `0600` ngoài repo và in đường dẫn. Newman tạo requester mới qua HTTP và đi qua cả nhánh provision thành công lẫn nhánh invalidation bằng luồng invitation thật.

```bash
liv192_env="$(python3 tests/postman/setup-flow1-platform-provision-tenant-env.py)" && \
  npx --offline newman@6.2.3 run \
    tests/postman/flow1-platform-provision-tenant.postman_collection.json \
    --environment "$liv192_env" --bail --reporters cli
```

Máy chưa cache Newman có thể dùng `npx --yes newman@6.2.3` cùng các tham số. Có thể truyền `--admin-environment "$liv191_env"` nếu đã có file credentials LIV-191 thuộc user hiện tại và có quyền `0600`. Để chạy trong Postman, import collection và **file environment mới**, chọn environment `LIV-192 local private`, rồi chạy toàn bộ collection theo thứ tự. Mỗi lần chạy tạo dữ liệu có prefix `LIV-192`. Giữ file credentials ở máy local.

## Chrome acceptance

Từ root repository, mở một terminal frontend và hai phiên browser riêng cho requester và Platform Admin.

```bash
cd frontend
VITE_GATEWAY_URL=http://127.0.0.1:8080 npm run dev -- --host 127.0.0.1
```

1. Mở `http://localhost:3000`, đăng ký requester mới và gửi provisioning request với tên Tenant riêng.
2. Đăng nhập Platform Admin trong phiên thứ hai. Mở `/platform/provisioning-requests`, chọn request vừa tạo, Approve với lý do hợp lệ, đổi bộ lọc sang `APPROVED`, chọn **Provision Tenant** và xác nhận. API-015 trả `201` và request chuyển `PROVISIONED`.
3. Trong phiên requester đang mở, bấm **Refresh**. Cùng session chuyển vào Tenant Owner Shell tại `/admin`. Vào **Workspaces** và tạo workspace đầu tiên. API-029 trả `201`.

Giữ nguyên database và volume khi khắc phục lỗi. Với lỗi mạng ở thao tác provision, thử lại cùng key và payload để lấy outcome đã commit. Với version conflict, tải lại queue trước khi bắt đầu thao tác mới.
