package com.guicedee.persistence.test;

import com.guicedee.persistence.ConnectionBaseInfo;
import com.guicedee.persistence.DatabaseModule;
import com.guicedee.persistence.implementations.oracle.OracleConnectionBaseInfo;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;

import java.util.Properties;

/**
 * A test module that uses Oracle testcontainer with reactive mode enabled.
 * This module is used to test the reactive Oracle integration with Vert.x.
 */
public class TestModuleOracleReactive extends DatabaseModule<TestModuleOracleReactive> {
    /** Extra, non-string persistence properties a fixture wants for the next cycle (for example a caller pool). */
    static volatile java.util.Map<Object, Object> extraPersistenceProperties = java.util.Map.of();

    @Override
    protected void configurePersistenceUnitProperties(PersistenceUnitDescriptor pu, Properties jdbcProperties) {
        super.configurePersistenceUnitProperties(pu, jdbcProperties);
        jdbcProperties.putAll(extraPersistenceProperties);
    }


    @Override
    public boolean enabled() {
        return System.getProperty("oracle.host") != null;
    }

    @Override
    protected String getPersistenceUnitName() {
        return "testOracleReactive";
    }

    @Override
    protected ConnectionBaseInfo getConnectionBaseInfo(PersistenceUnitDescriptor unit, Properties filteredProperties) {
        OracleConnectionBaseInfo connectionInfo = new OracleConnectionBaseInfo();
        connectionInfo.setServerName(System.getProperty("oracle.host", "localhost"));
        connectionInfo.setPort(System.getProperty("oracle.port", "1521"));
        connectionInfo.setDatabaseName(System.getProperty("oracle.database", "FREEPDB1"));
        connectionInfo.setUsername(System.getProperty("oracle.user", "system"));
        connectionInfo.setPassword(System.getProperty("oracle.password", "oracle"));
        connectionInfo.setDefaultConnection(true);
        connectionInfo.setReactive(true);
        // Use service name format for Oracle Free/XE PDB connections
        connectionInfo.getCustomProperties().put("useServiceName", "true");
        return connectionInfo;
    }

    @Override
    protected String getJndiMapping() {
        return "jdbc/testOracleReactive";
    }
}
