package com.guicedee.persistence.test;

import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import io.vertx.cassandra.CassandraClient;
import lombok.extern.log4j.Log4j2;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.CassandraContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for Cassandra support using Testcontainers.
 * <p>
 * Starts a Cassandra container, configures the {@link TestCassandraModule} via system properties,
 * boots the Guiced context, and verifies that:
 * <ol>
 *   <li>A {@link CassandraClient} is properly bound and injectable</li>
 *   <li>CQL queries can be executed</li>
 *   <li>Data can be inserted and retrieved</li>
 * </ol>
 */
@Testcontainers
@Log4j2
public class CassandraTest {

    @Container
    private static final CassandraContainer<?> cassandraContainer =
            new CassandraContainer<>("cassandra:4.1").withStartupTimeout(Duration.ofMinutes(3));

    @BeforeAll
    public static void setup() {
        IGuiceContext.contexts.clear();
        IGuiceContext.registerModuleForScanning.clear();
        IGuiceContext.modules.clear();
        IGuiceContext.allLoadedServices.clear();

        cassandraContainer.start();

        System.setProperty("cassandra.host", cassandraContainer.getHost());
        System.setProperty("cassandra.port", String.valueOf(cassandraContainer.getMappedPort(9042)));

        log.info(
                "Cassandra container started at {}:{}",
                cassandraContainer.getHost(),
                cassandraContainer.getMappedPort(9042));
    }

    @Test
    public void testCassandraClientBinding() {
        IGuiceContext.registerModule(CassandraTest.class);
        IGuiceContext.getContext().inject();

        CassandraClient namedClient = IGuiceContext.get(Key.get(CassandraClient.class, Names.named("testCassandra")));
        assertNotNull(namedClient, "CassandraClient @Named(\"testCassandra\") should not be null");

        CassandraClient defaultClient = IGuiceContext.get(CassandraClient.class);
        assertNotNull(defaultClient, "Default CassandraClient should not be null");

        log.info("✅ CassandraClient successfully injected");
    }

    @Test
    public void testExecuteQuery() throws Exception {
        IGuiceContext.registerModule(CassandraTest.class);
        IGuiceContext.getContext().inject();

        CassandraClient client = IGuiceContext.get(CassandraClient.class);
        assertNotNull(client);

        // Every step must succeed; a failure is a test failure rather than a logged message.
        client.execute("CREATE KEYSPACE IF NOT EXISTS test_ks WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1}")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        client.execute("CREATE TABLE IF NOT EXISTS test_ks.books (id text PRIMARY KEY, title text, author text)")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        client.execute("INSERT INTO test_ks.books (id, title, author) VALUES ('1', 'The Hobbit', 'J. R. R. Tolkien')")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        var rows = client.executeWithFullFetch("SELECT * FROM test_ks.books WHERE id = '1'")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        assertFalse(rows.isEmpty(), "Should have at least one row");
        assertEquals("The Hobbit", rows.get(0).getString("title"));
        assertEquals("J. R. R. Tolkien", rows.get(0).getString("author"));
        log.info("Query result: title={}, author={}", rows.get(0).getString("title"), rows.get(0).getString("author"));
    }
    /** Destroy closes the framework's client, committed data survives into the next generation, and A's client stays dead. */
    @Test
    public void destroyClosesClientAndDataSurvivesIntoTheNextGeneration() throws Exception {
        var context = IGuiceContext.instance();
        context.destroy();
        IGuiceContext.registerModule(CassandraTest.class);
        context.inject();
        CassandraClient first = IGuiceContext.get(CassandraClient.class);
        first.execute("CREATE KEYSPACE IF NOT EXISTS reset_ks WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1}")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        first.execute("CREATE TABLE IF NOT EXISTS reset_ks.fixture (id text PRIMARY KEY, payload text)")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        first.execute("INSERT INTO reset_ks.fixture (id, payload) VALUES ('1', 'committed-A')")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        assertTrue(first.isConnected(), "Generation A is connected before destroy");

        context.destroy();
        assertFalse(first.isConnected(), "Destroy closed generation A's client");
        assertThrows(Exception.class, () -> first.execute("SELECT * FROM reset_ks.fixture")
                .toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS), "A's client cannot be reused");

        IGuiceContext.registerModule(CassandraTest.class);
        context.inject();
        CassandraClient second = IGuiceContext.get(CassandraClient.class);
        assertNotSame(first, second);
        var rows = second.executeWithFullFetch("SELECT payload FROM reset_ks.fixture WHERE id = '1'")
                .toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
        assertEquals("committed-A", rows.get(0).getString("payload"), "Data committed by A survived destroy");
        context.destroy();
        assertFalse(second.isConnected(), "Destroy closed generation B's client");
    }
}
