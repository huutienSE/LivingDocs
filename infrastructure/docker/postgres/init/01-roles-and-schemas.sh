#!/usr/bin/env bash
# LivingDocs — khởi tạo role + schema cho từng service (S01 identity, S02 repository, S04 document).
#
# Vì sao cần: các migration Flyway (LIV-114) giả định sẵn có
#   * schema do role "migrator" của service sở hữu:  identity / repository / document
#   * role runtime "ld_sNN_app" (không phải owner, nên PostgreSQL RLS có hiệu lực)
# nhưng repo không có bước tạo chúng, nên không ai chạy lại được từ DB trống.
#
# Cách dùng (official postgres image): mount vào /docker-entrypoint-initdb.d/. Script chỉ chạy ở LẦN KHỞI TẠO
# ĐẦU TIÊN của data dir rỗng (xóa volume để chạy lại: docker compose down -v).
# Cũng chạy được thủ công:  POSTGRES_USER=postgres POSTGRES_DB=livingdocs LD_..._PASSWORD=... bash 01-roles-and-schemas.sh
#
# Mật khẩu lấy từ biến môi trường (KHÔNG ghi vào repo). Tên role S01 migrator (ld_s01_migrator) được SUY RA theo quy ước
# ld_s02_migrator / ld_s04_migrator — migration S01 không nêu tên.
set -euo pipefail

: "${POSTGRES_USER:?}" "${POSTGRES_DB:?}"
for v in LD_S01_MIGRATOR_PASSWORD LD_S01_APP_PASSWORD LD_S02_MIGRATOR_PASSWORD LD_S02_APP_PASSWORD LD_S04_MIGRATOR_PASSWORD LD_S04_APP_PASSWORD; do
  : "${!v:?biến môi trường $v là bắt buộc}"
done

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v s01m="$LD_S01_MIGRATOR_PASSWORD" -v s01a="$LD_S01_APP_PASSWORD" \
  -v s02m="$LD_S02_MIGRATOR_PASSWORD" -v s02a="$LD_S02_APP_PASSWORD" \
  -v s04m="$LD_S04_MIGRATOR_PASSWORD" -v s04a="$LD_S04_APP_PASSWORD" \
  -v db="$POSTGRES_DB" <<'SQL'
-- Migrator: sở hữu schema + chạy Flyway. Runtime: chỉ đọc/ghi dữ liệu, KHÔNG sở hữu bảng, KHÔNG bypass RLS.
CREATE ROLE ld_s01_migrator LOGIN PASSWORD :'s01m' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE ld_s01_app      LOGIN PASSWORD :'s01a' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE ld_s02_migrator LOGIN PASSWORD :'s02m' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE ld_s02_app      LOGIN PASSWORD :'s02a' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE ld_s04_migrator LOGIN PASSWORD :'s04m' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE ld_s04_app      LOGIN PASSWORD :'s04a' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;

CREATE SCHEMA identity   AUTHORIZATION ld_s01_migrator;
CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;
CREATE SCHEMA document   AUTHORIZATION ld_s04_migrator;

-- Mỗi service chỉ thấy schema của mình (không thấy dữ liệu service khác: không FK/JOIN liên service).
GRANT USAGE ON SCHEMA identity   TO ld_s01_app;
GRANT USAGE ON SCHEMA repository TO ld_s02_app;
GRANT USAGE ON SCHEMA document   TO ld_s04_app;

-- Chỉ cho kết nối vào đúng database; chặn mọi role khác dùng schema public.
REVOKE ALL ON SCHEMA public FROM PUBLIC;
SELECT format('GRANT CONNECT ON DATABASE %I TO ld_s01_migrator, ld_s01_app, ld_s02_migrator, ld_s02_app, ld_s04_migrator, ld_s04_app', :'db') \gexec
SQL
echo "LivingDocs: đã tạo 6 role và 3 schema (identity, repository, document)."
