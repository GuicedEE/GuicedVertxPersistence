package com.guicedee.persistence.test;

import com.guicedee.persistence.implementations.oracle.OracleConnectionBaseInfo;
import com.guicedee.vertx.spi.VertXPreStartup;
import io.vertx.core.Vertx;
import io.vertx.oracleclient.OracleBuilder;
import io.vertx.oracleclient.OracleConnectOptions;
import io.vertx.sqlclient.ClientBuilder;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.RETURNS_SELF;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OracleConnectionBaseInfoTest {
    @Test
    void buildsSharedPoolWithConfiguredOracleConnectionOptions() {
        var info = new OracleConnectionBaseInfo(true);
        info.setPersistenceUnitName("oracle-orders").setServerName("oracle.example.test").setPort("1526")
                .setDatabaseName("orders").setUsername("app").setPassword("fixture-password").setMaxPoolSize(13);
        info.getCustomProperties().put("ssl", "true");

        var options = buildPool(info);

        assertTrue(info.isXa());
        assertEquals("oracle", info.getDriver());
        assertEquals("oracle.example.test", options.connection().getHost());
        assertEquals(1526, options.connection().getPort());
        assertEquals("orders", options.connection().getDatabase());
        assertEquals("app", options.connection().getUser());
        assertEquals("fixture-password", options.connection().getPassword());
        assertTrue(options.connection().isSsl());
        assertTrue(options.pool().isShared());
        assertEquals("oracle-orders", options.pool().getName());
        assertEquals(13, options.pool().getMaxSize());
    }

    @Test
    void usesDefaultPortAndPoolNameWhenUnset() {
        var info = new OracleConnectionBaseInfo();
        info.setMaxPoolSize(null);

        var options = buildPool(info);

        assertEquals(1521, options.connection().getPort());
        assertFalse(options.connection().isSsl());
        assertTrue(options.pool().isShared());
        assertEquals("oracle-default", options.pool().getName());
        assertEquals(PoolOptions.DEFAULT_MAX_SIZE, options.pool().getMaxSize());
    }

    @Test
    void returnsNullWhenVertxIsUnavailable() {
        try (var startup = mockStatic(VertXPreStartup.class);
             var oracle = mockStatic(OracleBuilder.class)) {
            startup.when(VertXPreStartup::getVertx).thenReturn(null);

            assertNull(new OracleConnectionBaseInfo().toPooledDatasource());
            oracle.verifyNoInteractions();
        }
    }

    @Test
    void rejectsAnInvalidPortBeforeConstructingAPool() {
        var info = new OracleConnectionBaseInfo();
        info.setPort("invalid");
        var vertx = mock(Vertx.class);
        try (var startup = mockStatic(VertXPreStartup.class);
             var oracle = mockStatic(OracleBuilder.class)) {
            startup.when(VertXPreStartup::getVertx).thenReturn(vertx);

            assertNull(info.toPooledDatasource());
            oracle.verifyNoInteractions();
        }
    }

    private static PoolConfiguration buildPool(OracleConnectionBaseInfo info) {
        var vertx = mock(Vertx.class);
        var pool = mock(Pool.class);
        @SuppressWarnings("unchecked")
        ClientBuilder<Pool> builder = mock(ClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(pool);
        var connectionOptions = forClass(OracleConnectOptions.class);
        var poolOptions = forClass(PoolOptions.class);

        try (var startup = mockStatic(VertXPreStartup.class);
             var oracle = mockStatic(OracleBuilder.class)) {
            startup.when(VertXPreStartup::getVertx).thenReturn(vertx);
            oracle.when(OracleBuilder::pool).thenReturn(builder);

            assertSame(pool, info.toPooledDatasource());
            verify(builder).using(vertx);
            verify(builder).connectingTo(connectionOptions.capture());
            verify(builder).with(poolOptions.capture());
        }
        return new PoolConfiguration(connectionOptions.getValue(), poolOptions.getValue());
    }

    private record PoolConfiguration(OracleConnectOptions connection, PoolOptions pool) {
    }
}
