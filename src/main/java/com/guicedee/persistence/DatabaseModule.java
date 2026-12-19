package com.guicedee.persistence;

import com.google.inject.AbstractModule;
import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.client.utils.Discovery;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.services.lifecycle.IGuicePostStartup;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.persistence.annotations.EntityManager;
import com.guicedee.persistence.bind.JtaPersistModule;
import com.guicedee.persistence.bind.JtaPersistService;
import com.guicedee.persistence.implementations.VertxPersistenceModule;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.EntityManagerFactory;
import jakarta.validation.constraints.NotNull;
import jakarta.persistence.PersistenceUnitTransactionType;
import org.hibernate.boot.archive.internal.StandardArchiveDescriptorFactory;
import org.hibernate.boot.archive.spi.ArchiveDescriptorFactory;
import org.hibernate.boot.scan.spi.ScanningContext;
import org.hibernate.boot.scan.spi.ScanningProvider;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.hibernate.jpa.boot.internal.ParsedPersistenceXmlDescriptor;
import lombok.extern.log4j.Log4j2;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;
import org.hibernate.jpa.boot.spi.PersistenceXmlParser;
import org.hibernate.reactive.provider.ReactivePersistenceProvider;

import java.util.*;

/**
 * Base Guice module that wires a persistence unit optionally defined in persistence.xml.
 * Implementations supply the persistence unit name and build a {@link ConnectionBaseInfo}
 * from its properties.
 */
@Log4j2
@EntityManager
public abstract class DatabaseModule<J extends DatabaseModule<J>> extends AbstractModule
        implements IGuiceModule<J>, IGuicePostStartup<J>, IGuicePreDestroy<J> {

    private static final Map<String, ParsedPersistenceXmlDescriptor> UNITS = new HashMap<>();
    private static boolean descriptorsLoaded;

    /**
     * Resets the cached persistence unit descriptors, allowing re-parsing on the next context boot.
     */
    public static synchronized void resetDescriptors() {
        UNITS.clear();
        descriptorsLoaded = false;
    }

    /**
     * Opens a caller-owned reactive factory from an already discovered unit.
     * The caller supplies and retains a separate Vert.x pool, and must close
     * both resources. This method never replaces the installed unit or its pool.
     */
    public static EntityManagerFactory openAdditionalReactiveFactory(String unitName, Map<?, ?> properties) {
        Objects.requireNonNull(unitName, "Persistence unit name");
        Objects.requireNonNull(properties, "Persistence properties");
        ParsedPersistenceXmlDescriptor unit;
        synchronized (DatabaseModule.class) {
            unit = UNITS.get(unitName);
        }
        if (unit == null || !ReactivePersistenceProvider.class.getName().equals(unit.getProviderClassName()))
            throw new IllegalStateException("Registered reactive persistence unit required");
        if (!(properties.get("hibernate.vertx.pool") instanceof io.vertx.sqlclient.Pool)
                || !Boolean.FALSE.equals(properties.get("hibernate.vertx.pool.shared")))
            throw new IllegalArgumentException("An explicit, nonshared Vert.x pool is required");
        return JtaPersistService.openAdditionalReactiveFactory(unitName, properties, unit);
    }

    /**
     * Parses persistence.xml resources. The persistence library owns startup and
     * shutdown of services installed by this module; applications only register
     * the IGuiceModule provider. Legacy explicit lifecycle registrations remain
     * compatible because persistence start and stop are idempotent.
     */
    public DatabaseModule() {
        loadDescriptors();
    }

    private static synchronized void loadDescriptors() {
        if (descriptorsLoaded) return;
        var parser = PersistenceXmlParser.create(Map.of(), null, null);
        var urls = parser.getClassLoaderService().locateResources("META-INF/persistence.xml");
        if (!urls.isEmpty()) {
            var parsed = com.guicedee.persistence.implementations.PersistenceDiagnostics.measure(
                    "persistence-xml", "all",
                    () -> com.guicedee.persistence.implementations.PersistenceDescriptorParser.parse(urls, parser::parse));
            parsed.forEach((name, unit) -> UNITS.put(name, (ParsedPersistenceXmlDescriptor) unit));
        }
        descriptorsLoaded = true;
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
        var pu = getPersistenceUnit();
        Properties jdbcProperties = new Properties();
        configurePersistenceUnitProperties(pu, jdbcProperties);
        applyPropertyDefaults(jdbcProperties);
        var deferred = new ArrayList<IPropertiesEntityManagerReader<?>>();
        @SuppressWarnings("unchecked")
        Set<IPropertiesEntityManagerReader<?>> entityManagerReaders = (Set) IGuiceContext.instance()
                .getLoader(
                        IPropertiesEntityManagerReader.class,
                        true,
                        ServiceLoader.load(IPropertiesEntityManagerReader.class));
        for (IPropertiesEntityManagerReader<?> entityManagerReader : entityManagerReaders) {
            if (!entityManagerReader.applicable(pu)) {
                deferred.add(entityManagerReader);
            } else {
                applyReader(entityManagerReader, pu, jdbcProperties);
            }
        }
        try {
            String provider = jdbcProperties.getProperty("jakarta.persistence.provider",
                    jdbcProperties.getProperty("javax.persistence.provider", pu.getProviderClassName()));
            boolean defaultProvider = provider == null || provider.isBlank();
            String reactiveProvider = ReactivePersistenceProvider.class.getName();
            String ormProvider = HibernatePersistenceProvider.class.getName();
            boolean reactive = defaultProvider
                    ? Boolean.parseBoolean(jdbcProperties.getProperty("hibernate.reactive", "true"))
                    : reactiveProvider.equals(provider);
            jdbcProperties.putIfAbsent("hibernate.reactive", Boolean.toString(reactive));
            pu.setProviderClassName(defaultProvider ? (reactive ? reactiveProvider : ormProvider) : provider);

            ConnectionBaseInfo connectionBaseInfo = getConnectionBaseInfo(pu, jdbcProperties);
            Objects.requireNonNull(connectionBaseInfo, "DatabaseModule must supply connection information");
            if (defaultProvider && !connectionBaseInfo.isReactive()) {
                pu.setProviderClassName(ormProvider);
                jdbcProperties.put("hibernate.reactive", "false");
            } else if (ormProvider.equals(pu.getProviderClassName()) || reactiveProvider.equals(pu.getProviderClassName())) {
                connectionBaseInfo.setReactive(reactive);
            }
            PersistenceShutdown.registerOwnedPool(jdbcProperties);
            if (ormProvider.equals(pu.getProviderClassName()) || reactiveProvider.equals(pu.getProviderClassName())) {
                discoverClasses(pu, jdbcProperties);
            }
            connectionBaseInfo.populateFromProperties(pu, jdbcProperties);
            String jdbcUrl = connectionBaseInfo.getJdbcUrl();
            // Hibernate Reactive's Oracle parser expects @host:port/service, while
            // JDBC consumers use the standard @//host:port/service syntax.
            String persistenceUrl = connectionBaseInfo.isReactive() && jdbcUrl.startsWith("jdbc:oracle:thin:@//")
                    ? "jdbc:oracle:thin:@" + jdbcUrl.substring("jdbc:oracle:thin:@//".length())
                    : jdbcUrl;
            jdbcProperties.put("hibernate.connection.url", persistenceUrl);
            connectionBaseInfo.setUrl(jdbcUrl);
            for (var reader : deferred) {
                if (reader.applicableToJdbcUrl(persistenceUrl)) applyReader(reader, pu, jdbcProperties);
            }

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
     * Returns the persistence unit name, whether or not declared in persistence.xml.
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
     * @return the XML descriptor or an in-memory unit rooted at this module
     */
    private ParsedPersistenceXmlDescriptor getPersistenceUnit() {
        String name = Objects.requireNonNull(getPersistenceUnitName(), "Persistence unit name");
        synchronized (DatabaseModule.class) {
            loadDescriptors();
            var existing = UNITS.get(name);
            if (existing != null) return existing;
            var source = getClass().getProtectionDomain().getCodeSource();
            var unit = new ParsedPersistenceXmlDescriptor(source == null ? null : source.getLocation());
            unit.setName(name);
            unit.setTransactionType(PersistenceUnitTransactionType.RESOURCE_LOCAL);
            unit.setExcludeUnlistedClasses(false);
            UNITS.put(name, unit);
            return unit;
        }
    }

    // Hibernate 8's direct descriptor builder consumes the managed names without scanning the root.
    private void discoverClasses(ParsedPersistenceXmlDescriptor unit, Properties settings) {
        if (unit.isExcludeUnlistedClasses()) return;
        // Native Image collapses code sources into the executable. Its resource: URLs are
        // not archive roots. Keep explicit discovery scoped to the database module instead.
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            addNativeClasses(unit, getClass().getModule(), Discovery.registeredClasses());
            return;
        }
        var root = unit.getPersistenceUnitRootUrl();
        if (root == null) return;
        var context = new ScanningContext() {
            @Override
            public Map<Object, Object> getProperties() {
                return settings;
            }

            @Override
            public ArchiveDescriptorFactory getArchiveDescriptorFactory() {
                return StandardArchiveDescriptorFactory.INSTANCE;
            }
        };
        ServiceLoader.load(ScanningProvider.class).findFirst().ifPresent(provider -> {
            var discovered = provider.builderScanner(context).scan(root).discoveredClasses();
            var listed = new HashSet<>(unit.getManagedClassNames());
            unit.addClasses(discovered.stream().filter(name -> !listed.contains(name)).sorted().toList());
        });
    }

    private static void addNativeClasses(ParsedPersistenceXmlDescriptor unit, Module owner, List<Class<?>> types) {
        var listed = new HashSet<>(unit.getManagedClassNames());
        var discovered = new TreeSet<String>();
        for (Class<?> type : types) {
            if (type.getModule() != owner || listed.contains(type.getName())) continue;
            if (type.isAnnotationPresent(jakarta.persistence.Entity.class)
                    || type.isAnnotationPresent(jakarta.persistence.Embeddable.class)
                    || type.isAnnotationPresent(jakarta.persistence.MappedSuperclass.class)
                    || type.isAnnotationPresent(jakarta.persistence.Converter.class)) {
                discovered.add(type.getName());
            }
        }
        unit.addClasses(List.copyOf(discovered));
    }

    private static void applyReader(IPropertiesEntityManagerReader<?> reader, PersistenceUnitDescriptor unit,
            Properties properties) {
        var output = reader.processProperties(unit, properties);
        if (output != null) properties.putAll(output);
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
    protected static void applyPropertyDefaults(Properties properties) {
        for (String key : java.util.List.of("hibernate.reactive", "hibernate.accessor.strategy",
                "guicedee.persistence.optimize_enhanced_entities")) {
            String configured = com.guicedee.client.Environment.getSystemPropertyOrEnvironment(key);
            if (configured != null) properties.putIfAbsent(key, configured);
        }
    }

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
