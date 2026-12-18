-- Provisioning appends an explicit acquisition or cutover. No profile enables manual capture implicitly.
CREATE TABLE carabo.capture_profile (
    business_code varchar(50) NOT NULL REFERENCES carabo.tenant(business_code),
    revision integer NOT NULL CHECK (revision > 0),
    mode text NOT NULL CHECK (mode IN ('STANDALONE','INTEGRATED','SUITE')),
    reference varchar(160) NOT NULL CHECK (length(btrim(reference)) > 0),
    actor varchar(100) NOT NULL CHECK (length(btrim(actor)) > 0),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (business_code, revision),
    UNIQUE (business_code, reference)
);

CREATE FUNCTION carabo.check_capture_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'Capture profile history is append-only';
    END IF;
    PERFORM 1 FROM carabo.tenant WHERE business_code = NEW.business_code FOR UPDATE;
    IF NEW.revision <> 1 + coalesce((SELECT max(revision) FROM carabo.capture_profile
                                     WHERE business_code = NEW.business_code), 0) THEN
        RAISE EXCEPTION 'Unexpected capture profile revision';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER capture_profile_version BEFORE INSERT OR UPDATE OR DELETE ON carabo.capture_profile
FOR EACH ROW EXECUTE FUNCTION carabo.check_capture_revision();
