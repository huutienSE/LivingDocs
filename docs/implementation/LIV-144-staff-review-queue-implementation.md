# LIV-144 — Staff Review Queue (API-115)

Kiểm chứng local **04/12/2026, Asia/Bangkok (UTC+7)** trên nhánh gộp
`feature/LIV-144-s04-staff-review-queue`, source baseline `324729b`.
Phạm vi tài liệu: **API-115 — Staff Review Queue**.
[Evidence riêng](LIV-144-test-evidence.json) · [Báo cáo tích hợp chung](staff-review-integration.md).

## Hành vi nghiệp vụ

`GET /api/v1/review-queue`

- Đọc candidate IN_REVIEW / STAFF_REVIEW từ canonical S04; scope được áp trước pagination/count.
- AND filters: workspace, repository connection, template, severity và khoảng submission inclusive.
- Sort REPOSITORY/TEMPLATE/DRIFT_SEVERITY/SUBMISSION_DATE, ASC/DESC, NULL cuối và versionId ASC phá hòa.
- Mặc định page 0, size 20, submission DESC; max size 100 và query timeout 2000ms cấu hình được.
- SuccessResponse<ReviewQueueView> gồm items/page/size/totalElements, code REVIEW_QUEUE_LOADED; GET không ghi dữ liệu.

## Quyền và phạm vi dữ liệu

STAFF + DOCUMENT_READ + WORKSPACE_VIEW trong cùng workspace grant; repository phải nằm trong grant đó. API-038 trước transaction; không gọi fresh API-039 cho GET.

Tenant/workspace/repository được kiểm tại backend; không tin scope/role do client tự khai.
Dữ liệu live tạo qua API với S01/S02 thật; không SQL seed candidate, cấp role hoặc đặt grant VERIFIED.

## Kiểm chứng của API này

| Loại bằng chứng | Kết quả |
| --- | --- |
| HTTP live của API-115 | **64 requests** trong runner, gồm success và lỗi có chủ đích |
| Assertion riêng endpoint | **57 checks PASS**, 0 failed; không phải số test case độc lập |
| Newman | **1 requests / 5 assertions PASS** của API-115 |
| Component liên quan | **13 tests**, 0 failure/error/skip; là subset của regression chung, không phải S01/S02 live |

- Candidate Submit xuất hiện, Draft chưa Submit không xuất hiện; tập kết quả đúng workspace/repository.
- Tám tổ hợp sort/direction ổn định, phân trang/count, filter không có dữ liệu và trang rỗng.
- Query lạ/lặp/rỗng, enum/ngày/budget sai bị 400; scope ngoài quyền bị 403.
- Không mutate DB khi đọc hoặc bị từ chối; DB timeout trả sanitized 500 và phục hồi.

S01 outage trả **503 AUTHORIZATION_UNAVAILABLE**; S02 outage làm S01 loại effective repository permission,
request trả **403 REVIEW_FORBIDDEN**. Revoke role và repository grant thật của tài khoản test riêng cũng chặn JWT cũ.
Các kiểm tra DB không mutate, rollback/recovery và runtime readiness có trace chung; không cộng thành số check riêng của từng API.
Dịch vụ/quyền test đã được khôi phục; không thay role/grant tài khoản B/C.

Các assertions liên API và state/readback dùng chung nằm trong [trace gốc](staff-review-integration-evidence.json).
Evidence riêng giữ source index/hash để truy ngược; export/đổi tên tài liệu không chạy lại test.

## Giới hạn còn lại

| Phần | Tác động |
| --- | --- |
| Chờ nguồn severity S03 | Chưa có producer/transport và mapping đúng candidate/version/source. Giữ NULL; không chặn queue thủ công. |
| Repository-free | Input/fresh DOCUMENT_* hiện yêu cầu repository; không có live repository-free evidence. Không chặn luồng có repository. |
| Gateway error envelope | Gateway 401 thiếu Problem body; direct S04 đúng. Preflight cold JWKS từng timeout 2000ms rồi probe độc lập phục hồi; chưa sửa Gateway trong scope này. |
| Nghiệm thu và hiệu năng | Chưa có FE/load/SLA hoặc remote CI cho phần bổ sung chưa push; local PASS không thay Owner/QA/reviewer acceptance. |

Đây là kết quả review kỹ thuật và kiểm chứng local trong phạm vi endpoint; không tuyên bố toàn Story/Jira Done.

## Tái hiện và nguồn

Runner: [test_staff_review_live_integration.py](../../scripts/test_staff_review_live_integration.py).
Collection: [Staff Review live integration](../../tests/postman/staff-review-live-integration.postman_collection.json).
Lệnh chạy, flags fault/revoke, private-config requirements và component log được ghi trong [báo cáo chung](staff-review-integration.md).

Nguồn phạm vi: [Jira LIV-144](https://huutiense25.atlassian.net/browse/LIV-144), đọc lại ngày 04/12/2026, trạng thái In Progress.
Các bản Confluence do Owner công bố, tác giả/phiên bản/thời gian và mức xác thực được ghi tại mục nguồn của báo cáo chung.
Evidence có source/runtime/artifact hashes và Surefire suite metadata; test authority/data của component không được dùng làm live proof.
Master Decision giữ nguyên; tài liệu này không tự phê duyệt contract candidate hoặc thay kết quả CI/QA/Owner review.
