# F2A — Cài và kiểm tra hạ tầng Flow 2 trên máy local

Từ `develop` đến hạ tầng/model chạy thật bằng một Compose. Chạy từng bước;
gặp lỗi thì dừng. **Ollama chạy trong Docker**, không cần cài riêng trên host;
model được lưu trên volume để dùng lại.

| Thành phần | Địa chỉ mặc định / mục đích |
| --- | --- |
| PostgreSQL | `127.0.0.1:5432`; database `livingdocs`, schema S03 `intelligence` |
| S05 database | Cùng PostgreSQL; database `livingdocs_ai`, schema `ai`, extension `vector` |
| Kafka | Host `localhost:9092`; trong Docker `kafka:19092` |
| Redis / S05 | `127.0.0.1:6379` / `http://127.0.0.1:8000/health` |
| Ollama | Host `127.0.0.1:11434`; S05 dùng `http://ollama:11434` |
| Models | `bge-m3` (embedding 1024 chiều), `qwen2.5-coder:7b-instruct` (generation) |

## 1. Chuẩn bị

Cài [Git](https://git-scm.com/downloads/), [Python 3.12](https://www.python.org/downloads/)
và Docker Desktop theo đúng OS: [macOS](https://docs.docker.com/desktop/setup/install/mac-install/)
hoặc [Windows/WSL2, Linux containers](https://docs.docker.com/desktop/setup/install/windows-install/).
Mở Docker Desktop, chờ Engine running. Cấp ít nhất **8 GB RAM** cho Docker/WSL2;
chừa khoảng **15 GB disk trống trong Docker VM** cho lần cài mới, gồm hai model khoảng 6 GB.

**macOS — Terminal zsh:**

```zsh
git --version
python3 --version
docker version
docker compose version
docker system df
```

**Windows — PowerShell:**

```powershell
git --version
py -3.12 --version
docker version
docker compose version
docker system df
```

Đạt: Docker có **Client và Server**, Compose/Python hoạt động. Script F2A không cần `pip install`.

## 2. Lấy source

**Chưa có repository:** mở terminal tại thư mục muốn chứa dự án.

macOS:

```zsh
git clone --branch develop https://github.com/huutienSE/LivingDocs.git
cd LivingDocs/infrastructure/docker
```

Windows PowerShell:

```powershell
git clone --branch develop https://github.com/huutienSE/LivingDocs.git
Set-Location LivingDocs/infrastructure/docker
```

**Đã có repository:** mở tại root `LivingDocs`, chạy `git status --short` trước.
Nếu có thay đổi local, dừng để bảo toàn chúng; chỉ chạy tiếp khi working tree sạch.

macOS:

```zsh
git switch develop
git pull --ff-only origin develop
cd infrastructure/docker
```

Windows PowerShell:

```powershell
git switch develop
git pull --ff-only origin develop
Set-Location infrastructure/docker
```

**Sau khối đúng trường hợp/OS, terminal phải ở `LivingDocs/infrastructure/docker`.
Giữ thư mục này cho toàn bộ lệnh còn lại.**

## 3. Cấu hình `.env` riêng

Đây là `.env` của **Docker Compose**. Máy mới tạo từ example; máy đã chạy giữ
nguyên `.env`, image, volume và credentials gốc, không dán đè example.

macOS:

```zsh
test -f .env || cp .env.example .env
chmod 600 .env
nano .env
```

Windows PowerShell:

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
notepad .env
```

Lưu và đóng editor. **Cài mới:** giữ image pgvector đã pin và
`POSTGRES_DATA_VOLUME=livingdocs_postgres_data`; tự đặt **5 mật khẩu, mỗi mật khẩu ít nhất 16 ký tự**:

| Biến trong `.env` | Giá trị cần điền |
| --- | --- |
| `POSTGRES_USER` | Giữ `postgres` cho máy mới; máy cũ giữ user gốc |
| `POSTGRES_PASSWORD` | Mật khẩu admin tự chọn, thay `CHANGE_ME_POSTGRES_PASSWORD` |
| `FLOW2_S03_DB_PASSWORD` / `FLOW2_S03_FLYWAY_PASSWORD` | Mật khẩu `ld_s03_app` / `ld_s03_migrator` |
| `FLOW2_S05_APP_PASSWORD` / `FLOW2_S05_MIGRATOR_PASSWORD` | Mật khẩu `ld_s05_app` / `ld_s05_migrator` |
| `FLOW2_S05_DB_NAME` / `FLOW2_S05_DB_USER` | Giữ `livingdocs_ai` / `ld_s05_app` |

Mật khẩu dùng chữ, số, `_`, `-`; không để trống/`...`, lưu riêng và **không commit `.env`**.
Role đã tồn tại phải dùng mật khẩu gốc: sửa `.env` không rotate DB password.
S01/S02/S04 chưa cần cấu hình thêm để chạy hạ tầng F2A.

Mỗi terminal mới: nạp hai biến dưới để parse profile operator đang tắt.
Không chạy `s01-provisioner` bằng `config_only`.

macOS:

```zsh
export S01_OPERATOR_DB_LOGIN=config_only
export S01_OPERATOR_DB_PASSWORD=config_only
docker compose --profile platform --profile ai config --quiet
```

Windows PowerShell:

```powershell
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker compose --profile platform --profile ai config --quiet
```

Đạt: `config --quiet` không lỗi. Không in config đầy đủ vì chứa mật khẩu.

## 4. Khởi tạo DB — chỉ chạy lần đầu trên máy mới

Máy đã hoàn tất F2A **sang mục 5**. DB cũ chưa có pgvector cần backup/restore
riêng; không đổi image trên volume cũ. Khối dưới từ chối volume đã tồn tại;
nếu setup bị ngắt, giữ volume/credentials và xử lý đúng lỗi, không reset.

macOS:

```zsh
(
  set -e
  if docker volume inspect livingdocs_postgres_data >/dev/null 2>&1; then
    echo 'DỪNG: volume đã tồn tại. Không chạy lại đường cài mới.' >&2
    exit 1
  fi
  docker volume create livingdocs_postgres_data
  docker compose up -d --wait postgres
  f2a_admin="$(docker compose exec -T postgres printenv POSTGRES_USER)"
  python3 flow2-db-provision.py --admin-user "$f2a_admin" --env-file .env --apply
  python3 flow2-db-provision.py --admin-user "$f2a_admin" --env-file .env --apply
)
```

Windows PowerShell:

```powershell
& {
  docker volume inspect livingdocs_postgres_data *> $null
  if ($LASTEXITCODE -eq 0) { throw 'DỪNG: volume đã tồn tại. Không chạy lại đường cài mới.' }
  docker volume create livingdocs_postgres_data
  if ($LASTEXITCODE -ne 0) { throw 'Không tạo được volume.' }
  docker compose up -d --wait postgres
  if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL chưa healthy.' }
  $f2aAdmin = (docker compose exec -T postgres printenv POSTGRES_USER).Trim()
  py -3.12 flow2-db-provision.py --admin-user $f2aAdmin --env-file .env --apply
  if ($LASTEXITCODE -ne 0) { throw 'Provisioning lỗi; giữ volume và xem lỗi trước khi tiếp tục.' }
  py -3.12 flow2-db-provision.py --admin-user $f2aAdmin --env-file .env --apply
  if ($LASTEXITCODE -ne 0) { throw 'Kiểm tra rerun provisioning lỗi.' }
}
```

Đạt: PostgreSQL healthy; cả hai lần báo `Flow 2 database foundation applied; existing credentials unchanged`.
Helper tạo foundation S03/S05, không tạo business tables hoặc chạy migrations LIV-127.

## 5. Khởi động hạ tầng và tải model

Máy mới sau mục 4, hoặc **mỗi lần mở lại dự án**: mở Docker Desktop,
vào `infrastructure/docker`, nạp hai biến mục 3 rồi chạy khối đúng OS.

macOS:

```zsh
docker compose --profile platform --profile ai up -d --build --wait postgres kafka redis ai-service ollama
docker compose --profile platform --profile ai ps
docker compose --profile ai exec -T ollama ollama pull bge-m3
docker compose --profile ai exec -T ollama ollama pull qwen2.5-coder:7b-instruct
docker compose --profile ai exec -T ollama ollama list
```

Windows PowerShell:

```powershell
docker compose --profile platform --profile ai up -d --build --wait postgres kafka redis ai-service ollama
docker compose --profile platform --profile ai ps
docker compose --profile ai exec -T ollama ollama pull bge-m3
docker compose --profile ai exec -T ollama ollama pull qwen2.5-coder:7b-instruct
docker compose --profile ai exec -T ollama ollama list
```

Đạt: **5 service healthy**, pull báo `success`, list có đủ hai model.
Lần sau chỉ cần hai dòng đầu nếu model đã có. `up` lấy image thiếu và build S05;
mở Docker Desktop đơn thuần chưa đủ khởi động stack.

## 6. Kiểm tra F2A thật

### 6.1. PostgreSQL/pgvector, Kafka, Redis và S05

Chạy trên Compose local hiện có, **không tạo container test khác**. `--mode ci`
bỏ qua model và Flow 1 nên dùng được cho DB mới; kiểm model tại mục 6.2.

macOS:

```zsh
python3 ../../tests/infrastructure/test_flow2_infrastructure.py --mode ci --evidence-out /tmp/livingdocs-f2a-platform.json
```

Windows PowerShell:

```powershell
py -3.12 ../../tests/infrastructure/test_flow2_infrastructure.py --mode ci --evidence-out "$env:TEMP\livingdocs-f2a-platform.json"
```

Đạt: **8 PASS, 3 NOT RUN, overall=PASS** — gồm DB/vector/isolation, Kafka round-trip
(topic tạm tự cleanup), Redis, S05 HTTP. INF-06/07/11 được bỏ qua trong chế độ này.

### 6.2. Embedding, generation và JSON qua S05 → Ollama

HTTP thật từ S05 tới `OLLAMA_BASE_URL`; kiểm vector, generation và JSON.
Mỗi request tối đa 180 giây và giải phóng model sau khi xong (`keep_alive: 0`).

macOS:

```zsh
docker compose --profile platform exec -T ai-service python - <<'PY'
import json, math, os, time, urllib.request
base = os.environ['OLLAMA_BASE_URL'].rstrip('/')
def call(path, body):
    start = time.perf_counter()
    req = urllib.request.Request(base + path, data=json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=180) as response:
        result = json.load(response)
    print(path, round(time.perf_counter() - start, 2), 'giay')
    return result
v = call('/api/embed', {'model': 'bge-m3', 'input': 'LivingDocs source documentation', 'keep_alive': 0})['embeddings'][0]
assert len(v) == 1024 and all(math.isfinite(x) for x in v)
print('PASS embedding: 1024 chieu')
body = {'model': 'qwen2.5-coder:7b-instruct', 'prompt': 'Reply with one short sentence about Java.', 'stream': False, 'keep_alive': 0, 'options': {'num_ctx': 2048, 'num_predict': 64, 'temperature': 0}}
assert call('/api/generate', body)['response'].strip()
print('PASS generation')
body.update(prompt='Return only JSON with status "ok" and count 1.', format='json')
result = json.loads(call('/api/generate', body)['response'])
assert result == {'status': 'ok', 'count': 1} and type(result['count']) is int
print('PASS structured JSON; PASS S05 -> Ollama')
PY
```

Windows PowerShell:

```powershell
@'
import json, math, os, time, urllib.request
base = os.environ['OLLAMA_BASE_URL'].rstrip('/')
def call(path, body):
    start = time.perf_counter()
    req = urllib.request.Request(base + path, data=json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=180) as response:
        result = json.load(response)
    print(path, round(time.perf_counter() - start, 2), 'giay')
    return result
v = call('/api/embed', {'model': 'bge-m3', 'input': 'LivingDocs source documentation', 'keep_alive': 0})['embeddings'][0]
assert len(v) == 1024 and all(math.isfinite(x) for x in v)
print('PASS embedding: 1024 chieu')
body = {'model': 'qwen2.5-coder:7b-instruct', 'prompt': 'Reply with one short sentence about Java.', 'stream': False, 'keep_alive': 0, 'options': {'num_ctx': 2048, 'num_predict': 64, 'temperature': 0}}
assert call('/api/generate', body)['response'].strip()
print('PASS generation')
body.update(prompt='Return only JSON with status "ok" and count 1.', format='json')
result = json.loads(call('/api/generate', body)['response'])
assert result == {'status': 'ok', 'count': 1} and type(result['count']) is int
print('PASS structured JSON; PASS S05 -> Ollama')
'@ | docker compose --profile platform exec -T ai-service python -
```

Đạt: đủ bốn dòng PASS. Script in thời gian; đây chưa phải benchmark chất lượng RAG.

### 6.3. Máy đã hoàn tất cấu hình Flow 1: chạy đủ runner local

Cần S01/S02/S04 đã có schema/migrations và credentials đúng, theo
[runbook Flow 1/S01](authorization/LIV-138-s01-authority-and-testing.md) và task tương ứng.
**DB mới chưa có Flow 1 bỏ qua mục này**, dùng 6.1 + 6.2. F2A không tự apply business migrations.

macOS:

```zsh
python3 ../../tests/infrastructure/test_flow2_infrastructure.py --mode local --evidence-out /tmp/livingdocs-f2a-local.json
```

Windows PowerShell:

```powershell
py -3.12 ../../tests/infrastructure/test_flow2_infrastructure.py --mode local --evidence-out "$env:TEMP\livingdocs-f2a-local.json"
```

Đạt: INF-01–10 PASS; INF-11 PASS/PARTIAL theo thực tế (`overall=PASS` vẫn cho phép PARTIAL).
Runner dùng SQL assertions [DB](../../tests/infrastructure/verify-flow2-db.sql)/[vector](../../tests/infrastructure/verify-flow2-vector.sql)
và kết nối authenticated, không cần seed thủ công. Chỉ thêm `--include-kafka-restart` khi chủ động thử broker restart.

## 7. Xem DB và xử lý lỗi

DBeaver → New Connection → PostgreSQL: Host `127.0.0.1`, Port theo
`POSTGRES_HOST_PORT`, Database `livingdocs_ai`, User `ld_s05_app`, Password chính
là `FLOW2_S05_APP_PASSWORD` bạn đã lưu trong `.env` → Test Connection.
Schema `ai` chưa có business tables là đúng F2A; app role không được CREATE.

**macOS — kiểm tra nhanh:**

```zsh
docker compose --profile platform --profile ai ps
docker compose --profile platform --profile ai logs --tail=80 postgres kafka ai-service ollama
docker stats --no-stream
docker compose --profile ai exec -T ollama ollama ps
```

**Windows PowerShell — kiểm tra nhanh:**

```powershell
docker compose --profile platform --profile ai ps
docker compose --profile platform --profile ai logs --tail=80 postgres kafka ai-service ollama
docker stats --no-stream
docker compose --profile ai exec -T ollama ollama ps
```

| Lỗi | Cách xử lý |
| --- | --- |
| Docker Server chưa có / socket lỗi | Mở Docker Desktop, chờ Engine running rồi chạy lại mục 1 |
| Thiếu biến operator | Nạp hai biến shell mục 3, không sửa credentials DB |
| External volume không tồn tại | Máy mới dùng mục 4; máy cũ kiểm đúng `POSTGRES_DATA_VOLUME`, không tạo volume rỗng để chữa |
| Provision báo thiếu vector/sai owner/role | Dừng; kiểm image/volume và báo người phụ trách, không reset DB |
| DB authentication failed | `.env` phải dùng mật khẩu role hiện có; helper không rotate password |
| Qwen HTTP 500/OOM | Kiểm RAM Docker/WSL2 và log Ollama; không chạy song song hai model hoặc tải thêm model để chữa |
| Port đã dùng | Xem Ports trong Docker Desktop; dừng ứng dụng trùng cổng hoặc chỉnh biến port rồi kiểm lại |

Không chạy `down -v`, prune, xóa volumes, `--remove-orphans` hoặc bootstrap lại
Flow 1 để chữa lỗi. Giữ original PostgreSQL volume và backup F2A; sau khi có
business writes trên volume mới, không tự rollback về volume cũ.

**Bằng chứng:** F2A merge qua PR #55; Owner chấp nhận INF-01–10 PASS, INF-11 PARTIAL.
Chạy lại để lấy kết quả của máy mình. Windows runtime chưa xác minh; health/model
smoke không chứng minh GitHub → AnalysisJob → AI → Publish E2E.
