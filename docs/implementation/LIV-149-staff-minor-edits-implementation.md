# LIV-149 — Staff Minor Edit and Editor History (API-119)

Kiểm chứng local **04/12/2026, Asia/Bangkok (UTC+7)** trên nhánh gộp
`feature/LIV-144-s04-staff-review-queue`, source baseline `324729b`.
Phạm vi tài liệu: **API-119 — Staff Minor Edit and Editor History**.
[Evidence riêng](LIV-149-test-evidence.json) · [Báo cáo tích hợp chung](staff-review-integration.md).

## Hành vi nghiệp vụ

`PATCH /api/v1/document-versions/{versionId}/staff-edits`

- Nhận baseContentRevisionNo, corrections và reason; strong If-Match bắt buộc.
- Correction dùng UTF-16 offsets, expected text khớp/duy nhất, không overlap hoặc no-op.
- Chỉ correction trong prose của MARKDOWN/TEXT; không sửa heading/code/markup hoặc thay toàn candidate. Budget 1–20 corrections không phải giới hạn minor theo LOC.
- Append content revision/editor/audit và tăng version revision atomically; giữ state/stage/source/template binding.
- Trả SuccessResponse<DocumentVersionView> và ETag mới. Retry bằng ETag cũ bị 412; không có idempotency replay.

## Quyền và phạm vi dữ liệu

STAFF + DOCUMENT_STAFF_REVIEW trong scope; API-038 rồi S01 API-039 fresh. Read phase đóng trước HTTP; write phase kiểm lại state/revision/content/binding trước commit.

Tenant/workspace/repository được kiểm tại backend; không tin scope/role do client tự khai.
Dữ liệu live tạo qua API với S01/S02 thật; không SQL seed candidate, cấp role hoặc đặt grant VERIFIED.

## Kiểm chứng của API này

| Loại bằng chứng | Kết quả |
| --- | --- |
| HTTP live của API-119 | **33 requests** trong runner, gồm success và lỗi có chủ đích |
| Assertion riêng endpoint | **40 checks PASS**, 0 failed; không phải số test case độc lập |
| Newman | **1 requests / 5 assertions PASS** của API-119 |
| Component liên quan | **20 tests**, 0 failure/error/skip; là subset của regression chung, không phải S01/S02 live |

- ETag từ Context được chấp nhận; prose typo được sửa, content/revision/ETag đổi và editor identity đúng.
- State/stage vẫn STAFF_REVIEW; source/template binding giữ nguyên. GET Context/History đọc lại được nội dung/editor.
- Thiếu/weak/malformed/wrong-version/stale ETag, base snapshot cũ, heading/no-op/overlap/binding spoofing và Draft state bị chặn.
- Hai edit cùng ETag chỉ một 200/một 412. Audit-write failure rollback cả content/version update; sau phục hồi chỉ commit một revision. Editor/content/audit bền vững sau restart.

S01 outage trả **503 AUTHORIZATION_UNAVAILABLE**; S02 outage làm S01 loại effective repository permission,
request trả **403 REVIEW_FORBIDDEN**. Revoke role và repository grant thật của tài khoản test riêng cũng chặn JWT cũ.
Các kiểm tra DB không mutate, rollback/recovery và runtime readiness có trace chung; không cộng thành số check riêng của từng API.
Dịch vụ/quyền test đã được khôi phục; không thay role/grant tài khoản B/C.

Các assertions liên API và state/readback dùng chung nằm trong [trace gốc](staff-review-integration-evidence.json).
Evidence riêng giữ source index/hash để truy ngược; export/đổi tên tài liệu không chạy lại test.

## Giới hạn còn lại

| Phần | Tác động |
| --- | --- |
| No Self Final Approval live | Chưa nghiệm thu được qua S04 API-124 manager-decisions: contract PLANNED, runtime chưa có handler. Đã chứng minh editor history bền vững, chưa chứng minh Manager từ chối chính editor qua API thật. |
| Repository-free | Input/fresh DOCUMENT_* hiện yêu cầu repository; không có live repository-free evidence. Không chặn luồng có repository. |
| Dataset tenant/repository độc lập | Chưa có candidate thứ hai với tenant/repository/binding/grants độc lập. Component có RLS/pool isolation; live có scope/UUID/cross-version/revoke, không gọi đó là full cross-tenant dataset. |
| Gateway error envelope | Gateway 401 thiếu Problem body; direct S04 đúng. Preflight cold JWKS từng timeout 2000ms rồi probe độc lập phục hồi; chưa sửa Gateway trong scope này. |
| Nghiệm thu và hiệu năng | Chưa có FE/load/SLA hoặc remote CI cho phần bổ sung chưa push; local PASS không thay Owner/QA/reviewer acceptance. |

Đây là kết quả review kỹ thuật và kiểm chứng local trong phạm vi endpoint; không tuyên bố toàn Story/Jira Done.

## Tái hiện và nguồn

Runner: [test_staff_review_live_integration.py](../../scripts/test_staff_review_live_integration.py).
Collection: [Staff Review live integration](../../tests/postman/staff-review-live-integration.postman_collection.json).
Lệnh chạy, flags fault/revoke, private-config requirements và component log được ghi trong [báo cáo chung](staff-review-integration.md).

Nguồn phạm vi: [Jira LIV-149](https://huutiense25.atlassian.net/browse/LIV-149), đọc lại ngày 04/12/2026, trạng thái In Progress.
Các bản Confluence do Owner công bố, tác giả/phiên bản/thời gian và mức xác thực được ghi tại mục nguồn của báo cáo chung.
Evidence có source/runtime/artifact hashes và Surefire suite metadata; test authority/data của component không được dùng làm live proof.
Master Decision giữ nguyên; tài liệu này không tự phê duyệt contract candidate hoặc thay kết quả CI/QA/Owner review.
