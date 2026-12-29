package io.github.halimdakir.maintenance.customerstatus;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** Runs test code at chosen moments on a real connection of the application login. */
class HookedSource extends DelegatingDataSource {

    final CompletableFuture<Connection> opened = new CompletableFuture<>();

    HookedSource(DataSource source) {
        super(source);
    }

    void beforeCommit() throws Exception {
    }

    String sql(String original) {
        return original;
    }

    @Override
    public Connection getConnection() throws SQLException {
        var connection = super.getConnection();
        opened.complete(connection);
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("commit")) {
                        beforeCommit();
                    }
                    if (method.getName().equals("prepareStatement")) {
                        arguments[0] = sql((String) arguments[0]);
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }
}
