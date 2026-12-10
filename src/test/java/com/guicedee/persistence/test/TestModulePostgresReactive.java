package com.guicedee.persistence.test;

import com.guicedee.persistence.ConnectionBaseInfo;
import com.guicedee.client.Environment;
import com.guicedee.persistence.implementations.postgres.PostgresConnectionBaseInfo;
import org.hibernate.jpa.boot.internal.ParsedPersistenceXmlDescriptor;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;

import java.util.Properties;

/**
 * A test module that uses PostgreSQL testcontainer with reactive mode enabled.
 * This module is used to test the reactive PostgreSQL integration with Vertx.
 */
public class TestModulePostgresReactive extends TestModulePostgres {
    /** Vendor specific fixtures that do not use PostgreSQL switch this unit off with {@code -Dpostgres.skip=true}. */
    @Override
    public boolean enabled() {
        return !Boolean.getBoolean("postgres.skip");
    }

    /** Extra, non-string persistence properties a fixture wants for the next cycle (for example a caller pool). */
    static volatile java.util.Map<Object, Object> extraPersistenceProperties = java.util.Map.of();

    @Override
    protected void configurePersistenceUnitProperties(PersistenceUnitDescriptor pu, Properties jdbcProperties) {
        super.configurePersistenceUnitProperties(pu, jdbcProperties);
        jdbcProperties.putAll(extraPersistenceProperties);
    }

    @Override
    protected String getPersistenceUnitName() {
        return "testPostgresReactive";
    }

    @Override
    protected ConnectionBaseInfo getConnectionBaseInfo(PersistenceUnitDescriptor unit, Properties filteredProperties) {
        PostgresConnectionBaseInfo connectionInfo =
                (PostgresConnectionBaseInfo) super.getConnectionBaseInfo(unit, filteredProperties);
        // Set reactive to true to test the reactive functionality
        connectionInfo.setReactive(true);
        connectionInfo.setUsername(Environment.getSystemPropertyOrEnvironment("postgres.user", connectionInfo.getUsername()));
        connectionInfo.setPassword(Environment.getSystemPropertyOrEnvironment("postgres.password", connectionInfo.getPassword()));
        return connectionInfo;
    }

    @Override
    protected String getJndiMapping() {
        return "jdbc/testPostgresReactive";
    }
}
