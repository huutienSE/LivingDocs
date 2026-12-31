-- Run as the database administrator before S01 Flyway V16.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ld_s01_platform_provision_writer') THEN
        CREATE ROLE ld_s01_platform_provision_writer NOLOGIN NOBYPASSRLS;
    END IF;
END $$;
ALTER ROLE ld_s01_platform_provision_writer
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT ld_s01_platform_provision_writer TO ld_s01_app WITH INHERIT FALSE, SET TRUE, ADMIN FALSE;
COMMIT;
