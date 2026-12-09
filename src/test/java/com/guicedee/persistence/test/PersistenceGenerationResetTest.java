package com.guicedee.persistence.test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.guicedee.persistence.DatabaseModule;
import com.guicedee.persistence.PersistService;
import com.guicedee.persistence.PersistenceShutdown;
import com.guicedee.persistence.bind.JtaPersistModule;
import com.guicedee.persistence.bind.JtaPersistService;
import com.guicedee.persistence.implementations.VertxPersistenceModule;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.hibernate.reactive.mutiny.Mutiny;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Generation (cycle A then cycle B) semantics of the persistence lifecycle with different
 * settings, independent of any database server. Real databases are covered by
 * {@link EmbeddedReactiveResetTest} and the vendor container tests.
 */
class PersistenceGenerationResetTest {
    @BeforeEach
    @AfterEach
    void freshGeneration() throws Exception {
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        new PersistenceShutdown().onStartup();
        VertxPersistenceModule.reset();
    }

    /** Builds the injected factory from the generation's own properties. */
    static final class Generation extends JtaPersistService {
        final EntityManagerFactory factory = mock(EntityManagerFactory.class);
        final Mutiny.SessionFactory sessions = mock(Mutiny.SessionFactory.class);

        Generation(Map<?, ?> settings) {
            super("generation-fixture", settings);
            when(factory.isOpen()).thenReturn(true);
            when(factory.unwrap(Mutiny.SessionFactory.class)).thenReturn(sessions);
        }

        @Override
        protected EntityManagerFactory createFactory() {
            return factory;
        }
    }

    private static void started(Generation generation) throws Exception {
        generation.start().subscribeAsCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static Pool pool() {
        var pool = mock(Pool.class);
        when(pool.close()).thenReturn(Future.succeededFuture());
        return pool;
    }

    @Test
    void eachGenerationOwnsItsOwnFactoryAndStaleSessionsCannotCrossGenerations() throws Exception {
        var a = new Generation(Map.of("hibernate.connection.username", "login-a"));
        PersistenceShutdown.register(a);
        started(a);
        var staleSessions = a.getSessionFactoryProvider().get();
        assertSame(a.sessions, staleSessions);

        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        verify(a.factory, times(1)).close();

        new PersistenceShutdown().onStartup();
        var b = new Generation(Map.of("hibernate.connection.username", "login-b"));
        PersistenceShutdown.register(b);
        started(b);
        assertNotSame(a.getPersistenceProperties(), b.getPersistenceProperties());
        assertNotEquals(a.getPersistenceProperties(), b.getPersistenceProperties());
        assertSame(b.sessions, b.getSessionFactoryProvider().get());
        verify(b.factory, never()).close();

        // The retired generation can neither restart nor hand a session factory to a caller again.
        assertThrows(
                ExecutionException.class,
                () -> a.start().subscribeAsCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertThrows(RuntimeException.class, () -> a.getSessionFactoryProvider().get());
        verify(a.factory, times(1)).close();

        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        verify(b.factory, times(1)).close();
        verify(a.factory, times(1)).close();
    }

    @Test
    void closeForgetsEveryRegistrationSoTheNextGenerationStartsEmpty() throws Exception {
        var a = new Generation(Map.of());
        PersistenceShutdown.register(a);
        VertxPersistenceModule.getConnectionModules()
                .put(mock(com.guicedee.persistence.ConnectionBaseInfo.class), mock(JtaPersistModule.class));
        VertxPersistenceModule.getEntityManagerAnnotations().put("stale", null);
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);

        assertTrue(VertxPersistenceModule.getConnectionModules().isEmpty());
        assertTrue(VertxPersistenceModule.getEntityManagerAnnotations().isEmpty());
        assertTrue(VertxPersistenceModule.getSqlClientMap().isEmpty());
        // The discovered descriptors were dropped: no unit may be reached from the previous generation.
        assertThrows(
                IllegalStateException.class,
                () -> DatabaseModule.openAdditionalReactiveFactory("generation-fixture", Map.of(
                        "hibernate.vertx.pool", mock(Pool.class), "hibernate.vertx.pool.shared", false)));

        // Nothing can join the retired generation; the next one begins on the pre-startup hook.
        assertThrows(IllegalStateException.class, () -> PersistenceShutdown.register(new Generation(Map.of())));
        assertTrue(new PersistenceShutdown().onStartup().getFirst().succeeded());
        var b = new Generation(Map.of());
        PersistenceShutdown.register(b);
        for (var operation : new com.guicedee.persistence.PersistenceStartup().postLoad())
            operation.subscribeAsCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        verify(a.factory, never()).close(); // never started, so nothing to close
        assertSame(b.sessions, b.getSessionFactoryProvider().get());
    }

    @Test
    void ownedPoolsFromOneGenerationCloseAndBorrowedPoolsSurviveIntoTheNext() throws Exception {
        var borrowed = pool();
        var ownedByA = pool();
        var ownedByB = pool();
        // Cycle A: one borrowed, one owned pool.
        PersistenceShutdown.registerOwnedPool(Map.of("hibernate.vertx.pool", borrowed));
        PersistenceShutdown.registerOwnedPool(Map.of("hibernate.vertx.pool", ownedByA, PersistenceShutdown.OWNED_POOL, ownedByA));
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        verify(ownedByA, times(1)).close();
        verify(borrowed, never()).close();

        // Cycle B: the same borrowed pool is lent again and is still never closed by the framework.
        new PersistenceShutdown().onStartup();
        PersistenceShutdown.registerOwnedPool(Map.of("hibernate.vertx.pool", borrowed));
        PersistenceShutdown.registerOwnedPool(Map.of("hibernate.vertx.pool", ownedByB, PersistenceShutdown.OWNED_POOL, ownedByB));
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        verify(ownedByB, times(1)).close();
        verify(ownedByA, times(1)).close(); // generation A's pool is not closed twice
        verify(borrowed, never()).close();
    }

    @Test
    void anOwnedPoolRegisteredAfterShutdownBeganIsClosedImmediately() throws Exception {
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        var late = pool();
        assertThrows(IllegalStateException.class, () -> PersistenceShutdown.registerOwnedPool(
                Map.of("hibernate.vertx.pool", late, PersistenceShutdown.OWNED_POOL, late)));
        verify(late, times(1)).close();
    }

    @Test
    void aFailingGenerationStillClosesOwnedPoolsAndTheNextGenerationStartsClean() throws Exception {
        var owned = pool();
        var failing = mock(PersistService.class);
        when(failing.stop()).thenReturn(io.smallrye.mutiny.Uni.createFrom().failure(new IllegalStateException("fixture")));
        PersistenceShutdown.register(failing);
        PersistenceShutdown.registerOwnedPool(Map.of("hibernate.vertx.pool", owned, PersistenceShutdown.OWNED_POOL, owned));
        assertThrows(ExecutionException.class, () -> PersistenceShutdown.close().get(5, TimeUnit.SECONDS));
        verify(owned, times(1)).close();

        new PersistenceShutdown().onStartup();
        var next = new Generation(Map.of());
        PersistenceShutdown.register(next);
        started(next);
        PersistenceShutdown.close().get(5, TimeUnit.SECONDS);
        verify(next.factory, times(1)).close();
        verify(failing, times(1)).stop();
    }
}
