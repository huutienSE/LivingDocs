# LIV-143 — API-113 Submit Draft

**Cập nhật:** 03/12/2026, UTC+7.
**Nhánh:** `feature/LIV-143-s04-submit-draft-for-staff-review`.
**Trạng thái:** đã triển khai và kiểm chứng chức năng trên local với S01/S02 thật; chưa xác nhận CI và reviewer tại commit cuối.

## Phạm vi triển khai

`POST /api/v1/document-versions/{versionId}/submit` đưa Draft vào `IN_REVIEW / STAFF_REVIEW`, gồm cả resubmit sau khi được trả về Draft. Nhánh đã nhận develop `b39a6f2` qua merge `ef09c2c`.

| Hạng mục | Hành vi đã triển khai |
| --- | --- |
| Authentication | S04 xác minh JWT S01: signature, issuer, audience và expiry |
| Authorization | API-038 cung cấp scope hiện hành; yêu cầu DEVELOPER + DOCUMENT_AUTHOR + WORKSPACE_VIEW, đúng tenant/workspace/repository |
| Fresh authorization | Xin Service JWT và gọi API-039 với action DOCUMENT_AUTHOR, kể cả exact replay |
| State/evidence/binding | Chỉ nhận DRAFT có reviewStage null, evidence khả dụng và source binding đã lưu đầy đủ khi gắn repository |
| Concurrency | Strong If-Match; thiếu trả 428, revision sai trả 412; khóa version/scope trước ghi |
| Idempotency | Cùng key/revision/note trả snapshot và ETag gốc; đổi payload với key cũ trả 409 |
| Persistence | JPA/Flyway/RLS; state, submit receipt, response snapshot và audit cùng commit hoặc rollback |
| Audit | Lưu actor, submission ID, revision/stage, evidence, source binding, correlation và fresh authorization decision |

Read transaction đóng trước khi gọi S01. Write transaction khóa và kiểm lại scope/state/revision, sau đó ghi nguyên tử. Replay vẫn kiểm quyền hiện hành trước khi trả snapshot. Submit kiểm source binding đã lưu, không tự đổi binding theo GitHub head mới.

## Kết quả kiểm thử

Môi trường: Gateway, S01, S02, S04 và PostgreSQL local thật. Developer test được provision qua API S01; repository grant được verify qua S01 → S02, không đặt VERIFIED bằng SQL. Draft/evidence là dữ liệu test chuẩn bị riêng; các case thiếu dữ liệu/sai scope là input negative có chủ đích. Bộ test không nghiệm thu quy trình tự tạo Draft.

| Kiểm tra | Kết quả |
| --- | --- |
| Regression sau merge | 102 tests, 0 failure/error/skip; BUILD SUCCESS 03/12/2026 14:00:08 UTC+7; `backend/document-governance-service/target/liv143-develop-live-verify.log` |
| Submit hợp lệ | 200 DOCUMENT_SUBMITTED; STAFF_REVIEW revision 1; một receipt và một audit |
| Replay/idempotency | Exact replay giữ response/ETag và không ghi thêm; payload khác cùng key trả 409 |
| Resubmit | Cùng version trở lại STAFF_REVIEW; giữ các receipt/audit trước đó |
| Restart | Dữ liệu và snapshot replay giữ nguyên sau restart S04 |
| Quyền hiện hành | Sai role hoặc role Developer bị thu hồi trả 403; DB không đổi |
| JWT | Thiếu, malformed và JWT thật bị sửa signature đều bị chặn 401; direct S04 trả UNAUTHENTICATED và Problem body đúng |
| If-Match | Thiếu 428; malformed/weak/wildcard 400; tag version khác hoặc revision sai 412 |
| Key/body | Thiếu/sai/quá dài key; body thiếu, JSON lỗi, field lạ, note sai kiểu/quá dài trả 400; Content-Type sai trả 415 |
| Scope | Tenant khác 404; workspace/repository không được cấp quyền 403 |
| Evidence/binding | Thiếu evidence trả 422 SUBMIT_EVIDENCE_REQUIRED; thiếu config binding trả 422 SOURCE_EVIDENCE_INSUFFICIENT |
| Guard + DB readback | Lượt đầy đủ 26 checks PASS; các request bị từ chối không đổi state/receipt/audit |
| Đồng thời cùng key | Hai response 200 giống nhau; chỉ một transition/receipt/audit |
| Đồng thời khác key | Một 200, một 412; chỉ một transition/receipt/audit |
| S01 outage/recovery | Khi dừng S01: 503 AUTHORIZATION_UNAVAILABLE, DB không đổi. Khôi phục rồi Submit: 200, một receipt/audit |
| S02 outage/recovery | Khi dừng S02: 403 FORBIDDEN_SCOPE, DB không đổi. Sau khôi phục có một lần 403; kiểm độc lập khi effective scope phục hồi rồi Submit: 200 |
| Newman Submit | 6 requests / 6 assertions PASS trên Draft mới; lượt chạy lại key cũ chỉ chứng minh replay/conflict |
| Newman Guards | 27 requests / 27 assertions PASS, không skip; kiểm security denial của Gateway, không chứng minh Gateway Problem envelope đạt chuẩn |
| Static Gateway/OpenAPI | 128 catalog APIs / 104 exact public method-path / 26 route groups; không expose internal endpoint |

Bằng chứng chi tiết nằm trong [manifest LIV-143](LIV-143-test-evidence.json), mục `realSubmitIntegration20261203` và `extendedLiveChecks`. Các kết quả cũ trong manifest là lịch sử, không thay thế lượt tích hợp hiện tại. Lượt guard từng bị 403 trước khi tới kiểm binding và lượt S02 recovery đầu thất bại đều được giữ riêng trong evidence.

## Giới hạn và findings liên quan trực tiếp

| Hạng mục | Hiện trạng / tác động |
| --- | --- |
| Repository binding | Đã tích hợp và kiểm chứng S01 → S02. Document có repositoryConnectionId và grant hợp lệ đã Submit thành công; không chờ thêm field trong API-039 |
| Document không gắn repository | API-039 hiện bắt buộc repositoryConnectionId cho DOCUMENT_AUTHOR; S04 chặn trường hợp null. Đây là phạm vi chưa hỗ trợ, không phải lỗi thiếu ID của bộ test đã chạy |
| Gateway 401 | Thiếu/sai JWT bị chặn đúng nhưng Gateway không trả RFC 9457 Problem body/stable code. Direct S04 trả đúng. Finding thuộc Gateway; không kết luận error envelope toàn chặng đã đạt chuẩn |
| Lookup binding local | Đã tái hiện timeout S01 → S02 với budget 1.500 ms: 5/40 lookup có diagnostic bị bỏ repository scope, cả 5 khớp HttpTimeoutException tại client lookup. Đối chứng không diagnostic: 10/10 request khi đã ổn định có scope; 3/10 request ngay sau restart S02 bị bỏ scope. Grant không đổi |
| Thời điểm kiểm quyền | Fresh check chạy trước write transaction; không bảo đảm thu hồi quyền atomic xuyên S01 và commit S04 |
| Review/CI | Chưa xác minh CI/reviewer/QA tại commit cuối; local tests không thay các gate này |

Kiểm chứng lại ngày 03/12: JVM ghi `java.net.http.HttpTimeoutException: request timed out` tại `S02RepositoryBindingClient.lookup`, khớp timestamp cả 5 request mất scope trong lượt diagnostic. Sau mỗi vòng restart S02 có diagnostic, hai request đầu sau health UP timeout; tám request sau có scope đúng. Đã chạy đối chứng không diagnostic như bảng trên và khôi phục cấu hình gốc. Fingerprint toàn bộ repository grants trước/sau giống nhau. Đây là timeout của lookup dưới cấu hình local 0,5 CPU / 512 MiB và budget 1.500 ms; không phải grant bị mất hoặc thiếu repository ID. Kết quả không suy thành lỗi trên mọi máy, cũng không phải bằng chứng timeout đã được sửa. Tổng thời gian API-038 không được dùng làm latency riêng của S02 hoặc SLA.

## Cấu hình và chạy lại

- API-038: `S01_SUBMIT_ACCESS_CONTEXT_URI`, `S04_SUBMIT_ALLOW_INSECURE_HTTP`.
- Fresh: `S01_AUTHORIZATION_SERVICE_TOKEN_URI`, `S01_AUTHORIZATION_EVALUATION_URI`, `S04_AUTHORIZATION_WORKLOAD_SECRET_PATH`, `S04_AUTHORIZATION_ALLOW_INSECURE_HTTP`. Namespace chung ưu tiên alias Review.
- Workload S04 cần được phép authorization:evaluate / DOCUMENT_AUTHOR đúng scope. Secret riêng ngoài Git; HTTPS với CA tin cậy.
- Đã sửa .env local: URL auth chung sang HTTPS và đúng path secret; giữ insecure flag false. .env IntelliJ đã kiểm cấu hình; lượt runtime trong report chạy Docker.

[Collection API-113](../../tests/postman/liv143-submit.postman_collection.json): folder `06 Live Submit`, `07 Live Guards`. Runner, biến môi trường và case map xem [README S04](../../backend/document-governance-service/README.md). Runner cũ `test_api113_s01_integration.py` dùng controlled fixtures, không dùng làm bằng chứng live hiện tại.

```powershell
# Regression, từ backend/document-governance-service:
mvn -B -ntp verify

# Newman, từ repository root; credential/CA ở ngoài Git:
python scripts/run_api113_live_newman.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/submit.json
python scripts/run_api113_live_newman.py --environment C:/PRIVATE/LIV-143.environment.json --ca-file C:/PRIVATE/ca.crt --folder "07 Live Guards" --output C:/PRIVATE/guards-newman.json
```

`scripts/test_api113_live_guards.py` kiểm DB readback, concurrency và outage/recovery. Phase outages chủ động dừng rồi khôi phục S01/S02 local; không chạy trên môi trường dùng chung. Concurrency/recovery cần Draft chưa dùng; runner không reset dữ liệu.

Bundle local: `C:/Users/TP/LivingDocs-local-setup/liv143-live-20261203`. Environment manual có password trống và một Draft chưa tiêu thụ; credential, backup và raw logs giữ ngoài Git.

## Nguồn đối chiếu

| Nguồn | Xuất xứ và thời điểm | Giá trị bằng chứng |
| --- | --- | --- |
| [Jira LIV-143](https://huutiense25.atlassian.net/browse/LIV-143) | LivingDocsPro; reporter HAI NGUYEN XUAN; cập nhật 22/11/2026; đọc trực tiếp 03/12 | Nguồn scope/AC: Submit, guarded state, evidence/binding, ETag/idempotency, restart và audit; không chứng minh tests đã PASS |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository nội bộ; Git author huutienSE tại e32b1c3 ngày 14/11; snapshot 13/11 | Nguồn quy tắc JPA/Flyway/RLS, trusted/fresh authorization, response contract và test evidence; giữ nguyên tài liệu |
| [S01 contract](../../contracts/openapi/s01-identity.yaml), [S04 contract](../../contracts/openapi/s04-document.yaml) và code | Repository nhóm; đối chiếu trên LIV-143 sau merge develop b39a6f2 ngày 03/12 | Nguồn implementation/wire contract; API-039 còn nhãn IN_PROGRESS, nhưng repository-bound path đã kiểm thật |
| [Manifest LIV-143](LIV-143-test-evidence.json) và logs local | Các lượt thực thi ngày 03/12/2026, UTC+7; log/summary theo đường dẫn trong manifest | Bằng chứng chạy local có DB readback; chưa được reviewer/QA độc lập xác nhận, không thay CI |
