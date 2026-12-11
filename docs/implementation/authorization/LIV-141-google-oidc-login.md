# LIV-141 — Setup đăng nhập Google

Cập nhật: 11/12/2026. Áp dụng cho [LIV-141](https://huutiense25.atlassian.net/browse/LIV-141). Phương án Google OIDC, scope `openid email`, cùng origin HTTPS và không tự liên kết theo email đã được duyệt trong phiên triển khai ngày 11/12/2026.

Thiết kế, luồng xử lý, phần tái sử dụng và danh sách file triển khai xem [Thiết kế và triển khai Google OIDC](LIV-141-google-oidc-implementation.md).

## Điều kiện đã có

Dùng lại DB/V18, JWT, Redis, session và OAuth context key theo [LIV-139](LIV-139-oauth-foundation.md#setup-nền-lần-đầu). Không tạo lại khóa khi thêm provider. Máy chưa có HTTPS frontend làm theo [HTTPS local](github-oauth-local-https.md); các hệ điều hành dùng cùng callback và biến env, chỉ khác đường dẫn file.

## Tạo Google OAuth Client

Trong Google Cloud Console, chọn project dành cho ứng dụng → **Google Auth Platform → Clients → Create client**:

| Trường | Local |
| --- | --- |
| Application type | Web application |
| Name | LivingDocs S01 Login - Local |
| Authorized JavaScript origins | Để trống; S01 dùng authorization code ở backend |
| Authorized redirect URI | `https://localhost:3000/api/v1/auth/google/callback` |

Lưu Client ID/Secret vào file private ngoài Git ngay khi tạo; Google có thể chỉ hiển thị secret một lần. Không đưa secret vào `VITE_*`, chat, Git hay Postman. Chỉ cần đăng nhập cơ bản `openid email`; không thêm quyền Gmail/Drive, offline access hoặc service account.

Nếu project chưa cấu hình consent, hoàn tất Branding/Audience cho ứng dụng. Với môi trường thử nghiệm dùng External/Testing; kiểm tra Test users nếu Google yêu cầu. Tên client chỉ hiện trong Console; tên trên consent lấy từ Branding. Branding/Audience dùng chung trong project, nên không đổi cấu hình của ứng dụng khác chỉ để chạy local. Staging/production dùng client và callback riêng, không wildcard.

## Điền env

Backend S01, trong nguồn env private đang dùng:

```dotenv
S01_GOOGLE_CLIENT_ID=YOUR_CLIENT_ID
S01_GOOGLE_CLIENT_SECRET=YOUR_CLIENT_SECRET
S01_OAUTH_ORIGIN=https://localhost:3000
S01_OAUTH_COMPLETION_URI=https://localhost:3000/auth/oauth/complete
```

Chạy S01 ngoài Compose: bật profile `db,oauth-google`, `S01_OAUTH_ENABLED=true` và context key/origin/cookie Secure theo LIV-139. Nếu dùng cả GitHub, profile là `db,oauth-github,oauth-google`; giữ các biến GitHub hiện có.

Gateway/frontend:

```dotenv
# Gateway
GATEWAY_GOOGLE_LOGIN_ENABLED=true
GATEWAY_ALLOWED_ORIGINS=https://localhost:3000
# Frontend
VITE_GOOGLE_LOGIN_ENABLED=true
```

Giữ `GATEWAY_GITHUB_LOGIN_ENABLED`/`VITE_GITHUB_LOGIN_ENABLED` theo provider muốn dùng. Cả hai mặc định tắt. Frontend cần restart hoặc build lại khi đổi cờ; đổi secret chỉ cần cập nhật S01.

Với Compose, dùng [oauth-google.compose.yaml](../../../infrastructure/docker/oauth-google.compose.yaml) ở cuối danh sách Compose của stack hiện có; overlay này có thể thay overlay GitHub khi chạy cả hai. Ngoài credential/origin ở trên, đặt:

```dotenv
S01_OAUTH_SECRETS_DIR=/absolute/path/to/existing/context-directory
S01_OAUTH_PROFILES=db,oauth-google
```

Để giữ cả GitHub, đổi `S01_OAUTH_PROFILES=db,oauth-github,oauth-google` và giữ credential/cờ Gateway GitHub. Overlay mount context key chỉ đọc, bật Google và cookie Secure; không tạo DB/service mới. Giữ override port/TLS/JWT và volume hiện có. Recreate S01/Gateway sau khi đổi env; restart container đơn thuần không nạp env mới. `docker compose build` không thay thế toàn bộ test: Dockerfile S01 dùng `-DskipTests`, còn Gateway chạy test trong bước package.

## Kiểm tra luồng

1. Mở `https://localhost:3000/login` → **Đăng nhập bằng Google**. Start trả JSON 200 với PKCE S256/nonce, scope `openid email`.
2. Sau consent, callback Google trả 303 về `/auth/oauth/complete`; frontend POST completion một lần với cookie/CSRF. URL không chứa JWT.
3. Completion trả JWT trong memory; API-038 qua Gateway trả 200. User mới không có tenant/role tự động; đăng nhập lại giữ Identity theo `(google, issuer, sub)` dù email thay đổi.
4. Reload giữ phiên qua refresh; logout rồi reload không phục hồi phiên cũ. GitHub và password login vẫn hoạt động theo cờ hiện có.
5. Cancel hiển thị lỗi an toàn, không tạo session. Email chưa verified/thiếu email bị từ chối khi tạo user mới. Email trùng Identity đã có trả conflict, không tự link; dùng phương thức đăng nhập hiện có.

`redirect_uri_mismatch`: kiểm tra URI khớp chính xác cả scheme/host/port/path. Không có nút Google: kiểm tra cờ frontend và build/restart. Start 401/404: kiểm tra profile S01, cờ Gateway và env container. Callback lỗi: kiểm tra cùng origin, cookie Secure, state/iss/nonce; không chuyển flow giữa Postman và browser. Không bỏ kiểm tra TLS hay sửa DB để ép login PASS.

Test integration dùng provider transport fixture để kiểm chữ ký/claims và các trường hợp lỗi; kết quả fixture không thay bằng chứng Google thật. [Test evidence](LIV-141-test-evidence.json) phân biệt test tự động, kiểm tra runtime và trạng thái browser E2E. [Postman smoke/negative](../../../tests/postman/liv141-google-login.postman_collection.json) dùng cùng HTTPS baseUrl/origin và trust CA; không thay bước consent trên browser. Không lưu full HAR, code/state/cookie/token hoặc response chứa secret vào bằng chứng.

## Nguồn và mức kiểm chứng

| Nguồn | Tác giả/nơi đăng/thời gian | Mức xác thực |
| --- | --- | --- |
| [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect) | Google Identity, tài liệu chính chủ; cập nhật 19/11/2026, đối chiếu 11/12/2026 | Nguồn sơ cấp cho issuer/sub/email/nonce; không xác nhận ứng dụng local đã chạy PASS |
| [Google OAuth web server](https://developers.google.com/identity/protocols/oauth2/web-server) | Google Identity/Google for Developers; đối chiếu 11/12/2026 | Nguồn sơ cấp cho Web client và callback; thao tác tạo client được kiểm tra trực tiếp tại Cloud Console |
| [Discovery metadata](https://accounts.google.com/.well-known/openid-configuration) | Google, endpoint chính chủ; truy cập 11/12/2026 | Xác nhận issuer, HTTPS endpoints, JWKS, PKCE S256 và hỗ trợ authorization-response `iss` |
| Jira LIV-141, source và test trong repository | Yêu cầu do TIỀN HUỲNH PHẠM HỮU tạo; assignee HAI NGUYEN XUAN; tác giả code theo Git | Jira là yêu cầu công việc, không phải bằng chứng hoàn thành; test/live evidence phải đọc riêng |
