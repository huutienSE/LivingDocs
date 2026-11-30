#!/usr/bin/env bash
# S3-DEMO01 — chụp "snapshot repo/branch/môi trường" để người ngoài đội dựng lại đúng thứ đã demo.
# Chạy TRONG repo LivingDocs, trước khi chạy kịch bản:   bash tests/e2e/s3-demo/snapshot.sh
# Tuỳ chọn:  DEMO_SOURCE_REPO_URL, DEMO_TRACKED_BRANCH (repo nguồn demo, mặc định branch main)
#            DEMO_EVIDENCE_DIR (mặc định ./evidence)
# Ghi ra <evidence>/snapshot-<UTC>.md và in ra màn hình. Không ghi secret (URL bị che user:pass@).
# Exit code: 0 = snapshot sạch (working tree không có thay đổi chưa commit); 1 = repo "dirty" (demo không tái lập được).
set -u
OUT_DIR="${DEMO_EVIDENCE_DIR:-./evidence}"; mkdir -p "$OUT_DIR"
TS=$(date -u +%Y%m%dT%H%M%SZ); OUT="$OUT_DIR/snapshot-$TS.md"
redact() { sed -E 's#//[^@/]+@#//***@#'; }
have() { command -v "$1" >/dev/null 2>&1; }
ver()  { if have "$1"; then "$@" 2>&1 | head -1; else echo "(không có $1)"; fi; }

ROOT=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "Không nằm trong git repo" >&2; exit 2; }
cd "$ROOT"
SHA=$(git rev-parse HEAD); BRANCH=$(git rev-parse --abbrev-ref HEAD)
DIRTY=$(git status --porcelain | wc -l | tr -d ' ')
TAG=$(git describe --tags --exact-match 2>/dev/null || echo "(không có tag tại commit này)")
REMOTE=$(git remote get-url origin 2>/dev/null | redact || echo "(không có origin)")
SUBJECT=$(git log -1 --pretty=%s)

{
echo "# S3-DEMO01 — Snapshot $TS"
echo
echo "## Repo LivingDocs"
echo "| Trường | Giá trị |"; echo "|---|---|"
echo "| Remote origin | $REMOTE |"
echo "| Branch | \`$BRANCH\` |"
echo "| Commit SHA | \`$SHA\` |"
echo "| Tag tại commit | $TAG |"
echo "| Commit message | ${SUBJECT//|/\\|} |"
echo "| Thay đổi chưa commit | $DIRTY file $( [ "$DIRTY" = 0 ] && echo '✔ sạch' || echo '✘ DIRTY — demo KHÔNG tái lập được từ commit này' ) |"
echo
echo "## Các nhánh liên quan (SHA đầu nhánh trên origin)"
echo "| Nhánh | SHA |"; echo "|---|---|"
for b in main develop; do
  printf '| %s | `%s` |\n' "$b" "$(git rev-parse --short=12 "origin/$b" 2>/dev/null || echo '(không có)')"
done
git for-each-ref --format='%(refname:short) %(objectname:short=12)' 'refs/remotes/origin/feature/*' 2>/dev/null | while read -r n s; do printf '| %s | `%s` |\n' "${n#origin/}" "$s"; done
echo
echo "## Repo nguồn demo (tài liệu được sinh từ mã này)"
if [ -n "${DEMO_SOURCE_REPO_URL:-}" ]; then
  SB="${DEMO_TRACKED_BRANCH:-main}"
  HEAD=$(git ls-remote "$DEMO_SOURCE_REPO_URL" "refs/heads/$SB" 2>/dev/null | cut -f1)
  echo "| Trường | Giá trị |"; echo "|---|---|"
  echo "| URL | $(echo "$DEMO_SOURCE_REPO_URL" | redact) |"
  echo "| Tracked branch | \`$SB\` |"
  echo "| Head SHA (S0) | \`${HEAD:-KHÔNG ĐỌC ĐƯỢC}\` |"
else
  echo "_DEMO_SOURCE_REPO_URL chưa đặt — kịch bản C (stale SHA) và A6 (export) sẽ BLOCKED._"
fi
echo
echo "## Môi trường chạy"
echo "| Công cụ | Phiên bản |"; echo "|---|---|"
echo "| OS | $(uname -srm) |"
echo "| Node | $(ver node --version) |"
echo "| Java | $(ver java -version) |"
echo "| Docker | $(ver docker --version) |"
echo "| Docker Compose | $(if have docker; then docker compose version 2>&1 | head -1; else echo '(không có docker)'; fi) |"
echo "| git | $(ver git --version) |"
echo "| Người chạy | ${USER:-${USERNAME:-?}} |"
echo
echo "## Ghi chú"
echo "- Evidence chỉ có giá trị khi snapshot này SẠCH và khớp với báo cáo harness (\`evidence/<runId>/report.md\`)."
} > "$OUT"

cat "$OUT"
echo; echo "→ đã ghi $OUT"
[ "$DIRTY" = 0 ] || { echo "CẢNH BÁO: working tree DIRTY ($DIRTY file) — commit hoặc stash trước khi demo." >&2; exit 1; }
