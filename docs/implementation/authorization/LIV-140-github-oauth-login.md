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

### Điều kiện trước khi setup

Hướng dẫn dưới đây dành cho **Windows PowerShell**, chạy từ root repository trừ bước frontend.

- Docker Engine/Desktop và Compose v2 đang hoạt động; Node.js 22 như frontend CI, JDK 21 và Maven nếu chạy test backend trên host; `mkcert` có trong `PATH`.
- S01 nền đã setup: PostgreSQL volume, app/migrator roles, JWT private/public PEM, login-rate pepper và Redis. Máy mới làm [Docker README](../../../infrastructure/docker/README.md) và phần khởi tạo trong [runbook S01](LIV-138-s01-authority-and-testing.md) trước; không chạy lại bootstrap hoặc tạo lại JWT keys trên máy đã có dữ liệu.
- Nếu DB chưa có V16, DBA phải chạy `infrastructure/docker/platform-provisioning-writer-role.sql` **trước khi S01/Flyway áp V16** theo [runbook nâng cấp DB](flow1-platform-provision-tenant.md). Nền hiện tại cần migration đến V18. Không chờ S01 startup thất bại rồi bỏ qua prerequisite này.
- `infrastructure/docker/.env` đã có đúng DB passwords và đường dẫn JWT secrets. Giữ các Compose override hiện dùng, kể cả cấu hình TLS/truststore giữa S01 và Gateway. Hướng dẫn này bổ sung GitHub login vào nền đó.
- Browser truy cập GitHub được; container S01 có outbound HTTPS tới `github.com` và `api.github.com`. Tài khoản thử nghiệm cần email primary đã verified để tạo Identity lần đầu. S01/Gateway/PostgreSQL/Redis đủ cho login và API-038; không cần chạy S02–S05 chỉ để kiểm luồng này.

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

Nếu đã có OAuth App local với callback trên và credential còn hiệu lực, dùng lại; không tạo app/secret mới mỗi lần restart. Nếu secret đã lộ, thay secret tại GitHub, sửa file private và recreate S01 theo bước 5.

App này có thể dùng token expiring; S01 chỉ cần token trong authentication và không giữ provider refresh token. Không yêu cầu `repo`, `workflow` hoặc `offline_access` cho đăng nhập.

Các origin/callback bên dưới phải thống nhất hostname, scheme và port. Không trộn `localhost` với `127.0.0.1`. GitHub redirect trở lại browser local; luồng đăng nhập không cần public webhook của S02.

## 3. Chứng chỉ HTTPS và khóa context

Cần Node/JDK/Docker như repository và `mkcert` từ [dự án chính chủ](https://github.com/FiloSottile/mkcert). Tự cài bằng phương thức phù hợp máy; các lệnh dưới chạy PowerShell. Chứng chỉ phải được browser tin cậy, không tắt kiểm tra TLS.

```powershell
$githubLoginSecretsDirectory = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-github-login'
$tlsDirectory = Join-Path $githubLoginSecretsDirectory 'tls'
$oauthContextDirectory = Join-Path $githubLoginSecretsDirectory 'context'
New-Item -ItemType Directory -Force -Path $tlsDirectory, $oauthContextDirectory | Out-Null
mkcert -install
if ($LASTEXITCODE -ne 0) { throw 'Không cài được local CA.' }
# Chỉ cấp certificate khi chưa có cặp cert/key; restart giữ nguyên cặp đang dùng.
$certificatePath = Join-Path $tlsDirectory 'localhost.pem'
$certificateKeyPath = Join-Path $tlsDirectory 'localhost-key.pem'
if (!(Test-Path -LiteralPath $certificatePath) -and !(Test-Path -LiteralPath $certificateKeyPath)) {
    mkcert -cert-file $certificatePath -key-file $certificateKeyPath localhost 127.0.0.1 ::1
    if ($LASTEXITCODE -ne 0) { throw 'Không tạo được certificate localhost.' }
} elseif (!(Test-Path -LiteralPath $certificatePath) -or !(Test-Path -LiteralPath $certificateKeyPath)) {
    throw 'Thiếu một file của cặp certificate/key. Kiểm tra cặp đang dùng trước khi cấp lại.'
}

$oauthContextKeyPath = Join-Path $oauthContextDirectory 'oauth-context.key'
if (!(Test-Path -LiteralPath $oauthContextKeyPath)) {
    $contextKeyBytes = New-Object byte[] 32
    $randomNumberGenerator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $randomNumberGenerator.GetBytes($contextKeyBytes)
        [System.IO.File]::WriteAllBytes($oauthContextKeyPath, $contextKeyBytes)
    } finally {
        $randomNumberGenerator.Dispose()
        [Array]::Clear($contextKeyBytes, 0, $contextKeyBytes.Length)
    }
}
if ((Get-Item -LiteralPath $oauthContextKeyPath).Length -ne 32) {
    throw 'Khóa context phải là 32 byte nhị phân, không phải chuỗi hex/base64.'
}
```

**Chỉ tạo key ở lần đầu.** Không chạy lại dòng tạo key khi chỉ restart: đổi key làm context OAuth đang dở hết hiệu lực. Không chia sẻ private key của local CA (`rootCA-key.pem`). Docker chạy S01 với UID 10001; bảo đảm container đọc được file context trong mount chỉ đọc. Không thay directory JWT hiện có bằng folder OAuth mới.

Khi certificate hết hạn, cấp lại cặp cert/key bằng `mkcert -cert-file $certificatePath -key-file $certificateKeyPath localhost 127.0.0.1 ::1` trong terminal đã khai báo đường dẫn ở trên, rồi restart Vite. Việc này không cần đổi OAuth context key hoặc Client Secret.

## 4. File cấu hình S01/Gateway ngoài Git

Tạo file `%LOCALAPPDATA%\LivingDocs\secrets\s01-github-login\s01.env` bằng editor, thay placeholder bằng credential vừa đăng ký. Dùng đường dẫn tuyệt đối, dấu `/` được Docker Compose chấp nhận trên Windows. Nếu file đã có thì sửa đúng biến cần thiết, không ghi đè toàn bộ. Chỉ user chạy local và Docker cần quyền đọc thư mục private này.

```dotenv
S01_GITHUB_CLIENT_ID=YOUR_CLIENT_ID
S01_GITHUB_CLIENT_SECRET=YOUR_CLIENT_SECRET
S01_OAUTH_ORIGIN=https://localhost:3000
S01_OAUTH_COMPLETION_URI=https://localhost:3000/auth/oauth/complete
S01_OAUTH_SECRETS_DIR=C:/Users/YOUR_USER/AppData/Local/LivingDocs/secrets/s01-github-login/context
```

Đây là các giá trị cần điền. `oauth-github.compose.yaml` tự đặt profile `db,oauth-github`, bật S01/Gateway, bật cookie Secure, lấy allowed origins từ `S01_OAUTH_ORIGIN` và mount context key tại `/run/oauth-secrets/oauth-context.key`; không cần khai báo lặp lại chúng trong file private. File cũ đã chứa các giá trị trùng vẫn dùng được vì overlay đặt cấu hình cuối cùng.

`compose.yaml` là cấu hình nền; `oauth-github.compose.yaml` là overlay opt-in, hợp nhất vào **cùng một stack**. Khi không dùng overlay, profile/cờ mặc định vẫn tắt. `--env-file` cung cấp biến để Compose nội suy; nó không tự đưa mọi biến vào container, bật profile hay tạo mount.

## 5. Cập nhật đúng stack local hiện có

Chạy từ root repository trong một terminal PowerShell. Đoạn dưới tự lấy danh sách file của container S01 hiện hữu, giữ override và đặt overlay OAuth đúng một lần ở cuối. Với stack chưa có container S01, mặc định dùng file nền; nếu đã chuẩn bị override riêng, thêm đường dẫn tuyệt đối của nó vào `$composeFiles` tại vị trí được chú thích.

```powershell
$githubLoginSecretsDirectory = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-github-login'
$githubLoginEnvironmentPath = Join-Path $githubLoginSecretsDirectory 's01.env'
$baseComposePath = (Resolve-Path 'infrastructure/docker/compose.yaml' -ErrorAction Stop).Path
$oauthComposePath = (Resolve-Path 'infrastructure/docker/oauth-github.compose.yaml' -ErrorAction Stop).Path
$baseEnvironmentPath = (Resolve-Path 'infrastructure/docker/.env' -ErrorAction Stop).Path
if (!(Test-Path -LiteralPath $githubLoginEnvironmentPath)) { throw 'Chưa tạo s01.env ở bước 4.' }

$s01ContainerName = docker container ls -a --filter 'name=^/livingdocs-identity-organization-service-1$' --format '{{.Names}}'
if ($LASTEXITCODE -ne 0) { throw 'Không truy cập được Docker Engine.' }
if ($s01ContainerName) {
    $existingComposeFiles = docker inspect $s01ContainerName --format '{{index .Config.Labels "com.docker.compose.project.config_files"}}'
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($existingComposeFiles)) {
        throw 'Không lấy được danh sách Compose của stack hiện có.'
    }
    $composeFiles = @($existingComposeFiles -split ',' | ForEach-Object { $_.Trim() })
} else {
    $composeFiles = @($baseComposePath)
    # Nếu dùng override riêng, thêm tại đây: $composeFiles += 'C:/.../compose.override.yaml'
}

$composeFiles = @($composeFiles | ForEach-Object {
    (Resolve-Path -LiteralPath $_ -ErrorAction Stop).Path
} | Where-Object { $_ -ne $oauthComposePath } | Select-Object -Unique)
$composeFiles += $oauthComposePath
$composeArguments = @('compose', '-p', 'livingdocs', '--env-file', $baseEnvironmentPath,
    '--env-file', $githubLoginEnvironmentPath)
foreach ($composeFile in $composeFiles) { $composeArguments += @('-f', $composeFile) }
$composeArguments += @('--profile', 'services', '--profile', 'gateway')

# Chỉ giúp Compose parse profile operator đang tắt, không phải credential DB.
if (!$env:S01_OPERATOR_DB_LOGIN) { $env:S01_OPERATOR_DB_LOGIN = 'config_only' }
if (!$env:S01_OPERATOR_DB_PASSWORD) { $env:S01_OPERATOR_DB_PASSWORD = 'config_only' }
docker @composeArguments config --quiet
if ($LASTEXITCODE -ne 0) { throw 'Compose chưa hợp lệ; kiểm tra file env/override.' }
docker @composeArguments up -d --wait postgres redis
if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL/Redis chưa sẵn sàng.' }
docker @composeArguments up -d --build --no-deps identity-organization-service api-gateway
if ($LASTEXITCODE -ne 0) { throw 'Build hoặc khởi động S01/Gateway thất bại.' }
docker @composeArguments ps
```

Không in `docker compose config` hoặc toàn bộ `docker inspect` ra log chia sẻ vì chúng chứa environment/secret. Overlay OAuth nằm cuối danh sách sẽ đặt đúng profile `db,oauth-github`, cookie Secure và origin; DB/port/volume của override cũ vẫn giữ nguyên.

Lệnh `--build` trên chỉ build **S01 và Gateway**; toàn bộ source S01, gồm GitHub OAuth, được đóng vào JAR. Overlay cấu hình lúc chạy, không chọn code để compile. S01 Dockerfile dùng `-DskipTests`, nên build image thành công chưa chứng minh test PASS. Frontend chạy ở bước 6; các service khác không được build bởi lệnh này. Không bật profile `operator` với các giá trị `config_only`.

DB cần toàn bộ migration hiện tại, bao gồm V18 của nền LIV-139. Giữ nguyên volume; không drop DB, sửa checksum hoặc chạy Flyway repair để bỏ qua version collision. Phần xử lý DB local đã áp OAuth V17 cũ được ghi riêng trong runbook LIV-139, không phải bước setup mới của LIV-140.

## 6. Chạy frontend HTTPS

Mở terminal mới tại root repository. Đoạn này tự khai báo các đường dẫn, không phụ thuộc biến ở terminal backend:

```powershell
$githubLoginSecretsDirectory = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-github-login'
$tlsDirectory = Join-Path $githubLoginSecretsDirectory 'tls'
$env:VITE_GITHUB_LOGIN_ENABLED = 'true'
$env:HTTPS_CERT_PATH = Join-Path $tlsDirectory 'localhost.pem'
$env:HTTPS_KEY_PATH = Join-Path $tlsDirectory 'localhost-key.pem'
$env:VITE_GATEWAY_URL = 'http://127.0.0.1:8080'
Set-Location frontend
# Máy mới hoặc package-lock thay đổi: cài dependencies theo lockfile.
npm ci
if ($LASTEXITCODE -ne 0) { throw 'Không cài được frontend dependencies.' }
npm run dev -- --host localhost
```

Mở **`https://localhost:3000/login`**, kiểm tra certificate hợp lệ rồi bấm **Đăng nhập bằng GitHub**. FE luôn gọi `/api` cùng origin; Vite proxy chuyển tới Gateway. Không mở trực tiếp S01:8081 để làm browser acceptance. `/auth/oauth/complete` là trang FE; `/api/v1/auth/github/callback` mới là URL đăng ký với GitHub.

Đây là topology local development với HTTPS ở browser origin và HTTP proxy hop theo cấu hình local hiện có; không phải bằng chứng toàn bộ transport staging/production đã có TLS. Khi deploy, HTTPS origin/ingress và các hop phải theo transport contract của môi trường đó; frontend build không được chứa secret.

### Kiểm tra sau khi khởi động và xử lý lỗi

Trong browser DevTools, đối chiếu **status, đường dẫn và thuộc tính cookie**, không sao chép giá trị code/state/token/cookie:

1. Nút GitHub hiện ở `/login`; `GET /api/v1/auth/github/start` trả 200. Authorization URL trỏ `https://github.com/login/oauth/authorize`, có PKCE S256.
2. GitHub callback trả 303 về `/auth/oauth/complete`; URL trang hoàn tất không chứa JWT. Cookie `__Secure-ld-oauth` có `HttpOnly`, `Secure`, `SameSite=Lax`, path `/api/v1/auth`; `ld_oauth_csrf` có `Secure`, `SameSite=Strict`, path `/` và cho phép JS đọc để gửi header CSRF.
3. FE POST `/api/v1/auth/oauth/complete` có cookie và `X-OAuth-CSRF`, trả 200; cookie `ld_refresh` có `HttpOnly`, `Secure`, `SameSite=Strict`, path `/api/v1/auth`, OAuth cookies tạm được xóa. Không lưu access token vào localStorage.
4. API-038 `/api/v1/users/me/access-context` qua Gateway trả 200. User mới thấy onboarding, chưa có tenant/role. Reload vẫn giữ phiên; logout rồi reload vẫn ở màn đăng nhập.

| Triệu chứng | Kiểm tra/cách xử lý |
| --- | --- |
| Không thấy nút GitHub | `VITE_GITHUB_LOGIN_ENABLED=true` ở terminal Vite, restart dev server; bản build cần bật cờ trước `npm run build` |
| Vite không lên/certificate không tin cậy | Kiểm tra cả hai đường dẫn cert/key, trust local CA và hạn certificate; port 3000 phải trống vì Vite dùng `strictPort`; không đổi sang port khác khi callback vẫn là 3000 |
| Start trả 401/404 | Kiểm tra đã dùng overlay, profile `db,oauth-github`, Gateway flag và image mới; chỉ sửa `.env` chưa cập nhật container đang chạy |
| S01 không startup | Xem lỗi cấu hình/key 32 byte, quyền đọc UID 10001, DB roles/passwords và prerequisite trước V16; không sửa checksum/repair để né lỗi |
| GitHub báo callback/client không hợp lệ | So khớp OAuth App, Client ID/Secret và callback HTTPS chính xác; không dùng credential GitHub App của S02 |
| Completion 400/403 | Không trộn hostname/port, không bắt đầu flow ở Postman rồi hoàn tất trong browser; kiểm Origin, CSRF, cookie Secure và state. Callback `iss` phải đúng `https://github.com/login/oauth`; không nới validation để vượt lỗi |
| `OAUTH_EMAIL_UNVERIFIED` / `OAUTH_ACCOUNT_CONFLICT` | Verify primary email GitHub / dùng account phù hợp; không auto-link account trùng email hoặc bỏ kiểm tra verified |
| Gateway 502/503 hoặc API-038 không thành công | S01/Redis đã sẵn sàng chưa; kiểm URL nội bộ và TLS trust/JWKS của override, issuer/audience. Chỉ `docker compose ps` chưa chứng minh login hoạt động |

Nếu cần log backend, ở terminal bước 5 dùng `docker @composeArguments logs --tail=100 identity-organization-service api-gateway`; không bật HTTP wire/query logging hay chia sẻ log chưa kiểm tra dữ liệu nhạy cảm.

## 7. Kiểm thử và acceptance

Kết quả tự động ngày 11/12/2026: S01 **197/197**, Gateway **43/43**, frontend **158/158** test PASS; backend JAR và frontend build với GitHub login bật đều thành công. OpenAPI schema và Gateway inventory PASS. Ma trận case và đường dẫn log nằm trong [test evidence](LIV-140-test-evidence.json). Đây là số case thực chạy, không phải số đo line/branch coverage.

Các lệnh local dưới chạy từ root repository, Docker đang chạy cho Testcontainers. Chạy lần lượt; frontend kiểm với cờ GitHub bật trong cùng terminal:

```powershell
mvn -f backend/identity-organization-service/pom.xml -B -ntp '-Dlivingdocs.security.session.cookie-secure=true' verify
if ($LASTEXITCODE -ne 0) { throw 'S01 verify thất bại.' }
mvn -f infrastructure/api-gateway/pom.xml -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw 'Gateway verify thất bại.' }
Set-Location frontend
$env:VITE_GITHUB_LOGIN_ENABLED = 'true'
npm ci
if ($LASTEXITCODE -ne 0) { throw 'Không cài được frontend dependencies.' }
npm test -- --maxWorkers=1
if ($LASTEXITCODE -ne 0) { throw 'Frontend tests thất bại.' }
npm run build
if ($LASTEXITCODE -ne 0) { throw 'Frontend build thất bại.' }
```

Có thể thêm Maven `-o` khi dependencies đã cache đầy đủ. Backend tests dùng PostgreSQL/Redis thật và Spring filters/production GitHub mapper; code exchange và GitHub HTTP là fixture. Chúng không chứng minh live GitHub E2E. Gateway tests kiểm riêng exact routes, cookie/CSRF forwarding, default-off, methods và CORS. FE tests kiểm memory-only token, StrictMode một completion, lỗi và session generation.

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

Để tắt thử nghiệm, bỏ overlay OAuth khỏi danh sách Compose, đặt `S01_PROFILES=db`, `S01_OAUTH_ENABLED=false`, `GATEWAY_GITHUB_LOGIN_ENABLED=false` trong nguồn env thực dùng và recreate S01/Gateway. Overlay còn trong danh sách sẽ ép bật lại các giá trị này. FE đặt `VITE_GITHUB_LOGIN_ENABLED=false` rồi restart dev server hoặc build lại bản deploy. Giữ schema và dữ liệu Identity; không xoá V18 để rollback behavior.

### Postman smoke/negative

Import `tests/postman/liv140-github-login.postman_collection.json`, đặt `baseUrl` và `origin` cùng HTTPS origin. Import local CA vào Postman để giữ TLS verification. Collection kiểm start/PKCE URL, invalid state, thiếu CSRF, Origin lạ, method/provider không mở; không lưu JWT/provider token. Có thể dùng Newman đã cài với `NODE_EXTRA_CA_CERTS` trỏ CA public rồi chạy collection; không dùng `--insecure`.

Ví dụ terminal PowerShell tại root repository, frontend HTTPS bước 6 đang chạy:

```powershell
$localCertificateAuthorityDirectory = & mkcert -CAROOT
if ($LASTEXITCODE -ne 0) { throw 'Không tìm được local CA.' }
$env:NODE_EXTRA_CA_CERTS = Join-Path $localCertificateAuthorityDirectory 'rootCA.pem'
if (!(Test-Path -LiteralPath $env:NODE_EXTRA_CA_CERTS)) { throw 'Thiếu CA public rootCA.pem.' }
npx --yes newman@6.2.3 run tests/postman/liv140-github-login.postman_collection.json `
    --env-var 'baseUrl=https://localhost:3000' --env-var 'origin=https://localhost:3000' `
    --bail --reporters cli
if ($LASTEXITCODE -ne 0) { throw 'Postman smoke/negative thất bại.' }
```

Kỳ vọng **6 request, 9 assertion, 0 failure**. `npx` tải Newman ở lần đầu; chỉ dùng CA public `rootCA.pem`, không đưa `rootCA-key.pem` cho Node/Postman. Không export full JSON report vì có thể chứa authorization URL, state và cookie jar.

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
