-- One person can be both requester and contact on a request. Revoking one link also revokes later links of
-- the same kind, but not the other kind, so the application must be able to tell them apart.
GRANT SELECT (kind) ON request_relationship TO maintenance_runtime;
