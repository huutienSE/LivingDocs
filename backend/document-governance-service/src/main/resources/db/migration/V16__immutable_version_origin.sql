CREATE FUNCTION document.guard_version_origin() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.origin IS DISTINCT FROM OLD.origin THEN
        RAISE EXCEPTION 'DocumentVersion origin is immutable';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER document_version_origin_runtime_guard BEFORE UPDATE OF origin ON document.document_versions
    FOR EACH ROW WHEN (current_user = 'ld_s04_app') EXECUTE FUNCTION document.guard_version_origin();
