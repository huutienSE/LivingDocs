# Flow 2 Sprint 4 — hạ tầng local trong một Compose

`infrastructure/docker/compose.yaml` là nguồn cấu hình duy nhất. PostgreSQL
và Kafka hiện có được dùng lại; Ollama chạy khi bật profile `ai`. Phase A
chưa triển khai business API, C1–C5 hoặc REAL E2E.

## Diff và ranh giới an toàn

| Thành phần | Quyết định |
| --- | --- |
| PostgreSQL | Giữ một service `postgres` và volume Flow 1 `livingdocs_postgres_data`. `POSTGRES_IMAGE` mặc định `postgres:17`; **chưa đổi image của DB đang có**. |
| Kafka | Giữ broker KRaft và volume `livingdocs_kafka_data`; không tạo broker/topic nghiệp vụ thứ hai. |
| Ollama | Service profile `ai`, image digest cố định, dùng lại volume model `livingdocs_phasea_ollama`. |
| S05 | Địa chỉ Docker DNS `ollama:11434` và `postgres:5432`; hiện chỉ có health/metrics, chưa kết nối DB hoặc chạy RAG qua business API. |
| Kafka UI | Tùy chọn cho C1; chưa thêm vào Phase A. Nếu thêm sau, dùng cùng broker `kafka:19092` và host port riêng chỉ bind localhost. |

`.env.example` chỉ là mẫu cho DB mới. Máy Owner dùng
`POSTGRES_USER=livingdocs_admin` trong `.env`; giữ nguyên user/password với
volume hiện có. Không chép đè `.env` và không commit secrets. Các biến
`FLOW2_VECTOR_*` còn trong `.env` riêng của máy Owner thuộc container
pgvector thử trước đây; Compose mới không sử dụng chúng.

## macOS zsh

Từ root repository, mở Docker Desktop. Cho cài mới, tạo `.env` nếu chưa có
và điền `POSTGRES_USER`/`POSTGRES_PASSWORD` riêng trước khi chạy:

```zsh
cd infrastructure/docker
docker info >/dev/null && echo 'Docker ready'
test -f .env || cp .env.example .env
nano .env
export S01_OPERATOR_DB_LOGIN=config_only S01_OPERATOR_DB_PASSWORD=config_only
docker compose --profile platform --profile ai config --quiet
docker compose --profile platform --profile ai up -d --wait postgres kafka redis ai-service ollama
docker exec livingdocs-ollama-1 ollama pull bge-m3
docker exec livingdocs-ollama-1 ollama pull qwen2.5-coder:7b-instruct
unset S01_OPERATOR_DB_LOGIN S01_OPERATOR_DB_PASSWORD
```

Với **volume Flow 1 đã có**, chỉ kiểm tra Compose rồi dùng `docker start`
trên đúng container cũ; chưa chạy `up` để đổi image PostgreSQL:

```zsh
docker ps -a --filter name=livingdocs --format '{{.Names}} {{.Status}}'
docker start livingdocs-postgres-1 livingdocs-kafka-1 livingdocs-redis-1 livingdocs-ai-service-1 livingdocs-ollama-1
docker ps --filter name=livingdocs --format '{{.Names}} {{.Status}}'
```

Bỏ qua `docker start` với container đã chạy. Hai giá trị `config_only` chỉ
phục vụ Compose interpolation; không chạy profile `operator` với chúng.

## Windows PowerShell

Từ root repository, mở Docker Desktop; tạo `.env` riêng nếu chưa có rồi
chỉnh credentials thực. Các lệnh sau dành cho **cài mới**:

```powershell
Set-Location infrastructure/docker
docker info
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
notepad .env
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker compose --profile platform --profile ai config --quiet
docker compose --profile platform --profile ai up -d --wait postgres kafka redis ai-service ollama
docker exec livingdocs-ollama-1 ollama pull bge-m3
docker exec livingdocs-ollama-1 ollama pull qwen2.5-coder:7b-instruct
Remove-Item Env:S01_OPERATOR_DB_LOGIN
Remove-Item Env:S01_OPERATOR_DB_PASSWORD
```

Với volume hiện có trên Windows, kiểm tra container rồi dùng cùng lệnh
`docker start` ở phần macOS; không chạy lại bootstrap hay `down -v`.
PowerShell **NOT RUN** trong Phase A, cần kiểm chứng trên máy Windows thật.

## pgvector trong một PostgreSQL — chưa chuyển dữ liệu

DB Flow 1 hiện chạy PostgreSQL **17.11 Debian 13**. Container pgvector thử
trước đây chạy **17.12 Debian 12**; không lấy image Bookworm của nó thay trực
tiếp cho volume Flow 1. Kế hoạch trước khi đổi `POSTGRES_IMAGE`:

1. Chọn image pgvector PostgreSQL 17 **Trixie** và ghim digest, đối chiếu
   version/architecture với DB hiện tại.
2. Backup roles và DB Flow 1, restore thử trên bản sao cô lập; kiểm row counts,
   schema, Flyway history, RLS, quyền và collation. DBeaver có thể dùng để xem
   kết quả; không chèn dữ liệu giả để làm test xanh.
3. Chỉ sau khi bản sao PASS, đổi `POSTGRES_IMAGE` trong `.env` riêng và
   chuyển **cùng service `postgres`** với volume đã backup. Nếu lỗi, dừng
   và phục hồi theo backup; không reset volume.
4. Provision database/role riêng cho S05 **trong cùng PostgreSQL server**,
   bật extension `vector` trong database đó theo migration được duyệt.
   S05 chưa có schema RAG/indexing hoặc quyền DB đã chốt.

Container cũ `livingdocs-pgvector-1` và volume
`livingdocs_flow2_pgvector_data` là di sản Phase A; kiểm tra cho thấy DB đó
chỉ có extension `vector`, **0 bảng ứng dụng bền vững**, không có kết nối đang
mở và không service nào còn trỏ tới nó. Container này đã được **dừng**, volume
vẫn giữ nguyên. DBeaver ở port 55432 không kết nối được khi nó dừng; DB chung
ở port 5432 hiện chưa có extension `vector`.
Compose có thể báo container này là *orphan*; không dùng `--remove-orphans`
trước khi hoàn tất chuyển đổi.

## Kiểm chứng qua ứng dụng và lệnh tối thiểu

- **Docker Desktop:** xem health của `postgres`, `kafka`, `redis`,
  `ai-service`, `ollama`; xem volume cũ còn nguyên.
- **DBeaver:** Flow 1 kết nối `127.0.0.1:5432/livingdocs` bằng user local
  hiện có. Sau migration, S05 sẽ kết nối database riêng trên **cùng port
  5432**, không còn port 55432; hiện chưa tạo database đó.
- **Postman/FastAPI `/docs`:** kiểm `/health` của S05 và Ollama API riêng.
  `/health` không chứng minh RAG/LLM business flow.
- **Kafka UI:** chỉ thêm khi C1 được duyệt; quan sát topic/offset/consumer
  group của broker hiện có, nhưng message trên topic chưa chứng minh S03 job.

Smoke read-only dùng được trên macOS zsh và PowerShell:

```text
docker ps --filter name=livingdocs --format '{{.Names}} {{.Status}}'
docker exec livingdocs-kafka-1 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --list
docker exec livingdocs-redis-1 redis-cli ping
docker exec livingdocs-ollama-1 ollama list
```

### Model smoke và mức sử dụng tài nguyên — macOS zsh

Chạy khi Docker Desktop đã mở và năm container trên đã healthy. `python3`
chỉ đọc/phân tích HTTP response; các lệnh không ghi vào database. Mỗi dòng
`curl` phải kết thúc không lỗi; các `assert` sẽ dừng nếu kết quả sai.

```zsh
# BGE-M3: một embedding gồm 1024 số.
curl -fsS http://127.0.0.1:11434/api/embed -H 'Content-Type: application/json' -d '{"model":"bge-m3","input":"LivingDocs source change"}' | python3 -c 'import json,sys; v=json.load(sys.stdin)["embeddings"][0]; assert len(v)==1024 and all(isinstance(x,(int,float)) for x in v); print("embedding PASS; dimensions =",len(v))'

# Qwen: generation thật, không chỉ kiểm tra model đã tải.
curl -fsS http://127.0.0.1:11434/api/generate -H 'Content-Type: application/json' -d '{"model":"qwen2.5-coder:7b-instruct","prompt":"Reply with only OK.","stream":false,"options":{"num_predict":16}}' | python3 -c 'import json,sys; s=json.load(sys.stdin)["response"].strip(); assert s,"empty response"; print("generation PASS; response =",s)'

# JSON response phải parse được và có hai giá trị mong đợi.
curl -fsS http://127.0.0.1:11434/api/generate -H 'Content-Type: application/json' -d '{"model":"qwen2.5-coder:7b-instruct","prompt":"Return only a JSON object with status equal to ok and count equal to 1.","format":"json","stream":false,"options":{"num_predict":64}}' | python3 -c 'import json,sys; v=json.loads(json.load(sys.stdin)["response"]); assert v.get("status")=="ok" and v.get("count")==1,v; print("structured JSON PASS; value =",v)'

# S05 container gọi Ollama qua Docker DNS, không dùng localhost của container.
docker exec livingdocs-ai-service-1 python -c 'import urllib.request; r=urllib.request.urlopen("http://ollama:11434/api/tags",timeout=10); assert r.status==200; print("S05 to Ollama PASS; HTTP",r.status)'

# Quan sát RAM khi model đang nạp và dung lượng lưu trữ model.
docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}'
docker exec livingdocs-ollama-1 ollama ps
docker system df
```

### Model smoke — Windows PowerShell

Chạy trong PowerShell sau khi các container đã healthy. Các lệnh dùng đúng
endpoint và assertion như macOS; PowerShell **chưa được kiểm chứng trên máy
Windows thật**.

```powershell
$embed = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11434/api/embed' -ContentType 'application/json' -Body '{"model":"bge-m3","input":"LivingDocs source change"}'
if ($embed.embeddings[0].Count -ne 1024) { throw 'BGE-M3 embedding FAILED' }
"embedding PASS; dimensions = $($embed.embeddings[0].Count)"

$gen = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11434/api/generate' -ContentType 'application/json' -Body '{"model":"qwen2.5-coder:7b-instruct","prompt":"Reply with only OK.","stream":false,"options":{"num_predict":16}}'
if ([string]::IsNullOrWhiteSpace($gen.response)) { throw 'Qwen generation FAILED: empty response' }
"generation PASS; response = $($gen.response.Trim())"

$json = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11434/api/generate' -ContentType 'application/json' -Body '{"model":"qwen2.5-coder:7b-instruct","prompt":"Return only a JSON object with status equal to ok and count equal to 1.","format":"json","stream":false,"options":{"num_predict":64}}'
$value = $json.response | ConvertFrom-Json
if ($value.status -ne 'ok' -or $value.count -ne 1) { throw 'Structured JSON FAILED' }
"structured JSON PASS; status = $($value.status); count = $($value.count)"

docker exec livingdocs-ai-service-1 python -c 'import urllib.request; r=urllib.request.urlopen("http://ollama:11434/api/tags",timeout=10); assert r.status==200; print("S05 to Ollama PASS; HTTP",r.status)'
docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}'
docker exec livingdocs-ollama-1 ollama ps
docker system df
```

`ollama list` cho biết model đã nằm trong volume; `ollama ps` cho biết model
đang nạp vào RAM. Khi idle, RAM có thể giảm; không cần Ollama chiếm cố định
6–7 GB. Trên máy Owner, Docker VM báo **7,75 GiB** khả dụng; lúc Qwen đang
nạp, `docker stats` báo Ollama **4,80 GiB** và `ollama ps` báo Qwen **5,1 GB**.
Hai lượt tải 1,2 GB + 4,7 GB là kích thước model trên **disk**, không phải
RAM luôn sử dụng. Nếu generation báo OOM, kiểm tra RAM Docker Desktop và
`docker stats` trước khi chạy thêm model cùng lúc. Không dùng `prune` để xử lý.

Trên máy Owner: Compose gốc và profile `ai` config PASS; S05 đã được cập nhật
theo Compose mới, gọi Ollama HTTP 200 và kết nối TCP đến `postgres:5432` PASS.
Kafka và Redis smoke PASS. Qua S05 container đến Ollama sau khi hợp nhất
Compose: Qwen generation HTTP 200, trả `OK` trong 1,90 s; structured JSON
HTTP 200, parse được `{"status":"ok","count":1}` trong 7,73 s; BGE-M3
embedding HTTP 200, trả 1024 số trong 2,44 s. Đây là smoke, không phải
benchmark chất lượng RAG.
`postgres:17` Flow 1 vẫn healthy; extension `vector` chưa có trong image này.
**pgvector trên PostgreSQL chung: BLOCKED** tới khi backup/restore thử và
migration được duyệt.
Windows: **NOT RUN**. Không tuyên bố Flow 2 E2E PASS từ các smoke này.
