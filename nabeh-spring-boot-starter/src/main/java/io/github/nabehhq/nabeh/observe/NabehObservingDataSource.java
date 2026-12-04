package io.github.nabehhq.nabeh.observe;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Opens a {@code jdbc.query} observation around statement execution on the reader pool, with no statement text. The
 * span is a child of whichever stage is current ({@code EXECUTE} or {@code EXPLAIN}).
 */
public final class NabehObservingDataSource extends DelegatingDataSource {

    private final ObjectProvider<ObservationRegistry> observations;

    public NabehObservingDataSource(DataSource target, ObjectProvider<ObservationRegistry> observations) {
        super(target);
        this.observations = observations;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrapConnection(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrapConnection(super.getConnection(username, password));
    }

    /**
     * Spring bean destroyMethod callback. Closes the underlying data source pool when the application context shuts
     * down. This method is not part of {@link DataSource} or {@link DelegatingDataSource}; it is invoked by
     * {@code destroyMethod = "close"} declared in {@code NabehDatasourceConfiguration}.
     */
    public void close() {
        DataSource target = obtainTargetDataSource();
        if (target instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ex) {
                // The pool's own close is best-effort at shutdown.
            }
        }
    }

    private Connection wrapConnection(Connection connection) {
        return (Connection) Proxy.newProxyInstance(connection.getClass().getClassLoader(),
                new Class<?>[] { Connection.class }, new ConnectionHandler(connection, observations));
    }

    private static final class ConnectionHandler implements InvocationHandler {
        private final Connection delegate;
        private final ObjectProvider<ObservationRegistry> observations;

        ConnectionHandler(Connection delegate, ObjectProvider<ObservationRegistry> observations) {
            this.delegate = delegate;
            this.observations = observations;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("unwrap".equals(method.getName()) && args != null && args.length == 1
                    && args[0] instanceof Class<?> type && type.isInstance(delegate)) {
                return delegate;
            }
            if ("isWrapperFor".equals(method.getName()) && args != null && args.length == 1
                    && args[0] instanceof Class<?> type) {
                return type.isInstance(delegate) || type.isInstance(proxy);
            }
            Object result = proceed(delegate, method, args);
            if (result instanceof Statement statement) {
                return wrapStatement(statement);
            }
            return result;
        }

        private Statement wrapStatement(Statement statement) {
            Class<?>[] interfaces = interfacesOf(statement.getClass());
            if (interfaces.length == 0) {
                interfaces = new Class<?>[] { Statement.class };
            }
            return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), interfaces,
                    new StatementHandler(statement, observations));
        }
    }

    private static final class StatementHandler implements InvocationHandler {
        private final Statement delegate;
        private final ObjectProvider<ObservationRegistry> observations;

        StatementHandler(Statement delegate, ObjectProvider<ObservationRegistry> observations) {
            this.delegate = delegate;
            this.observations = observations;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (!method.getName().startsWith("execute")) {
                return proceed(delegate, method, args);
            }
            ObservationRegistry registry = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
            Observation observation = Observation.createNotStarted(NabehObservationKeys.JDBC, registry).start();
            try (Observation.Scope ignored = observation.openScope()) {
                return proceed(delegate, method, args);
            } catch (Throwable error) {
                observation.error(error);
                throw error;
            } finally {
                observation.stop();
            }
        }
    }

    private static Class<?>[] interfacesOf(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<>();
        collect(type, found);
        found.removeIf(iface -> !iface.isInterface());
        return found.toArray(Class<?>[]::new);
    }

    private static void collect(Class<?> type, Set<Class<?>> found) {
        if (type == null || type == Object.class) {
            return;
        }
        for (Class<?> iface : type.getInterfaces()) {
            if (found.add(iface)) {
                collect(iface, found);
            }
        }
        collect(type.getSuperclass(), found);
    }

    private static Object proceed(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return obtainTargetDataSource().getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        obtainTargetDataSource().setLogWriter(out);
    }
}
