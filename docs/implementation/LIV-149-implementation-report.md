# LIV-149 — API-119 Staff Minor Edit và Editor History

Cập nhật: **30/11/2026, UTC+7**. Nhánh:
`feature/LIV-149-s04-staff-minor-edits-editor-history`; nền API-118 `ca8cc2d`.

## Phạm vi đã chọn

Người giao việc xác nhận triển khai theo đề xuất trong phiên 30/11: correction có
vị trí và text gốc khớp, giữ cấu trúc/template/source binding, dùng S01 fresh,
lưu content revision/editor/audit atomic. Đây là lựa chọn triển khai trong phiên,
không tự ghi thành Owner-published policy hoặc nghiệm thu Story. OpenAPI/inventory
API-119 giữ **IN_PROGRESS**.

`PATCH /api/v1/document-versions/{versionId}/staff-edits`

| Input | Contract |
| --- | --- |
| If-Match | Strong version ETag hoặc complete API-116 context ETag; kiểm version revision được nhúng. Thiếu 428; stale 412; weak/malformed 400 |
| baseContentRevisionNo | Integer bắt buộc >=1, phải bằng snapshot mới nhất của chính version |
| corrections | 1–20 correction, cùng dựa trên snapshot gốc; 20 là request budget, không phải tiêu chí minor theo LOC |
| startOffset/endOffset | Integer UTF-16, zero-based/end exclusive; không cắt giữa surrogate pair |
| expectedText | Nonblank, <=2000 ký tự, khớp nguyên văn tại range và xuất hiện duy nhất trong snapshot |
| replacementText | Nonblank, <=2000 ký tự, khác expectedText; không control/newline hoặc markup được bảo vệ |
| reason | Nonblank string <=2000 ký tự, không NUL; ghi vào audit |

Không nhận actor/time/tenant/state/source/template hay toàn candidate trong body;
unknown fields và sai JSON type bị 400. Snapshot tối đa 1.048.576 Java chars là
budget parser cục bộ. Giới hạn này không tự chứng minh edit nhỏ về nghĩa nghiệp vụ.

## Boundary correction và anchors

- Dùng CommonMark parser với source spans; chỉ sửa Text của **pure paragraph trực
  tiếp dưới Document**, cho cả MARKDOWN và TEXT. Không re-render tài liệu: thay raw
  string từ cuối lên đầu để giữ byte/ký tự ngoài ranges, line endings và offsets gốc.
- Chặn heading, code/fence, list/blockquote, link/image, HTML, front matter và các
  paragraph có markup/extended syntax không nằm trong slice hỗ trợ. Chặn overlap,
  ambiguous/mismatched target, no-op và thay toàn body kể cả chia thành nhiều edits.
- So sánh AST skeleton trước/sau, gồm nội dung các node không phải Text. Nếu edit
  tạo cấu trúc mới thì từ chối. Paragraph có inline formatting bị chặn bảo thủ,
  kể cả correction chỉ định text nằm cạnh phần formatting đó.
- Giữ nguyên comments/sectionRef đã lưu; không dùng sectionRef opaque làm locator,
  không tự remap hay chứng nhận anchor hiện tại. Request dùng snapshot revision và
  offsets thật để xác định đoạn sửa. Tự remap không phải phần bắt buộc của slice này.
- Đây là enforcement cho correction trong prose, **không phải classifier chứng
  minh thay đổi không đổi nghĩa nghiệp vụ**. Sửa nghiệp vụ/cấu trúc/code ngoài slice
  phải Return cho Developer hoặc có quyết định mở rộng contract riêng.

## Authorization, source và transaction

1. Gateway và S04 verify User JWT độc lập. Shared API-038 client đối chiếu subject,
   identity/tenant/grants; không tin client role/tenant/actor header.
2. STAFF + DOCUMENT_STAFF_REVIEW phải trong cùng workspace grant; exact tenant,
   workspace và repository. Wrong scope trả 404, thiếu quyền 403. Chỉ state
   IN_REVIEW / STAFF_REVIEW; không thêm rule cấm creator làm Staff Review.
3. Read transaction dưới RLS xác định version/snapshot/source/template, kiểm ETag
   và policy, rồi đóng trước HTTP. Dùng client fresh chung, action hiện có
   DOCUMENT_STAFF_REVIEW, Service JWT từ S01; không tự phát token hoặc tạo action
   mới. DENY 403; provider/workload unavailable hoặc malformed 503, không fallback.
4. Write transaction đặt tenant/statement timeout trên connection Hibernate; khóa
   version UPDATE và document/collection SHARE. Kiểm lại state/revision, ALLOW scope,
   captured source/template binding và snapshot ID/text/format/ref sau khi lấy khóa.
5. Append snapshot với UUID/editor Identity từ trusted context và time do server tạo;
   Hibernate PESSIMISTIC_FORCE_INCREMENT tăng @Version dù state/stage không đổi.
   Append audit cùng transaction. Bất kỳ lỗi nào rollback snapshot/revision/audit.

Source binding repository-bound phải có SHA 40/64 hex, target kind/ref, config revision,
captured time; PR cần comparison SHA. Không cho request thay binding. Bản trước và
sau fresh phải bằng nhau. **Không gọi S02/GitHub hoặc chứng nhận source SHA hiện hành**:
slice chỉ bảo toàn binding snapshot và prose structure. Current-source validation
ở PASS/Publish vẫn giữ các guard riêng, không bị bỏ qua bằng API-119.

S01 PR2 hiện không evaluate DOCUMENT_* thiếu repository: repository-free edit trả
503/fail closed; không tự suy repository hoặc bypass fresh. ALLOW không tạo atomic
transaction xuyên S01/S04, không hứa instant revocation sau khi ALLOW đã trả về.

## Persistence, response và No Self Final Approval

Không migration mới: content_revisions đã có content_text/content_format/editor_identity_id,
immutable lịch sử và RLS. Flyway/RLS vẫn **7 migrations / 13 bảng**. Dùng JPA cho
INSERT/flush, strict MapStruct, service interface/implementation, typed DTO class;
không ghi persistence tự chế, không join schema service khác.

Content revision mới có `content_ref=urn:livingdocs:s04:content-revision:<UUID>`.
Đây là reference snapshot canonical DB, không trỏ nhầm artifact cũ và không quảng bá
endpoint tải artifact chưa có. Content format và business version_no giữ nguyên.
Version revision concurrency tăng; content revision_no tăng độc lập.

Audit action STAFF_MINOR_EDITED ghi actor, reason, base/new content revision IDs và
numbers, correction count, previous/new version revision/stage, S01 authorization
decision và correlation. Không ghi JWT/workload secret hoặc full content vào metadata.
API-116 trả nội dung mới; API-121 đọc audit và các content/editor records hiện có.

200 trả SuccessResponse<DocumentVersionView>, code STAFF_MINOR_EDITED, ETag mới,
no-store/correlation. Không thêm Idempotency-Key contract: retry ETag cũ trả 412,
không replay receipt hoặc tạo thêm content revision.

`FinalApprovalEditorGuard.requireNotEditor(tenant,version,identity)` kiểm tất cả
content revisions của version trong transaction/RLS của consumer và trả typed
SELF_APPROVAL_FORBIDDEN nếu Identity từng edit. Không dựa role đang hiển thị;
Return/resubmit không xóa history. Guard này **chỉ là phần editor**, không thay
creator checks, Manager permission, state/source guards hoặc full eligibility.

**API-124/Manager consumer chưa được triển khai trên nhánh.** Component tests chứng
minh guard chặn editor, kể cả context multi-role và sau restart; runner chứng minh
editor evidence vẫn còn sau Return/resubmit thật. Chưa tuyên bố HTTP E2E Final
Approve bị chặn; consumer API-124 phải wire guard và có regression khi triển khai.

## Đối chiếu Master Decision và Jira

| Yêu cầu | Triển khai / giới hạn |
| --- | --- |
| FR-REV-008 / T-DOC-04A | Correction giữ IN_REVIEW / STAFF_REVIEW, tăng content/version revision, lưu actor/audit |
| Boundary minor edit | User chọn correction-only; guard kỹ thuật prose/range/structure; không tự đặt LOC làm policy hoặc chứng nhận ngữ nghĩa |
| JWT/effective permission/fresh/RLS | API-038 + API-039, exact resource scope; không cache ALLOW hoặc bỏ fresh khi provider thiếu |
| If-Match và atomic writes | 428/412; recheck sau ALLOW/lock; snapshot/version/audit cùng transaction |
| Editor history / BR-014 | Lưu identity append-only, guard đọc cả history; Manager API integration pending như trên |
| Source binding | Kiểm persisted shape và bảo toàn binding; không có evidence S02 current-source validation trong task này |
| OpenAPI/DTO/Swagger/test | Typed schemas và runtime parity; inventory IN_PROGRESS; Docker Swagger giữ nguyên |

Master Decision chỉ dùng đối chiếu và **giữ nguyên file**. Không sửa Jira/Confluence,
không chuyển task Done hoặc deploy. Commit/push chỉ trên nhánh LIV-149; review/CI
và việc merge vào develop là các bước riêng, chưa được chứng minh bởi test local.

Lượt rà trước push ngày 30/11 đã đọc lại description/AC của LIV-149 và lịch sử
phiên bản của bốn nguồn Confluence bên dưới. Bản mới nhất do Owner publish vẫn là
LD-API-001 v2, REQ-07 v3, REQ-05 v5 và REQ-03 v6; không lấy bản sửa về sau của
tác giả khác làm baseline. Không phát hiện yêu cầu mới làm đổi phạm vi correction
đã chọn. Manager HTTP integration và S02 current-source validation vẫn pending;
không kết luận toàn bộ AC của LIV-149 hoặc Golden Flow đã hoàn tất.

## Kiểm chứng

| Kiểm chứng | Kết quả / evidence |
| --- | --- |
| Focused correction tests | 19 tests PASS, 0 failure/error/skip, 30/11/2026 14:47:44 UTC+7; target/liv149-focused-fixed.log; sau đó bổ sung case collective whole-body/new block vào full suite |
| Full S04 verify / JAR | **203 tests PASS**, 0 failure/error/skip; BUILD SUCCESS trong lượt chạy lại trước push, kết thúc 30/11/2026 20:54:25 UTC+7; target/liv149-prepush-verify.log. Lượt trước giữ ở target/liv149-final-verify.log |
| Riêng API-119 trong full | 20 tests: policy 7, API/DB/contract/authorization/concurrency/editor guard 12, actual application/pool restart 1 |
| Static OpenAPI/Gateway | 6 specs PASS; 114 catalog APIs / 91 exact public method-path / 19 route groups PASS; only API-119 chuyển IN_PROGRESS |
| Gateway/S01/S04/PostgreSQL/Redis + Newman | **21 runner checks, 35 requests / 142 assertions PASS**, 0 failed/skipped assertions; chạy lại trước push ngày 30/11/2026 20:55:04–20:56:40 UTC+7; target/api119-prepush-integration.json và target/liv149-prepush-integration.log. Lượt trước giữ ở target/api119-s01-integration.json và target/liv149-final-integration.log |
| Remote CI / reviewer approval | Chưa xác minh; local verify/Newman không thay thế required CI hoặc approval trước merge |

Full suite có positive correction/readback, UTF-16/surrogate và line endings;
chặn surrogate không hợp lệ trong replacement để tránh sai nội dung khi encode UTF-8;
protected Markdown nodes/front matter, ambiguous/overlap/no-op/full body;
malformed/type/actor spoof; missing/stale/context ETag; role/scope/state;
fresh DENY/unavailable/malformed; concurrent source/template/content/state/revision
thay đổi sau ALLOW; audit failure rollback forced increment; simultaneous writes
one-winner; editor guard multi-role/Return/resubmit và restart; runtime schema parity.

Component tests dùng PostgreSQL/RLS thật, JWT ký test key và S01 fixture. Không
dùng chúng thay evidence S01 thật. Runner dùng S01 register/login/JWT/API-038/API-039
và Gateway/S04 thật với DB/Redis riêng. SQL chỉ setup authority/Draft/content/source
và fault injection; edits đi qua API-119, comment qua API-118, Return/resubmit qua
API-120/API-113. Không thay evidence onboarding, AI, artifact pipeline, S02 hoặc FE.

| Giai đoạn Newman | Requests / assertions | Kết quả |
| --- | --- | --- |
| Context ETag, correction, readback và negative payload/scope | 25 / 101 | PASS |
| Audit fault, rollback snapshot và version increment | 1 / 4 | PASS |
| Retry sau khi phục hồi audit | 1 / 5 | PASS |
| Actual S04 restart và đọc context/history | 2 / 8 | PASS |
| Return và resubmit cùng version bằng API thật | 3 / 12 | PASS |
| Thu hồi repository | 1 / 4 | PASS |
| Thu hồi Staff, còn Manager/Developer | 1 / 4 | PASS |
| S01 dừng | 1 / 4 | PASS |

Cả 35 Newman requests đi qua Gateway. Runner còn kiểm JWT thiếu ở Gateway, JWT bị
sửa tại S04, workload secret không hợp lệ khiến fresh fail closed, immutable initial
snapshot, counts/rollback và editor records của cùng Identity qua Return/resubmit.
Thêm Manager role không xóa các editor records; đây là evidence dữ liệu và guard
component, không phải chứng minh đã gọi Manager Final Approve qua HTTP.

Lượt live đầu bị chặn 422 trước fresh vì SQL fixture có LF bị Windows text-mode stdin
chuyển thành CRLF, làm offset lệch. Fixture đã chuyển sang UTF-8 hex và có check byte
gốc trước khi gửi correction; không đổi runtime guard để làm test PASS. Evidence lỗi
giữ ở target/api119-s01-integration.attempt1.json và log .attempt1. Lượt trước bản sửa
Unicode cuối giữ ở .before-final; số liệu trên thuộc lượt chạy lại trước push với
JAR đã verify, không trộn các lượt.

Container test đã được cleanup và kiểm lại. JSON ghi 7 artifact hashes đã đối chiếu
khớp file local của lượt chạy (3 JAR, 3 runner/helper scripts, collection).

| Artifact đã chạy | SHA-256 |
| --- | --- |
| S04 JAR | 1370f4b7c84f80456183957498e330a4ad0084fd00a76b3dde78aa1afad3baa0 |
| Collection LIV-149 | 4174563956b7fbe715b37fb58ff1946752b10b776e603c6296bbd23721fca753 |
| Runner API-119 | ef940b70d4d905606f30d8856f426ecde4e2199abae3f4617dc4d6ad7df35197 |

Lệnh từ backend/document-governance-service:

```powershell
mvn -B -ntp verify
```

Lệnh từ repository root sau khi build JAR S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api119_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

[Collection](../../tests/postman/liv149-staff-minor-edits.postman_collection.json),
[runner](../../scripts/test_api119_s01_integration.py),
[API/DB tests](../../backend/document-governance-service/src/test/java/com/livingdocs/document/StaffMinorEditApiIntegrationTest.java),
[restart test](../../backend/document-governance-service/src/test/java/com/livingdocs/document/StaffMinorEditRestartIntegrationTest.java).
Timeout `S04_STAFF_EDITS_QUERY_TIMEOUT_MS` default 2000 ms mỗi statement, validate >0;
đã forward Compose và .env.example. Logs/JAR/JSON/Surefire trong target bị ignore;
không commit secret, .env hoặc raw Newman environment.

## Nguồn và độ tin cậy

Chỉ dùng bản Confluence do **TIỀN HUỲNH PHẠM HỮU** publish. Đã kiểm version author
ngày 30/11/2026; bản mới hơn do người khác publish không được dùng làm baseline.
Candidate/source approval không thay runtime evidence hoặc nghiệm thu implementation.

| Nguồn | Tác giả / phiên bản / thời gian / nơi đăng | Áp dụng và giới hạn |
| --- | --- | --- |
| [LIV-149](https://huutiense25.atlassian.net/browse/LIV-149) | Jira LivingDocsPro; reporter HAI NGUYEN XUAN; updated 23/11/2026 14:50:01 UTC+7, đọc 30/11; In Progress | Scope/AC minor edit, ETag, history, No Self Final Approval; reporter không xác định tác giả mọi sửa description. Boundary triển khai được người giao việc chốt trong phiên |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | v2/catalog v0.4; TIỀN HUỲNH PHẠM HỮU, 24/10/2026 14:57:37 UTC; Confluence LPKB | API-119, STAFF/STAFF_REVIEW/ETAG; request/schema nguồn còn candidate |
| [REQ-07](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | v3; cùng Owner; 19/10/2026 19:10:36 UTC | FR-REV-008, WF-003: giữ stage và ghi editor |
| [REQ-05](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702785&pageVersion=5) | v5; cùng Owner; 19/10/2026 18:36:04 UTC | T-DOC-04A, G-DOC-10; source binding và editor history |
| [REQ-03](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=2392387&pageVersion=6) | v6; cùng Owner; 19/10/2026 18:07:15 UTC | BR-014/BR-047: creator/editor Identity không tự Final Approve, không dựa selected role |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md), Flow 1 local | Repository/local nền ca8cc2d; rà 30/11 | JPA/service/mapper/DTO, envelope/problem, trust/RLS/guards và real Newman; Master không sửa |
| [CommonMark Java](https://github.com/commonmark/commonmark-java#source-positions) | CommonMark Java maintainers; artifact org.commonmark:commonmark 0.30.1; GitHub/Maven; docs kiểm 30/11 | Parser/source spans lấy original string indexes, không dùng regex thay toàn bộ Markdown parser; không phải nguồn policy minor edit |
| Người giao việc trong phiên | Xác nhận “ok triển khai theo đề xuất của m”, 30/11 | Căn cứ chọn correction-only, bảo toàn binding, fresh và atomic history; không tự ghi thành Owner-published policy |
