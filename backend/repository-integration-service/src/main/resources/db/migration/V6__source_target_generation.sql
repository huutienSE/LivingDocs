-- C2: keep the existing Flow 1 source_revision while fencing the full target lifecycle.
ALTER TABLE repository.source_target_heads
    ADD COLUMN base_ref VARCHAR(512),
    ADD COLUMN base_sha VARCHAR(40),
    ADD COLUMN config_revision VARCHAR(255),
    ADD COLUMN target_generation BIGINT;

UPDATE repository.source_target_heads SET target_generation = source_revision;
ALTER TABLE repository.source_target_heads ALTER COLUMN target_generation SET NOT NULL;
ALTER TABLE repository.source_target_heads
    ADD CONSTRAINT ck_source_target_generation CHECK (target_generation > 0),
    ADD CONSTRAINT ck_source_target_base CHECK (
        (base_ref IS NULL AND base_sha IS NULL) OR
        (target_kind = 'PR' AND base_ref LIKE 'refs/heads/_%'
            AND base_sha ~ '^[0-9a-f]{40}$' AND base_sha <> repeat('0', 40)));

GRANT UPDATE (base_ref, base_sha, config_revision, target_generation)
    ON repository.source_target_heads TO ld_s02_app;
