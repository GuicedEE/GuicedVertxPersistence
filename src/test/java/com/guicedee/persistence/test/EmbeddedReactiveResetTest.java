package com.guicedee.persistence.test;

import static org.junit.jupiter.api.Assertions.*;

import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.persistence.PersistService;
import com.guicedee.persistence.PersistenceShutdown;
import io.vertx.core.Vertx;
import io.vertx.pgclient.PgBuilder;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.hibernate.reactive.mutiny.Mutiny;
import org.junit.jupiter.api.*;

/**
 * Lifecycle reset (destroy, then start again with different settings) against a real reactive
 * SQL stack with no Docker: Hibernate Reactive and the Vert.x SQL client talk to the PostgreSQL
 * wire protocol served by an in-JVM H2 database ({@link H2PostgresWireFixture}). Only disposable
 * in-memory data is used.
 *
 * <p>A lifecycle reset releases what the framework owns (session factories, owned pools,
 * transactions) and never touches application rows. Destroying data is a separate, explicit
 * application action and is not part of this module. These tests therefore also prove that an
 * ordinary destroy leaves committed rows in place.
 *
 * <p>The H2 PostgreSQL server only supports binary results for numeric columns, so fixture rows
 * hold integers. Login identity is observed through server sessions and privileges.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EmbeddedReactiveResetTest {
    private static final Key<Mutiny.SessionFactory> FACTORY =
            Key.get(Mutiny.SessionFactory.class, Names.named("testPostgresReactive"));
    private static final Key<PersistService> SERVICE = Key.get(PersistService.class, Names.named("testPostgresReactive"));
    private static final String READER = "reset_reader";
    private static final String READER_PASSWORD = "fixture-only";

    private H2PostgresWireFixture database;

    @BeforeAll
    void startDatabase() throws Exception {
        database = new H2PostgresWireFixture();
        PostgresTest.POSTGRES_PORT = String.valueOf(database.port);
        System.setProperty("postgres.host", PostgresTest.POSTGRES_HOST);
        System.setProperty("postgres.port", PostgresTest.POSTGRES_PORT);
        System.setProperty("postgres.database", PostgresTest.POSTGRES_DATABASE);
        System.setProperty("HTTP_ENABLED", "false");
        System.setProperty("HTTPS_ENABLED", "false");
    }

    @AfterAll
    void stopDatabase() throws Exception {
        database.close();
    }

    @BeforeEach
    void freshContext() throws Exception {
        IGuiceContext.instance().destroy();
        useLogin(PostgresTest.POSTGRES_USER, PostgresTest.POSTGRES_PASSWORD);
        // Hibernate Reactive reads the server version with a text result; the H2 wire server cannot serve one.
        TestModulePostgresReactive.extraPersistenceProperties = Map.of("hibernate.boot.allow_jdbc_metadata_access", "false");
        database.execute("drop table if exists reset_fixture");
        database.execute("drop user if exists " + READER);
        database.execute("create table reset_fixture (amount int not null)");
        database.execute("create user " + READER + " password '" + READER_PASSWORD + "'");
        database.execute("grant select on reset_fixture to " + READER);
    }

    @AfterEach
    void releaseContext() {
        TestModulePostgresReactive.extraPersistenceProperties = Map.of();
        IGuiceContext.instance().destroy();
        useLogin(PostgresTest.POSTGRES_USER, PostgresTest.POSTGRES_PASSWORD);
    }

    private static void useLogin(String user, String password) {
        System.setProperty("postgres.user", user);
        System.setProperty("postgres.password", password);
    }

    private static void start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(EmbeddedReactiveResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private static <T> T await(io.vertx.core.Future<T> operation) throws Exception {
        return operation.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private Pool callerPool(Vertx vertx) {
        return PgBuilder.pool()
                .with(new PoolOptions().setMaxSize(1))
                .using(vertx)
                .connectingTo(new PgConnectOptions()
                        .setHost(PostgresTest.POSTGRES_HOST)
                        .setPort(database.port)
                        .setDatabase(PostgresTest.POSTGRES_DATABASE)
                        .setUser(PostgresTest.POSTGRES_USER)
                        .setPassword(PostgresTest.POSTGRES_PASSWORD))
                .build();
    }

    private static int committedValue(Pool pool) throws Exception {
        return await(pool.query("select amount from reset_fixture").execute())
                .iterator()
                .next()
                .getInteger(0);
    }

    private static int selectValue(Mutiny.SessionFactory factory) throws Exception {
        return ReactiveDatabaseTestSupport.await(() -> factory.withSession(session ->
                session.createNativeQuery("select amount from reset_fixture", Integer.class).getSingleResult()));
    }

    private static void insert(Mutiny.SessionFactory factory, int value) throws Exception {
        ReactiveDatabaseTestSupport.await(() -> factory.withTransaction(session ->
                session.createNativeQuery("insert into reset_fixture values (" + value + ")").executeUpdate()));
    }

    private void awaitClientSessions(int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        int observed;
        while ((observed = database.clientSessions()) != expected && System.nanoTime() < deadline) Thread.sleep(50);
        assertEquals(expected, observed, "Open database client sessions");
    }

    @Test
    void moduleWithoutXmlDiscoversEntitiesAndRunsQueries() throws Exception {
        verifyDefaults("generated", "50");
    }

    @Test
    void partialXmlRetainsItsSettingsAndDiscoversEntities() throws Exception {
        verifyDefaults("partial", "7");
    }

    private void verifyDefaults(String name, String batchSize) throws Exception {
        var context = IGuiceContext.instance();
        TestModulePostgresReactive.unitName = name;
        try {
            start(context);
            var settings = context.inject().getInstance(Key.get(Map.class, Names.named(name)));
            assertEquals("true", settings.get("hibernate.reactive"));
            assertEquals(batchSize, settings.get("hibernate.jdbc.batch_size"));
            var factory = context.inject().getInstance(Key.get(Mutiny.SessionFactory.class, Names.named(name)));
            assertNotNull(factory.getMetamodel().entity(RepositoryItem.class));
            insert(factory, 42);
            assertEquals(42, selectValue(factory));
        } finally {
            context.destroy();
            TestModulePostgresReactive.unitName = "testPostgresReactive";
        }
    }

    @Test
    void ordinaryDestroyReleasesOwnedResourcesAndPreservesApplicationData() throws Exception {
        var context = IGuiceContext.instance();
        var callerVertx = Vertx.vertx();
        var borrowed = callerPool(callerVertx);
        try {
            assertEquals(1, await(borrowed.query("select 1").execute()).size());
            int baseline = database.clientSessions();
            assertEquals(1, baseline, "Only the caller-owned pool is connected before cycle A");

            // Cycle A: admin login commits a row inside a reactive transaction.
            start(context);
            var first = context.inject().getInstance(FACTORY);
            var firstService = context.inject().getInstance(SERVICE);
            insert(first, 4242);
            assertEquals(4242, selectValue(first));
            assertTrue(database.clientSessions() > baseline, "Generation A should hold pooled connections");
            assertEquals(0, database.sessionsFor(READER));

            context.destroy();
            assertFalse(first.isOpen(), "Generation A session factory remained open");
            awaitClientSessions(baseline); // every connection the framework owned is closed
            assertEquals(4242, committedValue(borrowed), "A caller-owned pool survives destroy and sees the data");
            assertEquals(4242, Integer.parseInt(database.scalar("select amount from reset_fixture")));

            // Cycle B: different login. A's committed row is still there; A's factory stays dead.
            useLogin(READER, READER_PASSWORD);
            start(context);
            var second = context.inject().getInstance(FACTORY);
            var secondService = context.inject().getInstance(SERVICE);
            assertNotSame(first, second);
            assertNotSame(firstService, secondService);
            assertEquals(4242, selectValue(second));
            assertTrue(database.sessionsFor(READER) > 0, "Generation B must connect with its own settings");
            assertThrows(ExecutionException.class, () -> insert(second, 1), "B's read only login must be enforced");
            // A stale generation can neither reach the database nor be restarted.
            assertThrows(ExecutionException.class, () -> selectValue(first));
            assertThrows(Exception.class, () -> firstService.start().await().indefinitely());
            assertEquals(2, database.sessionsFor(PostgresTest.POSTGRES_USER), "Only the keeper and the caller pool use the admin login");

            context.destroy();
            assertFalse(second.isOpen(), "Generation B session factory remained open");
            awaitClientSessions(baseline);
            assertEquals(0, database.sessionsFor(READER));
            assertEquals(1, Integer.parseInt(database.scalar("select count(*) from reset_fixture")));
            assertEquals(4242, committedValue(borrowed), "An ordinary destroy neither dropped nor altered rows");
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
        var supplied = callerPool(callerVertx);
        try {
            assertEquals(1, await(supplied.query("select 1").execute()).size());
            database.execute("insert into reset_fixture values (7)");
            int baseline = database.clientSessions();
            assertEquals(1, baseline);
            var properties = new java.util.HashMap<Object, Object>();
            properties.put("hibernate.boot.allow_jdbc_metadata_access", "false");
            properties.put("hibernate.vertx.pool", supplied);
            if (owned) properties.put(PersistenceShutdown.OWNED_POOL, supplied);
            TestModulePostgresReactive.extraPersistenceProperties = properties;

            start(context);
            var factory = context.inject().getInstance(FACTORY);
            assertEquals(7, selectValue(factory), "The factory must read through the caller supplied pool");
            assertEquals(baseline, database.clientSessions(), "No second pool was opened beside the supplied one");

            context.destroy();
            assertFalse(factory.isOpen(), "The session factory is always owned and closed");
            if (owned) {
                awaitClientSessions(0);
                assertThrows(ExecutionException.class, () -> committedValue(supplied));
            } else {
                assertEquals(baseline, database.clientSessions(), "A borrowed pool must stay connected");
                assertEquals(7, committedValue(supplied), "A borrowed pool must stay usable after destroy");
            }
            assertEquals(7, Integer.parseInt(database.scalar("select amount from reset_fixture")));
        } finally {
            try {
                await(supplied.close()); // closing again is harmless and releases a borrowed pool
            } finally {
                await(callerVertx.close());
            }
        }
    }

    /** Failed work and failed startup must release everything and must not poison the next cycle. */
    @Test
    void failedCyclesLeaveNoResourcesBehindAndDoNotBlockTheNextCycle() throws Exception {
        var context = IGuiceContext.instance();
        database.execute("insert into reset_fixture values (99)");
        assertEquals(0, database.clientSessions());

        // Cycle A: valid factory, but the login is rejected by the database.
        useLogin(PostgresTest.POSTGRES_USER, "wrong-password");
        start(context);
        var rejected = context.inject().getInstance(FACTORY);
        assertThrows(ExecutionException.class, () -> selectValue(rejected));
        context.destroy();
        assertFalse(rejected.isOpen());
        awaitClientSessions(0);

        // Cycle B: the persistence unit cannot be built at all (unknown dialect).
        useLogin(PostgresTest.POSTGRES_USER, PostgresTest.POSTGRES_PASSWORD);
        TestModulePostgresReactive.extraPersistenceProperties = Map.of(
                "hibernate.boot.allow_jdbc_metadata_access", "false", "hibernate.dialect", "no.such.Dialect");
        assertThrows(Exception.class, () -> {
            start(context);
            context.inject().getInstance(FACTORY);
        });
        context.destroy();
        awaitClientSessions(0);

        // Cycle C: correct settings. Data from before both failures is untouched.
        TestModulePostgresReactive.extraPersistenceProperties = Map.of("hibernate.boot.allow_jdbc_metadata_access", "false");
        start(context);
        var healthy = context.inject().getInstance(FACTORY);
        assertEquals(99, selectValue(healthy));
        context.destroy();
        assertFalse(healthy.isOpen());
        awaitClientSessions(0);
        assertEquals(99, Integer.parseInt(database.scalar("select amount from reset_fixture")));
    }

    /** A transaction that is still open when destroy runs is not committed and holds no connection afterwards. */
    @Test
    void destroyDuringAnOpenTransactionDiscardsUncommittedWorkAndReleasesItsConnection() throws Exception {
        var context = IGuiceContext.instance();
        database.execute("insert into reset_fixture values (5)");
        start(context);
        var factory = context.inject().getInstance(FACTORY);
        var inserted = new java.util.concurrent.CompletableFuture<Void>();
        var neverFinishes = new java.util.concurrent.CompletableFuture<Void>();
        var transaction = new java.util.concurrent.CompletableFuture<Object>();
        com.guicedee.vertx.spi.VertXPreStartup.getVertx().runOnContext(ignored -> factory.withTransaction(session ->
                        session.createNativeQuery("insert into reset_fixture values (6)").executeUpdate()
                                .invoke(() -> inserted.complete(null))
                                .chain(() -> io.smallrye.mutiny.Uni.createFrom().completionStage(neverFinishes)))
                .subscribe()
                .with(transaction::complete, transaction::completeExceptionally));
        inserted.get(10, TimeUnit.SECONDS);
        assertTrue(database.clientSessions() > 0, "The open transaction holds a pooled connection");

        context.destroy();
        assertFalse(factory.isOpen());
        awaitClientSessions(0);
        assertEquals(
                "1",
                database.scalar("select count(*) from reset_fixture"),
                "Uncommitted work from the interrupted transaction must be discarded");
        assertEquals(5, Integer.parseInt(database.scalar("select amount from reset_fixture")));
        neverFinishes.complete(null);
    }
}
