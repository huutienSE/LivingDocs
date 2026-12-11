# LIV-187 PR-B — S01 Browser Session (API-002/003/004)

PR-B thêm refresh session bền vững cho S01. Login vẫn trả access JWT 15 phút; browser còn nhận `ld_refresh` HttpOnly và `ld_csrf` để refresh/logout qua Gateway. Token refresh rotate mỗi lần; replay thu hồi phiên. Logout chỉ chặn refresh, JWT cũ có thể dùng đến khi hết hạn. **FE đa tab/SPA integration là PR riêng; các lệnh dưới đây nghiệm thu backend/Gateway.**

## 1. Chuẩn bị máy và source

Cần [Git](https://git-scm.com/downloads/), [JDK 21](https://adoptium.net/temurin/releases/?version=21), [Docker Desktop](https://docs.docker.com/desktop/), [Python 3.12](https://www.python.org/downloads/) và [Node.js](https://nodejs.org/en/download) để chạy Newman. PostgreSQL/Redis do Compose quản lý; không cài DB trên host. Có thể dùng [DBeaver Community](https://dbeaver.io/download/) để xem DB.

**macOS zsh — máy mới, từ thư mục muốn chứa repository:**

```zsh
git --version; docker version; docker compose version; python3.12 --version; node --version
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
"$JAVA_HOME/bin/java" -version
git clone --branch develop https://github.com/huutienSE/LivingDocs.git
cd LivingDocs
git status --short
git pull --ff-only origin develop
```

**Windows PowerShell — máy mới, từ thư mục muốn chứa repository:**

```powershell
git --version; docker version; docker compose version; py -3.12 --version; node --version
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21' # sửa thành JDK 21 thực tế
& "$env:JAVA_HOME\bin\java.exe" -version
git clone --branch develop https://github.com/huutienSE/LivingDocs.git
Set-Location .\LivingDocs
git status --short
git pull --ff-only origin develop
```

Nếu đã clone, vào **root LivingDocs hiện có** thay cho `git clone`/`cd LivingDocs`, kiểm tra `git status --short`, rồi `git switch develop` và `git pull --ff-only origin develop` khi working tree sạch. Nếu review PR trước merge, dùng `git fetch origin` rồi `git switch feature/LIV-187-s01-session-lifecycle` (nếu branch đã tồn tại local) hoặc `git switch --track origin/feature/LIV-187-s01-session-lifecycle`. Không xóa/stash thay đổi của người khác. **Kỳ vọng:** Java 21, Docker Client + Server, Git status sạch. Mở Docker Desktop trước mọi lệnh Compose/Testcontainers.

## 2. Compose `.env`, keys và DB an toàn

Làm [F2A runbook](../flow2-phasea-infrastructure-readiness.md) trên máy mới để tạo đúng DB roles/volume/JWT key/pepper. Máy đã có dữ liệu: **giữ nguyên `infrastructure/docker/.env`, volume, passwords và secret directory**; không chép đè `.env.example`, không chạy lại bootstrap. PR-B không cần secret file mới. Trong `.env` của Compose, đối chiếu hai biến mới:

```text
S01_SESSION_ALLOWED_ORIGINS=http://localhost:3000,http://127.0.0.1:8080
S01_SESSION_COOKIE_SECURE=false
```

`false` chỉ dùng local HTTP. Production phải dùng HTTPS, `true`, và exact HTTPS origin. Không đưa secret hoặc `.env` vào Git. Các biến S01 DB/JWT/pepper cũ và `POSTGRES_DATA_VOLUME` phải giữ giá trị đang chạy; với máy Owner hiện tại volume là `livingdocs_postgres_data`.

**macOS zsh — từ root repository:**

```zsh
cd infrastructure/docker
export S01_OPERATOR_DB_LOGIN=config_only
export S01_OPERATOR_DB_PASSWORD=config_only
docker compose --profile services --profile gateway config --quiet
docker compose ps -a postgres redis identity-organization-service api-gateway
docker inspect livingdocs-postgres-1 --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}'
```

**Windows PowerShell — từ root repository:**

```powershell
Set-Location infrastructure/docker
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker compose --profile services --profile gateway config --quiet
docker compose ps -a postgres redis identity-organization-service api-gateway
docker inspect livingdocs-postgres-1 --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}'
```

Hai biến `config_only` chỉ giúp Compose parse profile `operator` đang tắt; không dùng chúng để khởi động `s01-provisioner`. Kỳ vọng mount đúng volume đã dùng. Nếu volume trống/sai, **dừng trước `up`**. Trước V11 trên DB local có dữ liệu, tạo backup bằng DBeaver: kết nối `127.0.0.1:5432`, database `livingdocs`, user hiện hữu của bạn; right-click DB → **Tools → Backup** (custom format, cần PostgreSQL client `pg_dump` trong DBeaver) và lưu ngoài Git. Xác minh file backup có dung lượng > 0. Không sửa SQL/migration thủ công.

Sau backup, chạy từ `infrastructure/docker` trên cả hai OS:

```text
docker compose up -d --wait postgres redis
docker compose --profile services --profile gateway up -d --build --no-deps identity-organization-service api-gateway
docker compose --profile services --profile gateway ps
```

Trong **macOS zsh**, copy từng dòng trên vào Terminal. Trong **Windows PowerShell**, copy từng dòng vào PowerShell. `--no-deps` chỉ rebuild S01/Gateway; không recreate PostgreSQL. S01 startup tự áp Flyway V11. Kỳ vọng S01/Gateway chạy và `/actuator/health` trả `UP`:

| macOS zsh | Windows PowerShell |
|---|---|
| `curl -fsS http://127.0.0.1:8081/actuator/health` | `(Invoke-RestMethod http://127.0.0.1:8081/actuator/health).status` |
| `curl -fsS http://127.0.0.1:9091/actuator/health` | `(Invoke-RestMethod http://127.0.0.1:9091/actuator/health).status` |

Trong DBeaver SQL Editor của DB `livingdocs`, chạy các câu **read-only** sau:

```sql
SELECT version, description, success FROM identity.flyway_schema_history
WHERE version IN ('10', '11') ORDER BY installed_rank;
SELECT tablename, rowsecurity FROM pg_tables
WHERE schemaname = 'identity' AND tablename IN ('refresh_sessions','refresh_token_history');
SELECT rolname, rolbypassrls, rolsuper FROM pg_roles WHERE rolname = 'ld_s01_app';
```

Kỳ vọng V10/V11 `success=true`, hai bảng `rowsecurity=true`, app role không `BYPASSRLS/SUPERUSER`. **Chạy lại:** không backup/restore/bootstrap lần nữa, chỉ kiểm Flyway history và health; V11 không được chạy lại. Nếu Flyway fail, giữ DB/volume nguyên trạng, đọc log `docker compose --profile services logs --tail=80 identity-organization-service` và xử lý nguyên nhân; không reset volume.

## 3. Test Java, contract và HTTP

Chạy khi Docker Desktop đã sẵn sàng. Targeted tests dùng PostgreSQL/Redis Testcontainers cô lập, không động vào DB local.

**macOS zsh — từ root repository:**

```zsh
cd backend/identity-organization-service
./mvnw -Dtest=SessionLifecycleIntegrationTest,LoginIntegrationTest,JwtIssuerTest test
./mvnw clean verify
cd ../../infrastructure/api-gateway
./mvnw -Dtest=GatewayRoutingIntegrationTest test
./mvnw clean verify
cd ../..
python3.12 -m venv "$HOME/.venvs/liv187-contract"
"$HOME/.venvs/liv187-contract/bin/python" -m pip install PyYAML==6.0.3
"$HOME/.venvs/liv187-contract/bin/python" scripts/validate_gateway_openapi.py
curl -fsS http://127.0.0.1:8081/v3/api-docs -o /tmp/liv187-s01-api-docs.json
python3.12 -m json.tool /tmp/liv187-s01-api-docs.json >/dev/null
```

**Windows PowerShell — từ root repository:**

```powershell
Set-Location backend/identity-organization-service
.\mvnw.cmd -Dtest=SessionLifecycleIntegrationTest,LoginIntegrationTest,JwtIssuerTest test
.\mvnw.cmd clean verify
Set-Location ..\..\infrastructure\api-gateway
.\mvnw.cmd -Dtest=GatewayRoutingIntegrationTest test
.\mvnw.cmd clean verify
Set-Location ..\..
py -3.12 -m venv "$env:USERPROFILE\.venvs\liv187-contract"
& "$env:USERPROFILE\.venvs\liv187-contract\Scripts\python.exe" -m pip install PyYAML==6.0.3
& "$env:USERPROFILE\.venvs\liv187-contract\Scripts\python.exe" scripts/validate_gateway_openapi.py
$apiDocs = Invoke-RestMethod http://127.0.0.1:8081/v3/api-docs
$apiDocs.paths.'/api/v1/auth/refresh'.post.operationId
$apiDocs.paths.'/api/v1/auth/logout'.post.operationId
```

Kỳ vọng Maven `BUILD SUCCESS`; validator `PASS`; runtime Springdoc có `api004_post`, `api003_post`, 200/204 và cookie/CSRF headers. Static YAML, Springdoc và real HTTP là ba gate khác nhau. Nếu Maven báo Java 26, chọn lại JDK 21 trước khi rerun.

**Postman GUI:** từ root chạy lệnh tương ứng để tạo private environment mới, import cả JSON collection và path environment vừa in ra; chọn đúng environment rồi **Run** theo thứ tự. Collection dùng Gateway thật, tạo Identity test mới, kiểm login/rotation/replay/logout và các lỗi Origin/CSRF. Không dùng lại environment cho Newman.

```zsh
# macOS zsh
python3.12 tests/postman/setup-liv187-session-env.py
```

```powershell
# Windows PowerShell
py -3.12 tests/postman/setup-liv187-session-env.py
```

**Newman:** tạo environment **mới** rồi chạy ngay từ root repository:

```zsh
# macOS zsh
ENV_PATH=$(python3.12 tests/postman/setup-liv187-session-env.py --ci)
npx --yes newman@6.2.3 run tests/postman/liv187-session-lifecycle.postman_collection.json --environment "$ENV_PATH" --reporters cli
```

```powershell
# Windows PowerShell
$envPath = py -3.12 tests/postman/setup-liv187-session-env.py --ci
npx --yes newman@6.2.3 run tests/postman/liv187-session-lifecycle.postman_collection.json --environment $envPath --reporters cli
```

Kỳ vọng mọi request/assertion PASS. `401` của replay, revoked session và `403` của Origin/CSRF là **expected negative cases**. Gateway có thể chặn Origin lạ ngay tại CORS trước khi S01 trả problem body; collection kiểm `403` ở boundary này. Collection không chứng minh browser multi-tab hoặc JWT bị thu hồi ngay.

## 4. FE contract và trạng thái chứng cứ

FE gọi cùng origin `/api`; access JWT giữ trong memory. Sau reload, đọc `ld_csrf` cookie và gửi header `X-CSRF-Token` khi POST refresh; browser tự gửi `ld_refresh` HttpOnly. FE cần single-flight và phối hợp nhiều tab để tránh refresh song song bị nhận là replay. Lỗi mạng tạm thời không tự logout. Logout gọi server, sau đó xóa memory; access JWT cũ vẫn có thể hiệu lực tối đa 15 phút. **Browser real flow/FE integration chưa thuộc PR-B.**

| Gate | Trạng thái khi viết tài liệu | Giới hạn |
|---|---|---|
| S01 V11 + PostgreSQL/Redis integration | PASS | Testcontainers; DB local cần Owner tự kiểm trước/sau migration |
| S01 full clean verify (JDK 21) | PASS | 74 tests, không fail/skip; PostgreSQL/Redis Testcontainers |
| Gateway full clean verify (JDK 21) | PASS | 35 tests; Gateway test dùng S01 stub, không thay HTTP integration thật |
| Static OpenAPI/Gateway validator | PASS | Không thay runtime Springdoc |
| Newman qua S01/Gateway HTTP thật | PASS | 14 requests, 19 assertions; project Docker/volume test cô lập đã dọn |
| Postman GUI và migration trên DB local Owner | NOT RUN | Chạy theo mục 2–3 trên volume đang dùng, sau backup |
| Remote CI, FE browser | NOT RUN | Chỉ ghi PASS sau khi chạy thực tế |

Không commit private Postman environment, DB backup, `.env`, JWT key hay cookie/token. Remote CI sẽ chạy collection với DB/credentials riêng; trước khi PR chạy xanh, trạng thái CI vẫn là `NOT RUN`.
