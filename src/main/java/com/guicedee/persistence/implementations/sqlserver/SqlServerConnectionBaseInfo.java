package com.guicedee.persistence.implementations.sqlserver;

import com.guicedee.vertx.spi.VertXPreStartup;
import com.guicedee.persistence.ConnectionBaseInfo;
import io.vertx.mssqlclient.MSSQLBuilder;
import io.vertx.mssqlclient.MSSQLConnectOptions;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.SqlClient;
import lombok.extern.log4j.Log4j2;

/**
 * A specialized ConnectionBaseInfo implementation for Microsoft SQL Server.
 * This class provides SQL Server-specific configuration options for Vertx SQL client.
 */
@Log4j2
public class SqlServerConnectionBaseInfo extends ConnectionBaseInfo {

    private boolean trustServerCertificate;

    /**
     * Gets whether to trust the server certificate.
     *
     * @return True if the server certificate should be trusted, false otherwise
     */
    public boolean isTrustServerCertificate() {
        return trustServerCertificate;
    }

    /**
     * Sets whether to trust the server certificate.
     *
     * @param trustServerCertificate True to trust the server certificate, false otherwise
     * @return This instance
     */
    public SqlServerConnectionBaseInfo setTrustServerCertificate(boolean trustServerCertificate) {
        this.trustServerCertificate = trustServerCertificate;
        return this;
    }

    /**
     * Creates a new SqlServerConnectionBaseInfo instance.
     */
    public SqlServerConnectionBaseInfo() {
        super();
        setDriver("sqlserver");
    }

    @Override
    public SqlClient toPooledDatasource() {
        try {
            return MSSQLBuilder.pool()
                    .with(createPoolOptions())
                    .connectingTo(createConnectOptions())
                    .using(VertXPreStartup.getVertx())
                    .build();
        } catch (RuntimeException failure) {
            log.error("Error creating SQL Server SQL client", failure);
            return null;
        }
    }

    private MSSQLConnectOptions createConnectOptions() {
        String url = getUrl();
        // DatabaseModule supplies the resolved fields for JDBC URLs.
        MSSQLConnectOptions options = url != null && !url.isEmpty() && !url.startsWith("jdbc:")
                ? MSSQLConnectOptions.fromUri(url)
                : new MSSQLConnectOptions();
        if (getServerName() != null) options.setHost(getServerName());
        options.setPort(getPort() == null ? 1433 : Integer.parseInt(getPort()));
        if (getDatabaseName() != null) options.setDatabase(getDatabaseName());
        if (getUsername() != null) options.setUser(getUsername());
        if (getPassword() != null) options.setPassword(getPassword());

        if (isTrustServerCertificate() || getCustomProperties().containsKey("trustServerCertificate")
                || url != null && url.contains("trustServerCertificate=true")) {
            options.setSsl(true);
            var sslOptions = options.getSslOptions();
            if (sslOptions == null) {
                options.setSslOptions(new io.vertx.core.net.ClientSSLOptions().setTrustAll(true));
            } else {
                sslOptions.setTrustAll(true);
            }
        }
        return options;
    }

    private PoolOptions createPoolOptions() {
        var options = new PoolOptions();
        if (getMaxPoolSize() != null) options.setMaxSize(getMaxPoolSize());
        if (getAcquireIncrement() != null) options.setMaxWaitQueueSize(getAcquireIncrement());
        if (getMaxLifeTime() != null) {
            options.setMaxLifetime(getMaxLifeTime()).setMaxLifetimeUnit(java.util.concurrent.TimeUnit.SECONDS);
        }
        return options;
    }
}
