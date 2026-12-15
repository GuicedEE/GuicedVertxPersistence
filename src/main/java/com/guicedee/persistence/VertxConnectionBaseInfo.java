package com.guicedee.persistence;

import io.vertx.sqlclient.SqlClient;

/**
 * Connection info implementation that can build a Vert.x SQL {@link SqlClient}.
 * Uses the common Vert.x SQL API without requiring a specific driver.
 */
public class VertxConnectionBaseInfo extends ConnectionBaseInfo {
    /**
     * Creates a connection info instance with default settings.
     */
    public VertxConnectionBaseInfo() {
        setServerInstanceNameProperty("Instance");
    }

    /**
     * Returns a Vertx SqlClient configured for use with Hibernate Reactive
     *
     * @return A SqlClient instance
     */
    @Override
    public SqlClient toPooledDatasource() {
        return VertxSqlPoolFactory.create(this);
    }

    /**
     * Configures this handler as either an XA or Non-XA Resource
     *
     * @param xa If the connection is XA
     */
    public VertxConnectionBaseInfo(boolean xa) {
        setXa(xa);
    }
}
