# Cấu hình cần áp dụng trên App LIV-122 hiện hữu

Đọc trực tiếp `GET /app` ngày 28/11/2026 bằng App JWT; chỉ lưu metadata công khai. App ID **5829464**, slug **livingdocs-s02-test-tientuiteen**, installation kiểm thử **183597993**. [Trang App](https://github.com/apps/livingdocs-s02-test-tientuiteen). Không cần tạo App mới.

| Mục | Hiện trạng đọc từ GitHub | Thiết kế B v1 đã duyệt |
| --- | --- | --- |
| Repository metadata | read | read |
| Repository contents | read | **write** |
| Repository pull_requests | read | **write** |
| Repository checks | Chưa khai báo | **write** |
| Webhook events | Rỗng | **push, pull_request** |

Đây là thay đổi App registration phục vụ toàn Flow 1. Source installation token của LIV-122 vẫn được S02 thu hẹp ở `contents:read`, `pull_requests:read` và một repository. Mở permission tại registration không được dùng để bỏ giới hạn token nguồn.

Sau khi Owner duyệt thay đổi cấu hình ngoài repository: cập nhật chính App này, chấp thuận bộ quyền mới trên installation kiểm thử, kiểm lại `GET /app` và installation metadata. Không tự thay App settings dựa trên quyền duyệt thiết kế; lượt duyệt v1 trước đó chỉ cho triển khai mã.

Browser consent còn cần các tham chiếu cấu hình: OAuth client secret file, callback HTTPS `/api/v1/integrations/github/authorization/callback`, completion HTTPS cùng browser origin, state/credential AES key rings riêng. Đây là phần khác với App private key đã dùng đọc SHA ở LIV-122. Không gửi nội dung secret qua chat. Các biến/đường dẫn mount nằm trong `.env.example` và [runbook](LIV-151-van-hanh-va-nghiem-thu.md).

**Không nhập callback local vào trường Webhook URL.** Với demo consent trên cùng máy, cấu hình **Callback URL** là `https://localhost:18443/api/v1/integrations/github/authorization/callback`. GitHub redirect trình duyệt của người dùng tới địa chỉ này. Webhook là request từ máy chủ GitHub, nên `localhost` ở trường **Webhook URL** bị từ chối. Trên App hiện hữu, GitHub chỉ hiện **Subscribe to events** khi **Webhook Active = on**; để đạt profile v1 (`push`, `pull_request`), phải có Webhook URL HTTPS công khai trước. URL cần trỏ tới receiver kiểm thử có webhook secret/HMAC, giới hạn payload và không ghi raw payload/token vào log. Receiver/tunnel chỉ phục vụ cấu hình và quan sát delivery; webhook ingest nghiệp vụ S02 chưa nằm trong E2E LIV-151, không diễn giải `GET /app` đúng events là đã kiểm thử xử lý webhook. Nếu không có public ingress, API-046 vẫn fail closed theo contract; không điền URL giả hoặc tắt kiểm tra profile để vượt qua.

Demo tạm dùng `tests/e2e/github_webhook_demo_receiver.py` trên `127.0.0.1:18444` và Cloudflare Quick Tunnel trỏ **chỉ** vào cổng đó; URL `*.trycloudflare.com` thay đổi mỗi lần chạy. Receiver chỉ trả `204` cho `ping`/`push`/`pull_request` và các event `installation` mặc định có `X-Hub-Signature-256` hợp lệ rồi bỏ payload, không chuyển vào Gateway/S02. Secret được tạo riêng ở `target/.../webhook-secret.txt` (Git ignore); người quản trị tự nhập **chuỗi token một dòng** vào **Webhook secret** trên GitHub, không chỉnh file thành giá trị ngắn. Receiver có thể khởi động lại với `--secret-path` để giữ nguyên secret. Trước khi điền URL vào GitHub, kiểm `/health` qua tunnel trả `204` và POST thiếu HMAC trả `403`. Sau khi đổi secret, redelivery của `ping` cũ có thể giữ nguyên chữ ký cũ; cần delivery **mới** để xác minh secret mới. Khi kết thúc demo phải tắt webhook hoặc thay bằng ingress lâu dài; URL tunnel cũ sẽ hết hiệu lực. Cloudflare Quick Tunnel chỉ dành cho development/test theo [tài liệu Cloudflare](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/); chữ ký dùng [HMAC-SHA256 theo GitHub](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries).

Khi App metadata chưa khớp profile, API-046 trả 503 `GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE` theo thiết kế fail closed. Không đổi code để giả vờ App đã có quyền write/checks hoặc browser consent đã chạy.
