package com.guicedee.persistence.implementations;

import com.google.inject.AbstractModule;
import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.persistence.ConnectionBaseInfo;
import com.guicedee.persistence.annotations.EntityManager;
import com.guicedee.persistence.bind.JtaPersistModule;
import io.github.classgraph.AnnotationInfo;
import io.github.classgraph.PackageInfo;
import com.guicedee.client.utils.Discovery;
import io.vertx.sqlclient.SqlClient;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;

import java.lang.annotation.Annotation;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Guice module that wires persistence units, entity manager annotations,
 * and Vert.x SQL clients based on discovered configuration and modules.
 */
@Log4j2
public class VertxPersistenceModule extends AbstractModule implements IGuiceModule<VertxPersistenceModule> {
    @Getter
    private static final Map<ConnectionBaseInfo, JtaPersistModule> connectionModules = new HashMap<>();

    /**
     * Map to store SqlClient instances by entity manager name
     */
    @Getter
    private static final Map<String, SqlClient> sqlClientMap = new HashMap<>();

    /**
     * Map to store EntityManager annotations by their value (entity manager name)
     */
    @Getter
    private static final Map<String, EntityManager> entityManagerAnnotations = new HashMap<>();

    /**
     * Map to store package names by entity manager name
     */
    @Getter
    private static final Map<String, String> packageNamesByEntityManager = new HashMap<>();

    private static final String DEFAULT_PACKAGE = "";

    public static void reset() {
        connectionModules.clear();
        sqlClientMap.clear();
        entityManagerAnnotations.clear();
        packageNamesByEntityManager.clear();
    }

    /**
     * Scans for persistence modules, validates entity manager naming, and binds
     * the default and named EntityManager instances.
     */
    @Override
    protected void configure() {
        ConnectionBaseInfo defaultConnection = installPersistenceModules();
        registerPackageEntityManagers();
        if (defaultConnection == null) {
            throw new IllegalStateException(
                    "No EntityManager annotations or DatabaseModules found, using default package");
        }

        defaultConnection.setDefaultConnection(true);
        var defaultKey = Key.get(jakarta.persistence.EntityManager.class,
                Names.named(defaultConnection.getPersistenceUnitName()));
        bind(jakarta.persistence.EntityManager.class).to(defaultKey);
        bind(jakarta.persistence.EntityManager.class).annotatedWith(EntityManager.class).to(defaultKey);
    }

    private ConnectionBaseInfo installPersistenceModules() {
        Set<String> installed = new HashSet<>();
        ConnectionBaseInfo defaultConnection = null;
        for (var entry : connectionModules.entrySet()) {
            ConnectionBaseInfo connection = entry.getKey();
            JtaPersistModule module = entry.getValue();
            String name = connection.getPersistenceUnitName();
            registerModulePackage(name, module.getClass().getPackageName());
            if (installed.add(name)) {
                install(module);
                if (defaultConnection == null || connection.isDefaultConnection()) defaultConnection = connection;
            }
        }
        return defaultConnection;
    }

    private static void registerModulePackage(String name, String currentPackage) {
        String previousPackage = packageNamesByEntityManager.putIfAbsent(name, currentPackage);
        if (previousPackage != null && !previousPackage.equals(currentPackage)) {
            throw new IllegalStateException("Duplicate EntityManager annotation value '" + name
                    + "' found in package '" + currentPackage + "'. Already defined in package '" + previousPackage + "'.");
        }
    }

    private static void registerPackageEntityManagers() {
        for (var entry : discoverPackageEntityManagers().entrySet()) {
            EntityManager annotation = entry.getValue();
            String name = com.guicedee.client.Environment.resolveAnnotationValue(annotation.value());
            log.info("Found package-level EntityManager annotation in {} with value {}", entry.getKey(), name);
            if (!entityManagerAnnotations.containsKey(name)) {
                throw new IllegalStateException("No Database Module EntityManager annotation value '" + name
                        + "' found in package info'" + entry.getKey()
                        + "'. Please define a database module with the EntityManager annotation.");
            }
            entityManagerAnnotations.put(name, annotation);
            packageNamesByEntityManager.put(name, entry.getKey());
        }
    }

    /** Registered package metadata takes precedence over the convenience scan. */
    protected static Map<String, EntityManager> discoverPackageEntityManagers() {
        Map<String, EntityManager> result = new java.util.LinkedHashMap<>();
        for (Package pkg : Discovery.registeredPackages()) {
            EntityManager annotation = pkg.getDeclaredAnnotation(EntityManager.class);
            if (annotation != null) result.put(pkg.getName(), annotation);
        }
        if (!Discovery.isSpiOnly()) {
            for (PackageInfo pkg : IGuiceContext.instance().getScanResult().getPackageInfo()) {
                AnnotationInfo info = pkg.getDirectAnnotationInfo(EntityManager.class.getName());
                if (info != null && !result.containsKey(pkg.getName())) {
                    result.put(pkg.getName(), new EntityManager() {
                        public Class<? extends Annotation> annotationType() {
                            return EntityManager.class;
                        }

                        public String value() {
                            return getAnnotationValue(info);
                        }

                        public boolean defaultEm() {
                            return getAnnotationDefaultEm(info);
                        }

                        public boolean allClasses() {
                            Object value = info.getParameterValues().getValue("allClasses");
                            return value == null || Boolean.parseBoolean(value.toString());
                        }
                    });
                }
            }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static String getAnnotationValue(AnnotationInfo annotationInfo) {
        Object value = annotationInfo.getParameterValues().getValue("value");
        return value != null ? value.toString() : DEFAULT_PACKAGE;
    }

    /**
     * Determines whether the package-level annotation marks this entity manager as default.
     *
     * @param annotationInfo the package annotation info
     * @return true when defaultEm is set or missing, false otherwise
     */
    private static boolean getAnnotationDefaultEm(AnnotationInfo annotationInfo) {
        Object defaultEm = annotationInfo.getParameterValues().getValue("defaultEm");
        return defaultEm == null || Boolean.parseBoolean(defaultEm.toString());
    }

    /**
     * Looks up a ConnectionBaseInfo by the entity manager name.
     * This method allows easy retrieval of the ConnectionBaseInfo associated with a specific @EntityManager annotation.
     *
     * @param entityManagerName The name of the entity manager to look up (value from the @EntityManager annotation)
     * @return The ConnectionBaseInfo for the specified entity manager, or null if not found
     */
    public static ConnectionBaseInfo getConnectionInfoByEntityManager(String entityManagerName) {
        if (entityManagerName == null) {
            entityManagerName = DEFAULT_PACKAGE;
        }

        for (ConnectionBaseInfo connectionInfo : connectionModules.keySet()) {
            if (entityManagerName.equals(connectionInfo.getPersistenceUnitName())) {
                return connectionInfo;
            }
        }

        return null;
    }

    /**
     * Gets the default ConnectionBaseInfo.
     * This is a convenience method to retrieve the ConnectionBaseInfo for the default entity manager.
     *
     * @return The default ConnectionBaseInfo, or null if not found
     */
    public static ConnectionBaseInfo getDefaultConnectionInfo() {
        return getConnectionInfoByEntityManager(DEFAULT_PACKAGE);
    }

    /**
     * Gets the JtaPersistModule associated with the specified entity manager name.
     * This method allows easy retrieval of the JtaPersistModule associated with a specific @EntityManager annotation.
     *
     * @param entityManagerName The name of the entity manager to look up (value from the @EntityManager annotation)
     * @return The JtaPersistModule for the specified entity manager, or null if not found
     */
    public static JtaPersistModule getPersistModuleByEntityManager(String entityManagerName) {
        ConnectionBaseInfo connectionInfo = getConnectionInfoByEntityManager(entityManagerName);
        if (connectionInfo != null) {
            return connectionModules.get(connectionInfo);
        }
        return null;
    }

    /**
     * Gets the default JtaPersistModule.
     * This is a convenience method to retrieve the JtaPersistModule for the default entity manager.
     *
     * @return The default JtaPersistModule, or null if not found
     */
    public static JtaPersistModule getDefaultPersistModule() {
        return getPersistModuleByEntityManager(DEFAULT_PACKAGE);
    }

    /**
     * Gets the SqlClient associated with the specified entity manager name.
     * This method allows easy retrieval of the SqlClient associated with a specific @EntityManager annotation.
     *
     * @param entityManagerName The name of the entity manager to look up (value from the @EntityManager annotation)
     * @return The SqlClient for the specified entity manager, or null if not found
     */
    public static synchronized SqlClient getSqlClientByEntityManager(String entityManagerName) {
        if (entityManagerName == null) {
            entityManagerName = DEFAULT_PACKAGE;
        }

        SqlClient existing = sqlClientMap.get(entityManagerName);
        if (existing != null) return existing;
        // DatabaseModule registers its configured ConnectionBaseInfo directly. It does
        // not necessarily pass through the package-annotation discovery path that
        // populates this map. Borrow that same configured datasource, once per unit.
        ConnectionBaseInfo connection = getConnectionInfoByEntityManager(entityManagerName);
        if (connection == null) return null;
        SqlClient client = connection.toPooledDatasource();
        if (client != null) sqlClientMap.put(entityManagerName, client);
        return client;
    }

    /**
     * Gets the default SqlClient.
     * This is a convenience method to retrieve the SqlClient for the default entity manager.
     *
     * @return The default SqlClient, or null if not found
     */
    public static SqlClient getDefaultSqlClient() {
        return getSqlClientByEntityManager(DEFAULT_PACKAGE);
    }

    @Override
    public Integer sortOrder() {
        return Integer.MAX_VALUE - 250;
    }
}
