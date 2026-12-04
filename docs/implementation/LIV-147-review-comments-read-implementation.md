# LIV-147 — Read Review Comments (API-117)

Kiểm chứng local **04/12/2026, Asia/Bangkok (UTC+7)** trên nhánh gộp
`feature/LIV-144-s04-staff-review-queue`, source baseline `324729b`.
Phạm vi tài liệu: **API-117 — Read Review Comments**.
[Evidence riêng](LIV-147-test-evidence.json) · [Báo cáo tích hợp chung](staff-review-integration.md).

## Hành vi nghiệp vụ

`GET /api/v1/document-versions/{versionId}/review-comments`

- SuccessResponse<ReviewCommentList>: versionId/items/page/size/totalElements.
- Comment trả id/versionId/actorIdentityId/sectionRef/message/createdAt từ canonical DB.
- sectionRef nullable/opaque, giữ nguyên dữ liệu lịch sử; không tự remap hoặc chứng nhận anchor còn hợp lệ.
- Sắp xếp createdAt rồi id, scope trước pagination/count, đọc snapshot nhất quán dưới RLS.

## Quyền và phạm vi dữ liệu

DOCUMENT_READ + WORKSPACE_VIEW theo document scope. Developer có quyền đọc được phép; không nhận quyền/actor từ header do client tự khai.

Tenant/workspace/repository được kiểm tại backend; không tin scope/role do client tự khai.
Dữ liệu live tạo qua API với S01/S02 thật; không SQL seed candidate, cấp role hoặc đặt grant VERIFIED.

## Kiểm chứng của API này

| Loại bằng chứng | Kết quả |
| --- | --- |
| HTTP live của API-117 | **30 requests** trong runner, gồm success và lỗi có chủ đích |
| Assertion riêng endpoint | **40 checks PASS**, 0 failed; không phải số test case độc lập |
| Newman | **4 requests / 18 assertions PASS** của API-117 |
| Component liên quan | **14 tests**, 0 failure/error/skip; là subset của regression chung, không phải S01/S02 live |

- Comment tạo qua API ghi feedback đọc lại đúng version/section/message/actor/time.
- Trang size 1 và danh sách rỗng đúng; version khác không bị lẫn comment.
- Sau minor edit vẫn giữ sectionRef lịch sử; sau restart vẫn đọc đúng comment đã lưu.
- Scope/JWT/query/media/method sai bị chặn; GET không mutate và DB timeout/recovery đạt assertion.

S01 outage trả **503 AUTHORIZATION_UNAVAILABLE**; S02 outage làm S01 loại effective repository permission,
request trả **403 REVIEW_FORBIDDEN**. Revoke role và repository grant thật của tài khoản test riêng cũng chặn JWT cũ.
Các kiểm tra DB không mutate, rollback/recovery và runtime readiness có trace chung; không cộng thành số check riêng của từng API.
Dịch vụ/quyền test đã được khôi phục; không thay role/grant tài khoản B/C.

Các assertions liên API và state/readback dùng chung nằm trong [trace gốc](staff-review-integration-evidence.json).
Evidence riêng giữ source index/hash để truy ngược; export/đổi tên tài liệu không chạy lại test.

## Giới hạn còn lại

| Phần | Tác động |
| --- | --- |
| Repository-free | Input/fresh DOCUMENT_* hiện yêu cầu repository; không có live repository-free evidence. Không chặn luồng có repository. |
| Dataset tenant/repository độc lập | Chưa có candidate thứ hai với tenant/repository/binding/grants độc lập. Component có RLS/pool isolation; live có scope/UUID/cross-version/revoke, không gọi đó là full cross-tenant dataset. |
| Gateway error envelope | Gateway 401 thiếu Problem body; direct S04 đúng. Preflight cold JWKS từng timeout 2000ms rồi probe độc lập phục hồi; chưa sửa Gateway trong scope này. |
| Nghiệm thu và hiệu năng | Chưa có FE/load/SLA hoặc remote CI cho phần bổ sung chưa push; local PASS không thay Owner/QA/reviewer acceptance. |

Đây là kết quả review kỹ thuật và kiểm chứng local trong phạm vi endpoint; không tuyên bố toàn Story/Jira Done.

## Tái hiện và nguồn

Runner: [test_staff_review_live_integration.py](../../scripts/test_staff_review_live_integration.py).
Collection: [Staff Review live integration](../../tests/postman/staff-review-live-integration.postman_collection.json).
Lệnh chạy, flags fault/revoke, private-config requirements và component log được ghi trong [báo cáo chung](staff-review-integration.md).

Nguồn phạm vi: [Jira LIV-147](https://huutiense25.atlassian.net/browse/LIV-147), đọc lại ngày 04/12/2026, trạng thái In Progress.
Các bản Confluence do Owner công bố, tác giả/phiên bản/thời gian và mức xác thực được ghi tại mục nguồn của báo cáo chung.
Evidence có source/runtime/artifact hashes và Surefire suite metadata; test authority/data của component không được dùng làm live proof.
Master Decision giữ nguyên; tài liệu này không tự phê duyệt contract candidate hoặc thay kết quả CI/QA/Owner review.
