package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.postgresql.util.PSQLException;

/** The first session keeps its transaction open. The second must wait for it. */
final class TwoSessions implements AutoCloseable {

    final Connection first;
    final Connection second;
    private final MaintenancePostgres database;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    TwoSessions(MaintenancePostgres database, Connection first, Connection second) throws SQLException {
        this.database = database;
        this.first = first;
        this.second = second;
        first.setAutoCommit(false);
    }

    Future<Integer> startSecond(Callable<Integer> action) throws Exception {
        var task = executor.submit(action);
        assertTrue(waitsFor(database, second, first, task), "the second session should wait");
        return task;
    }

    static PSQLException refusal(Future<?> task) {
        var failure = assertThrows(ExecutionException.class, () -> task.get(10, TimeUnit.SECONDS));
        return assertInstanceOf(PSQLException.class, failure.getCause());
    }

    @Override
    public void close() throws SQLException {
        // Closing the first session releases its locks, so a waiting task can always end.
        try (executor; second; first) {
            // Closes in reverse order, also after a failed assertion.
        }
    }
}
