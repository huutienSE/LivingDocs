# LIV-185 — Kafka UI, lab thực hành và C1 v1

Tài liệu này giúp thành viên mới **khởi động đúng broker Kafka hiện có**, quan sát message/offset/lag bằng Kafbat UI và chạy lab có kiểm chứng. Lab dùng dữ liệu giả trên topic riêng; **không** tạo AnalysisJob, outbox/inbox hoặc event nghiệp vụ. C1 v1 đã được Owner chốt; contract và các phụ thuộc C2 nằm tại [contracts/events/README.md](../../contracts/events/README.md).

| Thành phần | Chạy ở đâu | Cần cài trên máy? |
| --- | --- | --- |
| Docker Desktop + Compose | Host | Có |
| Python 3.12, Git | Host | Có |
| Kafka 4.1.2, Kafbat UI v1.5.1 | Container cùng Compose | Không cài Kafka/Java trên host |
| PostgreSQL, S01–S05, Ollama | Không dùng trong lab | Không cần khởi động |

## 1. Cài công cụ và lấy source

Cài từ nguồn chính thức: [Git](https://git-scm.com/downloads/), [Python 3.12](https://www.python.org/downloads/), [Docker Desktop macOS](https://docs.docker.com/desktop/setup/install/mac-install/) hoặc [Docker Desktop Windows/WSL2](https://docs.docker.com/desktop/setup/install/windows-install/). Mở Docker Desktop và chờ Engine running. Trước khi pull UI, kiểm tra Docker VM còn khoảng **1 GB disk trống** và **ít nhất 768 MiB RAM headroom**; UI cấu hình tối đa 768 MiB, JVM heap 384 MiB. Nếu không đủ, dừng và tăng tài nguyên Docker Desktop; không prune volume.

**macOS zsh** (mở Terminal tại thư mục muốn chứa dự án; nếu đã ở trong repo, khối này sẽ dùng checkout hiện có và không clone lồng):

```zsh
git --version
python3.12 --version
docker version
docker compose version
docker info --format '{{.MemTotal}}'
docker system df
lsof -nP -iTCP:9092 -iTCP:8091 -sTCP:LISTEN
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  cd "$(git rev-parse --show-toplevel)"
  print 'Đang dùng checkout hiện có; không clone thêm.'
else
  git clone --branch develop https://github.com/huutienSE/LivingDocs.git
  cd LivingDocs
fi
git status --short
```

**Windows PowerShell** (mở tại thư mục muốn chứa dự án; nếu đã ở trong repo, không clone lồng):

```powershell
git --version
py -3.12 --version
docker version
docker compose version
docker info --format '{{.MemTotal}}'
docker system df
Get-NetTCPConnection -LocalPort 9092,8091 -State Listen -ErrorAction SilentlyContinue
if (git rev-parse --is-inside-work-tree 2>$null) {
  Set-Location (git rev-parse --show-toplevel)
  Write-Host 'Đang dùng checkout hiện có; không clone thêm.'
} else {
  git clone --branch develop https://github.com/huutienSE/LivingDocs.git
  Set-Location LivingDocs
}
git status --short
```

Nếu đang ở feature branch có thay đổi, **giữ nguyên branch và bỏ qua clone/pull**. Muốn lấy `develop` mới chỉ khi working tree sạch: `git switch develop` rồi `git pull --ff-only origin develop`. Tất cả khối lệnh tiếp theo tự chuyển về `LivingDocs/infrastructure/docker`, nên có thể bắt đầu từ bất cứ thư mục nào **bên trong checkout**. Docker phải có Client **và Server**; Python đúng 3.12. Cổng 9092 có thể đang do Kafka Compose hiện hữu giữ; cổng 8091 phải trống trước khi bật UI. Swagger dùng 8090, không xung đột.

## 2. `.env` riêng và Python venv

Lab không cần mật khẩu database thật nhưng Compose vẫn parse biến của inactive operator profile. Hai giá trị `config_only` dưới đây chỉ để **parse Compose**, không chạy `s01-provisioner`. Máy đã có `.env` phải giữ nguyên image, volume và secret; không ghi đè. Máy mới chỉ tạo từ example, **không chạy PostgreSQL** trong lab.

**macOS zsh:**

```zsh
cd "$(git rev-parse --show-toplevel)/infrastructure/docker"
test -f .env || cp .env.example .env
chmod 600 .env
export S01_OPERATOR_DB_LOGIN=config_only
export S01_OPERATOR_DB_PASSWORD=config_only
docker compose --profile platform --profile observability config --quiet
mkdir -p "$HOME/.venvs"
python3.12 -m venv "$HOME/.venvs/livingdocs-flow2-py312"
PY="$HOME/.venvs/livingdocs-flow2-py312/bin/python"
"$PY" --version
"$PY" -m pip install -r ../../tests/requirements-flow2.txt
"$PY" -m pip check
"$PY" -m pip show kafka-python jsonschema
```

**Windows PowerShell:**

```powershell
Set-Location (Join-Path (git rev-parse --show-toplevel) 'infrastructure/docker')
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker compose --profile platform --profile observability config --quiet
$venv = Join-Path $env:LOCALAPPDATA 'LivingDocs\flow2-py312-venv'
py -3.12 -m venv $venv
& "$venv\Scripts\python.exe" --version
& "$venv\Scripts\python.exe" -m pip install -r ../../tests/requirements-flow2.txt
& "$venv\Scripts\python.exe" -m pip check
& "$venv\Scripts\python.exe" -m pip show kafka-python jsonschema
```

Đạt: Compose không báo lỗi, venv in **Python 3.12.x**, `pip check` in `No broken requirements found` và `pip show kafka-python jsonschema` tìm thấy hai package. **Không tạo venv 3.12 đè lên venv 3.14 có sẵn**: lệnh `venv` không đổi interpreter của venv cũ. Nếu đường dẫn `*-py312` cũng đã tồn tại và in sai version, chọn một tên venv mới; không xóa dữ liệu cũ. `.env` là file riêng bị Git ignore; không gửi/commit nội dung. Python dùng venv **trên host**; Kafka/UI là container. Khi mở terminal mới, đặt lại hai biến operator parse và đường dẫn `$venv` Windows.

## 3. Chạy broker trước, UI sau

Từ bất cứ thư mục nào trong checkout, chuyển vào Compose trước: macOS `cd "$(git rev-parse --show-toplevel)/infrastructure/docker"`; Windows `Set-Location (Join-Path (git rev-parse --show-toplevel) 'infrastructure/docker')`. Đặt lại hai biến `S01_OPERATOR_*` như §2 nếu mở terminal mới. Xem `docker compose --profile platform ps kafka` trước. Nếu Kafka hiện hữu healthy, **không khởi động lại**. Nếu đang stop, chỉ chạy đúng broker này:

```text
docker compose --profile platform up -d --no-deps --wait kafka
docker compose --profile platform ps kafka
```

Lệnh giống nhau ở macOS/Windows. Đạt: `kafka` healthy, host `127.0.0.1:9092`, internal `kafka:19092`. Chỉ sau đó:

```text
docker compose --profile observability up -d --no-deps kafka-ui
docker compose --profile observability ps kafka-ui
```

Mở **http://127.0.0.1:8091**. UI chỉ bind localhost, cluster `livingdocs-local`, cấu hình read-only và dynamic config tắt. Lần đầu pull image cần mạng và disk. `ps` chỉ chứng minh container đang chạy; kiểm HTTP và JVM bằng lệnh sau.

**macOS zsh** (đang ở `infrastructure/docker`):

```zsh
curl -fsS http://127.0.0.1:8091/api/clusters/livingdocs-local/topics > /dev/null && print 'PASS UI -> Kafka'
ui_id=$(docker compose --profile observability ps -q kafka-ui)
docker inspect --format '{{.HostConfig.Memory}}' "$ui_id"
docker compose --profile observability logs kafka-ui | grep 'Picked up JAVA_TOOL_OPTIONS'
```

**Windows PowerShell** (đang ở `infrastructure/docker`):

```powershell
$uiResponse = Invoke-WebRequest http://127.0.0.1:8091/api/clusters/livingdocs-local/topics -ErrorAction Stop
if ($uiResponse.StatusCode -ne 200) { throw 'Kafka UI chưa kết nối broker' }
Write-Host 'PASS UI -> Kafka'
$uiId = docker compose --profile observability ps -q kafka-ui
docker inspect --format '{{.HostConfig.Memory}}' $uiId
docker compose --profile observability logs kafka-ui | Select-String 'Picked up JAVA_TOOL_OPTIONS'
```

Đạt: HTTP 200, memory limit khoảng **768 MiB** (thường là `805306368` bytes), log cho thấy JVM nhận `-Xms64m -Xmx384m`. Trong UI, chọn cluster/topic/group và kiểm thao tác tạo/sửa/xóa bị vô hiệu hóa bởi read-only mode; quan sát bằng UI, **không thử mutation trên business topic**. UI không có quyền web user riêng; đừng mở port ra mạng công cộng. Read-only UI không thay thế ACL/TLS của broker production.

## 4. Lab từng bước: producer, consumer, lag, recovery

Mỗi lệnh dùng **cùng một terminal** và state mặc định trong thư mục tạm OS. `setup` từ chối ghi đè lab run đang hoạt động. Topic được tạo ngẫu nhiên `livingdocs.lab.<runId>`, group `<topic>.consumer`; script kiểm cluster ID trước mutation, chỉ nhận Kafka localhost. Không chạy lab trên broker khác hoặc business topics.

**macOS zsh:** đặt shortcut rồi chạy từng dòng, dừng để quan sát UI sau mỗi bước.

```zsh
cd "$(git rev-parse --show-toplevel)/infrastructure/docker"
PY="$HOME/.venvs/livingdocs-flow2-py312/bin/python"
"$PY" --version
lab=("$PY" ../../tests/infrastructure/kafka_observability_lab.py)
"${lab[@]}" setup
"${lab[@]}" produce
"${lab[@]}" status
"${lab[@]}" consume
"${lab[@]}" status
"${lab[@]}" offline
"${lab[@]}" recover
"${lab[@]}" status
"${lab[@]}" replay
"${lab[@]}" cleanup
```

**Windows PowerShell:**

```powershell
Set-Location (Join-Path (git rev-parse --show-toplevel) 'infrastructure/docker')
$lab = Join-Path $env:LOCALAPPDATA 'LivingDocs\flow2-py312-venv\Scripts\python.exe'
$script = '../../tests/infrastructure/kafka_observability_lab.py'
& $lab $script setup
& $lab $script produce
& $lab $script status
& $lab $script consume
& $lab $script status
& $lab $script offline
& $lab $script recover
& $lab $script status
& $lab $script replay
& $lab $script cleanup
```

| Sau bước | Kết quả mong đợi trên terminal / Kafbat UI |
| --- | --- |
| `setup` | In runId/topic/group, committed offset 0. Trong UI: **Topics → livingdocs.lab.<runId>** và **Consumers → group**. |
| `produce` | ACK 3 records; **Topics → Messages**: key `lab:<runId>`, JSON eventId/correlationId/sourceSha, partition, timestamp, offsets. Kafka append log còn records sau consume. |
| `status` | Lag = 3 vì group đã có committed offset 0. Group chưa từng commit offset sẽ không cho lag đáng tin cậy; script đã chủ động commit 0 ở setup. |
| `consume` rồi `status` | Assert exact payload/key/offset; commit contiguous processed prefix; lag = 0. Đây là transport commit, không phải AnalysisJob hoàn thành. |
| `offline` | Consumer đang đóng; produce thêm 2, lag = 2. Không dừng Kafka hoặc service khác. |
| `recover` rồi `status` | Cùng group tiếp từ committed offset, nhận đúng 2 records; lag = 0. |
| `replay` | Group riêng `.replay.1` đọc lại cả 5 records, giữ eventId cũ; không reset business group. |
| `cleanup` | Chỉ xóa topic và group của run ID trong state; không đụng volume, business topic/offset. |

Có thể đổi số partition **chỉ lúc setup** bằng `--partitions 2` (1–8). Chạy `status` để xem trạng thái bất kỳ lúc nào. Nếu đóng terminal, mở lại và đặt biến như trên; state vẫn ở thư mục tạm. Script không tự xóa topic trong interactive mode. Để chạy nhanh toàn bộ + cleanup kể cả khi assertion fail: macOS `"${lab[@]}" verify`, Windows `& $lab $script verify`. Nếu cleanup báo `RESIDUAL`, giữ topic/run ID để kiểm tra và chạy lại `cleanup`; không dùng `docker compose down -v`, prune hay reset offset business.

## 5. Kiểm C1 và dùng hằng ngày

**macOS zsh:**

```zsh
cd "$(git rev-parse --show-toplevel)/infrastructure/docker"
PY="$HOME/.venvs/livingdocs-flow2-py312/bin/python"
"$PY" ../../scripts/validate_flow2_c1.py
"$PY" -m unittest discover -s ../../tests/contracts -p 'test_flow2_c1_contract.py'
"$PY" -m unittest discover -s ../../tests/infrastructure -p 'test_kafka_observability_lab.py'
```

**Windows PowerShell:**

```powershell
Set-Location (Join-Path (git rev-parse --show-toplevel) 'infrastructure/docker')
$lab = Join-Path $env:LOCALAPPDATA 'LivingDocs\flow2-py312-venv\Scripts\python.exe'
& $lab ../../scripts/validate_flow2_c1.py
& $lab -m unittest discover -s ../../tests/contracts -p 'test_flow2_c1_contract.py'
& $lab -m unittest discover -s ../../tests/infrastructure -p 'test_kafka_observability_lab.py'
```

Đạt: tất cả valid fixtures được nhận, invalid fixtures bị từ chối, unit tests `OK`. Đây là schema/semantic/safety evidence, **không** phải production S02→Kafka→S03 E2E. Ngày sau: mở Docker Desktop; nếu Kafka stop thì chạy dòng broker ở §3, rồi UI; model AI/DB không cần cho lab. Dừng riêng UI bằng `docker compose --profile observability stop kafka-ui`; Kafka có thể để chạy cho team khác.

## 6. Lỗi thường gặp và trạng thái nghiệm thu

| Lỗi | Kiểm tra và xử lý |
| --- | --- |
| Compose báo thiếu `S01_OPERATOR_*` | Đặt lại hai biến `config_only` trong terminal, không điền vào Git. |
| Docker socket/daemon unavailable | Mở Docker Desktop, kiểm `docker version` có Server; nếu vẫn permission denied, báo Owner, không đổi socket permission. |
| Cổng 9092/8091 bận | Xem `docker compose ps` và lệnh port §1; dùng đúng broker hiện hữu. UI port có thể đổi `KAFKA_UI_HOST_PORT` trong `.env` riêng nếu cần. |
| Cluster ID mismatch | Dừng lab; broker đang trỏ sai cluster. Không bỏ qua guard, không xóa topic. |
| Kafka UI đang chạy nhưng không thấy cluster | `docker compose --profile observability logs --tail=80 kafka-ui`; xác minh Kafka healthy và DNS `kafka:19092`. |
| `setup` báo state đã tồn tại | Chạy `status`/`cleanup` cho run cũ; không ghi đè active run. |
| `pip` hoặc `py -3.12` không chạy | Kiểm PATH/Python §1; cài đúng Python 3.12, tạo lại venv riêng. |

**Evidence ở branch LIV-185 (06/12/2026):** Agent kiểm Python 3.12 fresh venv, `pip check`, Compose config, schema fixtures, 11 C1 tests và 7 lab safety tests: **PASS**. Owner báo đã chạy đầy đủ runbook trên local, gồm Kafka UI và lab: **PASS theo xác nhận của Owner**; transcript/runtime output chưa được lưu kèm trong repository và agent không truy cập được Docker socket để kiểm độc lập. Việc UI từ chối một mutation quản trị, JVM options/memory thực tế và CI trên PR cần evidence riêng trước khi ghi PASS cho các gate tương ứng. **C1 v1 FROZEN theo quyết định Owner**; C2 còn các quyết định riêng. Lab không chứng minh production S02→Kafka→S03 hoặc LIV-124/125 đã hoàn thành.
