package com.guicedee.persistence;

import com.google.inject.AbstractModule;
import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.services.lifecycle.IGuicePostStartup;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.guicedinjection.GuiceContext;
import com.guicedee.persistence.annotations.EntityManager;
import com.guicedee.persistence.bind.JtaPersistModule;
import com.guicedee.persistence.bind.JtaPersistService;
import com.guicedee.persistence.implementations.VertxPersistenceModule;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Vertx;
import jakarta.persistence.EntityManagerFactory;
import jakarta.validation.constraints.NotNull;
import lombok.extern.log4j.Log4j2;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;
import org.hibernate.jpa.boot.spi.PersistenceXmlParser;
import org.hibernate.reactive.provider.ReactivePersistenceProvider;

import java.util.*;

/**
 * Base Guice module that wires a persistence unit defined in persistence.xml.
 * Implementations supply the persistence unit name and build a {@link ConnectionBaseInfo}
 * from its properties.
 */
@Log4j2
@EntityManager
public abstract class DatabaseModule<J extends DatabaseModule<J>> extends AbstractModule
        implements IGuiceModule<J>, IGuicePostStartup<J>, IGuicePreDestroy<J> {

    private static final List<PersistenceUnitDescriptor> PersistenceUnitDescriptors = new ArrayList<>();

    /**
     * Resets the cached persistence unit descriptors, allowing re-parsing on the next context boot.
     */
    public static void resetDescriptors() {
        PersistenceUnitDescriptors.clear();
    }

    /**
     * Opens a caller-owned reactive factory from an already discovered unit.
     * The caller supplies and retains a separate Vert.x pool, and must close
     * both resources. This method never replaces the installed unit or its pool.
     */
    public static EntityManagerFactory openAdditionalReactiveFactory(String unitName, Map<?, ?> properties) {
        Objects.requireNonNull(unitName, "Persistence unit name");
        Objects.requireNonNull(properties, "Persistence properties");
        var units = PersistenceUnitDescriptors.stream()
                .filter(unit -> unitName.equals(unit.getName()))
                .toList();
        if (units.size() != 1
                || !ReactivePersistenceProvider.class
                        .getName()
                        .equals(units.getFirst().getProviderClassName()))
            throw new IllegalStateException("Registered reactive persistence unit required");
        if (!(properties.get("hibernate.vertx.pool") instanceof io.vertx.sqlclient.Pool)
                || !Boolean.FALSE.equals(properties.get("hibernate.vertx.pool.shared")))
            throw new IllegalArgumentException("An explicit, nonshared Vert.x pool is required");
        return JtaPersistService.openAdditionalReactiveFactory(unitName, properties, units.getFirst());
    }

    /**
     * Parses persistence.xml resources. The persistence library owns startup and
     * shutdown of services installed by this module; applications only register
     * the IGuiceModule provider. Legacy explicit lifecycle registrations remain
     * compatible because persistence start and stop are idempotent.
     */
    public DatabaseModule() {
        if (PersistenceUnitDescriptors.isEmpty()) {
            var parser = PersistenceXmlParser.create(Map.of(), null, null);
            var urls = parser.getClassLoaderService().locateResources("META-INF/persistence.xml");
            if (urls.isEmpty()) {
                return;
            }
            PersistenceUnitDescriptors.addAll(com.guicedee.persistence.implementations.PersistenceDiagnostics.measure(
                            "persistence-xml",
                            "all",
                            () -> com.guicedee.persistence.implementations.PersistenceDescriptorParser.parse(
                                    urls, parser::parse))
                    .values());
            for (var desc : PersistenceUnitDescriptors) {
                log.debug("📋 PU Found: {}", desc.getName());
            }
        }
    }

    /**
     * Starts the persistence service after Guice startup.
     *
     * <p>Hibernate Reactive requires a valid Vert.x {@link io.vertx.core.Context} to be
     * active when the {@code EntityManagerFactory} is created, because its internal
     * reactive connection pool binds to the current context. Calling
     * {@code vertx.executeBlocking()} on the bare {@code Vertx} instance runs the
     * task on an internal worker thread with <b>no</b> associated context, which can
     * cause "No Vert.x context" errors or silent mis-binding of the pool.</p>
     *
     * <p>To avoid this we first hop onto a proper event-loop context via
     * {@code runOnContext}, then execute the blocking EMF creation from there.
     * The worker thread spawned by {@code context.executeBlocking()} inherits the
     * event-loop context, satisfying Hibernate Reactive's requirements.</p>
     *
     * @return a list of futures indicating startup completion
     */
    @Override
    public List<Uni<Boolean>> postLoad() {
        // Ensure we are on a Vert.x context before creating the EntityManagerFactory.
        // runOnContext places us on an event-loop; executeBlocking from that context
        // then runs the blocking work on a worker thread that still has a valid Context.
        JtaPersistService ps = (JtaPersistService)
                IGuiceContext.get(Key.get(PersistService.class, Names.named(getPersistenceUnitName())));
        return List.of(ps.start()
                .replaceWith(true)
                .onFailure()
                .invoke(t -> log.error(
                        "❌ Failed to start PersistService for PU '{}': {}",
                        getPersistenceUnitName(),
                        t.getMessage(),
                        t)));
    }

    /**
     * Stops the persistence service during shutdown.
     */
    @Override
    public void onDestroy() {
        try {
            new PersistenceShutdown().onDestroy();
        } finally {
            resetDescriptors();
            JtaPersistModule.reset();
            VertxPersistenceModule.reset();
        }
    }

    @Override
    public Integer shutdownSortOrder() {
        return Integer.MAX_VALUE - 1000;
    }

    /**
     * Configures module bindings for the persistence unit.
     */
    @Override
    protected void configure() {
        log.debug("📋 Loading Database Module - {} - {}", getClass().getName(), getPersistenceUnitName());
        Properties jdbcProperties = getJDBCPropertiesMap();
        PersistenceUnitDescriptor pu = getPersistenceUnit();
        if (pu == null) {
            log.error(
                    "❌ Unable to register persistence unit with name {} - No persistence unit containing this name was found.",
                    getPersistenceUnitName());
            return;
        }
        @SuppressWarnings("unchecked")
        Set<IPropertiesEntityManagerReader<?>> entityManagerReaders = (Set) IGuiceContext.instance()
                .getLoader(
                        IPropertiesEntityManagerReader.class,
                        true,
                        ServiceLoader.load(IPropertiesEntityManagerReader.class));
        for (IPropertiesEntityManagerReader<?> entityManagerReader : entityManagerReaders) {
            if (!entityManagerReader.applicable(pu)) {
                continue;
            }
            Map<String, String> output = entityManagerReader.processProperties(pu, jdbcProperties);
            if (output != null && !output.isEmpty()) {
                jdbcProperties.putAll(output);
            }
        }
        try {
            ConnectionBaseInfo connectionBaseInfo = getConnectionBaseInfo(pu, jdbcProperties);
            PersistenceShutdown.registerOwnedPool(jdbcProperties);
            connectionBaseInfo.populateFromProperties(pu, jdbcProperties);
            String jdbcUrl = connectionBaseInfo.getJdbcUrl();
            // Hibernate Reactive's Oracle parser expects @host:port/service, while
            // JDBC consumers use the standard @//host:port/service syntax.
            String persistenceUrl = connectionBaseInfo.isReactive() && jdbcUrl.startsWith("jdbc:oracle:thin:@//")
                    ? "jdbc:oracle:thin:@" + jdbcUrl.substring("jdbc:oracle:thin:@//".length())
                    : jdbcUrl;
            jdbcProperties.put("hibernate.connection.url", persistenceUrl);
            connectionBaseInfo.setUrl(jdbcUrl);

            if (connectionBaseInfo.getJndiName() == null) {
                connectionBaseInfo.setJndiName(getJndiMapping());
            }
            log.info("💾 {} - Connection Base Info Final - {}", getPersistenceUnitName(), connectionBaseInfo);
            connectionBaseInfo.setPersistenceUnitName(getPersistenceUnitName());
            // Hibernate owns its configured pool. A speculative pool created here is
            // neither handed to Hibernate nor retained for shutdown. Named SQL clients
            // are obtained lazily through VertxPersistenceModule when requested.
            var emAnnos = getClass().getAnnotationsByType(EntityManager.class);
            if (emAnnos.length > 0) {
                JtaPersistModule jpaModule =
                        new JtaPersistModule(getPersistenceUnitName(), connectionBaseInfo, emAnnos[0]);
                jpaModule.properties(jdbcProperties).persistenceUnit(pu);
                install(jpaModule);
                VertxPersistenceModule.getConnectionModules().put(connectionBaseInfo, jpaModule);
            } else {
                throw new IllegalStateException(String.format(
                        "No EntityManager annotation found on class %s",
                        getClass().getName()));
            }
        } catch (RuntimeException | LinkageError failure) {
            log.error("❌ Unable to load DB Module [{}] - {}", pu.getName(), failure.getMessage(), failure);
        }
    }

    /**
     * Returns the persistence unit name as defined in persistence.xml.
     *
     * @return the persistence unit name to load
     */
    @NotNull
    protected abstract String getPersistenceUnitName();

    /**
     * Builds connection base info from a persistence unit and properties.
     *
     * @param unit               The persistence unit descriptor
     * @param filteredProperties properties derived from persistence.xml and overrides
     * @return the connection base info for this unit
     */
    @NotNull
    protected abstract ConnectionBaseInfo getConnectionBaseInfo(
            PersistenceUnitDescriptor unit, Properties filteredProperties);

    /**
     * Finds the persistence unit descriptor matching {@link #getPersistenceUnitName()}.
     *
     * @return the descriptor or null when not found
     */
    private PersistenceUnitDescriptor getPersistenceUnit() {
        for (PersistenceUnitDescriptor PersistenceUnitDescriptor : PersistenceUnitDescriptors) {
            if (PersistenceUnitDescriptor.getName().equals(getPersistenceUnitName())) {
                return PersistenceUnitDescriptor;
            }
        }
        return null;
    }

    /**
     * Builds a properties map for the active persistence unit.
     *
     * @return the persistence unit properties
     */
    @NotNull
    private Properties getJDBCPropertiesMap() {
        Properties jdbcProperties = new Properties();
        configurePersistenceUnitProperties(getPersistenceUnit(), jdbcProperties);
        return jdbcProperties;
    }

    /**
     * Returns the JNDI mapping name to use when not specified by the connection info.
     *
     * @return the JNDI mapping name, or null to skip
     */
    protected String getJndiMapping() {
        return null;
    }

    /**
     * Builds a property map from persistence unit properties, resolving system substitutions.
     *
     * @param pu             The persistence unit
     * @param jdbcProperties The final properties map
     */
    protected void configurePersistenceUnitProperties(PersistenceUnitDescriptor pu, Properties jdbcProperties) {
        if (pu != null) {
            try {
                for (Object o : pu.getProperties().keySet()) {
                    String key = o.toString();
                    String value = pu.getProperties().get(o).toString();
                    jdbcProperties.put(key, value);
                }
            } catch (RuntimeException t) {
                log.error("❌ Unable to load persistence unit properties for [{}]", pu.getName(), t);
            }
        }
    }

    @Override
    public Integer sortOrder() {
        return 50;
    }
}
