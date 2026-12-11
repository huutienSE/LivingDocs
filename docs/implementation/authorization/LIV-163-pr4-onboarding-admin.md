# LIV-163 PR4 — Tenant/Workspace onboarding, administration và hướng dẫn kiểm thử

> **Phạm vi:** HTTP onboarding cho Identity đã Register; Tenant Owner quản lý Member, Workspace và Role. Initial Tenant/Owner bootstrap vẫn qua Platform Admin/named operator của PR1. V1–V7 giữ nguyên.
>
> **Chọn đúng hệ điều hành và đường chạy:** [macOS (zsh)](#macos-zsh) hoặc [Windows (PowerShell 7)](#windows-powershell-7). Database đã có Flyway V9 thì dùng mục **Chạy lại V9** của hệ điều hành đó; V7/V8 thì dùng mục **Nâng cấp** sau khi backup. Máy mới cần hoàn thành [PR1](LIV-138-s01-authority-and-testing.md), [PR2](LIV-138-pr2-service-jwt-fresh-authorization.md) và [PR3](LIV-162-pr3-grant-lifecycle.md) trước. Không chạy SQL migration thủ công, `flyway repair`, reset Docker volume hoặc dùng số test cũ làm kết quả lần chạy mới.
>
> **Giới hạn E2E:** S01 58/58, Gateway 30/30 và Newman local onboarding 21 requests/29 assertions PASS ở các lượt kiểm trước. Đây là S01/Gateway với PostgreSQL và JWT thật, chưa phải Golden Flow 1 S01↔production S02↔S04 E2E. Email verification/delivery chưa có; password login không chứng minh quyền sở hữu email ngoài hệ thống.

## PR4 làm gì và kiểm đến đâu

~~~mermaid
sequenceDiagram
  participant Owner as Tenant Owner
  participant Recipient as Registered recipient
  participant Gateway as API Gateway
  participant S01 as S01 HTTP
  participant DB as PostgreSQL/RLS
  Owner->>Gateway: Invite email + User JWT
  Gateway->>S01: Authenticated request
  S01->>DB: Writer transaction; PENDING + audit
  S01-->>Owner: 202 generic receipt
  Recipient->>Gateway: List/Accept + own User JWT
  S01->>DB: Check identity, expiry and ACTIVE Tenant
  S01->>DB: Atomic ACCEPTED + ACTIVE Membership
  S01-->>Recipient: 200 membershipId
  Owner->>Gateway: Create Workspace, add member, replace roles
  S01->>DB: Scoped writer transaction + audit/revision
  Recipient->>S01: API-038/039 recompute fresh authority
~~~

| Operation | Actor | Kết quả |
| --- | --- | --- |
| POST /api/v1/tenants/{tenantId}/invitations | ACTIVE Tenant Owner | Email chuẩn hóa như Register/Login; chỉ tạo PENDING cho ACTIVE Identity đã đăng ký; generic 202 không lộ account existence |
| GET /api/v1/users/me/tenant-invitations | Recipient User JWT | Chỉ thấy PENDING Invitation của chính mình còn hạn, chưa cần Tenant Membership |
| POST /api/v1/users/me/tenant-invitations/{id}/accept | Recipient User JWT | Kiểm recipient ID/email; ACCEPTED và Tenant Membership ACTIVE cùng transaction; replay trả cùng Membership; cross-Tenant ACTIVE 409 |
| POST /api/v1/tenants/{tenantId}/invitations/cancel | ACTIVE Tenant Owner | Generic 202; hủy PENDING Invitation nếu tồn tại |
| GET/DELETE /api/v1/tenants/{tenantId}/memberships[/{id}] | ACTIVE Tenant Owner | List scoped; revoke bảo vệ self và Last Active Owner |
| GET/POST /api/v1/tenants/{tenantId}/workspaces | ACTIVE Tenant Owner | List ACTIVE; create với Idempotency-Key, replay 200, payload khác 409 |
| GET/POST/DELETE /api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships[/{id}] | ACTIVE Tenant Owner | Add ACTIVE Tenant Member; list active ancestors; revoke bỏ effective quyền ngay |
| PUT /api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships/{id}/roles | ACTIVE Tenant Owner | If-Match với roleSetVersion; thay cả active role set atomically; stale 412 |
| GET /api/v1/tenants/{tenantId}/workspaces/{workspaceId}/roles | ACTIVE Tenant Owner | Chỉ role catalog WORKSPACE |

Invitation lưu recipient_email_normalized bắt buộc, recipient_identity_id nullable để hỗ trợ invitation-before-registration sau này. MVP chỉ cho Accept khi đã bind ACTIVE Identity. TTL mặc định 7 ngày qua TENANT_INVITATION_TTL; expired Invitation không thể Accept. Không rewrite Gmail alias hoặc tự xác minh email.

Contract tĩnh và ví dụ nghiệp vụ nằm ở [S01 OpenAPI](../../../contracts/openapi/s01-identity.yaml); Springdoc runtime ở `http://127.0.0.1:8081/v3/api-docs`. Ví dụ Swagger là minh họa, không phải fixture DB. Invite/Cancel có `data: null` theo response thật; DELETE 204 không có body.

API-030 Workspace Detail để P1 vì frontend hiện chưa có consumer P0; Owner xem danh sách qua API-028. Các endpoint khác ghi CANDIDATE trong baseline contract không được suy là đã triển khai.

## Database và trust boundary

[Flyway V8](../../../backend/identity-organization-service/src/main/resources/db/migration/V8__tenant_workspace_onboarding.sql) thêm Invitation, admin idempotency và role_set_version. Unique partial index chặn hai PENDING Invitation cùng Tenant/email. ld_s01_app không có authority DML trực tiếp; ld_s01_http_writer có DML giới hạn theo cột và RLS theo Tenant. Invitation read của app chỉ dành cho recipient đúng Identity/email. Trigger ghi actor USER, audit và tăng authz_revision. V8 giữ nguyên checksum `1987822391` của database đã nâng; không chạy `flyway repair`.

[Flyway V9](../../../backend/identity-organization-service/src/main/resources/db/migration/V9__workspace_role_version_and_audit.sql) cập nhật audit function để hoạt động trước khi bootstrap CLI role và thêm trigger SECURITY INVOKER tăng role_set_version cho cả CLI lẫn HTTP khi role assignment đổi. ETag vì vậy tăng đơn điệu nhưng không nhất thiết đúng một đơn vị cho mỗi PUT. CLI/HTTP lấy cùng advisory lock trước khi kiểm Owner và mutate role, tránh stale If-Match hoặc lock ordering khác nhau. Flyway áp V9 cho cả database đã có V8 và fresh install; không sửa dữ liệu Invitation/Membership hiện có.

HTTP dùng [AuthorityWriteContext](../../../backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/AuthorityWriteContext.java): transaction mới, SET LOCAL actor/tenant, policy check, SET LOCAL ROLE, mutation, commit hoặc rollback. [AuthorityInvariants.lockTenant](../../../backend/identity-organization-service/src/main/java/com/livingdocs/identity/service/impl/AuthorityInvariants.java) dùng transaction advisory lock theo Tenant UUID cho cả CLI và HTTP ownership mutations; unique ACTIVE Tenant Membership index vẫn bảo vệ cross-Tenant concurrent Accept. Runtime không được UPDATE tenants trực tiếp, BYPASSRLS hay superuser.

# macOS (zsh)

## Nâng cấp từ V7/V8

Lệnh dành cho macOS, Docker Desktop, JDK 21, Node/npm, Python 3 và Maven Wrapper. Cần `.env` Compose, JWT secrets và PR1–PR3 baseline theo [Docker README](../../../infrastructure/docker/README.md); không in `.env`, key, JWT hoặc password. Mỗi khối chạy từ thư mục ghi ở dòng `cd`. Không xóa volume hiện có.

### Bước 0 — Preflight và xác định version thật

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs
git status --short
docker compose version
node --version
python3 --version
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
"$JAVA_HOME/bin/java" -version
cd infrastructure/docker
export S01_OPERATOR_DB_LOGIN="${S01_OPERATOR_DB_LOGIN:-config_only}"
export S01_OPERATOR_DB_PASSWORD="${S01_OPERATOR_DB_PASSWORD:-config_only}"
docker compose --profile services --profile gateway config --quiet
docker compose --profile platform up -d --wait postgres redis
docker compose ps
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history ORDER BY installed_rank"'
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT rolname, rolcanlogin, rolbypassrls FROM pg_roles WHERE rolname = '\''ld_s01_http_writer'\''"'
cd ../..
~~~

**Điểm dừng:** PostgreSQL/Redis healthy; Flyway history cho biết V7/V8/V9 nào đã `success=t`. Không dùng `psql -U postgres` nếu volume tạo với `POSTGRES_USER` khác. `config_only` chỉ giúp Compose parse operator profile đang tắt, không phải DB credential. V9 đã áp dụng: chuyển sang [chạy lại V9 trên macOS](#chạy-lại-v9-trên-macos). Thiếu baseline role/schema: theo PR1 runbook, không tạo fixture giả.

### Bước 1 — Java/Testcontainers trước khi nâng local volume

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs/backend/identity-organization-service
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./mvnw -B -ntp -Dtest=AdminMigrationUpgradeTest,TenantInvitationIntegrationTest,WorkspaceAdministrationIntegrationTest,MixedOwnerMutationIntegrationTest,AuthorityWriterPrivilegeIntegrationTest,ProvisioningIntegrationTest test
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./mvnw -B -ntp verify
cd ../../infrastructure/api-gateway
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./mvnw -B -ntp verify
cd ../..
~~~

**Điểm dừng:** targeted tests 0 failure/error; full S01 **58/58** và Gateway **30/30**, 0 fail/error/skip với source hiện tại. Testcontainers dùng PostgreSQL riêng, không mutate Compose DB. `AdminMigrationUpgradeTest` kiểm V7→V8→V9 và fresh install; `AuthorityWriterPrivilegeIntegrationTest` kiểm writer/RLS/pool; `MixedOwnerMutationIntegrationTest` kiểm CLI/HTTP race; các test khác kiểm Invite/Accept, role/revoke, Springdoc và CLI regression. Xem `target/surefire-reports/TEST-*.xml` để lấy số của **lượt vừa chạy**.

### Bước 2 — Backup, writer role và để Flyway áp V8/V9

Chỉ chạy khi DB ở V7 hoặc V8. Lưu backup ngoài Git, quyền file riêng tư. [Writer role bootstrap](../../../infrastructure/docker/http-writer-role.sql) có thể chạy lại an toàn; role phải tồn tại trước migration cần nó. Dùng DBA login cấu hình trong container, không dùng app login.

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs/infrastructure/docker
export S01_OPERATOR_DB_LOGIN="${S01_OPERATOR_DB_LOGIN:-config_only}"
export S01_OPERATOR_DB_PASSWORD="${S01_OPERATOR_DB_PASSWORD:-config_only}"
umask 077
LIV163_BACKUP="$HOME/Desktop/livingdocs-before-v9-$(date +%Y%m%d-%H%M%S).dump"
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$LIV163_BACKUP"
test -s "$LIV163_BACKUP"
docker compose exec -T postgres pg_restore --file=/dev/null < "$LIV163_BACKUP"
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' < http-writer-role.sql
docker compose --profile services --profile gateway up -d --build identity-organization-service api-gateway
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history WHERE version IN ('\''8'\'', '\''9'\'') ORDER BY version"'
cd ../..
~~~

**Điểm dừng:** backup khác rỗng và archive đọc được (`pg_restore` ở đây **không restore**); V8/V9 đều `success=t`; S01/Gateway chạy. Nếu Flyway fail, xem log và sửa nguyên nhân, không reset volume hoặc `flyway repair` để ép PASS. V8/V9 cấp quyền cụ thể; script bootstrap chỉ chuẩn bị NOLOGIN role và khả năng `SET ROLE`.

### Bước 3 — Runtime, Gateway và Postman/Newman

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs
curl -fsS http://127.0.0.1:8081/actuator/health
curl -fsS http://127.0.0.1:9091/actuator/health
curl -fsS -o /dev/null -w 'JWKS %{http_code}\n' http://127.0.0.1:8081/.well-known/jwks.json
curl -fsS -o /dev/null -w 'Springdoc %{http_code}\n' http://127.0.0.1:8081/v3/api-docs
curl -sS -o /dev/null -w 'public actuator %{http_code}\n' http://127.0.0.1:8080/actuator/health
npx --yes newman@6.2.3 run tests/postman/liv163-onboarding-admin.postman_collection.json \
  --folder 'Route smoke' --env-var gatewayUrl=http://127.0.0.1:8080 --reporters cli
~~~

**Điểm dừng:** hai health `UP`; JWKS/Springdoc 200; public Gateway actuator không mở (thiếu JWT 401); route smoke **13 requests/13 assertions/0 failed**. Route smoke chỉ kiểm Gateway authentication, chưa kiểm business flow. Management health chỉ publish tại host loopback port 9091; `/actuator/**` trên API port 8080 vẫn được bảo vệ.

Local onboarding cần một **test Tenant riêng** đã được PR1 Platform Admin/named operator bootstrap với ACTIVE Tenant Owner có email/password đăng nhập được. [Setup script](../../../tests/postman/setup-liv163-pr4-env.sh) hỏi Owner email, Tenant UUID, password qua terminal; tự sinh recipient email/password và Idempotency-Key trong private environment ngoài Git. Script không tạo Tenant/Membership hay ghi DB; collection mới Register recipient. Không dùng ID từ Swagger hoặc Tenant production. **Mỗi lần chạy folder Local onboarding flow phải tạo environment mới**, dù chạy bằng Postman hay Newman.

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs
LIV163_POSTMAN_GUI_ENV="$(./tests/postman/setup-liv163-pr4-env.sh | sed -n 's/^Private Postman environment: //p')"
test -r "$LIV163_POSTMAN_GUI_ENV"
printf 'Postman GUI environment: %s\n' "$LIV163_POSTMAN_GUI_ENV"
~~~

**Postman GUI:** Import [collection](../../../tests/postman/liv163-onboarding-admin.postman_collection.json) và file ở đường dẫn `$LIV163_POSTMAN_GUI_ENV` vừa in ra → chọn environment **LIV-163 local onboarding** → chạy riêng folder **Local onboarding flow** trong Collection Runner. Điểm dừng: **21 requests/29 assertions/0 failed**. Chạy **Route smoke** riêng khi cần kiểm 401. Environment chứa password và token runtime; giữ local/private, không export hoặc commit.

Sau Postman GUI, tạo **environment khác** cho Newman:

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs
LIV163_NEWMAN_ENV="$(./tests/postman/setup-liv163-pr4-env.sh | sed -n 's/^Private Postman environment: //p')"
test -r "$LIV163_NEWMAN_ENV"
printf 'Newman environment: %s\n' "$LIV163_NEWMAN_ENV"
npx --yes newman@6.2.3 run tests/postman/liv163-onboarding-admin.postman_collection.json \
  --folder 'Local onboarding flow' -e "$LIV163_NEWMAN_ENV" --reporters cli
~~~

**Điểm dừng:** Newman **21 requests/29 assertions/0 failed**. Collection dùng Register/Login/JWT thật qua Gateway; kiểm recipient list/accept/replay, wrong recipient, owner policy, Workspace idempotency, role replace/stale `If-Match`, API-038 trước/sau revoke. Không dùng lại environment đã tiêu thụ. Collection **không** chứng minh mọi negative/concurrency/RLS case; các case đó nằm ở Testcontainers. API-039 regression được chứng minh bằng S01 integration tests; collection này tập trung API-038. Phải gọi Gateway `127.0.0.1:8080`, không gọi thẳng S01 để kết luận Gateway PASS.

### Bước 4 — Static contract, Springdoc và Gateway inventory

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs
python3 -m venv /tmp/liv163-pr4-openapi
/tmp/liv163-pr4-openapi/bin/python -m pip install openapi-spec-validator==0.7.2 PyYAML==6.0.3
/tmp/liv163-pr4-openapi/bin/python -m openapi_spec_validator contracts/openapi/s01-identity.yaml
/tmp/liv163-pr4-openapi/bin/python scripts/validate_gateway_openapi.py
curl -fsS http://127.0.0.1:8081/v3/api-docs | jq '.paths | with_entries(select(.key | test("tenant-invitations|invitations|memberships|workspaces|/roles"))) | map_values(with_entries(select(.key == "get" or .key == "post" or .key == "put" or .key == "delete") | .value = {operationId: .value.operationId, responses: (.value.responses | keys)}))'
docker compose -f infrastructure/docker/swagger-ui.compose.yaml up -d swagger-ui
curl -fsS -o /dev/null -w 'Swagger UI %{http_code}\n' http://127.0.0.1:8090/
git diff --check
git status --short
~~~

**Điểm dừng:** OpenAPI schema validator PASS; Gateway validator hiện kỳ vọng **122 catalogued APIs / 99 exact routes / 23 route groups**, không public `/internal/**`. Springdoc runtime trả method/path/operation ID/status của API đã implement; [WorkspaceAdministrationIntegrationTest](../../../backend/identity-organization-service/src/test/java/com/livingdocs/identity/WorkspaceAdministrationIntegrationTest.java) kiểm response status PR3/PR4. Mở [Swagger UI static](http://localhost:8090/#/) chọn **S01 - Identity** để xem request/response examples. Trang 8090 đọc YAML static mounted read-only, **không** chứng minh HTTP runtime; đối chiếu với Springdoc 8081 và Newman. `data: null` của Invite/Cancel và DELETE 204 là đúng contract; response object/list phải có ví dụ nghiệp vụ cụ thể.

## Chạy lại V9 trên macOS

Không backup/bootstrap/migrate lại chỉ để rerun test; giữ nguyên Docker volume. Nếu source vừa đổi, build lại S01/Gateway. Nếu container đã dùng image mới, `up -d` không cần `--build`.

~~~bash
cd /Users/huutien/Documents/02_Projects/LivingDocs/infrastructure/docker
export S01_OPERATOR_DB_LOGIN="${S01_OPERATOR_DB_LOGIN:-config_only}"
export S01_OPERATOR_DB_PASSWORD="${S01_OPERATOR_DB_PASSWORD:-config_only}"
docker compose --profile platform up -d --wait postgres redis
docker compose --profile services --profile gateway up -d --build identity-organization-service api-gateway
docker compose --profile services --profile gateway ps
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history WHERE version IN ('\''8'\'', '\''9'\'') ORDER BY version"'
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT rolname, rolcanlogin, rolbypassrls FROM pg_roles WHERE rolname = '\''ld_s01_http_writer'\''"'
cd ../..
~~~

**Điểm dừng:** V8/V9 `success=t`, writer `rolcanlogin=f`/`rolbypassrls=f`, S01 và Gateway running. Sau đó chạy Bước 1, 3, 4; Bước 3 `Local onboarding flow` cần recipient mới qua setup script. Nếu chỉ mới sửa tài liệu, không suy Java/Newman đã được chạy lại.

# Windows (PowerShell 7)

Các lệnh dưới đây dành riêng cho PowerShell 7, Docker Desktop, JDK 21, Node/npm và Python 3 có `py` launcher. Mở PowerShell **bên trong checkout**; dòng `git rev-parse` đưa về repo root. Cần `.env`, JWT secrets và PR1–PR3 baseline như macOS. Dùng `mvnw.cmd`, `curl.exe` và file backup qua `docker compose cp`; không dùng Bash redirection `>` cho archive nhị phân trong PowerShell. **Chưa có evidence chạy PR4 trên Windows**; đây là đường kiểm thử tương ứng, không được tính PASS trước khi chạy thật.

## Bước 0 — Preflight và xác định Flyway version

~~~powershell
Set-Location (git rev-parse --show-toplevel)
pwsh --version
java -version
docker compose version
node --version
py -3 --version
git status --short
if (-not $env:S01_OPERATOR_DB_LOGIN) { $env:S01_OPERATOR_DB_LOGIN = 'config_only' }
if (-not $env:S01_OPERATOR_DB_PASSWORD) { $env:S01_OPERATOR_DB_PASSWORD = 'config_only' }
Set-Location infrastructure/docker
docker compose --profile services --profile gateway config --quiet
docker compose --profile platform up -d --wait postgres redis
docker compose ps
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history ORDER BY installed_rank"'
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc "SELECT rolname, rolcanlogin, rolbypassrls FROM pg_roles"' | Select-String 'ld_s01_http_writer'
Set-Location ../..
~~~

**Điểm dừng:** PostgreSQL/Redis healthy; Flyway history và writer role rõ ràng. V9 đã `success=t` thì dùng [Chạy lại V9 trên Windows](#chạy-lại-v9-trên-windows). Nếu chưa có PR1–PR3 schema/roles, theo runbook tương ứng trước. `config_only` không phải DB password.

## Bước 1 — Java/Testcontainers

~~~powershell
Set-Location (git rev-parse --show-toplevel)
Set-Location backend/identity-organization-service
.\mvnw.cmd -B -ntp -Dtest=AdminMigrationUpgradeTest,TenantInvitationIntegrationTest,WorkspaceAdministrationIntegrationTest,MixedOwnerMutationIntegrationTest,AuthorityWriterPrivilegeIntegrationTest,ProvisioningIntegrationTest test
.\mvnw.cmd -B -ntp verify
Set-Location ../../infrastructure/api-gateway
.\mvnw.cmd -B -ntp verify
Set-Location ../..
~~~

**Điểm dừng:** targeted 0 failure/error; full S01 58/58 và Gateway 30/30, 0 fail/error/skip **nếu source hiện tại và Windows runtime đều đạt**. Docker Desktop phải phục vụ Testcontainers. Không suy PASS từ kết quả macOS.

## Bước 2 — Backup và Flyway V8/V9, chỉ khi DB còn ở V7/V8

Backup vào Desktop của user Windows. Archive tạm trong container có tên ngẫu nhiên; `docker compose cp` giữ nguyên bytes trước khi Flyway chạy. Chỉ xóa đúng archive tạm đã tạo trong bước này, không đụng volume/database. Kiểm quyền đọc file backup vì nó chứa dữ liệu DB.

~~~powershell
Set-Location (git rev-parse --show-toplevel)
Set-Location infrastructure/docker
$Backup = Join-Path ([Environment]::GetFolderPath('Desktop')) ('livingdocs-before-v9-' + (Get-Date -Format yyyyMMdd-HHmmss) + '.dump')
$DbArchive = '/tmp/liv163-before-v9-' + [guid]::NewGuid().ToString('N') + '.dump'
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f "$1" && pg_restore --file=/dev/null "$1"' sh $DbArchive
if ($LASTEXITCODE -ne 0) { throw 'Backup archive verification failed; stop before Flyway' }
docker compose cp "postgres:$DbArchive" $Backup
if ($LASTEXITCODE -ne 0 -or (Get-Item $Backup).Length -eq 0) { throw 'Backup copy failed; stop before Flyway' }
docker compose exec -T postgres rm -- $DbArchive
Get-Content -Raw -Encoding UTF8 .\http-writer-role.sql | docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1'
if ($LASTEXITCODE -ne 0) { throw 'Writer role bootstrap failed; stop before Flyway' }
docker compose --profile services --profile gateway up -d --build identity-organization-service api-gateway
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history ORDER BY installed_rank"'
Set-Location ../..
~~~

**Điểm dừng:** backup host khác rỗng, archive đã được `pg_restore` đọc thử nhưng **chưa restore vào DB**; V8/V9 `success=t`. Nếu Flyway fail, kiểm S01 logs và quyền DB; không reset volume hay sửa checksum. Writer role bootstrap là script idempotent có sẵn.

## Bước 3 — Runtime, Newman và Postman GUI

~~~powershell
Set-Location (git rev-parse --show-toplevel)
(Invoke-RestMethod http://127.0.0.1:8081/actuator/health).status
(Invoke-RestMethod http://127.0.0.1:9091/actuator/health).status
curl.exe -fsS -o NUL -w 'JWKS %{http_code}\n' http://127.0.0.1:8081/.well-known/jwks.json
curl.exe -fsS -o NUL -w 'Springdoc %{http_code}\n' http://127.0.0.1:8081/v3/api-docs
curl.exe -sS -o NUL -w 'public actuator %{http_code}\n' http://127.0.0.1:8080/actuator/health
npx.cmd --yes newman@6.2.3 run tests/postman/liv163-onboarding-admin.postman_collection.json --folder 'Route smoke' --env-var gatewayUrl=http://127.0.0.1:8080 --reporters cli
~~~

**Điểm dừng:** hai health `UP`, JWKS/Springdoc 200, public actuator thiếu JWT 401; route smoke 13 requests/13 assertions/0 failed. Đây mới là Gateway auth smoke.

Windows không chạy setup Bash của macOS; hàm PowerShell sau tạo **cùng schema environment** trong user TEMP. Dùng Tenant Owner ACTIVE của **test Tenant riêng** đã bootstrap qua PR1; hàm này không tạo Tenant/Membership. Password được nhập kín và chỉ lưu trong private JSON, không in ra terminal. Giữ **cùng PowerShell session** cho hai khối lệnh dưới đây; mỗi lần gọi hàm tạo recipient và Workspace key mới.

~~~powershell
Set-Location (git rev-parse --show-toplevel)
function New-Liv163PostmanEnv {
  $OwnerEmail = Read-Host 'Active Tenant Owner email'
  $TenantId = Read-Host 'Tenant UUID'
  $OwnerSecret = Read-Host 'Tenant Owner password' -AsSecureString
  $OwnerPassword = [System.Net.NetworkCredential]::new('', $OwnerSecret).Password
  $Bytes = [byte[]]::new(24)
  [Security.Cryptography.RandomNumberGenerator]::Fill($Bytes)
  $RecipientPassword = [Convert]::ToHexString($Bytes).ToLowerInvariant()
  $RecipientEmail = 'liv163-' + [guid]::NewGuid().ToString('N') + '@example.test'
  $values = [ordered]@{
    gatewayUrl='http://127.0.0.1:8080'; tenantId=$TenantId
    ownerEmail=$OwnerEmail; ownerPassword=$OwnerPassword
    recipientEmail=$RecipientEmail; recipientPassword=$RecipientPassword
    workspaceKey=[guid]::NewGuid().ToString('D')
  }
  $PostmanEnv = Join-Path $env:TEMP ('liv163-pr4-' + [guid]::NewGuid().ToString('N') + '.postman_environment.json')
  $doc = @{ name='LIV-163 local onboarding'; _postman_variable_scope='environment'; values=@($values.Keys | ForEach-Object { @{key=$_;value=$values[$_];type='default';enabled=$true} }) }
  [IO.File]::WriteAllText($PostmanEnv, ($doc | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
  $OwnerPassword = $null
  $RecipientPassword = $null
  return $PostmanEnv
}
$PostmanGuiEnv = New-Liv163PostmanEnv
Write-Host "Postman GUI environment: $PostmanGuiEnv"
~~~

**Postman GUI:** import collection `tests/postman/liv163-onboarding-admin.postman_collection.json` và file `$PostmanGuiEnv` vừa in, chọn environment **LIV-163 local onboarding**, chạy folder **Local onboarding flow** trong Collection Runner. Điểm dừng: 21 requests/29 assertions/0 failed. Sau đó tạo **environment mới** cho Newman trong cùng PowerShell session:

~~~powershell
$PostmanEnv = New-Liv163PostmanEnv
Write-Host "Newman environment: $PostmanEnv"
npx.cmd --yes newman@6.2.3 run tests/postman/liv163-onboarding-admin.postman_collection.json --folder 'Local onboarding flow' -e $PostmanEnv --reporters cli
~~~

**Điểm dừng:** Newman 21 requests/29 assertions/0 failed. Không dùng lại recipient đã Register/Accept. Không export/commit environment chứa password và JWT; kiểm ACL file TEMP nếu giữ nó lâu hơn buổi test.

## Bước 4 — OpenAPI, Springdoc, Gateway inventory và Swagger 8090

~~~powershell
Set-Location (git rev-parse --show-toplevel)
$Venv = Join-Path $env:TEMP 'liv163-pr4-openapi'
py -3 -m venv $Venv
& "$Venv\Scripts\python.exe" -m pip install openapi-spec-validator==0.7.2 PyYAML==6.0.3
& "$Venv\Scripts\python.exe" -m openapi_spec_validator contracts/openapi/s01-identity.yaml
& "$Venv\Scripts\python.exe" scripts/validate_gateway_openapi.py
$api = Invoke-RestMethod http://127.0.0.1:8081/v3/api-docs
$api.paths.PSObject.Properties | Where-Object Name -Match 'tenant-invitations|invitations|memberships|workspaces|/roles' | ForEach-Object { $path=$_.Name; $_.Value.PSObject.Properties | Where-Object Name -In @('get','post','put','delete') | ForEach-Object { "$($_.Name.ToUpper()) $path $($_.Value.operationId)" } }
docker compose -f infrastructure/docker/swagger-ui.compose.yaml up -d swagger-ui
Start-Process http://localhost:8090/#/
git diff --check
git status --short
~~~

**Điểm dừng:** schema validator PASS; Gateway inventory 122 APIs/99 exact routes/23 groups và không public internal route; Springdoc liệt kê API thật. Swagger 8090 là YAML tĩnh có ví dụ minh họa, đối chiếu Springdoc 8081 và Newman để xác nhận runtime. Windows commands ở đây **NOT RUN** trong evidence hiện tại.

## Chạy lại V9 trên Windows

Không chạy lại backup, role bootstrap hay Flyway SQL chỉ để rerun. Giữ nguyên volume; build lại S01/Gateway nếu source đã đổi.

~~~powershell
Set-Location (git rev-parse --show-toplevel)
if (-not $env:S01_OPERATOR_DB_LOGIN) { $env:S01_OPERATOR_DB_LOGIN = 'config_only' }
if (-not $env:S01_OPERATOR_DB_PASSWORD) { $env:S01_OPERATOR_DB_PASSWORD = 'config_only' }
Set-Location infrastructure/docker
docker compose --profile platform up -d --wait postgres redis
docker compose --profile services --profile gateway up -d --build identity-organization-service api-gateway
docker compose --profile services --profile gateway ps
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT version, success FROM identity.flyway_schema_history ORDER BY installed_rank"'
docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc "SELECT rolname, rolcanlogin, rolbypassrls FROM pg_roles"' | Select-String 'ld_s01_http_writer'
Set-Location ../..
~~~

**Điểm dừng:** V8/V9 `success=t`, writer NOLOGIN/NOBYPASSRLS, containers running. Sau đó chạy Windows Bước 1, 3, 4. Tạo Postman environment mới cho mỗi lượt onboarding; không dùng lại recipient đã Accept.

## Khi lỗi, kiểm đúng lớp

| Triệu chứng | Kiểm tra / xử lý |
| --- | --- |
| `psql: role "postgres" does not exist` | Compose volume dùng `POSTGRES_USER` khác; dùng các lệnh `sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" ...'` ở trên. |
| Compose thiếu `S01_OPERATOR_DB_*` | Đặt `config_only` chỉ để parse khi operator profile tắt; không dùng nó để chạy provisioner. |
| V8/V9 migration fail | Xem `docker compose logs --tail=100 identity-organization-service`, kiểm role/privileges/Flyway history; giữ volume và sửa nguyên nhân. Không repair checksum hay reset data. |
| Gateway 8080 hoặc health 9091 không trả lời | Kiểm `docker compose --profile services --profile gateway ps` và Gateway logs. Port 9091 chỉ phục vụ management trên host loopback. |
| Route smoke PASS nhưng onboarding FAIL | Route smoke chỉ kiểm JWT guard; kiểm Tenant Owner fixture, email/password, V9, private environment và response của request thất bại. |
| Owner Invite 202 nhưng recipient không thấy lời mời | 202 cố ý không lộ account existence; kiểm recipient đã Register/ACTIVE và email normalize khớp. Không đọc Invitation trực tiếp bằng app login để bypass RLS. |
| Accept 403/409 | Kiểm recipient JWT/email binding; 409 có thể do Identity đã ACTIVE trong Tenant khác, response không lộ Tenant nào. |
| Workspace create replay 409 | Cùng `Idempotency-Key` nhưng body khác; dùng setup script mới cho lượt test mới. |
| Role PUT 412 | `If-Match` cũ; lấy ETag mới trước khi replace. |
| Swagger 8090 hiện placeholder hoặc sai status | Refresh YAML static và đối chiếu Springdoc 8081/HTTP thật. Chỉ sửa ví dụ minh họa nếu behavior runtime đã đúng. |

## Evidence local và exit gate

Các số dưới đây là **lượt kiểm trước**, không phải kết quả phát sinh từ việc cập nhật runbook. Maven Surefire XML hiện có trên working tree ghi S01 58 tests và Gateway 30 tests, 0 failures/errors/skips; Owner đã cung cấp kết quả Newman local onboarding. Sau mỗi lượt chạy mới, ghi PASS/FAIL/SKIP thực tế; không dùng bảng này thay báo cáo hiện thời.

| Gate | Trạng thái đã ghi nhận | Giới hạn / điều kiện chốt |
| --- | --- | --- |
| S01 full `./mvnw verify` | **PASS 58/58**, 0 fail/error/skip | PostgreSQL Testcontainers: V7→V8→V9, fresh V1→V9, RLS/writer/audit, Invite/Accept/concurrency, CLI/HTTP lock, API-038/039 và PR1–PR3 regression. |
| Gateway full `./mvnw verify` | **PASS 30/30**, 0 fail/error/skip | Bao gồm management health và public actuator deny; không thay real Gateway runtime test. |
| Local PostgreSQL volume / Flyway | **PASS** theo lượt kiểm 30/11 | V8 checksum giữ nguyên, V9 `success=t`; writer role và role-version trigger đã kiểm. Xác nhận lại trên volume đích trước merge. |
| OpenAPI schema, Gateway inventory | **PASS** 122 APIs / 99 exact routes / 23 groups | Static contract; không chứng minh HTTP business authorization. |
| Springdoc runtime | **PASS** theo integration test PR3/PR4 statuses | Runtime 8081 và static UI 8090 là hai nguồn khác nhau; kiểm lại sau build cuối. |
| Newman PR4 route smoke | **PASS 13 requests/13 assertions** | Chỉ fail-closed với thiếu/sai JWT. |
| Newman PR4 local onboarding | **PASS 21 requests/29 assertions/0 failed**, Owner cung cấp | JWT thật, Gateway/S01 local, PostgreSQL thật, test Tenant fixture; không phải S02/S04 E2E. |
| Windows PowerShell 7 (V9, Newman, Postman) | **NOT RUN** | Lệnh được đối chiếu với file/scripts hiện có nhưng chưa có lượt thực thi Windows; không suy PASS từ macOS. |
| Remote CI | **NOT RUN** tại thời điểm tài liệu này | Chỉ có kết quả khi branch/PR được chạy trên remote. |
| S01↔production S02 LIV-155 và Golden Flow 1 với S04 | **BLOCKED / NOT RUN** | Cần receiver/Connection thật của S02 và protected Document action/business guards của S04. Controlled receiver chỉ là S01 integration test. |

PR4 có thể chốt **S01 local P0** khi S01, Gateway, V9, contract, route và onboarding flow trên bản build cuối đều PASS. Điều đó không tự biến Golden Flow 1 thành REAL E2E PASS. Owner review và lệnh riêng mới cho phép stage/commit/push/PR; runbook này không cấp quyền Git hoặc Jira.
