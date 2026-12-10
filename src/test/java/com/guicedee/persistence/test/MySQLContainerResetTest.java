package com.guicedee.persistence.test;

import io.vertx.core.Vertx;
import io.vertx.mysqlclient.MySQLBuilder;
import io.vertx.mysqlclient.MySQLConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Lifecycle reset against a real MySQL server; see {@link AbstractContainerResetTest}. */
@Testcontainers
class MySQLContainerResetTest extends AbstractContainerResetTest {
    private static final String DATABASE = "testdb";
    private static final String USER = "test";
    private static final String PASSWORD = "test";
    private static final String ROOT_PASSWORD = "rootpassword";

    @SuppressWarnings("resource")
    @Container
    private static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.0")
            .withExposedPorts(3306)
            .withEnv("MYSQL_DATABASE", DATABASE)
            .withEnv("MYSQL_USER", USER)
            .withEnv("MYSQL_PASSWORD", PASSWORD)
            .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
            .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*", 1))
            .withStartupTimeout(Duration.ofMinutes(3));

    @BeforeAll
    static void connectionSettings() {
        System.setProperty("postgres.skip", "true");
        System.setProperty("mysql.host", MYSQL.getHost());
        System.setProperty("mysql.port", String.valueOf(MYSQL.getMappedPort(3306)));
        System.setProperty("mysql.database", DATABASE);
        System.setProperty("HTTP_ENABLED", "false");
        System.setProperty("HTTPS_ENABLED", "false");
    }

    @org.junit.jupiter.api.AfterAll
    static void clearSettings() {
        System.clearProperty("postgres.skip");
        System.clearProperty("mysql.host");
    }

    @Override
    String unit() {
        return "testMySQLReactive";
    }

    @Override
    String adminLogin() {
        return USER;
    }

    @Override
    String adminPassword() {
        return PASSWORD;
    }

    @Override
    String readerPassword() {
        return "fixture-only";
    }

    @Override
    Pool callerPool(Vertx vertx, String login, String password) {
        return MySQLBuilder.pool()
                .with(new PoolOptions().setMaxSize(1))
                .using(vertx)
                .connectingTo(new MySQLConnectOptions()
                        .setHost(MYSQL.getHost())
                        .setPort(MYSQL.getMappedPort(3306))
                        .setDatabase(DATABASE)
                        .setUser(login)
                        .setPassword(password))
                .build();
    }

    /** Root can create users and sees every session in the server's process list. */
    @Override
    Pool adminPool(Vertx vertx) {
        return callerPool(vertx, "root", ROOT_PASSWORD);
    }

    @Override
    void useLogin(String login, String password) {
        System.setProperty("mysql.user", login);
        System.setProperty("mysql.password", password);
    }

    @Override
    void extraProperties(Map<Object, Object> properties) {
        TestModuleMySQLReactive.extraPersistenceProperties = properties;
    }

    @Override
    List<String> cleanupStatements() {
        return List.of("drop table if exists reset_fixture", "drop user if exists '" + READER + "'@'%'");
    }

    @Override
    List<String> setupStatements() {
        return List.of(
                "create table reset_fixture (payload varchar(50) not null)",
                "create user '" + READER + "'@'%' identified by '" + readerPassword() + "'",
                "grant select on " + DATABASE + ".reset_fixture to '" + READER + "'@'%'");
    }

    @Override
    String currentUserSql() {
        return "select substring_index(current_user(), '@', 1)";
    }

    @Override
    String sessionCountSql(String login) {
        return "select count(*) from information_schema.processlist where user = '" + login + "'";
    }
}
