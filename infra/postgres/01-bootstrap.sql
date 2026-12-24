-- The official image runs this once, as maintenance_bootstrap on a new cluster.
BEGIN;
SET LOCAL search_path = pg_catalog;

CREATE ROLE maintenance_owner NOLOGIN;
CREATE ROLE maintenance_migration LOGIN NOINHERIT;
CREATE ROLE maintenance_runtime LOGIN;

-- Membership permits SET ROLE but grants neither automatic use nor delegation.
GRANT maintenance_owner TO maintenance_migration WITH INHERIT FALSE;

REVOKE ALL ON DATABASE maintenance FROM PUBLIC;
REVOKE CONNECT ON DATABASE postgres, template1 FROM PUBLIC;
GRANT CONNECT ON DATABASE maintenance TO maintenance_migration, maintenance_runtime;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

CREATE SCHEMA maintenance AUTHORIZATION maintenance_owner;
GRANT USAGE ON SCHEMA maintenance TO maintenance_runtime;
ALTER ROLE maintenance_runtime IN DATABASE maintenance SET search_path = maintenance;
ALTER ROLE maintenance_migration IN DATABASE maintenance SET search_path = maintenance;

-- PostgreSQL grants routine execution to PUBLIC by default. Scope this to
-- objects created by the owner in this database, including future schemas.
ALTER DEFAULT PRIVILEGES FOR ROLE maintenance_owner REVOKE EXECUTE ON ROUTINES FROM PUBLIC;

COMMIT;
