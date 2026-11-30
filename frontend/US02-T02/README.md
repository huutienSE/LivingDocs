# LIV-121 · S3-US02-T02 — Manager Decision security tests (API qua Gateway)

Kiểm thử nghiệm thu cho **S3-US02-T02**: *cross-service eligible manager decision UI and security tests*.
AC: **403/guard errors, no owner implicit approval, no self approval** — kèm revoked role và cross-tenant.

| File | Loại | Chạy với |
|---|---|---|
| `LIV-121-manager-decision.postman_collection.json` | API qua Gateway (56 request, 162 assertion) | Newman |
| `LIV-121-local.postman_environment.example.json` | Environment mẫu, **không có secret** | — |

Không mock service/DB trong các test này (LD-SPR3-GUIDE-001 §6.1). Unit/component test của UI nằm ở `frontend/` (Vitest); unit + PostgreSQL integration test của S01 nằm ở `backend/identity-organization-service/src/test`.

## 1. Điều kiện chạy

Cần stack thật: PostgreSQL (Flyway S01 **gồm V3 workspace/role**, S04) + S01 (login + API-039 fresh authorization + API-036 role admin) + S04 (API-122/123/124/125, **gọi S01 trong transition**) + Gateway (route + JWT).

### Seed tối thiểu

| Biến | Dữ liệu |
|---|---|
| Tenant A, Tenant B | 2 tenant; tenant A có workspace `workspaceIdA` |
| `mgrA*` | Identity có role **Manager** trong workspace A, **không phải** tác giả/người sửa của bất kỳ version nào bên dưới |
| `authorMgrA*` | Identity có **Manager + Developer** trong workspace A; là **tác giả/người sửa** của `versionIdSelf` |
| `ownerA*` | **Tenant Owner** của tenant A, **không có** Workspace Role nào |
| `mgrB*` | Manager trong workspace của tenant B |
| `devA*` | Developer tenant A, không có role Manager; tác giả của các version còn lại |
| `revokedMgrA*` | Manager (+Developer) trong workspace A; cần `membershipIdRevokedMgrA` và `membershipRevisionRevokedMgrA` của Workspace Membership này |
| `versionIdApprove`, `versionIdSelf`, `versionIdReturn`, `versionIdRevoke` | 4 Document Version tenant A ở `IN_REVIEW / MANAGER_APPROVAL` (đã Staff PASS, bind source SHA hiện hành) |
| `versionIdB` | 1 version tenant B ở `IN_REVIEW / MANAGER_APPROVAL` |
| `revokedMgrRolesAfterRevoke` | JSON mảng role còn lại sau khi thu hồi, mặc định `["DEVELOPER"]` |

⚠️ Folder **07** (thu hồi role) và **09** (quyết định) **làm thay đổi dữ liệu**. Mỗi lần chạy cần reset seed (chạy lại Flyway + seed). Nếu không, các assertion về state/ETag sẽ sai vì dữ liệu đã đổi, không phải vì lỗi sản phẩm.

## 2. Chạy

```bash
cd tests/e2e/manager-decision
npx newman run LIV-121-manager-decision.postman_collection.json \
  -e LIV-121-local.postman_environment.example.json \
  --env-var baseUrl=http://localhost:8081 \
  --env-var mgrAPassword="$LD_MGR_A_PASSWORD" --env-var authorMgrAPassword="$LD_AUTHOR_MGR_A_PASSWORD" \
  --env-var ownerAPassword="$LD_OWNER_A_PASSWORD" --env-var mgrBPassword="$LD_MGR_B_PASSWORD" \
  --env-var devAPassword="$LD_DEV_A_PASSWORD" --env-var revokedMgrAPassword="$LD_REVOKED_MGR_A_PASSWORD" \
  --env-var versionIdApprove=... --env-var versionIdSelf=... --env-var versionIdReturn=... \
  --env-var versionIdRevoke=... --env-var versionIdB=... --env-var tenantIdA=... \
  --env-var workspaceIdA=... --env-var membershipIdRevokedMgrA=... \
  --reporters cli,junit --reporter-junit-export newman/report.xml
```

Mật khẩu/token lấy từ CI secret store, **không** commit vào environment hay log.

## 3. Test phủ gì

| Folder | Mục đích | AC |
|---|---|---|
| 00 | Đăng nhập 6 actor | — |
| 01 | Queue/context hợp lệ, lấy ETag baseline | — |
| 02 | Không token / token hỏng / header giả `X-Role` bị bỏ qua | 403/guard |
| 03 | **Tenant Owner không duyệt được** (queue, context, FINAL_APPROVE với ETag hợp lệ) | no owner implicit approval |
| 04 | **Tác giả (đa vai trò) tự duyệt → 403 `SELF_APPROVAL_FORBIDDEN`**, history không có quyết định | no self approval |
| 05 | Cross-tenant 2 chiều + queue cô lập + không lộ sự tồn tại | cross-tenant |
| 06 | Developer cùng tenant | 403 |
| 07 | **Role bị thu hồi, JWT vẫn còn hiệu lực → 403 `PERMISSION_REVOKED`** | revoked role |
| 08 | If-Match/Idempotency-Key/validation (BVA) | guard errors |
| 09 | Quyết định hợp lệ + idempotency; Manager độc lập duyệt được version mà đồng nghiệp làm tác giả (đối chứng) | — |

Mọi ca bị từ chối có request **readback** (state + ETag không đổi). Status 403 một mình **không** đủ làm bằng chứng.

## 4. Không phủ — cần test riêng

- **S01 không khả dụng ⇒ fail-closed (503 `DEPENDENCY_UNAVAILABLE`, không mutate):** Postman không dừng được service. Chạy thủ công: dừng container S01, gọi S3-MGR-61 (hoặc FINAL_APPROVE bất kỳ), kỳ vọng 503 và version không đổi; đính log vào evidence.
- **Race thu hồi giữa lúc S01 trả "allowed" và lúc S04 commit:** LD-API-001 §4.2 thừa nhận không có transaction xuyên service; chưa có contract freshness/revocation để test. Xem `docs/implementation/S3-US02-T02-manager-decision-contract-notes.md` mục "Câu hỏi mở".
- **UI E2E (Playwright):** chưa viết — chưa có stack thật để chạy.

## 5. Đã được kiểm chứng gì khi soạn

Collection được chạy bằng Newman 6.2.3 với một **mock tạm** (không bàn giao) mô phỏng contract:

- mock đúng contract → 56 request, 162 assertion, 0 lỗi;
- 6 lỗi cố ý (Owner được duyệt, tự duyệt, JWT cũ còn quyền, cross-tenant rò rỉ, request bị từ chối vẫn làm đổi state, replay ghi 2 quyết định) → **đều bị bắt** đúng test dự kiến.

Điều này chỉ chứng minh collection **biết bắt lỗi**; **chưa** có lần chạy nào trên LivingDocs thật. Kết quả thật phải đính từ Newman/CI khi stack sẵn sàng.
