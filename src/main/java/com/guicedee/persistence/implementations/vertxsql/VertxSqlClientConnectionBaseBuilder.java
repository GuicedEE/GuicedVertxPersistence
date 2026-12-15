package com.guicedee.persistence.implementations.vertxsql;

import com.guicedee.persistence.CleanVertxConnectionBaseInfo;
import com.guicedee.persistence.ConnectionBaseInfo;
import com.guicedee.persistence.ConnectionBaseInfoFactory;
import com.guicedee.persistence.IPropertiesConnectionInfoReader;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;

import java.util.Properties;

/**
 * Reads Vertx SQL client properties from persistence.xml and configures the connection accordingly.
 * This implementation supports both standard JPA properties and Vertx-specific properties.
 */
public class VertxSqlClientConnectionBaseBuilder
        implements IPropertiesConnectionInfoReader<VertxSqlClientConnectionBaseBuilder> {
    private static final String VERTX_SQL = "vertx.sql.";
    private static final String HIBERNATE_VERTX = "hibernate.vertx.";
    private static final String MYSQL = "mysql";

    /**
     * Populates connection info from persistence properties and returns a database-specific
     * {@link ConnectionBaseInfo} implementation when possible.
     *
     * @param unit the persistence unit descriptor
     * @param filteredProperties the properties scoped to the unit
     * @param cbi the connection info to populate
     * @return a populated, possibly database-specific, connection info instance
     */
    @Override
    public ConnectionBaseInfo populateConnectionBaseInfo(
            PersistenceUnitDescriptor unit, Properties filteredProperties, ConnectionBaseInfo cbi) {
        for (String property : filteredProperties.stringPropertyNames()) {
            applyProperty(cbi, property, filteredProperties.getProperty(property));
        }
        var specific = ConnectionBaseInfoFactory.createConnectionBaseInfo(determineDatabaseType(cbi));
        copyProperties(cbi, specific);
        return specific;
    }

    private void applyProperty(ConnectionBaseInfo info, String property, String value) {
        switch (property) {
            case "jakarta.persistence.jdbc.url", "javax.persistence.jdbc.url", "hibernate.connection.url" -> {
                info.setUrl(value);
                if (info.getServerName() == null || info.getPort() == null || info.getDatabaseName() == null) {
                    parseJdbcUrl(value, info);
                }
            }
            case "jakarta.persistence.jdbc.user", "javax.persistence.jdbc.user", "hibernate.connection.user" ->
                    info.setUsername(value);
            case "jakarta.persistence.jdbc.password", "javax.persistence.jdbc.password", "hibernate.connection.password" ->
                    info.setPassword(value);
            case "jakarta.persistence.jdbc.driver", "javax.persistence.jdbc.driver", "hibernate.connection.driver_class" ->
                    info.setDriverClass(value);
            case VERTX_SQL + "host", HIBERNATE_VERTX + "host" -> info.setServerName(value);
            case VERTX_SQL + "port", HIBERNATE_VERTX + "port" -> info.setPort(value);
            case VERTX_SQL + "database", HIBERNATE_VERTX + "database" -> info.setDatabaseName(value);
            case VERTX_SQL + "pool.max-size", HIBERNATE_VERTX + "pool.max-size", "hibernate.hikari.maximumPoolSize" ->
                    parseInteger(value, info::setMaxPoolSize);
            case VERTX_SQL + "pool.min-size", HIBERNATE_VERTX + "pool.min-size", "hibernate.hikari.minimumIdle" ->
                    parseInteger(value, info::setMinPoolSize);
            case VERTX_SQL + "pool.idle-timeout", HIBERNATE_VERTX + "pool.idle-timeout", "hibernate.hikari.idleTimeout" ->
                    parseInteger(value, time -> info.setMaxIdleTime(timeoutInSeconds(time)));
            case VERTX_SQL + "pool.max-lifetime", HIBERNATE_VERTX + "pool.max-lifetime", "hibernate.hikari.maxLifetime" ->
                    parseInteger(value, time -> info.setMaxLifeTime(timeoutInSeconds(time)));
            case VERTX_SQL + "pool.connection-timeout", HIBERNATE_VERTX + "pool.connection-timeout",
                    "hibernate.hikari.connectionTimeout" ->
                    parseInteger(value, time -> info.setAcquisitionTimeout(timeoutInSeconds(time)));
            case VERTX_SQL + "transaction-isolation", HIBERNATE_VERTX + "transaction-isolation",
                    "hibernate.connection.isolation" -> info.setTransactionIsolation(value);
            case VERTX_SQL + "test-query", HIBERNATE_VERTX + "test-query", "hibernate.hikari.connectionTestQuery" ->
                    info.setTestQuery(value);
            default -> {
                if (property.startsWith(VERTX_SQL)) {
                    info.getCustomProperties().put(property.substring(VERTX_SQL.length()), value);
                } else if (property.startsWith(HIBERNATE_VERTX)) {
                    info.getCustomProperties().put(property.substring(HIBERNATE_VERTX.length()), value);
                }
            }
        }
    }

    private static void parseInteger(String value, java.util.function.IntConsumer setter) {
        try {
            setter.accept(Integer.parseInt(value));
        } catch (NumberFormatException ignored) {
            // Keep the configured default for malformed numeric values.
        }
    }

    private static int timeoutInSeconds(int timeout) {
        return timeout > 1000 ? timeout / 1000 : timeout;
    }

    /**
     * Determines the database type from the driver class or URL.
     *
     * @param cbi The ConnectionBaseInfo containing driver and URL information
     * @return The database type (e.g., "postgresql", "mysql", "oracle", "sqlserver", "db2")
     */
    private String determineDatabaseType(ConnectionBaseInfo cbi) {
        // First check if the driver is set
        if (cbi.getDriver() != null) {
            return cbi.getDriver();
        }

        // Then check the driver class
        if (cbi.getDriverClass() != null) {
            String driverClass = cbi.getDriverClass().toLowerCase(java.util.Locale.ROOT);
            if (driverClass.contains("postgresql")) {
                return "postgresql";
            } else if (driverClass.contains(MYSQL) || driverClass.contains("mariadb")) {
                return MYSQL;
            } else if (driverClass.contains("oracle")) {
                return "oracle";
            } else if (driverClass.contains("sqlserver") || driverClass.contains("mssql")) {
                return "sqlserver";
            } else if (driverClass.contains("db2")) {
                return "db2";
            }
        }

        // Finally check the URL
        if (cbi.getUrl() != null) {
            return ConnectionBaseInfoFactory.createConnectionBaseInfoFromJdbcUrl(cbi.getUrl())
                    .getDriver();
        }

        // If we can't determine the database type, return null
        return null;
    }

    /**
     * Creates a new CleanVertxConnectionBaseInfo with the same properties as the given ConnectionBaseInfo.
     * This method can be used to get a clean version of any ConnectionBaseInfo.
     *
     * @param cbi The original ConnectionBaseInfo
     * @return A new CleanVertxConnectionBaseInfo with the same properties
     */
    public CleanVertxConnectionBaseInfo toCleanVertxConnectionBaseInfo(ConnectionBaseInfo cbi) {
        CleanVertxConnectionBaseInfo cleanCbi = new CleanVertxConnectionBaseInfo();
        copyProperties(cbi, cleanCbi);
        return cleanCbi;
    }

    /**
     * Copies all properties from one ConnectionBaseInfo to another.
     *
     * @param source The source ConnectionBaseInfo
     * @param target The target ConnectionBaseInfo
     */
    private void copyProperties(ConnectionBaseInfo source, ConnectionBaseInfo target) {
        // Copy all properties
        target.setPersistenceUnitName(source.getPersistenceUnitName());
        target.setReactive(source.isReactive());
        target.setXa(source.isXa());
        target.setUrl(source.getUrl());
        target.setServerName(source.getServerName());
        target.setPort(source.getPort());
        target.setInstanceName(source.getInstanceName());
        target.setDriver(source.getDriver());
        target.setDriverClass(source.getDriverClass());
        target.setClassName(source.getClassName());
        target.setUsername(source.getUsername());
        target.setPassword(source.getPassword());
        target.setTransactionIsolation(source.getTransactionIsolation());
        target.setDatabaseName(source.getDatabaseName());
        target.setJndiName(source.getJndiName());
        target.setJdbcIdentifier(source.getJdbcIdentifier());

        // Copy numeric properties
        copyIfPresent(source.getMinPoolSize(), target::setMinPoolSize);
        copyIfPresent(source.getMaxPoolSize(), target::setMaxPoolSize);
        copyIfPresent(source.getMaxIdleTime(), target::setMaxIdleTime);
        copyIfPresent(source.getMaxLifeTime(), target::setMaxLifeTime);
        copyIfPresent(source.getPreparedStatementCacheSize(), target::setPreparedStatementCacheSize);
        copyIfPresent(source.getAcquireIncrement(), target::setAcquireIncrement);
        copyIfPresent(source.getAcquisitionInterval(), target::setAcquisitionInterval);
        copyIfPresent(source.getAcquisitionTimeout(), target::setAcquisitionTimeout);

        // Copy boolean properties
        copyIfPresent(source.getPrefill(), target::setPrefill);
        copyIfPresent(source.getUseStrictMin(), target::setUseStrictMin);
        copyIfPresent(source.getAllowLocalTransactions(), target::setAllowLocalTransactions);
        copyIfPresent(source.getApplyTransactionTimeout(), target::setApplyTransactionTimeout);
        copyIfPresent(source.getAutomaticEnlistingEnabled(), target::setAutomaticEnlistingEnabled);
        copyIfPresent(source.getEnableJdbc4ConnectionTest(), target::setEnableJdbc4ConnectionTest);
        copyIfPresent(source.getIgnoreRecoveryFailures(), target::setIgnoreRecoveryFailures);
        copyIfPresent(source.getShareTransactionConnections(), target::setShareTransactionConnections);

        // Copy test query
        target.setTestQuery(source.getTestQuery());

        // Copy server instance name property
        target.setServerInstanceNameProperty(source.getServerInstanceNameProperty());

        // Copy default connection flag
        target.setDefaultConnection(source.isDefaultConnection());

        // Copy custom properties
        target.getCustomProperties().putAll(source.getCustomProperties());
    }

    private static <T> void copyIfPresent(T value, java.util.function.Consumer<T> setter) {
        if (value != null) setter.accept(value);
    }

    private void parseJdbcUrl(String jdbcUrl, ConnectionBaseInfo info) {
        if (jdbcUrl == null || jdbcUrl.isEmpty()) return;
        try {
            String address = jdbcUrl.startsWith("jdbc:") ? jdbcUrl.substring(5) : jdbcUrl;
            int colon = address.indexOf(':');
            if (colon > 0) {
                info.setDriver(address.substring(0, colon));
                address = address.substring(colon + 1);
            }
            if (address.startsWith("//")) address = address.substring(2);

            int slash = address.indexOf('/');
            int semicolon = address.indexOf(';');
            int hostEnd = firstAddressSeparator(address.length(), slash, semicolon);
            parseHostAndPort(info, address.substring(0, hostEnd));
            parseDatabase(info, address, slash, semicolon);
        } catch (RuntimeException ignored) {
            // Keep the JDBC URL when its format cannot be parsed here.
        }
    }

    private static int firstAddressSeparator(int length, int slash, int semicolon) {
        if (slash > 0 && (semicolon < 0 || slash < semicolon)) return slash;
        return semicolon < 0 ? length : semicolon;
    }

    private static void parseHostAndPort(ConnectionBaseInfo info, String hostPort) {
        int port = hostPort.indexOf(':');
        if (info.getServerName() == null) info.setServerName(port > 0 ? hostPort.substring(0, port) : hostPort);
        if (port > 0 && info.getPort() == null) info.setPort(hostPort.substring(port + 1));
    }

    private static void parseDatabase(ConnectionBaseInfo info, String address, int slash, int semicolon) {
        if (info.getDatabaseName() != null) return;
        if (slash > 0 && slash < address.length() - 1) {
            String database = address.substring(slash + 1);
            int query = database.indexOf('?');
            if (query > 0) database = database.substring(0, query);
            if (!database.isEmpty()) info.setDatabaseName(database);
        } else if (semicolon > 0) {
            for (String property : address.substring(semicolon + 1).split(";")) {
                String[] pair = property.split("=", 2);
                if (pair.length == 2 && pair[0].trim().equalsIgnoreCase("databaseName")) {
                    info.setDatabaseName(pair[1].trim());
                    return;
                }
            }
        }
    }

    @Override
    public Integer sortOrder() {
        return Integer.MAX_VALUE - 500;
    }
}
