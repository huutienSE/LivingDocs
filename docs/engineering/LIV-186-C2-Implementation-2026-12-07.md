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
    S02->>S02: Đối chiếu binding_revision hiện hành khi đọc và trước ghi observation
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
| 2 | `backend/repository-integration-service/.../JpaSourceObservationStore.java`, `GitHubSourceClient.java`, `SourceResolveServiceImpl.java`, `JpaConnectionLookup.java` | PR giữ riêng base/head/merge-base/fork refs; fingerprint đầy đủ; `source_revision` là generation duy nhất, CAS dùng `observation_version`; ABSENT có generation. Source JWT giữ binding revision xuyên read/write và bị chặn khi binding đổi. |
| 3 | S02 `SourceContentServiceImpl.java`, `SourceContentHttpRequest.java`, `SourceHttpMapper.java`, `GitHubSourceClient.java`, `GitHubHttp.java` | Manifest sắp thứ tự ổn định, trang có total/hasMore; pin generation/config/fingerprint/base/head; inspect blob từ pinned commit, đọc bằng exact OID. Exact tree fallback khi compare cap300/divergent/oversized; metadata rename chưa xác minh giữ PARTIAL. Fence cuối kiểm binding active/allowed và config vừa đọc. |
| 4 | `backend/document-governance-service/.../DocumentSourceLinkServiceImpl.java`, `DocumentSourceLinkRepository.java` | Mapping và assessment gắn exact Draft; giữ lịch sử version; enumerate active workflow/Published, loại rejected/superseded; API-171 không phát COMPLETE_EMPTY. |
| 5 | S04 `ContentHash.java`, `RevisionAttribution.java`, `ContentProvenanceGuard.java`, `DocumentContentRevisionEntity.java` và ba human write services | Append-only revision, origin/actor/initiator/evidence/predecessor riêng, F3 hash dùng chung, giữ mixed history; provenance guards trước review/approval, contributor history và exact approval revision/hash. |
| 6 | `backend/source-intelligence-service/.../C2SnapshotClient.java`, `C2RequestMapper.java`, `SourceMappingServiceImpl.java` | Typed adapter, token mới mỗi request, correlation ID, đọc hết trang/lô, đối chiếu source/mapping identity, revalidate read-only; outcome COMPLETE_MATCHES/COMPLETE_EMPTY/INCONCLUSIVE/STALE/DENIED/UNAVAILABLE. |

Tiền tố Java: S01 `src/main/java/com/livingdocs/identity/`; S02 `src/main/java/com/livingdocs/`; S04 `src/main/java/com/livingdocs/document/`; S03 `src/main/java/com/livingdocs/analysis/`. Tất cả nằm dưới module tương ứng trong bảng.

## Hợp đồng API và lỗi

| API | Thay đổi hợp đồng/runtime | Fail closed |
|---|---|---|
| S01 service-tokens | Fresh applicable grants/binding trước issuance; JWT tối đa 60s; source resolve/validate/content và document-mapping lookup | Không có grant/binding xác minh được thì không phát token; không fallback human JWT. |
| API-069/070 | Snapshot expose sourceRevision = targetGeneration, targetState, base/head/merge-base repository/ref facts, fingerprint. Source JWT phải có numeric binding_revision >0 | Thiếu/sai dạng revision trả401; binding không hiện hành trả403. CAS/config/authority mismatch không phát bằng chứng hiện hành. API-069 ABSENT có generation, không có head; API-070 không xác nhận ABSENT. |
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

### Binding revision tại ranh giới thực thi S02

`S01SourceServiceIdentityMapper` bắt buộc claim `binding_revision` dạng integer dương cho source operations S03/S04; đây là field S01 đã phát. Bootstrap `workload:s01`/`repository-binding:verify` được miễn để lấy binding hiện hành. Claim được giữ trong `SourceScope`; `findTarget` không dựng lại scope làm mất metadata xác thực. Lookup so current binding theo tenant/workspace/connection trong transaction riêng, gồm active state và parent revision consistency.

Resolve/validate truyền expected binding revision tới `writeObservation`; store kiểm lại sau khi khóa GitHub connection rồi repository connection, trước mutation. Content dùng cùng scope cho các fence đầu/cuối. Token cũ sau disconnect/reactivate bị403 trước khi gọi provider; binding đổi giữa provider read và write cũng403 và không tạo observation. Binding/config đổi thuần túy không làm tăng generation nguồn giả. Source callers cần S01 bản hiện tại đã phát claim trước khi triển khai gate S02; JWT cũ thiếu claim sẽ fail closed.

Phần này chỉ xác minh binding do S02 sở hữu. Nó **chưa** kiểm grant/authz revision hiện hành từ S01 tại execution boundary và chưa tạo protocol cho S04; không dùng kết quả này để đánh dấu C2-D6 hoàn tất.

### Bổ sung exact tree diff sau lượt tiếp tục

`GitHubSourceClient.compare()` chỉ dùng Compare trực tiếp khi base là merge-base và danh sách chưa chạm 300 file. Trường hợp khác đọc root tree từ hai commit OID đã ghim qua GraphQL, xác minh repository/commit OID, rồi đọc từng subtree bằng REST tree SHA. Không dùng branch/latest; subtree có cùng OID được bỏ qua. Diff giữ cả thay đổi mode, file↔directory, đường dẫn bị xóa và blob cần thiết. Kết quả sắp theo path trước pagination.

Tree response phải đúng requested SHA, có `truncated=false`, hợp lệ type/mode/path và không duplicate. Giới hạn đọc cấu hình trong `backend/repository-integration-service/src/main/resources/application.yaml`: `LIVINGDOCS_SOURCE_MAX_TREE_ENTRIES=100000` entry cộng dồn trên các cây đã đọc; `LIVINGDOCS_SOURCE_MAX_TREE_RESPONSE_BYTES=7000000` byte mỗi tree response; `LIVINGDOCS_SOURCE_MAX_BLOB_BYTES=65536`; `LIVINGDOCS_SOURCE_MAX_PR_METADATA_RESPONSE_BYTES=7000000` byte cho metadata snapshot PR. `config/SourceContentProperties.java` bind bằng `@ConfigurationProperties`/`@Validated`, chặn giá trị không dương và byte limit gây tràn sentinel `limit+1`. Tất cả vẫn dùng chung request deadline. Các bound bị vượt hoặc facts không xác minh được trả UNAVAILABLE; không xác nhận COMPLETE.

Manifest preview vượt 256 KiB được bắt bằng **typed internal reason** và chuyển sang exact trees cho API content. Không nuốt lỗi quyền/deadline/provider khác. Merge-base chưa đọc được trong kết quả nội bộ giữ null; API-071 vẫn trả merge-base đã pin riêng trong snapshot. PR resolve nay có bound metadata riêng và chỉ xác minh facts base/head/merge-base, không phụ thuộc `files` hoặc chứng nhận manifest coverage. Test phản hồi 300000 byte patch giữ được ba SHA riêng; base sai, merge-base thiếu/zero hoặc vượt bound đều bị từ chối. Ngưỡng cấu hình 1024 và 400000 byte được kiểm trên cùng provider response để chứng minh bound thực sự có hiệu lực. Beyond configured bounds vẫn UNAVAILABLE; không tuyên bố nghiệm thu mọi large-PR/provider scenario.

Rename chỉ được xác nhận bằng provider hint có hai path thực trong pinned trees, hoặc cặp Git object duy nhất có cùng type/SHA/file-kind. Chỉ gộp mode `100644`/`100755`; symlink `120000` và submodule `160000` giữ riêng. Nếu vẫn có cả removals và additions chưa ghép được (ví dụ rename+edit ngoài phần provider trả), giữ đầy đủ paths nhưng coverage **PARTIAL**, không suy đoán previousPath. Binary/over-limit đã biết từ metadata không bị tải text thêm; FILE trả explicit availability và PARTIAL.

Nguồn provider đã kiểm tra: [Compare giới hạn 300 file](https://docs.github.com/en/rest/commits/commits#compare-two-commits), [đọc từng Git subtree](https://docs.github.com/en/rest/git/trees#get-a-tree), [Git exact rename giữ mode của non-regular files](https://github.com/git/git/blob/master/diffcore-rename.c#L273-L276). Những nguồn này xác định kỹ thuật provider; F1–F4 vẫn là quyết định nghiệp vụ.

## Content integrity và approval

F3 frame: ASCII `LD-CONTENT-v1` + NUL + uint32 big-endian độ dài UTF-8 format + format + uint64 big-endian độ dài UTF-8 content + exact content. Từ chối surrogate Unicode không hợp lệ; không trim, normalize hay đổi line ending. Algorithm lưu `LD-CONTENT-v1/SHA-256`, digest lowercase.

Independent golden vector TEXT/hello: `8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855`. Test thêm khác format, LF/CRLF, whitespace, Unicode và missing inputs. Git blob SHA luôn là trường khác. Draft creation/edit/Staff minor edit cùng gọi attributed revision factory và module hash này.

`ContentHashTest.frozenHashesRemainIdenticalAcrossFreshJvmProcesses` chạy hai JVM mới cho mỗi format TEXT/MARKDOWN, gọi production `ContentHash.digest` và so với golden vector cố định. Bốn process đều trả đúng hash; có timeout và cleanup child process. Đây là bằng chứng ổn định của module qua process restart, không phải claim đã restart S04/DB và hoàn thành real-stack E2E.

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
| S02 repository-integration | 343 | 0 / 0 | 2 | HTTP snapshot/content, JWT binding revision, provider fault injection, PostgreSQL migration/RLS/CAS/config binding |
| S03 source-intelligence | 15 | 0 / 0 | 0 | Typed HTTP adapter với controlled authorities + context smoke |
| S04 document-governance | 367 | 0 / 0 | 0 | HTTP mapping/content/review/approval, PostgreSQL RLS/migration/immutable guards, hash JVM restart |
| Tổng | 790 | 0 / 0 | 2 | 788 test thực thi đạt; 2 GitHub live tests không chạy do thiếu credentials |

Log local nằm dưới `target/` (không commit): S01 `liv186-authorization-retest.log`; S02 `liv186-upgrade-retest.log`, `liv186-persistence-retest.log`, `liv186-content-review-retest.log`; S03 `liv186-review-retest.log`; S04 `liv186-affected-retest.log`, `liv186-approval-review-retest.log`. Các suite còn lại có Surefire reports của lượt full cuối sau implementation.

Regression có bằng chứng RED→GREEN: generation upgrade dưới FORCE RLS (expected7/actual3 trước sửa), runtime rewrite version origin, propagation correlation ID (null trước sửa), config đổi sau final source resolve (HTTP200 COMPLETE trước sửa, nay409), exact tree fallback (8 provider failures trước sửa), ambiguous rename/oversized Compare (3 failures/1 error trước sửa) và regular↔symlink (4 failures trước sửa).

Lượt bổ sung: provider 60 PASS (`liv186-tree-filekind-green.log`); HTTP S02 39 PASS (`liv186-tree-final-retest.log`, cùng 56 provider tests trước file-kind fix); S03 adapter 14 PASS (`liv186-source-partial-retest.log`). Bao gồm 301 changed files, divergent base-only changes, subtree skip, malformed/truncated trees, rename+chmod, rename+edit PARTIAL, bốn file change types, binary/over-limit/missing/truncated/inaccessible blob và source PARTIAL không tạo COMPLETE_EMPTY. S04 manager 13 PASS từ lượt trước; S03 context smoke không chạy lại vì không đổi production S03. Các số tổng trong bảng không cộng lặp rerun.

Lượt PR metadata: RED 2 failures/2 errors trước fix (`liv186-pr-metadata-red.log`), sau fix 65 provider PASS. Sau review typed config: `liv186-content-properties-green.log` ghi **75 PASS = 67 provider + 7 config/startup + 1 Spring/PostgreSQL context**; private `.env` imports được tắt cho context test. `liv186-hash-restart.log` ghi **5 hash PASS**, gồm hai case process restart mới. S01 và nghiệp vụ S03/S04 không đổi; không chạy lại các nhóm không bị ảnh hưởng.

Lượt binding execution: JWT negative RED4 (thiếu/sai revision vẫn HTTP200), sau fix **20 JWT tests PASS**. Các nhóm **33 validation +16 persistence/CAS +8 lookup PASS**. Lượt đầu HTTP bị41 bootstrap errors do PostgreSQL cold-start chưa tạo role; đã kiểm readiness/setup lại và chạy riêng **41 HTTP tests PASS** (`liv186-binding-http-retest.log`). Tổng118 tests liên quan đều GREEN từ các lượt hợp lệ, không coi lần bootstrap lỗi là PASS. Bao gồm old-token replay sau reactivation, scope metadata propagation và binding revision đổi trong provider read không ghi observation. Static S02 OpenAPI validator PASS.

OpenAPI validator theo version pin CI: cả 6 YAML PASS. Gateway catalog validator PASS (130 APIs, 105 exact method/path entries, 27 groups). LIV-151 static contract validator PASS, controlled fixtures; real E2E vẫn NOT RUN. `git diff --check` PASS.

**Giới hạn bằng chứng:** test HTTP của từng service dùng authorities/provider có kiểm soát; không phải luồng real-stack S01→S02→S03→S04 hoặc GitHub thật. Hai GitHub live tests SKIPPED. Không có credentials staging/approved fixture cho real-provider test. Remote CI/PR không được suy diễn từ local PASS; trạng thái Git/CI được ghi ở phần bàn giao cuối.

## Standards

Review độc lập fresh context trên diff từ `1693777`, sau tests, đối chiếu Master Decisions, Backend Standards v3 và Amendment. Bốn nhóm phát hiện bắt buộc đã sửa: correlation propagation; manual multi-field DTO mapping; generic provenance business exception; content response DTO còn record. Rà lại generated mappings không phát hiện regression quan trọng.

Hai nhận định không chặn còn giữ: coverage repository trả native `Object[]` qua service; PR facts validation trùng ở resolve/validate. Chưa mở rộng refactor hai vùng này vì không ảnh hưởng kết quả kiểm chứng hiện tại. Đây là mùi mã, không ghi thành vi phạm bắt buộc.

Review độc lập phần exact-tree bổ sung từ `18eb2d4`: không có hard-standard violation hoặc smell mới cần báo. Typed unavailable reason không rò vào Problem HTTP; tests vẫn đối chiếu error boundary hiện có.

Lượt PR metadata từ `4bc151e`: review phát hiện P3 do mở rộng `@Value` thay vì typed config theo Master Decisions §4.2. Đã sửa tại `a721d58` bằng `SourceContentProperties`; review lại kết luận 0 hard-standard/material findings, không có smell mới cần báo.

## Spec

Review độc lập fresh context phát hiện một bug runtime đã sửa: final content fence dùng config cũ thay vì current TargetContext; regression HTTP config/inactive/untracked đã GREEN sau `cbf73b3`.

Ba nhóm còn chặn nghiệm thu: fresh execution authorization tại S02/S04 chưa có protocol được duyệt; S03 thiếu durable job/caller/fence và real-stack evidence; AI/import thiếu ingress/producer contract. Không phát hiện mở rộng phạm vi đáng kể. Tổng review: Standards 4 nhóm bắt buộc đã sửa + 2 smells không chặn; Spec 1 bug đã sửa + 3 nhóm blocker/phụ thuộc.

Spec review bổ sung tìm thấy hai edge cases: rename+edit chưa xác minh bị gắn COMPLETE, và inference regular↔symlink cùng blob SHA tạo rename sai. Đã sửa bằng PARTIAL cho quan hệ chưa rõ và key file-kind; các regression RED→GREEN ở trên. Compare oversized đã có fallback riêng cho API content; PR resolve có bound metadata riêng và giữ xác minh facts độc lập manifest. Review lượt PR metadata/config/JVM proof không phát hiện lỗi đặc tả mới; các test component không đổi thành claim nghiệm thu real-provider.

Rà lại `618b3ad` độc lập xác nhận file-kind fix giải quyết finding, không phát hiện vấn đề trọng yếu mới. Checklist hiện có 28 PASS-C, 7 PARTIAL, 2 BLOCKED và 1 DOWNSTREAM; vẫn chưa đạt Definition of Done toàn bộ.

Review độc lập binding gate từ `3a0a996` kết luận Standards/Spec đều không có finding mới: claim không mất qua scope/lookup, kiểm lại dưới lock đúng thứ tự và giữ bootstrap đúng phạm vi. Không có schema/endpoint mới. Đây là completion của phần supported S02 binding enforcement, không thay grant re-evaluation hoặc real-stack acceptance.

## Checklist AC-01–AC-38

`PASS-C` = đã chứng minh trong phạm vi component/public HTTP seam + PostgreSQL hoặc kiểm logic thuần; không thay real-stack acceptance. `PARTIAL` = có mã/bằng chứng nhưng còn điều kiện chưa chứng minh. `BLOCKED` = cần contract/dependency có thẩm quyền. `DOWNSTREAM` = thuộc LIV-123 theo F4.

| AC | Trạng thái | Bằng chứng hoặc điều kiện còn thiếu |
|---|---|---|
| 01 | PASS-C | SourceHttpTests lifecycle + persistence: stable pinned snapshot identity. |
| 02 | PASS-C | PR HTTP/provider tests giữ base/head/merge-base/fork refs riêng. |
| 03 | PASS-C | PR diff pin merge-base→head; branch divergent dùng exact base/head trees, giữ cả base-only deletion. Rename metadata chưa rõ trả PARTIAL riêng. |
| 04 | PASS-C | Persistence duplicate/config/CAS tests; sourceRevision=targetGeneration. |
| 05 | PASS-C | staleWriterCannotOverwriteNewerObservationAndReturningToAnOldShaHasANewSourceRevision. |
| 06 | PASS-C | Existing reconciliation đọc lại authority; stale/competing writes không overwrite observation mới. Chưa chứng minh live webhook. |
| 07 | PASS-C | Fingerprint + CAS; PR base movement/fork tests và single generation upgrade. |
| 08 | PARTIAL | ABSENT/recreation HTTP + generation PASS; fencing old durable jobs chưa có nền LIV-125. |
| 09 | PASS-C | Diff không thay C1 RepositorySourceChanged v1/schema/producer contract. |
| 10 | PASS-C | Stable pagination/total/hasMore, S03 exhaust pages, exact tree fallback 301 files và oversized Compare. Tree truncated/malformed/over-limit fail closed; real-provider acceptance còn thiếu. |
| 11 | PASS-C | Exact OID request/response validation, mismatch denied, không dùng latest khi đọc content. |
| 12 | PASS-C | HTTP FILE tests đủ added/removed/modified/renamed, exact before/after paths/blob/content; rename+edit ngoài evidence giữ cả paths và PARTIAL, không giả previousPath. |
| 13 | PASS-C | Binary/over-limit/missing/truncated/OID mismatch và inaccessible exact blob được test; known unreadable metadata không tải content thêm. Provider faults trả UNAVAILABLE không lộ response. |
| 14 | PASS-C | S03 negatives: source PARTIAL, mapping partial, binary/missing page/wrong blob/unavailable không COMPLETE_EMPTY. |
| 15 | PASS-C | DocumentSourceLinkIntegrationTest exact version write/lookup + historical retention. |
| 16 | PASS-C | Assessment COMPLETE/UNMAPPED/INCOMPLETE; absent assessment INCOMPLETE. |
| 17 | PARTIAL | Read-only aggregate full pages/matches PASS; durable result commit/fence và real-stack chưa có. |
| 18 | PARTIAL | >100paths/empty middle page/fingerprint/generation negatives PASS; durable commit boundary chưa có. |
| 19 | PASS-C | Unassessed/incomplete version khiến S04 PARTIAL. |
| 20 | PASS-C | Published + active workflow lookup; rejected/superseded excluded, historical rows retained. |
| 21 | PASS-C | Chỉ explicit S04 source_links authoritative; không promote lexical/vector suggestions. |
| 22 | PASS-C | Không có verified section catalog: null sectionRef/document-level fallback; không gán section giả. |
| 23 | PASS-C | S03 request mới scoped workload token; no user token/cache/anonymous fallback. |
| 24 | PASS-C | HTTP JWT scope negatives; wrong tenant/workspace/connection/audience/operation/method/path denied. Missing/malformed binding revision401; stale binding403 trước source read/write. |
| 25 | PARTIAL | Revoked/expired grants bị chặn khi issuance; S02 token binding cũ bị chặn khi execution. Grant revoke không đổi binding vẫn cần fresh S01 execution protocol. |
| 26 | PARTIAL | No valid grant/unavailable authorization fail closed khi issuance; S02 kiểm current binding; execution boundary còn thiếu approved current-grant/authz protocol. |
| 27 | BLOCKED | AI evidence model và negative fixtures có; chưa có approved S05 producer ingress + actual AI version creation. |
| 28 | BLOCKED | External evidence/importer model và fixtures có; chưa có approved S02 import ingress. |
| 29 | PASS-C | Unknown external remains external/unlinked; HTTP Final Approval fail closed. |
| 30 | PASS-C | Human append edit giữ AI/external initial origin và revision history qua HTTP fixtures. |
| 31 | PASS-C | Frozen F3 vectors, invalid Unicode, DB immutable old revision/hash; hai format giữ cùng golden hash qua bốn JVM mới; provider blob SHA riêng. |
| 32 | PASS-C | All revision initiators/contributors được kiểm No Self Final Approval; AI initiator HTTP403. |
| 33 | PARTIAL | Submit/Staff PASS/Final Approval provenance checks PASS; Publish recheck thuộc LIV-123. |
| 34 | PASS-C | Final approval HTTP history exact revision/hash/algorithm; DB approval reference exact version. |
| 35 | PASS-C | Runtime immutable revision/origin; approved state không edit qua human write paths. Publish reuse guard downstream. |
| 36 | DOWNSTREAM | Candidate external conflict/Publish guard C2-D11 thuộc LIV-123, không triển khai API-127 trong LIV-186. |
| 37 | PARTIAL | Approval giữ S01 human policy và contributor guard; AI/external/system không làm human approver. Publish thuộc LIV-123. |
| 38 | PASS-C | Không sửa API-127, Git Export hay UI; không cập nhật Jira/Confluence. |

## Các điều kiện còn chặn

1. **C2-D6 current grant tại execution boundary:** S02 đã kiểm `binding_revision` hiện hành khi đọc và trước observation write; `authz_revision`/current RepositoryGrant vẫn thuộc S01 và chưa có approved background re-evaluation protocol cho receiver S02/S04. S04 cũng chưa có current binding execution check. TTL60/fresh token mỗi request không chứng minh immediate revocation của grant khi binding không đổi. Không dùng lại human-only API-039 bằng token người dùng giả.
2. **LIV-125 durable job foundation:** nhánh hiện tại không có AnalysisJob/TargetAnalysisFence. `inspect()`/`revalidate()` chỉ đọc, không có local transactional result persistence/caller. Cần nền tương thích rồi gắn adapter, kiểm fence ngay trước durable write và chạy real-stack. Không tự tạo subsystem thứ hai.
3. **AI/import ingress:** cần producer contract S05/S02 được duyệt để tạo initial version origin và revision evidence qua luồng thật; minimum evidence model không thay actual authority verification.
4. **Provider/acceptance evidence:** không có credentials/approved fixture để chạy GitHub thật và full real-stack. Exact tree diff đã bổ sung cho divergent/capped comparison; rename+edit chưa xác minh vẫn PARTIAL. PR metadata có bound riêng cấu hình được; vượt bound trả UNAVAILABLE. Chưa chứng minh các scenario trên provider thật.

Kiểm tra lại external state trong lượt tiếp tục 07/12/2026 (chỉ đọc): GitHub `develop` vẫn `1693777450340116d91fd6a71576cc9f28e4ea8d`; branch LIV-127 vẫn `e0162d1b5cd381cecc5f315b4a6f822c2fcc44f1`; chưa có branch LIV-125 trong danh sách remote. [LIV-125](https://huutiense25.atlassian.net/browse/LIV-125) To Do, [LIV-185](https://huutiense25.atlassian.net/browse/LIV-185) Validation, [LIV-186](https://huutiense25.atlassian.net/browse/LIV-186) To Do; không có cập nhật Jira/Confluence. Các nền/contract chặn chưa được thay bằng artifact triển khai mới.

Các điểm này đã lặp qua các lượt triển khai và review; phần sửa an toàn trong hợp đồng đã được làm. Không tự đặt endpoint hoặc facts thẩm quyền để đánh dấu Done. Không merge/deploy thay nghiệm thu.

## Commit và bàn giao Git

Test-first commits đứng trước từng production slice; có đúng sáu commit nghiệp vụ `(S)` và các commit contract/migration/build/docs riêng. Các commit `fix` sau lượt test/review được giữ riêng để chỉ rõ nguyên nhân; không rewrite lịch sử che failure. Danh sách dưới đây theo thứ tự đến binding runtime fix `7ff070f`, gồm các commit báo cáo trước. Commit cập nhật cuối có subject `docs(LIV-186): record execution binding proof and owner-managed push`; `git log --reverse 1693777..HEAD --oneline` trả lịch sử đầy đủ tại checkout.

**Push: Owner tự thực hiện; agent chưa push.** Remote là `https://github.com/huutienSE/LivingDocs.git`, nhánh `feature/LIV-186-c2-completion`. Các lần thử trước bị automatic approval review từ chối vì source-code egress và xung đột authorization. Sau đó Owner nói rõ “push lên thì tôi push được”; agent dừng phần push, không tiếp tục xin quyền hoặc thử đường vòng. Không coi push là phần đang chờ agent xử lý.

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
826a3ee docs(LIV-186): record implementation evidence review and AC acceptance gaps
18eb2d4 docs(LIV-186): record blocked push and final local validation status
575d549 test(LIV-186): specify exact tree fallback and unreadable blob coverage
5ff016b test(LIV-186): import collection type for exact tree expectations
78bf9e2 fix(LIV-186): complete pinned diffs with exact trees beyond compare limits
8d82c81 config(LIV-186): expose bounded blob and tree read limits
7308fac test(LIV-186): preserve uncertain rename coverage and recover oversized comparisons
e22d232 test(LIV-186): cover every file side and propagate partial source evidence
63b06f0 fix(LIV-186): keep uncertain renames partial and recover oversized compare bodies
d4cb4fe test(LIV-186): distinguish symlinks from executable file renames
618b3ad fix(LIV-186): preserve file kinds when matching exact renames
4bc151e docs(LIV-186): update exact tree evidence and remaining acceptance gates
995f929 test(LIV-186): pin PR metadata independently of large manifest payloads
0595b91 fix(LIV-186): resolve verified PR facts independently of manifest coverage
9fe5b1c config(LIV-186): bound PR snapshot metadata separately from manifest previews
1cd77cf test(LIV-186): verify typed resource bounds and hash stability across JVM restarts
a721d58 refactor(LIV-186): bind source evidence limits through typed configuration
3a0a996 docs(LIV-186): record PR metadata configuration and JVM hash evidence
dc93027 test(LIV-186): require valid binding revisions in source workload tokens
6843902 test(LIV-186): fence source reads and writes against binding token replay
13a5483 test(LIV-186): decode numeric binding proof in the controlled HTTP issuer
0e3bb45 contract(LIV-186): describe execution binding revision checks for source JWTs
7ff070f fix(LIV-186): fence source execution with the current binding revision
```

## Reconcile với `develop` (`cdb27b04`) và phạm vi bàn giao mở khóa `LIV-127` (11/12/2026)

Để mở khóa `LIV-127` M6.3 mà không thay đổi ranh giới nghiệm thu đã báo cáo ở trên, nhánh `feature/LIV-186-c2-completion-reconcile` đã merge `origin/develop @ cdb27b04` theo từng commit tách biệt:

- **Code reconciliation:** dời logic F1 single generation, `LD-SOURCE-v1` fingerprint và `binding_revision` execution fence từ `JpaSourceObservationStore` vào `SourceObservationCore` (tương thích `writeVerifiedWebhook` của `LIV-124`); giữ cả `nested` deadline và `AtomicBoolean` slot release trong `SourceRequestExecutor`; gộp MapStruct + JavaParser/JPA/Flyway/Testcontainers trong `backend/source-intelligence-service/pom.xml`.
- **Migration & CI:** đổi tên `V7__single_source_generation_and_snapshot_facts.sql` → `V11__single_source_generation_and_snapshot_facts.sql` (tránh đụng `V7..V10` từ `LIV-152/160/124`); cập nhật `.github/workflows/backend-ci.yaml` cho S02 (`11` migrations / `13` RLS) và S04 (`14` migrations / `17` RLS).
- **Kiểm chứng thực tế trên nhánh reconcile (11/12/2026, JDK 21, PostgreSQL 17, `TZ=UTC`):**
  - `python scripts/validate_gateway_openapi.py`: **PASS** (`152` catalogued APIs, `126` Gateway route entries, `37` route groups, no internal exposure).
  - S01 Identity Organization: `200` run, `0` failures, `0` errors, `0` skipped (`BUILD SUCCESS`).
  - S02 Repository Integration (chạy kèm PostgreSQL 17 cấu hình CI): `525` run, `0` failures, `0` errors, `2` skipped (`GitHubLiveIntegrationTests`), kiểm tra DB: `11` migrations / `13` RLS tables (`BUILD SUCCESS`).
  - S03 Source Intelligence: `122` run, `0` failures, `0` errors, `0` skipped (`108` `LIV-127` + `14` `C2SourceMappingIntegrationTest` + `SourceIntelligenceServiceApplicationTests`, `BUILD SUCCESS`).
  - S04 Document Governance (chạy kèm PostgreSQL 17 cấu hình CI): `367` run, `0` failures, `0` errors, `0` skipped, kiểm tra DB: `14` migrations / `17` RLS tables (`BUILD SUCCESS`).
- **Phần chừa lại (giữ nguyên đánh giá chưa đạt DoD của `LIV-186`):**
  1. C2-D6 fresh grant/authz tại execution boundary S02/S04 (`AC-25`, `AC-26` `PARTIAL`).
  2. S03 durable job / Kafka inbox / target fence (`LIV-125`) và wiring adapter vào `LIV-127` M6.3 (`AC-08`, `AC-17`, `AC-18` `PARTIAL`).
  3. AI & External import ingress `S05`/`S02` (`AC-27`, `AC-28` `BLOCKED`).
  4. Real GitHub provider tests (`2` test skipped) & full real-stack 4-service E2E (`AC-06`, `AC-10`, DoD chung).
  5. `API-127` Publish recheck/guard thuộc downstream `LIV-123` (`AC-36` `DOWNSTREAM`, một phần `AC-33`, `AC-37`).

## Đồng bộ PR #89 với baseline Flow 1 và Monitoring

Mốc `develop` là `c0da09b` sau PR #87. Các migration đã phát hành của S04 giữ nguyên, gồm V12 Publish và V13 Collection. Ba migration C2 giữ nguyên nội dung SQL và chạy theo thứ tự V14 mapping coverage, V15 content provenance, V16 version origin. Gate backend sau đồng bộ là S02 11 migration và 13 bảng RLS, S04 16 migration và 19 bảng RLS.

Staff Review và Manager Approval tiếp tục kiểm tra provenance trong transaction. Metrics từ PR #87 ghi nhận quyết định sau khi transaction commit. Kiểm thử nâng cấp PostgreSQL dùng schema V13 có sẵn bản Published, Publish receipt và Collection, sau đó áp dụng đúng ba migration C2 và đối chiếu dữ liệu.
