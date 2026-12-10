package com.guicedee.persistence.test;

import io.vertx.core.Vertx;
import io.vertx.oracleclient.OracleBuilder;
import io.vertx.oracleclient.OracleConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Lifecycle reset against a real Oracle Database Free; see {@link AbstractContainerResetTest}. */
@Testcontainers
class OracleContainerResetTest extends AbstractContainerResetTest {
    private static final String PASSWORD = "oracle";
    private static final String DATABASE = "FREEPDB1";

    @SuppressWarnings("resource")
    @Container
    private static final GenericContainer<?> ORACLE = new GenericContainer<>("gvenzl/oracle-free:slim-faststart")
            .withExposedPorts(1521)
            .withEnv("ORACLE_PASSWORD", PASSWORD)
            .waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1))
            .withStartupTimeout(Duration.ofMinutes(5));

    @BeforeAll
    static void connectionSettings() {
        System.setProperty("postgres.skip", "true");
        System.setProperty("oracle.host", ORACLE.getHost());
        System.setProperty("oracle.port", String.valueOf(ORACLE.getMappedPort(1521)));
        System.setProperty("oracle.database", DATABASE);
        System.setProperty("HTTP_ENABLED", "false");
        System.setProperty("HTTPS_ENABLED", "false");
    }

    @AfterAll
    static void clearSettings() {
        System.clearProperty("postgres.skip");
        System.clearProperty("oracle.host");
    }

    @Override
    String unit() {
        return "testOracleReactive";
    }

    @Override
    String adminLogin() {
        return "system";
    }

    @Override
    String adminPassword() {
        return PASSWORD;
    }

    @Override
    String readerPassword() {
        return "FixtureOnly1";
    }

    @Override
    String table() {
        return "system.reset_fixture";
    }

    @Override
    String selectOneSuffix() {
        return " from dual";
    }

    @Override
    Pool callerPool(Vertx vertx, String login, String password) {
        return OracleBuilder.pool()
                .with(new PoolOptions().setMaxSize(1))
                .using(vertx)
                .connectingTo(new OracleConnectOptions()
                        .setHost(ORACLE.getHost())
                        .setPort(ORACLE.getMappedPort(1521))
                        .setDatabase(DATABASE)
                        .setUser(login)
                        .setPassword(password))
                .build();
    }

    @Override
    void useLogin(String login, String password) {
        System.setProperty("oracle.user", login);
        System.setProperty("oracle.password", password);
    }

    @Override
    void extraProperties(Map<Object, Object> properties) {
        TestModuleOracleReactive.extraPersistenceProperties = properties;
    }

    @Override
    List<String> cleanupStatements() {
        return List.of("drop table system.reset_fixture purge", "drop user " + READER + " cascade");
    }

    @Override
    List<String> setupStatements() {
        return List.of(
                "create table system.reset_fixture (payload varchar2(50) not null)",
                "create user " + READER + " identified by " + readerPassword(),
                "grant create session to " + READER,
                "grant select on system.reset_fixture to " + READER);
    }

    @Override
    String currentUserSql() {
        return "select user from dual";
    }

    @Override
    String sessionCountSql(String login) {
        return "select count(*) from v$session where username = upper('" + login
                + "') and sid <> sys_context('userenv', 'sid')";
    }
}
