package com.guicedee.persistence.test;

import com.guicedee.persistence.VertxConnectionBaseInfo;
import com.guicedee.persistence.implementations.oracle.OracleConnectionBaseInfo;
import com.guicedee.persistence.implementations.postgres.PostgresConnectionBaseInfo;
import com.guicedee.persistence.implementations.sqlserver.SqlServerConnectionBaseInfo;
import com.guicedee.persistence.implementations.vertxsql.VertxSqlClientConnectionBaseBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class VertxSqlClientConnectionBaseBuilderTest {
    private final VertxSqlClientConnectionBaseBuilder builder = new VertxSqlClientConnectionBaseBuilder();

    @Test
    void copiesPoolSizesAndConvertsOnlyTimeoutsAboveOneThousand() {
        var properties = new Properties();
        properties.setProperty("vertx.sql.pool.min-size", "2");
        properties.setProperty("hibernate.vertx.pool.max-size", "12");
        properties.setProperty("vertx.sql.pool.idle-timeout", "1000");
        properties.setProperty("hibernate.vertx.pool.max-lifetime", "1000");
        properties.setProperty("hibernate.hikari.connectionTimeout", "1000");

        var seconds = builder.populateConnectionBaseInfo(null, properties, new VertxConnectionBaseInfo());
        assertEquals(2, seconds.getMinPoolSize());
        assertEquals(12, seconds.getMaxPoolSize());
        assertEquals(1000, seconds.getMaxIdleTime());
        assertEquals(1000, seconds.getMaxLifeTime());
        assertEquals(1000, seconds.getAcquisitionTimeout());

        properties.setProperty("vertx.sql.pool.idle-timeout", "1001");
        properties.setProperty("hibernate.vertx.pool.max-lifetime", "1001");
        properties.setProperty("hibernate.hikari.connectionTimeout", "1001");

        var milliseconds = builder.populateConnectionBaseInfo(null, properties, new VertxConnectionBaseInfo());
        assertEquals(1, milliseconds.getMaxIdleTime());
        assertEquals(1, milliseconds.getMaxLifeTime());
        assertEquals(1, milliseconds.getAcquisitionTimeout());
    }

    @Test
    void ignoresMalformedAndOutOfRangePoolNumbersAndRetainsExistingValues() {
        var input = new VertxConnectionBaseInfo();
        input.setMinPoolSize(3).setMaxPoolSize(8).setMaxIdleTime(34).setMaxLifeTime(56).setAcquisitionTimeout(78);
        var properties = new Properties();
        properties.setProperty("hibernate.hikari.minimumIdle", "2147483648");
        properties.setProperty("hibernate.hikari.maximumPoolSize", "large");
        properties.setProperty("hibernate.hikari.idleTimeout", "");
        properties.setProperty("hibernate.hikari.maxLifetime", "2.5");
        properties.setProperty("vertx.sql.pool.connection-timeout", "10s");

        var result = builder.populateConnectionBaseInfo(null, properties, input);

        assertEquals(3, result.getMinPoolSize());
        assertEquals(8, result.getMaxPoolSize());
        assertEquals(34, result.getMaxIdleTime());
        assertEquals(56, result.getMaxLifeTime());
        assertEquals(78, result.getAcquisitionTimeout());
    }

    @Test
    void usesPostgresUrlToFillMissingEndpointFields() {
        var input = new VertxConnectionBaseInfo();
        input.setServerName("configured.example.test");
        var properties = new Properties();
        var jdbcUrl = "jdbc:postgresql://url.example.test:5544/inventory?sslmode=require";
        properties.setProperty("jakarta.persistence.jdbc.url", jdbcUrl);
        properties.setProperty("jakarta.persistence.jdbc.user", "app");
        properties.setProperty("hibernate.vertx.test-query", "SELECT 1");
        properties.setProperty("hibernate.connection.isolation", "READ_COMMITTED");
        properties.setProperty("vertx.sql.sslmode", "require");
        properties.setProperty("hibernate.vertx.application_name", "inventory");
        properties.setProperty("hibernate.show_sql", "true");

        var result = assertInstanceOf(PostgresConnectionBaseInfo.class,
                builder.populateConnectionBaseInfo(null, properties, input));

        assertEquals(jdbcUrl, result.getJdbcUrl());
        assertEquals("configured.example.test", result.getServerName());
        assertEquals("5544", result.getPort());
        assertEquals("inventory", result.getDatabaseName());
        assertEquals("app", result.getUsername());
        assertEquals("SELECT 1", result.getTestQuery());
        assertEquals("READ_COMMITTED", result.getTransactionIsolation());
        assertEquals(Map.of("sslmode", "require", "application_name", "inventory"), result.getCustomProperties());
    }

    @Test
    void readsSemicolonDelimitedSqlServerDatabaseWithoutAnExplicitPort() {
        var properties = new Properties();
        var jdbcUrl = "jdbc:sqlserver://sql.example.test;encrypt=true;unused;databaseName = catalog ";
        properties.setProperty("javax.persistence.jdbc.url", jdbcUrl);

        var result = assertInstanceOf(SqlServerConnectionBaseInfo.class,
                builder.populateConnectionBaseInfo(null, properties, new VertxConnectionBaseInfo()));

        assertEquals("sql.example.test", result.getServerName());
        assertEquals("catalog", result.getDatabaseName());
        assertEquals(jdbcUrl, result.getJdbcUrl());
    }

    @Test
    void selectsOracleFromDriverClassAndKeepsACompleteConfiguredEndpoint() {
        var input = new VertxConnectionBaseInfo();
        input.setServerName("configured.example.test").setPort("1522").setDatabaseName("inventory");
        var properties = new Properties();
        var jdbcUrl = "jdbc:oracle:thin:@//url.example.test:1521/old-inventory";
        properties.setProperty("hibernate.connection.url", jdbcUrl);
        properties.setProperty("hibernate.connection.driver_class", "oracle.jdbc.OracleDriver");
        properties.setProperty("hibernate.connection.password", "fixture-password");

        var result = assertInstanceOf(OracleConnectionBaseInfo.class,
                builder.populateConnectionBaseInfo(null, properties, input));

        assertEquals("configured.example.test", result.getServerName());
        assertEquals("1522", result.getPort());
        assertEquals("inventory", result.getDatabaseName());
        assertEquals("fixture-password", result.getPassword());
        assertEquals(jdbcUrl, result.getJdbcUrl());
    }
}
