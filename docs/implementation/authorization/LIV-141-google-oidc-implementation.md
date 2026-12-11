# LIV-141 — Thiết kế và triển khai Google OIDC

Cập nhật: 11/12/2026. Áp dụng cho [LIV-141](https://huutiense25.atlassian.net/browse/LIV-141), nhánh `feature/LIV-141-second-provider-login`, tạo từ `develop` tại `27d847acbada9f76d9af752020c51ecc9e4b4aa3`. Nhánh đã fast-forward lên `develop` tại `74670d8` ngày 11/12/2026, thêm 33 commit từ base ban đầu (gồm lần sync đầu `d43d907` và PR #84 được merge trong lúc kiểm tra). Không có conflict thủ công; Gateway YAML, Compose và env example được auto-merge và đối chiếu lại. Các SHA trên là base dùng kiểm chứng; commit triển khai và trạng thái CI được truy vết theo Git/PR của nhánh LIV-141.

Tài liệu này mô tả implementation để review. Cách tạo OAuth Client, điền env và chạy local nằm trong [hướng dẫn setup Google](LIV-141-google-oidc-login.md). Kết quả kiểm chứng và phần chưa hoàn tất nằm trong [test evidence](LIV-141-test-evidence.json).

## Yêu cầu và các quyết định đã chốt

LIV-141 yêu cầu provider đăng nhập thứ hai chạy E2E thật trên nền OAuth/OIDC đã có: kiểm protocol và danh tính provider, đăng nhập lại giữ Identity, xử lý collision/link không an toàn và lỗi provider; có bằng chứng DB, Gateway, browser và CI. Fixture test hoặc tạo PR riêng lẻ không thay thế nghiệm thu E2E.

Phương án dưới đây đã được duyệt trong phiên triển khai ngày 11/12/2026 trước khi code. Đây là quyết định trong chat, không phải tuyên bố Jira/Confluence đã được cập nhật.

| Quyết định | Phương án triển khai |
| --- | --- |
| Provider và protocol | Google OpenID Connect, authorization code với PKCE S256; dùng Spring Security OAuth2 Client/OIDC |
| Quyền yêu cầu | Chỉ `openid email`; không yêu cầu `profile`, Gmail, Drive hoặc offline access |
| Origin và callback | Local `https://localhost:3000`; callback `/api/v1/auth/google/callback`; trang frontend hoàn tất cố định `/auth/oauth/complete` |
| Khóa danh tính | `(provider=google, issuer=https://accounts.google.com, sub)`; không dùng email làm external key |
| Tạo tài khoản | Email phải có và được provider xác minh. OAuth-only Identity không có local password, không tự cấp tenant/membership/role |
| Trùng email | Trả `OAUTH_ACCOUNT_CONFLICT`; không tự link/merge với tài khoản password hoặc GitHub |
| Đăng nhập lại | Lookup theo external key trước; giữ Identity đã liên kết dù email hiện tại thay đổi. Không tự đồng bộ email |
| Phiên ứng dụng | Dùng session/JWT hiện có; JWT trả qua POST completion và chỉ giữ trong memory frontend; refresh cookie HttpOnly |
| Bật/tắt | S01 profile `oauth-google` cùng OAuth nền; cờ Gateway/frontend độc lập với GitHub, mặc định tắt |

## HLD và luồng xử lý

```mermaid
sequenceDiagram
    participant B as Browser / Frontend
    participant G as Gateway
    participant S as S01 / Spring OIDC
    participant P as Google
    participant D as PostgreSQL
    B->>G: GET /api/v1/auth/google/start
    G->>S: Chuyển đúng method/path
    S->>D: Context bind browser/state/CSRF, PKCE và nonce
    S-->>B: 200 authorizationUrl + cookie tạm
    B->>P: Authorize với openid email
    P-->>B: Callback code hoặc lỗi
    B->>G: GET /api/v1/auth/google/callback
    G->>S: Callback cùng cookie browser
    S->>D: Claim context một lần, kiểm state/iss/config
    S->>P: Đổi code với PKCE, xác minh ID token qua JWKS
    S->>D: Lưu principal tối thiểu đã xác minh
    S-->>B: 303 /auth/oauth/complete cố định
    B->>G: POST /api/v1/auth/oauth/complete + Origin/CSRF
    G->>S: Chuyển cookie và header
    S->>D: Resolve/create Identity, tạo session, consume context
    S-->>B: 200 JWT JSON + session cookies
    B->>G: API-038 với JWT trong memory
    G->>S: Kiểm JWT và lấy access context
    S-->>B: Identity và quyền hiện có
```

1. Start trả JSON, không redirect trực tiếp. Frontend chỉ chuyển tới endpoint HTTPS chính xác `https://accounts.google.com/o/oauth2/v2/auth`, từ chối URL sai host/path, user-info hoặc fragment.
2. S01 dùng resolver/context repository của LIV-139 để tạo PKCE S256 và lưu authorization request được mã hóa. Spring thêm nonce cho OIDC. Callback được dựng từ origin cấu hình, không dựa vào Host/Forwarded do request cung cấp.
3. Callback kiểm context/browser/state/config và authorization-response `iss=https://accounts.google.com` trước khi đổi code. Claim context commit trước network exchange để chống xử lý song song/replay.
4. Spring OIDC kiểm chữ ký ID token từ JWKS, issuer, audience, thời gian và nonce. `sub` dùng làm subject ổn định. Google cung cấp email/email_verified trong ID token đã xác minh nên không gọi thêm UserInfo cho Google; cấu hình này không bỏ qua bước xác minh ID token.
5. Google có thể gửi thêm `scope`, `authuser`, `prompt` và metadata khác trên callback. Những tham số không nhận biết được bỏ qua; không dùng chúng làm danh tính/quyền. `state`, `code`, `error`, `error_description`, `error_uri`, `iss` vẫn phải đơn trị; code/error phải loại trừ nhau.
6. Callback thành công hoặc lỗi protocol đi tới trang hoàn tất cố định bằng 303. Lỗi được lưu dưới mã an toàn trong context; không đưa chi tiết upstream hoặc token vào URL.
7. POST completion kiểm Origin/CSRF, tạo phiên và consume context trong transaction hiện có. Frontend gọi completion một lần, kể cả effect replay của React StrictMode, rồi dùng AuthProvider/API-038 để điều hướng. Refresh/logout tái sử dụng cơ chế session đã có.

## Phần tái sử dụng và phần bổ sung

| Phần | Cách dùng trong LIV-141 |
| --- | --- |
| [OAuth foundation LIV-139](LIV-139-oauth-foundation.md) | Giữ `OAuthController`, `OAuthFlowServiceImpl`, resolver, context codec/repository, rate limiter và cookie factory; chỉ điều chỉnh callback để nhận metadata Google |
| External identity/persistence | Dùng `ExternalIdentityServiceImpl`, `identity.external_identities`, `identity.oauth_contexts` và unique constraints/RLS của V18; không thêm migration |
| Session và authority | Dùng session lifecycle, JWT issuer, refresh/logout, authn-version và API-038 hiện có; không lấy OAuth authorities làm quyền tenant |
| Frontend OAuth của LIV-140 | Dùng cùng completion page, `completeOAuthLogin`, AuthProvider và memory-only access token; bỏ phụ thuộc của completion vào riêng cờ GitHub |
| Google OIDC mới | Thêm profile production, cấu hình lấy claims từ ID token và entry Google trên frontend |
| Gateway | Đổi cấu hình login từ tên riêng GitHub sang `OAuthLoginSecurityConfig`, chỉ thêm exact routes cho provider được bật |
| Vận hành | Dùng context key/TLS/JWT/Redis hiện có; thêm biến Google và overlay Compose opt-in, không tạo service hoặc volume mới |

Context chỉ giữ dữ liệu tạm đã mã hóa và các digest theo nền LIV-139. Google access token/ID token không được lưu vào bảng external identities/context; authorized-client repository vẫn không persist provider token. Namespace của Google tách khỏi GitHub dù chuỗi subject trùng nhau.

## Contract và các file thay đổi

| Method/path | Contract | Hành vi |
| --- | --- | --- |
| `GET /api/v1/auth/google/start` | `OAuthGoogleStart` | Opt-in, trả authorization URL/expiry có kiểu, `Cache-Control: no-store` |
| `GET /api/v1/auth/google/callback` | `OAuthGoogleCallback` | Opt-in, 303 về completion cố định, không trả JWT |
| `POST /api/v1/auth/oauth/complete` | `OAuthComplete`, tái sử dụng | Origin/CSRF và cookie context; login thành công trả JWT JSON/session cookies |

Các operation Google dùng tên riêng, không chiếm API-005/006 của GitHub. Gateway chỉ cho anonymous exact GET start/callback của provider bật và POST completion dùng chung. Không mở wildcard provider, link hoặc reauthentication helper.

Đường dẫn dưới đây tính từ repository root:

| Nhóm | File và thay đổi |
| --- | --- |
| S01 registration | `backend/identity-organization-service/src/main/resources/application-oauth-google.yaml`: issuer discovery Google, credential từ env, scopes tối thiểu, callback và response issuer cố định |
| S01 OIDC | `backend/identity-organization-service/src/main/java/com/livingdocs/identity/config/GoogleOidcConfiguration.java`: lấy claims từ ID token đã xác minh; bỏ UserInfo round trip cho Google |
| S01 callback | `backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/OAuthSecurityConfiguration.java`: nối OIDC user service và xử lý lỗi Google qua fixed completion |
| S01 context | `backend/identity-organization-service/src/main/java/com/livingdocs/identity/service/impl/OAuthFlowServiceImpl.java`: chấp nhận metadata Google, giữ kiểm tra tham số protocol và binding |
| Runtime OpenAPI | `backend/identity-organization-service/src/main/java/com/livingdocs/identity/config/OAuthClientConfiguration.java`: operation Google khi profile bật |
| Gateway | `infrastructure/api-gateway/src/main/java/com/livingdocs/gateway/config/OAuthLoginSecurityConfig.java` thay tên class GitHub cũ; `infrastructure/api-gateway/src/main/resources/application.yaml` thêm routes/cờ Google |
| Frontend entry | `frontend/src/api/authApi.ts`, `frontend/src/features/auth/googleLogin.ts`, `frontend/src/features/auth/LoginPage.tsx`: start Google, kiểm URL, nút login và khóa các lựa chọn trong lúc chuyển provider |
| Frontend completion | `frontend/src/features/auth/oauthLogin.ts`, `frontend/src/features/auth/OAuthCompletePage.tsx`: dùng chung gate/thông báo lỗi; Google-only vẫn hoàn tất được |
| HTTPS frontend | `frontend/vite.config.ts`: yêu cầu certificate local khi một trong hai provider được bật |
| Compose/env | `infrastructure/docker/compose.yaml`, `infrastructure/docker/oauth-google.compose.yaml` và `.env.example` của S01/Gateway/Docker/frontend: biến Google, profile và flags; file `.env` thật giữ ngoài commit |
| Contract tĩnh | `contracts/openapi/s01-identity.yaml`, `contracts/openapi/sprint3-route-inventory.json`, `contracts/openapi/sprint3-inventory.md`, `scripts/validate_gateway_openapi.py`: đồng bộ exact routes/schema và kiểm helper khác tiếp tục đóng |

## Kiểm thử và trạng thái nghiệm thu

Mốc bằng chứng và base kiểm tra: [test evidence](LIV-141-test-evidence.json), được cập nhật sau đồng bộ develop ngày 11/12/2026 (UTC+7). Đây là bằng chứng kiểm tra local của implementation, không thay thế remote CI trên PR head.

| Kiểm chứng | Kết quả và giới hạn |
| --- | --- |
| S01 `mvn verify` | 224 test PASS, gồm 27 ca trong `GoogleOidcIntegrationTest`. Tiến trình test đặt OAuth mặc định tắt để không chịu ảnh hưởng `.env` chạy thật; các test OAuth tự bật fixture riêng |
| Google OIDC crypto | Dùng production Spring OIDC provider/decoder, ID token ký RSA và JWKS local. Kiểm signature/issuer/audience/nonce, expiry, thiếu subject/email, email chưa verified, replay và context binding. Bổ sung context expiry, inactive Identity, authn-version thay đổi, provider errors và duplicate protocol parameters. Provider transport là fixture |
| Identity và collision | Login/relogin giữ Identity; cùng subject khác provider tách Identity; collision với local/GitHub không tạo hoặc chuyển liên kết |
| Gateway | 52 test PASS: mặc định tắt, GitHub-only, Google-only, bật cả hai; forwarding, CORS, method/path sai và helper nhạy cảm |
| Frontend | 201 test PASS, gồm Google-only completion/StrictMode, gate/button, URL redirect không an toàn, recovery lỗi và kiểm không ghi JWT vào Web Storage; thêm Google-only lỗi completion và điều hướng Tenant Owner/Platform theo AuthProvider mới; TypeScript/Vite build PASS |
| Compose/runtime | Build cả 5 image S01/S02/S03/S04/Gateway thành công; chỉ recreate S01 và Gateway; 7 container khác giữ nguyên. Container Running, không cấu hình Docker Healthcheck; readiness được kiểm qua API HTTPS thực. DB giữ 18 migration thành công, version cao nhất V18 |
| Protocol qua runtime thật | Google/GitHub start, fixed callback, sai/missing issuer, Origin/CSRF, replay PASS. Invalid code đã gửi tới provider thật và bị từ chối. Denied response được mô phỏng qua HTTP, chưa thay cho thao tác Cancel trên Google UI |
| [Postman Google](../../../tests/postman/liv141-google-login.postman_collection.json) | 6 request / 10 assertions PASS, không chạy consent; trust CA local và giữ TLS verification |
| Browser Google E2E | PASS trên base cuối: logout 204, Google callback 303, completion/API-038 200; giữ đúng Identity trước logout và sau refresh. DB giữ 7 liên kết Google, không tạo thêm Identity/link Google; cookie đúng thuộc tính và cookie tạm được xóa. Bằng chứng lần đầu trước sync được giữ riêng trong JSON |
| Remote CI | Đối chiếu trực tiếp checks trên PR head đã push; bằng chứng local không tự xác nhận CI |

Các file test chính: `GoogleOidcIntegrationTest.java`; `GoogleLoginRoutingIntegrationTest.java`, `OAuthProvidersEnabledIntegrationTest.java` và regression Gateway hiện có; `GoogleLogin.test.tsx`, `GitHubLogin.test.tsx`, `authApiOAuth.test.ts`.

Chưa kết luận LIV-141 hoàn tất DoD chỉ từ test tự động; phần browser/session và CI phải được xác nhận theo evidence. Google relogin/cookie/API-038/refresh/logout và việc giữ Identity đã được ghi nhận trên base cuối bằng provider thật. Kết quả fixture và HTTP mô phỏng consent-denied được phân biệt với browser E2E. CI phải được kiểm riêng trên commit được đưa lên PR.

## Nguồn và độ tin cậy

| Nguồn | Tác giả, nơi đăng, thời gian | Cách sử dụng và mức xác thực |
| --- | --- | --- |
| [Jira LIV-141](https://huutiense25.atlassian.net/browse/LIV-141) | Reporter TIỀN HUỲNH PHẠM HỮU; assignee HAI NGUYEN XUAN; Atlassian LivingDocs; cập nhật 10/12/2026 | Nguồn yêu cầu trực tiếp, đã đọc; không chứng minh code hoặc E2E đã hoàn thành |
| [LIV-139 foundation](LIV-139-oauth-foundation.md), code hiện tại và Master Decisions trong `docs/engineering` | Tài liệu/source nội bộ, tác giả theo Git; đối chiếu working tree ngày 11/12/2026 | Nguồn trực tiếp cho phần tái sử dụng, persistence, session và quy tắc implementation; thay đổi local chưa có commit mới |
| [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect) | Google Identity / Google for Developers; cập nhật 19/11/2026, đối chiếu 11/12/2026 | Nguồn sơ cấp đáng tin cho protocol/claims, không phải bằng chứng ứng dụng đã được Google nghiệm thu |
| [Google OAuth web server](https://developers.google.com/identity/protocols/oauth2/web-server), [discovery metadata](https://accounts.google.com/.well-known/openid-configuration) | Google, tài liệu/endpoint chính chủ; truy cập 11/12/2026 | Kiểm cấu hình Web client, callback, endpoints/JWKS và PKCE/response issuer; cấu hình client đã được kiểm trực tiếp tại Console |
| [Test evidence](LIV-141-test-evidence.json) | Kết quả chạy local ngày 11/12/2026, được tổng hợp từ test reports và kiểm tra runtime | Bằng chứng thực nghiệm trong phạm vi đã ghi; phân biệt fixture, provider thật, browser chưa hoàn tất và CI chưa chạy |

## Review sau đồng bộ develop

- Không có conflict thủ công. Các phần monitoring của Gateway/Compose và routing platform/S03 mới từ develop được giữ nguyên; contract allowlist và dashboard validator đều PASS.
- Bổ sung biến OAuth nền/GitHub còn thiếu trong `.env.example` của S01/Gateway. Bốn env local có đủ key theo example, không trùng key; các giá trị đã có được giữ nguyên ngoại trừ Client Secret GitHub của env host đã được sửa từ nguồn private hợp lệ.
- Secret GitHub host cũ bị GitHub trả `incorrect_client_credentials`; credential Compose/private trả `bad_verification_code` khi thử cùng code cố ý không hợp lệ. Sau sửa, host và Compose khớp credential. Không lưu giá trị secret vào bằng chứng.
- Test S01/Gateway chạy tại `d43d907`; source S01/Gateway/Docker không đổi ở lần sync `74670d8`, đã đối chiếu bằng Git diff. Frontend được chạy lại toàn bộ và build trên `74670d8`.
- Không phát hiện blocker code còn mở trong phạm vi review local. Google relogin đã được xác nhận theo evidence; không đồng nhất kết quả local với Done khi CI/independent review chưa được xác nhận. Không đưa file ignore hoặc env thật vào commit.
