package io.github.halimdakir.maintenance.customerstatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.PGConnection;
import org.postgresql.util.PSQLException;

/** Checks that PostgreSQL refuses a change because of one named rule. */
final class Refusals {

    static final String DUPLICATE = "23505";
    static final String MISSING_PARENT = "23503";
    static final String CHECK = "23514";
    static final String OVERLAP = "23P01";

    private Refusals() {
    }

    static void assertRefused(String state, String constraint, Executable action) {
        assertRule(state, constraint, assertThrows(PSQLException.class, action));
    }

    /** Two sessions insert conflicting rows. The second waits for the first commit and is then refused. */
    static void assertSecondInsertRefused(MaintenancePostgres database, String table, Map<String, Object> firstRow,
                                          Map<String, Object> secondRow, String state, String constraint)
            throws Exception {
        try (var executor = Executors.newSingleThreadExecutor();
             var first = database.owner().getConnection();
             var second = database.owner().getConnection()) {
            first.setAutoCommit(false);
            MaintenancePostgres.insert(first, table, firstRow);
            var waiting = executor.submit(() -> MaintenancePostgres.insert(second, table, secondRow));

            assertTrue(waitsFor(database, second, first, waiting), "the second session should wait");

            first.commit();
            var failure = assertThrows(ExecutionException.class, () -> waiting.get(10, TimeUnit.SECONDS));
            assertRule(state, constraint, assertInstanceOf(PSQLException.class, failure.getCause()));
        }
    }

    private static void assertRule(String state, String constraint, PSQLException failure) {
        assertEquals(state, failure.getSQLState(), failure.getMessage());
        assertEquals(constraint, failure.getServerErrorMessage().getConstraint(), failure.getMessage());
    }

    /** True once PostgreSQL reports that waiter is blocked by holder. False if the task ends first. */
    private static boolean waitsFor(MaintenancePostgres database, Connection waiter, Connection holder, Future<?> task)
            throws SQLException, InterruptedException {
        int waiterId = waiter.unwrap(PGConnection.class).getBackendPID();
        int holderId = holder.unwrap(PGConnection.class).getBackendPID();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !task.isDone()) {
            if (database.query("SELECT (? = ANY (pg_blocking_pids(?)))::text", holderId, waiterId)
                    .equals(List.of("true"))) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }
}
