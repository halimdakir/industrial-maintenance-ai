\set ON_ERROR_STOP on
-- Run as bootstrap before Flyway on both new and existing development clusters.
BEGIN;
SET LOCAL search_path = pg_catalog;

DO $$
BEGIN
    IF current_database() <> 'maintenance' OR current_user <> 'maintenance_bootstrap' THEN
        RAISE EXCEPTION 'Unexpected database or provisioning role';
    END IF;
END $$;

CREATE SCHEMA IF NOT EXISTS maintenance_extensions AUTHORIZATION maintenance_bootstrap;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT FROM pg_namespace
        WHERE nspname = 'maintenance_extensions'
          AND nspowner = 'maintenance_bootstrap'::regrole
    ) OR EXISTS (
        SELECT FROM pg_roles
        WHERE NOT rolsuper AND has_schema_privilege(oid, 'maintenance_extensions', 'CREATE')
    ) THEN
        RAISE EXCEPTION 'Unexpected extension schema ownership or write access';
    END IF;
END $$;

CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA maintenance_extensions;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT FROM pg_extension
        WHERE extname = 'btree_gist'
          AND extnamespace = 'maintenance_extensions'::regnamespace
          AND extowner = 'maintenance_bootstrap'::regrole
    ) THEN
        RAISE EXCEPTION 'Unexpected btree_gist location or ownership';
    END IF;
END $$;

GRANT USAGE ON SCHEMA maintenance_extensions TO maintenance_owner;
COMMIT;
