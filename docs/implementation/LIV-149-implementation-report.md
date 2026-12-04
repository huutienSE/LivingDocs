# LIV-149 — API-119 Staff Minor Edit và Editor History

Người rà soát và tổng hợp: Codex.
Ngày kiểm chứng: **01/12/2026, Asia/Bangkok (UTC+7)**.
Nhánh: `feature/LIV-149-s04-staff-minor-edits-editor-history`.
Baseline develop: `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`.

## Hành vi API

`PATCH /api/v1/document-versions/{versionId}/staff-edits`

Correction có vị trí/text gốc khớp, giữ cấu trúc/template/source binding.
Chỉ sửa version ở `IN_REVIEW / STAFF_REVIEW`; state/stage giữ nguyên.
Success append content revision/editor/audit và tăng version revision.

| Input | Contract |
| --- | --- |
| If-Match | Strong version ETag hoặc complete API-116 context ETag; kiểm embedded version revision. Thiếu 428, stale 412, weak/malformed 400 |
| baseContentRevisionNo | Integer bắt buộc >=1, bằng snapshot mới nhất của chính version |
| corrections | 1–20 corrections cùng dựa trên snapshot gốc; 20 là request budget, không phải ngưỡng minor theo LOC |
| startOffset/endOffset | Integer UTF-16, zero-based/end exclusive, không cắt giữa surrogate pair |
| expectedText | Nonblank, <=2000 ký tự, khớp nguyên văn tại range và xuất hiện duy nhất trong snapshot |
| replacementText | Nonblank, <=2000 ký tự, khác expectedText; không control/newline hoặc markup được bảo vệ |
| reason | Nonblank string <=2000 ký tự, không NUL; lưu audit |

Không nhận actor/time/tenant/state/source/template hoặc toàn candidate trong body.
Unknown fields/sai JSON type trả 400.
Snapshot tối đa 1.048.576 Java chars là parser budget.

## Boundary correction và anchor

CommonMark parser dùng source spans; chỉ sửa Text của pure paragraph trực tiếp
dưới Document, áp cho MARKDOWN/TEXT. Thay raw string từ cuối lên đầu, giữ ký tự,
line endings và offsets ngoài ranges.

Chặn heading, code/fence, list/blockquote, link/image, HTML, front matter,
paragraph có inline formatting/extended syntax ngoài slice; chặn overlap,
ambiguous/mismatched target, no-op và thay toàn body kể cả chia thành nhiều edits.
AST skeleton trước/sau, gồm nội dung node không phải Text, phải giữ nguyên.

Comments và sectionRef lịch sử giữ nguyên. Không dùng opaque sectionRef làm locator,
không remap hoặc chứng nhận current anchor validity. Đoạn sửa được xác định bằng
snapshot revision và offsets.

Guard giới hạn correction trong prose, chưa phân loại thay đổi ngữ nghĩa nghiệp vụ.
Thay đổi nghiệp vụ/cấu trúc/code ngoài phạm vi này cần Return cho Developer hoặc
contract mở rộng. Boundary correction và budget cần Owner/PO nghiệm thu.

## Auth, source và transaction

```text
JWT S01 → Gateway/S04 verify
  → S01 API-038 → STAFF + DOCUMENT_STAFF_REVIEW cùng workspace grant
  → read transaction: scope/state/ETag/snapshot/binding/correction
  → đóng read transaction
  → S01 Service JWT + API-039, action DOCUMENT_STAFF_REVIEW
      → S02 binding verification
  → write transaction: khóa, kiểm lại scope/state/revision/binding/snapshot
  → append snapshot + editor + audit, tăng revision → response + ETag
```

S04 kiểm chữ ký, issuer, audience, expiry và Identity subject; không nhận quyền/actor
do client tự khai. Tenant/workspace/repository phải thuộc cùng grant đủ quyền.
Không thêm rule cấm creator làm Staff Review.

API-038 trên baseline S01 hiện chỉ đưa repository hiệu lực vào access context khi
binding S02 ACTIVE đúng tenant/workspace/repository và đúng verified binding revision.
Không có repository grant hiệu lực, S01 loại DOCUMENT_*.
Không còn grant Staff đủ quyền trả 403; resource ngoài grant còn lại trả 404.

Fresh API-039 dùng client chung và Service JWT S01, không cache ALLOW.
DENY trả 403; authority/workload unavailable hoặc malformed trả 503.
Repository-free edit vẫn bị S04 từ chối 503 khi đã qua scope/state/revision;
chưa có fresh evaluation cho trường hợp này. Nếu API-038 đã loại quyền từ trước,
request bị chặn 403 trước bước fresh.

Write transaction đặt tenant RLS và query timeout transaction-local trên cùng
Hibernate connection, khóa version UPDATE và document/collection SHARE.
Sau ALLOW, kiểm lại state/revision, ALLOW scope, captured source/template binding,
snapshot ID/text/format/ref. S01 và S04 không dùng distributed transaction;
revocation sau ALLOW chưa được đóng băng tới thời điểm S04 commit.

Repository-bound source snapshot phải có SHA 40/64 hex, target kind PR/TRACKED_BRANCH,
target ref, config revision và captured time; PR cần comparison SHA.
Request không được thay binding; binding trước/sau fresh phải bằng nhau.
API-119 không trực tiếp kiểm GitHub/S02 current SHA.
S02 binding verification xác minh repository quyền truy cập, khác current-source validation.
PASS/Publish vẫn cần source guard riêng.

## Persistence, response và editor guard

Content revision mới dùng UUID, editor Identity từ trusted context và server time;
`content_ref=urn:livingdocs:s04:content-revision:<UUID>` trỏ snapshot canonical DB.
Format và business version_no giữ nguyên; content revision_no tăng độc lập.
Hibernate PESSIMISTIC_FORCE_INCREMENT tăng version revision dù state/stage giữ nguyên.

Snapshot, parent revision và audit cùng transaction; lỗi bất kỳ rollback toàn bộ.
Audit STAFF_MINOR_EDITED lưu actor, reason, base/new content revision IDs/numbers,
correction count, previous/new revision/stage, S01 decision và correlation.
Không ghi JWT, workload secret hoặc full content vào audit metadata.

200 trả `SuccessResponse<DocumentVersionView>`, code STAFF_MINOR_EDITED,
ETag mới, no-store/correlation. Không có idempotency replay; retry ETag cũ trả 412.
API-116 đọc nội dung mới; API-121 đọc audit/content/editor records.

Không migration mới: **7 migrations, 13 bảng RLS**.
Service interface/implementation, JPA save/flush, strict MapStruct và typed DTO;
không cross-service SQL.
`S04_STAFF_EDITS_QUERY_TIMEOUT_MS` default 2000ms mỗi statement, validate >0,
Compose có forward; shared authority config được dùng chung.

`FinalApprovalEditorGuard.requireNotEditor(tenant,version,identity)` kiểm toàn bộ
content revisions của version trong transaction/RLS consumer.
Identity từng edit bị SELF_APPROVAL_FORBIDDEN, kể cả có thêm Manager role.
Return/resubmit không xóa editor evidence.
Guard chỉ xử lý editor, chưa thay creator/Manager permission/state/source eligibility.

**API-124/Manager consumer chưa được nối guard trên nhánh này.**
Có component evidence cho guard và editor history sau restart/Return/resubmit;
chưa có HTTP evidence Final Approve thực sự gọi và bị guard từ chối.

| HTTP | Trường hợp |
| --- | --- |
| 200 | Correction/editor/audit cùng commit, ETag mới |
| 400 | JSON/fields/query/strong ETag không hợp lệ |
| 401 | JWT thiếu/sai hoặc authentication denied |
| 403 | Staff permission thiếu hoặc fresh DENY |
| 404 | Version absent hoặc ngoài resource scope |
| 405 / 406 / 415 | Method / Accept / request media type không hỗ trợ |
| 409 | Sai state, thiếu readable snapshot hoặc source/template/content thay đổi |
| 412 | Version/content revision stale |
| 422 | Correction ngoài prose scope hoặc persisted source binding thiếu/không hợp lệ |
| 428 | Thiếu If-Match |
| 500 | Persistence/timeout, không partial mutation |
| 503 | Authority unavailable hoặc fresh scope chưa được hỗ trợ |

Lỗi dùng RFC 9457 application/problem+json, stable code và correlationId.

## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả | Bằng chứng |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS 203 tests, 0 failure/error/skip**, build JAR 14:54:56 UTC+7 | `backend/document-governance-service/target/liv149-s01-v9-verify.log` |
| API-119 suites | **20 tests**: policy 7, API integration 12, restart 1; nằm trong tổng 203 | Surefire/log lượt verify |
| Canonical OpenAPI | **PASS 6 YAML specifications** | openapi-spec-validator |
| Gateway routes | **PASS 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`, kiểm tĩnh |
| Compose | **PASS** staff edit timeout và shared authority overrides | S04 environment trong Compose JSON |
| Gateway → S01/API-039 → S02 → S04 | **BLOCKED** | Chưa có endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường kiểm thử |
| Manager Final Approve HTTP | **Chưa tích hợp** | Consumer API-124 chưa gọi editor guard trên nhánh này |
| FE / remote CI / Owner acceptance | **Chưa có bằng chứng nghiệm thu** | Cần FE acceptance, remote CI và Owner review |

Component tests dùng PostgreSQL/RLS thật, JWT test key và S01 test authority.
Bao phủ correction/readback, UTF-16/surrogate/UTF-8, line endings, protected nodes,
ambiguous/overlap/no-op/full body/new block; payload/type/actor spoof;
missing/stale/context ETag; role/scope/state; fresh DENY/unavailable/malformed;
binding/template/content/state/revision đổi sau ALLOW; audit rollback/forced increment,
concurrent one-winner, multi-role editor guard, Return/resubmit và restart, schema parity.

Collection: [liv149-staff-minor-edits.postman_collection.json](../../tests/postman/liv149-staff-minor-edits.postman_collection.json).
Runner: [test_api119_s01_integration.py](../../scripts/test_api119_s01_integration.py).
Runner dùng harness grants SQL OPERATOR_ATTESTED, chưa hỗ trợ verified binding lifecycle S01 hiện tại.
Điều kiện chạy toàn tuyến: S02 khả dụng, repository connection và grant được cấp/xác minh
qua lifecycle S01, workload credential cho S04.

Kết quả baseline cũ ngày 30/11: **21 runner checks, 35 requests / 142 assertions PASS**;
`target/api119-prepush-integration.json`, `target/liv149-prepush-integration.log`.
Edits qua API-119, quyền/Draft/content/source setup bằng SQL.
Chưa chạy lại Newman trên baseline hiện tại.

## Giới hạn và điều kiện hoàn tất

| Yêu cầu / phần chờ | Hiện trạng / điều kiện |
| --- | --- |
| Minor edit boundary | Prose/range/structure guards đã có; chưa chứng nhận không đổi nghĩa nghiệp vụ. Owner/PO cần nghiệm thu policy/budget |
| Atomic correction/editor/audit | Có PostgreSQL rollback/concurrency/restart coverage; version và content revisions lưu riêng |
| S01 → S02 binding và API-039 | Cần S02 endpoint/authentication/credential reference, repository connection thật, grant ACTIVE/VERIFIED đúng revision và S04 workload credential; kiểm revoke/inactive/unavailable |
| Repository-free fresh | S04 vẫn fail closed; cần S01 contract/evaluation hỗ trợ và coverage quyền API-038 trước khi mở |
| Source currentness | Bảo toàn persisted binding; chưa tích hợp current-SHA validator trong API-119. Không dùng kết quả binding verification thay current-source evidence |
| No Self Final Approval | Guard/editor evidence có component tests; Manager API-124 cần wire guard cùng creator/eligibility rules và HTTP regression |
| Content pipeline / legacy | Cần readable snapshot body/format; ref-only không đủ để correction. Chưa chứng minh authoring/AI/artifact pipeline thật |
| Anchors | Giữ historical sectionRef; anchor revision/current validity/remap chưa thuộc contract correction |
| FE / contract / CI / review | Chờ Owner/consumer nghiệm thu DTO/policy, FE acceptance và remote CI/review theo DoD |

## Nguồn và mức xác thực

| Nguồn | Tác giả / phiên bản / thời gian / nơi đăng | Nội dung áp dụng |
| --- | --- | --- |
| [LIV-149](https://huutiense25.atlassian.net/browse/LIV-149) | Jira; reporter/assignee HAI NGUYEN XUAN; updated 23/11/2026 14:50:01 UTC+7; đọc lại 01/12 | Scope/AC correction, ETag, editor history, No Self Final Approval; In Progress |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | Owner TIỀN HUỲNH PHẠM HỮU; v2/catalog v0.4, 24/10/2026 14:57:37 UTC; Confluence LPKB | API-119, STAFF/STAFF_REVIEW/ETAG |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | Cùng Owner; v3, 19/10/2026 19:10:36 UTC | FR-REV-008, WF-003: giữ stage và ghi editor |
| [REQ-05 State Models](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702785&pageVersion=5) | Cùng Owner; v5, 19/10/2026 18:36:04 UTC | T-DOC-04A, G-DOC-10; source binding/editor history |
| [REQ-03 Business Rules](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=2392387&pageVersion=6) | Cùng Owner; v6, 19/10/2026 18:07:15 UTC | BR-014/BR-047: creator/editor Identity không tự Final Approve |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository snapshot 13/11/2026; Project Owner/Leader sở hữu quyết định | LD-D02–06, D10–12, D17: layer/JPA/Flyway/RLS/DTO, auth/envelope/Problem, test boundaries |
| [S04 OpenAPI](../../contracts/openapi/s04-document.yaml), S01/S04 source | Develop `2efd43e`, nhánh LIV-149 | Correction policy, fresh client, binding, atomic persistence và editor guard |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md) | Repository/local | API-119 ↔ LIV-149 và branch scope |

Tác giả/phiên bản Confluence được xác minh qua Atlassian ngày 01/12/2026.
Tài liệu candidate còn chờ phê duyệt contract; kết quả test được ghi nhận tại môi trường local.
Master Decision giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538`.
