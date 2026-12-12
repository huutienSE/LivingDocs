# LIV-133 — API inventory Sprint 3

Nguồn: LD-API-001 v0.4; so sánh với Gateway LIV-115, S04 PR LIV-118, FE PR LIV-119 và S02 LIV-122 (ngày 06/11/2026).

Không đánh dấu `CANDIDATE` thành `IMPLEMENTED` chỉ vì Gateway có route.

| API | Service | Method | Path | Trạng thái | Gateway |
| --- | --- | --- | --- | --- | --- |
| API-001 | S01 | `POST` | `/api/v1/auth/register` | IN_PROGRESS | Allowlist (public; implementation verification in LIV-136) |
| API-002 | S01 | `POST` | `/api/v1/auth/login` | IN_PROGRESS | Allowlist (public; access JWT only) |
| API-003 | S01 | `POST` | `/api/v1/auth/logout` | BLOCKED_SECURITY | Không public |
| API-004 | S01 | `POST` | `/api/v1/auth/refresh` | BLOCKED_SECURITY | Không public |
| API-005 | S01 | `GET` | `/api/v1/auth/github/start` | BLOCKED_SECURITY | Không public |
| API-006 | S01 | `GET` | `/api/v1/auth/github/callback` | BLOCKED_SECURITY | Không public |
| API-007 | S01 | `GET` | `/api/v1/users/me` | IMPLEMENTED | Allowlist (JWT) |
| API-008 | S01 | `PATCH` | `/api/v1/users/me` | IMPLEMENTED | Allowlist (JWT) |
| API-009 | S01 | `GET` | `/api/v1/users/me/notification-preferences` | IMPLEMENTED | Allowlist (JWT) |
| API-010 | S01 | `PATCH` | `/api/v1/users/me/notification-preferences` | IMPLEMENTED | Allowlist (JWT) |
| API-016 | S01 | `GET` | `/api/v1/tenants/current` | CANDIDATE | Allowlist (JWT) |
| API-017 | S01 | `GET` | `/api/v1/tenants/{tenantId}` | CANDIDATE | Allowlist (JWT) |
| API-018 | S01 | `PATCH` | `/api/v1/tenants/{tenantId}` | CANDIDATE | Allowlist (JWT) |
| API-019 | S01 | `POST` | `/api/v1/tenants/{tenantId}/invitations` | CANDIDATE | Allowlist (JWT) |
| API-023 | S01 | `GET` | `/api/v1/tenants/{tenantId}/memberships` | CANDIDATE | Allowlist (JWT) |
| API-024 | S01 | `PATCH` | `/api/v1/tenants/{tenantId}/memberships/{membershipId}` | CANDIDATE | Allowlist (JWT) |
| API-028 | S01 | `GET` | `/api/v1/tenants/{tenantId}/workspaces` | CANDIDATE | Allowlist (JWT) |
| API-029 | S01 | `POST` | `/api/v1/tenants/{tenantId}/workspaces` | CANDIDATE | Allowlist (JWT) |
| API-030 | S01 | `GET` | `/api/v1/workspaces/{workspaceId}` | CANDIDATE | Allowlist (JWT) |
| API-031 | S01 | `PATCH` | `/api/v1/workspaces/{workspaceId}` | CANDIDATE | Allowlist (JWT) |
| API-033 | S01 | `GET` | `/api/v1/workspaces/{workspaceId}/memberships` | CANDIDATE | Allowlist (JWT) |
| API-034 | S01 | `POST` | `/api/v1/workspaces/{workspaceId}/memberships` | CANDIDATE | Allowlist (JWT) |
| API-035 | S01 | `DELETE` | `/api/v1/workspaces/{workspaceId}/memberships/{membershipId}` | CANDIDATE | Allowlist (JWT) |
| API-036 | S01 | `PUT` | `/api/v1/workspaces/{workspaceId}/memberships/{membershipId}/roles` | CANDIDATE | Allowlist (JWT) |
| API-037 | S01 | `GET` | `/api/v1/workspaces/{workspaceId}/roles` | CANDIDATE | Allowlist (JWT) |
| API-038 | S01 | `GET` | `/api/v1/users/me/access-context` | IN_PROGRESS | Allowlist (JWT); LIV-138 PR 1 |
| API-046 | S02 | `GET` | `/api/v1/integrations/github/authorization` | IN_PROGRESS | Allowlist (JWT) |
| API-047 | S02 | `POST` | `/api/v1/workspaces/{workspaceId}/repository-connections` | IN_PROGRESS | Allowlist (JWT) |
| API-048 | S02 | `GET` | `/api/v1/workspaces/{workspaceId}/repository-connections` | IN_PROGRESS | Allowlist (JWT) |
| API-049 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/connection` | CANDIDATE | Allowlist (JWT) |
| API-050 | S02 | `POST` | `/api/v1/repositories/{repositoryId}/disconnections` | CANDIDATE | Allowlist (JWT) |
| API-051 | S02 | `POST` | `/api/v1/repositories/{repositoryId}/reauthorizations` | CANDIDATE | Allowlist (JWT) |
| API-052 | S02 | `POST` | `/api/v1/repositories/{repositoryId}/resyncs` | CANDIDATE | Allowlist (JWT) |
| API-053 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/pull-requests` | CANDIDATE | Allowlist (JWT) |
| API-054 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/pull-requests/{prNumber}` | CANDIDATE | Allowlist (JWT) |
| API-055 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/commits` | CANDIDATE | Allowlist (JWT) |
| API-056 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/source-events` | CANDIDATE | Allowlist (JWT) |
| API-057 | S02 | `GET` | `/api/v1/repositories/{repositoryId}/tracked-branches` | IN_PROGRESS | Allowlist (JWT) |
| API-058 | S02 | `PUT` | `/api/v1/repositories/{repositoryId}/tracked-branches` | IN_PROGRESS | Allowlist (JWT) |
| API-059 | S02 | `POST` | `/api/v1/repositories/{repositoryId}/rechecks` | CANDIDATE | Allowlist (JWT) |
| API-068 | S02 | `POST` | `/integrations/github/webhooks` | IMPLEMENTED | Allowlist (opt-in HMAC) |
| API-069 | S02 | `POST` | `/internal/v1/source/resolve` | IN_PROGRESS | Không public |
| API-070 | S02 | `POST` | `/internal/v1/source/validate` | IN_PROGRESS | Không public |
| API-071 | S02 | `POST` | `/internal/v1/source/content` | IN_PROGRESS | Không public |
| API-077 | S03 | `POST` | `/api/v1/analysis-jobs` | CANDIDATE | Allowlist (JWT) |
| API-078 | S03 | `GET` | `/api/v1/analysis-jobs/{jobId}` | CANDIDATE | Allowlist (JWT) |
| API-079 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/analysis-jobs` | CANDIDATE | Allowlist (JWT) |
| API-080 | S03 | `POST` | `/api/v1/analysis-jobs/{jobId}/replay` | CANDIDATE | Allowlist (JWT) |
| API-081 | S03 | `GET` | `/api/v1/analysis-jobs/{jobId}/evidence` | CANDIDATE | Allowlist (JWT) |
| API-082 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/drift-issues` | CANDIDATE | Allowlist (JWT) |
| API-083 | S03 | `GET` | `/api/v1/drift-issues/{driftIssueId}` | CANDIDATE | Allowlist (JWT) |
| API-084 | S03 | `GET` | `/api/v1/drift-issues/{driftIssueId}/history` | CANDIDATE | Allowlist (JWT) |
| API-085 | S03 | `GET` | `/api/v1/drift-issues/{driftIssueId}/evidence` | CANDIDATE | Allowlist (JWT) |
| API-086 | S03 | `GET` | `/api/v1/drift-issues/{driftIssueId}/suggestions` | CANDIDATE | Allowlist (JWT) |
| API-087 | S03 | `POST` | `/api/v1/drift-issues/{driftIssueId}/dismiss` | CANDIDATE | Allowlist (JWT) |
| API-088 | S03 | `POST` | `/api/v1/drift-issues/{driftIssueId}/suggestions/{suggestionId}/decisions` | CANDIDATE | Allowlist (JWT) |
| API-089 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/code-entities` | CANDIDATE | Allowlist (JWT) |
| API-090 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/dependencies` | CANDIDATE | Allowlist (JWT) |
| API-091 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/drift-metrics` | CANDIDATE | Allowlist (JWT) |
| API-092 | S03 | `GET` | `/api/v1/repositories/{repositoryId}/drift-policy` | CANDIDATE | Allowlist (JWT) |
| API-093 | S03 | `PUT` | `/api/v1/repositories/{repositoryId}/drift-policy` | CANDIDATE | Allowlist (JWT) |
| API-096 | S03 | `POST` | `/internal/v1/analysis-jobs` | INTERNAL_CANDIDATE | Không public |
| API-097 | S03 | `POST` | `/internal/v1/revalidation/impact` | INTERNAL_CANDIDATE | Không public |
| API-098 | S03 | `GET` | `/internal/v1/analysis-jobs/{jobId}/outcome` | INTERNAL_CANDIDATE | Không public |
| API-099 | S04 | `GET` | `/api/v1/workspaces/{workspaceId}/documents` | IN_PROGRESS | Allowlist (JWT) |
| API-100 | S04 | `POST` | `/api/v1/workspaces/{workspaceId}/documents` | CANDIDATE | Allowlist (JWT) |
| API-101 | S04 | `GET` | `/api/v1/documents/{documentId}` | CANDIDATE | Allowlist (JWT) |
| API-102 | S04 | `PATCH` | `/api/v1/documents/{documentId}/metadata` | CANDIDATE | Allowlist (JWT) |
| API-103 | S04 | `GET` | `/api/v1/documents/{documentId}/source-links` | IN_PROGRESS | Allowlist (JWT) |
| API-104 | S04 | `GET` | `/api/v1/documents/{documentId}/versions` | CANDIDATE | Allowlist (JWT) |
| API-105 | S04 | `POST` | `/api/v1/documents/{documentId}/versions` | CANDIDATE | Allowlist (JWT) |
| API-106 | S04 | `GET` | `/api/v1/document-versions/{versionId}` | CANDIDATE | Allowlist (JWT) |
| API-107 | S04 | `PATCH` | `/api/v1/document-versions/{versionId}/content` | CANDIDATE | Allowlist (JWT) |
| API-108 | S04 | `GET` | `/api/v1/document-versions/{versionId}/evidence` | CANDIDATE | Allowlist (JWT) |
| API-109 | S04 | `GET` | `/api/v1/document-versions/{versionId}/changes` | CANDIDATE | Allowlist (JWT) |
| API-110 | S04 | `GET` | `/api/v1/document-versions/compare` | CANDIDATE | Allowlist (JWT) |
| API-111 | S04 | `GET` | `/api/v1/document-versions/{versionId}/attribution` | CANDIDATE | Allowlist (JWT) |
| API-112 | S04 | `POST` | `/api/v1/document-versions/{versionId}/regenerate` | CANDIDATE | Allowlist (JWT) |
| API-113 | S04 | `POST` | `/api/v1/document-versions/{versionId}/submit` | IN_PROGRESS | Allowlist (JWT) |
| API-114 | S04 | `POST` | `/api/v1/document-versions/{versionId}/revalidations` | CANDIDATE | Allowlist (JWT) |
| API-115 | S04 | `GET` | `/api/v1/review-queue` | IN_PROGRESS | Allowlist (JWT) |
| API-116 | S04 | `GET` | `/api/v1/document-versions/{versionId}/review-context` | IN_PROGRESS | Allowlist (JWT) |
| API-117 | S04 | `GET` | `/api/v1/document-versions/{versionId}/review-comments` | IN_PROGRESS | Allowlist (JWT) |
| API-118 | S04 | `POST` | `/api/v1/document-versions/{versionId}/review-comments` | IN_PROGRESS | Allowlist (JWT) |
| API-119 | S04 | `PATCH` | `/api/v1/document-versions/{versionId}/staff-edits` | IN_PROGRESS | Allowlist (JWT) |
| API-120 | S04 | `POST` | `/api/v1/document-versions/{versionId}/staff-decisions` | IN_PROGRESS | Allowlist (JWT) |
| API-121 | S04 | `GET` | `/api/v1/document-versions/{versionId}/review-history` | IN_PROGRESS | Allowlist (JWT) |
| API-122 | S04 | `GET` | `/api/v1/approval-queue` | CANDIDATE | Allowlist (JWT) |
| API-123 | S04 | `GET` | `/api/v1/document-versions/{versionId}/approval-context` | CANDIDATE | Allowlist (JWT) |
| API-124 | S04 | `POST` | `/api/v1/document-versions/{versionId}/manager-decisions` | PLANNED | Allowlist (JWT) |
| API-125 | S04 | `GET` | `/api/v1/document-versions/{versionId}/approval-history` | CANDIDATE | Allowlist (JWT) |
| API-126 | S04 | `POST` | `/api/v1/document-versions/{versionId}/approval-assignments` | CANDIDATE | Allowlist (JWT) |
| API-127 | S04 | `POST` | `/api/v1/document-versions/{versionId}/publish` | PLANNED | Allowlist (JWT) |
| API-128 | S04 | `POST` | `/api/v1/document-versions/{versionId}/exports` | PLANNED | Allowlist (JWT) |
| API-129 | S04 | `GET` | `/api/v1/document-versions/{versionId}/exports` | CANDIDATE | Allowlist (JWT) |
| API-131 | S04 | `GET` | `/api/v1/workspaces/{workspaceId}/collections` | IMPLEMENTED | Allowlist (JWT) |
| API-132 | S04 | `POST` | `/api/v1/workspaces/{workspaceId}/collections` | IMPLEMENTED | Allowlist (JWT) |
| API-133 | S04 | `GET` | `/api/v1/collections/{collectionId}` | CANDIDATE | Allowlist (JWT) |
| API-134 | S04 | `PATCH` | `/api/v1/collections/{collectionId}` | CANDIDATE | Allowlist (JWT) |
| API-136 | S04 | `POST` | `/api/v1/knowledge/search` | CANDIDATE | Allowlist (JWT) |
| API-137 | S04 | `GET` | `/api/v1/knowledge/linked-code-entities` | CANDIDATE | Allowlist (JWT) |
| API-138 | S04 | `GET` | `/api/v1/workspaces/{workspaceId}/templates` | IN_PROGRESS | Allowlist (JWT) |
| API-139 | S04 | `POST` | `/api/v1/workspaces/{workspaceId}/templates` | IN_PROGRESS | Allowlist (JWT) |
| API-140 | S04 | `GET` | `/api/v1/templates/{templateId}` | IN_PROGRESS | Allowlist (JWT) |
| API-141 | S04 | `PATCH` | `/api/v1/templates/{templateId}` | IN_PROGRESS | Allowlist (JWT) |
| API-160 | S04 | `POST` | `/internal/v1/document-candidates` | INTERNAL_CANDIDATE | Không public |
| API-161 | S04 | `GET` | `/internal/v1/document-candidates/{operationId}` | INTERNAL_CANDIDATE | Không public |
| API-162 | S04 | `POST` | `/internal/v1/documents/context` | IN_PROGRESS | Không public |
| API-163 | S04 | `POST` | `/internal/v1/document-versions/{versionId}/source-guard` | INTERNAL_CANDIDATE | Không public |
| API-164 | S05 | `POST` | `/internal/v1/ai/executions` | IN_PROGRESS | Không public |
| API-165 | S05 | `GET` | `/internal/v1/ai/executions/{executionId}` | IN_PROGRESS | Không public |
| API-166 | S05 | `GET` | `/internal/v1/ai/executions/{executionId}/result` | IN_PROGRESS | Không public |
| API-167 | S05 | `POST` | `/internal/v1/ai/executions/{executionId}/cancel` | IN_PROGRESS | Không public |
| API-168 | S05 | `POST` | `/internal/v1/ai/context/retrieval` | IN_PROGRESS | Không public |
| API-169 | S05 | `POST` | `/internal/v1/ai/index-sync` | IN_PROGRESS | Không public |
| API-170 | S04 | `PUT` | `/api/v1/documents/{documentId}/source-links` | IN_PROGRESS | Allowlist (JWT) |
| API-171 | S04 | `POST` | `/internal/v1/documents/source-links/lookup` | IN_PROGRESS | Không public |

## Các vấn đề chặn tích hợp

1. **M01 API-115:** S04 đã có controller/service/JPA và schema cụ thể trên nhánh task; xem `docs/implementation/LIV-144-staff-review-queue-implementation.md`. Còn chờ owner duyệt DTO, tích hợp FE và remote CI trước khi coi contract ổn định.
2. **M02 API-116:** S04 context controller/service/JPA and strong ETag are implemented on the task branch; see `docs/implementation/LIV-145-staff-review-context-implementation.md`. Owner/FE DTO review and legacy content/artifact/source integrations remain pending.
3. **M03:** FE xử lý `FORBIDDEN_SCOPE`, S04 PR #20 trả `REVIEW_FORBIDDEN`; Thịnh cần bổ sung mã mới vào `describeError()` hoặc thống nhất lỗi với Hải.
4. **M04:** S04 API-120 đã có `documentId` và `sourceBinding`; không còn coi đó là thiếu DTO. FE cần xác thực evidence `ref` là `document_evidence_id` UUID, giới hạn tối đa 100 phần tử không trùng, và semantics retry nguyên `If-Match`/key.
5. **M05:** S01/Gateway access JWT và JWKS đã có implementation LIV-137; domain service E2E và Refresh Token thuộc task sau. Không dùng mock issuer để tuyên bố FLOW PASS.
6. **M06:** S02 LIV-122 dùng contract authoritative SHA internal; `source/resolve`, `source/validate` không được route public. Chốt `SourceValidationReceipt` cùng Tiến trước khi S04 publish.
7. **M07:** Cookie-backed auth refresh/logout và GitHub OAuth callback chưa đạt chính sách CSRF/session. Webhook `API-068` đã triển khai HMAC + replay/outbox (`IMPLEMENTED`) với Gateway opt-in (`GATEWAY_GITHUB_WEBHOOK_ENABLED=false` mặc định).
8. **M08:** Manager approval LIVE task LIV-120 cần no-self-approval, fresh authorization; Publish LIVE task LIV-123 cần source validation; có route không thay thế business guards.

## Quy tắc đóng mismatch

- Owner S04 Hải chốt API-115/116/120; owner FE Thịnh chốt DTO, 401/403/409/412/428, ETag và UUID evidence.
- Owner S02 Tiến chốt receipt nội bộ; owner S01 chốt JWT trust; Gateway chỉ mở đúng public method/path.
- Cần PR, CI, review và integration evidence trước khi chuyển từ Candidate sang Implemented.

## LIV-137 vận hành và handoff

`POST /api/v1/auth/login` nhận email/password local và trả `SuccessResponse` chứa access JWT 15 phút. S01 tra cứu identity, so khớp BCrypt, giới hạn 10 lần/5 phút theo HMAC của email chuẩn hóa và 300 lần/phút toàn hệ thống qua Redis. Không lấy IP từ forwarded headers; proxy trust và phân bổ quota nhiều client là follow-up production hardening. Redis hoặc pepper không khả dụng thì Login trả 503, không phát token. Sai credential trả cùng 401; vượt quota trả 429 với `Retry-After`. Mọi Login response có `Cache-Control: no-store`.

Key RSA >=2048 bit được mount ngoài repository: S01 dùng PKCS#8 private PEM và X.509 public PEM; `/.well-known/jwks.json` chỉ công bố public key. `JWT_ISSUER=urn:livingdocs:s01`, `JWT_AUDIENCE=livingdocs-api`, Gateway container dùng `http://identity-organization-service:8081/.well-known/jwks.json`, host dùng `http://127.0.0.1:8081/.well-known/jwks.json`. Khi rotation, mount previous public key cùng current public key ít nhất 15 phút cộng thời gian JWKS cache; đổi private/public/current atomically rồi mới bỏ previous. Không commit PEM, pepper hoặc JWT. Gateway dùng Spring Security/Nimbus để xác minh chữ ký và cache response JWKS 30 giây với single-flight để hạn chế unknown-`kid` refetch; khi không thể xác minh bằng trusted key thì fail closed.

Kiểm thử cục bộ: chạy Maven bằng JDK 21 trong `backend/identity-organization-service` và `infrastructure/api-gateway`; S01 integration cần Docker cho PostgreSQL 17 và Redis. OpenAPI validator: `python3 scripts/validate_gateway_openapi.py` với PyYAML. Postman: `bash tests/postman/setup-liv137-env.sh`, sau đó chạy Newman command được in ra trên S01 local. Gateway/domain E2E phải dùng token thật đi qua Gateway tới protected business endpoint có chính sách quyền đã được chốt; hiện chờ LIV-138/S04, không tính test mock là FLOW PASS.

| Follow-up | Dependency | Owner đề xuất |
| --- | --- | --- |
| Refresh Rotation | Session store, rotation và CSRF contract | S01 owner |
| Logout/Revocation | Refresh/session lifecycle và token policy | S01 owner |
| Session Management | Session model, thiết bị và retention | S01 owner |
| Password Reset/Change | Identity proof, email delivery và credential lifecycle | S01 owner |
| Email Verification | Mail delivery và verification state | S01 owner |
| Domain JWT + 403 E2E | Protected S04 endpoint và quyền LIV-138/PR #26 | S04 owner cùng S01 owner |

## LIV-151 onboarding helpers

Catalog keys reuse the five approved operationIds; no new numeric API IDs are assigned. Gateway remains disabled for these helpers until the integration slice.

| Catalog key | Method | Path | State | Gateway |
| --- | --- | --- | --- | --- |
| githubAuthorizationContextCreate | POST | `/api/v1/integrations/github/authorization-contexts` | IN_PROGRESS | Allowlist (JWT; callback GET uses state + cookie) |
| githubAuthorizationCallback | GET | `/api/v1/integrations/github/authorization/callback` | IN_PROGRESS | Allowlist (JWT; callback GET uses state + cookie) |
| githubAuthorizationInstallationsList | GET | `/api/v1/integrations/github/authorization-contexts/{contextId}/installations` | IN_PROGRESS | Allowlist (JWT; callback GET uses state + cookie) |
| githubAuthorizationRepositoriesList | GET | `/api/v1/integrations/github/authorization-contexts/{contextId}/installations/{installationId}/repositories` | IN_PROGRESS | Allowlist (JWT; callback GET uses state + cookie) |
| githubAuthorizationContextCancel | DELETE | `/api/v1/integrations/github/authorization-contexts/{contextId}` | IN_PROGRESS | Allowlist (JWT; callback GET uses state + cookie) |

## LIV-139 OAuth foundation

Six provider-neutral helper operations remain IN_PROGRESS and disabled by default. LIV-140 adds opt-in Gateway exposure for OAuthComplete and concrete API-005/006; the other provider/link helpers remain closed. Concrete schemas: s01-identity.yaml.

## LIV-194 Platform Administration

| API | Service | Method | Path | Status | Gateway |
| --- | --- | --- | --- | --- | --- |
| API-173 | S01 | `GET` | `/api/v1/platform/overview` | IMPLEMENTED | Allowlist (JWT) |
| API-174 | S01 | `GET` | `/api/v1/platform/tenants` | IMPLEMENTED | Allowlist (JWT) |
| API-175 | S01 | `GET` | `/api/v1/platform/tenants/{tenantId}` | IMPLEMENTED | Allowlist (JWT) |
| API-176 | S01 | `PUT` | `/api/v1/platform/tenants/{tenantId}/status` | IMPLEMENTED | Allowlist (JWT) |
| API-177 | S01 | `GET` | `/api/v1/platform/identities` | IMPLEMENTED | Allowlist (JWT) |
| API-178 | S01 | `GET` | `/api/v1/platform/identities/{identityId}` | IMPLEMENTED | Allowlist (JWT) |
| API-179 | S01 | `PUT` | `/api/v1/platform/identities/{identityId}/status` | IMPLEMENTED | Allowlist (JWT) |
| API-180 | S01 | `PUT` | `/api/v1/platform/identities/{identityId}/platform-admin` | IMPLEMENTED | Allowlist (JWT) |
| API-181 | S01 | `GET` | `/api/v1/platform/s01/audit-events` | IMPLEMENTED | Allowlist (JWT) |

## LIV-140 GitHub Login

API-005/006 and OAuthComplete are IN_PROGRESS with exact Gateway routes. Anonymous exposure is opt-in through GATEWAY_GITHUB_LOGIN_ENABLED; S01 requires the oauth-github profile and S01_OAUTH_ENABLED. GitHub start returns OAuthStartApiResponse; callback returns 303 to the fixed completion page; completion uses context cookies and X-OAuth-CSRF. Other provider/link helpers retain their existing exposure.

## LIV-141 Google OIDC Login

OAuthGoogleStart (`GET /api/v1/auth/google/start`) và OAuthGoogleCallback (`GET /api/v1/auth/google/callback`) là IN_PROGRESS, feature-gated bởi `GATEWAY_GOOGLE_LOGIN_ENABLED`. S01 bật profile `oauth-google` và OAuth nền. Dùng chung OAuthComplete; chỉ yêu cầu `openid email`, callback 303, không trả token trên URL. Provider/link helper khác tiếp tục đóng ở Gateway.
