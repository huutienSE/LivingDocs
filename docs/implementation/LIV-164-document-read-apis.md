# LIV-164 — Document read APIs

Cập nhật 02/12/2026. Code đã triển khai và kiểm chứng tại `a509d53c14358ab037b9f7b821793fae86ca850f` trên branch `feature/LIV-164-s04-developer-document-apis-v2`; bắt đầu từ `3477592`, nền tích hợp S04 `841864d`.

## Phạm vi

| API | Hành vi |
| --- | --- |
| 101 | GET `/api/v1/documents/{documentId}`: metadata và `latestVersionId` theo versionNo lớn nhất, null khi chưa có version. Current Published tạm hoãn, chưa expose field. |
| 104 | GET `/api/v1/documents/{documentId}/versions`: summary mới nhất trước, page từ 0, size mặc định 20/tối đa 100; không tải content mỗi item. |
| 106 | GET `/api/v1/document-versions/{versionId}`: exact version, latest content revision của version đó, attribution/provenance đã lưu, context ETag và conditional GET. |

Dùng lại API-038 client/resolver, DocumentReadPolicy, JPA, read-only REPEATABLE_READ transaction, tenant RLS, content model và VersionEtags của nền. HTTP S01 nằm ngoài DB transaction. Quyền DOCUMENT_READ + WORKSPACE_VIEW và đúng repository scope; không Developer-only hoặc ownership ACL riêng.

API-100 và service Submit/API-113 không đổi; V1–V8 không đổi, không có migration mới. Shared entity chỉ thêm mapping read-only creator/initiator/createdAt đã có trong DB. Error DTO đọc riêng giữ nguyên schema Staff/Submit. Các operation/schema cũ trong OpenAPI không đổi; POST-105 dùng chung path với GET-104 được giữ nguyên.

## Kiểm chứng

- Từ module S04: `.\mvnw.cmd -o -B -ntp '-Duser.timezone=UTC' clean verify` → **230 tests, 0 failures/errors/skips; BUILD SUCCESS**. Bao gồm 12 HTTP/PostgreSQL tests nhóm đọc và regression API-100, Submit, Staff, migration/restart của nền.
- Từ root: `.\.venv\Scripts\python.exe scripts/validate_gateway_openapi.py` → **PASS**: 122 APIs, 99 exact routes, 23 groups; đây là static validation.
- Nhóm đọc kiểm create qua API-100/readback, no-version/empty history, latest Draft, paging/invalid query, JWT/role/grant/tenant/Workspace/repository, authority unavailable, legacy ref-only/Markdown/TEXT/empty content, đúng version, ETag/304 sau authorization và YAML/Springdoc data/error/header parity.
- Semantic comparison với `3477592` xác nhận các operation/schema OpenAPI có sẵn ngoài ba GET giữ nguyên; git diff xác nhận API-100 service, DocumentSubmitServiceImpl và V1–V8 giữ nguyên. `git diff --check` pass.
- PostgreSQL/Testcontainers và JWT HTTP là thật; S01/S02 authority là test receiver có kiểm soát, version/content được seed trong DB test riêng. **Chưa chạy live Gateway/S01/S02/S04 E2E hoặc Newman/Postman.** Log local ignored: `backend/document-governance-service/document-read-verify.log`.

## Commit và giới hạn

Code/test chia riêng: `17d4db0` (101), `d84983f` (104), `283d41d` (fix read errors), `ae0627f` (tests101), `7ac8eae` (tests104), `0a44e4a` (106), `7833e92` (giữ contract105), `ba56f37` (tests106/parity), `a509d53` (tách error schema, headers và Swagger assertions).

GET vẫn phụ thuộc S01 API-038: unavailable →503; S02 binding gián tiếp có thể hạ quyền khiến 403/404. Chưa đạt availability đọc khi S01 down; cần follow-up owner S01/S04. Current Published chờ owner API-127; không suy diễn từ state/versionNo. S03/S05 và source snapshot integration không thuộc nhóm đọc.

Chưa push/PR, chưa ghi nhận Hải/lead approve. Dừng tại gate review nhóm đọc; API-105/107/108 cần chốt quyết định riêng trước khi code. Confluence là source of truth; các refinement/scope user chọn không tự thành owner-approved contract.

## Chuẩn hóa DTO API-100 sau review

Từ HEAD `04ccc23`, đổi `DocumentCreatedResponse` từ record sang class immutable theo backend standards, dùng getter trong controller. Giữ schema OpenAPI, field order/giá trị JSON và constructor Jackson đọc receipt cũ; MapStruct giữ nguyên interface. Không đổi service, migration hoặc các record domain/internal của nền.

- Test mới dùng snapshot JSON theo DTO record cũ: decode bằng class và encode lại khớp nguyên chuỗi.
- `.\mvnw.cmd -o -B -ntp '-Duser.timezone=UTC' clean verify`: **232 tests, 0 failures/errors/skips; BUILD SUCCESS**, gồm create/replay/restart, contract parity và regression đọc/Submit/Staff. Lượt đầu Docker chưa chạy; đã khởi động Docker Desktop rồi chạy lại thành công.
- Gateway static validator PASS, `git diff --check` PASS; YAML không đổi. Log local: `backend/document-governance-service/api100-dto-class-verify.log`.
- Chưa live E2E/Newman, push/PR hoặc owner approval. Bước tiếp theo vẫn là chốt dependency/nghiệp vụ API-105; không tự triển khai105 từ việc đóng đợt chỉnh sửa này.
