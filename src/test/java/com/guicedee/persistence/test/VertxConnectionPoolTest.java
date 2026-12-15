package com.guicedee.persistence.test;

import com.guicedee.persistence.CleanVertxConnectionBaseInfo;
import com.guicedee.persistence.ConnectionBaseInfo;
import com.guicedee.persistence.VertxConnectionBaseInfo;
import com.guicedee.persistence.implementations.postgres.PostgresConnectionBaseInfo;
import com.guicedee.vertx.spi.VertXPreStartup;
import io.vertx.core.Vertx;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.SqlConnectOptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

class VertxConnectionPoolTest {
    @Test
    void bothGenericBuildersApplyTheSameConnectionAndPoolOptions() {
        for (ConnectionBaseInfo info : List.of(new VertxConnectionBaseInfo(), new CleanVertxConnectionBaseInfo())) {
            info.setServerName("db.example.test").setPort("5544").setDatabaseName("orders")
                    .setUsername("orders-app").setMaxPoolSize(13).setAcquireIncrement(7).setAcquisitionTimeout(2)
                    .setMaxIdleTime(20).setMaxLifeTime(60);
            info.getCustomProperties().put("metricsName", "orders-pool");
            info.getCustomProperties().put("", "ignored");

            var options = build(info);

            assertEquals("db.example.test", options.connection().getHost());
            assertEquals(5544, options.connection().getPort());
            assertEquals("orders", options.connection().getDatabase());
            assertEquals("orders-app", options.connection().getUser());
            assertEquals("orders-pool", options.connection().getMetricsName());
            assertEquals(13, options.pool().getMaxSize());
            assertEquals(7, options.pool().getMaxWaitQueueSize());
            assertEquals(2, options.pool().getConnectionTimeout());
            assertEquals(TimeUnit.SECONDS, options.pool().getConnectionTimeoutUnit());
            assertEquals(20, options.pool().getIdleTimeout());
            assertEquals(TimeUnit.SECONDS, options.pool().getIdleTimeoutUnit());
            assertEquals(60, options.pool().getMaxLifetime());
            assertEquals(TimeUnit.SECONDS, options.pool().getMaxLifetimeUnit());
        }
    }

    @Test
    void postgresKeepsUriDefaultsAndCreatesASharedPool() {
        var info = new PostgresConnectionBaseInfo();
        info.setUrl("jdbc:postgresql://db.example.test:5544/orders")
                .setDatabaseName("override").setPort("invalid").setPersistenceUnitName("orders-pu")
                .setMaxPoolSize(9).setMaxLifeTime(42);

        var options = build(info);

        assertTrue(options.connection() instanceof PgConnectOptions);
        assertEquals("db.example.test", options.connection().getHost());
        assertEquals(5544, options.connection().getPort());
        assertEquals("override", options.connection().getDatabase());
        assertTrue(options.connection().getCachePreparedStatements());
        assertTrue(options.pool().isShared());
        assertEquals("orders-pu", options.pool().getName());
        assertEquals(9, options.pool().getMaxSize());
        assertEquals(42, options.pool().getIdleTimeout());
        assertEquals(TimeUnit.SECONDS, options.pool().getIdleTimeoutUnit());
    }

    private static Configuration build(ConnectionBaseInfo info) {
        var vertx = mock(Vertx.class);
        var pool = mock(Pool.class);
        var connectionOptions = org.mockito.ArgumentCaptor.forClass(SqlConnectOptions.class);
        var poolOptions = org.mockito.ArgumentCaptor.forClass(PoolOptions.class);
        try (var startup = mockStatic(VertXPreStartup.class); var pools = mockStatic(Pool.class)) {
            startup.when(VertXPreStartup::getVertx).thenReturn(vertx);
            pools.when(() -> Pool.pool(same(vertx), any(SqlConnectOptions.class), any(PoolOptions.class)))
                    .thenReturn(pool);

            assertSame(pool, info.toPooledDatasource());
            pools.verify(() -> Pool.pool(same(vertx), connectionOptions.capture(), poolOptions.capture()));
        }
        return new Configuration(connectionOptions.getValue(), poolOptions.getValue());
    }

    private record Configuration(SqlConnectOptions connection, PoolOptions pool) {}
}
