CREATE TYPE principal_status AS ENUM ('ACTIVE', 'SUSPENDED', 'RETIRED');


CREATE TABLE principal (
    id UUID PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status principal_status NOT NULL,
    status_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);


CREATE TYPE identity_binding_status AS ENUM ('ACTIVE', 'SUSPENDED', 'RETIRED');

CREATE TABLE identity_binding (
    id UUID PRIMARY KEY,
    principal_id UUID NOT NULL REFERENCES principal(id),
    status identity_binding_status NOT NULL,
    status_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    issuer TEXT NOT NULL,
    subject TEXT NOT NULL,

    CONSTRAINT identity_binding_issuer_not_blank CHECK (issuer ~ '[^[:space:]]'),
    CONSTRAINT identity_binding_subject_not_blank CHECK (subject ~ '[^[:space:]]'),

    UNIQUE (issuer, subject)
);


CREATE TABLE customer (
    id UUID PRIMARY KEY,
    customer_code TEXT NOT NULL UNIQUE,
    CONSTRAINT customer_code_not_blank CHECK (customer_code ~ '[^[:space:]]')
);


CREATE TABLE membership (
    id UUID PRIMARY KEY,
    principal_id UUID NOT NULL REFERENCES principal(id),
    customer_id UUID NOT NULL REFERENCES customer(id),
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,

    UNIQUE (customer_id, id),

    CHECK (valid_until IS NULL OR valid_until > valid_from),

    EXCLUDE USING GIST (
        principal_id WITH =,
        customer_id WITH =,
        tstzrange(valid_from, valid_until, '[)') WITH &&
    )
);
