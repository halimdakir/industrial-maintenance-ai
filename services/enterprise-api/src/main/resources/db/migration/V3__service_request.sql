-- A request always names a known site and installation of its customer.
CREATE TABLE service_request (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    public_reference TEXT NOT NULL,
    site_id UUID NOT NULL,
    installation_id UUID NOT NULL,

    CONSTRAINT service_request_reference_not_blank CHECK (public_reference ~ '[^[:space:]]'),
    -- Two customers may use the same reference.
    CONSTRAINT service_request_reference_uq UNIQUE (customer_id, public_reference),
    CONSTRAINT service_request_customer_id_uq UNIQUE (customer_id, id),

    CONSTRAINT service_request_installation_fk
        FOREIGN KEY (customer_id, site_id, installation_id)
        REFERENCES installation (customer_id, site_id, id)
);


CREATE TYPE request_relationship_kind AS ENUM ('REQUESTER', 'DESIGNATED_CONTACT');

-- Links a verified requester or designated contact to one request for one period.
CREATE TABLE request_relationship (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    -- One membership period, not the person. Leaving and returning needs a new link.
    membership_id UUID NOT NULL,
    kind request_relationship_kind NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,

    CONSTRAINT request_relationship_request_fk
        FOREIGN KEY (customer_id, service_request_id) REFERENCES service_request (customer_id, id),
    CONSTRAINT request_relationship_request_id_uq UNIQUE (customer_id, service_request_id, id),

    CONSTRAINT request_relationship_period_check CHECK (valid_until IS NULL OR valid_until > valid_from),

    -- One person may be requester and contact at the same time, but not twice the same.
    CONSTRAINT request_relationship_no_overlap EXCLUDE USING GIST (
        service_request_id WITH =,
        membership_id WITH =,
        kind WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&
    ),


    CONSTRAINT request_relationship_MEMBERSHIP_fk
        FOREIGN KEY (customer_id, membership_id) REFERENCES membership (customer_id, id)
);
