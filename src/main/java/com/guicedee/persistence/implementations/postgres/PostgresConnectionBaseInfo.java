package com.guicedee.persistence.implementations.postgres;

import com.guicedee.vertx.spi.VertXPreStartup;
import com.guicedee.persistence.CleanVertxConnectionBaseInfo;
import io.vertx.core.Vertx;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlClient;
import lombok.extern.log4j.Log4j2;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A specialized ConnectionBaseInfo implementation for PostgreSQL.
 * This class provides PostgreSQL-specific configuration options for Vertx SQL client.
 */
@Log4j2
public class PostgresConnectionBaseInfo extends CleanVertxConnectionBaseInfo {

    /**
     * Creates a new PostgresConnectionBaseInfo instance.
     */
    public PostgresConnectionBaseInfo() {
        super();
        setDriver("postgresql");
    }

    /**
     * Creates a new PostgresConnectionBaseInfo instance with the specified XA mode.
     *
     * @param xa Whether this is an XA connection
     */
    public PostgresConnectionBaseInfo(boolean xa) {
        super(xa);
        setDriver("postgresql");
    }

    /**
     * Reads the configured JDBC URL using the PostgreSQL driver's URI parser.
     *
     * @return connection options, including URL-specified port, database and SSL mode
     */
    protected PgConnectOptions createConnectOptions() {
        String url = getUrl();
        if (url == null || url.isEmpty()) return new PgConnectOptions();
        return PgConnectOptions.fromUri(url.startsWith("jdbc:") ? url.substring(5) : url);
    }

    @Override
    public SqlClient toPooledDatasource() {
        try {
            Vertx vertx = VertXPreStartup.getVertx();
            log.debug("Creating PostgreSQL pool for persistence unit '{}'", getPersistenceUnitName());
            return Pool.pool(vertx, configureConnectOptions(), createPoolOptions());
        } catch (RuntimeException failure) {
            log.error("Error creating PostgreSQL SQL client", failure);
            return null;
        }
    }

    private PgConnectOptions configureConnectOptions() {
        PgConnectOptions options = createConnectOptions();
        options.setReconnectAttempts(30);
        options.setReconnectInterval(1500);
        options.setCachePreparedStatements(true);
        apply(getServerName(), "host", options::setHost);
        apply(getPort(), "port", port -> options.setPort(Integer.parseInt(port)));
        apply(getDatabaseName(), "database", options::setDatabase);
        apply(getUsername(), "user", options::setUser);
        apply(getPassword(), "password", options::setPassword);
        return options;
    }

    private PoolOptions createPoolOptions() {
        var options = new PoolOptions();
        apply(getMaxPoolSize(), "max pool size", options::setMaxSize);
        Integer lifetime = getMaxLifeTime();
        if (lifetime != null && lifetime > 0) {
            options.setIdleTimeout(lifetime).setIdleTimeoutUnit(TimeUnit.SECONDS);
        }
        String name = getPersistenceUnitName();
        return options.setShared(true).setName(name == null || name.isBlank() ? "DefaultPersistenceUnit" : name);
    }

    private static <T> void apply(T value, String property, Consumer<T> setter) {
        if (value == null) return;
        try {
            setter.accept(value);
        } catch (RuntimeException failure) {
            log.error("Error setting {} for PostgreSQL connection", property, failure);
        }
    }
}
