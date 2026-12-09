# LIV-153 — Hướng dẫn chạy Postman / Newman 1-Click cho S02 API-048

Tài liệu này hướng dẫn chạy và kiểm chứng **LIV-153 (`S02 API-048`: `GET /api/v1/workspaces/{workspaceId}/repository-connections`)** theo chuẩn **Mô hình A — Isolated Real-Stack 1-Click Runner** trong [POSTMAN-TEST-HANDOFF.md](../../ai-agent/POSTMAN-TEST-HANDOFF.md).

---

## 1. File liên quan

- **Collection Postman:** [liv153-repository-connection-list.postman_collection.json](../../../tests/postman/liv153-repository-connection-list.postman_collection.json) (6 folder tuần tự `00` → `05`, 42 requests).
- **Python Runner cô lập:** [run_liv153_postman.py](../../../scripts/run_liv153_postman.py) (chỉ dùng Python stdlib, tự dựng PostgreSQL 17 + Redis 8.2 + S01 + S02 + API Gateway thật).
- **Environment private tự sinh (ngoài Git):** `backend/repository-integration-service/target/liv153-postman/PRIVATE.postman_environment.json`.

---

## 2. Điều kiện tiên quyết

1. **Docker Desktop** đang chạy (để khởi chạy container `postgres:17` và `redis:8.2-alpine` dùng một lần).
2. **JDK 21** (`JAVA_HOME`) và **Node.js / `npx`** (nếu chạy `--newman`).
3. **JAR của 3 service** đã được đóng gói:

```powershell
# S01 (chỉ cần nếu chưa có JAR)
Set-Location backend/identity-organization-service
.\mvnw.cmd -B -ntp -DskipTests package

# S02 (bắt buộc build sau các thay đổi LIV-153)
Set-Location ..\repository-integration-service
.\mvnw.cmd -B -ntp -DskipTests package

# API Gateway (chỉ cần nếu chưa có JAR)
Set-Location ..\..\infrastructure\api-gateway
.\mvnw.cmd -B -ntp -DskipTests package
```

---

## 3. Cách 1 — Chạy trên Postman Desktop (1-Click)

Từ thư mục gốc repo `LivingDocs`:

```powershell
python scripts/run_liv153_postman.py
```

Khi màn hình in JSON `"status": "READY"`, runner đã dựng xong stack thật và ghi sẵn environment:
1. Mở **Postman Desktop**.
2. Import **Collection**: `tests/postman/liv153-repository-connection-list.postman_collection.json`.
3. Import **Environment**: `backend/repository-integration-service/target/liv153-postman/PRIVATE.postman_environment.json` và chọn environment này ở góc trên bên phải.
4. Bấm **Run Collection** (`00` → `05`) để chạy một lượt từ đầu đến cuối — không cần cấu hình tay hay copy-paste token.
5. Khi xong, tạo file `STOP` theo đường dẫn `stopPath` trong JSON `READY` (hoặc nhấn `Ctrl+C` trong terminal) để dọn sạch các tiến trình Java và container Docker.

---

## 4. Cách 2 — Chạy tự động bằng Newman CLI

Từ thư mục gốc repo `LivingDocs`:

```powershell
python scripts/run_liv153_postman.py --newman
```

Lệnh này tự dựng stack cô lập, chạy `npx --yes newman@6.2.3`, xuất báo cáo vào:
- `backend/repository-integration-service/target/liv153-postman/newman-report.json`
- `backend/repository-integration-service/target/liv153-postman/summary.json`

và tự động dọn sạch toàn bộ service/container khi kết thúc.

---

## 5. Phạm vi kiểm thử theo từng Folder (`00` → `05`)

| Folder | Số request | Nội dung kiểm chứng |
| --- | :---: | --- |
| `00 Đăng nhập S01 qua API Gateway` | 7 | Đăng nhập 7 actor thật (`owner`, `lead`, `consumer`, `zeroGrantConsumer`, `dynamicConsumer`, `nonMember`, `crossTenant`) qua `/api/v1/auth/login`. |
| `01 Tiền điều kiện S01 API-038 & Admin Read (D01/D02/D03)` | 4 | Đối chiếu `API-038`, Admin 8 fields, loại `DELETED` và tenant khác, sort deterministic, `Cache-Control: no-store`, `X-Correlation-ID`, ưu tiên Admin với dual-permission actor. |
| `02 Consumer Scope, D02 Field Projection & Q1-B1 Boundaries` | 3 | Consumer chỉ nhận 4 field (cắt bỏ vật lý 4 field Admin), chỉ thấy `ACTIVE` trong `repositoryIds`, `NULLS LAST`, zero-grant trả `[]`, và `TECHNICAL_LEAD` không có `TENANT_ADMIN` nhận Consumer view. |
| `03 Pagination, Deterministic Sort & Query Budget (D04/D06)` | 5 | Phân trang `page`/`size` (`0..2`, out-of-range `page=99` giữ nguyên `totalElements`, `size=100` maxPageSize). |
| `04 Validation, Framing, Security & Anti-Enumeration (D04/D05)` | 16 | `size=101`/`0`, `page=-1`/`abc`, `sort=...`, param lạ, duplicate param, UUID lỗi (`400`); `Accept: text/plain` (`406`); thiếu/lỗi JWT (`401`); `DELETE`/`PUT` thẳng S02 (`405 Allow: GET, POST`); missing workspace vs non-member vs cross-tenant trả `404 WORKSPACE_NOT_FOUND` giống hệt nhau. |
| `05 Dynamic Grant Lifecycle & Fresh Revocation (S01 <-> S02, Rerun-Safe)` | 7 | Tạo grant `PENDING` (chưa thấy repo) → Owner verify qua `S01 <-> S02` `/internal/v1/repository-bindings/verify` (thấy ngay `repoBetaId`) → Lead revoke (mất quyền ngay). Có prerequest tự sinh `Idempotency-Key` mới nên bấm Rerun an toàn. |

---

## 6. Minh bạch phạm vi

- **Stack thật 100%:** PostgreSQL 17 (Flyway + RLS `ld_s02_app` `NOSUPERUSER NOBYPASSRLS`), Redis 8.2, S01, S02 và API Gateway chạy từ JAR thật trên loopback.
- **Không cần fixture GitHub ngoài:** `API-048` chỉ đọc danh sách repository đã lưu trong PostgreSQL S02 và ngữ cảnh quyền từ S01 `API-038`, không gọi `api.github.com`. Các ca lỗi `503` (S01/DB timeout) được kiểm chứng trong unit/integration/resilience test Maven của S02.
