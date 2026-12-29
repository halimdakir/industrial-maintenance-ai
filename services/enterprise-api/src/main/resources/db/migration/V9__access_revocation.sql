-- Permission to remove access at one customer, named for one person at a time. It gives no right to create,
-- extend or restore access. The customer's maintenance manager approves each holder.
-- No table records who is a maintenance manager, so the database cannot check that.
CREATE TABLE customer_mandate (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    principal_id UUID NOT NULL,
    approved_by_principal_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    -- When the mandate really applies. Empty if revoked at or before the start.
    active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED,

    CONSTRAINT customer_mandate_customer_fk FOREIGN KEY (customer_id) REFERENCES customer (id),
    CONSTRAINT customer_mandate_holder_fk FOREIGN KEY (principal_id) REFERENCES principal (id),
    CONSTRAINT customer_mandate_approved_by_fk FOREIGN KEY (approved_by_principal_id) REFERENCES principal (id),
    CONSTRAINT customer_mandate_independent CHECK (approved_by_principal_id <> principal_id),
    CONSTRAINT customer_mandate_period_check CHECK (valid_until > valid_from),
    -- Otherwise revoking one mandate could leave another one in force.
    CONSTRAINT customer_mandate_no_overlap EXCLUDE USING GIST (
        principal_id WITH =,
        customer_id WITH =,
        active_period WITH &&
    )
);

CREATE FUNCTION check_customer_mandate_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'A mandate cannot be deleted'
            USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
    END IF;
    IF OLD.revoked_at IS NOT NULL
        OR (NEW.id, NEW.customer_id, NEW.principal_id, NEW.approved_by_principal_id, NEW.valid_from, NEW.valid_until)
            IS DISTINCT FROM (OLD.id, OLD.customer_id, OLD.principal_id, OLD.approved_by_principal_id,
                OLD.valid_from, OLD.valid_until)
    THEN
        RAISE EXCEPTION 'A mandate can only be revoked, and only once'
            USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
    END IF;
    -- Waits for a change this person is making. A later change then sees the revocation.
    PERFORM 1 FROM maintenance.principal WHERE id = OLD.principal_id FOR NO KEY UPDATE;
    RETURN NEW;
END $$;

CREATE TRIGGER customer_mandate_only_revoked BEFORE UPDATE OR DELETE ON customer_mandate
    FOR EACH ROW EXECUTE FUNCTION check_customer_mandate_change();


-- A revoked grant never comes back. New access needs a new grant.
-- A reader must check that revoked_at is empty. Comparing times is not enough: a read that started just
-- before the revocation has an earlier time, even when the revocation is already committed.
ALTER TABLE site_grant
    ADD COLUMN revoked_at TIMESTAMPTZ,
    ADD COLUMN active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED;

-- Counts the time until the revocation only, so a new grant can follow.
ALTER TABLE site_grant
    DROP CONSTRAINT site_grant_no_overlap,
    ADD CONSTRAINT site_grant_no_overlap EXCLUDE USING GIST (
        membership_id WITH =,
        site_id WITH =,
        active_period WITH &&
    );

ALTER TABLE machine_grant
    ADD COLUMN revoked_at TIMESTAMPTZ,
    ADD COLUMN active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED;

ALTER TABLE machine_grant
    DROP CONSTRAINT machine_grant_no_overlap,
    ADD CONSTRAINT machine_grant_no_overlap EXCLUDE USING GIST (
        membership_id WITH =,
        installation_id WITH =,
        active_period WITH &&
    );

CREATE TRIGGER site_grant_stays_revoked BEFORE UPDATE ON site_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at)
    EXECUTE FUNCTION refuse_revocation_change();

CREATE TRIGGER machine_grant_stays_revoked BEFORE UPDATE ON machine_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at)
    EXECUTE FUNCTION refuse_revocation_change();


-- The database sets the time, whatever value the caller sends. Taken after any wait for a lock.
CREATE FUNCTION set_revocation_time() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.revoked_at := clock_timestamp();
    RETURN NEW;
END $$;

CREATE TRIGGER site_grant_revocation_time BEFORE UPDATE ON site_grant
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION set_revocation_time();

CREATE TRIGGER machine_grant_revocation_time BEFORE UPDATE ON machine_grant
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION set_revocation_time();

CREATE FUNCTION set_eligibility_end_time() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.eligibility_ended_at := clock_timestamp();
    RETURN NEW;
END $$;

CREATE TRIGGER publication_recipient_end_time BEFORE UPDATE ON publication_recipient
    FOR EACH ROW WHEN (OLD.eligibility_ended_at IS NULL AND NEW.eligibility_ended_at IS NOT NULL)
    EXECUTE FUNCTION set_eligibility_end_time();


-- The application can end access. It cannot create, extend or restore it, or change a mandate.
-- The database does not check the mandate here. The application must do that in the same transaction.
GRANT SELECT (customer_id, principal_id, active_period) ON customer_mandate TO maintenance_runtime;
GRANT SELECT (id, revoked_at), UPDATE (revoked_at) ON site_grant TO maintenance_runtime;
GRANT SELECT (id, revoked_at), UPDATE (revoked_at) ON machine_grant TO maintenance_runtime;
GRANT UPDATE (eligibility_ended_at) ON publication_recipient TO maintenance_runtime;
