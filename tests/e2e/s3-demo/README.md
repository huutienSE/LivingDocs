# S3-DEMO01 — Demo harness

Chạy **kịch bản demo trên LivingDocs thật** qua API Gateway và ghi evidence tự động.
Yêu cầu: Node ≥ 20, `git`. Không có dependency npm.

## Chạy

```bash
export LD_GATEWAY_URL=http://127.0.0.1:8081
export DEMO_PLATFORM_ADMIN_EMAIL=...      DEMO_PLATFORM_ADMIN_PASSWORD=...   # Platform Admin bootstrap của S01
export DEMO_REPOSITORY_CONNECTION_ID=...  # tạo thủ công qua UI (GitHub App/OAuth cần người thao tác)
export DEMO_SOURCE_REPO_URL=git@github.com:<org>/<repo>.git   # repo nguồn được tài liệu hóa (demo_service_a/b)
export DEMO_TRACKED_BRANCH=main
export DEMO_RESTART_CMD="docker compose -f infrastructure/docker/compose.yaml restart"   # tuỳ chọn → test A8

bash preflight.sh               # route CORE đã có chưa? (exit 0 mới đi tiếp)
node run.mjs seed               # tạo dữ liệu qua API thật → fixtures.local.json (KHÔNG commit)
node run.mjs run all            # A,B,C,D → evidence/<runId>/report.md
node run.mjs run B              # hoặc chạy riêng một kịch bản
```

Exit code: `0` tất cả PASS · `1` có FAIL · `2` không FAIL nhưng có BLOCKED (chưa chứng minh được).

## Biến môi trường
| Biến | Ý nghĩa |
|---|---|
| `DEMO_S01_STOP_CMD` / `DEMO_S01_START_CMD` | tuỳ chọn → test **E5** (S01 không khả dụng ⇒ fail-closed). Lệnh dừng/khởi động lại S01, ví dụ `docker compose stop s01` / `docker compose start s01`. Harness luôn chạy lệnh khởi động lại trong `finally` để không để S01 tắt. Thiếu → E5 = BLOCKED |
| `DEMO_PUSH_MODE` | `git` (mặc định: harness tự push commit marker để tạo SHA mới) hoặc `manual` (bạn tự push khi được nhắc) |
| `DEMO_FIXTURES` / `DEMO_EVIDENCE_DIR` | đường dẫn fixtures / thư mục evidence |

Harness cần quyền **push** vào repo nguồn demo cho kịch bản C (commit `.livingdocs-demo/source-change-marker.txt`, vô hại).

Kiểm tra chính harness (không cần hệ thống LivingDocs): `npm run selftest` — kỳ vọng `SELFTEST OK (9/9)` (mock đúng contract, 7 lỗi cố ý bị bắt, thiếu cấu hình S01 → BLOCKED).

## Cấu trúc
- `lib/contract.mjs` — **mọi request body**, đánh dấu field có trong LD-API-001 (`[DOC]`) và field suy ra (`[ASSUMED]`). Khi OpenAPI được chốt, chỉ sửa file này.
- `seed.mjs` — dựng Tenant A/B, workspace, 8 tài khoản (gồm Manager sẽ bị thu hồi), collection qua API (không insert DB).
- `scenarios.mjs` — A (positive), B (No Self Approval), C (stale SHA), D (sai tenant/quyền), **E** (role bị thu hồi + S01 tắt ⇒ fail-closed). 29 test `S3-DEMO-A1…E5`.
- `preflight.sh` — kiểm route CORE qua Gateway (exit 0/1/2); `snapshot.sh` — chụp commit/branch/SHA repo nguồn/phiên bản công cụ (exit 1 nếu repo DIRTY); `check-all.sh` — kiểm tra mọi file code của harness một lệnh.
- `lib/evidence.mjs` — `calls.jsonl` (mọi HTTP call, đã che secret), `results.json`, `report.md`.
- `mock/` + `test/selftest.mjs` — **chỉ để kiểm chứng harness** (`npm run selftest`). Mock KHÔNG phải LivingDocs và KHÔNG được dùng làm bằng chứng demo.

## Fixture AST (sau LIV-127)
`fixtures/apply-source-change.mjs <repo> <relevant|irrelevant> [--commit]` tạo thay đổi mã nguồn có/không ảnh hưởng tài liệu để chứng minh S03 phân biệt được (LD-DEC-030 §10). Không push, giữ CRLF, từ chối nếu file đã đổi. Chưa có test harness cho phần này — chờ contract Drift của LIV-127. Xem runbook §6.5.

## Nguyên tắc
- Case bị từ chối luôn readback: bằng chứng "không mutate" = ETag/state không đổi trước-sau, không chỉ status 403.
- Test không đủ điều kiện chạy ⇒ `BLOCKED` kèm lý do, không bao giờ tự PASS.
- Mục "contract được suy ra" cuối `report.md` liệt kê những gì harness phải đoán — phải được owner service xác nhận.
