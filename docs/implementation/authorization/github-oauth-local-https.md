# GitHub login — HTTPS local cho máy chưa setup

Cập nhật: 11/12/2026. Bước chuẩn bị một lần cho frontend LIV-140. **Máy đã mở được `https://localhost:3000` với certificate hợp lệ thì dùng lại, bỏ qua phần tạo certificate.** Context key thuộc [LIV-139](LIV-139-oauth-foundation.md#context-key-32-byte), không tạo trong hướng dẫn HTTPS này.

Cài `mkcert` theo [dự án chính chủ](https://github.com/FiloSottile/mkcert#installation). macOS có Homebrew dùng `brew install mkcert`; Linux cài NSS/certutil theo distro rồi cài binary mkcert đúng kiến trúc. Các lệnh dưới chạy từ root repository; chọn đúng shell.

## Windows PowerShell

```powershell
$tlsDirectory = Join-Path $env:LOCALAPPDATA 'LivingDocs\secrets\s01-github-login\tls'
New-Item -ItemType Directory -Force -Path $tlsDirectory -ErrorAction Stop | Out-Null
$certificatePath = Join-Path $tlsDirectory 'localhost.pem'
$certificateKeyPath = Join-Path $tlsDirectory 'localhost-key.pem'
mkcert -install
if ($LASTEXITCODE -ne 0) { throw 'Không cài được local CA.' }
if (!(Test-Path -LiteralPath $certificatePath) -and !(Test-Path -LiteralPath $certificateKeyPath)) {
    mkcert -cert-file $certificatePath -key-file $certificateKeyPath localhost 127.0.0.1 ::1
    if ($LASTEXITCODE -ne 0) { throw 'Không tạo được certificate.' }
} elseif (!(Test-Path -LiteralPath $certificatePath -PathType Leaf) -or !(Test-Path -LiteralPath $certificateKeyPath -PathType Leaf)) {
    throw 'Thiếu một file cert/key; kiểm tra cặp đang dùng trước khi cấp lại.'
}
$env:HTTPS_CERT_PATH = $certificatePath
$env:HTTPS_KEY_PATH = $certificateKeyPath
$env:VITE_GITHUB_LOGIN_ENABLED = 'true'
$env:VITE_GATEWAY_URL = 'http://127.0.0.1:8080'
Set-Location frontend
npm ci
if ($LASTEXITCODE -ne 0) { throw 'Không cài được frontend dependencies.' }
npm run dev -- --host localhost
```

## macOS/Linux — Bash

```bash
set -euo pipefail
umask 077
case "$(uname -s)" in
  Darwin) tlsDirectory="$HOME/Library/Application Support/LivingDocs/secrets/s01-github-login/tls" ;;
  Linux) tlsDirectory="${XDG_CONFIG_HOME:-$HOME/.config}/LivingDocs/secrets/s01-github-login/tls" ;;
  *) exit 1 ;;
esac
mkdir -p "$tlsDirectory"
certificatePath="$tlsDirectory/localhost.pem"
certificateKeyPath="$tlsDirectory/localhost-key.pem"
mkcert -install
if [[ ! -e "$certificatePath" && ! -e "$certificateKeyPath" ]]; then
  mkcert -cert-file "$certificatePath" -key-file "$certificateKeyPath" localhost 127.0.0.1 ::1
elif [[ ! -f "$certificatePath" || ! -f "$certificateKeyPath" ]]; then
  printf '%s\n' 'Thiếu một file cert/key; kiểm tra cặp đang dùng trước khi cấp lại.' >&2
  exit 1
fi
export HTTPS_CERT_PATH="$certificatePath"
export HTTPS_KEY_PATH="$certificateKeyPath"
export VITE_GITHUB_LOGIN_ENABLED=true
export VITE_GATEWAY_URL=http://127.0.0.1:8080
cd frontend
npm ci
npm run dev -- --host localhost
```

Mở `https://localhost:3000/login`, kiểm tra browser tin certificate rồi quay lại [cấu hình GitHub OAuth App/env](LIV-140-github-oauth-login.md#2-tạo-github-oauth-app). Cổng 3000 phải trống; không đổi port mà quên đổi callback/origin.

Khi chạy lại, chỉ cần giữ các biến env/đường dẫn cert và khởi động frontend theo cách đang dùng; không phải cài CA/cấp certificate lại. Khi certificate hết hạn mới cấp lại cặp cert/key và restart Vite; không đổi OAuth context key hoặc GitHub Client Secret.

## WSL2 và các công cụ kiểm tra

Nếu browser ở Windows, ưu tiên chạy frontend/certificate ở Windows như trên. Nếu Vite chạy trong WSL còn browser ở Windows, cài CA trong Linux chưa làm Windows tin CA: import **CA public `rootCA.pem`** tương ứng vào trust store Windows. Không copy/chia sẻ `rootCA-key.pem`. Kết nối Vite → Gateway phải đúng topology NAT/mirrored của máy; tham chiếu [Microsoft WSL networking](https://learn.microsoft.com/en-us/windows/wsl/networking), không mặc định mọi `localhost` đều trỏ cùng runtime.

Postman cần trust CA public; Node/Newman có thể dùng `NODE_EXTRA_CA_CERTS` trỏ `rootCA.pem` trong thư mục `mkcert -CAROOT`. Không dùng `--insecure` để thay trust. Staging/production dùng certificate/ingress của môi trường, không dùng mkcert hoặc Vite dev server.

Nguồn: mkcert do Filippo Valsorda và contributors phát triển, hướng dẫn GitHub chính chủ; Microsoft Learn chính chủ về WSL; đối chiếu ngày 11/12/2026, không có tác giả cá nhân/ngày cập nhật riêng cho trang WSL trong bản đọc. Cấu hình env được đối chiếu với `frontend/vite.config.ts`. HTTPS/GitHub thật trên Windows đã có [live evidence](LIV-140-live-evidence.json); chưa có live acceptance trên macOS/Linux/WSL2.
