-- Revoking a membership also revokes mandates (V11), and each one needs its own audit record. The application
-- finds them by comparing their periods before and after, so it needs the ID and nothing more.
GRANT SELECT (id) ON customer_mandate TO maintenance_runtime;
