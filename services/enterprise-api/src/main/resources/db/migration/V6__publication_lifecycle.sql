-- A withdrawn revision is never shown again. The original text stays as evidence.
ALTER TABLE publication
    ADD COLUMN withdrawn_at TIMESTAMPTZ,
    ADD COLUMN withdrawn_by_principal_id UUID,
    ADD COLUMN withdrawal_reason TEXT,

    ADD CONSTRAINT publication_withdrawn_by_fk
        FOREIGN KEY (withdrawn_by_principal_id) REFERENCES principal (id),
    -- When, who and why are recorded together or not at all.
    ADD CONSTRAINT publication_withdrawal_complete
        CHECK (num_nonnulls(withdrawn_at, withdrawn_by_principal_id, withdrawal_reason) IN (0, 3)),
    ADD CONSTRAINT publication_withdrawal_reason_not_blank CHECK (withdrawal_reason ~ '[^[:space:]]'),
    ADD CONSTRAINT publication_withdrawn_after_published CHECK (withdrawn_at >= published_at);


-- Set when the recipient loses the access this link relied on.
-- Restored access needs a new revision addressed to them, not this link.
ALTER TABLE publication_recipient
    ADD COLUMN eligibility_ended_at TIMESTAMPTZ;


CREATE FUNCTION refuse_ending_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'A recorded ending on % cannot be changed', TG_TABLE_NAME
        USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
END $$;

CREATE TRIGGER publication_stays_withdrawn BEFORE UPDATE ON publication
    FOR EACH ROW
    WHEN (OLD.withdrawn_at IS NOT NULL
        AND (NEW.withdrawn_at, NEW.withdrawn_by_principal_id, NEW.withdrawal_reason)
            IS DISTINCT FROM (OLD.withdrawn_at, OLD.withdrawn_by_principal_id, OLD.withdrawal_reason))
    EXECUTE FUNCTION refuse_ending_change();

CREATE TRIGGER publication_recipient_stays_ended BEFORE UPDATE ON publication_recipient
    FOR EACH ROW
    WHEN (OLD.eligibility_ended_at IS NOT NULL
        AND NEW.eligibility_ended_at IS DISTINCT FROM OLD.eligibility_ended_at)
    EXECUTE FUNCTION refuse_ending_change();
