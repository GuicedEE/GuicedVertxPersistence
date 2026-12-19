package com.guicedee.persistence.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.vertx.core.Vertx;
import io.vertx.pgclient.PgBuilder;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import jakarta.data.Limit;
import jakarta.data.Order;
import jakarta.data.page.PageRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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

    @Test
    void repositoryPages() throws Exception {
        executeAdmin("drop table if exists repository_item");
        executeAdmin("create table repository_item (id int primary key, score int not null)");
        executeAdmin("insert into repository_item values (1,10),(2,20),(3,20),(4,30),(5,20)");
        var factory = startFactory();
        var limited = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).limited(Limit.of(2), _RepositoryItem.id.desc())));
        assertEquals(List.of(5, 4), limited.stream().map(item -> item.id).toList());

        // The unique id breaks ties even when equal scores span two pages.
        Order<RepositoryItem> order = Order.by(_RepositoryItem.score.desc(), _RepositoryItem.id.asc());
        var offset = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).offset(PageRequest.ofPage(2, 2, true), order)));
        assertEquals(5, offset.totalElements());
        assertEquals(List.of(3, 5), offset.stream().map(item -> item.id).toList());

        var first = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).keyed(PageRequest.ofSize(2), order)));
        assertEquals(List.of(4, 2), first.stream().map(item -> item.id).toList());
        // Shift the offset while leaving the cursor's remaining rows unchanged.
        executeAdmin("insert into repository_item values (6,40)");
        var second = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).keyed(first.nextPageRequest(), order)));
        assertEquals(List.of(3, 5), second.stream().map(item -> item.id).toList());
        var last = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).keyed(second.nextPageRequest(), order)));
        assertEquals(List.of(1), last.stream().map(item -> item.id).toList());
        assertFalse(last.hasNext());
        var previous = ReactiveDatabaseTestSupport.await(() -> factory.withStatelessSession(session ->
                new _ItemRepository(session).keyed(last.previousPageRequest(), order)));
        assertEquals(List.of(3, 5), previous.stream().map(item -> item.id).toList());
    }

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
