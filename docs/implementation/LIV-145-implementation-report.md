# LIV-145 — API-116 Staff Review Context

Người rà soát và tổng hợp: Codex. Ngày kiểm chứng: **01/12/2026, Asia/Bangkok (UTC+7)**.
Branch: `feature/LIV-145-s04-staff-review-context`.
Đã nhận `origin/develop` tại `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`
bằng merge `5f661e38547912f7c7d2e47737694a4b35f9001d`.
Báo cáo phản ánh implementation và evidence local, chưa xác nhận deploy, remote CI hoặc Jira Done.

## Kết quả và phạm vi

`GET /api/v1/document-versions/{versionId}/review-context` đọc canonical S04 DB,
trả `SuccessResponse<ReviewContextView>`, code `REVIEW_CONTEXT_LOADED`.
GET không ghi version revision, content, decision, receipt hoặc audit.

| Yêu cầu LIV-145 | Triển khai / ranh giới |
| --- | --- |
| Nội dung/version | DocumentVersionView, title/versionNo, content snapshot/format/ref/revision, source target/ref/SHA/config/capturedAt đã lưu. Không chứng nhận SHA vẫn current. |
| Selected template | Đọc template version đã pin, identity/name/type/version, structureRef, formattingRules và publishedAt. Kiểm tenant và scope TENANT/WORKSPACE trước khi trả metadata. |
| Comparison baseline | Cùng tenant/document, versionNo nhỏ hơn candidate, state APPROVED hoặc PUBLISHED; chọn versionNo lớn nhất và content revision mới nhất. Rule này cần Owner/FE review, không tự thành approved selection policy. |
| Evidence | Đọc đúng tenant/version, thứ tự UUID ổn định. `ref` là `document_evidence_id`, không thay bằng URL/label; kèm kind/sourceRef/artifactRef/attachedAt. |
| Submission / round | Receipt có resulting revision lớn nhất; round lớn nhất đã persist, 0 nếu chưa có decision. Không dùng version creation time làm submission time. |
| Optional / missing data | Thiếu ticket không làm core context thất bại. Không có template/baseline/submission trả NULL tương ứng; legacy ref-only trả content/format NULL. |
| Contract | DTO cụ thể, MapStruct, canonical OpenAPI/Springdoc, collection và runner riêng; inventory IN_PROGRESS chờ review. |

Không fetch URL/artifact/source ngoài service trong GET, không tự tính diff,
template conformance hoặc triển khai history endpoint.

## Auth và tích hợp S01 hiện tại

```text
JWT S01 → Gateway verify → S04 verify độc lập
  → StaffReadAccessResolver → S01 API-038
      → S02 xác minh binding repository grants
  → StaffReadPolicy → read-only transaction + tenant RLS
  → kiểm scope resource → content/template/baseline/evidence
  → DTO + SuccessResponse + context ETag
```

JWT được kiểm chữ ký, issuer, audience, expiry và Identity subject.
S04 đọc authority từ API-038, không tin quyền do client tự gửi hoặc grant cũ trong JWT.
Cùng workspace grant phải có `STAFF + DOCUMENT_READ + WORKSPACE_VIEW`;
repository-bound version phải nằm trong repositoryIds của chính grant đó.
Repository-free version vẫn phải thuộc workspace được cấp. Vai trò khác Staff chờ PO chốt.

API-116 không yêu cầu quyền mutation, không gọi fresh API-039, Service JWT issuance
hoặc S02 source validation. API-038 được gọi trước transaction DB;
correlation ID đã validate được chuyển tiếp sang S01.
Mất API-038/malformed response trả 503; thiếu Staff read permission trả 403.
Version absent, khác tenant hoặc ngoài workspace/repository scope trả cùng lỗi 404.
Conditional GET vẫn kiểm quyền/resource trước khi trả 304.

S01 mới trên develop chỉ đưa repository vào access context khi grant đủ điều kiện
và binding S02 ACTIVE đúng tenant/workspace/repository, đúng verified binding revision.
Khi workspace không còn repository hiệu lực, S01 loại DOCUMENT_*;
API-038 có thể trả 200 nhưng không còn DOCUMENT_READ, khiến context trả 403 nếu
không còn grant Staff đủ quyền. Nếu vẫn còn grant đọc khác nhưng resource ngoài scope,
S04 trả 404. Không cấp quyền bù hoặc bỏ scope check khi S02 không xác minh được binding.

S04 có policy đọc repository-free theo workspace; nhưng S01 hiện loại DOCUMENT_READ
khi workspace không có repository grant hiệu lực. Coverage đọc repository-free trong
trường hợp này cần S01/Owner chốt và kiểm chứng thật, không chuyển thành yêu cầu
fresh API-039 cho GET.

## ETag và tính nhất quán

Strong context ETag: `"{versionId}:revision-{revision}:context-{sha256}"`.
SHA-256 tính trên toàn JSON success response; thay content/template/baseline/evidence
hoặc metadata làm representation tag đổi kể cả khi version revision giữ nguyên.
Tag cũ nhận 200/body mới; tag hiện tại có thể nhận 304.

- `If-None-Match: *` trả 304 cho context tồn tại đã qua auth/scope.
  Exact/weak/list conditional comparison có regression; tag revision-only không thay context validator.
- `VersionEtags.require` nhận nguyên tag context và tag revision-only cũ.
  Protected mutation kiểm embedded versionId/revision, không kiểm context digest.
  Version revision cũ bị 412; metadata đổi độc lập không tự thêm điều kiện từ chối mutation.
  Mutation response vẫn dùng tag revision-only.
- Writer thay nội dung phải append content revision và bump parent version revision atomically.
  Consumer truyền ETag như opaque string.
- Service read-only REPEATABLE_READ; content, baseline, evidence và version revision cùng snapshot.
  Tenant context và query timeout transaction-local trên cùng Hibernate connection, RLS không rò qua pool reuse.

Success/304 có ETag, Cache-Control no-store và correlation ID. Lỗi RFC 9457/stable code:
400 UUID/query; 401 JWT; 403 quyền; 404 resource/template scope; 405/406 transport;
500 DB/timeout; 503 authority. Không lộ SQL, upstream body hoặc credential.
Timeout rollback, request sau có thể đọc lại bình thường.

## Persistence và cấu hình

V6 thêm nullable `content_text` và `content_format` MARKDOWN/TEXT vào content revisions;
constraint body/format cùng có hoặc cùng NULL. Không backfill reference-only thành nội dung,
không sửa V1–V5; runtime content revisions giữ append-only. Tổng 6 migration, 13 bảng RLS.
GET không tạo writer/authoring API, không đọc DB hoặc join schema của service khác.

Controller → Service interface/Impl → Spring Data JPA → PostgreSQL; DTO riêng,
MapStruct strict mapping. Auth đọc chung qua StaffReadAccessResolver/StaffReadPolicy.
Gateway GET allowlist và CORS exposed ETag giữ nguyên.

Cấu hình đọc: `S01_READ_ACCESS_CONTEXT_URI`, `S04_READ_ALLOW_INSECURE_HTTP`,
fallback queue/review cũ; timeout `S04_REVIEW_CONTEXT_QUERY_TIMEOUT_MS` default 2000ms.
Compose truyền cả ba cấu hình và giữ explicit false. HTTP là ngoại lệ mạng Compose local;
môi trường triển khai dùng transport policy HTTPS.

Trong đợt đồng bộ, PostgresTestSupport pin cả shared read/fresh transport
`livingdocs.authorization.*` vào test server hiện có, tránh authority từ môi trường
phát triển ảnh hưởng component tests. Không thay production authorization hoặc thêm
S02 fixture để tuyên bố tích hợp live.

## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả | Bằng chứng / ranh giới |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS 136 tests, 0 failure/error/skip**; JAR build thành công 14:10:31 UTC+7 | `backend/document-governance-service/target/liv145-s01-v9-verify.log` |
| Context / shared read policy / mapper | Bao gồm trong lượt verify trên; không cộng XML cũ còn lại từ nhánh khác | ReviewContextApiIntegrationTest, ReviewContextMapperTest, StaffReadPolicyTest |
| Canonical OpenAPI | **PASS 6 YAML specifications** | openapi-spec-validator, kiểm schema tĩnh |
| Gateway routes | **PASS 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`, kiểm tĩnh |
| Compose | **PASS** shared read URI, explicit false và timeout override 750 tới S04 | Render cấu hình JSON, không in secrets, không deploy service |
| Gateway → S01 hiện tại → S02 thật → S04 | **BLOCKED** | Chưa có endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường chạy này |
| FE / remote CI / Owner acceptance | **NOT RUN / chưa nghiệm thu trong đợt này** | Local component PASS không thay các gate này |

Component tests dùng PostgreSQL/RLS thật, JWT ký bằng test key và authority/source
test adapters được ghi nhãn. Bao phủ scope trước dữ liệu, wrong tenant/workspace/repository,
template ngoài scope, missing resource, JWT/upstream errors, legacy NULL/body-format constraints,
baseline selection, conditional revocation, timeout/recovery, pool reuse và ETag → Decision.
Sáu biến thể context đổi giữ candidate revision gồm title, template name/rules,
baseline content, evidence và candidate content; wildcard cũng có regression.
Component evidence không chứng minh S01/S02/FE thật.

Collection: [liv145-review-context.postman_collection.json](../../tests/postman/liv145-review-context.postman_collection.json).
Runner: [test_api116_s01_integration.py](../../scripts/test_api116_s01_integration.py).
Runner tái sử dụng setup grants SQL của harness queue với OPERATOR_ATTESTED,
chưa đáp ứng verified binding lifecycle S01 hiện tại. Không chạy lại để tuyên bố
integration PASS khi chưa có S02 thật. Cần grant qua lifecycle hợp lệ rồi chạy lại collection.

Bằng chứng lịch sử 27/11: `target/api116-s01-integration.json` và
`target/liv145-etag-final-integration.log` ghi 13 runner checks,
23 requests / 67 assertions trên Gateway/S01/S04 baseline lúc đó.
Content/template/baseline/evidence/grants dùng SQL setup;
không dùng kết quả này xác nhận S01 hiện tại, S02 thật hoặc authoring E2E.

## Giới hạn và điều kiện hoàn tất

| Phần chờ | Tác động / điều kiện tích hợp |
| --- | --- |
| S01 → S02 binding thật | Cần endpoint, service authentication/credential reference, repository connection thật và grant ACTIVE/VERIFIED đúng revision; kiểm cả revoke/inactive/unavailable. GET không cần thêm fresh/source adapter trực tiếp. |
| Quyền repository-free | Cần coverage DOCUMENT_READ của S01 khi workspace không có repository hiệu lực; S04 không tự cấp quyền bù. |
| Content writers / legacy | Writer S04 cần cung cấp snapshot body/format, append revision và bump version atomically. Legacy ref-only giữ NULL; chưa có authoring-endpoint integration/backfill trong task đọc. |
| Source file/entity, commit/diff | S02/S03 cung cấp artifact/evidence qua contract, S04 giữ canonical refs/binding. Chưa kiểm chứng nhận dữ liệu thật hoặc tải raw source/diff; refs trong DB không chứng minh tích hợp nguồn. |
| Template structure / conformance | Context trả selected version/rules trong DB; chưa đọc artifact ngoài hoặc tự xác nhận conformance PASS. |
| Baseline / comparison | Baseline policy/DTO chờ Owner/FE review; chưa có diff computation hoặc comparison UI acceptance. |
| Protected mutation dùng ETag | Có component regression parser cũ/mới và stale revision. Toàn tuyến mutation cần S01/S02 và source adapter của chính mutation; context GET không chứng minh PASS đã tích hợp source validation. |
| Vai trò đọc khác Staff | Developer/Manager/Technical Lead chờ PO; giữ Staff read policy hiện hành. |
| Ticket / history | Ticket optional, không gọi provider trong GET. Context chỉ đọc persisted round; history endpoint là capability riêng. |
| FE / CI / review | Chờ consumer/Owner chốt contract, FE acceptance và remote CI/review theo DoD. Local PASS không làm Jira/Story Done. |

## Nguồn và mức xác thực

| Nguồn | Tác giả / phiên bản / nơi đăng | Xác thực và giới hạn |
| --- | --- | --- |
| [LIV-145](https://huutiense25.atlassian.net/browse/LIV-145) | Jira; reporter/assignee HAI NGUYEN XUAN; updated 27/11/2026 07:01:30 UTC+7 | Đọc lại qua Atlassian 01/12; scope/AC, In Progress; không chứng minh runtime/DTO approval. |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Owner TIỀN HUỲNH PHẠM HỮU; Confluence v2/catalog v0.4, 24/10/2026 14:57:37 UTC | Xác minh author/version 01/12; API-116/path/STAFF_SCOPE; field-level contract vẫn cần review. |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801) | Cùng Owner; Confluence v3, 19/10/2026 19:10:36 UTC | Xác minh bản Owner 01/12; FR-REV-003–006: source evidence, history trace, comparison baseline, template/source verification. Candidate status không tự thành nghiệm thu. |
| [REQ-02 RBAC](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3670017) | Cùng Owner; Confluence v6, 19/10/2026 18:05:36 UTC | Xác minh bản Owner 01/12; read-role khác Staff cần chốt cùng catalog. |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository, snapshot 13/11/2026; Project Owner/Leader sở hữu quyết định | Đối chiếu LD-D02–06, D10–12, D17: layered/JPA/Flyway/RLS/DTO, auth/envelope và evidence. Giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538`. |
| S01/S04 source | Develop `2efd43e`, merge `5f661e3`; S01 AccessContextServiceImpl, S04 read resolver/policy, context service và VersionEtags | Bằng chứng implementation; không thay runtime cross-service evidence. |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md) | Repository; Flow 1 là tài liệu tổng hợp/mapping công việc | API-116 ↔ LIV-145; không dùng mapping hoặc inventory candidate làm bằng chứng runtime. |

Chỉ dùng các phiên bản Confluence do Owner nêu trên công bố để đối chiếu.
Metadata/provenance đã kiểm tra qua Atlassian; chưa có căn cứ xác nhận mọi candidate
đã được phê duyệt độc lập. Evidence runtime do Codex chạy local, chưa thay QA/Owner acceptance.
