# LIV-186 — Triển khai nền tảng C2 và bằng chứng kiểm chứng

Ngày: 07/12/2026 (Asia/Saigon). Nhánh: `feature/LIV-186-c2-completion`. Mốc diff: `1693777` (PR #61 đã merge). Trạng thái: **đã triển khai sáu slice, chưa đủ điều kiện nghiệm thu LIV-186**.

Nguồn chuẩn: [Decision Freeze F1–F4](../ai-agent/LIV-186-C2-Decision-Freeze-2026-12-07.md), [kế hoạch slice](../ai-agent/LIV-186-C2-Vertical-Slice-Implementation-Plan-2026-12-07.md), baseline `C:\Users\admin\Downloads\LIV-186-C2-FINAL-DECISION-AND-IMPLEMENTATION-BASELINE.md`. [Gap matrix](LIV-186-C2-Completion-Gap-Matrix-2026-12-07.md) giữ audit ban đầu và trạng thái sau triển khai.

## Kiến trúc và trách nhiệm đã triển khai

```mermaid
sequenceDiagram
    participant S03 as S03 typed adapter
    participant S01 as S01 quyền hiện hành
    participant S02 as S02 nguồn và generation
    participant S04 as S04 mapping và provenance
    S03->>S01: Token mới đúng workload/scope cho mỗi authority request
    S01->>S02: Đọc binding hiện hành
    S01->>S01: Kiểm grant, membership, identity trong tenant transaction
    S01-->>S03: JWT ngắn hạn hoặc từ chối
    S03->>S02: API-069 pinned snapshot
    loop Hết manifest pages và các blob cần thiết
        S03->>S02: API-071 snapshot/generation/config + exact blob SHA
        S02-->>S03: Coverage, pagination, blob outcomes
    end
    loop Hết path batches và mọi trang mapping
        S03->>S04: API-171 lookup ≤100 paths
        S04-->>S03: Batch coverage + fingerprint + exact versions
    end
    S03->>S04: Recheck version coverage/fingerprint
    S03->>S02: Recheck source occurrence/config
    S03-->>S03: Typed read-only assessment
    Note over S03: Chưa có durable job/caller để ghi kết quả dưới fence
```

S01 sở hữu quyền; S02 sở hữu GitHub facts và target generation; S04 sở hữu mapping/version/content governance; S03 chỉ phối hợp bằng HTTP. Không truy cập DB chéo service, không tạo AnalysisJob khác và không kéo nhánh LIV-127/AST vào nền hiện tại.

| Slice | File chính (tương đối repository) | Hành vi |
|---|---|---|
| 1 | `backend/identity-organization-service/.../ServiceTokenServiceImpl.java`, `ServiceJwtIssuer.java` | Kiểm binding hiện hành và ít nhất một grant ACTIVE/VERIFIED đúng revision, membership/identity hiện hành. Cấp JWT đúng audience/operation/method/path/tenant/workspace/connection; có revision claims. |
| 2 | `backend/repository-integration-service/.../JpaSourceObservationStore.java`, `GitHubSourceClient.java`, `SourceResolveServiceImpl.java` | PR giữ riêng base/head/merge-base/fork refs; fingerprint đầy đủ; `source_revision` là generation duy nhất, CAS dùng `observation_version`; ABSENT có generation. |
| 3 | S02 `SourceContentServiceImpl.java`, `SourceContentHttpRequest.java`, `SourceHttpMapper.java` | Manifest sắp thứ tự ổn định, trang có total/hasMore; yêu cầu pin generation/config/fingerprint/base/head; inspect blob từ pinned commit và đọc bằng exact OID. Fence cuối kiểm cả binding active/allowed và config vừa đọc. |
| 4 | `backend/document-governance-service/.../DocumentSourceLinkServiceImpl.java`, `DocumentSourceLinkRepository.java` | Mapping và assessment gắn exact Draft; giữ lịch sử version; enumerate active workflow/Published, loại rejected/superseded; API-171 không phát COMPLETE_EMPTY. |
| 5 | S04 `ContentHash.java`, `RevisionAttribution.java`, `ContentProvenanceGuard.java`, `DocumentContentRevisionEntity.java` và ba human write services | Append-only revision, origin/actor/initiator/evidence/predecessor riêng, F3 hash dùng chung, giữ mixed history; provenance guards trước review/approval, contributor history và exact approval revision/hash. |
| 6 | `backend/source-intelligence-service/.../C2SnapshotClient.java`, `C2RequestMapper.java`, `SourceMappingServiceImpl.java` | Typed adapter, token mới mỗi request, correlation ID, đọc hết trang/lô, đối chiếu source/mapping identity, revalidate read-only; outcome COMPLETE_MATCHES/COMPLETE_EMPTY/INCONCLUSIVE/STALE/DENIED/UNAVAILABLE. |

Tiền tố Java: S01 `src/main/java/com/livingdocs/identity/`; S02 `src/main/java/com/livingdocs/`; S04 `src/main/java/com/livingdocs/document/`; S03 `src/main/java/com/livingdocs/analysis/`. Tất cả nằm dưới module tương ứng trong bảng.

## Hợp đồng API và lỗi

| API | Thay đổi hợp đồng/runtime | Fail closed |
|---|---|---|
| S01 service-tokens | Fresh applicable grants/binding trước issuance; JWT tối đa 60s; source resolve/validate/content và document-mapping lookup | Không có grant/binding xác minh được thì không phát token; không fallback human JWT. |
| API-069/070 | Snapshot expose sourceRevision = targetGeneration, targetState, base/head/merge-base repository/ref facts, fingerprint | CAS/config/authority mismatch không phát bằng chứng hiện hành. API-069 ABSENT trả snapshot có generation, không có head. API-070 không xác nhận ABSENT. |
| API-071 | Request bắt buộc base/head, generation/config/fingerprint; FILE có expected blob SHA. Response có manifest pagination và explicit blob availability | Sai pin trả `409 STALE_SHA`, sai request/blob expectation trả `400 INVALID_REQUEST`; provider/dependency failure không biến thành no-impact. |
| API-103/170/171 | Mapping request có exact version + completeness; lookup status COMPLETE/PARTIAL là coverage của batch; response có evaluated/incomplete version counts và mapping fingerprint | Version thiếu assessment là INCOMPLETE; không backfill COMPLETE từ zero rows. Scope/version/state sai bị từ chối. |
| S04 detail/history/approval | Expose versionOrigin, revision provenance và exact approved revision/hash/algorithm | `409 PROVENANCE_INCOMPLETE`; `403 SELF_APPROVAL_FORBIDDEN`; approved/non-editable content không được ghi thêm bằng các đường edit hiện hành. |

Static OpenAPI đã sửa: `contracts/openapi/s01-identity.yaml`, `s02-repository.yaml`, `s04-document.yaml`; DTO/runtime HTTP được kiểm bằng các integration tests của module. JSON success tiếp tục `code/message/data`; lỗi giữ Problem contract. C1 RepositorySourceChanged v1 và API-127 không đổi.

## Persistence, migration và tính tương thích

| Migration mới | Nội dung và kiểm chứng |
|---|---|
| S02 V7 | Chuyển generation bằng max hai counter từng công bố; bump observation_version nếu cần; target_generation thành generated alias. Bổ sung head ref, merge-base và fingerprint. Regression upgrade nhiều tenant với FORCE RLS đã tái hiện lỗi mất max, sửa bằng NO FORCE tạm trong transactional migration rồi bật FORCE lại. |
| S04 V12 | Assessment per exact version, uniqueness mapping gồm version, RLS/privileges và trigger Draft/current scope; giữ lịch sử links. |
| S04 V13 | Immutable revision provenance/hash/lineage, approval exact revision/hash, history view. Legacy thiếu chứng cứ giữ UNVERIFIED/no hash; không tạo actor hay canonical hash giả. Runtime role không UPDATE/DELETE revision; trigger bổ sung chặn mutation. |
| S04 V14 | Trigger từ chối runtime rewrite initial version origin, kể cả khi table còn quyền UPDATE cho các field workflow khác. |

Không sửa migration V1–V6 S02 hay V1–V11 S04 đã có ở baseline. V7 feature mới được sửa trước phát hành sau regression; không dùng Flyway repair để che checksum trên DB triển khai. Nếu áp dụng lên DB đã nhận một bản V7 feature khác, cần kế hoạch migration riêng; không chạy repair tự động.

Kiểm tra PostgreSQL 17 thật trên lab riêng: S02 **7 migrations / 11 RLS-enabled tables**; S04 **14 / 17**. `source_target_heads` vẫn có row security và FORCE RLS sau migration. Không phải tất cả bảng đều FORCE RLS: lab có 2 bảng FORCE mỗi schema; runtime app vẫn chịu policy/role theo cấu trúc hiện có. CI matrix đã cập nhật cùng số liệu. Upgrade/tenant/CAS tests dùng PostgreSQL, không dùng H2 thay thế.

Deployment phải phối hợp caller API-071/API-171 với contract mới: request cũ thiếu pins/version assessment bị từ chối; missing legacy assessment/provenance sẽ fail closed. Không tự backfill provenance từ tên/email/credential. Chưa có section catalog đáng tin cậy nên mapping trả document-level (`sectionRef=null`).

## Content integrity và approval

F3 frame: ASCII `LD-CONTENT-v1` + NUL + uint32 big-endian độ dài UTF-8 format + format + uint64 big-endian độ dài UTF-8 content + exact content. Từ chối surrogate Unicode không hợp lệ; không trim, normalize hay đổi line ending. Algorithm lưu `LD-CONTENT-v1/SHA-256`, digest lowercase.

Independent golden vector TEXT/hello: `8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855`. Test thêm khác format, LF/CRLF, whitespace, Unicode và missing inputs. Git blob SHA luôn là trường khác. Draft creation/edit/Staff minor edit cùng gọi attributed revision factory và module hash này.

```mermaid
flowchart TD
    A[Tạo hoặc sửa nội dung được phép] --> B[Xác định origin, actor và human initiator]
    B --> C[Tính F3 hash trên exact stored content]
    C --> D[Append revision, nối predecessor]
    D --> E[Giữ nguyên initial version origin và mọi revision cũ]
    E --> F[Submit hoặc Staff PASS: kiểm toàn lineage/provenance]
    F --> G[Final Approval: kiểm lại provenance và toàn contributor history]
    G --> H[Lưu exact version, content revision, hash và algorithm]
```

AI/external/system attribution có model kiểm minimum references; nguồn bằng chứng vẫn thuộc S05/S02/S01. Ba runtime content writers hiện tại đều là human. Model và controlled DB fixtures chưa phải ingress AI/import được nghiệm thu. Unknown external principal không tự thành LivingDocs Identity; khi ambiguity chưa giải quyết, Final Approval bị chặn. API-127/Publish recheck thuộc LIV-123.

## Kiểm thử và bằng chứng local

Thực hiện lần đầu sau khi đã viết đủ sáu slice; sửa nguyên nhân rồi chỉ chạy lại các nhóm bị ảnh hưởng. Dùng Maven Wrapper, Temurin **21.0.13**, PostgreSQL **17**. Lần thử bằng Java mặc định 25 lỗi Lombok; đã chạy lại bằng runtime 21 của repo, không mở rộng hỗ trợ Java 25 trong task này.

Số cuối lấy từ Surefire XML từng class sau các lượt rerun; không cộng lặp test chạy lại. Các failure ban đầu đã được thay bằng kết quả GREEN tương ứng, không coi log RED là PASS.

| Module | Tests | Failures/errors | Skipped | Phạm vi |
|---|---:|---:|---:|---|
| S01 identity-organization | 65 | 0 / 0 | 0 | HTTP authorization, fresh grant/binding, tenant DB và scope |
| S02 repository-integration | 292 | 0 / 0 | 2 | HTTP snapshot/content, provider adapter fault injection, PostgreSQL migration/RLS/CAS |
| S03 source-intelligence | 14 | 0 / 0 | 0 | Typed HTTP adapter với controlled authorities + context smoke |
| S04 document-governance | 365 | 0 / 0 | 0 | HTTP mapping/content/review/approval, PostgreSQL RLS/migration/immutable guards |
| Tổng | 736 | 0 / 0 | 2 | 734 test thực thi đạt; 2 GitHub live tests không chạy do thiếu credentials |

Log local nằm dưới `target/` (không commit): S01 `liv186-authorization-retest.log`; S02 `liv186-upgrade-retest.log`, `liv186-persistence-retest.log`, `liv186-content-review-retest.log`; S03 `liv186-review-retest.log`; S04 `liv186-affected-retest.log`, `liv186-approval-review-retest.log`. Các suite còn lại có Surefire reports của lượt full cuối sau implementation.

Regression có bằng chứng RED→GREEN: generation upgrade dưới FORCE RLS (expected7/actual3 trước sửa), runtime rewrite version origin, propagation correlation ID (null trước sửa), config đổi sau final source resolve (HTTP200 COMPLETE trước sửa, nay409). S02 review rerun 68 tests PASS; S04 manager 13 PASS; S03 toàn module 14 PASS.

OpenAPI validator theo version pin CI: cả 6 YAML PASS. Gateway catalog validator PASS (130 APIs, 105 exact method/path entries, 27 groups). LIV-151 static contract validator PASS, controlled fixtures; real E2E vẫn NOT RUN. `git diff --check` PASS.

**Giới hạn bằng chứng:** test HTTP của từng service dùng authorities/provider có kiểm soát; không phải luồng real-stack S01→S02→S03→S04 hoặc GitHub thật. Hai GitHub live tests SKIPPED. Không có credentials staging/approved fixture cho real-provider test. Remote CI/PR không được suy diễn từ local PASS; trạng thái Git/CI được ghi ở phần bàn giao cuối.

## Standards

Review độc lập fresh context trên diff từ `1693777`, sau tests, đối chiếu Master Decisions, Backend Standards v3 và Amendment. Bốn nhóm phát hiện bắt buộc đã sửa: correlation propagation; manual multi-field DTO mapping; generic provenance business exception; content response DTO còn record. Rà lại generated mappings không phát hiện regression quan trọng.

Hai nhận định không chặn còn giữ: coverage repository trả native `Object[]` qua service; PR facts validation trùng ở resolve/validate. Chưa mở rộng refactor hai vùng này vì không ảnh hưởng kết quả kiểm chứng hiện tại. Đây là mùi mã, không ghi thành vi phạm bắt buộc.

## Spec

Review độc lập fresh context phát hiện một bug runtime đã sửa: final content fence dùng config cũ thay vì current TargetContext; regression HTTP config/inactive/untracked đã GREEN sau `cbf73b3`.

Ba nhóm còn chặn nghiệm thu: fresh execution authorization tại S02/S04 chưa có protocol được duyệt; S03 thiếu durable job/caller/fence và real-stack evidence; AI/import thiếu ingress/producer contract. Không phát hiện mở rộng phạm vi đáng kể. Tổng review: Standards 4 nhóm bắt buộc đã sửa + 2 smells không chặn; Spec 1 bug đã sửa + 3 nhóm blocker/phụ thuộc.

## Checklist AC-01–AC-38

`PASS-C` = đã chứng minh trong phạm vi component/public HTTP seam + PostgreSQL hoặc kiểm logic thuần; không thay real-stack acceptance. `PARTIAL` = có mã/bằng chứng nhưng còn điều kiện chưa chứng minh. `BLOCKED` = cần contract/dependency có thẩm quyền. `DOWNSTREAM` = thuộc LIV-123 theo F4.

| AC | Trạng thái | Bằng chứng hoặc điều kiện còn thiếu |
|---|---|---|
| 01 | PASS-C | SourceHttpTests lifecycle + persistence: stable pinned snapshot identity. |
| 02 | PASS-C | PR HTTP/provider tests giữ base/head/merge-base/fork refs riêng. |
| 03 | PARTIAL | PR compare merge-base→head; branch dùng pinned base→head khi base là ancestor. Divergent branch chưa có exact tree diff, trả PARTIAL. |
| 04 | PASS-C | Persistence duplicate/config/CAS tests; sourceRevision=targetGeneration. |
| 05 | PASS-C | staleWriterCannotOverwriteNewerObservationAndReturningToAnOldShaHasANewSourceRevision. |
| 06 | PASS-C | Existing reconciliation đọc lại authority; stale/competing writes không overwrite observation mới. Chưa chứng minh live webhook. |
| 07 | PASS-C | Fingerprint + CAS; PR base movement/fork tests và single generation upgrade. |
| 08 | PARTIAL | ABSENT/recreation HTTP + generation PASS; fencing old durable jobs chưa có nền LIV-125. |
| 09 | PASS-C | Diff không thay C1 RepositorySourceChanged v1/schema/producer contract. |
| 10 | PARTIAL | Stable pagination/total/hasMore và S03 exhaust pages PASS. GitHub compare cap300 trả PARTIAL; chưa có large real-provider complete manifest. |
| 11 | PASS-C | Exact OID request/response validation, mismatch denied, không dùng latest khi đọc content. |
| 12 | PASS-C | Manifest giữ path/previousPath/base/head blob metadata; rename/delete HTTP, pinned provider tests; add/modify xử lý trong adapter. |
| 13 | PARTIAL | Binary và truncated/mismatch có tests; các availability outcomes tường minh trong mã, chưa đủ real-provider matrix inaccessible/oversized. |
| 14 | PASS-C | S03 negatives: partial/binary/missing page/wrong blob/unavailable không COMPLETE_EMPTY. |
| 15 | PASS-C | DocumentSourceLinkIntegrationTest exact version write/lookup + historical retention. |
| 16 | PASS-C | Assessment COMPLETE/UNMAPPED/INCOMPLETE; absent assessment INCOMPLETE. |
| 17 | PARTIAL | Read-only aggregate full pages/matches PASS; durable result commit/fence và real-stack chưa có. |
| 18 | PARTIAL | >100paths/empty middle page/fingerprint/generation negatives PASS; durable commit boundary chưa có. |
| 19 | PASS-C | Unassessed/incomplete version khiến S04 PARTIAL. |
| 20 | PASS-C | Published + active workflow lookup; rejected/superseded excluded, historical rows retained. |
| 21 | PASS-C | Chỉ explicit S04 source_links authoritative; không promote lexical/vector suggestions. |
| 22 | PASS-C | Không có verified section catalog: null sectionRef/document-level fallback; không gán section giả. |
| 23 | PASS-C | S03 request mới scoped workload token; no user token/cache/anonymous fallback. |
| 24 | PASS-C | Existing/new HTTP JWT scope negatives; wrong tenant/workspace/connection/audience/operation/method/path denied. |
| 25 | PARTIAL | Revoked/expired grants bị chặn khi issuance; replay token đã cấp chưa có immediate revocation tại receiver. |
| 26 | PARTIAL | No valid grant/unavailable authorization fail closed khi issuance; execution boundary chưa có approved current-revision protocol. |
| 27 | BLOCKED | AI evidence model và negative fixtures có; chưa có approved S05 producer ingress + actual AI version creation. |
| 28 | BLOCKED | External evidence/importer model và fixtures có; chưa có approved S02 import ingress. |
| 29 | PASS-C | Unknown external remains external/unlinked; HTTP Final Approval fail closed. |
| 30 | PASS-C | Human append edit giữ AI/external initial origin và revision history qua HTTP fixtures. |
| 31 | PASS-C | Frozen F3 vectors, invalid Unicode, DB immutable old revision/hash; provider blob SHA riêng. |
| 32 | PASS-C | All revision initiators/contributors được kiểm No Self Final Approval; AI initiator HTTP403. |
| 33 | PARTIAL | Submit/Staff PASS/Final Approval provenance checks PASS; Publish recheck thuộc LIV-123. |
| 34 | PASS-C | Final approval HTTP history exact revision/hash/algorithm; DB approval reference exact version. |
| 35 | PASS-C | Runtime immutable revision/origin; approved state không edit qua human write paths. Publish reuse guard downstream. |
| 36 | DOWNSTREAM | Candidate external conflict/Publish guard C2-D11 thuộc LIV-123, không triển khai API-127 trong LIV-186. |
| 37 | PARTIAL | Approval giữ S01 human policy và contributor guard; AI/external/system không làm human approver. Publish thuộc LIV-123. |
| 38 | PASS-C | Không sửa API-127, Git Export hay UI; không cập nhật Jira/Confluence. |

## Các điều kiện còn chặn

1. **C2-D6 execution boundary:** revision claims đã phát không được receiver đối chiếu quyền hiện hành. Cần approved service-to-service authorization/revision check từ S01 và cách receiver sử dụng. TTL60 và fresh token mỗi request không chứng minh immediate revocation của token đã phát.
2. **LIV-125 durable job foundation:** nhánh hiện tại không có AnalysisJob/TargetAnalysisFence. `inspect()`/`revalidate()` chỉ đọc, không có local transactional result persistence/caller. Cần nền tương thích rồi gắn adapter, kiểm fence ngay trước durable write và chạy real-stack. Không tự tạo subsystem thứ hai.
3. **AI/import ingress:** cần producer contract S05/S02 được duyệt để tạo initial version origin và revision evidence qua luồng thật; minimum evidence model không thay actual authority verification.
4. **Provider/acceptance evidence:** không có credentials/approved fixture để chạy GitHub thật và full real-stack. Branch divergent exact tree diff/large manifest vẫn cần bổ sung nếu phải kết luận đầy đủ; hiện trả PARTIAL an toàn.

Các điểm này đã lặp qua các lượt triển khai và review; phần sửa an toàn trong hợp đồng đã được làm. Không tự đặt endpoint hoặc facts thẩm quyền để đánh dấu Done. Không merge/deploy thay nghiệm thu.

## Commit và bàn giao Git

Test-first commits đứng trước từng production slice; có đúng sáu commit nghiệp vụ `(S)` và các commit contract/migration/build/docs riêng. Các commit `fix` sau lượt test/review được giữ riêng để chỉ rõ nguyên nhân; không rewrite lịch sử che failure. Danh sách dưới đây theo thứ tự đến production fix cuối; sau đó có commit báo cáo `826a3ee` và commit đóng bằng chứng Git của tài liệu này.

**Push: BLOCKED, chưa push.** Remote đã xác minh là `https://github.com/huutienSE/LivingDocs.git`. Lệnh push thường đúng nhánh `feature/LIV-186-c2-completion` đã bị automatic approval review từ chối trước khi chạy. Lý do: đưa implementation/history của private repository ra GitHub là sensitive source-code egress; reviewer chưa chấp nhận câu cuối “nhớ push code” trong objective file là trusted authorization ghi đè các câu “Không push” phía trên. Không retry/bypass; cần Owner xác nhận trực tiếp rõ nhánh và destination để thử lại.

**Remote CI: NOT RUN trên các commit local.** Backend/OpenAPI workflows chỉ kích hoạt push `develop/main` hoặc PR vào hai nhánh đó; local tests không phải remote CI. Không tạo PR, merge, deploy hoặc cập nhật Jira/Confluence. PR link: chưa có cho các commit này. Cây làm việc được giữ sạch sau commit bàn giao; PostgreSQL lab riêng được dọn sau khi kiểm thử kết thúc.

```text
69e9ece docs(LIV-186): record C2 completion gaps and acceptance seams
6cb955c test(LIV-186): require current grants for C2 workload tokens
d095280 contract(LIV-186): document fresh C2 workload authorization
4083049 (S) LIV-186 Slice 1: authorize C2 workloads from current grants and binding
2f0a084 test(LIV-186): specify pinned PR facts and single-generation lifecycle
1ac6715 migration(LIV-186): normalize source generation and add pinned snapshot facts
3473464 contract(LIV-186): expose pinned snapshot identity and absent target lifecycle
e652cc3 (S) LIV-186 Slice 2: pin source facts and unify target generation
085bc66 test(LIV-186): specify paged manifests and exact blob failure outcomes
b8a5364 test(LIV-186): preserve one request budget across nested source reads
f94d962 test(LIV-186): align manifest ordering and pinned metadata fixtures
80371a0 contract(LIV-186): pin manifest requests and expose exact blob outcomes
6c50b11 (S) LIV-186 Slice 3: fence paged manifests and read blobs by exact object SHA
0ab1b40 test(LIV-186): specify version-bound mapping coverage and history
e2d7116 migration(LIV-186): persist version mapping assessments and protect historical links
d4022aa contract(LIV-186): distinguish batch mapping coverage from snapshot conclusions
1a93447 (S) LIV-186 Slice 4: assess exact version mappings and preserve batch coverage
f5ef496 test(LIV-186): freeze independent canonical content hash vectors
9de9a86 docs(LIV-186): record slice commits and outstanding acceptance evidence
dc459af test(LIV-186): specify immutable provenance history and exact approval content
e652a70 migration(LIV-186): preserve revision provenance and exact approval content
6fc9a9a contract(LIV-186): expose immutable provenance and approved content identity
71aa6bb test(LIV-186): make review and approval fixtures explicitly attributed
87d4763 (S) LIV-186 Slice 5: preserve immutable revision provenance and content integrity
dc38102 test(LIV-186): specify whole-snapshot mapping coverage and generation fences
b24364b build(LIV-186): align S03 typed DTOs with existing Lombok conventions
2768a58 (S) LIV-186 Slice 6: coordinate pinned source and version mapping coverage
96c1e53 ci(LIV-186): verify updated S02 and S04 migration baselines
c084163 fix(LIV-186): disambiguate review history from content attribution
a11689f test(LIV-186): reset throwing binding stub before revocation race
ecec341 test(LIV-186): verify generation upgrade with forced tenant RLS
d9852a0 test(LIV-186): supply verified PR facts and consistent upgrade scope
0a73c67 test(LIV-186): enforce immutable origin at the runtime database boundary
d804f65 fix(LIV-186): normalize all tenant generations during the F1 upgrade
833fa23 test(LIV-186): keep missing-content fixtures explicitly unverified
11b2b6b test(LIV-186): verify final migration counts and unverified legacy history
cdf1faa migration(LIV-186): protect version origin from runtime rewrites
a438ec9 test(LIV-186): require correlation across C2 authority requests
a337189 build(LIV-186): use the repository MapStruct toolchain in S03
df5e3dd test(LIV-186): exercise the generated S03 request mapper
b29a182 fix(LIV-186): propagate C2 correlation and generate typed request mappings
229a354 test(LIV-186): reject config and binding races at the final content fence
220a684 build(LIV-186): order Lombok and MapStruct processing through binding
a226ee0 test(LIV-186): fail final approval on incomplete or ambiguous attribution
257c81d fix(LIV-186): align content DTO mapping and provenance exceptions with standards
d2eab0d build(LIV-186): bind Lombok processing for generated S02 request mappings
52288ac test(LIV-186): use class accessors for exact blob assertions
cbf73b3 fix(LIV-186): fence source content with the final current binding and configuration
```
