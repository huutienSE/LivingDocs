# LIV-144–149 — Tích hợp Staff Review APIs

Kiểm chứng local ngày **04/12/2026, Asia/Bangkok (UTC+7)**.
Nhánh gộp: `feature/LIV-144-s04-staff-review-queue`, source baseline `324729b`.
Phạm vi: **API-115, 116, 117, 118, 119, 121**. **API-120 bị loại khỏi đợt triển khai/test này**:
không sửa endpoint, không gọi PASS/Return và không tạo decision để thay thế bằng chứng.
Báo cáo chung được cập nhật tại file này; số liệu chi tiết ở [evidence tích hợp chung](staff-review-integration-evidence.json).


## Báo cáo và evidence theo nghiệp vụ

| Task / API | Báo cáo | Evidence |
| --- | --- | --- |
| LIV-144 / API-115 | [Staff Review Queue](LIV-144-staff-review-queue-implementation.md) | [LIV-144-test-evidence.json](LIV-144-test-evidence.json) |
| LIV-145 / API-116 | [Staff Review Context](LIV-145-staff-review-context-implementation.md) | [LIV-145-test-evidence.json](LIV-145-test-evidence.json) |
| LIV-146 / API-121 | [Review History](LIV-146-review-history-implementation.md) | [LIV-146-test-evidence.json](LIV-146-test-evidence.json) |
| LIV-147 / API-117 | [Read Review Comments](LIV-147-review-comments-read-implementation.md) | [LIV-147-test-evidence.json](LIV-147-test-evidence.json) |
| LIV-148 / API-118 | [Create Review Comment](LIV-148-review-comments-create-implementation.md) | [LIV-148-test-evidence.json](LIV-148-test-evidence.json) |
| LIV-149 / API-119 | [Staff Minor Edit and Editor History](LIV-149-staff-minor-edits-implementation.md) | [LIV-149-test-evidence.json](LIV-149-test-evidence.json) |

Trace tích hợp giữ nguyên 332 checks, 281 runner requests và Newman 13 requests / 59 assertions.
Số liệu từng API được lọc từ trace đó; prerequisite và shared assertions không gán hết cho LIV-144.

## Phạm vi đã nối và chạy thật

```text
S01 Login/quyền thật + S02 repository binding/source thật
  → API-100/105 tạo đầu vào → API-113 Submit
  → API-115 Queue → API-116 Context và ETag
  → API-118 thêm feedback → API-117 đọc lại
  → API-119 minor edit bằng ETag Context → API-116 đọc snapshot mới
  → API-121 đọc timeline và editor attribution
```

API-100/105/113 chỉ là bước chuẩn bị đầu vào, không được tính thành triển khai của sáu API Staff.
Document/Draft/content/evidence được tạo qua API; không SQL seed candidate, cấp role hoặc đặt grant VERIFIED.
SQL chỉ đọc DB kiểm chứng và giữ lock tạm thời để ép lỗi; không INSERT/UPDATE dữ liệu nghiệp vụ bằng SQL.

| Task / API | Kết quả tích hợp live |
| --- | --- |
| LIV-144 / API-115 Queue | Candidate Submit xuất hiện, Draft chưa Submit vắng mặt. Scope trước pagination/count; 8 tổ hợp sort/direction ổn định; filter rỗng, page rỗng, budget/query lỗi và read-only đạt assertion |
| LIV-145 / API-116 Context | Nội dung/evidence/submission từ dữ liệu thật; strong ETag; conditional GET strong/weak/wildcard trả 304. ETag dùng được cho minor edit; sau edit representation/ETag đổi, validator cũ trả 200 với nội dung mới |
| LIV-146 / API-121 History | Timeline Submit, comment audit, content revision và minor edit có actor/time; pagination ổn định, không trùng/mất bản ghi. State/revision đọc lại đúng sau edit/restart |
| LIV-147 / API-117 Read comments | Đọc chính xác output API-118 theo version/section/actor/time; phân trang ổn định và danh sách rỗng. Version khác không lộ comment; sau edit/restart vẫn giữ sectionRef lịch sử |
| LIV-148 / API-118 Add comment | Feedback và audit ghi atomic; actor/time từ server; không đổi state/stage/revision/content. Hai request đồng thời lưu hai comment riêng; không gán nghĩa workflow transition hoặc bảo đảm idempotency |
| LIV-149 / API-119 Minor edit | Fresh quyền Staff qua S01 thật, dùng ETag Context và base content revision; sửa prose đúng phạm vi, append content/editor/audit, tăng revision và giữ source/template binding/STAFF_REVIEW. Hai edit cùng ETag chỉ một commit, một 412 |

`sectionRef` là tham chiếu opaque được lưu nguyên trạng, không chứng nhận anchor còn tồn tại và không remap tự động.
Correction dùng offset UTF-16, expected text duy nhất; không sửa heading/code/markup hoặc thay toàn candidate.
Phạm vi prose correction hiện tại không phải bộ phân loại thay đổi ngữ nghĩa nghiệp vụ.

## Auth và dữ liệu canonical

Gateway/S04 xác minh JWT thật; S04 lấy API-038 trước transaction và áp quyền/scope tại service.
S01 dùng binding S02 hiện hành để tính quyền repository, không dùng role header do client cung cấp.

| Operation | Policy hiện hành |
| --- | --- |
| Queue / Context | STAFF + DOCUMENT_READ + WORKSPACE_VIEW trong cùng workspace/repository grant; vai trò bổ sung chưa tự mở |
| Read comments / History | DOCUMENT_READ + WORKSPACE_VIEW theo document scope; Developer có quyền đọc hợp lệ được phép, không ép Staff-only |
| Add comment | STAFF + DOCUMENT_STAFF_REVIEW trong đúng scope, state IN_REVIEW/STAFF_REVIEW; feedback-only, không tự thêm fresh mutation khác |
| Minor edit | STAFF + DOCUMENT_STAFF_REVIEW; API-038 rồi API-039 fresh, kiểm lại state/revision/content/source/template trước ghi atomic |

GET dùng transaction read-only/canonical S04, tenant RLS và query budget; không đọc chéo schema S03.
Comment/content/editor/audit được đối chiếu trực tiếp với DB trước/sau; mọi version test có **0 decisions**.
Fresh quyền và source currentness là hai việc khác nhau: minor edit kiểm quyền và giữ captured binding;
không có lời gọi S02 source validation trong sáu endpoint này.
Tài khoản revoke test riêng được tạo/invite/assign role qua S01, grant request/verify qua S01→S02 thật.
Role và repository grant đã revoke, kiểm tra JWT cũ bị từ chối, rồi khôi phục/verify lại bằng API;
không thay quyền tài khoản B/C. Revoke ở ranh giới request không chứng minh atomic revoke xuyên service tại commit.

## Kết quả test và evidence

| Kiểm chứng | Kết quả |
| --- | --- |
| S04 regression sau merge | **255 tests PASS**, 0 failure/error/skip; build JAR thành công 14:37:52 UTC+7. Là component/unit/contract/PostgreSQL suite, không gọi đây là S01/S02 live |
| Runner live và phần bổ sung | **332 checks PASS**; 281 HTTP requests được ghi nhận, gồm 44 prerequisite và 237 requests vào sáu API. Có các aggregate checks; không gọi đây là 332 test case độc lập |
| Newman sáu API | **13 requests / 59 assertions PASS**, không pending/failed; chạy trên input thật riêng, có tạo comment và minor edit |
| HTTP/security negatives | Thiếu/sai JWT; no-tenant/không effective repo; revoke role và revoke grant; giả role/scope header; UUID/query/body lỗi; media 406/415; direct S04 method 405; stale/missing/weak/wrong-version ETag; correction vượt phạm vi |
| Tính nhất quán | Denied reads/writes không mutate DB; comment không tăng revision; edit tăng đúng một revision/content/audit; concurrency đúng 200/412 và hai comment riêng; dữ liệu không trộn giữa các version |
| S01 outage | Cả sáu API trả **503 AUTHORIZATION_UNAVAILABLE**, Problem hợp lệ, DB không đổi; phục hồi đọc lại được |
| S02 outage | Cả sáu API trả **403 REVIEW_FORBIDDEN** do S01 bỏ effective repository permissions, DB không đổi. Đây không phải S04 gọi S02 source validation; sau phục hồi quyền đọc trở lại |
| DB failure/recovery | Lock tạm thời ép GET timeout trả sanitized 500. Chặn ghi audit làm comment/edit rollback cả phần đã ghi trước đó; sau nhả lock retry commit một lần |
| Restart S04 | Context/comments/history và editor/content/audit giữ nguyên sau restart; các dependency được khôi phục chạy lại |
| Static contracts/routes | 6 OpenAPI YAML PASS; Gateway 128 catalogued APIs / 104 exact routes / 26 groups PASS; sáu method/path đúng, minor edit là PATCH |

Springdoc exposure đang tắt trên runtime local (`S04_OPENAPI_ENABLED` chưa đặt, mặc định false);
request tài liệu có JWT trả 403. Shape Springdoc có component coverage, không được ghi là live Swagger PASS.

Lượt chính và lượt bổ sung dùng cùng ba version tạo qua API, không thay bằng SQL fixtures:

| Version | DB cuối lượt |
| --- | --- |
| `07fd77b4-e200-4d22-9825-b9dbe48e63bf` | STAFF_REVIEW/revision 4; 6 comments, 4 content revisions, 12 document audits, 0 decisions |
| `82c12600-3dc4-4341-889e-ab3d13c68f5f` | Input Newman: STAFF_REVIEW/revision 2; 1 comment, 2 content revisions, 5 document audits, 0 decisions |
| `d729e462-2202-4fd9-b5bf-ebe423c01b67` | Draft negative: revision 0; 0 comments, 1 content revision, 2 document audits, 0 decisions |

Audit count gồm cả document creation. JAR SHA256 runtime:
`2064a571719f9f8f12dd68156603f48ba13f8a56ca057b3d8ea4d3bcfd499e93`.
Gateway/S01/S02/S04 dùng image hiện có, riêng S04 build từ JAR sau merge;
mỗi app giữ **0.5 CPU / 512 MiB**, TLS dùng trusted CA, không tắt certificate validation.

## Blocker, giới hạn và phần chưa nghiệm thu

| Phần | API / service liên quan | Thiếu gì và tác động |
| --- | --- | --- |
| No Self Final Approval live | API-119 → S04 API-124 `POST /api/v1/document-versions/{versionId}/manager-decisions` | Contract hiện PLANNED, runtime chưa có handler Manager. Đã chứng minh editor history bền vững, **chưa thể nghiệm thu AC Manager từ chối chính editor qua API thật**; không tuyên bố toàn bộ AC LIV-149 Done |
| Severity thật | API-115 ← S03 | Chưa có transport producer/read/event và mapping đúng candidate/version/source. Giữ NULL; positive severity mới có component coverage. Không chặn queue của tài liệu thủ công |
| Template / approved baseline có dữ liệu | API-116; S04 metadata/lifecycle | Input thật đợt này không có template và baseline APPROVED/PUBLISHED được tạo qua luồng hỗ trợ. Context nullable đã test live; dữ liệu có giá trị mới có component coverage |
| File/entity/diff evidence chi tiết | API-116 đọc evidence do flow đầu vào cung cấp | API-105 hiện tạo commit-level source reference; live đã xác minh binding/SHA/evidence UUID, chưa có artifact file/entity/diff thật để hiển thị. Cần producer dữ liệu/mapping S02/S03 tương ứng; không lấy URN/URL làm nội dung nguồn hoặc dựng evidence thay thế |
| Cross-tenant/repository candidate live | Resource APIs và S01/S02 scope | Chưa có candidate thật thứ hai với tenant/repository/binding/grants độc lập. RLS/pool isolation có component coverage; live đã có scope filter, UUID inaccessible, cross-version separation và revoke thật; không gọi các case đó là full cross-tenant dataset |
| Repository-free | Authoring/fresh S01 và S04 | Đầu vào/fresh DOCUMENT_* hiện yêu cầu repository. Không giả kết quả hoặc dùng thiếu repository làm blocker chung của luồng có repo |
| Gateway envelope | Gateway → sáu API | Missing/invalid JWT trả 401 nhưng thiếu Problem body; direct S04 đúng. Preflight cold Gateway từng 500 do JWKS timeout **2000ms**, probe độc lập sau trả 200. Đây là lỗi/risk Gateway chưa sửa trong scope này |
| Readiness sau S02 recovery | S01→S02 binding | Có probe 403 rồi 200 trong 2921ms sau S02 health UP. Không suy ra SLA hay mọi môi trường đều lỗi; health chưa chứng minh effective permission đã sẵn sàng |
| FE, load/SLA, CI/review | Consumer và quy trình bàn giao | Không có bằng chứng FE/load hoặc remote CI cho thay đổi mới chưa push; local PASS không thay Owner/QA/reviewer acceptance |

Kết luận: sáu endpoint đã được nối và kiểm chứng live trên luồng Draft thủ công, cùng negative/failure/recovery nêu trên.
Các mục chưa có dữ liệu/handler/giao tiếp được tách rõ, không dùng fixture để tuyên bố hoàn tất.
Các transition quyết định review và nghiệm thu protected action ngoài phạm vi không được tính vào kết quả này.

## Chạy lại và phạm vi thay đổi

[Runner](../../scripts/test_staff_review_live_integration.py) và
[collection](../../tests/postman/staff-review-live-integration.postman_collection.json):

```powershell
python scripts/test_staff_review_live_integration.py --environment <PRIVATE.environment.json> --ca-file <trusted-ca.crt> --output backend/document-governance-service/target/staff-live.json --operational-faults --provision-revocation-actor --newman
```

Private environment phải trỏ đúng runtime local, collection/repository thật và credential references.
Flag operational-faults tạm dừng S01/S02, giữ DB locks và restart S04; runner dùng finally để khôi phục.
Không chạy các phép thử này trên môi trường dùng chung ngoài phạm vi đã cho phép.
Credentials/backup/raw Newman reports ở ngoài Git hoặc thư mục tạm; evidence công bố không chứa password/JWT/private key.

Production Java/OpenAPI không đổi trong đợt tích hợp này: các endpoint đã có trên nhánh gộp;
phần bổ sung là runtime verification, reusable runner/collection và report/evidence.
Không sửa Master Decision, thêm migration, phát hành API/event mới hoặc push trong đợt này.

## Nguồn và mức xác thực

- Jira [LIV-144](https://huutiense25.atlassian.net/browse/LIV-144),
  [LIV-145](https://huutiense25.atlassian.net/browse/LIV-145),
  [LIV-146](https://huutiense25.atlassian.net/browse/LIV-146),
  [LIV-147](https://huutiense25.atlassian.net/browse/LIV-147),
  [LIV-148](https://huutiense25.atlassian.net/browse/LIV-148),
  [LIV-149](https://huutiense25.atlassian.net/browse/LIV-149): đọc lại ngày 04/12 qua Atlassian,
  trạng thái In Progress; AC do Project Owner công bố, không thay bằng chứng runtime.
- [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) historical v2,
  TIỀN HUỲNH PHẠM HỮU, 24/10/2026 14:57:37 UTC;
  [SRS](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801) historical v3, cùng Owner,
  19/10/2026 19:10:36 UTC; [RBAC](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3670017)
  v6, cùng Owner, 19/10/2026 18:05:36 UTC: đã đọc nội dung/metadata bản Owner; candidate chưa tự thành field-level approval.
- [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md),
  snapshot repo 13/11/2026, Project Owner/Leader; đối chiếu LD-D02–06/D10–12/D17,
  giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538`.
- [Gitflow](../gitflow.md), [Flow 1](flow1/README.md), source/OpenAPI/Flyway ở commit `324729b`,
  log/HTTP assertions/DB readback và artifact hashes trong evidence: có thể truy vết implementation và local execution;
  không đồng nghĩa remote CI, contract acceptance hay toàn Story đã nghiệm thu.

