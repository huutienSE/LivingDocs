# Hướng dẫn chạy Full Flow 1 E2E bằng Postman / Newman

Tài liệu này giúp team lead chạy và kiểm chứng trực tiếp toàn bộ **Flow 1** hiện có (**LIV-163 → LIV-151 → LIV-152 → LIV-162/155 → API-038/039 → LIV-122 → Revocation**) trên **Postman Desktop** hoặc **Newman** đối chiếu với **S01, S02, API Gateway, PostgreSQL 18 (RLS), Redis 8.2 và GitHub App thật** (0 mock).

## File liên quan

- Collection tổng hợp: [tests/postman/flow1-full-e2e.postman_collection.json](../../../tests/postman/flow1-full-e2e.postman_collection.json) (và bản E2E cho LIV-152: [tests/postman/liv152-repository-connection.postman_collection.json](../../../tests/postman/liv152-repository-connection.postman_collection.json))
- Environment template dùng chung (không chứa secret): [tests/postman/flow1-e2e.postman_environment.json](../../../tests/postman/flow1-e2e.postman_environment.json)
- Runner khởi động stack & environment cô lập: [tests/e2e/run_flow1_full_postman.py](../../../tests/e2e/run_flow1_full_postman.py)
- Environment private sinh theo phiên (nằm trong thư mục bị `.gitignore`, cùng schema với `flow1-e2e.postman_environment.json`): `backend/repository-integration-service/target/flow1-full-postman/PRIVATE.postman_environment.json`

---

## Cách 1: Chạy trực tiếp trên Postman Desktop (cho nhóm trưởng bấm từng bước hoặc Run Collection)

### Bước 1 — Build artifacts fixture (chỉ cần khi mới pull code)

```powershell
$env:JAVA_HOME = 'C:\Users\admin\.jdks\temurin-21.0.13'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
./tests/e2e/build-flow1-fixtures.ps1
```

### Bước 2 — Khởi động stack thật cô lập & sinh Environment cho Postman

```powershell
$env:JAVA_HOME = 'C:\Users\admin\.jdks\temurin-21.0.13'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:LIV151_PG_BIN = 'C:\Program Files\PostgreSQL\18\bin'
$env:OPENSSL_BIN = 'C:\msys64\ucrt64\bin\openssl.exe'
python tests/e2e/run_flow1_full_postman.py
```

Khi màn hình in `"status": "READY"`, các cổng cô lập đang chạy gồm:
- Gateway: `http://127.0.0.1:18480`
- S01: `http://127.0.0.1:18481`
- S02: `http://127.0.0.1:18482`
- Browser OAuth entry: `https://localhost:18443/postman/github/start`

### Bước 3 — Import vào Postman Desktop và chạy

1. Import file collection: `tests/postman/flow1-full-e2e.postman_collection.json`
2. Import file environment: `backend/repository-integration-service/target/flow1-full-postman/PRIVATE.postman_environment.json` (và chọn environment này ở góc trên bên phải Postman; **không** Share/Persist lên Postman Cloud).
3. Chạy tuần tự theo 6 folder (hoặc bấm **Run Collection**):
   - **Folder 1 · LIV-163 Onboarding & Workspace Admin**: Register Lead → Login Owner/Lead → Invite (202) & Accept (idempotent) → Create Workspace (`Idempotency-Key` 201/200/409) → Add Lead vào Workspace → Roles (`If-Match` 200/412) → `API-038`.
   - **Folder 2 · LIV-151 GitHub Authorization Scopes & Context + API-047 guardrails**: `API-046` trước consent (gọi thật S01 `API-038` + GitHub `GET /app`) → non-member Owner `404 WORKSPACE_NOT_FOUND` → tạo context (`201` + cookie `__Secure-ld-gh-*`) → đọc `PENDING` → kiểm tra negative **API-047** (`2.04b` unknown field `400 INVALID_REQUEST`, `2.04c` thiếu JWT `401`, `2.04d` non-member Owner `403 FORBIDDEN_SCOPE`, `2.04e` context `PENDING` `409 AUTHORIZATION_CONTEXT_NOT_READY`) → `DELETE` hủy idempotent (`204/204`) → `2.07` replay context đã hủy (`409 AUTHORIZATION_CONTEXT_CONSUMED`).
   - **Folder 3 · LIV-151 Browser GitHub OAuth Consent + LIV-152 API-047 thật (Tùy chọn)**:
     - Nếu không thao tác trình duyệt: Folder này **tự động skip** vì `contextId` còn trống.
     - Nếu muốn test cả GitHub OAuth thật & **API-047 Connect Repository thật** trên trình duyệt: sau khi chạy xong **Folder 1**, mở `https://localhost:18443/postman/github/start` (chấp nhận local self-signed TLS), đăng nhập bằng `leadEmail` + `password` trong environment, hoàn tất cấp quyền trên GitHub, copy `contextId` ở trang completion dán vào biến `contextId` của **cùng file environment `PRIVATE.postman_environment.json`** rồi chạy Folder 3 (`3.01`–`3.04` verify discovery, `3.05` `POST /repository-connections` kết nối thật `200 REUSED`/`201 CREATED`, `3.06` replay context đã tiêu thụ `409 AUTHORIZATION_CONTEXT_CONSUMED`, `3.07` `DELETE 204`).
   - **Folder 4 · LIV-162 + LIV-155 Repo Grant & API-039**: Lead request Grant (`PENDING`) → self-verify `403` → Owner verify gọi thật S01 → S02 `/internal/v1/repository-bindings/verify` (`VERIFIED`) → `API-038` hiện repo → `API-039` (`DOCUMENT_AUTHOR`) trả `ALLOW`.
   - **Folder 5 · LIV-122 Authoritative Source SHA thật**: S01 cấp Service JWT `s03`/`s04` → S02 `API-069` resolve & `API-070` validate SHA thật trên GitHub (`40 hex`) + các ca negative (`403`, `401`, `403 Gateway /internal`, `409 STALE_SHA`).
   - **Folder 6 · Revocation**: Lead revoke Grant → `API-039 DENY` ngay lập tức → Owner `DELETE` Workspace Membership → `API-038` xóa workspace & `API-046` trả `404 WORKSPACE_NOT_FOUND`.
4. Nhấn `Ctrl+C` (hoặc tạo file `STOP` ghi trong `stopPath`) để tắt sạch Gateway, S01, S02, Redis và PostgreSQL 18.

---

## Cách 2: Chạy tự động toàn bộ Collection bằng Newman CLI

```powershell
$env:JAVA_HOME = 'C:\Users\admin\.jdks\temurin-21.0.13'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:LIV151_PG_BIN = 'C:\Program Files\PostgreSQL\18\bin'
$env:OPENSSL_BIN = 'C:\msys64\ucrt64\bin\openssl.exe'
python tests/e2e/run_flow1_full_postman.py --newman
```

Lệnh này tự dựng stack sạch, chạy `newman@6.2.3`, xuất báo cáo vào `backend/repository-integration-service/target/<database>/newman-report.json` và tự dọn toàn bộ process/container khi xong.

---

## Minh bạch phạm vi & lưu ý vận hành

| Hạng mục | Trạng thái trong bài test |
| --- | --- |
| S01, S02, API Gateway, PostgreSQL 18 (RLS + Flyway), Redis 8.2 | **100% thật** (cô lập từng phiên, 0 mock) |
| GitHub App `/app` & GraphQL Source SHA | **100% thật** trên App `livingdocs-s02-test-tientuiteen` |
| SQL prerequisite tối thiểu | (1) Bootstrap Tenant + initial `TENANT_OWNER` (thiết kế PR1 giao Platform Admin/CLI); (2) Tạo sẵn Workspace & binding repo trên S02 tới khi **LIV-152 / API-047** hoàn thành |
| Browser GitHub OAuth consent (Folder 3) | Chạy tay qua trình duyệt; tự skip trong chế độ Newman không tương tác |
| Chưa nằm trong Flow này | Vòng đời Document của **S04** |
| Cấu hình timeout GitHub | S02 giữ mặc định `connectTimeout=2s` / `callTimeout=2s` (nằm trong deadline tổng 8s); `run_flow1_full_postman.py` cấu hình `call-timeout=4s` (`github-call-timeout=4000ms` cho API-047) để gọi lạnh tới `api.github.com` từ Việt Nam pass ngay lần đầu trên Postman/Newman |
