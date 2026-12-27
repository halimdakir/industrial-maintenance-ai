-- Access to one site for one membership period.
CREATE TABLE site_grant (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    site_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,

    CONSTRAINT site_grant_membership_fk
        FOREIGN KEY (customer_id, membership_id) REFERENCES membership (customer_id, id),
    CONSTRAINT site_grant_site_fk
        FOREIGN KEY (customer_id, site_id) REFERENCES site (customer_id, id),
    CONSTRAINT site_grant_period_check CHECK (valid_until IS NULL OR valid_until > valid_from),
    CONSTRAINT site_grant_no_overlap EXCLUDE USING GIST (
        membership_id WITH =,
        site_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&
    )
);


-- Names the installation, not the machine, so access does not follow a transfer.
CREATE TABLE machine_grant (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    site_id UUID NOT NULL,
    installation_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,

    CONSTRAINT machine_grant_membership_fk
        FOREIGN KEY (customer_id, membership_id) REFERENCES membership (customer_id, id),
    CONSTRAINT machine_grant_installation_fk
        FOREIGN KEY (customer_id, site_id, installation_id)
        REFERENCES installation (customer_id, site_id, id),
    CONSTRAINT machine_grant_period_check CHECK (valid_until IS NULL OR valid_until > valid_from),
    CONSTRAINT machine_grant_no_overlap EXCLUDE USING GIST (
        membership_id WITH =,
        installation_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&
    )
);


CREATE TYPE case_classification AS ENUM ('ORDINARY', 'RESTRICTED');

-- One row per decision. The highest revision is current.
-- A request without a row is unclassified, and nothing may be disclosed.
CREATE TABLE request_classification (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    revision_number INTEGER NOT NULL,
    classification case_classification NOT NULL,
    changed_by_principal_id UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL,
    reason TEXT NOT NULL,

    CONSTRAINT request_classification_request_fk
        FOREIGN KEY (customer_id, service_request_id) REFERENCES service_request (customer_id, id),
    CONSTRAINT request_classification_changed_by_fk
        FOREIGN KEY (changed_by_principal_id) REFERENCES principal (id),
    CONSTRAINT request_classification_revision_positive CHECK (revision_number > 0),
    CONSTRAINT request_classification_reason_not_blank CHECK (reason ~ '[^[:space:]]'),
    -- Two people changing the same request at once cannot both record the next revision.
    CONSTRAINT request_classification_revision_uq
        UNIQUE (customer_id, service_request_id, revision_number)
);


-- Approval for one beneficiary on one request. The beneficiary is a request relationship.
-- It covers one operation only: reading the update published for that request.
CREATE TABLE restricted_grant_approval (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    request_relationship_id UUID NOT NULL,
    applicant_principal_id UUID NOT NULL,
    approver_principal_id UUID NOT NULL,
    approved_at TIMESTAMPTZ NOT NULL,
    approved_from TIMESTAMPTZ NOT NULL,
    approved_until TIMESTAMPTZ NOT NULL,

    CONSTRAINT restricted_grant_approval_beneficiary_fk
        FOREIGN KEY (customer_id, service_request_id, request_relationship_id)
        REFERENCES request_relationship (customer_id, service_request_id, id),
    CONSTRAINT restricted_grant_approval_applicant_fk
        FOREIGN KEY (applicant_principal_id) REFERENCES principal (id),
    CONSTRAINT restricted_grant_approval_approver_fk
        FOREIGN KEY (approver_principal_id) REFERENCES principal (id),
    CONSTRAINT restricted_grant_approval_period_check CHECK (approved_until > approved_from),
    CONSTRAINT restricted_grant_approval_scope_uq UNIQUE
        (customer_id, service_request_id, request_relationship_id, id, approved_from, approved_until),

    CONSTRAINT restricted_grant_approval_independent CHECK (approver_principal_id <> applicant_principal_id)

);


-- Access to one restricted request. It always ends and always has its own approval.
CREATE TABLE restricted_grant (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    request_relationship_id UUID NOT NULL,
    approval_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    -- When access really applies. Empty if revoked at or before the start.
    active_period TSTZRANGE NOT NULL GENERATED ALWAYS AS
        (tstzrange(valid_from, GREATEST(valid_from, LEAST(valid_until, revoked_at)), '[)')) STORED,

    -- Same customer, request, beneficiary and exact dates as the approval.
    CONSTRAINT restricted_grant_approval_fk
        FOREIGN KEY
            (customer_id, service_request_id, request_relationship_id, approval_id, valid_from, valid_until)
        REFERENCES restricted_grant_approval
            (customer_id, service_request_id, request_relationship_id, id, approved_from, approved_until),
    CONSTRAINT restricted_grant_approval_once_uq UNIQUE (approval_id),
    CONSTRAINT restricted_grant_period_check CHECK (valid_until > valid_from),
    CONSTRAINT restricted_grant_no_overlap EXCLUDE USING GIST (
        request_relationship_id WITH =,
        active_period WITH &&
    )
);


-- A CHECK sees only the new row, so a trigger compares it with the old one.
CREATE FUNCTION refuse_revocation_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'A recorded revocation cannot be changed'
        USING ERRCODE = 'check_violation', CONSTRAINT = TG_NAME;
END $$;

CREATE TRIGGER restricted_grant_stays_revoked BEFORE UPDATE ON restricted_grant
    FOR EACH ROW
    WHEN (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at)
    EXECUTE FUNCTION refuse_revocation_change();
