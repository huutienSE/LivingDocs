# LIV-140 — GitHub OAuth Login: triển khai và setup local

Cập nhật: 11/12/2026. Task: [LIV-140](https://huutiense25.atlassian.net/browse/LIV-140). Nền triển khai: LIV-139 `97de264`, migration V18. HLD và các lựa chọn đã được Owner chốt trong chat ngày 11/12/2026.

## 1. Phần triển khai

S01 dùng Authorization Code + PKCE S256 để đăng nhập GitHub, tạo/tìm LivingDocs Identity rồi cấp JWT và browser session hiện hữu. Không cần migration mới. S02 vẫn giữ GitHub App installation/repository credentials riêng.

Luồng: FE gọi `GET /api/v1/auth/github/start` → đọc `data.authorizationUrl` → chuyển browser tới GitHub → callback S01 → `303 /auth/oauth/complete` → FE POST completion có cookie + `X-OAuth-CSRF` → JWT vào memory → tải API-038 access context → vào màn hình theo quyền. User mới chưa có quyền vào `/onboarding`.

- External key dùng `github` + authorization endpoint namespace + GitHub numeric `id` dạng chuỗi. Đổi username không tạo Identity khác.
- Tạo account mới yêu cầu email **primary và verified** từ `/user/emails`. Không dùng email public chưa xác minh hoặc thay bằng secondary. Identity đã liên kết được lookup theo immutable ID; email thiếu/chưa verified không làm đổi tài khoản hoặc email đã lưu.
- Email trùng account hiện có trả `OAUTH_ACCOUNT_CONFLICT`; không auto-link, không cấp role/tenant mặc định.
- GitHub token chỉ dùng để gọi profile/email trong authentication. Không persist authorized client, provider access/refresh token; lỗi upstream không chuyển body/token về browser.
- Scope trả về từ GitHub được chuẩn hóa cả dấu phẩy và khoảng trắng trước khi kiểm tra; thiếu `user:email` vẫn bị từ chối. Client profile yêu cầu `read:user user:email`, `client_secret_post`, callback cố định. REST client chỉ gọi `api.github.com`, không theo redirect; connect/read timeout 3 giây, tối đa 10 trang email × 100 bản ghi. Hết budget thì fail closed.
- Profile GitHub khai báo `livingdocs.security.oauth.authorization-response-issuers.github=https://github.com/login/oauth`. Callback GitHub bắt buộc có `iss` khớp chính xác; issuer gắn trong fingerprint của context. Đây là issuer của authorization response theo RFC 9207, riêng với OIDC discovery; namespace external identity vẫn là authorization endpoint hiện hữu.
- Callback lỗi GitHub redirect về completion cố định. Mã lỗi allowlist được mã hóa trong context, trả qua POST có Origin/CSRF và consume một lần. State/browser không hợp lệ không được ghi đè flow hợp lệ khác.
- JWT/session gắn epoch đã xác thực ở callback. Các bảo vệ state, PKCE, RLS, replay, session và account linking kế thừa LIV-139.

## 2. Đăng ký GitHub OAuth App

Vào GitHub **Settings → Developer settings → OAuth Apps → New OAuth App** bằng tài khoản/organization sẽ sở hữu ứng dụng.

| Trường | Local đề xuất |
| --- | --- |
| Application name | LivingDocs S01 Login — Local |
| Homepage URL | `https://localhost:3000` |
| Authorization callback URL | `https://localhost:3000/api/v1/auth/github/callback` |
| Wildcard callback matching | Tắt; dùng callback chính xác |
| Device flow | Không cần cho luồng web này |

Sau đăng ký lấy **Client ID**, tạo **Client Secret**. Giữ secret trong file riêng ngoài repository. Không đưa vào chat, screenshot, PR, Postman collection hoặc biến `VITE_*`. Đây là OAuth App của S01; không lấy Client ID/Secret hay private key installation của S02 để thay thế.

App này có thể dùng token expiring; S01 chỉ cần token trong authentication và không giữ provider refresh token. Không yêu cầu `repo`, `workflow` hoặc `offline_access` cho đăng nhập.

Các origin/callback bên dưới phải thống nhất hostname, scheme và port. Không trộn `localhost` với `127.0.0.1`. GitHub redirect trở lại browser local; luồng đăng nhập không cần public webhook của S02.

## 3. Chứng chỉ HTTPS và khóa context

Cần Node/JDK/Docker như repository và `mkcert` từ [dự án chính chủ](https://github.com/FiloSottile/mkcert). Tự cài bằng phương thức phù hợp máy; các lệnh dưới chạy PowerShell. Chứng chỉ phải được browser tin cậy, không tắt kiểm tra TLS.

```powershell
$liv140Secrets = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-github-login'
$liv140Tls = Join-Path $liv140Secrets 'tls'
$liv140Context = Join-Path $liv140Secrets 'context'
New-Item -ItemType Directory -Force -Path $liv140Tls, $liv140Context | Out-Null
mkcert -install
mkcert -cert-file "$liv140Tls\localhost.pem" -key-file "$liv140Tls\localhost-key.pem" localhost 127.0.0.1 ::1

$liv140KeyPath = Join-Path $liv140Context 'oauth-context.key'
if (!(Test-Path -LiteralPath $liv140KeyPath)) {
    $liv140Key = New-Object byte[] 32
    $liv140Rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $liv140Rng.GetBytes($liv140Key)
    $liv140Rng.Dispose()
    [System.IO.File]::WriteAllBytes($liv140KeyPath, $liv140Key)
}
```

**Chỉ tạo key ở lần đầu.** Không chạy lại dòng tạo key khi chỉ restart: đổi key làm context OAuth đang dở hết hiệu lực. Không chia sẻ private key của local CA (`rootCA-key.pem`). Docker chạy S01 với UID 10001; bảo đảm container đọc được file context trong mount chỉ đọc. Không thay directory JWT hiện có bằng folder OAuth mới.

## 4. File cấu hình S01/Gateway ngoài Git

Tạo file `$liv140Secrets\s01.env` bằng editor, thay placeholder bằng credential vừa đăng ký. Dùng đường dẫn tuyệt đối, dấu `/` được Docker Compose chấp nhận trên Windows.

```dotenv
S01_PROFILES=db,oauth-github
S01_OAUTH_ENABLED=true
GATEWAY_GITHUB_LOGIN_ENABLED=true
S01_GITHUB_CLIENT_ID=YOUR_CLIENT_ID
S01_GITHUB_CLIENT_SECRET=YOUR_CLIENT_SECRET
S01_OAUTH_ORIGIN=https://localhost:3000
S01_OAUTH_COMPLETION_URI=https://localhost:3000/auth/oauth/complete
S01_SESSION_ALLOWED_ORIGINS=https://localhost:3000
S01_SESSION_COOKIE_SECURE=true
GATEWAY_ALLOWED_ORIGINS=https://localhost:3000
S01_OAUTH_SECRETS_DIR=C:/Users/YOUR_USER/AppData/Local/LivingDocs/secrets/s01-github-login/context
S01_OAUTH_KEY_PATH=/run/oauth-secrets/oauth-context.key
```

`oauth-github` là profile opt-in; khi chưa cấu hình, giữ profile `db` và các cờ `false`. Thêm `.env` đơn thuần chưa bật profile hay mount: dùng cả Compose overlay dưới đây.

## 5. Cập nhật đúng stack local hiện có

Chạy từ root repository. Giữ Compose override đang dùng để không mất port, credentials hay volume local. Nếu container S01 chưa từng tồn tại, gán `$liv140Files` bằng danh sách compose thực tế của bạn thay cho lệnh inspect.

```powershell
$liv140Files = docker inspect livingdocs-identity-organization-service-1 --format '{{index .Config.Labels "com.docker.compose.project.config_files"}}'
$liv140Compose = @('compose', '-p', 'livingdocs', '--env-file', (Resolve-Path 'infrastructure/docker/.env').Path,
    '--env-file', (Join-Path $liv140Secrets 's01.env'))
foreach ($liv140File in ($liv140Files -split ',')) {
    $liv140Compose += @('-f', $liv140File.Trim())
}
$liv140Compose += @('-f', (Resolve-Path 'infrastructure/docker/oauth-github.compose.yaml').Path,
    '--profile', 'services', '--profile', 'gateway')
# Compose interpolates the inactive operator profile too; these values are not DB credentials.
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker @liv140Compose config --quiet
docker @liv140Compose up -d postgres redis
docker @liv140Compose up -d --build --no-deps identity-organization-service api-gateway
docker @liv140Compose ps
```

Không in `docker compose config` hoặc toàn bộ `docker inspect` ra log chia sẻ vì chúng chứa environment/secret. Overlay OAuth nằm cuối danh sách sẽ đặt đúng profile `db,oauth-github`, cookie Secure và origin; DB/port/volume của override cũ vẫn giữ nguyên.

DB cần toàn bộ migration hiện tại, bao gồm V18 của nền LIV-139. Giữ nguyên volume; không drop DB, sửa checksum hoặc chạy Flyway repair để bỏ qua version collision. Phần xử lý DB local đã áp OAuth V17 cũ được ghi riêng trong runbook LIV-139, không phải bước setup mới của LIV-140.

## 6. Chạy frontend HTTPS

Trong terminal frontend mới, thiết lập lại `$liv140Secrets`/`$liv140Tls` như bước 3 rồi:

```powershell
$env:VITE_GITHUB_LOGIN_ENABLED = 'true'
$env:HTTPS_CERT_PATH = Join-Path $liv140Tls 'localhost.pem'
$env:HTTPS_KEY_PATH = Join-Path $liv140Tls 'localhost-key.pem'
$env:VITE_GATEWAY_URL = 'http://127.0.0.1:8080'
Set-Location frontend
npm run dev
```

Mở **`https://localhost:3000/login`**, kiểm tra certificate hợp lệ rồi bấm **Đăng nhập bằng GitHub**. FE luôn gọi `/api` cùng origin; Vite proxy chuyển tới Gateway. Không mở trực tiếp S01:8081 để làm browser acceptance. `/auth/oauth/complete` là trang FE; `/api/v1/auth/github/callback` mới là URL đăng ký với GitHub.

Đây là topology local development với HTTPS ở browser origin và HTTP proxy hop theo cấu hình local hiện có; không phải bằng chứng toàn bộ transport staging/production đã có TLS. Khi deploy, HTTPS origin/ingress và các hop phải theo transport contract của môi trường đó; frontend build không được chứa secret.

## 7. Kiểm thử và acceptance

Kết quả tự động ngày 11/12/2026: S01 **197/197**, Gateway **43/43**, frontend **158/158** test PASS; backend JAR và frontend build với GitHub login bật đều thành công. OpenAPI schema và Gateway inventory PASS. Ma trận case và đường dẫn log nằm trong [test evidence](LIV-140-test-evidence.json). Đây là số case thực chạy, không phải số đo line/branch coverage.

Các lệnh local:

```powershell
mvn -o -f backend/identity-organization-service/pom.xml -B -ntp '-Dlivingdocs.security.session.cookie-secure=true' verify
mvn -o -f infrastructure/api-gateway/pom.xml -B -ntp verify
Set-Location frontend
npm test -- --maxWorkers=1
npm run build
```

Bỏ `-o` nếu máy chưa có Maven dependencies. Backend tests dùng PostgreSQL/Redis thật và Spring filters/production GitHub mapper; code exchange và GitHub HTTP là fixture. Chúng không chứng minh live GitHub E2E. Gateway tests kiểm riêng exact routes, cookie/CSRF forwarding, default-off, methods và CORS. FE tests kiểm memory-only token, StrictMode một completion, lỗi và session generation.

| Live/manual case | Điều kiện PASS |
| --- | --- |
| Login lần đầu, GitHub có email private nhưng primary verified | Tạo đúng một OAuth-only Identity, không role/membership tự động, JWT gọi API-038 thành công qua Gateway |
| Login lại, GitHub đổi username | Vẫn đúng Identity theo numeric ID, không tạo external identity mới |
| Reload/refresh/logout | Session dùng được; logout không phục hồi phiên đã revoke |
| Hủy consent | Về completion cố định, hiển thị hủy; không tạo Identity/session |
| Email trùng account local | Hiển thị conflict, không auto-link |
| State/PKCE/callback/CSRF sai, context hết hạn/replay | Không login và không tạo dữ liệu sai |
| GitHub lỗi hoặc scope thiếu | Lỗi an toàn, không leak upstream body/token; có đường quay lại login |
| Hai tab hoặc mạng lỗi khi completion | Một completion thành công; không tự retry POST một lần hoặc cài token từ phiên cũ |

Khi app đã được Authorize, GitHub có thể tự bỏ qua màn consent. Để lặp lại case Cancel, vào GitHub Settings → Applications → Authorized OAuth Apps, thu hồi authorization của đúng **LivingDocs S01 Login — Local**, rồi bắt đầu đăng nhập lại. Client ID/Secret giữ nguyên; bản ghi Identity vẫn phải được tái sử dụng khi Authorize lại.

Không sửa URL callback để chèn token. Không export HAR/Postman environment/console log có authorization code, cookie hoặc token thật. Evidence chia sẻ chỉ giữ thời gian, case, status, correlation ID và ID bản ghi đã che dữ liệu cá nhân. Đối chiếu kết quả tự động trong `LIV-140-test-evidence.json`; các case live đã thực hiện và giới hạn còn lại được ghi riêng trong `LIV-140-live-evidence.json`.

Tắt thử nghiệm bằng các cờ S01/Gateway/FE về `false`, bỏ profile `oauth-github` và rebuild/restart phần bị ảnh hưởng. Giữ schema và dữ liệu Identity; không xoá V18 để rollback behavior.

### Postman smoke/negative

Import `tests/postman/liv140-github-login.postman_collection.json`, đặt `baseUrl` và `origin` cùng HTTPS origin. Import local CA vào Postman để giữ TLS verification. Collection kiểm start/PKCE URL, invalid state, thiếu CSRF, Origin lạ, method/provider không mở; không lưu JWT/provider token. Có thể dùng Newman đã cài với `NODE_EXTRA_CA_CERTS` trỏ CA public rồi chạy collection; không dùng `--insecure`.

Collection không tự động consent GitHub. Không lấy authorization URL từ Postman mở sang browser rồi coi là cùng flow: hai cookie jar khác nhau sẽ làm browser binding thất bại. Live happy path chạy trọn trong browser như bảng trên.

## 8. Nguồn và độ tin cậy

| Nguồn | Tác giả/thời gian/nơi đăng | Cách sử dụng và xác thực |
| --- | --- | --- |
| [Jira LIV-140](https://huutiense25.atlassian.net/browse/LIV-140) | Reporter TIỀN HUỲNH PHẠM HỮU; cập nhật 10/12/2026 22:37 +07; Jira LivingDocs | Nguồn sơ cấp AC; đã đọc trực tiếp. PR PASS không thay live FLOW PASS |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Confluence v3; Huỳnh Quốc Cường cập nhật 28/11/2026 | API-005/006 và hướng session exchange; trang còn ghi contract candidate, không tự coi mọi mục là Accepted ADR |
| [GitHub authorization](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps), [đăng ký OAuth App](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/creating-an-oauth-app), [email API](https://docs.github.com/en/rest/users/emails) | GitHub Docs chính chủ; trang không nêu tác giả cá nhân/ngày cập nhật; đối chiếu 11/12/2026 | Nguồn sơ cấp của authorize/code exchange/PKCE, scopes, primary/verified email; không dựa vào blog bên thứ ba |
| [RFC 9207](https://www.rfc-editor.org/rfc/rfc9207.html), §2.4 và §4 | K. Meyer zu Selhausen, D. Fett; IETF/RFC Editor; 03/2022 | Nguồn Standards Track sơ cấp, đã đọc; issuer cấu hình tĩnh phải khớp chính xác. Giá trị `iss` của GitHub được đối chiếu trực tiếp từ callback HTTPS thật; không suy ra OIDC discovery |
| [Spring OAuth2 Login](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/core.html), [Vite HTTPS](https://vite.dev/config/server-options.html#server-https), [mkcert](https://github.com/FiloSottile/mkcert) | Tài liệu/dự án chính chủ; đối chiếu 11/12/2026; mkcert do Filippo Valsorda khởi tạo | Hướng dẫn cơ chế/config; code và phiên bản trong checkout vẫn được compile/test riêng |

Live acceptance đã chạy ngày 11/12/2026 bằng credential ngoài Git: login/relogin GitHub thật, Cancel/Authorize thật, refresh/logout và API-038 qua Gateway PASS. Postman/Newman trên HTTPS thật: 6 request, 9 assertion PASS. Xem [live evidence](LIV-140-live-evidence.json) để phân biệt case live và case chỉ kiểm bằng fixture; CI và phê duyệt review được kiểm tra riêng trên PR; kết quả local/live không thay required CI. Owner giữ base PR #82 là `develop`, chấp nhận phần nền LIV-139 đến khi #77 merge.
