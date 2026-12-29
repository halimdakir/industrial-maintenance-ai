\set ON_ERROR_STOP on
-- Run as bootstrap on both new and existing clusters. Safe to repeat: existing records stay unchanged.
-- Not a Flyway migration, so the migration login never gains access to the audit history.
BEGIN;
SET LOCAL search_path = pg_catalog;
SET LOCAL client_min_messages = warning;

DO $$
BEGIN
    IF current_database() <> 'maintenance' OR current_user <> 'maintenance_bootstrap' THEN
        RAISE EXCEPTION 'Unexpected database or provisioning role';
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'maintenance_audit_owner') THEN
        CREATE ROLE maintenance_audit_owner NOLOGIN;
    END IF;
END $$;

CREATE SCHEMA IF NOT EXISTS maintenance_audit AUTHORIZATION maintenance_audit_owner;

SET LOCAL ROLE maintenance_audit_owner;

-- One row per completed or refused action. IDs have no foreign keys to the business tables.
CREATE TABLE IF NOT EXISTS maintenance_audit.audit_record (
    id UUID PRIMARY KEY,
    -- Set by the database. The application has no permission to supply it.
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actor_principal_id UUID NOT NULL,
    affected_principal_id UUID NOT NULL,
    action TEXT NOT NULL,
    -- The ended grant, membership, link or mandate, or the suspended login or person.
    target_id UUID NOT NULL,
    scope TEXT NOT NULL,
    customer_id UUID,
    reason_code TEXT NOT NULL,
    outcome TEXT NOT NULL,

    CONSTRAINT audit_record_customer_scope CHECK ((scope = 'CUSTOMER') = (customer_id IS NOT NULL)),
    CONSTRAINT audit_record_person_target CHECK (action <> 'SUSPEND_PERSON' OR target_id = affected_principal_id),
    -- A code, not free text, so no contact details or publication text can be stored.
    CONSTRAINT audit_record_reason_known CHECK (reason_code IN ('LEFT_ORGANIZATION', 'ROLE_CHANGED',
        'GRANTED_IN_ERROR', 'EQUIPMENT_TRANSFERRED', 'REVIEW_OVERDUE', 'SUSPECTED_COMPROMISE', 'ACCESS_MISUSED')),
    CONSTRAINT audit_record_outcome_known CHECK (outcome IN ('COMPLETED', 'REFUSED')),
    CONSTRAINT audit_record_not_own_access CHECK (outcome = 'REFUSED' OR actor_principal_id <> affected_principal_id)
);

-- Replaced on every run, so an existing table gets new actions too. Fails if an existing record does not fit.
ALTER TABLE maintenance_audit.audit_record
    DROP CONSTRAINT IF EXISTS audit_record_action_scope,
    ADD CONSTRAINT audit_record_action_scope CHECK (
        (scope = 'CUSTOMER' AND action IN ('REVOKE_MEMBERSHIP', 'REVOKE_SITE_GRANT', 'REVOKE_MACHINE_GRANT',
                                           'REVOKE_RESTRICTED_GRANT', 'REVOKE_REQUEST_LINK',
                                           'REVOKE_CUSTOMER_MANDATE'))
        OR (scope = 'PLATFORM' AND action IN ('SUSPEND_LOGIN', 'SUSPEND_PERSON')));

REVOKE ALL ON maintenance_audit.audit_record FROM PUBLIC, maintenance_runtime;
REVOKE ALL ON SCHEMA maintenance_audit FROM PUBLIC, maintenance_runtime;
GRANT USAGE ON SCHEMA maintenance_audit TO maintenance_runtime;
GRANT INSERT (id, actor_principal_id, affected_principal_id, action, target_id, scope, customer_id,
              reason_code, outcome)
    ON maintenance_audit.audit_record TO maintenance_runtime;

RESET ROLE;

-- An existing role, schema or table may differ from this script. Stop instead of accepting it.
DO $$
BEGIN
    IF EXISTS (
        SELECT FROM pg_roles WHERE rolname = 'maintenance_audit_owner'
        AND (rolcanlogin OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
    ) OR EXISTS (
        SELECT FROM pg_auth_members WHERE 'maintenance_audit_owner'::regrole IN (roleid, member)
    ) THEN
        RAISE EXCEPTION 'Unexpected audit owner attributes or membership';
    END IF;
    IF NOT EXISTS (
        SELECT FROM pg_namespace
        WHERE nspname = 'maintenance_audit' AND nspowner = 'maintenance_audit_owner'::regrole
    ) OR EXISTS (
        SELECT FROM pg_class
        WHERE relnamespace = 'maintenance_audit'::regnamespace AND relowner <> 'maintenance_audit_owner'::regrole
    ) OR EXISTS (
        SELECT FROM pg_roles
        WHERE NOT rolsuper AND rolname !~ '^pg_'
          AND rolname NOT IN ('maintenance_audit_owner', 'maintenance_runtime')
          AND has_schema_privilege(oid, 'maintenance_audit', 'USAGE,CREATE')
    ) THEN
        RAISE EXCEPTION 'Unexpected audit ownership or access';
    END IF;
    IF (SELECT string_agg(attname::text, ',' ORDER BY attnum) FROM pg_attribute
        WHERE attrelid = 'maintenance_audit.audit_record'::regclass AND attnum > 0 AND NOT attisdropped)
       <> 'id,recorded_at,actor_principal_id,affected_principal_id,action,target_id,scope,customer_id,'
          || 'reason_code,outcome'
       OR (SELECT count(*) FROM pg_constraint
           WHERE conrelid = 'maintenance_audit.audit_record'::regclass AND contype = 'c' AND convalidated) <> 6 THEN
        RAISE EXCEPTION 'Unexpected audit table definition';
    END IF;
END $$;
COMMIT;
