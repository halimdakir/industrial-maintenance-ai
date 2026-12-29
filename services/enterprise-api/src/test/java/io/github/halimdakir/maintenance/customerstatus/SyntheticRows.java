package io.github.halimdakir.maintenance.customerstatus;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Adds valid synthetic records. Every call uses new IDs, so tests can share one database. */
record SyntheticRows(MaintenancePostgres database) {

    static final OffsetDateTime JANUARY = OffsetDateTime.parse("2026-01-01T00:00Z");
    static final OffsetDateTime FEBRUARY = OffsetDateTime.parse("2026-02-01T00:00Z");
    static final OffsetDateTime MARCH = OffsetDateTime.parse("2026-03-01T00:00Z");
    static final OffsetDateTime APRIL = OffsetDateTime.parse("2026-04-01T00:00Z");

    static Map<String, Object> row(Object... namesAndValues) {
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            row.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return row;
    }

    /** A copy with one value changed. */
    static Map<String, Object> with(Map<String, Object> row, String column, Object value) {
        var copy = new LinkedHashMap<>(row);
        copy.put(column, value);
        return copy;
    }

    UUID person() throws SQLException {
        return database.insert("principal", row("status", "ACTIVE"));
    }

    /** A person with a platform mandate from January, with no end. */
    UUID mandateHolder() throws SQLException {
        var holder = person();
        database.insert("platform_mandate",
                row("principal_id", holder, "approved_by_principal_id", person(), "valid_from", JANUARY));
        return holder;
    }

    /** A person who may remove access at this customer from January, with no end. */
    UUID customerMandateHolder(UUID customer) throws SQLException {
        var holder = person();
        database.insert("customer_mandate", row("customer_id", customer, "principal_id", holder,
                "approved_by_principal_id", person(), "valid_from", JANUARY));
        return holder;
    }

    UUID customer(String name) throws SQLException {
        return database.insert("customer", row("customer_code", name + "-" + UUID.randomUUID()));
    }

    /** From January, with no end. */
    UUID membership(UUID person, UUID customer) throws SQLException {
        return database.insert("membership",
                row("principal_id", person, "customer_id", customer, "valid_from", JANUARY));
    }

    UUID site(UUID customer) throws SQLException {
        return database.insert("site", row("customer_id", customer));
    }

    UUID machine() throws SQLException {
        return database.insert("machine", row());
    }

    /** Places a new machine at the site from January, with no end. */
    UUID installation(UUID customer, UUID site) throws SQLException {
        return database.insert("installation", row("customer_id", customer, "site_id", site,
                "machine_id", machine(), "valid_from", JANUARY));
    }

    UUID request(UUID customer, UUID site, UUID installation) throws SQLException {
        return database.insert("service_request", row("customer_id", customer,
                "public_reference", "DI-" + UUID.randomUUID(), "site_id", site, "installation_id", installation));
    }

    /** A request on a new machine at a new site. */
    UUID request(UUID customer) throws SQLException {
        var site = site(customer);
        return request(customer, site, installation(customer, site));
    }

    /** A designated contact from January, with no end. */
    UUID contact(UUID customer, UUID request, UUID membership) throws SQLException {
        return database.insert("request_relationship", row("customer_id", customer, "service_request_id", request,
                "membership_id", membership, "kind", "DESIGNATED_CONTACT", "valid_from", JANUARY));
    }

    /** Adds an approval and returns a restricted grant that matches it, from this time until 2099. Not saved yet. */
    Map<String, Object> restrictedGrant(UUID customer, UUID request, UUID link, OffsetDateTime from)
            throws SQLException {
        return restrictedGrant(customer, request, link, from, OffsetDateTime.parse("2099-01-01T00:00Z"));
    }

    Map<String, Object> restrictedGrant(UUID customer, UUID request, UUID link, OffsetDateTime from,
                                        OffsetDateTime until) throws SQLException {
        var approval = database.insert("restricted_grant_approval", row("customer_id", customer,
                "service_request_id", request, "request_relationship_id", link, "applicant_principal_id", person(),
                "approver_principal_id", person(), "approved_at", JANUARY, "approved_from", from,
                "approved_until", until));
        return row("customer_id", customer, "service_request_id", request, "request_relationship_id", link,
                "approval_id", approval, "valid_from", from, "valid_until", until);
    }
}
