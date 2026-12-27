-- One row per published revision. A published revision is replaced, never rewritten.
CREATE TABLE publication (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    revision_number INTEGER NOT NULL,
    -- Set only on a correction: the revision it replaces for everyone.
    supersedes_revision_number INTEGER,
    author_principal_id UUID NOT NULL,
    published_at TIMESTAMPTZ NOT NULL,
    public_status TEXT NOT NULL,
    next_customer_action TEXT,

    CONSTRAINT publication_request_fk
        FOREIGN KEY (customer_id, service_request_id) REFERENCES service_request (customer_id, id),
    CONSTRAINT publication_author_fk FOREIGN KEY (author_principal_id) REFERENCES principal (id),
    CONSTRAINT publication_revision_positive CHECK (revision_number > 0),
    CONSTRAINT publication_status_not_blank CHECK (public_status ~ '[^[:space:]]'),
    CONSTRAINT publication_next_action_not_blank CHECK (next_customer_action ~ '[^[:space:]]'),

    CONSTRAINT publication_revision_uq UNIQUE (customer_id, service_request_id, revision_number),
    CONSTRAINT publication_request_id_uq UNIQUE (customer_id, service_request_id, id),

    -- Together: the replaced revision exists, is earlier and belongs to the same request.
    CONSTRAINT publication_supersedes_fk
        FOREIGN KEY (customer_id, service_request_id, supersedes_revision_number)
        REFERENCES publication (customer_id, service_request_id, revision_number),
    CONSTRAINT publication_supersedes_earlier CHECK (supersedes_revision_number < revision_number)
);


-- Who a revision is addressed to. Being a recipient is not enough to read it.
CREATE TABLE publication_recipient (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL,
    service_request_id UUID NOT NULL,
    publication_id UUID NOT NULL,
    request_relationship_id UUID NOT NULL,

    -- Both keys share the customer and request, so revision and recipient always match.
    CONSTRAINT publication_recipient_publication_fk
        FOREIGN KEY (customer_id, service_request_id, publication_id)
        REFERENCES publication (customer_id, service_request_id, id),
    CONSTRAINT publication_recipient_relationship_fk
        FOREIGN KEY (customer_id, service_request_id, request_relationship_id)
        REFERENCES request_relationship (customer_id, service_request_id, id),
    CONSTRAINT publication_recipient_once_uq UNIQUE (publication_id, request_relationship_id)
);
