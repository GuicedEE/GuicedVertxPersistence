/*
 * Copyright (C) 2010 Google, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.guicedee.persistence.bind;

import com.google.inject.Provider;
import com.guicedee.persistence.PersistService;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;
import org.hibernate.cfg.AccessorSettings;
import org.hibernate.reactive.mutiny.Mutiny;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;
import org.hibernate.reactive.provider.ReactivePersistenceProvider;
import org.hibernate.reactive.provider.internal.ReactiveEntityManagerFactoryBuilder;
import com.guicedee.persistence.implementations.PersistenceDiagnostics;

import java.time.Duration;
import java.util.Map;

/**
 * Manages lifecycle for a JPA {@link EntityManagerFactory} backed by a persistence unit.
 */
@Log4j2
public class JtaPersistService implements PersistService {
    private final String persistenceUnitName;
    private final PersistenceUnitDescriptor descriptor;

    @Getter
    private final Map<?, ?> persistenceProperties;

    /**
     * Creates a persistence service for the given unit and properties.
     *
     * @param persistenceUnitName   the JPA persistence unit name
     * @param persistenceProperties properties used to create the factory
     */
    public JtaPersistService(String persistenceUnitName, Map<?, ?> persistenceProperties) {
        this(persistenceUnitName, persistenceProperties, null);
    }

    public JtaPersistService(
            String persistenceUnitName, Map<?, ?> persistenceProperties, PersistenceUnitDescriptor descriptor) {
        log.debug("📋 Creating JtaPersistService for persistence unit: '{}'", persistenceUnitName);
        this.persistenceUnitName = persistenceUnitName;
        this.descriptor = descriptor;
        this.persistenceProperties = persistenceProperties;
        sessionFactoryProvider = new SessionFactoryProvider(this);
    }

    private volatile EntityManagerFactory emFactory;
    private volatile Mutiny.SessionFactory sessionFactory;

    @Getter
    private final Provider<Mutiny.SessionFactory> sessionFactoryProvider;

    private java.util.concurrent.CompletableFuture<Void> starting;
    private java.util.concurrent.CompletableFuture<Void> stopping;
    private boolean stopRequested;

    /** One subscribed factory creation, with stop/start races resolved before readiness. */
    @Override
    public Uni<Void> start() {
        return Uni.createFrom().completionStage(this::startOnce);
    }

    private synchronized java.util.concurrent.CompletableFuture<Void> startOnce() {
        if (stopRequested)
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("Persistence is stopped"));
        if (starting != null) return starting;
        starting = new java.util.concurrent.CompletableFuture<>();
        Runnable initialize = () -> {
            try {
                EntityManagerFactory created = createFactory();
                synchronized (this) {
                    emFactory = created;
                }
                Mutiny.SessionFactory reactive = created.unwrap(Mutiny.SessionFactory.class);
                synchronized (this) {
                    sessionFactory = reactive;
                    if (stopRequested)
                        starting.completeExceptionally(new IllegalStateException("Persistence stopped during startup"));
                    else starting.complete(null);
                }
            } catch (Throwable failed) {
                try {
                    closeFactory();
                } catch (Throwable cleanup) {
                    failed.addSuppressed(cleanup);
                }
                starting.completeExceptionally(failed);
            }
        };
        var context = io.vertx.core.Vertx.currentContext();
        if (context != null) {
            try {
                context.executeBlocking(
                                () -> {
                                    initialize.run();
                                    return null;
                                },
                                false)
                        .onFailure(starting::completeExceptionally);
            } catch (Throwable failed) {
                starting.completeExceptionally(failed);
            }
        } else Thread.ofVirtual().name("guicedee-persistence-start").start(initialize);
        return starting;
    }
    /** Reuse the normal builder without publishing or replacing a configured persistence service. */
    public static EntityManagerFactory openAdditionalReactiveFactory(
            String persistenceUnitName, Map<?, ?> properties, PersistenceUnitDescriptor descriptor) {
        java.util.Objects.requireNonNull(descriptor, "Already resolved reactive descriptor");
        if (!persistenceUnitName.equals(descriptor.getName())
                || !ReactivePersistenceProvider.class.getName().equals(descriptor.getProviderClassName())
                || properties.containsKey("jakarta.persistence.provider")
                || properties.containsKey("javax.persistence.provider")
                || !(properties.get("hibernate.vertx.pool") instanceof io.vertx.sqlclient.Pool)
                || !Boolean.FALSE.equals(properties.get("hibernate.vertx.pool.shared")))
            throw new IllegalArgumentException("Unexpected additional reactive descriptor or provider override");
        return new JtaPersistService(persistenceUnitName, properties, descriptor).createFactory();
    }

    /** Build with the descriptor selected by this persistence service. */
    protected EntityManagerFactory createFactory() {
        if (persistenceProperties == null) throw new IllegalStateException("Persistence properties are required");
        var properties = new java.util.HashMap<Object, Object>(persistenceProperties);
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            // Hibernate's generated accessor strategy defines classes at runtime.
            properties.putIfAbsent(AccessorSettings.ACCESSOR_STRATEGY,
                    System.getProperty(AccessorSettings.ACCESSOR_STRATEGY, "reflection"));
        }
        if (properties.containsKey("hibernate.vertx.pool")) {
            if (!(properties.get("hibernate.vertx.pool") instanceof io.vertx.sqlclient.Pool)
                    || properties.containsKey("hibernate.vertx.pool.class"))
                throw new IllegalArgumentException("Invalid or conflicting shared Vertx SQL pool configuration");
            // Hibernate accepts a ReactiveConnectionPool through pool.class, not a raw Vertx pool.
            properties.put(
                    "hibernate.vertx.pool.class",
                    com.guicedee.persistence.implementations.SharedReactiveConnectionPool.class);
        }
        // DatabaseModule has already located and parsed this unit. Passing the descriptor
        // into the same Reactive builder avoids provider probing and a second XML parse.
        // Preserve the JPA route for direct callers and explicitly selected custom providers.
        Object provider = properties.getOrDefault(
                "jakarta.persistence.provider",
                properties.getOrDefault(
                        "javax.persistence.provider", descriptor == null ? "" : descriptor.getProviderClassName()));
        if (descriptor != null && ReactivePersistenceProvider.class.getName().equals(provider)) {
            // This descriptor came from DatabaseModule's default loader. Only this
            // known loader arrangement permits lazy discovery without instantiating
            // providers from an application's custom Hibernate classloader service.
            properties.put(
                    "guicedee.persistence.standard_loader",
                    descriptor.getClassLoader() == null
                            && !properties.containsKey("hibernate.classLoaders")
                            && Thread.currentThread().getContextClassLoader()
                                    == org.hibernate.bytecode.spi.BytecodeProvider.class.getClassLoader());
            var builder = PersistenceDiagnostics.measure(
                    "metadata-bootstrap",
                    persistenceUnitName,
                    () -> new ReactiveEntityManagerFactoryBuilder(descriptor, properties));
            PersistenceDiagnostics.measure("mapping-model", persistenceUnitName, builder::metadata);
            return PersistenceDiagnostics.measure("session-factory", persistenceUnitName, builder::build);
        }
        return PersistenceDiagnostics.measure(
                "jpa-bootstrap",
                persistenceUnitName,
                () -> Persistence.createEntityManagerFactory(persistenceUnitName, properties));
    }
    /** Terminal, idempotent stop. Subscription waits for in-flight creation and closes the factory once. */
    @Override
    public synchronized Uni<Void> stop() {
        stopRequested = true;
        return Uni.createFrom().completionStage(this::stopOnce);
    }

    private synchronized java.util.concurrent.CompletableFuture<Void> stopOnce() {
        if (stopping != null) return stopping;
        stopping = new java.util.concurrent.CompletableFuture<>();
        var startup = starting == null ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null) : starting;
        startup.whenComplete((ignored, failedStartup) -> Thread.ofVirtual()
                .name("guicedee-persistence-stop")
                .start(() -> {
                    try {
                        closeFactory();
                        stopping.complete(null);
                    } catch (Throwable failed) {
                        stopping.completeExceptionally(failed);
                    }
                }));
        return stopping;
    }

    private void closeFactory() {
        EntityManagerFactory owned;
        synchronized (this) {
            owned = emFactory;
            emFactory = null;
            sessionFactory = null;
        }
        // The Mutiny wrapper and EMF refer to the same underlying factory. Close its owner once.
        if (owned != null && owned.isOpen()) owned.close();
    }

    /**
     * Guice provider that exposes the EntityManagerFactory for the persistence unit.
     */
    public static class EntityManagerFactoryProvider implements Provider<EntityManagerFactory> {
        private static final org.apache.logging.log4j.Logger log =
                org.apache.logging.log4j.LogManager.getLogger(EntityManagerFactoryProvider.class);
        private final JtaPersistService emProvider;

        /**
         * Creates the provider backed by the given persistence service.
         *
         * @param emProvider the persistence service providing the factory
         */
        public EntityManagerFactoryProvider(JtaPersistService emProvider) {
            this.emProvider = emProvider;
            log.debug(
                    "📋 Created EntityManagerFactoryProvider for persistence unit: '{}'",
                    emProvider.persistenceUnitName);
        }

        /**
         * Returns the EntityManagerFactory instance.
         *
         * @return the EntityManagerFactory
         */
        @Override
        public EntityManagerFactory get() {
            log.trace(
                    "📋 Provider requested EntityManagerFactory for persistence unit: '{}'",
                    emProvider.persistenceUnitName);
            assert null != emProvider.emFactory
                    : "EntityManagerFactory is null for persistence unit: " + emProvider.persistenceUnitName;
            log.trace("📤 Providing EntityManagerFactory for persistence unit: '{}'", emProvider.persistenceUnitName);
            return emProvider.emFactory;
        }
    }
    /**
     * Guice provider that exposes the EntityManagerFactory for the persistence unit.
     */
    public static class SessionFactoryProvider implements Provider<Mutiny.SessionFactory> {
        private static final org.apache.logging.log4j.Logger log =
                org.apache.logging.log4j.LogManager.getLogger(SessionFactoryProvider.class);
        private final JtaPersistService emProvider;

        /**
         * Creates the provider backed by the given persistence service.
         *
         * @param emProvider the persistence service providing the factory
         */
        public SessionFactoryProvider(JtaPersistService emProvider) {
            this.emProvider = emProvider;
            log.debug("📋 Created SessionFactoryProvider for persistence unit: '{}'", emProvider.persistenceUnitName);
        }

        /**
         * Returns the EntityManagerFactory instance.
         *
         * @return the EntityManagerFactory
         */
        @Override
        public Mutiny.SessionFactory get() {
            log.trace(
                    "📋 Provider requested SessionFactoryProvider for persistence unit: '{}'",
                    emProvider.persistenceUnitName);
            if (emProvider.sessionFactory == null) {
                emProvider.start().await().atMost(Duration.ofMinutes(2));
            }
            assert null != emProvider.sessionFactory
                    : "SessionFactoryProvider is null for persistence unit: " + emProvider.persistenceUnitName;
            log.trace("📤 Providing SessionFactoryProvider for persistence unit: '{}'", emProvider.persistenceUnitName);
            return emProvider.sessionFactory;
        }
    }
}
