package com.guicedee.persistence.test;

import io.vertx.core.Vertx;
import io.vertx.mssqlclient.MSSQLBuilder;
import io.vertx.mssqlclient.MSSQLConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.MSSQLServerContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Lifecycle reset against a real SQL Server; see {@link AbstractContainerResetTest}. */
@Testcontainers
class MSSQLContainerResetTest extends AbstractContainerResetTest {
    private static final String PASSWORD = "YourStrong@Passw0rd";
    private static final String DATABASE = "reset_db";

    @SuppressWarnings("resource")
    @Container
    private static final MSSQLServerContainer<?> MSSQL = new MSSQLServerContainer<>(
                    "mcr.microsoft.com/mssql/server:2022-latest")
            .acceptLicense()
            .withPassword(PASSWORD)
            .withStartupTimeout(Duration.ofMinutes(3));

    @BeforeAll
    static void connectionSettings() throws Exception {
        System.setProperty("postgres.skip", "true");
        var vertx = Vertx.vertx();
        var master = pool(vertx, "master", "sa", PASSWORD);
        try {
            await(master.query("if db_id('" + DATABASE + "') is null create database " + DATABASE)
                    .execute());
            // Hibernate Reactive ignores the JDBC databaseName property when credentials are supplied as properties,
            // so a reactive connection lands in the login default database. Point that default at the fixture database.
            await(master.query("alter login sa with default_database = " + DATABASE).execute());
        } finally {
            await(master.close());
            await(vertx.close());
        }
        System.setProperty("mssql.host", MSSQL.getHost());
        System.setProperty("mssql.port", String.valueOf(MSSQL.getMappedPort(1433)));
        System.setProperty("mssql.database", DATABASE);
        System.setProperty("HTTP_ENABLED", "false");
        System.setProperty("HTTPS_ENABLED", "false");
    }

    @AfterAll
    static void clearSettings() {
        System.clearProperty("postgres.skip");
        System.clearProperty("mssql.host");
    }

    private static Pool pool(Vertx vertx, String database, String login, String password) {
        return MSSQLBuilder.pool()
                .with(new PoolOptions().setMaxSize(1))
                .using(vertx)
                .connectingTo(new MSSQLConnectOptions()
                        .setHost(MSSQL.getHost())
                        .setPort(MSSQL.getMappedPort(1433))
                        .setDatabase(database)
                        .setUser(login)
                        .setPassword(password))
                .build();
    }

    @Override
    String unit() {
        return "testMSSQLReactive";
    }

    @Override
    String adminLogin() {
        return "sa";
    }

    @Override
    String adminPassword() {
        return PASSWORD;
    }

    @Override
    String readerPassword() {
        return "Fixture-Only-1";
    }

    @Override
    String table() {
        return "dbo.reset_fixture";
    }

    @Override
    Pool callerPool(Vertx vertx, String login, String password) {
        return pool(vertx, DATABASE, login, password);
    }

    @Override
    void useLogin(String login, String password) {
        System.setProperty("mssql.user", login);
        System.setProperty("mssql.password", password);
    }

    @Override
    void extraProperties(Map<Object, Object> properties) {
        TestModuleMSSQLReactive.extraPersistenceProperties = properties;
    }

    @Override
    List<String> cleanupStatements() {
        return List.of(
                "drop table if exists dbo.reset_fixture",
                "drop user if exists " + READER,
                "drop login " + READER);
    }

    @Override
    List<String> setupStatements() {
        return List.of(
                "create table dbo.reset_fixture (payload varchar(50) not null)",
                "create login " + READER + " with password = '" + readerPassword() + "', check_policy = off, default_database = " + DATABASE,
                "create user " + READER + " for login " + READER,
                "grant select on dbo.reset_fixture to " + READER);
    }

    @Override
    String currentUserSql() {
        return "select suser_name()";
    }

    @Override
    String sessionCountSql(String login) {
        return "select count(*) from sys.dm_exec_sessions where is_user_process = 1 and login_name = '" + login
                + "' and session_id <> @@spid";
    }
}
