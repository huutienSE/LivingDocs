# LIV-122 · Kế hoạch tích hợp JWT dịch vụ

S01 đã có API cấp JWT dịch vụ (Service JWT), ký RS256, hiệu lực 60 giây và công bố bộ khóa công khai (JWKS). S02 xác minh chữ ký và các ràng buộc do S01 ký trước khi chạy nghiệp vụ. Hai API nội bộ áp dụng hồ sơ S01 hiện có gồm `iss`, `sub`, `aud`, `token_use`, `operation`, `http_method`, `http_path`, `tenant_id`, `workspace_id`, `repository_connection_id`, `iat`, `nbf`, `exp` và `jti`.

| Lát cắt | Luồng và điểm quan sát | Bằng chứng để chốt |
| --- | --- | --- |
| 1. Tra SHA qua API-069 | S03 xin JWT từ S01 → S02 xác minh JWKS và quyền `source:resolve` → tra đúng phạm vi → đọc đầu nguồn. | HTTP trả `SOURCE_RESOLVED` với SHA đúng. Mã sai hoặc hết hạn trả 401, lời gọi sai tuyến hoặc ID kết nối sai trả 403. |
| 2. Xác minh SHA qua API-070 | S04 xin JWT → S02 xác minh quyền `source:validate` → đối chiếu cấu hình và SHA → ghi quan sát rồi trả bằng chứng. | SHA hiện hành trả `PASS/CURRENT`. SHA cũ trả 409, đích không tồn tại trả 404, nguồn không xác minh được trả 503. Mã hết hạn trong lúc chờ phải dừng ghi hoặc cấp bằng chứng tùy điểm phát hiện. |
| 3. Nghiệm thu môi trường | S01 cấp JWT thật → kiểm HTTPS nội bộ → S02 gọi GitHub App và PostgreSQL thật → đối chiếu hợp đồng và ghi bằng chứng tái lập. | Ghi commit, cấu hình, kết quả từng ca đúng/sai, nguồn đổi từ A sang B và đo thời gian toàn tuyến theo HLD §10.5. Ghi rõ ca bị chặn hoặc chưa chạy. |

Mỗi lát cắt có một commit cục bộ sau khi kiểm thử. Ca gọi S01 thật cần bộ đăng ký workload S03/S04, cấu hình TLS và kết nối kho đã cấp quyền truy cập. Không ghi khóa riêng, JWT hay mật khẩu vào kết quả kiểm thử.

[Bàn giao JWT từ S01](../authorization/LIV-138-pr2-service-jwt-fresh-authorization.md) · [Hợp đồng OpenAPI S02](../../../contracts/openapi/s02-repository.yaml)
