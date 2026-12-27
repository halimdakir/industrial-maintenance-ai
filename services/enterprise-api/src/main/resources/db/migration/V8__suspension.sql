-- Permission to suspend a login or a whole person, named for one person at a time.
-- The managing director approves each holder, who must be a provider manager.
-- No table records who is a provider manager, so the database cannot check that.
CREATE TABLE platform_mandate (
    id UUID PRIMARY KEY,
    principal_id UUID NOT NULL,
    approved_by_principal_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    -- When the mandate really applies. Empty if revoked at or before the start.
    active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED,

    CONSTRAINT platform_mandate_holder_fk FOREIGN KEY (principal_id) REFERENCES principal (id),
    CONSTRAINT platform_mandate_approved_by_fk FOREIGN KEY (approved_by_principal_id) REFERENCES principal (id),
    CONSTRAINT platform_mandate_independent CHECK (approved_by_principal_id <> principal_id),
    CONSTRAINT platform_mandate_period_check CHECK (valid_until > valid_from),
    -- Otherwise revoking one mandate could leave another one in force.
    CONSTRAINT platform_mandate_no_overlap EXCLUDE USING GIST (
        principal_id WITH =,
        active_period WITH &&
    )
);

CREATE FUNCTION check_mandate_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.revoked_at IS NOT NULL
        OR (NEW.id, NEW.principal_id, NEW.approved_by_principal_id, NEW.valid_from, NEW.valid_until)
            IS DISTINCT FROM (OLD.id, OLD.principal_id, OLD.approved_by_principal_id, OLD.valid_from, OLD.valid_until)
    THEN
        RAISE EXCEPTION 'A mandate can only be revoked, and only once'
            USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
    END IF;
    -- Waits for a suspension this person is making. A later suspension then sees the revocation.
    PERFORM 1 FROM maintenance.principal WHERE id = OLD.principal_id FOR NO KEY UPDATE;
    RETURN NEW;
END $$;

CREATE TRIGGER platform_mandate_only_revoked BEFORE UPDATE ON platform_mandate
    FOR EACH ROW EXECUTE FUNCTION check_mandate_change();


-- Who suspended the account. The same person may not reactivate it later, and the application cannot
-- read this from the audit records. Empty for accounts suspended before this migration.
ALTER TABLE principal
    ADD COLUMN suspended_by_principal_id UUID,
    ADD CONSTRAINT principal_suspended_by_fk
        FOREIGN KEY (suspended_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT principal_suspended_by_status CHECK (suspended_by_principal_id IS NULL OR status <> 'ACTIVE'),
    ADD CONSTRAINT principal_suspended_by_other CHECK (suspended_by_principal_id <> id);

ALTER TABLE identity_binding
    ADD COLUMN suspended_by_principal_id UUID,
    ADD CONSTRAINT identity_binding_suspended_by_fk
        FOREIGN KEY (suspended_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT identity_binding_suspended_by_status
        CHECK (suspended_by_principal_id IS NULL OR status <> 'ACTIVE'),
    ADD CONSTRAINT identity_binding_suspended_by_other CHECK (suspended_by_principal_id <> principal_id);


-- Applies to every role. Reactivation and retirement need a later migration.
CREATE FUNCTION check_suspension() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'ACTIVE' OR NEW.status <> 'SUSPENDED' THEN
        RAISE EXCEPTION 'The only allowed status change is from ACTIVE to SUSPENDED'
            USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
    END IF;
    -- Other isolation levels keep an old snapshot and could miss a mandate revoked during the wait.
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'A suspension requires READ COMMITTED'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'suspension_requires_read_committed';
    END IF;

    -- Waits if this person is being suspended or their mandate revoked, then checks the result.
    PERFORM 1 FROM maintenance.principal
        WHERE id = NEW.suspended_by_principal_id AND status = 'ACTIVE' FOR SHARE;
    IF FOUND THEN
        -- A separate statement, so it sees what was committed during the wait.
        PERFORM 1 FROM maintenance.platform_mandate
            WHERE principal_id = NEW.suspended_by_principal_id AND active_period @> clock_timestamp();
    END IF;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'The person who suspends must be active and hold a valid mandate'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'suspension_requires_mandate';
    END IF;

    -- Taken after any wait, not at the start of the transaction.
    NEW.status_changed_at := clock_timestamp();
    RETURN NEW;
END $$;

CREATE TRIGGER principal_only_suspended BEFORE UPDATE ON principal
    FOR EACH ROW
    WHEN ((NEW.status, NEW.status_changed_at, NEW.suspended_by_principal_id)
        IS DISTINCT FROM (OLD.status, OLD.status_changed_at, OLD.suspended_by_principal_id))
    EXECUTE FUNCTION check_suspension();

CREATE TRIGGER identity_binding_only_suspended BEFORE UPDATE ON identity_binding
    FOR EACH ROW
    WHEN ((NEW.status, NEW.status_changed_at, NEW.suspended_by_principal_id)
        IS DISTINCT FROM (OLD.status, OLD.status_changed_at, OLD.suspended_by_principal_id))
    EXECUTE FUNCTION check_suspension();


-- A login never moves to another person. Deleting it would allow the same login to be added again for
-- someone else, so that is refused too. Applies to the owner role as well.
CREATE FUNCTION refuse_login_move() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'A login cannot be moved or deleted'
        USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
END $$;

CREATE TRIGGER identity_binding_never_moves BEFORE UPDATE ON identity_binding
    FOR EACH ROW
    WHEN ((NEW.id, NEW.principal_id, NEW.issuer, NEW.subject)
        IS DISTINCT FROM (OLD.id, OLD.principal_id, OLD.issuer, OLD.subject))
    EXECUTE FUNCTION refuse_login_move();

CREATE TRIGGER identity_binding_never_deleted BEFORE DELETE ON identity_binding
    FOR EACH ROW EXECUTE FUNCTION refuse_login_move();


-- The application can suspend. It cannot create or change a mandate.
GRANT SELECT (principal_id, active_period) ON platform_mandate TO maintenance_runtime;
GRANT SELECT (id) ON identity_binding TO maintenance_runtime;
GRANT UPDATE (status, suspended_by_principal_id) ON principal TO maintenance_runtime;
GRANT UPDATE (status, suspended_by_principal_id) ON identity_binding TO maintenance_runtime;
