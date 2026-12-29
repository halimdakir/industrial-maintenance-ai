-- Memberships and request links can be revoked for good, like site and machine grants since V9 and V10.
-- Restricted grants already had revoked_at. Now the database also sets the time and checks who revokes.
-- Reaching valid_until is not a revocation: revoked_at stays empty.
-- Revoking a membership also revokes that person's mandates at the customer. The application must revoke
-- the grants and links that depend on a row, in the same transaction.
ALTER TABLE membership
    ADD COLUMN revoked_at TIMESTAMPTZ,
    ADD COLUMN revoked_by_principal_id UUID,
    -- When it really applies. Empty if revoked at or before the start.
    ADD COLUMN active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED,
    ADD CONSTRAINT membership_revoked_by_fk FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT membership_revoked_by_time CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);

-- Counts the time until the revocation only, so a new membership can follow.
ALTER TABLE membership
    DROP CONSTRAINT membership_principal_id_customer_id_tstzrange_excl,
    ADD CONSTRAINT membership_no_overlap EXCLUDE USING GIST (
        principal_id WITH =,
        customer_id WITH =,
        active_period WITH &&
    );

ALTER TABLE request_relationship
    ADD COLUMN revoked_at TIMESTAMPTZ,
    ADD COLUMN revoked_by_principal_id UUID,
    ADD COLUMN active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS (tstzrange(valid_from,
        CASE WHEN LEAST(valid_until, revoked_at) <= valid_from THEN valid_from
            ELSE LEAST(valid_until, revoked_at) END, '[)')) STORED,
    ADD CONSTRAINT request_relationship_revoked_by_fk
        FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT request_relationship_revoked_by_time
        CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);

ALTER TABLE request_relationship
    DROP CONSTRAINT request_relationship_no_overlap,
    ADD CONSTRAINT request_relationship_no_overlap EXCLUDE USING GIST (
        service_request_id WITH =,
        membership_id WITH =,
        kind WITH =,
        active_period WITH &&
    );

-- Empty for grants revoked before this migration.
ALTER TABLE restricted_grant
    ADD COLUMN revoked_by_principal_id UUID,
    ADD CONSTRAINT restricted_grant_revoked_by_fk
        FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT restricted_grant_revoked_by_time
        CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);


-- The V10 check, now for five tables. Only finding the person who loses access differs between them.
CREATE OR REPLACE FUNCTION check_access_revocation() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    affected_principal_id UUID;
BEGIN
    -- Other isolation levels keep an old snapshot and could miss a mandate revoked during the wait.
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'A revocation requires READ COMMITTED'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'revocation_requires_read_committed';
    END IF;

    IF TG_TABLE_NAME = 'membership' THEN
        affected_principal_id := OLD.principal_id;
    ELSIF TG_TABLE_NAME = 'restricted_grant' THEN
        SELECT m.principal_id INTO affected_principal_id
            FROM maintenance.request_relationship l
            JOIN maintenance.membership m ON m.customer_id = l.customer_id AND m.id = l.membership_id
            WHERE l.id = OLD.request_relationship_id;
    ELSE
        SELECT principal_id INTO affected_principal_id
            FROM maintenance.membership WHERE id = OLD.membership_id;
    END IF;
    IF affected_principal_id = NEW.revoked_by_principal_id THEN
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

CREATE TRIGGER membership_revocation_checked BEFORE UPDATE ON membership
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION check_access_revocation();

CREATE TRIGGER request_relationship_revocation_checked BEFORE UPDATE ON request_relationship
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION check_access_revocation();

CREATE TRIGGER restricted_grant_revocation_checked BEFORE UPDATE ON restricted_grant
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION check_access_revocation();


-- Empty when a mandate was revoked on its own, not because of a membership.
-- The V9 trigger already refuses any change after the revocation.
ALTER TABLE customer_mandate
    ADD COLUMN revoked_by_principal_id UUID,
    ADD CONSTRAINT customer_mandate_revoked_by_fk
        FOREIGN KEY (revoked_by_principal_id) REFERENCES principal (id),
    ADD CONSTRAINT customer_mandate_revoked_by_time
        CHECK (revoked_by_principal_id IS NULL OR revoked_at IS NOT NULL);

-- Ends current and future mandates at this customer only. Expired ones stay as they are.
-- Runs with the owner's rights, so the application needs no right to change a mandate. It cannot use this
-- function for anything else: PUBLIC may not execute the owner's functions.
CREATE FUNCTION revoke_mandates_with_membership() RETURNS trigger LANGUAGE plpgsql
    SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    -- Waits for a change this person is making. A later change then sees the revocation.
    PERFORM 1 FROM maintenance.principal WHERE id = NEW.principal_id FOR NO KEY UPDATE;
    -- A separate statement, so the time is taken after the wait.
    UPDATE maintenance.customer_mandate
        SET revoked_at = clock_timestamp(), revoked_by_principal_id = NEW.revoked_by_principal_id
        WHERE principal_id = NEW.principal_id AND customer_id = NEW.customer_id AND revoked_at IS NULL
          AND (valid_until IS NULL OR valid_until > clock_timestamp());
    RETURN NULL;
END $$;

CREATE TRIGGER membership_revokes_mandates AFTER UPDATE ON membership
    FOR EACH ROW WHEN (OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL)
    EXECUTE FUNCTION revoke_mandates_with_membership();


-- Who revoked a row is as permanent as the time.
CREATE TRIGGER membership_stays_revoked BEFORE UPDATE ON membership
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL
        AND (NEW.revoked_at, NEW.revoked_by_principal_id)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoked_by_principal_id))
    EXECUTE FUNCTION refuse_revocation_change();

CREATE TRIGGER request_relationship_stays_revoked BEFORE UPDATE ON request_relationship
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL
        AND (NEW.revoked_at, NEW.revoked_by_principal_id)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoked_by_principal_id))
    EXECUTE FUNCTION refuse_revocation_change();

DROP TRIGGER restricted_grant_stays_revoked ON restricted_grant;
CREATE TRIGGER restricted_grant_stays_revoked BEFORE UPDATE ON restricted_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL
        AND (NEW.revoked_at, NEW.revoked_by_principal_id)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoked_by_principal_id))
    EXECUTE FUNCTION refuse_revocation_change();


-- The application can revoke. It still cannot create, extend or restore access.
GRANT SELECT (revoked_at), UPDATE (revoked_at, revoked_by_principal_id) ON membership TO maintenance_runtime;
GRANT SELECT (revoked_at), UPDATE (revoked_at, revoked_by_principal_id)
    ON request_relationship TO maintenance_runtime;
GRANT SELECT (id, revoked_at), UPDATE (revoked_at, revoked_by_principal_id)
    ON restricted_grant TO maintenance_runtime;
