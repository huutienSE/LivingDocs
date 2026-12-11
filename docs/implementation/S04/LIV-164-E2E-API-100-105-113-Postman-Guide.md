# LIV-164 — Chạy Postman E2E từ API-100 và API-105 đến API-113

Collection chạy bằng Developer JWT qua Gateway. Luồng tạo một Document test, tạo Draft gắn với commit GitHub, sửa nội dung, đọc evidence và Submit sang Staff Review. Hai request chuẩn bị snapshot gọi thẳng S01 và S02 để đối chiếu SHA mà API-105 lưu. [Collection Postman E2E](../../../tests/postman/liv164-developer-document-e2e.postman_collection.json) · [Phạm vi LIV-164](../LIV-164-document-read-apis.md)

## 1. Chuẩn bị môi trường test

- Dùng S04 từ nhánh `feature/LIV-164-s04-developer-document-apis-v2` hoặc bản đã có đủ API của [PR #48](https://github.com/huutienSE/LivingDocs/pull/48). S01 và S02 cần bản có quyền resolve của [PR #43](https://github.com/huutienSE/LivingDocs/pull/43) và [PR #44](https://github.com/huutienSE/LivingDocs/pull/44).
- Chuẩn bị cùng một `tenantId`, `workspaceId`, `repositoryConnectionId` và `collectionId`. Collection S04 phải `ACTIVE` và cùng workspace. Repository Connection S02 phải `ACTIVE`, gắn GitHub App đã cài trên repo test và có nhánh hoặc PR hợp lệ. Với `TRACKED_BRANCH`, chọn một nhánh đang được S02 track và giữ HEAD ổn định suốt lượt chạy. Nếu môi trường chưa có connection hoặc grant, dùng hướng dẫn dựng fixture và Folder 4 của Flow 1. [Hướng dẫn S01/S02 và repo grant](../S02/Flow1-Full-Postman-Guide.md#cách-1-chạy-trực-tiếp-trên-postman-desktop-cho-nhóm-trưởng-bấm-từng-bước-hoặc-run-collection)
- JWT chính là của Developer có `WORKSPACE_VIEW`, `DOCUMENT_READ` và `DOCUMENT_AUTHOR` trong đúng workspace/repo, với Repository Grant `ACTIVE/VERIFIED`. JWT thứ hai dùng để kiểm ngoài scope, có quyền đọc ở một scope khác và thiếu quyền trên repository test.
- Trong registry S01, entry `s04` cần tenant test, operations `authorization:evaluate` và `source:resolve`, cùng audiences `livingdocs-s01-internal` và `livingdocs-s02-internal`. Secret gốc khớp BCrypt hash trong registry và được mount cho S04. [Cấu hình workload S01](../authorization/LIV-138-pr2-service-jwt-fresh-authorization.md)

Với Compose local, S02 cần `LIVINGDOCS_SOURCE_SERVICE_JWKS_URI=http://identity-organization-service:8081/.well-known/jwks.json`, `LIVINGDOCS_SOURCE_HTTP_ALLOW_INSECURE_TRANSPORT=true` và `LIVINGDOCS_SOURCE_LOOKUP_GITHUBREADYSTATUSES=CONNECTED`. Cấu hình `LIVINGDOCS_SOURCE_GITHUB_CLIENTID` và `S02_GITHUB_SECRETS_DIR` theo GitHub App test. `S02_SOURCE_RESOLVE_URI` mặc định trỏ tới API-069 trong mạng Compose. Có thể đặt `GATEWAY_RESPONSE_TIMEOUT=30s` khi GitHub phản hồi chậm. Giữ môi trường thật dùng HTTPS. [Cấu hình Compose](../../../infrastructure/docker/compose.yaml)

Với DB local đã có roles và schemas, chạy từ `infrastructure/docker`:

```powershell
docker compose --profile platform --profile services --profile gateway up -d --build redis identity-organization-service repository-integration-service document-governance-service api-gateway
docker compose ps
```

Nếu tạo DB mới, làm theo các bước PostgreSQL roles, secrets và bootstrap trong README trước khi chạy service. [README Compose](../../../infrastructure/docker/README.md)

## 2. Import collection và điền environment

Import `liv164-developer-document-e2e.postman_collection.json` vào Postman Desktop và chọn environment test local. Có thể dùng lại environment của lượt Resolve Binding, sau đó kiểm `s04Base` và bổ sung `collectionId`, `outOfScopeDeveloperJwt`.

| Biến | Giá trị |
| --- | --- |
| `s01Base`, `s02Base` | Mặc định `http://127.0.0.1:8081` và `http://127.0.0.1:8082`. Token endpoint và API-069 đi trực tiếp vào hai service. |
| `s04Base` | `http://127.0.0.1:8080` cho Gateway. Sửa nếu environment cũ đang trỏ tới `:8084`. |
| `tenantId`, `workspaceId`, `repositoryConnectionId`, `collectionId` | UUID từ fixture hoặc dữ liệu test cùng scope ở bước 1. |
| `targetKind`, `targetRef` | Ví dụ `TRACKED_BRANCH` và `refs/heads/main`. Với PR dùng `PR` và số PR dưới dạng chuỗi. |
| `s04WorkloadSecret` | Secret gốc của workload `s04`, dùng trong request A01 với Basic Auth. |
| `developerJwt`, `outOfScopeDeveloperJwt` | Hai JWT còn hạn theo quyền ở bước 1. |
| `draftContent`, `editedContent` | Giữ mẫu có sẵn để kiểm API-107 thực sự tạo content revision mới. |

Collection tự sinh `Idempotency-Key` và lưu `e2eDocumentId`, `e2eVersionId`, `resolvedSha`, `resolvedConfigRevision`, ETag và `e2eEvidenceRef` từ response. Mỗi lần chạy đầy đủ tạo một Document mới và submit một Draft test. Giữ token và secret trong environment local.

### Tạo environment bằng script

Từ thư mục gốc repo, chạy lệnh sau trong Git Bash trên Windows hoặc Bash trên Linux/macOS. Script dùng Python 3.

```bash
bash tests/postman/setup-liv164-env.sh
```

Import file `PRIVATE.postman_environment.json` theo đường dẫn script in ra. File nằm dưới `backend/document-governance-service/target/liv164-postman-*/`. Điền UUID, chọn target và điền ba trường nhạy cảm trong Postman theo bảng trên. Mỗi lần gọi tạo một file riêng, sẵn các URL và giá trị mẫu từ collection.

Nếu đã có thông tin fixture, đặt các biến shell `LIV164_TENANT_ID`, `LIV164_WORKSPACE_ID`, `LIV164_REPOSITORY_CONNECTION_ID`, `LIV164_COLLECTION_ID` trước khi chạy để điền sẵn UUID. Tùy chọn `LIV164_S01_BASE_URL`, `LIV164_S02_BASE_URL`, `LIV164_GATEWAY_BASE_URL` dùng khi đổi cổng. File `.env` trong `infrastructure/docker` vẫn dùng cho cấu hình service khi chạy Compose.

Kiểm script bằng `python -m unittest discover -s tests/postman -p 'test_setup_liv164_env.py'` từ gốc repo.

## 3. Chạy A → B → C → D

Chọn **Run Collection**, chạy một iteration theo thứ tự bên dưới. Khi chạy tay, dùng cùng một environment và gửi request 01–02 liên tiếp vì Service JWT hiệu lực 60 giây. Khi một bước lỗi, xem response của bước đó trước khi chạy tiếp.

| Request | Kết quả cần thấy |
| --- | --- |
| **01–02 · S01 và API-069** | S01 trả `200 SERVICE_TOKEN_ISSUED`, S02 trả `200 SOURCE_RESOLVED` với đúng scope, target, SHA và config revision. |
| **03–05 · API-100 → API-101 → API-105** | Tạo Document `201`, đọc metadata `200` và thấy `latestVersionId` là `null`. Tạo Draft `201` với SHA từ API-069. |
| **06–09 · API-105 → API-101/104/106** | SHA khác HEAD trả `409 STALE_SHA`. API-101 trỏ vào Draft vừa tạo, API-104 thấy đúng một version. API-106 trả nội dung gốc, binding và ETag. |
| **10–12 · API-107 → API-106** | Sửa Draft `200`, tăng revision. Gửi lại ETag cũ nhận `412 REVISION_CONFLICT`. API-106 đọc đúng nội dung mới, binding cũ và ETag hiện hành. |
| **13 · API-108** | `200 DOCUMENT_EVIDENCE_LOADED`, đúng version và SHA, có evidence UUID loại `MANUAL_DRAFT_CODE_COMMIT`. |
| **14–15 · API-113 → API-106** | `200 DOCUMENT_SUBMITTED` bằng ETag mới. API-106 xác nhận cùng version ở `IN_REVIEW / STAFF_REVIEW`, nội dung đã sửa và binding ghim ban đầu. |
| **16 · API-108 ngoài scope** | JWT thứ hai nhận `404 DOCUMENT_VERSION_NOT_FOUND` khi đọc evidence của version test. |

Nếu thiếu JWT thứ hai, chạy A–C và ghi Folder D đang chờ. Staff PASS, Publish và evidence chi tiết có lượt nghiệm thu riêng.

## 4. Chạy Newman và lưu kết quả

Từ thư mục gốc repo, dùng file environment riêng đã điền đủ biến test. Nếu bạn điền biến trong Postman, kiểm file dùng với Newman cũng có các giá trị local cần thiết:

```powershell
$reportDir = 'backend/document-governance-service/target/liv164-e2e'
New-Item -ItemType Directory -Force $reportDir | Out-Null
npx --yes newman@6.2.3 run tests/postman/liv164-developer-document-e2e.postman_collection.json `
  -e 'C:/path/to/PRIVATE.postman_environment.json' --bail failure `
  -r cli,json --reporter-json-export "$reportDir/newman-report.json"
```

Để bàn giao, ghi SHA build đang chạy, môi trường/Gateway, kết quả từng folder, `e2eDocumentId`, `e2eVersionId`, SHA nguồn, config revision và ETag trước/sau khi sửa. Giữ environment và report thô trên máy local. Lọc token, secret và header xác thực trong bản chia sẻ.

## 5. Xác định bước lỗi thường gặp

| Kết quả | Kiểm tra |
| --- | --- |
| Request 01 trả `401` hoặc `403` | Secret gốc `s04`, operation, audience và tenant trong workload registry. |
| Request 02 trả `401` hoặc `404` | Token còn hạn, JWKS/issuer của S01 và đúng Repository Connection/target. |
| Request 03 hoặc 05 trả `403` hoặc `404` | Quyền Developer, repository grant đã verify, UUID của workspace/collection và repo có cùng scope. |
| Request 05 trả `409 STALE_SHA` | HEAD có thể đã đổi giữa API-069 và API-105. Chạy lại cả collection trên HEAD ổn định. `409` ở request 06 là kết quả mong đợi. |
| Request 05 trả `503 SOURCE_RESOLVE_UNAVAILABLE` | Chạy lại 01–02 để tách lỗi cấp token và lỗi S02, rồi kiểm URL API-069 và secret mount phía S04. |
| Request 10 hoặc 14 trả `412` | Kiểm ETag của đúng `versionId` và đúng revision từ request 09 hoặc 12. `412` ở request 11 là kết quả mong đợi. |
