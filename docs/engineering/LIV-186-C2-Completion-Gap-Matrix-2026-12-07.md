# LIV-186 — Ma trận triển khai bổ sung C2

Ngày kiểm tra: 07/12/2026. HEAD khởi điểm: `1693777`; nhánh `feature/LIV-186-c2-completion`; cây làm việc sạch.

Nguồn chuẩn: baseline C2 trong Downloads, Decision Freeze F1–F4 và kế hoạch vertical slice trong `docs/ai-agent`. Chỉ dẫn trực tiếp của Owner cho phép triển khai, commit cục bộ, viết test trước từng slice và chỉ chạy test sau tất cả slice. Owner sau đó xác nhận sẽ tự push; agent giữ các commit local và dừng phần publish/push.

Kết quả bàn giao: các lần push trước bị automatic approval review từ chối; chưa có thay đổi remote. Theo yêu cầu mới, Owner tự push. Xem Implementation Document để biết kết quả test và các gate nghiệp vụ còn chặn.

## Slice 0 — Khoảng trống theo file tại HEAD khởi điểm

Các đường dẫn dưới đây tương đối với repository. Tiền tố Java: S01 = `backend/identity-organization-service/src/main/java/com/livingdocs/identity/`; S02 = `backend/repository-integration-service/src/main/java/com/livingdocs/`; S04 = `backend/document-governance-service/src/main/java/com/livingdocs/document/`.

| Slice | File/nhóm file hiện có | Trạng thái và thay đổi cần thiết | Caller/rủi ro tương thích |
|---|---|---|---|
| 1 | S01 `service/impl/ServiceTokenServiceImpl.java`, `security/ServiceJwtIssuer.java`, `repository/RepositoryGrantRepository.java`, `security/TenantContext.java` | Chưa đủ: source token chỉ kiểm registry; mapping token chỉ kiểm binding. Cùng kiểm ít nhất một grant ACTIVE/VERIFIED đúng binding và membership hiện hành trong tenant transaction; deny khi không xác minh được. | S03 source/mapping, S04 resolve/validate; fixture cũ cấp token không có grant phải sửa. API-039 hiện chỉ dành cho human JWT, không dùng thay quyền background. |
| 1 | S02 `security/S01SourceServiceIdentityMapper.java`; S04 `controller/DocumentSourceLinkController.java` | Chưa đủ: JWT scope có kiểm nhưng chưa có protocol kiểm grant tức thời tại execution boundary. Rà contract trước khi thêm operation/claim; token 60 giây không chứng minh immediate revocation. | Grant thay đổi sau issuance; không giả định TTL giải quyết revoke. |
| 2 | S02 `repository/JpaSourceObservationStore.java`, `entity/SourceTargetHeadEntity.java`, `service/impl/SourceResolveServiceImpl.java`, `client/GitHubSourceClient.java`, `model/SourceResolveResult.java`, `dto/response/SourceSnapshotView.java`, `mapper/SourceHttpMapper.java` | Xung đột F1: hai counter khác nhau khi config đổi. Thiếu fingerprint đầy đủ, merge-base và head ref lưu bền; ABSENT được lưu nhưng trả UNKNOWN_REF làm mất generation. Dùng một source_revision; CAS observation_version riêng; pin PR facts. | API-069/070, S04 `S02DocumentDraftSourceResolver`/`S02SourceReviewValidator`, API-071; receipt sourceRevision là chuỗi số dương. |
| 2 | S02 migrations V3/V6 | Thêm migration mới; không sửa migration cũ. Chuyển generation bằng max hai giá trị, nâng observation_version nếu cần để giữ constraint; chỉ một cột được ghi generation. | Dữ liệu đã triển khai, quyền UPDATE theo cột, Hibernate validate, runtime role/RLS. |
| 3 | S02 `service/impl/SourceContentServiceImpl.java`, `service/SourceContentService.java`, `dto/request/SourceContentHttpRequest.java`, `client/GitHubSourceClient.java` | Chưa đủ: compare tối đa 300 files, manifest thiếu blob facts; readBlob dùng commit:path và không nhận expected blob SHA; binary/size thành lỗi chung. Cần exact snapshot/generation/config identity, manifest pagination và explicit outcomes. | S03; PR compare phải merge-base→head; branch base→head; không nhận nhầm A→B→A chỉ vì head SHA giống nhau. |
| 4 | S04 `service/impl/DocumentSourceLinkServiceImpl.java`, `repository/DocumentSourceLinkRepository.java`, `dto/request/DocumentSourceLinksRequest.java`, `service/DocumentSourceLinkService.java` | Xung đột F2: trang đầu rỗng trả COMPLETE_EMPTY, không enumerate versions. Replace xóa mappings toàn document; chưa chặn historical/approved writes, sectionRef chưa xác minh. Cần version assessment COMPLETE/UNMAPPED/INCOMPLETE, giữ lịch sử, batch coverage và hasMore. | API-103/170/171; S03 phải tổng hợp toàn snapshot. Không có section catalog thì trả document-level. |
| 4 | S04 migration V11 `source_links` | Unique thiếu version. Thêm migration assessment theo exact version, tenant RLS/privileges; không backfill COMPLETE từ zero rows. | Published + active workflow; loại REJECTED/SUPERSEDED khỏi active lookup, giữ mappings lịch sử. |
| 5 | S04 `entity/DocumentContentRevisionEntity.java`, `entity/DocumentVersionEntity.java`; `DocumentDraftServiceImpl`, `DocumentDraftContentServiceImpl`, `StaffMinorEditServiceImpl` | Có revision append-only và creator/initiator; thiếu origin/actor/evidence/hash/predecessor riêng. Dùng chung canonical hash F3 và ghi đầy đủ qua mọi write path. Legacy không có bằng chứng giữ UNVERIFIED. | Draft creation/edit, staff correction, review context/history; không tạo model revision trùng. |
| 5 | S04 `security/FinalApprovalEditorGuard.java`, submit/staff/manager decision services, content/history DTO/mapper | Chưa đủ: editor history có guard nhưng chưa bao quát provenance/AI initiator/external contributor. Kiểm completeness trước review/approval, giữ exact revision/hash approval evidence. | Không triển khai API-127; không tạo actor nội bộ từ email/tên GitHub. |
| 6 | `backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/SourceIntelligenceServiceApplication.java` | Thiếu nền job trên nhánh hiện tại. S03 chỉ có application scaffold; không có AnalysisJob/TargetAnalysisFence. LIV-125 To Do theo Jira đọc 07/12. | Không tạo lại job/orchestrator hoặc merge branch LIV-127. Typed adapter có thể chuẩn bị; integration persist/fence còn phụ thuộc nền job tương thích. |
| 6 | `origin/feature/LIV-127-drift-classification` (chỉ đọc) | Có AnalysisJobEntity, TargetAnalysisFenceEntity, ports SourceAuthorityPort/DocumentMappingPort và orchestrator. Chưa ở HEAD. Cần compatibility review; không coi remote ref local là trạng thái server mới nhất. | Ranh giới LIV-125/127; không kéo toàn AST/AI vào LIV-186. |
| Contract | `contracts/openapi/s01-identity.yaml`, `s02-repository.yaml`, `s04-document.yaml`, runtime Controller/DTO | Cập nhật đồng thời fields/errors/coverage với freeze; commit riêng. | Static/runtime parity và client fixtures. |
| Test/CI | S01 `AuthorizationEvaluationIntegrationTest`, `RepositoryGrantLifecycleIntegrationTest`; S02 `SourceHttpTests`, `SourceServiceJwtHttpTests`, `SourceObservationPersistenceTests`, `GitHubSourceClientTests`; S04 `DocumentSourceLinkIntegrationTest`, draft/edit/review/approval integration; `.github/workflows/backend-ci.yaml`, `openapi-contract-ci.yaml` | Mở rộng public seam được Owner đồng ý. PostgreSQL/Flyway/RLS thật; upstream kiểm soát chỉ được ghi là fault injection/component, không phải real-stack E2E. | Không chạy test mỗi slice; chạy chung cuối, sửa lỗi theo nguyên nhân và xác minh lại phần ảnh hưởng. |

## Seam và trình tự

Owner đã đồng ý seam: HTTP S01 cấp workload token; S02 API-069/070/071; HTTP S04 mapping/content/review/approval; module hash thuần với vector độc lập từ F3. Fixture DB chỉ chuẩn bị trạng thái; kết quả hành vi được kiểm qua seam công khai. Persistence/RLS/CAS kiểm thêm ở đúng adapter DB khi cần chứng minh invariant PostgreSQL.

Mỗi slice: commit test trước → contract/migration riêng nếu cần → đúng một commit production `(S) LIV-186 Slice N: ...`. Không trộn test vào production. Sau tất cả slice mới chạy bộ test cần thiết, rồi rà toàn diff theo AC-01–AC-38; báo PASS/FAIL/BLOCKED/NOT RUN.

## Phụ thuộc và bằng chứng còn thiếu

- Jira chỉ đọc: LIV-185 còn Validation và có link blocks LIV-186; LIV-186 To Do; LIV-125 To Do. Lệnh trực tiếp của Owner là căn cứ tiến hành phần C2 đã freeze; không tự cập nhật workflow Jira.
- S03 durable job/fence không có trên HEAD. Không được chứng minh complete snapshot commit bằng adapter đơn lẻ. Ghi rõ blocker này trong nghiệm thu nếu chưa có dependency tương thích.
- Không đọc private `.env` hay nội dung credential. Chưa xác minh dữ liệu DB triển khai thực tế; migration phải kiểm bằng upgrade fixture trước nghiệm thu.
- Đã chạy Maven/JDK 21, PostgreSQL 17, kiểm OpenAPI và review độc lập. Chưa có evidence GitHub thật, toàn luồng S01→S02→S03→S04 hoặc durable job fence. Chi tiết và checklist AC nằm trong Implementation Document liên kết bên dưới.

## Tiến độ mã sau kiểm thử và review (chưa nghiệm thu toàn bộ)

| Slice | Commit production | Bằng chứng đã có | Chưa chứng minh |
|---|---|---|---|
| 1 | `4083049` | HTTP + DB grant/binding tests PASS; token 60s, scope chính xác, nhiều grant độc lập. S02 enforce current binding tại execution (`7ff070f`), gồm replay và race tests | Còn thiếu approved current-grant/authz protocol cho receiver S02/S04 và current binding check tại S04; token với binding còn đúng chưa chứng minh immediate grant revocation. |
| 2 | `e652cc3` | Lifecycle/CAS/RLS/upgrade tests PASS; migration F1 giữ max hai counter qua nhiều tenant | Chưa có GitHub thật; fence durable job thuộc nền S03 chưa có. |
| 3 | `6c50b11` | HTTP manifest/exact blob tests PASS; race config (`cbf73b3`), exact-tree fallback (`78bf9e2`, `63b06f0`), file-kind (`618b3ad`), independent PR metadata (`0595b91`) và typed bounds (`a721d58`) | Rename+edit chưa có evidence vẫn PARTIAL; vượt configured metadata/tree/content bound trả UNAVAILABLE; chưa có real-provider acceptance. |
| 4 | `1a93447` | HTTP version assessment/history/RLS tests PASS; API-171 chỉ trả batch coverage | Section catalog chưa có nên chỉ trả mức document; không tự suy diễn section identity. |
| 5 | `87d4763` | F3 vectors, immutable DB origin/revision, mixed history, approval hash và negative provenance HTTP tests PASS | Chưa có ingress/producer contract S02/S05 để tạo AI/import version qua luồng thật. |
| 6 | `2768a58` | Typed HTTP adapter, >100 path, empty middle pages, scoped token, source/mapping recheck và correlation tests PASS | Adapter read-only; thiếu AnalysisJob/TargetAnalysisFence/caller lưu kết quả của LIV-125 và tích hợp thật bốn service. |

Test lần đầu được chạy sau khi cả sáu slice đã được viết. Chỉ chạy lại phần bị ảnh hưởng khi có lỗi hoặc sửa sau review. CI đã cập nhật S02 7 migration/11 RLS tables và S04 14 migration/17 RLS tables; số liệu được kiểm trên lab PostgreSQL thật. Không coi component/fault-injection test là nghiệm thu real-stack.

[Implementation Document và checklist AC-01–38](LIV-186-C2-Implementation-2026-12-07.md) là báo cáo bàn giao. LIV-186 chưa đủ điều kiện Done.

## Bổ sung reconcile với `develop` (`cdb27b04`, 11/12/2026)

Nhánh `feature/LIV-186-c2-completion-reconcile` (tách từ `origin/feature/LIV-186-c2-completion @ 1b211a82`) đã reconcile với `origin/develop @ cdb27b04` (sau khi `LIV-152`, `LIV-160`, `LIV-124`, `LIV-139`, `LIV-140`, `LIV-127`, `LIV-126`, `LIV-128` đã vào `develop`) để mở khóa phần tích hợp downstream (`LIV-127` M6.3):

- **Thay đổi reconcile:** dời migration S02 `V7 → V11__single_source_generation_and_snapshot_facts.sql`; đưa logic F1/fingerprint/binding-revision vào `SourceObservationCore.java` giữ nguyên `writeVerifiedWebhook` của `LIV-124`; giữ nested deadline của `SourceRequestExecutor`; gộp MapStruct + JavaParser/JPA/Flyway trong S03 `pom.xml`; cập nhật `.github/workflows/backend-ci.yaml` S02 (`11` migrations / `13` RLS tables), S04 (`14` migrations / `17` RLS tables).
- **Kiểm chứng trên nền `develop` mới (PostgreSQL 17, JDK 21):** `validate_gateway_openapi.py` PASS (152 API, 126 route, không lộ internal route); S01 `200/200` PASS; S02 `525` (`523` PASS, `2` `GitHubLiveIntegrationTests` SKIPPED, CI verify `11/13`); S03 `122/122` PASS; S04 `367/367` PASS (CI verify `14/17`).
- **Phần cố ý chừa lại (chưa đóng `LIV-186 = Done`):** (1) C2-D6 fresh grant/authz tại execution boundary S02/S04 (`AC-25`, `AC-26`); (2) S03 durable job / Kafka inbox / target fence `LIV-125` + wiring `LIV-127` (`AC-08`, `AC-17`, `AC-18`); (3) AI/External import ingress `S05`/`S02` (`AC-27`, `AC-28`); (4) real GitHub provider tests & full real-stack 4-service E2E (`AC-06`, `AC-10`); (5) `API-127` Publish guard downstream `LIV-123` (`AC-36`, một phần `AC-33`, `AC-37`).
