\set ON_ERROR_STOP on
-- Check a database migrated to V1 before operation-specific runtime grants exist.
BEGIN READ ONLY;
SET LOCAL ROLE maintenance_owner;
SET LOCAL search_path = pg_catalog;

DO $$
DECLARE
    object_name text;
    relation_id oid;
BEGIN
    IF current_database() <> 'maintenance' OR session_user <> 'maintenance_migration' THEN
        RAISE EXCEPTION 'Unexpected database or migration login';
    END IF;

    FOREACH object_name IN ARRAY ARRAY[
        'principal', 'identity_binding', 'customer', 'membership', 'flyway_schema_history'
    ] LOOP
        SELECT oid INTO relation_id
        FROM pg_class
        WHERE relnamespace = 'maintenance'::regnamespace
          AND relname = object_name
          AND relkind = 'r'
          AND relowner = 'maintenance_owner'::regrole;

        IF relation_id IS NULL THEN
            RAISE EXCEPTION 'Missing table or unexpected ownership: %', object_name;
        END IF;
        IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid = relation_id AND contype = 'p') THEN
            RAISE EXCEPTION 'Missing primary key: %', object_name;
        END IF;

        IF has_table_privilege('maintenance_runtime', relation_id, 'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
           OR has_any_column_privilege('maintenance_runtime', relation_id, 'SELECT,INSERT,UPDATE,REFERENCES') THEN
            RAISE EXCEPTION 'Unexpected runtime access at V1: %', object_name;
        END IF;
    END LOOP;
END $$;

ROLLBACK;
\echo Foundation ownership, primary keys and privilege boundaries verified.
