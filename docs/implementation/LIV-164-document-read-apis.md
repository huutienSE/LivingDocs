# LIV-164 — Luồng Developer soạn tài liệu và gửi Staff Review

Cập nhật 04/12/2026 cho [LIV-164](https://huutiense25.atlassian.net/browse/LIV-164) và [Draft PR #48](https://github.com/huutienSE/LivingDocs/pull/48).

## Nghiệp vụ MVP

Developer có quyền trong workspace và repository tạo một **Document** trong collection đang hoạt động. Document giữ metadata và có thể có nhiều **Document Version**. Mỗi lần tạo Draft, S04 ghim commit SHA mà S02 trả về vào version, lưu bản nội dung đầu tiên và gắn evidence tham chiếu nguồn. Mỗi lần chỉnh sửa thực sự tạo một **content revision** trên cùng Draft, ghi người sửa và giữ binding cùng evidence của version đó. Khi Submit, API-113 của LIV-143 kiểm dữ liệu đã lưu và chuyển version sang `IN_REVIEW / STAFF_REVIEW`.

| API | Nghiệp vụ |
| --- | --- |
| **100** | Tạo Document với title, collection và repository connection. |
| **101** | Đọc metadata và version mới nhất của Document. |
| **104** | Đọc lịch sử version theo trang, mới nhất trước. |
| **105** | Tạo Manual Draft từ branch hoặc PR. S04 gọi S02 API-069, ghim SHA và lưu version, nội dung, evidence, audit cùng biên nhận trong một giao dịch. |
| **106** | Đọc một version cụ thể, nội dung mới nhất của version đó, source binding và ETag. |
| **107** | Thay nội dung Draft bằng `If-Match`. Sửa thật tăng revision và ghi người sửa. Lưu nội dung giống hệt giữ revision hiện tại. |
| **108** | Đọc source binding đã lưu và danh sách evidence của đúng version theo trang. |

S01 cấp access context qua API-038 và kiểm quyền ghi hiện hành qua API-039. S04 xin riêng Service JWT `source:resolve` để gọi S02 API-069 khi tạo Draft. Evidence MVP ở mức commit cho `CODE_RELATED` và ngữ cảnh repository/commit cho `INDEPENDENT`. Chi tiết file, symbol, artifact và mở snippet/diff sẽ có đợt tích hợp riêng khi nguồn dữ liệu sẵn sàng. Staff PASS qua API-120 và kiểm nguồn API-070 thuộc luồng sau Submit. [OpenAPI S04](../../contracts/openapi/s04-document.yaml) · [Bàn giao Submit LIV-143](LIV-143-submit-implementation.md)

V8 bổ sung audit cấp Document và biên nhận tạo Document. V9 thêm biên nhận tạo Draft. Kết quả local trên `140f7e5` đạt 255 test, và job S04 của PR #48 đã PASS trên `0c76041`. Collection nghiệm thu gồm 16 request, kết thúc ở Staff Review và có các ca SHA khác HEAD, ETag cũ, Developer ngoài scope. Lượt chạy Resolve Binding đã được báo cáo riêng. Kết quả live của toàn collection vẫn cần lưu. [Job CI S04](https://github.com/huutienSE/LivingDocs/actions/runs/47162372069/job/144453100240) · [Hướng dẫn E2E Postman](S04/LIV-164-E2E-API-100-105-113-Postman-Guide.md)

## Phạm vi đợt triển khai nhóm đọc

Mốc 02/12/2026 tại `a509d53`, bắt đầu từ `3477592` trên nền tích hợp S04 `841864d`. Các kết quả dưới đây mô tả đợt triển khai API-101/104/106 và chuẩn hóa DTO API-100.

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

Tại mốc kiểm thử nhóm đọc, review và nghiệm thu liên service còn mở. Trạng thái của toàn bộ MVP được cập nhật ở phần đầu tài liệu.

## Chuẩn hóa DTO API-100 sau review

Từ HEAD `04ccc23`, đổi `DocumentCreatedResponse` từ record sang class immutable theo backend standards, dùng getter trong controller. Giữ schema OpenAPI, field order/giá trị JSON và constructor Jackson đọc receipt cũ; MapStruct giữ nguyên interface. Không đổi service, migration hoặc các record domain/internal của nền.

- Test mới dùng snapshot JSON theo DTO record cũ: decode bằng class và encode lại khớp nguyên chuỗi.
- `.\mvnw.cmd -o -B -ntp '-Duser.timezone=UTC' clean verify`: **232 tests, 0 failures/errors/skips; BUILD SUCCESS**, gồm create/replay/restart, contract parity và regression đọc/Submit/Staff. Lượt đầu Docker chưa chạy; đã khởi động Docker Desktop rồi chạy lại thành công.
- Gateway static validator PASS, `git diff --check` PASS; YAML không đổi. Log local: `backend/document-governance-service/api100-dto-class-verify.log`.
- Bằng chứng của đợt chuẩn hóa DTO gồm các kiểm thử component và kiểm tra tĩnh nêu trên.
