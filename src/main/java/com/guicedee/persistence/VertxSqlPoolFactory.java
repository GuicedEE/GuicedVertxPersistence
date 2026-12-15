package com.guicedee.persistence;

import com.guicedee.vertx.spi.VertXPreStartup;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.SqlConnectOptions;
import lombok.extern.log4j.Log4j2;

import java.util.Locale;
import java.util.ServiceConfigurationError;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Builds the pool used by the two driver-independent connection configurations. */
@Log4j2
final class VertxSqlPoolFactory {
    private VertxSqlPoolFactory() {}

    static Pool create(ConnectionBaseInfo info) {
        try {
            return Pool.pool(VertXPreStartup.getVertx(), connectOptions(info), poolOptions(info));
        } catch (RuntimeException | ServiceConfigurationError | LinkageError failure) {
            log.error("Error creating SQL client", failure);
            return null;
        }
    }

    private static SqlConnectOptions connectOptions(ConnectionBaseInfo info) {
        var options = new SqlConnectOptions();
        apply(info.getServerName(), "host", options::setHost);
        apply(info.getPort(), "port", port -> options.setPort(Integer.parseInt(port)));
        apply(info.getDatabaseName(), "database", options::setDatabase);
        apply(info.getUsername(), "user", options::setUser);
        apply(info.getPassword(), "password", options::setPassword);
        apply(info.getTransactionIsolation(), "transaction isolation",
                value -> setOptional(options, "setTransactionIsolation", String.class, value));
        info.getCustomProperties().forEach((key, value) -> setCustomProperty(options, key, value));
        return options;
    }

    private static PoolOptions poolOptions(ConnectionBaseInfo info) {
        var options = new PoolOptions();
        apply(info.getMaxPoolSize(), "max pool size", options::setMaxSize);
        apply(info.getMinPoolSize(), "min pool size",
                size -> setOptional(options, "setMinSize", int.class, size));
        apply(info.getAcquireIncrement(), "max wait queue size", options::setMaxWaitQueueSize);
        apply(info.getAcquisitionTimeout(), "acquisition timeout",
                seconds -> options.setConnectionTimeout(seconds).setConnectionTimeoutUnit(TimeUnit.SECONDS));
        apply(info.getMaxIdleTime(), "idle timeout",
                seconds -> options.setIdleTimeout(seconds).setIdleTimeoutUnit(TimeUnit.SECONDS));
        apply(info.getMaxLifeTime(), "max lifetime",
                seconds -> options.setMaxLifetime(seconds).setMaxLifetimeUnit(TimeUnit.SECONDS));
        String query = info.getTestQuery();
        if (query != null && !query.isEmpty()) {
            setOptional(options, "setConnectionTestQuery", String.class, query);
        }
        return options;
    }

    private static <T> void apply(T value, String property, Consumer<T> setter) {
        if (value == null) return;
        try {
            setter.accept(value);
        } catch (RuntimeException failure) {
            log.error("Error setting {}", property, failure);
        }
    }

    private static boolean setOptional(Object options, String setter, Class<?> type, Object value) {
        try {
            options.getClass().getMethod(setter, type).invoke(options, value);
        } catch (NoSuchMethodException missing) {
            return false;
        } catch (ReflectiveOperationException failure) {
            log.error("Error invoking {}", setter, failure);
        }
        return true;
    }

    private static void setCustomProperty(SqlConnectOptions options, String key, String value) {
        if (key.isEmpty() || key.startsWith("hibernate.") || key.startsWith("jakarta.") || key.startsWith("javax.")) {
            return;
        }
        String setter = "set" + key.substring(0, 1).toUpperCase(Locale.ROOT) + key.substring(1);
        if (!setOptional(options, setter, String.class, value)) {
            setGenericProperty(options, key, value);
        }
    }

    private static void setGenericProperty(SqlConnectOptions options, String key, String value) {
        try {
            options.getClass().getMethod("setProperty", String.class, String.class).invoke(options, key, value);
        } catch (NoSuchMethodException missing) {
            log.debug("No setter found for property {}", key);
        } catch (ReflectiveOperationException failure) {
            log.error("Error setting property {}", key, failure);
        }
    }
}
