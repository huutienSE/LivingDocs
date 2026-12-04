# S04 — Staff Review, Submit Draft, Review Queue, Context, History và Comments

## API-119 — Staff prose corrections

`PATCH /api/v1/document-versions/{versionId}/staff-edits` yêu cầu JWT, strong
`If-Match` và DTO `StaffMinorEditRequest`:

```json
{
  "baseContentRevisionNo": 1,
  "reason": "Correct prose typo",
  "corrections": [
    {"startOffset": 15, "endOffset": 20, "expectedText": "signn", "replacementText": "sign"}
  ]
}
```

Ví dụ trên áp dụng cho snapshot `# Guide\n\nUsers signn in with email.\n`.
Offsets là UTF-16, bắt đầu 0, end exclusive và cùng trỏ vào snapshot gốc.
Chỉ nhận pure root prose paragraphs theo CommonMark cho MARKDOWN/TEXT; exact text
phải khớp duy nhất, không overlap/no-op hoặc thay toàn body. Không sửa heading,
code/list/link/HTML/front matter hay đưa markup vào replacement. Đây là boundary
kỹ thuật, không phải bộ phân loại ngữ nghĩa tự chứng nhận một edit là “minor”.

STAFF + DOCUMENT_STAFF_REVIEW trong cùng workspace grant và đúng tenant/repository;
API-038 trước DB transaction, S01 fresh API-039 dùng action DOCUMENT_STAFF_REVIEW
trước write transaction; S01 lỗi thì fail closed. Repository-free chưa được PR2
fresh hỗ trợ. Sau ALLOW, khóa version/scope rồi kiểm lại state, ETag, content và
template/source binding. Snapshot thiếu text/format hoặc source binding thiếu bị chặn.

Thành công: 200 `SuccessResponse<DocumentVersionView>` / `STAFF_MINOR_EDITED`,
ETag mới, no-store; state/stage giữ Staff Review, version revision tăng. Content
snapshot/editor identity/audit append cùng transaction. ContentRef mới là URN của
snapshot DB S04, không phải URL tải artifact. GET API-116 đọc snapshot mới;
API-121 đọc audit/editor history; API-117 giữ comment/reference lịch sử nguyên vẹn.
Không tự remap anchor, không gọi S02 hoặc chứng nhận GitHub SHA hiện hành.

`FinalApprovalEditorGuard.requireNotEditor` là phần editor của No Self Final
Approval, dùng trong transaction/RLS của consumer. API-124 chưa có trên nhánh;
không coi guard này là toàn bộ eligibility/creator checks hoặc E2E Manager approval.

Config `S04_STAFF_EDITS_QUERY_TIMEOUT_MS` mặc định 2000 ms mỗi câu lệnh DB.
Lệnh từ repository root sau khi build JAR S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api119_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Xem [Staff Minor Edit and Editor History](../../docs/implementation/LIV-149-staff-minor-edits-implementation.md) và
[collection](../../tests/postman/liv149-staff-minor-edits.postman_collection.json).

## API-118 — Add Review Feedback

`POST /api/v1/document-versions/{versionId}/review-comments` nhận `message` bắt buộc
(nonblank, tối đa 10.000 ký tự) và `sectionRef` tùy chọn/null (nonblank nếu có,
tối đa 255 ký tự). Cả hai phải là JSON string và không chứa NUL; nội dung giữ nguyên.
Actor/time do server xác định; không nhận actor, type hoặc decision từ client.

JWT được Gateway và S04 verify độc lập; API-038 cung cấp STAFF + DOCUMENT_STAFF_REVIEW
trong cùng workspace grant, đúng tenant/workspace/repository. S01 lỗi thì fail closed.
Chỉ `IN_REVIEW / STAFF_REVIEW` được ghi; ngoài trạng thái này trả 409. Comment và
audit commit cùng transaction/RLS; lỗi audit rollback comment đã flush. POST trả
201 `SuccessResponse<ReviewCommentView>`, `REVIEW_COMMENT_CREATED`, `no-store`.

Feedback không đổi state/stage/revision, không gọi API-039/S02; Return for Revision
vẫn qua API-120. sectionRef là opaque historical reference, không xác nhận section
tồn tại hoặc tự remap. Mỗi POST thành công tạo comment mới; chưa có idempotency.

Kiểm chứng tạo qua Gateway → API-117 đọc → restart S04 → đọc lại:

```powershell
python -X utf8 scripts/test_api118_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Chạy từ repository root sau khi build JAR S01/S04/Gateway. Xem
[Create Review Comment](../../docs/implementation/LIV-148-review-comments-create-implementation.md) và
[collection](../../tests/postman/liv148-review-comments-create.postman_collection.json).

## API-117 — Read Review Comments

`GET /api/v1/document-versions/{versionId}/review-comments?page=0&size=20` trả
`SuccessResponse<ReviewCommentList>` / `REVIEW_COMMENTS_LOADED`, gồm versionId,
items, page, size, totalElements. Item có id, versionId, actorIdentityId,
sectionRef nullable, message và createdAt. Đọc bảng review_comments hiện có;
không thêm migration, Flyway/RLS vẫn 7/13.

SectionRef được giữ nguyên như một tham chiếu lịch sử, có thể đã cũ. GET không tự
remap, xác nhận anchor còn hợp lệ, bỏ comment khi content đổi hoặc gán loại
comment/request-change chưa lưu trong DB. API-118 đã có writer feedback-only;
FE resolve/remap anchor vẫn cần contract riêng.

Gateway/S04 xác thực JWT độc lập; shared API-038 + DocumentReadPolicy yêu cầu
DOCUMENT_READ và WORKSPACE_VIEW trong cùng grant, đúng workspace/repository.
Không bắt buộc Staff role, không thêm ACL document hoặc gọi fresh API-039/S02 cho GET.
Read-only repeatable-read transaction giữ tenant/timeout transaction-local.
Sort ASC (createdAt,id), default/max size 20/100; paging ổn định trên dữ liệu không đổi.
Unknown/duplicate/blank/invalid query bị 400; inaccessible version 404, thiếu quyền
403, authority unavailable 503; errors RFC 9457. Response no-store/correlation.

Config: `S04_REVIEW_COMMENTS_DEFAULT_PAGE_SIZE`, `S04_REVIEW_COMMENTS_MAX_PAGE_SIZE`,
`S04_REVIEW_COMMENTS_QUERY_TIMEOUT_MS` (mặc định 20, 100, 2000 ms); Compose đã forward.
Regression từ thư mục service: `mvn -B -ntp verify`; test harness pin cả namespace
authorization dùng chung vào S01 fixture, không lấy authority từ cấu hình local.
Integration từ repository root, sau khi build JARs:

```powershell
python -X utf8 scripts/test_api117_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Runner dùng Gateway/S01/S04/PostgreSQL/Redis và restart process thật; comments/content/
grants là SQL fixtures có ghi nhãn, không phải API-118 create/readback hoặc FE/AI proof.
Xem [Read Review Comments](../../docs/implementation/LIV-147-review-comments-read-implementation.md).

## API-121 — Review History

`GET /api/v1/document-versions/{versionId}/review-history?page=0&size=20` trả
`SuccessResponse<ReviewHistoryView>` với code `REVIEW_HISTORY_LOADED`, current
state/stage/revision và lịch sử đã lưu. `Cache-Control: no-store`; không ghi state,
audit hoặc gọi fresh API-039. Gateway/S04 xác thực JWT độc lập; S01 API-038 cung cấp
`DOCUMENT_READ + WORKSPACE_VIEW` trong cùng workspace grant, cộng repository grant
khi version có repository. Theo DOCUMENT_SCOPE, không bắt buộc role Staff và không
tự thêm ACL document. Dùng chung transport `StaffReadAccessResolver`; policy đọc
history là `DocumentReadPolicy`, không thay Staff-only policy của queue/context.

V7 tạo read-only view `document.review_history` với `security_invoker=true`, giữ RLS
của base tables. Audit được nối decision/submission đúng tenant/version; decision
đã có audit chỉ xuất hiện một lần. Legacy decision chưa có audit vẫn hiện với dữ liệu
đã lưu, trường chưa biết giữ NULL. Content revisions là bản ghi nguồn riêng, không
đoán liên kết với edit audit hoặc suy diễn người sửa là AI/human khi dữ liệu không nói rõ.
Không trả raw audit metadata/authorization, không gọi S01 để làm giàu tên actor.

Timeline tăng dần `(occurredAt, id)`; id có prefix nguồn (`AUDIT:`, `REVIEW_DECISION:`,
`CONTENT_REVISION:`) để phân biệt UUID trùng giữa các bảng. Offset paging ổn định khi
tập dữ liệu không đổi, không cam kết cursor stability khi có writer đồng thời.
Default/max page size và timeout: `S04_REVIEW_HISTORY_DEFAULT_PAGE_SIZE=20`,
`S04_REVIEW_HISTORY_MAX_PAGE_SIZE=100`, `S04_REVIEW_HISTORY_QUERY_TIMEOUT_MS=2000`.
Tham số query lạ, trùng, rỗng hoặc vượt giới hạn bị 400; inaccessible version trả 404,
thiếu quyền đọc 403, authority unavailable 503. Count/page/status cùng read-only
repeatable-read transaction với tenant và statement timeout transaction-local.

Chạy từ repository root sau khi build JARs S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api121_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Runner dùng DB/service tạm, có restart S04 thật; grant/content SQL fixtures được
ghi nhãn. Không coi protected PASS fail-closed khi thiếu S02 là PASS thành công,
hoặc coi API history đã nghiệm thu FE/AI/authoring. Chi tiết xem
[Review History](../../docs/implementation/LIV-146-review-history-implementation.md).

## API-116 — Staff Review Context

`GET /api/v1/document-versions/{versionId}/review-context` trả
`SuccessResponse<ReviewContextView>` với code `REVIEW_CONTEXT_LOADED`, strong ETag
`"{versionId}:revision-{revision}:context-{sha256}"`, `Cache-Control: no-store` và correlation header.
SHA-256 bao phủ toàn JSON success response; metadata/template/baseline/evidence đổi
cũng đổi validator khi body đổi. API-113/120 nhận nguyên tag context mới và tag
revision-only cũ; mutation vẫn kiểm version revision, không xác minh context digest.
Standalone `If-None-Match: *` trả 304 sau khi kiểm quyền và resource scope thành công.
ETag dùng trực tiếp làm `If-Match` cho API-120. GET không ghi state/audit hoặc gọi
fresh API-039; conditional GET vẫn kiểm quyền trước khi trả 304.

Policy đọc Staff dùng chung với queue: JWT hợp lệ, S01 API-038 thật,
`STAFF + DOCUMENT_READ + WORKSPACE_VIEW` trong cùng workspace grant và repository
grant khi version gắn repository. Thiếu quyền đọc trả 403; version không tồn tại,
sai tenant/workspace/repository hoặc template ngoài scope đều trả 404 để không lộ dữ liệu.

Context gồm version/source binding lưu trong S04, content revision mới nhất,
selected template (identity/version/structure ref/formatting rules), baseline và
evidence `ref` là S04 `document_evidence_id` UUID đúng tenant/version. Baseline là
version có `versionNo` lớn nhất trước candidate, cùng document, state APPROVED hoặc
PUBLISHED; không có thì NULL. Không tự tính diff, xác nhận template PASS, gọi GitHub,
đọc artifact URL hoặc phụ thuộc ticket enrichment trong endpoint GET này.

Migration V6 bổ sung `content_text` và `content_format` vào `content_revisions`
theo quyết định người dùng. Snapshot thật tách khỏi `content_ref`; legacy thiếu
snapshot trả `content=null`, không lấy ref làm nội dung. Writer tạo/sửa content
cần append revision và tăng revision Document Version cùng transaction; API-116
không thêm endpoint ghi hoặc tự backfill dữ liệu cũ.

Shared read resolver là `StaffReadAccessResolver`, policy là `StaffReadPolicy`.
Config chung `S01_READ_ACCESS_CONTEXT_URI` / `S04_READ_ALLOW_INSECURE_HTTP` ưu tiên
cao hơn config queue/review cũ; fallback vẫn được giữ. Query timeout riêng:
`S04_REVIEW_CONTEXT_QUERY_TIMEOUT_MS` (default 2000ms), đã forward trong Compose.
Transaction read-only repeatable-read giữ content/baseline/evidence/version revision
cùng snapshot và RLS tenant context transaction-local.

Chạy từ repository root sau khi build JARs S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api116_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Runner tái sử dụng bootstrap cô lập của queue, dùng collection riêng
`tests/postman/liv145-review-context.postman_collection.json`. Chi tiết kiểm chứng,
contract còn chờ owner/FE và giới hạn service khác được ghi trong
[Staff Review Context](../../docs/implementation/LIV-145-staff-review-context-implementation.md).

## API-115 — Staff Review Queue

`GET /api/v1/review-queue` đọc candidate `IN_REVIEW / STAFF_REVIEW` từ PostgreSQL.
JWT được xác thực theo S01; API-038 trả context thật. Policy hiện tại cần `STAFF`,
`DOCUMENT_READ`, `WORKSPACE_VIEW` trong cùng workspace grant và repository grant
khi candidate gắn repository. Không cần `DOCUMENT_STAFF_REVIEW` để đọc; không gọi
fresh API-039 cho GET. Quyền đọc của các vai trò khác đang chờ Owner quyết định.

Filters kết hợp AND: `workspaceId`, `repositoryConnectionId`, `templateId`,
`driftSeverity=LOW|MEDIUM|HIGH|CRITICAL`, `submittedFrom`, `submittedTo` (ISO-8601,
hai biên inclusive). `sort=REPOSITORY|TEMPLATE|DRIFT_SEVERITY|SUBMISSION_DATE`,
`direction=ASC|DESC`; mặc định submission date giảm dần. Repository/template sort
theo UUID; severity theo mức độ. NULL luôn cuối, tie-break `versionId ASC`.
`page` bắt đầu từ 0; `size` mặc định 20, tối đa 100 và statement timeout 2000ms là
**server budgets có thể cấu hình**, không phải hard cap đóng trong contract.
Xem các biến `S04_REVIEW_QUEUE_*` trong `.env.example`.

Success là `SuccessResponse<ReviewQueueView>` với code `REVIEW_QUEUE_LOADED`,
`data={items,page,size,totalElements}`, `Cache-Control: no-store`. Lỗi RFC 9457:
400 query không hợp lệ, 401 JWT, 403 quyền/scope, 500 DB, 503 S01 unavailable.
Scope áp trong SQL trước paging/count, transaction read-only repeatable-read,
tenant context và query timeout transaction-local. View dùng `security_invoker`.

Migration V5 thêm view chỉ đọc và severity nullable, không sửa V1–V4. Metadata cũ
không được suy đoán: severity thiếu trả NULL; submission lấy receipt mới nhất,
không dùng ngày tạo version thay ngày Submit. Luồng nhận severity từ S03 chưa
được tích hợp trong API đọc này. Chi tiết và evidence:
[Staff Review Queue](../../docs/implementation/LIV-144-staff-review-queue-implementation.md).

Chạy test S04 từ thư mục service: `mvn -B -ntp verify`.
Chạy integration/Newman từ repository root, sau khi build S01/S04/Gateway JARs:

```powershell
python -X utf8 scripts/test_api115_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Runner tạo PostgreSQL/Redis và các process Java cô lập rồi dọn chúng; không đọc
`.env` hoặc dùng DB đang phát triển. Raw credentials/Newman chỉ ở temp; JSON
evidence đã lọc được lưu tại `target/api115-s01-integration.json` của S04.

## Staff Decision và Submit

Spring Boot 4.1.1 / Java 21 / PostgreSQL 17. Phạm vi: Staff PASS/RETURN,
DocumentVersion, ReviewDecision, DocumentAudit và Flyway persistence.

API-120 có adapter production `S02SourceReviewValidator` cho API-070. Bật bằng
`S04_SOURCE_VALIDATION_ENABLED=true`, cấu hình `S01_SOURCE_SERVICE_TOKEN_URI`,
`S02_SOURCE_VALIDATION_URI` (đúng internal paths, HTTPS),
`S04_SOURCE_WORKLOAD_SECRET_PATH` ngoài Git và JVM truststore phù hợp. Adapter lấy
target/ref/SHA/config từ version đã lưu, xin Service JWT `source:validate`, kiểm
receipt còn hạn và fail closed khi thiếu binding/config/dependency. Không giữ
transaction/row lock trong HTTP; khóa và kiểm lại snapshot trước khi ghi state/audit.
Xem [report LIV-118](../../docs/implementation/LIV-118-staff-decision-implementation.md)
để biết error mapping, timeout và điều kiện nghiệm thu live.

LIV-143 bổ sung `POST /api/v1/document-versions/{versionId}/submit` (API-113):
Developer có `DOCUMENT_AUTHOR` + `WORKSPACE_VIEW` và repository grant khi áp dụng,
submit/resubmit `DRAFT → IN_REVIEW / STAFF_REVIEW`. Body nhận `note` nullable tối đa
2000 ký tự; yêu cầu strong `If-Match` và `Idempotency-Key`. Evidence và source binding
lấy từ canonical S04 DB, không nhận actor/scope/target state từ client.
Submit đọc evidence bằng JPA/JPQL có tenant/version scope và provenance qua field
read-only của Entity; không còn native SQL trong `DocumentSubmitRepository`.
State, submit receipt và audit commit cùng transaction; exact replay kiểm quyền lại
qua API-038 và fresh API-039 rồi trả response/ETag gốc. Chi tiết, kiểm chứng và giới hạn:
[LIV-143 report](../../docs/implementation/LIV-143-submit-implementation.md).
Collection [LIV-143 Newman](../../tests/postman/liv143-submit.postman_collection.json)
kiểm Submit/replay/Return/resubmit/revoke/outage qua Gateway thật bằng runner local.
Các folder cũ dùng controlled SQL fixtures; không dùng chúng để kết luận tích hợp live.
Folder `06 Live Submit` dùng Developer/grant và S01/S02 thật, không seed DB hoặc skip request:

```powershell
# Chạy từ repository root, không commit environment chứa credential.
python scripts/run_api113_live_newman.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/LIV-143-summary.json
```

Environment cần `gatewayUrl`, `liveEmail`, `livePassword`, `liveTenantId`, `liveWorkspaceId`,
`liveRepositoryId`, `liveVersionId`, `liveHeadSha`, `liveConfigRevision`, `liveSubmitEtag`,
`liveSubmitKey`. Fresh Submit cần Draft/key chưa dùng; chạy lại key cũ chỉ kiểm replay.
DB readback, restart và RETURN/resubmit có evidence riêng, không tự suy ra từ Newman.
Khi S01 chạy HTTPS, cấu hình cả `S01_AUTHORIZATION_SERVICE_TOKEN_URI` và
`S01_AUTHORIZATION_EVALUATION_URI` sang HTTPS, đặt `S04_AUTHORIZATION_ALLOW_INSECURE_HTTP=false`.
Namespace chung ưu tiên hơn alias Review; cấu hình alias đúng không sửa được URL chung còn sai.
`S04_AUTHORIZATION_WORKLOAD_SECRET_PATH` phải là file secret của S04 mà process đọc được.

Folder `07 Live Guards` kiểm request validation, scope và thiếu evidence/binding với
dữ liệu test riêng; chạy bằng runner Newman thêm `--folder "07 Live Guards"`.
Environment cần thêm `liveS04Url` và `guardBaseVersionId`, `guardNoEvidenceVersionId`,
`guardNoBindingVersionId`, `guardForeignTenantVersionId`, `guardForeignWorkspaceVersionId`,
`guardUngrantedRepositoryVersionId`. Gateway hiện trả 401 không có Problem body;
folder này kiểm security denial, còn direct S04 phải trả typed Problem. Finding
Gateway được ghi riêng, không coi toàn bộ error envelope end-to-end là PASS.

Runner có DB readback dùng Docker CLI và private environment chứa `liveGuardCases`
(map case name → versionId); không tự tạo dữ liệu hoặc đổi grants. Các case và
credential được chuẩn bị riêng cho môi trường kiểm thử:

```powershell
python scripts/test_api113_live_guards.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --phase guards --output C:/PRIVATE/guards.json
python scripts/test_api113_live_guards.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --phase concurrency --output C:/PRIVATE/concurrency.json
# Lệnh sau chủ động dừng rồi khôi phục S01 và S02 local, không chạy trên môi trường dùng chung.
python scripts/test_api113_live_guards.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --phase outages --output C:/PRIVATE/outages.json
```

Case names: `base`, `no-evidence`, `no-binding`, `foreign-tenant`, `foreign-workspace`,
`ungranted-repository`, `concurrent-same`, `concurrent-different`, `outage-s01`, `outage-s02`.
Concurrency/recovery cần Draft chưa dùng; runner không reset version đã tiêu thụ.
Outages cần thêm `liveS01Url`, `liveS02Url`; runtime S01/S02 phải đang chạy trước test.
Nếu S02 đã health UP nhưng effective author scope chưa phục hồi, runner ghi rõ
recovery thất bại và không tự retry mutation. Có thể quan sát scope rồi kiểm một
Submit độc lập trên Draft chưa tiêu thụ bằng cùng lệnh với `--phase recovery`.
Health UP không được coi là bằng chứng business authorization đã sẵn sàng.

Cấu hình thêm `S01_SUBMIT_ACCESS_CONTEXT_URI` và `S04_SUBMIT_ALLOW_INSECURE_HTTP`
(HTTP chỉ cho local). API-038 dùng chung transport/parser với Review; policy và mã lỗi vẫn riêng.
Submit bắt buộc Service JWT/API-039 action DOCUMENT_AUTHOR, kể cả replay. Shared fresh client dùng
`livingdocs.authorization.*` cho cả hai action của cùng workload s04, có fallback cấu hình Review cũ.
Repository-free Submit trả 503 AUTHORIZATION_UNAVAILABLE vì S01 yêu cầu repository scope.
Read transaction đóng trước HTTP; write transaction khóa/kiểm lại scope/revision/state, lưu audit authorization.
Không có atomic revocation xuyên service. Submit chưa gọi current-SHA API-070.

## API và transaction

- `POST /api/v1/document-versions/{versionId}/staff-decisions` (API-120).
- Body gồm `decision`, `feedback`, `evidenceRefs`; yêu cầu `If-Match` và `Idempotency-Key`.
- `PASS`: `IN_REVIEW / STAFF_REVIEW` → `IN_REVIEW / MANAGER_APPROVAL`.
- `RETURN_FOR_REVISION`: → `DRAFT`, review stage null, bắt buộc feedback không rỗng.
- PASS cần ít nhất một evidence ID đã lưu đúng tenant/version; tối đa 100, không trùng.
  Đây là giới hạn kỹ thuật của implementation.
- Không nhận target state, tenant, actor hoặc quyền từ body/header tự khai; field lạ bị từ chối.
- Thành công trả `SuccessResponse<DocumentVersionView>` và strong ETag. Contract:
  [s04-document-review.yaml](../../contracts/openapi/s04-document-review.yaml).

```json
{
  "decision": "RETURN_FOR_REVISION",
  "feedback": "Cần bổ sung giải thích thay đổi API.",
  "evidenceRefs": []
}
```

Response HTTP 200 có dạng:

```json
{
  "code": "STAFF_REVIEW_RECORDED",
  "message": "Staff review decision recorded",
  "data": {
    "documentId": "11111111-1111-1111-1111-111111111111",
    "versionId": "22222222-2222-2222-2222-222222222222",
    "state": "DRAFT",
    "reviewStage": null,
    "revision": 1,
    "sourceBinding": null
  }
}
```

Contract `0.2.0` thay response phẳng bằng `{code, message, data}`; consumer đọc các field version
qua `data`. Contract `0.3.0` bổ sung mandatory fresh authorization và giới hạn repository-free được mô tả bên dưới.
HTTP status, strong ETag và lỗi RFC 9457 giữ nguyên. `model.SuccessCode` cung cấp
wire code/message; không có `success/status` trong envelope và không bọc Problem Details.

Spring Data JPA/Hibernate repositories dùng cùng transaction với `set_config('app.tenant_id', ..., true)` cho RLS.
Service khóa version bằng `FOR UPDATE`, scope rows bằng `FOR SHARE`, kiểm quyền, replay,
revision và state trước update có optimistic lock `@Version`. Một transaction ghi version + decision + audit;
lỗi ghi bất kỳ rollback toàn bộ. Content revisions, decisions và audit cũ được giữ nguyên.
Runtime role chỉ được đọc/thêm decisions và audit, không sửa/xóa chúng.

Ba entity nằm trong `entity`, tách khỏi immutable business models trong `model`.
Version chỉ map các cột cần cho review; những cột tạo version/content không thuộc write path này.
Decision/audit dùng `@Immutable`, UUID cấp trước và `Persistable.isNew()` để Spring Data gọi
`persist` cho row mới. MapStruct chuyển domain sang entity; JSONB giữ response snapshot/metadata
với data version như cũ. `ddl-auto: validate`, `open-in-view: false`; Flyway tiếp tục sở hữu DDL.
Native SQL chỉ còn tenant context, khóa scope và bulk evidence check; lý do nằm ngay tại query.

Idempotency được scope theo tenant/version/reviewer/operation. Exact retry với If-Match, decision,
feedback và danh sách evidence theo thứ tự ban đầu trả response/ETag gốc; nội dung khác với cùng key
trả 409. Request mới với revision cũ trả 412. V3 lưu response snapshot; keyed V2 decisions được
backfill từ audit. Snapshot mới lưu cả envelope để replay giữ nguyên code/message/data, kể cả khi
default message thay đổi ở lần deploy sau. Snapshot cũ chỉ có version view được bọc khi đọc;
không rewrite decision/audit hay migration. Không đủ audit để tái tạo response lịch sử trả
`409 REPLAY_SNAPSHOT_UNAVAILABLE`.

Các lỗi nghiệp vụ dùng `ReviewException` abstract và exception theo điều kiện cụ thể như
`DocumentVersionNotFoundException`, `ReviewRevisionConflictException`, `InvalidReviewTransitionException`,
`ReviewIdempotencyConflictException`, `ReturnFeedbackRequiredException`, `SourceChangedException` và
`SourceValidationUnavailableException`. Lỗi transport dùng `ReviewRequestException` với typed code.
`ReviewErrorCode` giữ wire code/HTTP status; advice và security filter dùng cùng registry.
Các lỗi transport trả 405 `METHOD_NOT_ALLOWED`, 406 `NOT_ACCEPTABLE`, 415 `UNSUPPORTED_MEDIA_TYPE`
với Problem Details. HTTP 405 giữ header `Allow`. Correlation ID theo Gateway nhận 1–64 ký tự
chữ/số/dấu chấm/gạch dưới/gạch ngang, bắt đầu bằng chữ hoặc số; ID không hợp lệ được thay bằng UUID.

Controller chuyển `ReviewRequest` thành `StaffDecisionCommand` và nhận `StaffReviewResult` từ service.
`StaffDecisionMapper` chuyển result sang response DTO; Controller dựng success envelope/ETag.
Business result giữ receipt của lần ghi đầu để replay không bị thay default message mới.
Service không nhận/trả public DTO hoặc success envelope.

`ReviewSnapshotCodec` là port nhận/trả business result và chuỗi snapshot opaque;
`JacksonReviewSnapshotCodec` ở mapper adapter xử lý DTO/JSON và tương thích snapshot cũ.
Repository chỉ đọc/ghi snapshot string, không chọn success code hoặc deserialize public response.
Encoding và lưu snapshot diễn ra trước commit cùng version/decision/audit; lỗi encoding rollback
toàn bộ và không tiêu thụ idempotency key. Không dùng callback sau commit hoặc transaction ở Controller.

## Quyền và xác minh source

JWT RS256 được kiểm signature, issuer, audience và expiration qua JWKS S01.
API-038 được gọi với nguyên User JWT mỗi request để lấy Identity và context đúng tenant/workspace.
S04 không lấy grants từ JWT claims hoặc header tự khai. Staff cần đồng thời role STAFF và
permission DOCUMENT_STAFF_REVIEW trong cùng workspace grant; repository ID phải thuộc grant đó.

**API-120 contract 0.3.0 bắt buộc fresh authorization cho cả PASS và RETURN, kể cả exact replay.**
API-038 không thay API-039. S04 đọc resource/scope dưới RLS trong read transaction, đóng transaction,
xin Service JWT từ S01 rồi gọi API-039 với User JWT và X-LD-Service-Assertion.
Service assertion gắn với SHA-256 raw User JWT, action DOCUMENT_STAFF_REVIEW và đúng scope.
Không giữ DB transaction khi gọi S01, không cache ALLOW hoặc fallback sang context cũ.

Sau ALLOW, S04 mở write transaction, khóa lại version/scope và kiểm scope khớp decision trước mutation.
ETag/revision, state, evidence, idempotency và rollback version/decision/audit vẫn giữ.
Audit metadata ghi authorization decisionId/action/scope/authzRevision/evaluatedAt, không ghi token/secret.
S01 ALLOW không tạo atomic transaction với S04; chưa bảo đảm instant revocation xuyên service.

Cấu hình issuer/JWKS/audience: S01_ISSUER_URI, S01_JWK_SET_URI, S04_TOKEN_AUDIENCE.
Cấu hình API-038 Review: S01_REVIEW_ACCESS_CONTEXT_URI. Fresh authorization dùng chung:
S01_AUTHORIZATION_SERVICE_TOKEN_URI, S01_AUTHORIZATION_EVALUATION_URI,
S04_AUTHORIZATION_WORKLOAD_SECRET_PATH và S04_AUTHORIZATION_ALLOW_INSECURE_HTTP. Workload ID là s04;
S01 giữ BCrypt hash và issuance policy, caller đọc secret riêng ngoài Git. Không mount private key S01.
Compose dùng S04_WORKLOAD_SECRETS_DIR chứa s04.secret và mount read-only vào /run/secrets/s04.

Mặc định HTTPS; fresh HTTP local phải bật S04_AUTHORIZATION_ALLOW_INSECURE_HTTP=true.
API-038 Review vẫn dùng S04_REVIEW_ALLOW_INSECURE_HTTP; cấu hình Review cũ là fallback cho fresh khi chưa đặt cấu hình chung.
Hai internal URI cùng trusted origin; không follow redirect. Mỗi response tối đa 256 KiB,
connect timeout 2 giây, deadline toàn response 3 giây; decision timestamp có tolerance clock skew 5 giây.
API-039 200 DENY trả 403 REVIEW_FORBIDDEN. Workload credential/assertion lỗi, thiếu config,
upstream unavailable/timeout, context/decision sai trả 503 AUTHORIZATION_UNAVAILABLE.
User JWT bị S01 từ chối vẫn trả 401. Các nhánh này không ghi state/decision/audit.

**Giới hạn contract repository-free:** S01 PR2 đòi repository ID và effective grant cho mọi DOCUMENT_*.
Tài liệu không gắn repository hiện trả 503 AUTHORIZATION_UNAVAILABLE cho PASS/RETURN/replay.
Khác với slice API-038 cũ, positive path này chưa dùng được cho tới khi Owner/S01 chốt contract phù hợp;
không tự tạo repository ID hoặc bỏ fresh check. Hành vi này được công bố trong OpenAPI 0.3.0.

PASS mới của repository-bound document vẫn cần SourceReviewValidator đáng tin cậy.
Thiếu adapter, unknown/expired/wrong-scope validation trả 503 SOURCE_VALIDATION_UNAVAILABLE;
SHA khác trả 409 SOURCE_CHANGED_REVALIDATION_REQUIRED. RETURN và exact replay không gọi source check mới.
Adapter production API-070 đã có; positive component tests dùng provider chỉ import trong test,
không thay thế nghiệm thu live S02. Review đọc target kind/ref/config revision đã lưu trong V4
và ánh xạ request/receipt theo API-070; HTTP diễn ra ngoài transaction, kiểm lại snapshot khi ghi.
Legacy provenance không được tự backfill. Grant production/trusted binding thuộc LIV-162/S02,
không được S04 tự xác nhận VERIFIED. Queue/detail/context, Manager, Publish và triển khai S02 server ngoài slice này.

### Kiểm chứng live S01/S02/GitHub

Folder `06 Live source validation` trong collection API-120 đã chạy qua Gateway/S01/S02/GitHub
thật: PASS hiện hành, replay và source stale; DB readback/restart/outage được kiểm riêng.
Connection/version đầu vào dùng admin bootstrap bằng IDs/SHA/config thực, chưa nghiệm thu API-047/producer.
Xem [report LIV-118](../../docs/implementation/LIV-118-staff-decision-implementation.md) và chạy:

```powershell
python scripts/run_api120_live_newman.py --environment C:/PRIVATE/LIV-118.environment.json --ca-file C:/PRIVATE/ca.crt
```

Runner không tạo fixtures/grants, không tắt certificate verification, không xuất password/JWT.
Environment và keys giữ ngoài Git. Fresh PASS cần version STAFF_REVIEW chưa dùng key;
chạy lại key cũ kiểm exact replay.

Folder `07 Live Submit to Staff PASS` kiểm login Developer → Submit một Draft mới →
login Staff → PASS qua API-070 thật → replay/stale ETag/idempotency conflict.
Chọn bằng `--folder "07 Live Submit to Staff PASS"` với runner trên. Environment
cần thêm `developerEmail`, `developerPassword`, `flowVersionId`, `flowEvidenceId`,
`flowSubmitKey`, `flowPassKey`; `s01Url` và `s04Url` trỏ Gateway nếu kiểm toàn đường đi.
Dùng Draft/key mới cho lượt fresh, không chạy lại version đã hoàn tất để kết luận fresh PASS.

`scripts/test_api120_live_flow.py` bổ sung DB readback, RETURN/resubmit, stale source,
source-hop failure/recovery và restart theo phase. Runner không provision dữ liệu hoặc
authority. Phase `source_failure`/`recovery` gọi trực tiếp HTTPS S04 để phân biệt lỗi
adapter với timeout Gateway; S01/S02 vẫn là service thật. Xem biến môi trường,
điều kiện fault/restart và kết quả từng phase trong report LIV-118.

Để kiểm API-120 với đầu vào do API tạo, chạy từ repository root:

```powershell
python scripts/run_api120_authoring_newman.py --environment C:/PRIVATE/LIV-118-authoring.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/authoring-summary.json
```

Runner ghép nguyên các folder A-C của collection authoring đã merge với folder
`08 Live authoring to Staff PASS` của collection API-120. Nó đăng nhập Developer thật,
tạo Document/Draft qua API-100/105, sửa nội dung, lấy evidence, Submit, đăng nhập Staff
rồi PASS/replay/readback cùng version. Không tạo Document/Version/Evidence bằng SQL.
Environment cần URL `s01Base`, `s02Base`, `s04Base`, `s01Url`; scope `tenantId`,
`workspaceId`, `repositoryConnectionId`, `collectionId`; `targetKind`, `targetRef`;
`s04WorkloadSecret`, `developerEmail/developerPassword`, `email/password` Staff.
JWT được lấy lúc chạy; raw Newman/environment tạm được xóa, summary chỉ giữ mã trạng thái,
assertions và resource IDs. Mỗi lượt đầy đủ tạo document mới, dùng database/repository test.
Với S01 HTTPS, override cả `S01_READ_ACCESS_CONTEXT_URI` của compose; không để default HTTP
ghi đè cấu hình Review HTTPS. GitHub App key vẫn chỉ nằm trong S02.

`scripts/test_api120_live_flow.py --phase guards` kiểm các bad case HTTP, RETURN/replay
và concurrency trên service thật. Cần ba case `guards`, `same-key`, `different-key`
trong `liveGuardCases`, mỗi case là version do API-105 tạo và API-113 Submit, đang
STAFF_REVIEW/revision 1, chưa có review decision; đã có hai version audit (Draft + Submit).
Runner chỉ đọc DB, không seed hoặc sửa grant. Sau chạy các version về DRAFT/revision 2;
không chạy lại toàn phase trên resource đã tiêu thụ. Dùng bộ case/key mới cho lượt mới.
401 qua Gateway được kiểm riêng authentication denial và RFC 9457 envelope; thiếu
Problem body được ghi thành external contract finding, không đánh dấu envelope PASS.
Ma trận coverage và baseline từng lượt nằm trong report LIV-118; không coi toàn bộ
Maven suite là riêng API-120 hoặc coi controlled HTTP tests là tích hợp S01/S02 thật.

### Harness S01 lịch sử (controlled authority, không dùng nghiệm thu hiện tại)

```powershell
mvn -B -ntp -f backend/identity-organization-service/pom.xml package
mvn -B -ntp -f backend/document-governance-service/pom.xml verify
python -X utf8 scripts/test_api120_s01_integration.py
```

Collection riêng [LIV-118/API-120](../../tests/postman/liv118-review.postman_collection.json)
chạy qua cùng runner với `--newman`; cần Node và Newman 6.2.3:

```powershell
# Working directory: repository root
python -X utf8 scripts/test_api120_s01_integration.py --newman --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Năm phase kiểm review, workload lỗi, revoke Staff, revoke tenant và S01 outage.
Runner sinh environment tạm, đổi authority/credential giữa các phase, kiểm DB không ghi thêm khi deny/replay,
rồi dọn dữ liệu nhạy cảm. Các folder 01–05 lịch sử kiểm source guard thiếu adapter trả 503;
folder 06 live kiểm positive PASS và stale SHA với S02 thật bằng environment riêng.

Runner dùng Java 21, Docker, Python 3.12; tạo PostgreSQL 17/Redis và chạy hai JVM riêng.
JWT/JWKS/API-038, Service JWT issuance và API-039 gọi S01 thật.
Positive mutation là RETURN với controlled SQL VERIFIED-grant fixture trong DB tạm;
không chứng minh operator hoặc Grant/S02 trusted-binding production lifecycle.
PASS thiếu S02 bị chặn; repository-free fail closed; retry/revoke/credential sai/S01 outage kiểm DB không mutate.
Không đọc .env hoặc dùng DB ứng dụng; runner dừng đúng JVM/container của nó và ghi artifacts trong target/.

Maven kiểm positive PASS bằng test source provider và S01 contract stubs, cùng PostgreSQL/RLS thật.
Phân biệt component proof với runner hai service thật; chưa có S02/GitHub Golden Flow PASS.
Runner API-113 bên dưới kiểm thêm Gateway, Newman và Staff Return dùng fresh API-039.
[Báo cáo triển khai](../../docs/implementation/LIV-118-staff-decision-implementation.md) và
[báo cáo tích hợp](../../docs/implementation/authorization/LIV-118-api120-s01-integration.md) ghi kết quả, giới hạn và nguồn.

### Newman và runner sau tích hợp LIV-143

Newman là CLI chạy Postman collection; đây là công cụ test, không phải một service deploy.
`scripts/test_api113_s01_integration.py` đã có từ LIV-143 và được cập nhật để dựng
Gateway/S01/S04, PostgreSQL/Redis tạm, cấp credential/token, sinh environment Newman và dọn tài nguyên.
Workload secret/BCrypt registry chỉ tồn tại trong thư mục tạm; không dùng `.env` hoặc DB ứng dụng.

```powershell
# Working directory: repository root; cần JAR S01/S04/Gateway đã build
npm.cmd install --prefix "$env:TEMP/livingdocs-newman" newman@6.2.3 --no-audit --no-fund
python -X utf8 scripts/test_api113_s01_integration.py --gateway-newman --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

Collection có 5 phase (runner chạy phase workload trước revoke/outage): scoped Submit,
Return/resubmit với Service JWT/API-039, revoked role, S01 unavailable và workload unavailable.
Positive Return dùng repository-bound document với CONTROLLED SQL VERIFIED-grant fixture.
Repository-free review vẫn kiểm 503; PASS thiếu S02 bị chặn; replay không được bỏ qua authority.
Raw reports/environment chứa token được dọn; chỉ lưu summary/hash đã loại credential.
Không cần deploy Newman/runner và không bổ sung CI workflow riêng cho endpoint.

Kết quả tích hợp và đối chiếu Master Decision tại
[Report cuối LIV-118](../../docs/implementation/LIV-118-staff-decision-implementation.md).

## Migration và chạy service

- V1 tạo schema; V2 thêm aggregate revision/idempotency và siết review stage; V3 thêm response snapshot.
- V4 thêm source provenance nullable và submit receipt append-only có tenant RLS.
- Khi nâng cấp từ V1, kiểm tra `IN_REVIEW` có review_stage null. V2 từ chối dữ liệu đó;
  stage phải được xác định từ dữ liệu nghiệp vụ trước migration, không tự gán mặc định.
- Test PostgreSQL kiểm chứng V2 lỗi được rollback cả schema/history; sau khi sửa fixture hợp lệ,
  V2 → V3 thành công và giữ lịch sử. Điều này không xác nhận dữ liệu DB triển khai đã sạch.

Chạy với profile `db`; cấu hình `DB_URL`, `DB_SCHEMA=document`, `DB_USERNAME=ld_s04_app`,
`DB_PASSWORD`, `FLYWAY_USERNAME=ld_s04_migrator`, `FLYWAY_PASSWORD` và trust configuration S01.
Service đọc `.env` ở working directory. `SERVER_PORT` mặc định 0 (cổng động).
Runtime và migrator dùng role riêng; môi trường triển khai chịu trách nhiệm TLS.

## Kiểm chứng và bằng chứng

```powershell
cd backend/document-governance-service
mvn -B -ntp clean verify
```

Cần Java 21, Maven và Docker. Mặc định Testcontainers tạo PostgreSQL 17 riêng, bootstrap roles,
chạy migrations V1–V9 của nhánh hiện tại và dùng JWT ký bằng RSA test key. `S04_USE_CI_DATABASE=true` chỉ dùng với DB test
tách biệt do CI cung cấp (`DB_URL`, `DB_PASSWORD`, `FLYWAY_PASSWORD`, `S04_TEST_ADMIN_PASSWORD`).

Tests gồm PASS/RETURN/history, token/scope denials, revision/idempotency/concurrency,
evidence validation, audit rollback, migration, RLS và persistence sau application restart.
Restart test đóng/mở Spring context, HTTP server và pool trên cùng DB, không restart JVM/PostgreSQL.

Kết quả, source hashes, report/log references và CI gắn commit được lưu trong
[LIV-118-test-evidence.json](../../docs/implementation/LIV-118-test-evidence.json).
Kết quả tích hợp hiện tại và coverage happy/bad case: [report API-120](../../docs/implementation/LIV-118-staff-decision-implementation.md).
[API-120/S01 evidence](../../docs/implementation/authorization/LIV-118-api120-s01-integration.md) là snapshot harness lịch sử.
Surefire reports ở `target/surefire-reports`; build outputs không được commit.
Tests dùng authority giả lập không chứng minh tích hợp S01/S02/GitHub thật hoặc deployment TLS.
Nguồn yêu cầu và giới hạn tin cậy nằm trong bảng tham chiếu bên dưới.

### DTO, mapping và runtime OpenAPI

Request/response API-120 dùng Java class với private fields và Lombok, không dùng `@Data`.
Request giữ immutable input, chuẩn hóa evidence null/omitted thành danh sách rỗng.
Request dùng `@Size(max=100)`, `@UniqueEvidenceRefs` và container-element `@NotNull`;
header Idempotency-Key dùng `@NotNull`/`@Pattern`. Advice giữ lỗi evidence quá giới hạn/trùng
là 422 với typed code, lỗi cấu trúc request/header là 400. Business command giữ invariant cho
caller trực tiếp của service. Constructor DTO chỉ chuẩn hóa/copy input trước Bean Validation.
`mapper/StaffDecisionMapper` dùng MapStruct Spring component với
`unmappedTargetPolicy = ERROR`; mapper chỉ chuyển dữ liệu, không truy cập DB hoặc quyết định quyền.
Repository-free document trả `sourceBinding = null`; các thuộc tính source chưa lưu tiếp tục null.
Response class vẫn đọc được JSON snapshot V3 trước đây; legacy replay giữ version data/ETag và
thêm envelope mới. Snapshot được ghi từ rollout này giữ nguyên toàn bộ body khi exact replay.

Springdoc sinh runtime spec cho API-120 và API-113. Mặc định `S04_OPENAPI_ENABLED=false`; bật biến này
trong môi trường dev/test cần đối chiếu rồi khởi động lại S04. `GET /v3/api-docs` (JSON) và
`GET /v3/api-docs.yaml` yêu cầu `Authorization: Bearer <verified JWT>` theo trust config S01.
Không mở anonymous docs, Swagger UI S04 hoặc route docs qua Gateway. Docker Swagger tĩnh hiện tại
được giữ nguyên. Tests so sánh method/path/status/media types, header preconditions, schema fields,
required fields, types/formats/enums và evidence limits giữa YAML và runtime; đồng thời kiểm tra
resource OpenAPI không được đăng ký khi tắt và snapshot lịch sử vẫn replay được.
Customizer bổ sung giá trị JSON null vào nullable enum trong OpenAPI 3.0; parity test
đối chiếu cả nullability và toàn bộ enum, bao gồm null.

Dependency: Springdoc 3.2.0 như S01; MapStruct 1.6.3 cùng Lombok do Spring Boot quản lý và
`lombok-mapstruct-binding` 0.2.0 theo [MapStruct reference](https://mapstruct.org/documentation/stable/reference/html/#_lombok).
Xem [Springdoc WebMVC API module](https://springdoc.org/#spring-webmvc-support) về runtime spec.


## Package layout (LIV-118)

Cập nhật 14/11/2026 theo [Backend Engineering Standards v3](../../docs/engineering/LivingDocs_Backend_Engineering_Standards_v3.md)
và [Coding Standards Amendment §2](../../docs/implementation/LivingDocs_Backend_Coding_Standards_Amendment_2026-11-13.md#2-cấu-trúc-chuẩn).
Cây package S04 hiện tại thay cấu trúc SAD được chọn trước đây cho LIV-118:

```text
com/livingdocs/document/
├── DocumentGovernanceServiceApplication.java
├── controller/       # Staff decision endpoint và strong ETag
├── dto/
│   ├── request/
│   └── response/
├── service/          # DocumentReviewService interface và source guard
│   └── impl/         # DocumentReviewServiceImpl, transaction boundary
├── entity/           # JPA mappings: version, decision, audit
├── repository/       # JpaRepository và adapter khóa/RLS đặc biệt
├── model/            # Business models, enums và transition policy
├── mapper/           # MapStruct domain ↔ entity, domain → response DTO
├── validation/       # Custom constraint cho evidence IDs không trùng
├── exception/        # ReviewException, advice và Problem Details
├── security/         # JWT trust và actor/resource scopes
├── config/           # Correlation filter và OpenAPI
└── client/           # SourceReviewValidator integration port
```

Các package `api`, `application`, `domain`, `infrastructure` cũ đã được chuyển sang cây trên.
Spring application vẫn ở root `com.livingdocs.document` để scan các component.

## Nguồn yêu cầu và giới hạn tin cậy

| Nguồn | Tác giả / thời gian / nơi đăng | Giá trị và giới hạn |
| --- | --- | --- |
| [Master Decisions](../../docs/engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Nguồn chính do Owner chọn; snapshot 13/11/2026; Git ghi tác giả huutienSE tại e32b1c3 ngày 14/11/2026; repository docs/engineering. | Baseline cho kiến trúc, JPA, DTO, typed errors và success wrapper. Tài liệu bàn giao chờ Owner review, không tự là ADR hoặc bằng chứng runtime; các gate đề xuất chưa thành quy trình team. |
| [LIV-118](https://huutiense25.atlassian.net/browse/LIV-118) | Reporter TIỀN HUỲNH PHẠM HỮU; cập nhật 08/11/2026; Jira LivingDocsPro; đọc trực tiếp 14/11/2026. | Nguồn chính cho scope DocumentVersion/ReviewDecision/DocumentAudit, guarded PASS/RETURN, unit+DB tests và state/audit sau restart. Không phải bằng chứng implementation PASS. |
| [PR #26](https://github.com/huutienSE/LivingDocs/pull/26) | Tác giả tài khoản nguyenxuanhai-arch; tạo 07/11/2026; GitHub huutienSE/LivingDocs; đọc trực tiếp 08/11/2026. | Code tại 69d0c03 và check runs là nguồn trực tiếp cho implementation/CI của commit đó; không bao phủ thay đổi local sau commit. |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Confluence LPKB; page version 2, nội dung v0.4; tác giả version TIỀN HUỲNH PHẠM HỮU, 24/10/2026; đọc trực tiếp 14/11/2026. | Thiết kế API-120, ETag/idempotency/Problem; tài liệu tự ghi candidate, chưa Accepted ADR/G2/runtime evidence. Không xác nhận claim S01 hay wire contract S02 đã chốt. |
| [REQ-05](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702785) | Confluence LPKB; page version 6; tác giả version HAI NGUYEN XUAN, 21/10/2026 (UTC+7), nội dung đề ngày 20/10/2026; đọc trực tiếp 14/11/2026. | Tham chiếu transition T-DOC-03/04B; nội dung tự ghi FINAL CANDIDATE, không dùng thay test code hoặc xác nhận nghiệm thu. |
| [LD-ARCH-005](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/10715150) | Confluence LPKB; page version 1, nội dung v1.4; tác giả version TIỀN HUỲNH PHẠM HỮU, 23/10/2026; đọc trực tiếp 14/11/2026. | Tham chiếu scope/RLS/service ownership; nguồn ghi reviewed candidate/pending ADR. |
| [Backend Engineering Standards v3](../../docs/engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Repository `docs/engineering/`; tài liệu đề ngày 13/11/2026; Git ghi tác giả huutienSE tại commit e32b1c3 ngày 14/11/2026. | Nguồn nội bộ cho yêu cầu Service interface/implementation; tự ghi Owner decision. Metadata Git không thay independent approval hoặc runtime evidence. |

Các mốc đọc nguồn trong bảng là lịch sử đối chiếu, không phải trạng thái remote mới nhất.
Tài liệu dự án cung cấp scope/contract; source/report/log chỉ xác nhận phiên bản và môi trường
được ghi rõ. Local PASS không thay peer approval hoặc nghiệm thu parent Story.
