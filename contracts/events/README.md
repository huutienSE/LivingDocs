# C1 — RepositorySourceChanged v1 (FROZEN, LIV-185)

Owner chốt **C1 v1 ngày 06/12/2026** cho boundary **S02 → Kafka → S03**: taxonomy, envelope/payload, topic `livingdocs.repository.events.v1`, partition key, consumer group `livingdocs.s03.repository-events.v1` và identity rules trong tài liệu này. JSON Schema [v1](repository-source-event.v1.schema.json) dùng Draft 2020-12, đóng mọi object. S02 sở hữu topic và outbox; chưa có producer/consumer nghiệp vụ và không tạo topic nghiệp vụ trong LIV-185. Freeze C1 không chốt production retention/partition count hoặc DLT implementation; retry/DLT naming và retention phải duyệt khi triển khai LIV-124/125. C2 vẫn phải chốt PR comparison baseline và cách S02 cấp authoritative target generation trước khi hoàn thành producer/consumer.

## Từ GitHub sang intent

| Webhook đã xác minh | S02 chuẩn hóa | Điều kiện |
| --- | --- | --- |
| PR opened/synchronize/reopened | `PR_VERIFICATION`, `PULL_REQUEST`, `PR_BASE_HEAD` | Base là tracked branch, exact PR head SHA; preview không tạo official effect |
| Push tracked branch | `OFFICIAL_PROCESSING`, `TRACKED_BRANCH`, `PUSH_BEFORE_AFTER` | exact before/after; force push không giả định ancestor |
| Tạo tracked branch | `OFFICIAL_PROCESSING`, `INITIAL_ASSESSMENT` | Có exact head, không có base; chưa coi toàn bộ source là mới hoặc tự actionable |
| PR closed/merged | Không tạo official intent | Tracked push là một nguồn official; tránh hai official effects |
| PR edited/retargeted | Không auto-trigger v1 | Preview cũ phải fail closed khi revalidate; C2 xác định xử lý tiếp |
| Untracked push, unsupported action, branch deletion/zero head | Receipt ignored/lifecycle riêng | Không tạo source-change event |
| Fork PR | Chỉ nếu xác minh head repository identity và access | Không mặc định mở quyền truy cập |

S02 không đưa raw webhook thành canonical event. HMAC và binding được xác minh trước khi phát hành; `origin.producer` chỉ là metadata, không chứng minh authentication. `scope.repository` và `source.pullRequest.headRepository` dùng provider repository ID để phân biệt fork. PR exact comparison baseline/merge-base semantics thuộc C2, chưa được suy từ `baseSha` trong schema này.

## Field và điều kiện

| Nhóm | Required | Conditional |
| --- | --- | --- |
| Envelope | eventId UUID, eventType, schemaVersion=1, occurredAt RFC3339, correlationId UUID | causationId khi dẫn từ event khác |
| Origin | S02, GITHUB, deliveryId | deliveryId không thay eventId |
| Scope | tenantId, workspaceId, repositoryConnectionId, provider repository identity, bindingRevision, policyRevision | Chỉ là context; phải kiểm authority mới ở bước thực thi |
| Source chung | processingMode, targetKind, targetRef, targetGeneration, comparison.kind, exact headSha | targetGeneration do authoritative S02 target lifecycle cấp; source authority contract thuộc C2 |
| PR preview | `refs/pull/{number}/head`, PR number, baseRef, headRepository, PR_BASE_HEAD, baseSha | Không có isForcePush |
| Tracked push | `refs/heads/...`, PUSH_BEFORE_AFTER, baseSha, isForcePush | Không có pullRequest |
| Branch creation | INITIAL_ASSESSMENT, headSha | Không có baseSha, isForcePush hoặc pullRequest |

SHA là 40 ký tự hex lowercase, không nhận zero SHA. Ref giữ nguyên case; UUID lowercase canonical. Event không chứa source code, token, webhook secret, private key, user JWT, document content. Bất cứ field lạ nào bị schema từ chối. S02 chỉ gửi immutable context, S03 lấy source/authority hiện hành từ chủ sở hữu qua C2; event không tự chứng minh source currentness.

## Bốn lớp identity và ordering

1. **Provider delivery identity:** `deliveryId` trong scope provider/app, cho receipt và chống lặp webhook delivery; một delivery có thể sinh nhiều internal events về sau.
2. **Internal event identity:** `eventId` được tạo và lưu cùng outbox. Retry publish giữ nguyên eventId và toàn immutable payload. Cùng eventId khác payload là **CONFLICT**, không phải retry.
3. **Semantic fingerprint:** SHA-256 của UTF-8 JSON array không whitespace gồm `[tenantId, workspaceId, repositoryConnectionId, processingMode, targetKind, targetRef, comparison.kind, baseSha|null, headSha]`. Không dùng fingerprint này làm permanent global dedupe key.
4. **Logical occurrence key:** cùng array thêm `targetGeneration` cuối. Generation tăng theo **authoritative lifecycle của cùng target**; A→B, B→A, A→B là ba occurrences (fingerprint lần 1/3 giống nhưng occurrence key khác). S02 phải định nghĩa cấp generation atomically trong C2/LIV-124; S03 không tự suy từ timestamp, Kafka offset hoặc config revision.

Canonical JSON dùng thứ tự trên, UTF-8, `ensure_ascii=false`, không khoảng trắng, `null` cho base thiếu; SHA/UUID lowercase, ref case-sensitive. Không nối chuỗi bằng delimiter. Vector trong `tests/contracts/test_flow2_c1_contract.py` là đầu vào kiểm tương thích Java/Python. `partitionKey` dùng `v1:` + SHA-256 của array `[tenantId, workspaceId, repositoryConnectionId, targetKind, targetRef]`: cùng target vào cùng partition, PR và tracked branch khác key. Kafka chỉ giữ ordering **trong một partition**; outbox concurrency và worker completion vẫn có thể lệch thứ tự. Stale fencing dựa authoritative revision/SHA, không dựa Kafka order.

**Refinement LD-DEC-018 đã được chốt trong C1:** key EventType+Repo+SHA cũ chưa đủ phân biệt PR/official, base/head comparison và recurring transition. Hợp đồng trên mở rộng identity theo target lifecycle; cập nhật GOV-04 là công việc quản trị riêng, không sửa Confluence trong LIV-185.

## Reliability và trust boundary

```text
GitHub HMAC → S02 receipt + outbox (một DB transaction) → HTTP ACK
S02 relay → Kafka broker ACK → đánh dấu outbox published
S03 poll → validate schema/trust/authority context → inbox + admit/reconcile job
         (một S03 DB transaction) → commit DB → commit Kafka offset
S03 worker → fresh source/authority validation → AST/AI → persist outcome/fence
```

Broker tạm unavailable: outbox giữ pending, retry có giới hạn. ACK broker nhưng update outbox thất bại: publish lại **cùng eventId**. Crash S03 trước DB commit: Kafka redeliver; sau DB commit trước offset commit: inbox dedupe/reconcile. Offset chỉ commit đến contiguous prefix đã được DB chấp nhận bền vững trong partition. Không chạy AST/LLM dài trong poll loop. Invalid schema/poison message cần bounded retry rồi quarantine/DLT có correlation và repair path, không commit mất record trước durable disposition. Revoked/disconnected binding, denied authority và stale SHA phải được ghi trạng thái tường minh; không retry mù. Transport, outbox, worker và AI retry là bốn chính sách riêng. Không có distributed DB/Kafka transaction hay exactly-once end-to-end.

GitHub→S02 dùng HMAC; S02→Kafka và Kafka→S03 ở local hiện là PLAINTEXT dev network. Production cần broker ACL/TLS/SASL theo deployment. `tenantId` trong event không cấp quyền; S03 dùng workload identity, tenant-scoped DB RLS, fresh repository/source authority từ S01/S02 và document mapping từ S04 theo contract C2. Không giả user JWT cho background job.

Correlation dự kiến: `deliveryId → S02 receipt → eventId/outbox → Kafka topic/partition/offset → S03 inbox → AnalysisJobId → S05 executionId → S04 candidate/documentVersion`. Các downstream ID do service tương ứng tạo và lưu liên kết; không có trong event ban đầu. Header Kafka đề xuất `eventId`, `correlationId`, `schemaVersion`; payload là source of truth, header phải khớp payload. Structured logs ghi các ID và offset, không log raw webhook/secrets/source/document; không dùng ID làm high-cardinality metric labels. UI message eventId giúp tra S03 inbox/job khi LIV-125 tồn tại. Lag=0 chỉ chứng minh offset đã commit, không chứng minh AI/job hoàn thành.

## LIV-127 và C2/C3 prerequisites

Targeted read-only inspection `origin/feature/LIV-127-drift-classification`: V1 có `analysis_jobs` unique `(tenant_id, external_job_key)`, trạng thái khởi tạo `CLAIMED` cần attempt/lease và tenant RLS; V2 có `target_analysis_fences` unique `(tenant, connection, targetKind, targetRef)` với `latest_source_revision`. **Reuse**, không tạo V1/V2 cạnh tranh.

| C1 v1 | LIV-127 artifact | Việc cần làm ở LIV-125/C2 |
| --- | --- | --- |
| tenant/workspace/connection | `analysis_jobs` cùng scope, S03 tenant RLS | Map trực tiếp, set transaction-local tenant context |
| `PULL_REQUEST`, `refs/pull/N/head` | `target_kind`, `target_ref` | Map tường minh S02 `PR` → S03 `PULL_REQUEST` |
| PR_BASE_HEAD / PUSH_BEFORE_AFTER | `REVISION_COMPARISON`, `comparison_before_sha`, `authoritative_target_sha` | Map base/head, đối chiếu exact snapshot C2 |
| INITIAL_ASSESSMENT | `INITIAL_ASSESSMENT`, before SHA null | Không suy toàn bộ source mới/actionable |
| occurrence key | `external_job_key` unique per tenant, max 160 | 64 hex là phương án mapping cho LIV-125; reconcile durable admission với `CLAIMED`/attempt/lease, không tạo job trùng |
| targetGeneration | V2 `latest_source_revision` fence | Revalidate authoritative revision/SHA rồi mới fence; không copy Kafka value mù |
| policy/binding revision | `config_revision`, `declared_scope_completeness` | Không đồng nhất các field này; C2 chốt config/scope semantics |

C2 phải chốt PR baseline/merge-base, API-069/070/071 source snapshots, exact diff, S04 mapping/version, source authority/generation, revalidation, và gap hiện tại API-070 chỉ cho `workload:s04`. C3 phải chốt S05 execution/status/result, Data Gate, deadline, evidence references. Không nhét C2/C3 payload vào C1.

Chạy `python scripts/validate_flow2_c1.py` và `python -m unittest discover -s tests/contracts -p 'test_flow2_c1_contract.py'` sau khi cài `tests/requirements-flow2.txt`. Schema/fixture tests **không** chứng minh production outbox, inbox hay GitHub→AnalysisJob E2E.

## DocumentPublished v1 (LIV-131)

S04 records [DocumentPublished](document-published.v1.schema.json) in the same transaction as publication and audit.
Only S04 may publish to `livingdocs.document.events.v1`. S03 consumes as `livingdocs.s03.document-events.v1`.
Use UTF-8 JSON with Kafka key `v1:` followed by lowercase SHA-256 of the compact JSON array
`[tenantId,workspaceId,repositoryConnectionId,documentId]`. Retry with the original eventId and bytes.
If present, eventId, correlationId and schemaVersion headers must match the payload.

S04 increments aggregateRevision under a document lock per (tenantId, documentId) across all versions.
It is independent of the version's optimistic lock. documentVersion is the positive version number.
Normalize PR numbers to PULL_REQUEST and refs/pull/{number}/head. Keep branch refs case-sensitive.
An empty sourceLinks array is valid for publication but cannot resolve a drift issue.

S03 checks the published SHA with S02 and matches links to open issues in the same scope.
The inbox rejects conflicting payloads and fences older revisions. Invalid records require durable
quarantine before offset acknowledgement. Temporary authority outages require redelivery.
