# Test nhanh trước khi merge (Windows và macOS)

Chạy từ thư mục gốc của repository. Cần Docker Desktop đang chạy, Java 21, Python 3 và `backend/repository-integration-service/.env` đã điền cấu hình S02 thật. GitHub App phải còn quyền đọc repository thử; thư mục private key trong `.env` phải tồn tại trên máy đang chạy. `LIV122_TEST_REF` là nhánh có binding `ACTIVE`; `LIV122_TEST_EXPECTED_SHA` là **HEAD hiện tại của chính nhánh đó**, không lấy SHA từ nhánh khác. Điền `LIV122_TEST_OTHER_WORKSPACE_ID` khác workspace chính để cả hai ca đều chạy.

| Máy | Lệnh trong terminal tại gốc repo |
|---|---|
| Windows, PowerShell | `python scripts/run_s02_live_tests.py --verify` |
| macOS, Terminal | `python3 scripts/run_s02_live_tests.py --verify` |

Nếu tên container PostgreSQL khác `livingdocs-postgres-1`, thêm `--source-container TEN_CONTAINER`. Trên Windows có thể dùng `py -3` thay `python`. Kiểm tra `java -version` ra Java 21 và `docker info` chạy được trước khi bắt đầu.

Script kiểm tra binding trên PostgreSQL nguồn, tạo **database thử riêng**, chạy migration bằng `ld_s02_migrator`, chép metadata của đúng binding thử, chạy hai ca GitHub thật rồi chạy toàn bộ `mvn verify` với live test bật. Script tự xóa database thử; database nguồn và `.env` không bị sửa. Nếu database nguồn có migration cũ lỗi, script vẫn dùng dữ liệu binding của nó để tạo database thử sạch. Không xóa Docker volume khi dọn dẹp.

**Lưu ý môi trường hiện tại:** database Docker nguồn đang ở Flyway V5 sau lần thử trực tiếp trước đó; V6 backfill gặp FORCE RLS trên dữ liệu cũ. Đừng khởi động service mới trỏ vào database này trước khi xử lý đường nâng cấp V6. Việc chạy script ở trên vẫn an toàn vì migration chạy trên database thử mới.

Kết quả cần thấy `LIVE PASS: 2 tests, 0 failures, 0 errors, 0 skips` và `FULL VERIFY PASS` với **0 failures, 0 errors, 0 skips**. Báo cáo nằm trong `backend/repository-integration-service/target/live-demo-*/surefire-reports`; lỗi Maven nằm trong `bootstrap.log`, `live.log` hoặc `verify.log` cùng thư mục. Đừng chia sẻ `.env`, private key hoặc log có thể chứa cấu hình nhạy cảm.

Hai live test kiểm tra Source Resolve/Validation với GitHub và PostgreSQL thật: HEAD khớp, SHA sai bị từ chối, cùng tenant khác workspace không thấy connection. Chúng **không** chứng minh webhook HTTP ACK, transactional outbox, Kafka hay S03. Giới hạn ingress D15 được kiểm tra trong `WebhookIngressLimitsTests`; endpoint API-068 production vẫn bị chặn.
