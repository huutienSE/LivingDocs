-- F1: source_revision is the only writable generation. Preserve every published value.
ALTER TABLE repository.source_target_heads DROP CONSTRAINT ck_source_target_heads_versions;
-- The schema owner must normalize every tenant while holding the migration's DDL lock.
ALTER TABLE repository.source_target_heads NO FORCE ROW LEVEL SECURITY;
UPDATE repository.source_target_heads
SET source_revision = greatest(source_revision, target_generation),
    observation_version = greatest(observation_version, source_revision, target_generation);
ALTER TABLE repository.source_target_heads FORCE ROW LEVEL SECURITY;
ALTER TABLE repository.source_target_heads DROP COLUMN target_generation;
ALTER TABLE repository.source_target_heads
    ADD COLUMN target_generation BIGINT GENERATED ALWAYS AS (source_revision) STORED,
    ADD COLUMN head_ref VARCHAR(512),
    ADD COLUMN merge_base_sha VARCHAR(40),
    ADD COLUMN snapshot_fingerprint VARCHAR(64),
    ADD CONSTRAINT ck_source_target_heads_versions CHECK (source_revision > 0 AND observation_version >= source_revision),
    ADD CONSTRAINT ck_source_snapshot_fingerprint CHECK (snapshot_fingerprint IS NULL OR snapshot_fingerprint ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT ck_source_merge_base CHECK (merge_base_sha IS NULL OR
        (target_kind = 'PR' AND merge_base_sha ~ '^[0-9a-f]{40}$' AND merge_base_sha <> repeat('0', 40)));
-- Legacy snapshots remain unverified until a fresh authoritative observation supplies a fingerprint.
GRANT UPDATE (head_ref, merge_base_sha, snapshot_fingerprint) ON repository.source_target_heads TO ld_s02_app;
