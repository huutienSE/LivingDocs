# LIV-140 — Checklist E2E đăng nhập GitHub

Cập nhật: 11/12/2026. Chạy sau [setup OAuth App/env](LIV-140-github-oauth-login.md). Nền LIV-139 đã merge vào develop (`613f1b4`, PR #77); migration OAuth hiện là V18. Không cần tạo lại app/khóa/DB để lặp lại kiểm thử.

## Trước khi chạy

- PostgreSQL, Redis, S01 và Gateway sẵn sàng; container đã nhận env mới. Không cần S02–S05 để kiểm login/API-038.
- Frontend mở được `https://localhost:3000/login`, browser tin certificate, nút GitHub đã bật. Dùng cùng hostname/scheme/port xuyên suốt.
- OAuth App có callback chính xác; credential private được cấp cho S01; context key đã mount đọc được. Giữ override TLS/JWT đang dùng.
- Tài khoản GitHub có email primary verified. Dùng profile browser thử nghiệm và bắt đầu từ màn login; nếu đã đăng nhập LivingDocs, logout bằng UI trước khi kiểm login lại.
- DevTools có thể bật Preserve log để xem chuỗi request; chỉ ghi đường dẫn, status, thuộc tính cookie và kết quả UI, không xuất code/state/token/cookie.

## Happy path trên GitHub thật

| Bước | Thực hiện | Điều kiện PASS |
| --- | --- | --- |
| 1 | Bấm **Đăng nhập bằng GitHub** | GET `/api/v1/auth/github/start` trả 200, browser đi đến `github.com/login/oauth/authorize`; PKCE S256, không có JWT trong response start |
| 2 | Đăng nhập/Authorize trên GitHub nếu được hỏi | Chỉ quyền profile/email cho app login, không yêu cầu repository; đã cấp quyền trước đó thì GitHub có thể bỏ qua màn consent |
| 3 | Browser trở về callback | GET `/api/v1/auth/github/callback` trả 303 tới `/auth/oauth/complete`; callback có `iss` đúng `https://github.com/login/oauth`; không ghi giá trị code/state |
| 4 | FE tự hoàn tất | POST `/api/v1/auth/oauth/complete` trả 200, có cookie và `X-OAuth-CSRF`; chỉ gửi một completion, JWT trong memory, URL trang không chứa JWT |
| 5 | Kiểm màn hình/context | GET `/api/v1/users/me/access-context` qua Gateway trả 200. User mới đến onboarding và không có tenant/role tự động; user hiện hữu theo quyền đang có |
| 6 | Reload | Refresh thành công và API-038 trả 200, giữ đúng Identity |
| 7 | Logout rồi reload | Logout trả 204, trở về login và không phục hồi phiên đã logout |
| 8 | Đăng nhập GitHub lại | Dùng lại cùng LivingDocs Identity theo GitHub numeric ID, không tạo external identity mới |

Cookie kỳ vọng: `__Secure-ld-oauth` Secure/HttpOnly/Lax, path `/api/v1/auth`; `ld_oauth_csrf` Secure/Strict, path `/`, JS đọc được. Completion thành công xóa cookie OAuth tạm và cấp `ld_refresh` Secure/HttpOnly/Strict, path `/api/v1/auth`, cùng session CSRF cookie. Không kiểm bằng cách sao chép giá trị cookie/token sang công cụ khác.

GitHub password/2FA/passkey và consent do người sở hữu account thực hiện nếu hệ thống yêu cầu. Không sửa callback để chèn token, không dùng token S02 để thay kết quả login S01.

## Bad cases và bằng chứng tương ứng

| Case | Cách kiểm / kỳ vọng | Loại bằng chứng |
| --- | --- | --- |
| Hủy consent | GitHub **Cancel** → completion cố định → thông báo hủy, không có phiên mới | Browser GitHub thật |
| Không thấy consent vì đã Authorize | Thu hồi authorization của **đúng app local** trong GitHub Settings → Applications → Authorized OAuth Apps, rồi start lại; không rotate Client Secret | Chuẩn bị cho case Cancel; sau đó Authorize lại và kiểm cùng Identity |
| State sai | Callback bị từ chối an toàn qua completion, không login | Postman collection; integration tests |
| Thiếu CSRF hoặc Origin khác | Completion trả 403, không cài session | Postman collection; integration tests |
| Method/provider không mở | Trả 401 theo collection, không mở thêm provider | Postman collection; Gateway tests |
| Callback thiếu/sai/duplicate `iss`, replay, context hết hạn, PKCE sai | Không login; callback giả không phá flow hợp lệ đang dở | Integration tests; một số HTTP negatives có trong live evidence |
| Email chưa verified/trùng account, thiếu scope, upstream lỗi | Error an toàn; không auto-link hoặc cấp quyền | Integration fixtures; chỉ gọi live PASS khi có account/tình huống thật riêng |
| StrictMode/hai tab/mạng lỗi completion | Không double-submit tự động hoặc cài token từ phiên cũ | Frontend/integration tests; live manual nếu môi trường cần |

## Smoke tự động và cách ghi kết quả

Import [Postman collection](../../../tests/postman/liv140-github-login.postman_collection.json), đặt `baseUrl` và `origin` cùng `https://localhost:3000`, trust CA public của môi trường rồi chạy toàn bộ: **6 request, 9 assertion, 0 failure** là kỳ vọng. Newman dùng được với cùng collection và `NODE_EXTRA_CA_CERTS` trỏ CA public; không tắt TLS verification. Không bắt đầu authorize từ Postman rồi mở URL sang browser: cookie jar khác nhau sẽ làm browser binding thất bại.

Ghi thời gian/môi trường, commit code hoặc image đang chạy, từng case/status/UI và loại bằng chứng. [Test evidence](LIV-140-test-evidence.json) chứa kết quả suite; [live evidence](LIV-140-live-evidence.json) ghi login/Cancel/relogin/refresh/logout thật đã chạy trên Windows. Không cộng fixture và browser thành một tuyên bố “100% E2E”.

Kiểm tra lại sau fetch/merge develop ngày 11/12/2026:

- Merge `cf7c55b` không đổi source tree; runtime local S01/Gateway/DB/Redis và frontend HTTPS đang chạy.
- Postman qua HTTPS thật lúc **13:33:56 +07**: **6 request, 9 assertion, 0 failure**, TLS verification bật. Artifact local: `backend/identity-organization-service/target/liv140-postman-after-develop-results.json`.
- Browser kiểm lại logout → reload vẫn ở login → GitHub relogin thật bằng grant hiện hữu → cùng Identity → reload giữ phiên; URL cuối không có query/token. Không lặp lại thu hồi grant/Cancel trong lượt này; bằng chứng Cancel thật vẫn ở live evidence trước đó.
- DB read-only lúc **13:38:31 +07**: một external identity, OAuth-only; 0 tenant/workspace membership và 0 workspace/platform role assignment. Đủ 18 migrations thành công, Flyway startup validate/schema V18 PASS. `installed_rank` không phải thứ tự version: DB local đã áp V17 sau V18, không được coi hàng cài cuối là version cao nhất hoặc chạy repair vì lý do này.
- Metadata tổng hợp không chứa email/code/state/token tại `backend/identity-organization-service/target/liv140-e2e-after-develop.json` (artifact local, ngoài commit). Không chạy lại full suite cho các sửa tài liệu và merge không đổi source tree; các case fixture vẫn được phân loại riêng ở trên.

Nguồn: code/config/test trong repository và kết quả runtime trực tiếp ngày 11/12/2026; tác giả/lịch sử implementation theo Git. Hành vi OAuth App tham chiếu [GitHub Docs chính chủ](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps), không có tác giả cá nhân/ngày cập nhật riêng trong bản đọc. Chưa xác nhận live E2E trên macOS/Linux/staging/production.
