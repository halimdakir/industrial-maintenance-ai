CREATE TABLE site (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,

    CONSTRAINT site_customer_fk FOREIGN KEY (customer_id) REFERENCES customer (id),
    CONSTRAINT site_customer_id_uq UNIQUE (customer_id, id)
);


-- No customer or owner: a machine can move, and ownership never gives access.
CREATE TABLE machine (
    id UUID PRIMARY KEY
);


-- One row per placement. A transfer ends one row and adds another.
CREATE TABLE installation (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    site_id UUID NOT NULL,
    machine_id UUID NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,

    CONSTRAINT installation_machine_fk FOREIGN KEY (machine_id) REFERENCES machine (id),
    -- Both columns together, so the site must belong to the same customer.
    CONSTRAINT installation_site_fk
        FOREIGN KEY (customer_id, site_id) REFERENCES site (customer_id, id),
    CONSTRAINT installation_customer_site_id_uq UNIQUE (customer_id, site_id, id),

    CONSTRAINT installation_period_check CHECK (valid_until IS NULL OR valid_until > valid_from),

    CONSTRAINT INSTALLATION_NO_OVERLAP EXCLUDE USING GIST (
        machine_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&
    )
);
