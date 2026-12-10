# LIV-160/161 + LIV-124 — S02 implementation

Nhánh local: `feature/LIV-160-161-124-tracked-branches-webhook-foundation`. Phạm vi: API-057/058 và webhook ingress foundation. API-068 vẫn trả 503; transactional outbox, Kafka producer và S03 inbox/consumer thuộc bước tiếp theo.

## Hành vi đã triển khai

| Phần | Kết quả |
|---|---|
| API-057 | Đọc các ref đang track và default branch riêng; trả config revision tổng hợp; kiểm tra quyền READ qua S01 API-039. |
| API-058 | Thay toàn bộ tập ref với CAS; cùng tập là no-op kể cả revision kỳ vọng cũ. Kiểm tra repository/installation/ref trước transaction; cập nhật config và audit cùng transaction. |
| V8–V10 | Tách binding security revision khỏi config revision; thêm policy authority clock và provider-identity directory có RLS. CI kỳ vọng 10 migration, 13 bảng RLS, đã đối chiếu trên PostgreSQL thật. |
| Webhook foundation | HMAC SHA-256 trên raw body, kiểm tra binding theo tenant, phân loại push/PR, tạo proposal bất biến. D15 giới hạn mặc định 256 KiB body, 64 headers, 16 KiB headers; thời gian tổng tối đa 8 giây qua đọc body, parse và chuẩn bị proposal. Các giới hạn có thể cấu hình. |
| Source observation | Core tham gia transaction do caller sở hữu; API-069/070 tiếp tục dùng wrapper `REQUIRES_NEW`. Không tạo receipt/outbox hoặc ACK thành công trong PR này. |

Sáu business slice gốc: `26ebdad` (read), `f7f0504` (configure), `0fcfe03` (policy), `6e664bc` (HMAC), `0446780` (routing), `3570faf` (observation core). Sửa tiếp theo: `3bb3e55` (CI counts), `082454c` (D15), `7272909` (test tái hiện race slot), `2ca6f1d` (trả slot trước khi báo request hoàn thành). Logic `SourceResolveService` và `SourceValidationService` không bị đổi để chạy live test.

## Kiểm thử trước merge

- D15 focused: **18/18 PASS**, gồm size boundary, headers lỗi, body chậm và một deadline chung.
- Hai `GitHubLiveIntegrationTests`: **2/2 PASS, 0 skip**, dùng GitHub App và PostgreSQL thật. Kiểm tra HEAD/SHA và cách ly workspace; đây không phải webhook HTTP E2E.
- GitHub CI trên PR #71 ở SHA `919159e` phát hiện một lỗi: `WebhookIngressLimitsTests` bị từ chối slot sau request đã hoàn thành. Test hồi quy đỏ trước sửa; sau sửa, nhóm focused **10/10 PASS**. CI trên hai commit mới chưa chạy.
- Full `mvn verify` sau sửa với live test bật trên database mới: **463/463 PASS, 0 lỗi, 0 skip**; JAR đóng gói thành công. Báo cáo: `backend/repository-integration-service/target/live-demo-3e36668b4433/surefire-reports/`.
- Database thử được tạo riêng rồi xóa sau lượt chạy. Container proxy tạm đã dừng; Docker volume nguồn và `.env` được giữ nguyên.

### Chạy lại trên Windows hoặc macOS

Cần Docker Desktop, Java 21, Python 3 và `backend/repository-integration-service/.env` với GitHub App/key, binding thử đang ACTIVE, `LIV122_TEST_OTHER_WORKSPACE_ID` khác workspace chính. `LIV122_TEST_EXPECTED_SHA` phải là HEAD hiện tại của đúng `LIV122_TEST_REF`.

| Hệ điều hành | Lệnh tại gốc repo |
|---|---|
| Windows PowerShell | `python scripts/run_s02_live_tests.py --verify` |
| macOS Terminal | `python3 scripts/run_s02_live_tests.py --verify` |

Nếu container PostgreSQL không tên `livingdocs-postgres-1`, thêm `--source-container TEN_CONTAINER`. Kết quả đạt khi thấy `LIVE PASS: 2 tests` và `FULL VERIFY PASS` với 0 lỗi/skip. Runner dùng database thử riêng và không sửa database nguồn.

## Nghiệm thu Jira

- LIV-160/161 còn cần bằng chứng Technical Lead gọi API-057/058 trên stack thật, cập nhật GitHub test repo rồi đọc lại cấu hình qua API-057, cùng Postman/Newman theo DoD. Hai live test ở trên kiểm Source Resolve/Validation, không thay thế các bước này.
- LIV-124 còn cần webhook thật được chấp nhận, dedupe, transactional outbox/publisher và bản ghi có thể retry khi broker lỗi. Foundation trong PR này chưa đáp ứng toàn bộ acceptance criteria của ticket.

## Giới hạn và việc tiếp theo

Lượt thử trực tiếp trước đó đưa database Docker nguồn từ V3 lên V5; V6 backfill trên dữ liệu cũ lỗi dưới FORCE RLS và đã rollback. Nếu đây là dữ liệu thử có thể bỏ, tạo database mới: migration V1–V10 đã qua trên database mới. Nếu phải giữ dữ liệu cũ, xử lý đường nâng cấp V6 trước khi dùng service mới với database đó.

PR tiếp theo cần dùng cùng deadline còn lại, kiểm tra lại binding/policy/source evidence trong transaction, gọi `SourceObservationCore.writeVerifiedWebhook`, rồi ghi receipt, occurrence và outbox **cùng transaction**. Chỉ ACK sau khi commit bền vững. Gateway webhook E2E, durable ACK, outbox, Kafka và S03 chưa được chứng minh ở PR này.
