\set ON_ERROR_STOP on
-- Run only against the dedicated local cluster. Discard all probe objects.
BEGIN;
SET LOCAL search_path = pg_catalog;

DO $$
BEGIN
    IF current_database() <> 'maintenance' OR current_user <> 'maintenance_bootstrap'
       OR NOT (SELECT rolsuper FROM pg_roles WHERE rolname = current_user) THEN
        RAISE EXCEPTION 'Unexpected database or bootstrap identity';
    END IF;
    IF (SELECT count(*) FROM pg_roles WHERE rolname IN
            ('maintenance_migration', 'maintenance_owner', 'maintenance_runtime')
            AND rolcanlogin = (rolname <> 'maintenance_owner')
            AND NOT (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)) <> 3 THEN
        RAISE EXCEPTION 'Incorrect role attributes';
    END IF;
    IF NOT EXISTS (SELECT FROM pg_namespace WHERE nspname = 'maintenance'
                   AND nspowner = 'maintenance_owner'::regrole)
       OR NOT EXISTS (SELECT FROM pg_auth_members WHERE roleid = 'maintenance_owner'::regrole
                   AND member = 'maintenance_migration'::regrole
                   AND set_option AND NOT inherit_option AND NOT admin_option)
       OR EXISTS (SELECT FROM pg_auth_members WHERE member = 'maintenance_runtime'::regrole) THEN
        RAISE EXCEPTION 'Unexpected ownership or role membership';
    END IF;
    IF EXISTS (
        SELECT FROM pg_roles WHERE rolname IN ('maintenance_migration', 'maintenance_runtime')
        AND (NOT has_database_privilege(oid, 'maintenance', 'CONNECT')
             OR has_database_privilege(oid, 'maintenance', 'CREATE,TEMP')
             OR has_database_privilege(oid, 'postgres', 'CONNECT')
             OR has_database_privilege(oid, 'template1', 'CONNECT')
             OR has_schema_privilege(oid, 'public', 'CREATE')
             OR has_schema_privilege(oid, 'maintenance', 'CREATE'))
    ) THEN
        RAISE EXCEPTION 'Unexpected effective database or schema permissions';
    END IF;
END $$;

SET LOCAL SESSION AUTHORIZATION maintenance_migration;
SET LOCAL ROLE maintenance_owner;
CREATE TABLE maintenance.role_probe (id integer);
CREATE FUNCTION maintenance.role_probe_function() RETURNS integer
    LANGUAGE sql AS 'SELECT 1';

RESET SESSION AUTHORIZATION;
SET LOCAL SESSION AUTHORIZATION maintenance_runtime;
DO $$
BEGIN
    IF current_user <> 'maintenance_runtime'
       OR NOT has_schema_privilege('maintenance', 'USAGE')
       OR has_table_privilege('maintenance.role_probe',
                              'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN')
       OR has_function_privilege('maintenance.role_probe_function()', 'EXECUTE') THEN
        RAISE EXCEPTION 'Unexpected runtime access to new objects';
    END IF;
    BEGIN
        CREATE TABLE maintenance.runtime_probe (id integer);
        RAISE EXCEPTION 'Unexpected runtime DDL success';
    EXCEPTION WHEN insufficient_privilege THEN
        NULL;
    END;
END $$;
ROLLBACK;
\echo Role checks passed. Probe transaction rolled back.
