# S3-DEMO01 — Sprint Review Product Demo & Reproducible Runbook

| Thuộc tính | Giá trị |
|---|---|
| Planning ID | S3-DEMO01 (Jira: LIV-102 — Sprint Review) |
| Sprint / Commitment | Sprint 3 / COMMITTED |
| Mục tiêu | Stakeholder xem đúng behavior trên LivingDocs thật: login → Staff → Manager → Source Check → Publish → audit |
| Nguồn yêu cầu | LD-SPR3-GUIDE-001 §2; SRS (FR-REV, FR-APR, FR-PUB, WF-010/011/012, ERR-009/010/011, SEC-006); LD-DEC-027/029/030; API inventory v0.4; ARCH04-SEQ-02 |
| Trạng thái tài liệu | **v2 · DRAFT — CHƯA CHẠY TRÊN HỆ THỐNG THẬT.** Mọi cột "Kết quả thực tế" để trống cho tới khi có người chạy và đính evidence |
| Tài liệu đi kèm | `S3-DEMO01-presenter-script.md` (kịch bản trình bày) · `S3-DEMO01-backlog-import.csv` (backlog dán vào Jira) · `tests/e2e/s3-demo/` (harness, preflight, snapshot) · `infrastructure/docker/postgres/init/01-roles-and-schemas.sh` (khởi tạo DB) |
| Thay đổi so với v1 | Clean-start viết lại theo hạ tầng thật của repo (§5); thêm kịch bản **E** (role bị thu hồi / S01 tắt) và bước **snapshot** (§4); limitations cập nhật (§8); backlog + phụ lục Confluence/RAID |

> **Quy tắc claim (theo AC):** chỉ được nói "đã demo/đã chạy" với mục có evidence (log, HTTP response, screenshot, CI/PR link) ở mục 9. Mục chưa chạy ghi `NOT RUN`; mục chạy fail ghi `FAIL` kèm Jira Bug (Test Strategy 05.1 §5–§8). Không dùng `demo-service-a/b` làm bằng chứng sản phẩm.

---

## 1. Phạm vi demo

**Trong phạm vi (Sprint 3):** Login (S01) → Draft version (S04) → Submit → Staff PASS → Manager Final Approve → Source Check (S02) → Publish → Export Git thật (branch + PR) → audit/history → restart & dữ liệu còn.

**Ba kịch bản bắt buộc + hai kịch bản bổ sung:**

| ID | Kịch bản | Kỳ vọng |
|---|---|---|
| A | Positive end-to-end | Version đi hết DRAFT → PUBLISHED, export tạo branch/PR thật, audit đủ |
| B | No Self Final Approval | Manager là author/editor của version bị chặn; state không đổi |
| C | Stale SHA | Source đổi trước Approve/Publish ⇒ bị chặn, không PUBLISHED, không export |
| D | Sai tenant / sai quyền (bổ sung, theo Sprint Goal) | 403, không lộ dữ liệu, không mutate |
| E | Role bị thu hồi + S01 không khả dụng (bổ sung, theo S3-US02-T02) | Quyền kiểm tra **tươi** (token cũ không cứu được): `PERMISSION_REVOKED`; S01 tắt ⇒ **503, fail-closed**, không duyệt được |

**Ngoài phạm vi — KHÔNG claim trong buổi demo này:** webhook→Kafka→Job, drift AST, AI suggestion/Draft tự sinh, DocumentPublished event, self-trigger suppression sau khi merge export PR (đều thuộc Sprint 4: LIV-103…106, 124…132).

## 2. Quyết định đã chốt cho demo (cần Product Owner xác nhận)

| # | Quyết định | Căn cứ | Trạng thái |
|---|---|---|---|
| Q1 | **Stale SHA** = `source_sha` mà version đang bind **khác** head SHA hiện tại của tracked branch **tại thời điểm hành động**. Kiểm tra ở **cả hai điểm**: lúc Final Approve (API-124 guard `SOURCE_GUARD`) và lúc Publish (API-127 guard `SOURCE_REVALIDATION`). Không xác định được SHA hiện tại (GitHub/S02 lỗi) ⇒ **chặn** (fail-closed) | SRS WF-012, ERR-009; API-070 `FAIL_CLOSED`; SEQ-02 "Fresh source validation before Publish" | ✅ Suy ra từ tài liệu — cần PO xác nhận |
| Q2 | **Source Check ở Sprint 3 = xác minh SHA qua S02** (LIV-122). **Phân tích AST/relevance thuộc S03, Sprint 4 (LIV-127)** — **đã chọn: để LIV-127 làm trong S03**, demo AST khi nó merge. Đã chuẩn bị sẵn cặp thay đổi mã nguồn (mục 6.5) để dùng ngay khi có AST; trước đó, AST nằm ở Limitations, **không claim** | LD-SPR3-GUIDE-001 §2.5, §3.5; LD-DEC-030 §10 | ✅ Đã quyết định |
| Q3 | **Publish = chuyển APPROVED→PUBLISHED, sau đó Controlled Git Export lên GitHub thật bằng branch + Pull Request** (API-128). Không commit thẳng vào tracked branch. PR được merge theo Repository Policy, **không** tự merge trong demo | LD-DEC-030 §4.2–4.3; SRS FR-PUB-002/003 | ✅ |
| Q4 | Repo snapshot = repo GitHub chứa mã nguồn `demo_service_a/b` được dùng làm **nguồn mã được tài liệu hóa** (tracked branch). Đây là dữ liệu nghiệp vụ của demo, **không phải** backend của sản phẩm | Yêu cầu bàn giao + AC "không dựa trên demo-service-a/b" | ✅ Làm rõ để tránh hiểu nhầm |
| Q5 | GitHub: dùng GitHub App/OAuth thật; Postgres chạy trong Compose | Yêu cầu bàn giao | ✅ |
| Q6 | **Quyền Manager kiểm tra tươi qua S01** (API-039) tại thời điểm Final Approve/Publish, không tin claim trong JWT. Tenant Owner **không** có quyền duyệt ngầm. S01 không khả dụng ⇒ chặn (fail-closed, 503). Self-approval do **S04** chặn (lịch sử tác giả nằm ở S04) | LD-API-001 §2 & §4.2; LD-DEC-025/027/029; ghi chú contract S3-US02-T02 | ⚠️ Cần xác nhận cơ chế service identity (SEC-DES-01) và cửa sổ race §4.2 — xem §10 |

## 3. Tài khoản & dữ liệu seed

Mô hình theo LD-DEC-025/027/028/029: một Identity – một session; **không có Active Role**; Tenant Owner **không** có quyền document; Single-Tenant membership.

| Tài khoản | Tenant | Vai trò | Dùng cho |
|---|---|---|---|
| `platform.admin` | — | Platform Administrator | Provision Tenant A/B (API-015) |
| `owner.a` | A | Tenant Owner (không Workspace Role) | Chứng minh Owner không approve được (kịch bản B2) |
| `dev.a` | A | Developer (`demo-ws`) | Tạo/sửa/submit V1, V2 |
| `staff.a` | A | Staff (`demo-ws`) | Staff PASS |
| `mgr.author.a` | A | Manager **+ Developer** (`demo-ws`) | Tạo V-B; thử tự approve ⇒ bị chặn (B1) |
| `mgr.indep.a` | A | Manager (`demo-ws`) | Final Approve hợp lệ (A, C) |
| `lead.a` | A | Technical Lead (`demo-ws`) | Tạo Document Collection (FR-GOV) |
| `mgr.b` | B | Tenant Owner + Manager (workspace B) | Sai tenant (D) |
| `mgr.revoked.a` | A | Manager + Developer (`demo-ws`) → **bị thu hồi Manager** ở kịch bản E | Fresh authorization (E) |

Tối thiểu cần: Tenant A (+ Workspace `demo-ws`), Tenant B (để chứng minh isolation), 1 Repository Connection tới repo ở Q4 với tracked branch (API-058), và các Document Version sau (do kịch bản tự tạo qua API, không dựng sẵn):

| Version | Author | Mục đích | Ghi chú |
|---|---|---|---|
| V1 | `dev.a` | Kịch bản A | Bind `source_sha = S0` = head hiện tại của tracked branch |
| V-B | `mgr.author.a` | Kịch bản B1 | Đưa tới `IN_REVIEW/MANAGER_APPROVAL` |
| V2 | `dev.a` | Kịch bản C | Bind `S0`, đưa tới `MANAGER_APPROVAL`, rồi mới push commit mới tạo `S1` |
| VE, VE2 | `dev.a` | Kịch bản E (thu hồi role; S01 tắt) | Đưa tới `MANAGER_APPROVAL` |

**Cách seed:** chạy `node run.mjs seed` trong `tests/e2e/s3-demo/` — tạo toàn bộ dữ liệu qua API thật (register → provisioning → workspace → invitation → membership/roles → collection), **không** insert DB (DoD #4). Mật khẩu sinh ngẫu nhiên, lưu ở `fixtures.local.json` (gitignored). Việc phải làm tay: tạo Repository Connection qua UI (GitHub App/OAuth cần người thao tác) và đặt `DEMO_REPOSITORY_CONNECTION_ID`. Version bind `S0` được tạo trong chính các kịch bản (A1, C1…).

## 4. Điều kiện tiên quyết, snapshot và preflight

1. Máy sạch có: Docker + Compose, JDK 21, Node ≥ 20, `git`, `curl` (`newman` tuỳ chọn).
2. GitHub App đã cài trên repo ở Q4; tracked branch có ít nhất 1 commit.
3. **Snapshot trước khi chạy** (yêu cầu "snapshot repo/branch"): ghi commit/branch/tag, nhánh liên quan, SHA repo nguồn (S0) và phiên bản công cụ. Exit 1 nếu working tree **DIRTY** — demo không tái lập được từ commit đó.

```bash
DEMO_SOURCE_REPO_URL=<url-repo-nguồn-demo> DEMO_TRACKED_BRANCH=main bash tests/e2e/s3-demo/snapshot.sh
# → evidence/snapshot-<UTC>.md  (URL bị che user:pass@; đính file này vào evidence)
```

4. **Preflight trước mọi buổi demo:**

```bash
GATEWAY_URL=http://127.0.0.1:8081 bash tests/e2e/s3-demo/preflight.sh
```

| Exit code | Ý nghĩa | Hành động |
|---|---|---|
| 0 | Mọi route CORE đã có | Tiếp tục mục 5.1 bước 8 |
| 1 | Còn API CORE chưa có route | **Dừng**, không claim luồng tương ứng, báo Jira task phụ trách |
| 2 | Gateway không healthy | Kiểm tra log service/Gateway |

## 5. Clean-start (người ngoài đội chạy lại)

### 5.0 Hiện trạng thật của hạ tầng

Đối chiếu `compose.yaml`, `.env.example`, `application*.yaml` và danh sách file trên 6 nhánh (`main`, `develop`, LIV-113/114/115/119) của bản mã được cung cấp. Đây là các khoảng trống **chặn** việc "người ngoài chạy lại được":

| # | Khoảng trống | Bằng chứng | Xử lý |
|---|---|---|---|
| G1 | Compose trên `develop`/LIV-114/115/119 **chỉ có PostgreSQL**; Gateway, S01–S04, frontend không nằm trong compose (compose PoC có gateway + demo-service-a/b chỉ còn trên `main`) | So sánh `compose.yaml` 6 nhánh | Chạy tay từng thành phần (5.1); backlog "Compose clean-start" |
| G2 | `.env.example` **không khớp** compose: thiếu `POSTGRES_USER/PASSWORD` (compose đòi bắt buộc), không có `DB_*`/`FLYWAY_*` của service | `.env.example` chỉ liệt kê cổng của compose PoC | Dùng bảng biến 5.2; backlog |
| G3 | **Không có bước tạo role + schema** mà migration giả định (`ld_s0N_migrator` sở hữu schema `identity`/`repository`/`document`; `ld_s0N_app` là role runtime) | Không có file init SQL trong repo | **Script `01-roles-and-schemas.sh` kèm theo** (5.1 bước 3) |
| G4 | Cổng mặc định của mọi service là **ngẫu nhiên** (`server.port: ${SERVER_PORT:0}`) | `application.yaml` S01–S04 | Đặt `SERVER_PORT` cố định và khớp cấu hình Gateway |
| G5 | Gateway chỉ route PoC (`/backend`, `/service-a`, `/service-b`) | `application.yaml` Gateway | Preflight exit 1 ⇒ không demo phần thiếu |
| G6 | Chưa thấy controller S01 (login/JWT), S04 (review/approval/publish), S02 (source validation/export) ở các nhánh đã xem | `ls-tree` các nhánh | Chờ LIV-96…99/120–123; gói S3-US02-T02 chưa merge |
| G7 | Platform Admin bootstrap chưa có cơ chế (LD-DEC-028: không tự đăng ký) | Không có seed/endpoint | Backlog "Seed môi trường demo" |
| G8 | S03 chưa có cấu hình DB profile | `application-db.yaml` rỗng | Ngoài phạm vi demo Sprint 3 |

### 5.1 Các bước

**Cột "Kiểm chứng"**: ✅ = đã chạy khi soạn tài liệu (PostgreSQL 16 thật) · ⚠️ = **chưa kiểm chứng** (môi trường soạn không có Docker, không truy cập được Maven Central) — người chạy lần đầu ghi kết quả thật vào evidence.

| # | Bước | Lệnh | Kiểm chứng |
|---|---|---|---|
| 1 | Clone, checkout đúng nhánh/tag, **snapshot** | `git clone <repo> livingdocs && cd livingdocs && git checkout <nhánh-hoặc-tag>` rồi `snapshot.sh` (mục 4) | ✅ snapshot · clone/checkout là git chuẩn |
| 2 | Tạo `.env` (không commit) với các biến ở 5.2 | `cp infrastructure/docker/.env.example infrastructure/docker/.env` rồi bổ sung theo 5.2 | ⚠️ |
| 3 | Khởi tạo DB: PostgreSQL + **script role/schema** | Mount `infrastructure/docker/postgres/init/` vào `/docker-entrypoint-initdb.d:ro` của service `postgres`; `docker compose -f infrastructure/docker/compose.yaml down -v && … up -d postgres`. Script **chỉ chạy lần khởi tạo đầu** của data dir rỗng (vì vậy phải `down -v`) | ✅ chạy script trên PostgreSQL 16 trống: tạo 6 role + 3 schema; thiếu biến môi trường ⇒ script dừng · ⚠️ mount bằng Docker |
| 4 | Flyway: áp migration cho **từng service bằng role migrator của nó** (tự chạy khi service khởi động với profile `db`) | `SPRING_PROFILES_ACTIVE=db` (xem bước 5) | ✅ S01 V1–V3 (V3 là đề xuất T02), S02 V1, S04 V1 áp dụng thành công trên DB trống · ⚠️ chưa bằng Flyway thật |
| 5 | Khởi động S01, S02, S04 (mỗi service một terminal) | `cd backend/<service> && SPRING_PROFILES_ACTIVE=db SERVER_PORT=<cổng> DB_URL=… DB_USERNAME=ld_s0N_app DB_PASSWORD=… DB_SCHEMA=<schema> FLYWAY_USERNAME=ld_s0N_migrator FLYWAY_PASSWORD=… ./mvnw spring-boot:run` | ⚠️ |
| 6 | Gateway | `cd infrastructure/api-gateway && GATEWAY_PORT=8081 <URI các service> ./mvnw spring-boot:run` — **chưa có route tới S01/S02/S04** (G5) | ⚠️ |
| 7 | Frontend | `cd frontend && npm ci && npm run dev` → `http://127.0.0.1:5173` (proxy `/api` tới `VITE_GATEWAY_URL`, mặc định `http://localhost:8081`) | ✅ test + build · ⚠️ chạy dev với Gateway thật |
| 8 | Preflight | `bash tests/e2e/s3-demo/preflight.sh` | ✅ hành vi script · kết quả thật phụ thuộc stack |
| 9 | Seed (tạo qua API thật) | `cd tests/e2e/s3-demo && node run.mjs seed` | ✅ với mock · ⚠️ stack thật |
| 10 | Tạo **Repository Connection** bằng tay qua UI (GitHub App/OAuth cần người thao tác), đặt `DEMO_REPOSITORY_CONNECTION_ID` | — | thủ công |
| 11 | Chạy kịch bản | `node run.mjs run all` (mục 6.0) | ✅ với mock · ⚠️ stack thật |

Ghi vào evidence: OS, Docker/JDK/Node, branch + commit SHA, ports, tên người chạy — **`snapshot.sh` làm sẵn** các mục này.

### 5.2 Biến môi trường (theo `application-db.yaml` của S01/S02/S04 — cùng một bộ biến)

| Biến | S01 | S02 | S04 |
|---|---|---|---|
| `DB_URL` | `jdbc:postgresql://<host>:5432/<POSTGRES_DB>` | giống S01 | giống S01 |
| `DB_USERNAME` / `DB_PASSWORD` | `ld_s01_app` / `$LD_S01_APP_PASSWORD` | `ld_s02_app` / `$LD_S02_APP_PASSWORD` | `ld_s04_app` / `$LD_S04_APP_PASSWORD` |
| `DB_SCHEMA` | `identity` | `repository` | `document` |
| `FLYWAY_USERNAME` / `FLYWAY_PASSWORD` | `ld_s01_migrator` ⚠️ / `$LD_S01_MIGRATOR_PASSWORD` | `ld_s02_migrator` / … | `ld_s04_migrator` / … |
| `SERVER_PORT` | cố định, **khớp Gateway** | cố định | cố định |

Cho script khởi tạo DB: `POSTGRES_USER`, `POSTGRES_DB` và `LD_S01/S02/S04_{MIGRATOR,APP}_PASSWORD` (6 mật khẩu — **không commit**). ⚠️ Tên `ld_s01_migrator` được **suy ra** theo quy ước `ld_s02_migrator`/`ld_s04_migrator`; migration S01 không nêu tên.

Quan trọng: role **runtime** (`ld_sNN_app`) phải **không** là chủ bảng, nếu không PostgreSQL RLS bị bỏ qua. Đã kiểm chứng bằng test cô lập tenant của nhóm (`tests/security/s01-tenant-isolation-test.sql`): chạy với `ld_s01_app` → PASS; chạy với role migrator → báo "Wrong DB role" (đối chứng).

## 6. Kịch bản demo

> Mọi lệnh gọi qua **Gateway** (`:8081`), không gọi thẳng service. Mutation cần `If-Match` (ETag) và `Idempotency-Key` theo contract. Với case bị từ chối: **luôn readback** state/history để chứng minh không mutate — status 403 một mình **không** đủ làm bằng chứng (LD-SPR3-GUIDE-001 §6.2).

### 6.0 Chạy tự động bằng harness (khuyến nghị — tạo evidence chuẩn)

```bash
cd tests/e2e/s3-demo
node run.mjs run all        # A, B, C, D, E → evidence/<runId>/report.md  (calls.jsonl là bằng chứng HTTP)
```

Các bảng bên dưới là kịch bản mà harness thực thi (Test ID `S3-DEMO-A1…E5`). Người trình bày có thể chạy tay theo bảng để khán giả xem từng bước, nhưng **evidence chính thức là `report.md` của harness**. Exit code ≠ 0 nghĩa là chưa đạt: FAIL → tạo Jira Bug; BLOCKED → chưa chứng minh, không claim.

### Kịch bản A — Positive end-to-end

| # | Actor | Hành động (API) | Kỳ vọng | Evidence |
|---|---|---|---|---|
| A1 | `dev.a` | Login (API-002); xem V1 `DRAFT` (API-106) | 200; state `DRAFT`; có `source_sha=S0` | response + screenshot |
| A2 | `dev.a` | Submit (API-113) | state `IN_REVIEW/STAFF_REVIEW` | response, DB/readback |
| A3 | `staff.a` | Review queue (API-115) → review-context (API-116) → Staff PASS (API-120, `PASS`) | V1 xuất hiện trong queue; sau PASS → `MANAGER_APPROVAL` | response, review-history (API-121) |
| A4 | `mgr.indep.a` | Approval queue (API-122) → approval-context (API-123) → `FINAL_APPROVE` (API-124) | 200; `APPROVED`; ApprovalDecision + Source Commit SHA được ghi (LD-DEC-029 §9) | response, approval-history (API-125) |
| A5 | `mgr.indep.a` | Publish (API-127) — S02 xác minh `S0 == head hiện tại` | 200; `PUBLISHED` | response + log S02 validate |
| A6 | hệ thống/Manager | Export (API-128) | ExportOperation tạo **branch + PR thật** trên GitHub | URL PR, commit SHA, API-129/API-074 provenance |
| A7 | Reviewer | Mở changes (API-109), attribution (API-111), versions (API-104) | Thấy ai làm gì, role nào (AI/Staff/Manager), thời điểm, trigger | screenshot + JSON |
| A8 | Người chạy | `docker compose restart` toàn bộ service rồi lặp A7 | Version/state/audit **còn nguyên** | before/after diff |

### Kịch bản B — No Self Final Approval

| # | Actor | Hành động | Kỳ vọng | Evidence |
|---|---|---|---|---|
| B1 | `mgr.author.a` | `FINAL_APPROVE` V-B do chính mình tạo (API-124) | **403** typed error (`ERR-011`); version **vẫn** `MANAGER_APPROVAL` | response + GET readback + approval-history không có decision mới |
| B2 | `owner.a` (Tenant Owner, không Manager role) | `FINAL_APPROVE` V-B | **403**; không bypass bằng quyền Owner (SEC-005) | như trên |
| B3 | `mgr.indep.a` | `FINAL_APPROVE` V-B | 200 `APPROVED` — chứng minh chặn là do **independence**, không phải lỗi hệ thống | response |

### Kịch bản C — Stale SHA

| # | Actor | Hành động | Kỳ vọng | Evidence |
|---|---|---|---|---|
| C1 | Người chạy | Đưa V2 (bind `S0`) tới `MANAGER_APPROVAL` | state đúng | readback |
| C2 | Người chạy | Push 1 commit mới lên tracked branch ⇒ head = `S1 ≠ S0` | GitHub head đổi | `git log`, SHA S0/S1 |
| C3 | `mgr.indep.a` | `FINAL_APPROVE` V2 (API-124) | **Bị chặn** (WF-012/ERR-009); V2 không `APPROVED`; không ApprovalDecision | response + readback + history |
| C4 | (biến thể) | Lặp với V2' đã `APPROVED` rồi mới push `S1`, sau đó **Publish** (API-127) | **Bị chặn**; không `PUBLISHED`; **không** có ExportOperation/branch/PR | response + API-129 rỗng + GitHub không có branch mới |
| C5 | Dev/Manager | Yêu cầu revalidation (API-114) | JobAccepted; kết quả theo SRS WF-013 | response *(chỉ claim phần đã chạy)* |
| C6 | (tuỳ chọn, fail-closed) | Làm S02 không xác minh được (revoke token / tắt S02) rồi Publish | **Bị chặn**, không "mặc định cho qua" | response |

> Mã lỗi cụ thể cho stale-source: **ghi lại giá trị thực tế** khi chạy; SRS chỉ quy định "SHALL block" và typed error. Không điền mã khi chưa quan sát.

### Kịch bản D — Sai tenant / quyền

| # | Actor | Hành động | Kỳ vọng |
|---|---|---|---|
| D1 | `mgr.b` (Tenant B) | Đọc/approve V1 (API-106/124) | 403/404, không lộ nội dung, không mutate |
| D2 | `dev.a` | `FINAL_APPROVE` (API-124) | 403 (thiếu Manager role) |
| D3 | `staff.a` | Publish V1 khi chưa `APPROVED` | Bị chặn, state không đổi |
| D4 | Không token / token hết hạn | Gọi API-124 | 401 |

### Kịch bản E — Role bị thu hồi và S01 không khả dụng (fresh authorization)

| # | Actor | Hành động | Kỳ vọng | Ghi chú |
|---|---|---|---|---|
| E0 | `dev.a`, `staff.a`, `mgr.revoked.a` | Đưa VE tới `MANAGER_APPROVAL`; `mgr.revoked.a` **đọc được** VE (có token + ETag hợp lệ) | 200; `IN_REVIEW/MANAGER_APPROVAL` | token này **được giữ lại** cho E2 |
| E1 | `owner.a` | Thu hồi role MANAGER của `mgr.revoked.a` (API-036) | 200; `roleCodes` không còn MANAGER | Tenant Owner quản trị role nhưng không tự duyệt được |
| E2 | `mgr.revoked.a` (**cùng token cũ**) | `FINAL_APPROVE` VE với ETag hợp lệ | **403, `PERMISSION_REVOKED`**; VE **không đổi** (ETag + state) | Fail nếu 200: quyền đang lấy từ token cũ, không kiểm tra tươi qua S01 |
| E3 | `mgr.revoked.a` | Mở hàng chờ duyệt | 403 | Không còn thấy việc cần duyệt |
| E4 | `mgr.indep.a` | `FINAL_APPROVE` VE | 200 `APPROVED` | **Đối chứng**: chặn ở E2 là do thu hồi role, không phải lỗi hệ thống |
| E5 | `mgr.indep.a` | Dừng S01 → `FINAL_APPROVE` VE2 → khởi động lại S01 → duyệt lại | Khi S01 tắt: **503 `DEPENDENCY_UNAVAILABLE`**, VE2 không đổi; S01 chạy lại: 200 `APPROVED` | Cần `DEMO_S01_STOP_CMD`/`DEMO_S01_START_CMD`; thiếu ⇒ **BLOCKED**. Harness luôn khởi động lại S01 trong `finally` |

> Phụ thuộc: S04 phải gọi S01 `POST /internal/v1/authorization/evaluate` (API-039) **ngay trong** transition. Nếu S04 chưa nối được (cơ chế service identity chưa chốt — §10 #8), E2/E5 sẽ FAIL/BLOCKED — đó là kết quả thật, ghi nhận và không che.

### 6.5 Fixture cho phân tích AST/relevance (CHỈ dùng sau khi LIV-127 merge)

Theo LD-DEC-030 §10, một thay đổi mã nguồn **không tự động** là Documentation Drift. Công cụ `tests/e2e/s3-demo/fixtures/apply-source-change.mjs` tạo cặp thay đổi trên `IdentityController` của `demo-service-a` để chứng minh S03 phân biệt được:

| Loại | Thay đổi | Kỳ vọng (LD-DEC-030 §10) |
|---|---|---|
| `relevant` | Đổi `@GetMapping("/api/identity")` → `/api/v1/identity` và thêm field `"version"` vào response | Có **actionable Drift** (hành vi công khai đã đổi) |
| `irrelevant` | Chỉ thêm comment + biến cục bộ `serviceName`; hành vi y hệt | **Không** có actionable Drift (no-impact evidence) |

```bash
git clone <repo-nguồn-demo> src-demo && cd src-demo
node <livingdocs>/tests/e2e/s3-demo/fixtures/apply-source-change.mjs . irrelevant --commit   # hoặc: relevant
git push origin HEAD:<tracked-branch>     # push do bạn làm → SHA mới là thật
```

Công cụ giữ nguyên CRLF, **không push**, và từ chối chạy nếu file không còn ở dạng gốc (không sửa mò). Chạy mỗi loại trên một lần push riêng, ghi SHA trước/sau và Drift outcome thật vào evidence.

**Đã kiểm chứng:** cả 3 phiên bản (gốc / relevant / irrelevant) biên dịch được (JDK 21, annotation Spring giả) và chạy thật: `irrelevant` cho kết quả y hệt bản gốc (`/api/identity`, `{service=A}`), `relevant` cho `/api/v1/identity`, `{service=A, version=1}`.
**Chưa kiểm chứng:** hành vi của S03/AST — chưa có LIV-127. Bảng "Kỳ vọng" lấy từ LD-DEC-030, **không phải** kết quả đã quan sát; harness chưa có test cho phần này (cần API Drift của S03 sau khi LIV-127 chốt contract).

## 7. Ma trận claim ↔ evidence

| Claim cho stakeholder | Kịch bản | Evidence cần có | Trạng thái |
|---|---|---|---|
| Đăng nhập thật qua Gateway bằng JWT | A1, D4 | HTTP log | NOT RUN |
| Staff PASS đổi state trong DB | A3 | review-history + readback | NOT RUN |
| Manager hợp lệ Final Approve | A4, B3 | approval-history có Source SHA | NOT RUN |
| Author không tự approve được (kể cả đa vai trò) | B1, B2 | 403 + state không đổi | NOT RUN |
| SHA cũ bị chặn trước Approve/Publish | C3, C4 | 4xx + không export | NOT RUN |
| Publish tạo branch + PR thật trên GitHub | A6 | URL PR, commit SHA | NOT RUN |
| Audit/History lưu bền qua restart | A7, A8 | before/after | NOT RUN |
| Isolation tenant | D1 | 403/404 + readback | NOT RUN |
| Thu hồi role có hiệu lực ngay dù token còn hạn | E2, E3 | 403 `PERMISSION_REVOKED` + readback không đổi | NOT RUN |
| S01 không khả dụng thì hệ thống chặn, không "mặc định cho qua" | E5 | 503 + readback không đổi + phục hồi | NOT RUN |
| Tenant Owner không duyệt được tài liệu | B2 | 403 + readback | NOT RUN |

Sau buổi demo, cập nhật cột Trạng thái thành `PASS / FAIL / BLOCKED` kèm link evidence.

## 8. Limitations đã biết (cập nhật sau khi chạy)

Đối chiếu trên bản mã được cung cấp (`main`, `develop`, `feature/LIV-113/114/115/119`). **Danh sách này phải được cập nhật lại theo kết quả preflight và demo thật.**

**Chưa có trong repo (⇒ không claim):**
- Controller S01 (login/JWT), S04 (review/approval/publish), S02 (source validation, export); route Gateway tới các service; OpenAPI (`contracts/openapi` chỉ có README); test integration/e2e của sản phẩm.
- UI cho **Publish** và **Audit/History**: phần này trình bày bằng API (xem kịch bản trình bày).
- Source Check chỉ **xác minh SHA** (S02). Phân tích AST/relevance thuộc S03, Sprint 4 (LIV-127).
- Cơ chế service identity cho API nội bộ chưa quyết định (SEC-DES-01) ⇒ S04 chưa gọi được API-039.

**Đã có nhưng chưa merge / chưa chạy trên stack thật:**
- S3-US02-T02: S01 fresh authorization (API-039) + migration V3 + Manager UI + bộ Postman. Kiểm chứng trong môi trường độc lập (PostgreSQL 16 + JUnit 5: 50 test; Vitest: 69 test) — **chưa** build bằng Maven/Spring Boot 4.1.1.
- Harness S3-DEMO01 (selftest 9/9, `check-all` 25/25) và script khởi tạo DB: chỉ được kiểm chứng với mock/PostgreSQL cục bộ.

**Hạ tầng (§5.0):** G1–G8.

**Hệ quả:** nếu các điểm trên chưa đổi tại thời điểm demo, preflight sẽ exit 1 và các mục tương ứng **không được claim**. Ngoài phạm vi theo thiết kế (không phải lỗi): xem mục 1.

## 9. Mẫu ghi evidence (điền khi chạy — Test Strategy 05.1 §4, §6)

| Trường | Giá trị |
|---|---|
| Ngày/giờ chạy | |
| Người chạy (Validator, khác Implementer) | |
| OS / Docker / JDK / Node | |
| Repo LivingDocs: branch + commit SHA | |
| Repo nguồn demo: tên + tracked branch + SHA `S0` / `S1` | |
| Gateway URL / ports | |
| Kết quả preflight (exit code + log) | |

| Test ID | Kịch bản/bước | Actor | Expected | Actual | PASS/FAIL/BLOCKED | Evidence (log/screenshot/PR/CI/Bug) |
|---|---|---|---|---|---|---|
| S3-DEMO-A1 | | | | | NOT RUN | |

Quy tắc: FAIL ⇒ tạo Jira Bug (Environment, Steps, Expected/Actual, evidence, link Test Case + task); sau fix phải **retest** và giữ lịch sử FAIL → FIX → RETEST PASS, không ghi đè evidence cũ.

## 10. Khoảng trống contract & phụ thuộc (phát hiện khi viết harness)

Harness bám LD-API-001 v0.4.1; các điểm dưới đây tài liệu chưa chốt nên harness **phải suy ra** (được liệt kê tự động ở cuối `report.md`). Cần owner service xác nhận:

| # | Câu hỏi mở | Harness đang giả định | Owner |
|---|---|---|---|
| 1 | Client lấy `sourceValidationReference` (do S02 cấp) bằng API nào? | POST `/revalidations` (API-114) → theo `JobAccepted.statusUrl` → đọc `validationId` | S04/S02 (LIV-99, 122, 123) |
| 2 | Draft thủ công được bind `source_sha` khi nào/ra sao? `DocumentCreate` không có field source | S04 tự bind head hiện tại khi tạo; test A1 FAIL nếu thiếu `sourceBinding.headSha` | S04 |
| 3 | Invitation token đi qua kênh nào trong môi trường dev? | Response API-019 trả `inviteToken` | S01 |
| 4 | Platform Admin bootstrap | Có sẵn, cấp qua env | S01 |
| 5 | Mã lỗi khi source đổi lúc **Final Approve** (contract chỉ nêu cho Publish) | 409/422 + problem+json `code` | S04 |
| 6 | Tên field kết quả export (`branchName`, `pullRequestUrl`, `commitSha`) | dò theo nhiều tên | S02 |
| 7 | Body: API-011/014/029/113/114/132 | xem `lib/contract.mjs` mục `[ASSUMED]` | từng owner |
| 8 | Cơ chế S04 → S01 (service identity) cho API-039 | Chưa có; verifier mặc định từ chối mọi caller | Security (SEC-DES-01) |
| 9 | Cửa sổ race: quyền có thể bị thu hồi ngay sau khi S01 trả `allowed` (LD-API-001 §4.2 thừa nhận không có transaction xuyên service) | S04 gọi API-039 trong transition, tôn trọng `expiresAt` (30 giây — đề xuất) | S04/S01 |
| 10 | Mã lý do thu hồi: `PERMISSION_REVOKED` (từng giữ Manager, nay không) so với `FORBIDDEN_SCOPE` (chưa từng) | E2 kiểm **đúng** `PERMISSION_REVOKED` | S04 |

**Phụ thuộc tiến độ:** preflight phải exit 0 (route CORE có thật) — gồm LIV-115/121 (Gateway+JWT), LIV-97/98/99/120/123 (S04), LIV-122 (S02 source validation), và Repository Connection + GitHub App thật. **AST/relevance (LIV-127, Sprint 4) chưa nằm trong harness** — xem Q2.

## 11. Phản hồi → Product Backlog

Danh sách 14 mục sẵn sàng nhập vào Jira: **`S3-DEMO01-backlog-import.csv`** (Jira → *Import issues from CSV*; ánh xạ `Summary`, `Issue Type`, `Priority`, `Labels`, `Description`). Mỗi mục bám một phát hiện đã kiểm chứng ở §5.0/§8/§10 và có AC.

Quy trình sau demo:
1. **Kiểm tra trùng** với Story sẵn có trước khi tạo — đặc biệt LIV-84, LIV-97/98/99, LIV-113/115, LIV-120–123, LIV-127, LIV-132 (một số mục trong CSV có ghi chú "kiểm tra trùng").
2. Gắn mọi issue mới vào **LIV-102** (liên kết "relates to"), đặt Sprint theo Product Owner.
3. Phản hồi của stakeholder trong buổi demo: thêm vào cùng danh sách theo mẫu *Mô tả — Kịch bản/bước phát hiện — Evidence — Ưu tiên đề xuất*.
4. Các mục "Ngoài phạm vi" ở §1 đã có Story ở Sprint 4 (LIV-103…106, 124…132): chỉ **link**, không tạo trùng.

## 12. Definition of Done — S3-DEMO01

Đối chiếu DoD chung (7 điều). Cột "Trạng thái" phản ánh những gì **S3-DEMO01 tự cung cấp** và những gì **phụ thuộc** task khác.

| # | DoD | Trạng thái |
|---|---|---|
| 1 | Thay đổi code đúng scope + migration thuộc service owner | Code của task = harness, preflight, snapshot, script khởi tạo DB (không sửa service). Migration V3 thuộc S01/LIV-84 — cần hợp nhất. ✅ phần S3-DEMO01 · ⏳ V3 |
| 2 | API/OpenAPI contract cập nhật | ⏳ **Phụ thuộc**: `contracts/openapi` trống; 7 khoảng trống contract (§10) — backlog |
| 3 | UI thật nếu có tương tác | Staff UI (LIV-119) ✅; Manager UI (T02) chưa merge; Publish/Audit UI ❌ chưa có — trình bày qua API, ghi limitation |
| 4 | Guard auth/tenant/state tại backend | Được **kiểm** bởi kịch bản B/C/D/E (403/404/409/412/428/503 + readback); guard là việc của S01/S04 |
| 5 | Unit + API/contract + integration + negative tests | Harness selftest **9/9** (đúng contract + 7 lỗi cố ý bị bắt + thiếu cấu hình → BLOCKED); `check-all.sh` 25/25; negative A–E. ⏳ chưa chạy trên stack thật |
| 6 | CI pass, PR được reviewer khác duyệt | Workflow selftest có sẵn; ⏳ cần PR + reviewer (Cường/QA buddy) |
| 7 | Evidence Jira/PR/log/test và demo được trên LivingDocs | ⏳ **Chưa usable ⇒ chưa DONE**: cần stack thật + người xác nhận ngoài đội |

Checklist đóng task:
- [ ] Snapshot sạch (`snapshot.sh` exit 0) và đính vào evidence
- [ ] Preflight exit 0 trên môi trường demo
- [ ] **Người ngoài đội** chạy lại mục 5 → 6 từ clone sạch và ký `report.md` (Validator ≠ Implementer — Test Strategy §9)
- [ ] Kịch bản A, B, C có PASS thật; D tối thiểu D1, D2; E có kết quả thật (PASS/FAIL/BLOCKED nêu rõ)
- [ ] Reviewer xem được version/state/audit thay đổi thật (API-104/109/111/121/125) và sau restart
- [ ] Không dùng `demo-service-a/b` làm bằng chứng
- [ ] §7 và §8 cập nhật theo kết quả thực; backlog đã tạo và liên kết LIV-102; mỗi FAIL có Jira Bug
- [ ] Runbook đăng ở `docs/demo/` và Confluence (Phụ lục A); PR được reviewer khác duyệt; CI pass

---

## Phụ lục A — Vị trí trên Confluence (theo cây Project Knowledge Base)

| Nội dung | Trang đề xuất | Ghi chú |
|---|---|---|
| Runbook này + kịch bản trình bày | `05.5 Release & Deployment` (trang con "S3-DEMO01 — Sprint Review Runbook") | Nội dung giống `docs/demo/` |
| Test case `S3-DEMO-A1…E5` (bảng §6) | `05.2 Test Case Repository` | Theo mẫu Test Strategy §10 (Jira Task → Test Case → Test Run → Evidence) |
| `report.md`, `calls.jsonl`, snapshot của lần chạy chuẩn | `05.3 Test Execution & Evidence` | **Không ghi đè** evidence cũ; giữ lịch sử FAIL → FIX → RETEST PASS |
| Bug phát sinh | `05.4 Defect & Validation Summary` + Jira Bug | — |
| Báo cáo Sprint 3 / Retrospective | `01.9 Weekly & Sprint Reports` | Tham chiếu kết quả PASS/FAIL/BLOCKED |
| Quyết định Q1–Q6 (sau khi PO xác nhận) | `01.6 Decision Log` | Số hiệu `LD-DEC-0xx` do Decision Log cấp |
| Deliverable + rủi ro | `01.4 Deliverables Register`, `01.5 RAID Log` | Phụ lục B, C |

## Phụ lục B — Dòng RAID Log đề xuất (`01.5`)

| Loại | Mô tả | Tác động | Biện pháp | Owner |
|---|---|---|---|---|
| Risk | Service S01/S02/S04/Gateway chưa có API thật tại thời điểm demo | Không có luồng end-to-end để claim; demo trở thành báo cáo hạn chế | Preflight là cổng; chỉ demo phần có route; backlog theo CSV | *(điền)* |
| Issue | Clean-start không tái lập được (compose chỉ có PostgreSQL, `.env.example` lệch, thiếu script role/schema) | Người ngoài đội không chạy lại được (vi phạm AC) | Script khởi tạo DB kèm theo; backlog Compose + `.env` | *(điền)* |
| Risk | Cơ chế service identity (SEC-DES-01) chưa quyết định | S04 không gọi được S01 ⇒ quyền Manager không kiểm tra tươi ⇒ E2/E5 không đạt | ADR cơ chế; verifier mặc định an toàn (từ chối) | *(điền)* |
| Risk | Cửa sổ race thu hồi role giữa S01 và S04 (LD-API-001 §4.2) | Quyền có thể hiệu lực thêm khoảng ngắn sau khi bị thu hồi | Gọi API-039 trong transition; `expiresAt` ngắn; contract freshness | *(điền)* |
| Dependency | Migration V3 (workspace/role) trùng phạm vi LIV-84 | Flyway chặn trùng version; chậm S01 | Hợp nhất một migration | *(điền)* |
| Assumption | Source Check Sprint 3 = SHA qua S02; AST ở Sprint 4 (LIV-127) | Stakeholder kỳ vọng AST trong demo này | Q2 đã chọn; fixture AST sẵn sàng | PO |
| Assumption | Kết quả harness trên mock phản ánh contract LD-API-001 v0.4.1; tên field suy ra (§10) | Có thể lệch OpenAPI thật | Cập nhật `lib/contract.mjs` khi có OpenAPI | *(điền)* |

## Phụ lục C — Dòng Deliverables Register đề xuất (`01.4`)

| ID | Tên | Nội dung | Trạng thái |
|---|---|---|---|
| *(Register cấp, ví dụ `DEL-OPS-xx`)* | S3-DEMO01 — Sprint Review demo + runbook tái lập | `docs/demo/*`, `tests/e2e/s3-demo/*`, `infrastructure/docker/postgres/init/*` | **DRAFT** — chưa chạy trên stack thật; DONE khi §12 đạt |
