-- LivingDocs F2A pgvector 0.8.7 & BGE-M3 (1024-dim) Verification
-- Purely read-only CTE assertions; requires NO DDL/CREATE privileges and can run as ld_s05_app.
-- Execute against livingdocs_ai via: psql -d livingdocs_ai -X -v ON_ERROR_STOP=1 -f tests/infrastructure/verify-flow2-vector.sql

\set ON_ERROR_STOP on

DO $vector_checks$
DECLARE
    v_db TEXT := current_database();
    v_ext_version TEXT;
    v_ranking TEXT;
    v_dim_count INTEGER;
    v_d1 DOUBLE PRECISION;
    v_d2 DOUBLE PRECISION;
    v_d3 DOUBLE PRECISION;
    v_mismatch_rejected BOOLEAN := FALSE;
BEGIN
    IF v_db <> 'livingdocs_ai' THEN
        RAISE EXCEPTION 'FAIL: verify-flow2-vector.sql must execute in livingdocs_ai, got %', v_db;
    END IF;

    SELECT extversion INTO v_ext_version
    FROM pg_extension
    WHERE extname = 'vector';

    IF v_ext_version IS DISTINCT FROM '0.8.7' THEN
        RAISE EXCEPTION 'FAIL: pgvector extension version expected 0.8.7, got %', COALESCE(v_ext_version, 'missing');
    END IF;

    WITH query_vec AS (
        SELECT (ARRAY[1.0, 0.0, 0.0] || array_fill(0.0::float4, ARRAY[1021]))::vector(1024) AS q
    ),
    corpus AS (
        SELECT 1 AS id, (ARRAY[1.0, 0.0, 0.0] || array_fill(0.0::float4, ARRAY[1021]))::vector(1024) AS emb
        UNION ALL
        SELECT 2 AS id, (ARRAY[0.0, 1.0, 0.0] || array_fill(0.0::float4, ARRAY[1021]))::vector(1024) AS emb
        UNION ALL
        SELECT 3 AS id, (ARRAY[0.8, 0.6, 0.0] || array_fill(0.0::float4, ARRAY[1021]))::vector(1024) AS emb
    ),
    scored AS (
        SELECT
            c.id,
            vector_dims(c.emb) AS dims,
            (c.emb <=> q.q) AS cosine_distance,
            (c.emb <-> q.q) AS l2_distance
        FROM corpus c
        CROSS JOIN query_vec q
    )
    SELECT
        string_agg(id::TEXT, ',' ORDER BY cosine_distance ASC, id ASC),
        count(*) FILTER (WHERE dims = 1024),
        max(cosine_distance) FILTER (WHERE id = 1),
        max(cosine_distance) FILTER (WHERE id = 2),
        max(cosine_distance) FILTER (WHERE id = 3)
    INTO v_ranking, v_dim_count, v_d1, v_d2, v_d3
    FROM scored;

    IF v_dim_count <> 3 THEN
        RAISE EXCEPTION 'FAIL: Expected 3 vectors of dimension 1024, got %', v_dim_count;
    END IF;

    IF v_ranking <> '1,3,2' THEN
        RAISE EXCEPTION 'FAIL: Unexpected 1024-dim cosine similarity ranking: expected 1,3,2, got %', v_ranking;
    END IF;

    IF abs(v_d1) > 1e-6 OR abs(v_d3 - 0.2) > 1e-5 OR abs(v_d2 - 1.0) > 1e-6 THEN
        RAISE EXCEPTION 'FAIL: Unexpected cosine distances (d1=%, d3=%, d2=%)', v_d1, v_d3, v_d2;
    END IF;

    -- Negative check: mismatched vector dimensions must fail rather than silently coerce
    BEGIN
        PERFORM '[1,0,0]'::vector(3) <=> (ARRAY[1.0, 0.0, 0.0] || array_fill(0.0::float4, ARRAY[1021]))::vector(1024);
    EXCEPTION
        WHEN data_exception THEN
            v_mismatch_rejected := TRUE;
    END;

    IF NOT v_mismatch_rejected THEN
        RAISE EXCEPTION 'FAIL: Mismatched vector dimensions were not rejected';
    END IF;

    RAISE NOTICE 'PASS: pgvector 0.8.7 1024-dim similarity (1,3,2) and negative dimension guard verified as %', current_user;
END
$vector_checks$;
