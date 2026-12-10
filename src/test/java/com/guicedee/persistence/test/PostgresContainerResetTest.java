package com.guicedee.persistence.test;

import io.vertx.core.Vertx;
import io.vertx.pgclient.PgBuilder;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Lifecycle reset against a real PostgreSQL server; see {@link AbstractContainerResetTest}. */
@Testcontainers
class PostgresContainerResetTest extends AbstractContainerResetTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName(PostgresTest.POSTGRES_DATABASE)
            .withUsername(PostgresTest.POSTGRES_USER)
            .withPassword(PostgresTest.POSTGRES_PASSWORD);

    @BeforeAll
    static void connectionSettings() {
        PostgresTest.POSTGRES_PORT = String.valueOf(POSTGRES.getMappedPort(5432));
        System.setProperty("postgres.host", POSTGRES.getHost());
        System.setProperty("postgres.port", PostgresTest.POSTGRES_PORT);
        System.setProperty("postgres.database", PostgresTest.POSTGRES_DATABASE);
        System.setProperty("HTTP_ENABLED", "false");
        System.setProperty("HTTPS_ENABLED", "false");
    }

    @Override
    String unit() {
        return "testPostgresReactive";
    }

    @Override
    String adminLogin() {
        return PostgresTest.POSTGRES_USER;
    }

    @Override
    String adminPassword() {
        return PostgresTest.POSTGRES_PASSWORD;
    }

    @Override
    String readerPassword() {
        return "fixture-only";
    }

    @Override
    Pool callerPool(Vertx vertx, String login, String password) {
        return PgBuilder.pool()
                .with(new PoolOptions().setMaxSize(1))
                .using(vertx)
                .connectingTo(new PgConnectOptions()
                        .setHost(POSTGRES.getHost())
                        .setPort(POSTGRES.getMappedPort(5432))
                        .setDatabase(PostgresTest.POSTGRES_DATABASE)
                        .setUser(login)
                        .setPassword(password))
                .build();
    }

    @Override
    void useLogin(String login, String password) {
        System.setProperty("postgres.user", login);
        System.setProperty("postgres.password", password);
    }

    @Override
    void extraProperties(Map<Object, Object> properties) {
        TestModulePostgresReactive.extraPersistenceProperties = properties;
    }

    @Override
    List<String> cleanupStatements() {
        return List.of("drop table if exists reset_fixture", "drop role if exists " + READER);
    }

    @Override
    List<String> setupStatements() {
        return List.of(
                "create table reset_fixture (payload varchar(50) not null)",
                "create role " + READER + " login password '" + readerPassword() + "'",
                "grant select on reset_fixture to " + READER);
    }

    @Override
    String currentUserSql() {
        return "select current_user";
    }

    @Override
    String sessionCountSql(String login) {
        return "select count(*) from pg_stat_activity where usename = '" + login + "' and backend_type = 'client backend' and pid <> pg_backend_pid()";
    }
}
