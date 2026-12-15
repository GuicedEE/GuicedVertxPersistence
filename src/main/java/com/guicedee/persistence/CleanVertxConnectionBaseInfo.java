package com.guicedee.persistence;

import io.vertx.sqlclient.SqlClient;

/**
 * A clean implementation of VertxConnectionBaseInfo that extends CleanConnectionBaseInfo.
 * This class provides a cleaner interface for configuring Vertx SQL client connections.
 */
public class CleanVertxConnectionBaseInfo extends CleanConnectionBaseInfo {

    /**
     * Creates a new CleanVertxConnectionBaseInfo instance.
     */
    public CleanVertxConnectionBaseInfo() {
        super();
    }

    /**
     * Creates a new CleanVertxConnectionBaseInfo instance with the specified XA mode.
     *
     * @param xa Whether this is an XA connection
     */
    public CleanVertxConnectionBaseInfo(boolean xa) {
        super();
        setXa(xa);
    }

    /**
     * Returns a Vertx SqlClient configured for use with Hibernate Reactive.
     *
     * @return A SqlClient instance
     */
    @Override
    public SqlClient toPooledDatasource() {
        return VertxSqlPoolFactory.create(this);
    }
}
