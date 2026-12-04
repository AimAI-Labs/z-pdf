ALTER TABLE template_revision ADD CONSTRAINT template_mapping_object
    CHECK (jsonb_typeof(mapping) = 'object');

CREATE FUNCTION protect_template_revision() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status IN ('APPROVED', 'RETIRED') THEN
        IF TG_OP = 'DELETE' THEN
            RAISE EXCEPTION 'Approved template revisions are retained';
        END IF;
        IF (NEW.template_key, NEW.revision, NEW.mapping) IS DISTINCT FROM
                (OLD.template_key, OLD.revision, OLD.mapping)
            OR NEW.status = 'DRAFT' OR (OLD.status = 'RETIRED' AND NEW.status <> 'RETIRED') THEN
            RAISE EXCEPTION 'Approved template revisions are immutable';
        END IF;
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER template_revision_immutable
    BEFORE UPDATE OR DELETE ON template_revision
    FOR EACH ROW EXECUTE FUNCTION protect_template_revision();
