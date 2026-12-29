package io.github.halimdakir.maintenance.customerstatus;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** A disposable PostgreSQL with the real roles. Data stays in memory and passwords are random. */
final class MaintenancePostgres implements AutoCloseable {

    static final String LATEST = "11";

    /** postgres:18.7-trixie, the image used by infra/postgres/compose.yaml. */
    private static final DockerImageName IMAGE = DockerImageName.parse(
            "postgres@sha256:5bf055c7e002b432aea71501b03b09c53097f68e4456a87529efb48637fae579");
    private static final int PORT = 5432;
    private static final Path INFRASTRUCTURE =
            Path.of(System.getProperty("basedir", ".")).resolve("../../infra/postgres").toAbsolutePath().normalize();

    private static MaintenancePostgres shared;

    private final PostgreSQLContainer container;
    private final String migrationPassword = randomPassword();
    private final String runtimePassword = randomPassword();

    private MaintenancePostgres() {
        var bootstrapPassword = randomPassword();
        container = new PostgreSQLContainer(IMAGE)
                .withDatabaseName("maintenance")
                .withUsername("maintenance_bootstrap")
                .withPassword(bootstrapPassword)
                .withEnv("PGPASSWORD", bootstrapPassword)
                .withEnv("POSTGRES_INITDB_ARGS", "--auth-host=scram-sha-256 --auth-local=scram-sha-256")
                .withTmpFs(Map.of("/var/lib/postgresql", "rw"))
                .withCopyFileToContainer(script("01-bootstrap.sql"), "/docker-entrypoint-initdb.d/01-bootstrap.sql")
                .withCopyFileToContainer(script("provision-extensions.sql"), "/work/provision-extensions.sql")
                .withCopyFileToContainer(script("provision-audit.sql"), "/work/provision-audit.sql")
                // Random port on loopback only. The default would listen on every interface.
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIp("127.0.0.1"), new ExposedPort(PORT))));
    }

    /** Roles and schema only: no extension and no migration. */
    static MaintenancePostgres start() throws SQLException {
        var database = new MaintenancePostgres();
        try {
            database.container.start();
            try (var connection = database.bootstrapConnection();
                 var statement = connection.createStatement()) {
                statement.execute("ALTER ROLE maintenance_migration PASSWORD '" + database.migrationPassword + "'");
                statement.execute("ALTER ROLE maintenance_runtime PASSWORD '" + database.runtimePassword + "'");
            }
            return database;
        } catch (SQLException | RuntimeException failure) {
            database.close();
            throw failure;
        }
    }

    /** One fully migrated database for all constraint tests. Testcontainers removes it at the end. */
    static synchronized MaintenancePostgres shared() throws Exception {
        if (shared == null) {
            var database = start();
            try {
                database.provisionExtensions();
                database.flyway(LATEST).migrate();
                database.provisionAudit();
            } catch (Exception failure) {
                database.close();
                throw failure;
            }
            shared = database;
        }
        return shared;
    }

    void provisionExtensions() throws Exception {
        runAsBootstrap("provision-extensions.sql");
    }

    void provisionAudit() throws Exception {
        runAsBootstrap("provision-audit.sql");
    }

    /** Runs the real script with psql, as the bootstrap login. */
    private void runAsBootstrap(String script) throws Exception {
        var result = container.execInContainer("psql", "-X", "-w", "-q", "-h", "127.0.0.1",
                "-U", "maintenance_bootstrap", "-d", "maintenance", "-v", "ON_ERROR_STOP=1",
                "-f", "/work/" + script);
        if (result.getExitCode() != 0) {
            throw new IllegalStateException(script + " failed: " + result.getStderr());
        }
    }

    /** Superuser access, for setup and for reading what no other role may read. */
    Connection bootstrapConnection() throws SQLException {
        return container.createConnection("");
    }

    Flyway flyway(String version) {
        return flyway(owner(), version);
    }

    static Flyway flyway(DataSource dataSource, String version) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("maintenance")
                .createSchemas(false)
                .locations("classpath:db/migration")
                .target(version)
                .load();
    }

    /** The migration login as it connects, before it activates the owner role. */
    DataSource migrationLogin() {
        return configure(new PGSimpleDataSource(), "maintenance_migration", migrationPassword);
    }

    /** The login the API uses. */
    DataSource runtime() {
        return configure(new PGSimpleDataSource(), "maintenance_runtime", runtimePassword);
    }

    /** The migration login, activating the owner role on every connection. */
    DataSource owner() {
        return configure(new PGSimpleDataSource() {
            @Override
            public Connection getConnection(String user, String password) throws SQLException {
                Connection connection = super.getConnection(user, password);
                try (var statement = connection.createStatement()) {
                    statement.execute("SET ROLE maintenance_owner");
                    return connection;
                } catch (SQLException failure) {
                    connection.close();
                    throw failure;
                }
            }
        }, "maintenance_migration", migrationPassword);
    }

    /** Adds one row with a new ID and commits it. */
    UUID insert(String table, Map<String, Object> row) throws SQLException {
        try (var connection = owner().getConnection()) {
            return insert(connection, table, row);
        }
    }

    /** Table and column names come only from the tests. */
    static UUID insert(Connection connection, String table, Map<String, Object> row) throws SQLException {
        var id = UUID.randomUUID();
        var complete = new LinkedHashMap<String, Object>(row);
        complete.put("id", id);
        String sql = "INSERT INTO maintenance." + table + " (" + String.join(", ", complete.keySet()) + ") VALUES ("
                + String.join(", ", Collections.nCopies(complete.size(), "?")) + ")";
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, complete.values().toArray());
            statement.executeUpdate();
        }
        return id;
    }

    /** Runs one statement and commits it. */
    void execute(String sql, Object... values) throws SQLException {
        try (var connection = owner().getConnection(); var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            statement.executeUpdate();
        }
    }

    /** First column of every row, as text. */
    List<String> query(String sql, Object... values) throws SQLException {
        try (var connection = owner().getConnection()) {
            return query(connection, sql, values);
        }
    }

    static List<String> query(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<String>();
                while (rows.next()) {
                    result.add(rows.getString(1));
                }
                return result;
            }
        }
    }

    @Override
    public void close() {
        container.stop();
    }

    /** Sends text without a type, so PostgreSQL also accepts it for enum columns. */
    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof String text) {
                statement.setObject(i + 1, text, Types.OTHER);
            } else {
                statement.setObject(i + 1, values[i]);
            }
        }
    }

    private DataSource configure(PGSimpleDataSource source, String user, String password) {
        source.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(PORT) + "/maintenance");
        source.setUser(user);
        source.setPassword(password);
        return source;
    }

    private static MountableFile script(String name) {
        return MountableFile.forHostPath(INFRASTRUCTURE.resolve(name), 0644);
    }

    private static String randomPassword() {
        var bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
