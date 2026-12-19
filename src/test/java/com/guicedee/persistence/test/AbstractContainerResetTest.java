package com.guicedee.persistence.test;

import static org.junit.jupiter.api.Assertions.*;

import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.persistence.PersistService;
import com.guicedee.persistence.PersistenceShutdown;
import io.vertx.core.Vertx;
import io.vertx.sqlclient.Pool;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.hibernate.reactive.mutiny.Mutiny;
import org.junit.jupiter.api.*;

/**
 * Lifecycle reset (destroy, then start again with different settings) against a real vendor
 * database running in a disposable Testcontainers container. One subclass per vendor supplies the
 * container, the vendor SQL dialect of the fixture and a Vert.x client pool for caller-side access.
 *
 * <p>A lifecycle reset releases what the framework owns (session factories, owned pools,
 * transactions) and never touches application rows. Each fixture therefore proves, on the real
 * server's own session table, that:
 *
 * <ul>
 *   <li>generation A's owned connections are all closed by destroy (server-side session count
 *       returns to the baseline), while a caller-owned pool stays connected and usable;
 *   <li>a row committed by A survives destroy and is read by generation B through a fresh factory
 *       using a different, read-only login (B's writes are denied by the server);
 *   <li>A's session factory and service cannot be used or restarted after B is running;
 *   <li>a caller-supplied pool is borrowed unless the application explicitly marks it owned;
 *   <li>a rejected login leaves no connections and does not poison the next cycle.
 * </ul>
 */
abstract class AbstractContainerResetTest {
    static final String READER = "reset_reader";
    private static final String COMMITTED = "committed-A";

    /** The named persistence unit that the vendor test module registers. */
    abstract String unit();

    abstract String adminLogin();

    abstract String adminPassword();

    abstract String readerPassword();

    /** The (possibly schema-qualified) fixture table name used by every statement. */
    String table() {
        return "reset_fixture";
    }

    /** A caller-side Vert.x pool of one connection for the given login. */
    abstract Pool callerPool(Vertx vertx, String login, String password);

    /** A privileged caller pool used for fixture DDL and for inspecting the server's session table. */
    Pool adminPool(Vertx vertx) {
        return callerPool(vertx, adminLogin(), adminPassword());
    }

    /** Selects the login and password that the next generation connects with. */
    abstract void useLogin(String login, String password);

    /** Passes extra, non-string persistence properties to the next generation's persistence unit. */
    abstract void extraProperties(Map<Object, Object> properties);

    /** Statements (errors ignored) that remove anything left over from an earlier test. */
    abstract List<String> cleanupStatements();

    /** Statements that create the fixture table, the read-only login and its grant. */
    abstract List<String> setupStatements();

    abstract String currentUserSql();

    /** Counts the sessions that the server has open for a login, excluding the inspecting connection. */
    abstract String sessionCountSql(String login);

    /** The column value the fixture rows hold. */
    String insertSql(String value) {
        return "insert into " + table() + " values ('" + value + "')";
    }

    private Key<Mutiny.SessionFactory> factoryKey() {
        return Key.get(Mutiny.SessionFactory.class, Names.named(unit()));
    }

    private Key<PersistService> serviceKey() {
        return Key.get(PersistService.class, Names.named(unit()));
    }

    private Vertx adminVertx;
    private Pool admin;

    void executeAdmin(String sql) throws Exception {
        await(admin.query(sql).execute());
    }

    @BeforeEach
    void freshContext() throws Exception {
        IGuiceContext.instance().destroy();
        extraProperties(Map.of());
        adminVertx = Vertx.vertx();
        admin = adminPool(adminVertx);
        for (String statement : cleanupStatements()) {
            try {
                await(admin.query(statement).execute());
            } catch (Exception ignored) {
                // Nothing was left over.
            }
        }
        for (String statement : setupStatements()) await(admin.query(statement).execute());
        // Connections that earlier tests or the container readiness probe closed may still be draining server side.
        awaitSessions(adminLogin(), 0);
        awaitSessions(READER, 0);
        useLogin(adminLogin(), adminPassword());
    }

    @AfterEach
    void releaseContext() throws Exception {
        try {
            extraProperties(Map.of());
            IGuiceContext.instance().destroy();
            useLogin(adminLogin(), adminPassword());
        } finally {
            try {
                await(admin.close());
            } finally {
                await(adminVertx.close());
            }
        }
    }

    Mutiny.SessionFactory startFactory() throws Exception {
        var context = IGuiceContext.instance();
        start(context);
        return context.inject().getInstance(factoryKey());
    }

    private void start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(getClass());
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
    }

    static <T> T await(io.vertx.core.Future<T> operation) throws Exception {
        return operation.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private String payloadThrough(Pool pool) throws Exception {
        return await(pool.query("select payload from " + table()).execute())
                .iterator()
                .next()
                .getString(0);
    }

    private String payload(Mutiny.SessionFactory factory) throws Exception {
        return ReactiveDatabaseTestSupport.await(() -> factory.withSession(session ->
                session.createNativeQuery("select payload from " + table(), String.class).getSingleResult()));
    }

    private String currentUser(Mutiny.SessionFactory factory) throws Exception {
        return ReactiveDatabaseTestSupport.await(() -> factory.withSession(
                session -> session.createNativeQuery(currentUserSql(), String.class).getSingleResult()));
    }

    private void insert(Mutiny.SessionFactory factory, String value) throws Exception {
        ReactiveDatabaseTestSupport.await(() -> factory.withTransaction(
                session -> session.createNativeQuery(insertSql(value)).executeUpdate()));
    }

    private int sessions(String login) throws Exception {
        var row = await(admin.query(sessionCountSql(login)).execute()).iterator().next();
        return ((Number) row.getValue(0)).intValue();
    }

    private void awaitSessions(String login, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        int observed;
        while ((observed = sessions(login)) != expected && System.nanoTime() < deadline) Thread.sleep(100);
        assertEquals(expected, observed, "Server sessions open for " + login);
    }

    @Test
    void ordinaryDestroyReleasesOwnedConnectionsPreservesDataAndRotatesLogin() throws Exception {
        var context = IGuiceContext.instance();
        var callerVertx = Vertx.vertx();
        var borrowed = callerPool(callerVertx, adminLogin(), adminPassword());
        try {
            assertNotNull(await(borrowed.query("select 1" + selectOneSuffix()).execute()));
            int baseline = sessions(adminLogin());
            assertEquals(1, baseline, "Only the caller-owned pool is connected before cycle A");

            // Cycle A: the admin login commits a row inside a reactive transaction.
            start(context);
            var first = context.inject().getInstance(factoryKey());
            var firstService = context.inject().getInstance(serviceKey());
            assertEqualsIgnoreCase(adminLogin(), currentUser(first));
            insert(first, COMMITTED);
            assertEquals(COMMITTED, payload(first));
            assertTrue(sessions(adminLogin()) > baseline, "Generation A should hold pooled connections");
            assertEquals(0, sessions(READER));

            context.destroy();
            assertFalse(first.isOpen(), "Generation A session factory remained open");
            awaitSessions(adminLogin(), baseline); // every connection the framework owned is closed
            assertEquals(COMMITTED, payloadThrough(borrowed), "The caller-owned pool survives destroy and sees the data");

            // Cycle B: a different, read-only login. A's committed row is still there; A's factory stays dead.
            useLogin(READER, readerPassword());
            start(context);
            var second = context.inject().getInstance(factoryKey());
            var secondService = context.inject().getInstance(serviceKey());
            assertNotSame(first, second);
            assertNotSame(firstService, secondService);
            assertEqualsIgnoreCase(READER, currentUser(second));
            assertEquals(COMMITTED, payload(second));
            assertTrue(sessions(READER) > 0, "Generation B must connect with its own settings");
            assertThrows(ExecutionException.class, () -> insert(second, "denied-B"), "B's read only login is enforced");
            // A stale generation can neither reach the database nor be restarted.
            assertThrows(ExecutionException.class, () -> payload(first));
            assertThrows(Exception.class, () -> firstService.start().await().indefinitely());
            assertEquals(baseline, sessions(adminLogin()), "Generation B opened nothing with A's login");

            context.destroy();
            assertFalse(second.isOpen(), "Generation B session factory remained open");
            awaitSessions(READER, 0);
            assertEquals(baseline, sessions(adminLogin()));
            assertEquals(COMMITTED, payloadThrough(borrowed), "An ordinary destroy neither dropped nor altered rows");
            assertEquals(
                    1,
                    ((Number) await(admin.query("select count(*) from " + table()).execute())
                                    .iterator()
                                    .next()
                                    .getValue(0))
                            .intValue(),
                    "B's rejected write left no row behind");
        } finally {
            try {
                await(borrowed.close());
            } finally {
                await(callerVertx.close());
            }
        }
    }

    @Test
    void callerSuppliedPoolIsBorrowedByDefaultAndSurvivesDestroy() throws Exception {
        exerciseCallerSuppliedPool(false);
    }

    @Test
    void callerSuppliedPoolIsClosedWhenExplicitlyMarkedOwned() throws Exception {
        exerciseCallerSuppliedPool(true);
    }

    /** A caller-supplied pool is borrowed (kept open) unless the application explicitly marks it owned. */
    private void exerciseCallerSuppliedPool(boolean owned) throws Exception {
        var context = IGuiceContext.instance();
        var callerVertx = Vertx.vertx();
        var supplied = callerPool(callerVertx, adminLogin(), adminPassword());
        try {
            assertNotNull(await(supplied.query("select 1" + selectOneSuffix()).execute()));
            await(admin.query(insertSql("pooled")).execute());
            int baseline = sessions(adminLogin());
            assertEquals(1, baseline);
            var properties = new HashMap<Object, Object>();
            properties.put("hibernate.vertx.pool", supplied);
            if (owned) properties.put(PersistenceShutdown.OWNED_POOL, supplied);
            extraProperties(properties);

            start(context);
            var factory = context.inject().getInstance(factoryKey());
            assertEquals("pooled", payload(factory), "The factory must read through the caller supplied pool");
            assertEquals(baseline, sessions(adminLogin()), "No second pool was opened beside the supplied one");

            context.destroy();
            assertFalse(factory.isOpen(), "The session factory is always owned and closed");
            if (owned) {
                awaitSessions(adminLogin(), 0);
                assertThrows(ExecutionException.class, () -> payloadThrough(supplied));
            } else {
                assertEquals(baseline, sessions(adminLogin()), "A borrowed pool must stay connected");
                assertEquals("pooled", payloadThrough(supplied), "A borrowed pool must stay usable after destroy");
            }
        } finally {
            try {
                await(supplied.close()); // closing again is harmless and releases a borrowed pool
            } finally {
                await(callerVertx.close());
            }
        }
    }

    /** A rejected login must release everything and must not block the next cycle. */
    @Test
    void rejectedLoginLeavesNoConnectionsAndDoesNotBlockTheNextCycle() throws Exception {
        var context = IGuiceContext.instance();
        await(admin.query(insertSql("kept")).execute());
        assertEquals(0, sessions(adminLogin()));

        useLogin(adminLogin(), "wrong-" + adminPassword());
        // The reactive stack reads server details at startup, so the server's rejection fails the start itself.
        assertThrows(Exception.class, () -> {
            start(context);
            payload(context.inject().getInstance(factoryKey()));
        });
        context.destroy();
        awaitSessions(adminLogin(), 0);

        useLogin(adminLogin(), adminPassword());
        start(context);
        var healthy = context.inject().getInstance(factoryKey());
        assertEquals("kept", payload(healthy));
        context.destroy();
        assertFalse(healthy.isOpen());
        awaitSessions(adminLogin(), 0);
    }

    /** Oracle needs a table to select from. */
    String selectOneSuffix() {
        return "";
    }

    private static void assertEqualsIgnoreCase(String expected, String actual) {
        assertTrue(expected.equalsIgnoreCase(actual), "Expected login " + expected + " but was " + actual);
    }
}
