# LIV-145 — Staff Review Context (API-116)

Kiểm chứng local **04/12/2026, Asia/Bangkok (UTC+7)** trên nhánh gộp
`feature/LIV-144-s04-staff-review-queue`, source baseline `324729b`.
Phạm vi tài liệu: **API-116 — Staff Review Context**.
[Evidence riêng](LIV-145-test-evidence.json) · [Báo cáo tích hợp chung](staff-review-integration.md).

## Hành vi nghiệp vụ

`GET /api/v1/document-versions/{versionId}/review-context`

- Đọc version/content snapshot, submission, template/baseline nullable và evidence thuộc đúng version.
- SuccessResponse<ReviewContextView>, code REVIEW_CONTEXT_LOADED; source reference không được dùng thay nội dung.
- Strong ETag băm toàn representation; If-None-Match strong/weak/wildcard theo HTTP conditional GET.
- Snapshot, scope và ETag được đọc trong cùng transaction REPEATABLE_READ, dưới tenant RLS.

## Quyền và phạm vi dữ liệu

STAFF + DOCUMENT_READ + WORKSPACE_VIEW trong đúng workspace/repository grant. Không nhận scope từ client và không gọi fresh cho GET.

Tenant/workspace/repository được kiểm tại backend; không tin scope/role do client tự khai.
Dữ liệu live tạo qua API với S01/S02 thật; không SQL seed candidate, cấp role hoặc đặt grant VERIFIED.

## Kiểm chứng của API này

| Loại bằng chứng | Kết quả |
| --- | --- |
| HTTP live của API-116 | **45 requests** trong runner, gồm success và lỗi có chủ đích |
| Assertion riêng endpoint | **45 checks PASS**, 0 failed; không phải số test case độc lập |
| Newman | **4 requests / 18 assertions PASS** của API-116 |
| Component liên quan | **19 tests**, 0 failure/error/skip; là subset của regression chung, không phải S01/S02 live |

- Nội dung/evidence UUID/submission khớp đầu vào tạo qua API thật; conditional GET trả 304 đúng.
- ETag Context dùng được cho minor edit; sau edit ETag và content revision thay đổi, validator cũ nhận representation mới.
- Wrong role/scope, UUID không tồn tại, query/media sai bị từ chối; GET không mutate.
- Context và snapshot/editor còn đúng sau S04 restart; DB timeout/recovery được kiểm chứng.

S01 outage trả **503 AUTHORIZATION_UNAVAILABLE**; S02 outage làm S01 loại effective repository permission,
request trả **403 REVIEW_FORBIDDEN**. Revoke role và repository grant thật của tài khoản test riêng cũng chặn JWT cũ.
Các kiểm tra DB không mutate, rollback/recovery và runtime readiness có trace chung; không cộng thành số check riêng của từng API.
Dịch vụ/quyền test đã được khôi phục; không thay role/grant tài khoản B/C.

Các assertions liên API và state/readback dùng chung nằm trong [trace gốc](staff-review-integration-evidence.json).
Evidence riêng giữ source index/hash để truy ngược; export/đổi tên tài liệu không chạy lại test.

## Giới hạn còn lại

| Phần | Tác động |
| --- | --- |
| Template/baseline có dữ liệu | Chưa có dữ liệu template và APPROVED/PUBLISHED baseline tạo qua flow thật trong lượt này; nullable context đã live, populated fields mới có component coverage. |
| Source file/entity/diff | Đầu vào hiện có commit-level reference/binding/evidence UUID; chưa có artifact file/entity/diff từ producer thật. Không dựng nội dung thay thế. |
| Transition ngoài đợt kiểm chứng | Không chạy các transition quyết định review trong phạm vi tích hợp này; không tuyên bố history/ETag đã được nghiệm thu qua các action bị loại. |
| Repository-free | Input/fresh DOCUMENT_* hiện yêu cầu repository; không có live repository-free evidence. Không chặn luồng có repository. |
| Dataset tenant/repository độc lập | Chưa có candidate thứ hai với tenant/repository/binding/grants độc lập. Component có RLS/pool isolation; live có scope/UUID/cross-version/revoke, không gọi đó là full cross-tenant dataset. |
| Gateway error envelope | Gateway 401 thiếu Problem body; direct S04 đúng. Preflight cold JWKS từng timeout 2000ms rồi probe độc lập phục hồi; chưa sửa Gateway trong scope này. |
| Nghiệm thu và hiệu năng | Chưa có FE/load/SLA hoặc remote CI cho phần bổ sung chưa push; local PASS không thay Owner/QA/reviewer acceptance. |

Đây là kết quả review kỹ thuật và kiểm chứng local trong phạm vi endpoint; không tuyên bố toàn Story/Jira Done.

## Tái hiện và nguồn

Runner: [test_staff_review_live_integration.py](../../scripts/test_staff_review_live_integration.py).
Collection: [Staff Review live integration](../../tests/postman/staff-review-live-integration.postman_collection.json).
Lệnh chạy, flags fault/revoke, private-config requirements và component log được ghi trong [báo cáo chung](staff-review-integration.md).

Nguồn phạm vi: [Jira LIV-145](https://huutiense25.atlassian.net/browse/LIV-145), đọc lại ngày 04/12/2026, trạng thái In Progress.
Các bản Confluence do Owner công bố, tác giả/phiên bản/thời gian và mức xác thực được ghi tại mục nguồn của báo cáo chung.
Evidence có source/runtime/artifact hashes và Surefire suite metadata; test authority/data của component không được dùng làm live proof.
Master Decision giữ nguyên; tài liệu này không tự phê duyệt contract candidate hoặc thay kết quả CI/QA/Owner review.
