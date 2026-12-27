-- Read access for the customer status lookup: only the columns its query uses.
-- Column grants do not limit rows. The query itself must select the customer and reader.

-- Who is reading
GRANT SELECT (issuer, subject, status, principal_id) ON identity_binding TO maintenance_runtime;
GRANT SELECT (id, status) ON principal TO maintenance_runtime;
GRANT SELECT (id, principal_id, customer_id, valid_from, valid_until) ON membership TO maintenance_runtime;

-- Which request, and whether the reader may see it
GRANT SELECT (id, customer_id, public_reference, site_id, installation_id) ON service_request TO maintenance_runtime;
GRANT SELECT (id, customer_id, site_id, valid_from, valid_until) ON installation TO maintenance_runtime;
GRANT SELECT (id, customer_id, service_request_id, membership_id, valid_from, valid_until)
    ON request_relationship TO maintenance_runtime;
GRANT SELECT (customer_id, membership_id, site_id, valid_from, valid_until) ON site_grant TO maintenance_runtime;
GRANT SELECT (customer_id, membership_id, site_id, installation_id, valid_from, valid_until)
    ON machine_grant TO maintenance_runtime;
GRANT SELECT (customer_id, service_request_id, revision_number, classification)
    ON request_classification TO maintenance_runtime;
GRANT SELECT (customer_id, service_request_id, request_relationship_id, active_period)
    ON restricted_grant TO maintenance_runtime;

-- Which update to show
GRANT SELECT (customer_id, service_request_id, publication_id, request_relationship_id, eligibility_ended_at)
    ON publication_recipient TO maintenance_runtime;
GRANT SELECT (id, customer_id, service_request_id, revision_number, supersedes_revision_number, withdrawn_at,
              public_status, published_at, next_customer_action)
    ON publication TO maintenance_runtime;
