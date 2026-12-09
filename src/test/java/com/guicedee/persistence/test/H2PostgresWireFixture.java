package com.guicedee.persistence.test;

import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.h2.tools.Server;

/**
 * A disposable, in-JVM PostgreSQL wire-protocol endpoint backed by an H2 in-memory database.
 * It needs no Docker. The keeper connection is the "database owner": it holds the in-memory
 * database open, so data outlives every client pool that a persistence generation opens and
 * closes, exactly like the durable storage behind a real server.
 */
final class H2PostgresWireFixture implements AutoCloseable {
    static final String DATABASE = PostgresTest.POSTGRES_DATABASE;
    static final String ADMIN_USER = "test";
    static final String ADMIN_PASSWORD = "test";

    private final Server server;
    private final Connection keeper;
    final int port;

    H2PostgresWireFixture() throws Exception {
        try (var probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        server = Server.createPgServer(
                "-pgPort", String.valueOf(port), "-key", DATABASE, "mem:" + DATABASE + ";MODE=PostgreSQL");
        server.start();
        keeper = DriverManager.getConnection("jdbc:h2:mem:" + DATABASE + ";MODE=PostgreSQL", ADMIN_USER, ADMIN_PASSWORD);
    }

    void execute(String sql) throws SQLException {
        try (var statement = keeper.createStatement()) {
            statement.execute(sql);
        }
    }

    String scalar(String sql) throws SQLException {
        try (var statement = keeper.createStatement();
                var rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    /** Server-side sessions that are not the keeper itself, i.e. open client connections. */
    int clientSessions() throws SQLException {
        return Integer.parseInt(scalar("select count(*) from information_schema.sessions")) - 1;
    }

    /** Open client sessions authenticated as the given (upper case) database user. */
    int sessionsFor(String user) throws SQLException {
        return Integer.parseInt(scalar(
                "select count(*) from information_schema.sessions where upper(user_name) = '"
                        + user.toUpperCase() + "'"));
    }

    @Override
    public void close() throws Exception {
        try {
            keeper.close();
        } finally {
            server.stop();
        }
    }
}
