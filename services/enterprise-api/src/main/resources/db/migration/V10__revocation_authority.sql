-- Since V9 the application had to check who may revoke a grant. The database now checks it too,
-- as it does for suspensions. The application supplies the name, so a compromised one could name someone else.
-- Empty for grants revoked before this migration.
ALTER TABLE site_grant
    ADD COLUMN revoked_by_principal_id UUID,
    ADD CONSTRAINT site_grant_revoked_by_fk FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT site_grant_revoked_by_time CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);

ALTER TABLE machine_grant
    ADD COLUMN revoked_by_principal_id UUID,
    ADD CONSTRAINT machine_grant_revoked_by_fk FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT machine_grant_revoked_by_time CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);


-- Applies to every role, on the first revocation of a grant.
CREATE FUNCTION check_access_revocation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- Other isolation levels keep an old snapshot and could miss a mandate revoked during the wait.
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'A revocation requires READ COMMITTED'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'revocation_requires_read_committed';
    END IF;

    PERFORM 1 FROM maintenance.membership
        WHERE id = OLD.membership_id AND principal_id = NEW.revoked_by_principal_id;
    IF FOUND THEN
        RAISE EXCEPTION 'Nobody can revoke their own access'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'revocation_not_own_access';
    END IF;

    -- Waits if this person is being suspended or their mandate revoked, then checks the result.
    PERFORM 1 FROM maintenance.principal
        WHERE id = NEW.revoked_by_principal_id AND status = 'ACTIVE' FOR SHARE;
    IF FOUND THEN
        -- A separate statement, so it sees what was committed during the wait.
        PERFORM 1 FROM maintenance.customer_mandate
            WHERE principal_id = NEW.revoked_by_principal_id AND customer_id = OLD.customer_id
              AND active_period @> clock_timestamp();
    END IF;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'The person who revokes must be active and hold a valid mandate for this customer'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'revocation_requires_mandate';
    END IF;

    -- Taken after any wait, not at the start of the transaction.
    NEW.revoked_at := clock_timestamp();
    RETURN NEW;
END $$;

-- Replaces the V9 triggers that only set the time.
DROP TRIGGER site_grant_revocation_time ON site_grant;
DROP TRIGGER machine_grant_revocation_time ON machine_grant;
DROP FUNCTION set_revocation_time();

CREATE TRIGGER site_grant_revocation_checked BEFORE UPDATE ON site_grant
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION check_access_revocation();

CREATE TRIGGER machine_grant_revocation_checked BEFORE UPDATE ON machine_grant
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION check_access_revocation();


-- Who revoked a grant is as permanent as the time.
DROP TRIGGER site_grant_stays_revoked ON site_grant;
DROP TRIGGER machine_grant_stays_revoked ON machine_grant;

CREATE TRIGGER site_grant_stays_revoked BEFORE UPDATE ON site_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL
        AND (NEW.revoked_at, NEW.revoked_by_principal_id)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoked_by_principal_id))
    EXECUTE FUNCTION refuse_revocation_change();

CREATE TRIGGER machine_grant_stays_revoked BEFORE UPDATE ON machine_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL
        AND (NEW.revoked_at, NEW.revoked_by_principal_id)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoked_by_principal_id))
    EXECUTE FUNCTION refuse_revocation_change();


GRANT UPDATE (revoked_by_principal_id) ON site_grant TO maintenance_runtime;
GRANT UPDATE (revoked_by_principal_id) ON machine_grant TO maintenance_runtime;
