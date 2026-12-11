# LIV-140 — Setup đăng nhập GitHub

Cập nhật: 11/12/2026. Áp dụng cho [LIV-140](https://huutiense25.atlassian.net/browse/LIV-140), trên nền LIV-139/V18 đã merge vào develop (`613f1b4`, PR #77). Hướng dẫn này dùng chung cho Windows, macOS và Linux; khác nhau ở đường dẫn file env và cách khởi động ứng dụng.

## 1. Điều kiện đã có

S01/Gateway/frontend đã chạy được; dùng lại DB, JWT keys, login-rate pepper và Redis theo [setup S01](LIV-138-s01-authority-and-testing.md). Context key và cấu hình OAuth nền xem [LIV-139](LIV-139-oauth-foundation.md#setup-nền-lần-đầu). **Không tạo lại các khóa khi chỉ cấu hình GitHub hoặc restart.**

Browser origin local dùng `https://localhost:3000`. Máy chưa có HTTPS frontend làm [HTTPS local lần đầu](github-oauth-local-https.md); máy đã có thì bỏ qua. Các prerequisite migration/DB được dẫn tại tài liệu LIV-139, không chạy lại bootstrap trong bước này.

## 2. Tạo GitHub OAuth App

Vào GitHub **Settings → Developer settings → OAuth Apps → New OAuth App**:

| Trường | Giá trị local |
| --- | --- |
| Application name | LivingDocs S01 Login — Local |
| Homepage URL | `https://localhost:3000` |
| Authorization callback URL | `https://localhost:3000/api/v1/auth/github/callback` |
| Wildcard callback matching | Tắt |
| Device flow | Không bật |

Bấm **Register application**, lấy **Client ID**, rồi **Generate a new client secret**. Nếu đã có app và credential local hợp lệ thì dùng lại. Đây là OAuth App phục vụ **S01 login**, tách với GitHub App installation/repository của S02.

Luồng yêu cầu `read:user` và `user:email`, không cần quyền repository. Tài khoản GitHub đăng nhập lần đầu phải có email **primary đã verified**. Giữ callback chính xác; `/auth/oauth/complete` là trang frontend, không phải callback đăng ký với GitHub.

## 3. Điền env

Mở file env backend private ngoài Git; trên máy đã setup, sửa file đang dùng thay vì tạo bản khác:

| Hệ điều hành | Vị trí local đề xuất |
| --- | --- |
| Windows | `%LOCALAPPDATA%\LivingDocs\secrets\s01-github-login\s01.env` |
| macOS | `~/Library/Application Support/LivingDocs/secrets/s01-github-login/s01.env` |
| Linux | `${XDG_CONFIG_HOME:-~/.config}/LivingDocs/secrets/s01-github-login/s01.env` |

Điền các giá trị sau bằng editor:

```dotenv
S01_GITHUB_CLIENT_ID=YOUR_CLIENT_ID
S01_GITHUB_CLIENT_SECRET=YOUR_CLIENT_SECRET
S01_OAUTH_ORIGIN=https://localhost:3000
S01_OAUTH_COMPLETION_URI=https://localhost:3000/auth/oauth/complete
S01_OAUTH_SECRETS_DIR=/absolute/path/to/existing/context-directory
```

`S01_OAUTH_SECRETS_DIR` trỏ **thư mục đã chứa `oauth-context.key` của LIV-139**. Giữ đường dẫn hiện hữu nếu máy đã setup; dùng đường dẫn tuyệt đối thực tế, không để literal `~` hay `$HOME` trong giá trị mount. Windows có thể dùng `C:/Users/.../context`. Credential chỉ đưa vào backend; không đưa Client Secret vào `VITE_*`, Git hoặc Postman collection.

Frontend bật cờ trong nguồn env đang dùng:

```dotenv
VITE_GITHUB_LOGIN_ENABLED=true
```

## 4. Áp dụng cấu hình

- **Đã dùng Compose OAuth:** giữ nguyên danh sách Compose files/override và đọc thêm file private `s01.env` bằng `--env-file`. Sau khi sửa credential/env phải **recreate S01** để nhận giá trị mới; `restart` đơn thuần không cập nhật environment container.
- **Lần đầu bật GitHub bằng Compose:** thêm [`oauth-github.compose.yaml`](../../../infrastructure/docker/oauth-github.compose.yaml) ở cuối danh sách file của stack hiện có. Overlay đặt profile `db,oauth-github`, bật S01/Gateway login, cookie Secure, allowed origins và mount context key chỉ đọc. Recreate S01/Gateway; giữ override port/TLS/JWT và DB volume đang dùng.
- **Chạy ngoài Compose:** cấu hình [OAuth nền LIV-139](LIV-139-oauth-foundation.md#cấu-hình), bật Spring profile `db,oauth-github` cho S01, đặt `GATEWAY_GITHUB_LOGIN_ENABLED=true` và `GATEWAY_ALLOWED_ORIGINS` cùng origin HTTPS. Cấp Client ID/Secret và key path cho process S01.
- **Frontend:** restart Vite sau khi đổi env; bản deploy cần bật cờ trước khi build. Nếu chỉ đổi Client Secret backend thì không cần build lại frontend. Build S01 image chưa đồng nghĩa chạy tests vì Dockerfile dùng `-DskipTests`.

Với domain khác, thay đồng bộ homepage/callback GitHub, `S01_OAUTH_ORIGIN`, completion URI và allowed origins. Giữ frontend cùng `/api` trên một origin HTTPS; `/api/*` proxy đến Gateway, `/auth/oauth/complete` trả SPA. Bản deploy dùng ingress/certificate của môi trường; `VITE_GATEWAY_URL` chỉ phục vụ proxy Vite dev, không tạo proxy trong bundle `dist`. Nên dùng credential riêng cho staging/production.

## 5. Kiểm tra nhanh

Mở `https://localhost:3000/login` → **Đăng nhập bằng GitHub** → Authorize:

1. Start trả 200; callback 303 về `/auth/oauth/complete`; POST completion trả 200, không có JWT trên URL.
2. API-038 qua Gateway trả 200. User mới đến onboarding, chưa có tenant/role tự động; đăng nhập lại dùng cùng Identity theo GitHub numeric ID.
3. Reload giữ phiên; logout rồi reload không phục hồi phiên đã logout.
4. Cancel consent hiển thị thông báo hủy, không tạo phiên mới. Nếu GitHub tự bỏ qua consent, thu hồi authorization của đúng app local trong **Settings → Applications → Authorized OAuth Apps**, rồi thử lại; không cần đổi Client Secret.

| Lỗi thường gặp | Kiểm tra |
| --- | --- |
| Không có nút GitHub | Cờ frontend và restart/build sau khi đổi env |
| Start 401/404 | S01 profile, Gateway flag, overlay và container đã nhận cấu hình mới |
| Certificate không tin cậy | [HTTPS local](github-oauth-local-https.md); không bỏ qua TLS verification |
| Callback/completion thất bại | Callback chính xác, cùng hostname/scheme/port; Origin/CSRF/cookie. Không bắt đầu flow ở Postman rồi hoàn tất trong browser |
| Email unverified/conflict | Verify primary email; không tự link account trùng email |

Checklist chi tiết để chạy trọn luồng nằm trong [E2E GitHub OAuth](LIV-140-github-oauth-e2e.md). Test suite và ma trận happy/bad case nằm trong [test evidence](LIV-140-test-evidence.json); kết quả GitHub thật và giới hạn case fixture nằm trong [live evidence](LIV-140-live-evidence.json). Postman smoke/negative: [`liv140-github-login.postman_collection.json`](../../../tests/postman/liv140-github-login.postman_collection.json), dùng cùng HTTPS `baseUrl`/`origin` và trust CA; collection không thay browser consent. Không chia sẻ code/state/cookie/token hoặc full HAR/report thật.

Để tắt GitHub login: bỏ OAuth overlay, đặt S01/Gateway flags về false, S01 profile về `db`, rồi recreate phần liên quan; tắt cờ frontend và restart/build lại. Giữ DB và các khóa hiện hữu.

## Nguồn và kiểm chứng

| Nguồn | Tác giả/nơi đăng/thời gian | Mức xác thực |
| --- | --- | --- |
| [GitHub: đăng ký OAuth App](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/creating-an-oauth-app), [authorization](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps) | GitHub Docs chính chủ; không ghi tác giả cá nhân/ngày cập nhật; đối chiếu 11/12/2026 | Nguồn sơ cấp cho đăng ký app/luồng authorize; cấu hình cụ thể đối chiếu với code và live evidence |
| `application-oauth-github.yaml`, `oauth-github.compose.yaml`, `frontend/vite.config.ts` | Source repository; tác giả/lịch sử theo Git, đối chiếu 11/12/2026 | Nguồn trực tiếp cho profile, env, mount và proxy; không suy ra đã deploy mọi môi trường |
| [Live evidence](LIV-140-live-evidence.json) | Kết quả kiểm tra local ghi ngày 11/12/2026 | Login/Cancel/relogin/refresh/logout GitHub thật trên Windows đã được ghi nhận; không xác nhận macOS/Linux/staging/production đã PASS |
