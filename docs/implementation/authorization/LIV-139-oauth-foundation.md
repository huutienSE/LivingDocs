# LIV-139 — OAuth/OIDC foundation

Cập nhật: 11/12/2026. Nền LIV-139 `97de264` đã merge vào develop tại `613f1b4` qua PR #77, xác nhận bằng fetch ngày 11/12/2026. Các phần đồng bộ/kiểm chứng bên dưới giữ nguyên mốc lịch sử của từng lượt.
Các kết quả ngày 10/12 bên dưới thuộc base cũ `4196da5`.
Phạm vi: S01 provider-neutral foundation; không nghiệm thu live GitHub/Google hoặc mở API-005/006.

Hướng dẫn vận hành dùng chung: [setup nền lần đầu và context key](#setup-nền-lần-đầu). Máy đã setup giữ nguyên khóa/cấu hình; không cần làm lại khi cấu hình provider.

## Cơ sở và quyết định

Owner yêu cầu chốt hướng xử lý và triển khai trong chat ngày 10/12/2026 sau HLD.
- Jira LIV-139/140/141, reporter TIỀN HUỲNH PHẠM HỮU, cập nhật 10/12/2026: https://huutiense25.atlassian.net/browse/LIV-139
- LD-API-001, Confluence version 3, cập nhật Huỳnh Quốc Cường ngày 28/11/2026: https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744 . Contract direction/candidate, không tự coi toàn bộ accepted.
- SRS version 4, nhan nguyen cập nhật 23/10/2026: https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801 . FR-ACC-001 bao gồm GitHub OAuth; Google chưa tự động approved.
- Standards v3 và Owner Amendment trong repo, commit e32b1c3 bởi huutienSE ngày 14/11/2026: Service interface/Impl, JPA/Flyway, DTO validation, typed failures.
- PR #30/#63/#65 đã merge và có approval: JWT, browser refresh lifecycle, FE memory-only session. PR #42 thuộc S02 integration, không phải S01 login.

Nguồn trên xác định scope/quy tắc và code đã merge; không thay thế kết quả runtime mới. Bản kế hoạch LIV-134 ngày 13/11 vẫn là review draft, các giới hạn 1–3 file và session chưa triển khai đã lỗi thời.

Chốt trong LIV-139:
1. External key `(provider, issuer namespace, immutable subject)`. Email không là external key; không tự link theo email.
2. Giữ email NOT NULL/normalized unique; account mới cần email provider-verified, không placeholder. OAuth-only password_hash NULL qua factory riêng; constructor local vẫn yêu cầu password.
3. Login lại lookup external key trước; không tự đồng bộ email. Identity không ACTIVE không được login/link.
4. Linking cần password proof mới hoặc OAuth proof từ provider đã liên kết; proof 5 phút, một lần, bind actor và browser session. Logout/revocation/expiry trong lúc consent làm completion thất bại.
5. Context 10 phút, completion tối đa 60 giây sau callback; một flow/browser. Flow mới hủy context cũ khi chứng minh đúng browser cookie.
6. Cookie tạm `__Secure-ld-oauth`: Secure/HttpOnly/Lax; `ld_oauth_csrf`: Secure/Strict/JS-readable. Session cookies Strict hiện hữu giữ nguyên.
7. Callback 303 tới `/auth/oauth/complete` cố định. POST completion cùng origin có CSRF trả JWT trong JSON và refresh cookie HttpOnly; không JWT/refresh trên URL.
8. Không thêm account merge/unlink/email recovery. Mất tất cả credential hiện chưa có self-service recovery.
9. Provider actual thuộc 140/141. GitHub OAuth App riêng, scopes/profile GitHub và Google selection sẽ được đối chiếu ở các task đó; không dùng token S02 thay login.

## Persistence và transaction

V18 thêm `identity.external_identities` và `identity.oauth_contexts`, không sửa V1–V17. V17 trên develop thuộc platform administration; các ghi nhận OAuth V17 bên dưới là lịch sử trước lần đồng bộ này.
Đây là identity-global data, không gắn tenant giả; FORCE RLS + service-role policy/grants. App role không BYPASSRLS. Context chỉ lưu state/browser/CSRF/proof digest; payload JSON mã hóa AES-GCM, AAD context UUID; provider token chỉ tồn tại trong request authentication, không persistence.

Start lưu authorization request có PKCE. Callback atomic claim context trước network exchange, commit rồi mới gọi provider. Spring OAuth2 Client xử lý exchange, user-info/OIDC verification. Custom request repository không tạo HttpSession. Sau verification lưu minimal principal tạm; completion atomic find/create Identity + external link + refresh session + consume. Unique race rollback trước khi retry; không query trong transaction aborted.

`SessionLifecycleService.requireActive` kiểm current refresh token (không nhận spent token), csrf hash, actor, expiry/revocation/ACTIVE và lấy row lock; không rotate. Linking completion join transaction để giữ lock tới commit.

## Cấu hình

Mặc định `S01_OAUTH_ENABLED=false`; Gateway không mở route mới. Không thêm provider production trong 139.
Muốn kiểm foundation ở môi trường cô lập cần:
- `S01_OAUTH_ENABLED=true`;
- `S01_OAUTH_ORIGIN=https://<host[:port]>` và `S01_OAUTH_COMPLETION_URI=<origin>/auth/oauth/complete`;
- origin tương ứng trong `S01_SESSION_ALLOWED_ORIGINS`, session cookie Secure;
- `S01_OAUTH_KEY_PATH` trỏ file 32 byte ngẫu nhiên ngoài Git, runtime role chỉ đọc;
- Spring OAuth2 Client registration với callback chính xác `<origin>/api/v1/auth/<registrationId>/callback`, HTTPS auth/token/userinfo endpoints.

ClientRegistration là allowlist. Không dùng Host/Forwarded của request để dựng callback. Snapshot client/redirect/endpoints/issuer/scopes được bind vào context; thay cấu hình giữa flow bị từ chối. AES payload v1 chỉ dùng active key; đổi key làm context cũ fail closed và người dùng phải start lại trong cửa sổ 10 phút, chưa cung cấp previous-key grace.
Rate limit start: 30 lần/10 phút theo remote address do servlet nhìn thấy; không tin client X-Forwarded-For. Sau proxy có thể gom chung IP; cần chốt trusted proxy/IP policy trước rollout provider thật. Redis down fail closed. Không bật wire/access log chứa query callback.

## Setup nền lần đầu

**Không cần bật OAuth để chạy S01 thông thường hoặc chạy integration tests của LIV-139.** Mặc định OAuth tắt; tests tự chuẩn bị key/provider fixtures. Chỉ làm phần dưới khi môi trường chưa có context key và chuẩn bị bật một provider thực. LIV-139 cung cấp foundation, không tự đăng ký GitHub/Google hay hoàn tất browser login khi chưa có phần tích hợp provider/frontend.

- DB/roles, JWT private/public keys, login-rate pepper và Redis: dùng [setup S01 hiện có](LIV-138-s01-authority-and-testing.md) và [Docker README](../../../infrastructure/docker/README.md), không tạo lại.
- DB chưa có V16: DBA chạy `platform-provisioning-writer-role.sql` trước V16 theo [runbook nâng cấp DB](flow1-platform-provision-tenant.md). OAuth foundation hiện ở V18; giữ volume và checksum migrations hiện hữu. Những ghi nhận V16/V17 OAuth ở phần lịch sử bên dưới không phải version cần cài mới.
- Origin/callback/completion và session cookie: dùng [cấu hình chung](#cấu-hình). HTTPS browser phải hợp lệ; certificate TLS và JWT keys là các tài nguyên riêng với context key.

### Context key 32 byte

File này mã hóa payload OAuth tạm bằng AES-GCM. **Tạo một lần**, ngoài Git, dùng lại khi restart; không dùng JWT private/public PEM hay login-rate pepper thay thế. Nếu đã có `oauth-context.key` và mount hoạt động, giữ nguyên đường dẫn đó, kể cả đường dẫn local cũ `s01-github-login/context`.

Windows PowerShell — đường dẫn dưới là đề xuất cho máy mới:

```powershell
$oauthContextDirectory = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-oauth\context'
New-Item -ItemType Directory -Force -Path $oauthContextDirectory -ErrorAction Stop | Out-Null
$oauthContextKeyPath = Join-Path $oauthContextDirectory 'oauth-context.key'
if (!(Test-Path -LiteralPath $oauthContextKeyPath)) {
    $contextKeyBytes = New-Object byte[] 32
    $randomNumberGenerator = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $randomNumberGenerator.GetBytes($contextKeyBytes)
        [IO.File]::WriteAllBytes($oauthContextKeyPath, $contextKeyBytes)
    } finally {
        $randomNumberGenerator.Dispose()
        [Array]::Clear($contextKeyBytes, 0, $contextKeyBytes.Length)
    }
}
if ((Get-Item -LiteralPath $oauthContextKeyPath).Length -ne 32) {
    throw 'Context key phải là 32 byte nhị phân, không phải chuỗi hex/base64.'
}
```

macOS/Linux — Bash, có OpenSSL:

```bash
set -euo pipefail
umask 077
case "$(uname -s)" in
  Darwin) oauthContextDirectory="$HOME/Library/Application Support/LivingDocs/secrets/s01-oauth/context" ;;
  Linux) oauthContextDirectory="${XDG_CONFIG_HOME:-$HOME/.config}/LivingDocs/secrets/s01-oauth/context" ;;
  *) exit 1 ;;
esac
mkdir -p "$oauthContextDirectory"
oauthContextKeyPath="$oauthContextDirectory/oauth-context.key"
if [[ ! -e "$oauthContextKeyPath" ]]; then
  (set -o noclobber; openssl rand 32 > "$oauthContextKeyPath")
fi
[[ -f "$oauthContextKeyPath" && "$(wc -c < "$oauthContextKeyPath")" -eq 32 ]] || exit 1
chgrp "$(id -g)" "$oauthContextDirectory" "$oauthContextKeyPath"
chmod 750 "$oauthContextDirectory"
chmod 640 "$oauthContextKeyPath"
```

Không in nội dung key. Chỉ user vận hành và runtime cần quyền đọc; image S01 dùng UID 10001. Trên Unix, nếu dùng quyền group như trên, bổ sung `group_add` bằng group ID của host (`id -g`) vào override private của S01 để container đọc được; kiểm mapping riêng nếu dùng rootless/user namespace và kiểm file sharing/SELinux theo host. Không mở quyền bằng `chmod 777`.

### Mount và env khi bật provider

Chạy S01 trực tiếp: `S01_OAUTH_KEY_PATH` trỏ tới file trên host. Chạy container: mount riêng thư mục context **chỉ đọc** và đặt `S01_OAUTH_KEY_PATH` theo đường dẫn bên trong container. Không mount thư mục chứa Client Secret/TLS/JWT mới đè lên mount JWT hiện có.

Ví dụ thêm vào **override private đang dùng** khi môi trường đã có provider registration:

```yaml
services:
  identity-organization-service:
    environment:
      S01_OAUTH_ENABLED: ${S01_OAUTH_ENABLED:-false}
      S01_OAUTH_ORIGIN: ${S01_OAUTH_ORIGIN:-}
      S01_OAUTH_COMPLETION_URI: ${S01_OAUTH_COMPLETION_URI:-}
      S01_OAUTH_KEY_PATH: /run/oauth-secrets/oauth-context.key
      S01_SESSION_ALLOWED_ORIGINS: ${S01_OAUTH_ORIGIN:-}
      S01_SESSION_COOKIE_SECURE: "true"
    volumes:
      - ${S01_OAUTH_SECRETS_DIR:?Set the absolute host context directory}:/run/oauth-secrets:ro
```

Trên Unix, có thể thêm `group_add: ["${S01_OAUTH_HOST_GROUP_ID:?Set the host group ID}"]` cùng cấp `environment`, rồi đặt `S01_OAUTH_HOST_GROUP_ID` bằng group ID đã chọn trong env private. Overlay provider đã khai báo mount/env tương đương thì dùng lại, không thêm một bản sao. `--env-file` chỉ cung cấp biến nội suy Compose; container chỉ nhận biến được khai báo trong service. Sau khi đổi env phải recreate container.

Khi provider được bật, S01 cần đọc được đúng 32 byte và validate origin/callback/completion; key sai/không đọc được phải sửa cấu hình thay vì sinh lại để né lỗi. Các replica trong cùng môi trường dùng cùng key; không đổi key theo mỗi lần deploy vì flow đang dở sẽ hết hiệu lực. Provider credentials, profile và browser acceptance thuộc task tích hợp provider.

Nguồn trực tiếp: `OAuthContextCodec`, `OAuthClientConfiguration`, `application.yaml` và Dockerfile S01; đối chiếu với nền LIV-139 `97de264` ngày 11/12/2026, tác giả/lịch sử theo Git. Các đoạn setup trên mô tả cấu hình dùng chung; không được tính là live provider E2E PASS. Kết quả kiểm thử nền nằm trong phần kiểm chứng của tài liệu này.

## Contracts

`s01-identity.yaml` mô tả 6 helper operations feature-gated; inventory Gateway=false. API-005/006 giữ BLOCKED_SECURITY. JSON success dùng SuccessResponse; callback protocol redirect là ngoại lệ.
GET start cần Origin hợp lệ hoặc browser-controlled Sec-Fetch-Site=same-origin khi browser không gửi Origin cho GET; cross-site navigation bị từ chối. POST complete cần Origin + X-OAuth-CSRF cùng browser cookie; POST link/reauth-start/password-proof còn cần active session CSRF. Link-start yêu cầu proof. Callback dùng state/browser binding thay Origin.

Bản 139 cung cấp backend endpoint; FE completion và provider buttons thuộc 140/141. Route S02 `/integrations/github/complete` không dùng lại cho anonymous login.

## Kiểm chứng và giới hạn

Chạy từ repository root, JDK 21 + Maven + Docker Desktop:

```powershell
mvn -o -f backend/identity-organization-service/pom.xml -B -ntp '-Dlivingdocs.security.session.cookie-secure=true' '-Dtest=OAuthFlowIntegrationTest,SessionLifecycleIntegrationTest,RegistrationIntegrationTest,LoginIntegrationTest' '-DreuseForks=false' verify
python scripts/validate_gateway_openapi.py
```

Bỏ `-o` nếu máy chưa có dependencies. Cookie override cô lập khỏi `.env` local HTTP, không sửa production config. JVM riêng từng test class có thể dùng khi IDE đồng thời compile target. Lượt full review cuối chạy Maven mặc định (reuse fork) sau khi dừng sửa source để kiểm regression theo runner thông thường.

Tests: PostgreSQL17/Redis8.2, migration/JPA/RLS; create/relogin/OAuth-only/collision; subject namespaces; proof/link/replay/logout; state/browser/PKCE S256 request; expiry; tamper/AAD; concurrency; Spring filter callback/completion; local credential/session regression. OAuth token/user-info là test beans chỉ trong test class, không phải github.com/Google live. Không tính suite này là live provider E2E, HTTPS deployment acceptance hoặc toàn bộ S01 regression.

Log: `backend/identity-organization-service/target/liv139-final-verify.log`; kết quả bàn giao phải đọc từ log sau khi process kết thúc. Postman collection kèm theo dùng cho negative HTTP/manual khi có server enabled; chưa tự chứng minh đã chạy.

Trước merge: peer review, remote CI trên commit thật và đối chiếu runtime/static OpenAPI từng operation. Trước 140/141 acceptance: registration/secret thật, HTTPS same-origin FE completion, code exchange/consent thực, ID token negative tests ở provider profile và browser multi-tab/session replacement.

## Kết quả local ngày 10/12/2026

- 23:28 (+07): Maven verify bốn suite PASS 47/47 (OAuth 21, Login 9, Register 7, Session 10), không failure/error/skip.
- Sau bổ sung same-origin GET không Origin: 23:29 (+07), OAuth verify lại PASS 22/22; JAR package/repackage PASS. Xem `target/liv139-oauth-final.log`.
- Static Gateway inventory PASS: 142 APIs, 113 exact Gateway entries, 32 route groups, không internal exposure. Schema OpenAPI S01 PASS.
- Diff whitespace check PASS. Hai file staged sẵn `.gitignore`, `.codegraph/.gitignore` được giữ nguyên, không stage code mới.
- Tại lượt triển khai đầu (trước đợt review bên dưới): chưa chạy full S01 suite, Gateway runtime, Postman collection, browser thực hoặc remote CI. OAuth protocol test dùng provider test beans + Spring filter thật + PostgreSQL/Redis thật; không phải live provider.
- Branch local `codex/LIV-139-oauth-foundation`; chưa commit/push/PR/Jira mutation. Không tự đánh Jira Done.

## Rà soát coverage và readiness (10/12/2026)

Đối chiếu trực tiếp AC Jira LIV-139 (reporter TIỀN HUỲNH PHẠM HỮU, updated 10/12/2026 22:37 +07) và code trên branch local. Đánh giá theo case/assertion, không có số liệu line/branch coverage phần trăm.

| Nhóm | Happy case | Bad/race case | Evidence class |
| --- | --- | --- | --- |
| External Identity | Create OAuth-only, relogin stable subject | Email collision/unverified, inactive, namespaces khác nhau, concurrent creation | OAuthFlowIntegrationTest |
| Explicit linking | Password proof → provider proof → link | Proof hết hạn/sai phiên/replay, sai password/actor, spent refresh, logout trong consent, không chuyển external ownership | OAuthFlowIntegrationTest |
| OAuth reauthentication | Provider đã linked tạo proof mới | Subject chưa linked không được dùng làm proof | OAuthFlowIntegrationTest |
| State/browser | Callback đúng state/cookie | State sai/lặp, cookie thiếu/lặp, provider/issuer sai, query lạ, hết hạn, replay đồng thời | OAuthFlowIntegrationTest |
| PKCE | Framework giữ verifier và S256 challenge qua encrypted persistence | Token fixture so SHA-256(verifier) với challenge và reject verifier đã bị sửa; invalid grant không tạo Identity/session | OAuthFlowIntegrationTest |
| Redirect/config | Exact public callback, fixed FE completion | Callback sai origin, token endpoint HTTP, unknown provider/traversal; Host/X-Forwarded-Host không đổi callback | OAuthClientConfigurationTest + OAuthFlowIntegrationTest |
| Completion | JSON JWT + browser session; không HttpSession/token URL | CSRF/Origin sai, CSRF cookie/header cùng giá trị nhưng khác context, expiry; hai completion cạnh tranh dùng DB winner | OAuthFlowIntegrationTest |
| Encryption/RLS | AES-GCM JSON read-back, app role/RLS | AAD khác context bị từ chối; role không BYPASSRLS | OAuthFlowIntegrationTest |
| Provider error/limit | Token/user-info fixture qua Spring filter | Denied consent, invalid grant, Redis unavailable/limit exhaustion | OAuthFlowIntegrationTest + OAuthSecurityIntegrationTest (unit dependency mock) |
| OIDC adapter | Map configured issuer + sub sau framework verification | OIDC principal thiếu configured issuer bị từ chối | OAuthFlowIntegrationTest |
| Migration | Upgrade DB có data V17 → V18, rerun/validate | Giữ nguyên Identity/password cũ | OAuthMigrationIntegrationTest |
| Local regression | Register/Login/refresh/logout | Các case negative và authz/migration hiện hữu trong full S01 suite | Kết quả Maven full review |

Các sửa từ review:
- Start/link và completion trước đây lấy khóa session/context khác thứ tự, có nguy cơ deadlock khi cùng browser start lại đúng lúc completion. Completion nay dùng scalar projection actor ID để lock session trước, rồi đọc/revalidate context dưới FOR UPDATE. Không load entity trước khóa để tránh JPA first-level cache giữ status cũ.
- Retry duplicate nay nhận diện SQLSTATE 23505 + Hibernate constraint metadata, không dựa thông báo lỗi SQL bản địa hóa.
- Tách dependency XML nhiều dòng, format Java mới theo AOSP 4 spaces; bỏ fully-qualified type bị lặp trong thân code và dependency injection không dùng; làm rõ SQL V16. V16 chưa phát hành, chưa áp vào DB vận hành trong lượt này.
- Provider token/user-info trong test là fixture beans, PostgreSQL/Redis và Spring filter chain là thật. Không gọi đó là live provider.

Ngoài phạm vi readiness 139: cấu hình GitHub App thật/mapper email GitHub và browser live thuộc 140; Google signing/issuer/audience/nonce với provider thật thuộc 141. Theo chỉ đạo mới, không tạo tài liệu setup GitHub cho 140 trong lượt review này.

Ready for local peer review khác Ready to merge: full S01/contract local phải PASS; remote CI và reviewer độc lập vẫn cần trên PR thật. Không chuyển Jira Done dựa vào component fixtures.

### Kết luận đợt review cuối

- Full S01 `mvn -o -f backend/identity-organization-service/pom.xml -B -ntp '-Dlivingdocs.security.session.cookie-secure=true' verify`: **PASS 137/137**, 0 failure/error/skip; JAR package/repackage PASS. Hoàn tất 10/12/2026 23:55:29 +07, thời lượng 4:23.
- Trong đó: OAuth flow 36; config allowlist 3; rate-limit 2; V15→V16 upgrade 1. Các unit test dependency mock được phân biệt với DB/Redis integration và provider test beans.
- Lượt full trước có đúng một lỗi expected migration count 15 thay vì 16. Đã sửa assertion và thêm kiểm tra V16 do named migrator chạy + FORCE RLS cho hai bảng OAuth; full suite sau sửa PASS.
- OpenAPI schema, Gateway inventory, Maven XML và whitespace checks PASS. Dependency OAuth2 Client đã tách nhiều dòng đúng indent POM; Java mới AOSP 4 spaces và imports rõ ràng; SQL khai báo dễ đọc.
- Readiness: **đủ local technical peer review cho LIV-139**; không còn blocker local được phát hiện trong đợt review này. Đây không phải approval độc lập hoặc quyền merge. Remote CI/reviewer vẫn pending; Postman/browser/live provider chưa chạy.
- Không thay đổi frontend/S02, không tạo setup GitHub, không commit/push/tạo PR/sửa Jira. Hai file staged có sẵn được giữ nguyên.

Evidence chính: `backend/identity-organization-service/target/liv139-full-review-final.log`. Command full review ở trên không dùng filter `-Dtest` và không dùng fork override. Coverage được đánh giá theo case/AC; không tuyên bố phần trăm line/branch coverage.

## Đồng bộ develop ngày 11/12/2026

Nguồn chính: ref `origin/develop` được fetch trực tiếp, merge commit `b34776da2b56af77a3ceabac0136f746a4955d69`, PR #74 LIV-192. Git metadata ghi tác giả Huynh Pham Huu Tien, committer GitHub, thời điểm merge 10/12/2026 23:57:26 +07. Đây là nguồn sơ cấp trong repository; các kết luận bên dưới đối chiếu diff và lệnh kiểm tra local, không suy ra remote CI đã PASS từ commit message.

- Branch LIV-139 fast-forward từ `4196da5` lên `b34776d`, khôi phục toàn bộ thay đổi local. Hai conflict nội dung ở `auth-chain-ci.yaml` và `PlatformProvisioningRequestIntegrationTest` đã hợp nhất.
- V16 trên develop thuộc HTTP tenant provisioning: receipt/idempotency, writer role chuyên dụng, API-015/Gateway, UI Platform Admin và tests/runbook. Giữ nguyên SQL V16 đã merge; đổi tên migration OAuth chưa phát hành sang V17, nội dung SQL giữ nguyên từng byte.
- CI kiểm tra 17 migrations và 21 bảng RLS (19 của develop + 2 OAuth), giữ các privilege checks và Newman acceptance mới của LIV-192. Test fresh migration kiểm tra V17 do named migrator cài và FORCE RLS hai bảng OAuth. Test OAuth upgrade nay bắt đầu từ V16 có Identity/password cũ, áp đúng một migration V17, rerun/validate.
- Exception handler, success codes, static/runtime contracts giữ đồng thời provisioning và OAuth; Gateway OAuth vẫn chưa public. Inventory hiện tại: 143 APIs, 114 exact Gateway method/path entries, 33 route groups.
- Prerequisite DB mới từ develop: DBA chạy `infrastructure/docker/platform-provisioning-writer-role.sql` trước V16. Xem runbook `flow1-platform-provision-tenant.md`. Lượt đồng bộ chỉ dùng DB Testcontainers cho verification, chưa nâng cấp DB vận hành hoặc rebuild stack đang chạy. Không chạy Flyway repair để che version collision.
- Các kết quả 137 tests và V15→V16 OAuth ở phần review ngày 10/12 là lịch sử trên base cũ; kết quả sau đồng bộ nằm trong evidence JSON và các log `target/liv139-develop-sync-*.log`.
- Giữ nguyên staging ban đầu của `.gitignore` và `.codegraph/.gitignore` (so sánh binary patch). Không commit/push/tạo PR trong lượt đồng bộ. Bản stash trước sync được giữ để đối chiếu.

### Kết quả sau đồng bộ

- Full S01 Maven verify: **PASS 146/146**, 0 failure/error/skip; JAR package/repackage PASS. Hoàn tất 11/12/2026 00:08:35 +07, 4:58. Bao gồm 42 OAuth-related tests và 9 test HTTP provisioning mới từ develop. Log: `target/liv139-develop-sync-verify.log`.
- Gateway routing: **PASS 14/14**, 0 failure/error/skip. Log: `target/liv139-develop-sync-gateway.log`.
- Frontend ba suite vừa đổi: **PASS 16/16**, TypeScript `tsc --noEmit` PASS. Log: `target/liv139-develop-sync-frontend.log`. Log còn stderr của negative network cases; không có test failure. Maven có cảnh báo Netty/Redis khi teardown context; process exit 0.
- Static OpenAPI schema, inventory và CI YAML PASS; migration version không trùng trong từng service (S01:17, S02:7, S04:11). Kiểm tra JAR thực tế có đúng 17 migration, V16 provisioning + V17 OAuth, không còn resource OAuth V16 cũ.
- Diff whitespace/conflict checks PASS; binary patch của hai file staged ban đầu giữ nguyên. Đủ local technical review sau đồng bộ; remote CI, reviewer độc lập, live provider/browser và Newman acceptance chưa chạy trong lượt này.

## Review và nâng cấp DB local trước khi tạo draft PR

Đối chiếu lại trực tiếp Jira LIV-139 ngày 11/12/2026; nội dung issue vẫn cập nhật 10/12/2026 22:37 +07, reporter TIỀN HUỲNH PHẠM HỮU, assignee HAI NGUYEN XUAN. Nguồn sơ cấp: https://huutiense25.atlassian.net/browse/LIV-139 . Review lại diff, flow callback/completion/linking, scalar lock projection, external uniqueness, feature gating và các assertion/evidence sau đồng bộ; chưa phát hiện blocker mới trong scope 139. Đây là self-review, chưa thay thế approval độc lập hoặc remote CI.

DB được nâng cấp là PostgreSQL local hiện có, container `livingdocs-postgres-1`, volume `livingdocs_postgres_data`; không phải DB production từ xa. Trước thay đổi đã lưu full custom-format pg_dump ngoài Git, kiểm tra archive bằng `pg_restore --list` thành công; chưa diễn tập full restore. DB ban đầu ở V14. Đã chạy `platform-provisioning-writer-role.sql` bằng DBA, rồi dùng chính Flyway dependencies từ JAR S01 đã verify với named migrator để áp V15, V16 và V17. Checksum validation mặc định vẫn bật. Validate sau migrate PASS, migrate lại thực thi 0 migration; V15/V16/V17 đều ghi `installed_by=ld_s01_migrator`.

Hậu kiểm: 21 bảng RLS; FORCE RLS cho receipt provisioning và hai bảng OAuth; writer NOLOGIN/NOBYPASSRLS, membership SET-only, quyền INSERT cột tenant hẹp và không có UPDATE; app không được INSERT tenant trực tiếp. Digest toàn bộ các row Identity, tenant và membership trước/sau giống nhau (16 Identity, 3 tenant, 14 membership). OAuth vẫn tắt mặc định. Chỉ PostgreSQL được khởi động cho lượt nâng cấp, các application container vẫn dừng. Log: `target/liv139-real-db-upgrade.log`; evidence JSON lưu thời gian và kết quả. Trạng thái này cập nhật phát biểu “chưa nâng cấp DB” của lượt đồng bộ trước.

Các file chuẩn bị đưa vào PR chỉ gồm OAuth foundation S01, migration V17, regression tests cần thiết, contracts, CI counts và tài liệu/evidence LIV-139. Hai file ignore local giữ ngoài commit. Live provider/browser, setup GitHub 140 và remote CI không được tính là PASS trong evidence local.

### Develop cập nhật ngay trước khi push

PR #75 LIV-193 được merge lên develop `3424c6551c1ad5b198ea1c1f736494ea86a7cdd7` lúc 11/12/2026 00:43:13 +07, Git author Huynh Pham Huu Tien, committer GitHub. Đã fetch trực tiếp ref mới và rebase bảy commit LIV-139 chưa push, không có conflict. Diff PR vẫn đúng 44 file task; hai file ignore vẫn chỉ staged local. Kiểm tra Git subtree xác nhận toàn bộ S01 và contracts giữ nguyên so với tree đã PASS 146 tests; không chạy lại backend chỉ vì thay lịch sử commit.

Full frontend sau tích hợp có 136/138 PASS khi chạy mặc định nhiều worker; hai lỗi tại RepositoryGrants (timeout 5000ms) và GitHubConnect (async ErrorState wait), nằm ngoài diff LIV-139. Giữ nguyên source/assertions và chạy lại full suite một worker để kiểm tra ảnh hưởng tải máy; kết quả chi tiết trong evidence JSON. Không che lượt fail hoặc sửa frontend ngoài scope 139.

Kết quả chạy lại: `npm test -- --maxWorkers=1` **PASS 23 files / 138 tests**, bao gồm cả RepositoryGrants và GitHubConnect; `npm run typecheck` PASS, process exit 0. Chưa kết luận runner mặc định ổn định vì lượt song song vẫn có hai failure timing đã ghi nhận. Log: `target/liv139-final-frontend-serial.log`. S01 146/146 và Gateway 14/14 thuộc tree backend/contracts không thay đổi sau cập nhật frontend này.

## Đồng bộ V18 và epoch xác thực ngày 11/12/2026

Nguồn sơ cấp: `origin/develop` đã fetch trực tiếp, merge commit `813a8ff8120a12d3cd33e03dad7ef64da2211271`, PR #78. Git metadata ghi tác giả Huynh Pham Huu Tien, committer GitHub, 11/12/2026 01:31:37 +07. Migration V17 trên develop đã được dùng cho platform administration. Giữ nguyên V17 đã merge và chuyển migration OAuth chưa merge sang V18; SQL OAuth giữ nguyên checksum `-923282006`. Branch đã chia sẻ được đồng bộ bằng merge, giữ bảy commit triển khai cũ; không rebase/force-push.

Ngoài giải quyết sáu conflict và CI count 18 migrations/21 bảng RLS, luồng OAuth được thích nghi với `AuthenticatedIdentity.authnVersion`, `LockedSession` và thứ tự khóa Identity → refresh session → OAuth context mới trên develop. Callback lưu snapshot Identity/epoch đã xác thực trong payload mã hóa; completion chỉ phát JWT/session cho đúng epoch đó. OAuth chain dùng chung AccessTokenLifecycleGuard. Test mới chứng minh: đăng nhập tài khoản có epoch khác 0; epoch đổi sau callback không nâng proof cũ lên epoch mới; JWT cũ bị chặn trước khi tạo password proof. Contract response không đổi.

### Kiểm chứng source và migration

- Full S01 verify **162/162 PASS**, 0 failure/error/skip; JAR package PASS, kết thúc 08:19:54 +07, 3:53. Trong đó 45 tests liên quan OAuth: flow 39, config 3, rate limit 2, upgrade V17→V18 1.
- Gateway routing **15/15 PASS**. OpenAPI S01, CI YAML và static inventory PASS: 152 APIs, 123 exact Gateway method/path entries, 35 route groups, không internal exposure.
- JAR có đúng 18 migration: V17 platform + V18 OAuth, không còn bản copy OAuth V16/V17 trong build output. Log: `target/liv139-v18-sync-verify.log`, `target/liv139-v18-gateway.log`.

### DB local đã áp OAuth V17 trước đó

Đây là xử lý một lần cho DB local `livingdocs` hiện có, không phải migration dành cho môi trường mới. Đã pg_dump toàn bộ ra ngoài Git, restore backup vào DB clone `livingdocs_liv139_v18_verify` và thử toàn bộ quy trình trên clone trước khi áp dụng lên DB gốc.

Runner tạm chỉ chấp nhận local URL, user `ld_s01_migrator`, đúng một record V17 có script `V17__oauth_external_identities_and_contexts.sql`, checksum `-923282006`, success=true và chưa có V18. Trong transaction có advisory lock, đổi duy nhất version/script của record OAuth sang V18; giữ checksum, installed_by và lịch sử thứ tự thực thi. Sau đó áp migration V17 platform còn thiếu bằng outOfOrder trong runner một lần. Không sửa checksum, không xóa history/table hoặc chạy repair để bỏ qua lỗi. Với cấu hình Flyway mặc định sau đó: validate PASS, migrate lại 0 migration; đủ 18 record thành công và 21 bảng RLS. Không bật outOfOrder trong cấu hình ứng dụng.

Digest của toàn bộ các trường dữ liệu cũ trong Identity, tenant, membership, external identity và OAuth context giống trước/sau trên cả clone và DB gốc; hai cột epoch/admin mới của V17 được loại khỏi phép so sánh dữ liệu cũ. SQL OAuth không chạy lần hai, dữ liệu cũ được giữ lại. Log clone/local: `target/liv139-v18-clone-upgrade.log`, `target/liv139-v18-local-db-upgrade.log`; evidence JSON lưu thời gian và kết quả. Backup được giữ ngoài repository để đối chiếu/khôi phục.
