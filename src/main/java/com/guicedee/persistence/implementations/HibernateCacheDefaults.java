package com.guicedee.persistence.implementations;

import com.guicedee.persistence.IPropertiesEntityManagerReader;
import jakarta.persistence.SharedCacheMode;
import java.util.Map;
import java.util.Properties;
import org.hibernate.jpa.boot.spi.PersistenceUnitDescriptor;

/** Supply selective caching only when a single usable Hibernate integration is visible. */
public class HibernateCacheDefaults implements IPropertiesEntityManagerReader<HibernateCacheDefaults> {
    private static final String FACTORY = "hibernate.cache.region.factory_class";
    private static final String SECOND_LEVEL = "hibernate.cache.use_second_level_cache";
    private static final String MODE = "jakarta.persistence.sharedCache.mode";
    private static final String PROVIDER = "hibernate.javax.cache.provider";
    private static final String EHCACHE = "org.ehcache.jsr107.EhcacheCachingProvider";
    private static final String HAZELCAST = "com.hazelcast.hibernate.HazelcastCacheRegionFactory";

    @Override
    public boolean applicable(PersistenceUnitDescriptor unit) {
        String provider = unit.getProviderClassName();
        return unit.getSharedCacheMode() != SharedCacheMode.NONE
                && (provider == null || provider.startsWith("org.hibernate."));
    }

    @Override
    public Map<String, String> processProperties(PersistenceUnitDescriptor unit, Properties settings) {
        String provider = settings.getProperty("jakarta.persistence.provider",
                settings.getProperty("javax.persistence.provider", unit.getProviderClassName()));
        if ((provider != null && !provider.startsWith("org.hibernate."))
                || "false".equalsIgnoreCase(String.valueOf(settings.get(SECOND_LEVEL)))
                || "NONE".equalsIgnoreCase(String.valueOf(settings.get(MODE)))
                || "NONE".equalsIgnoreCase(String.valueOf(settings.get("javax.persistence.sharedCache.mode")))) {
            return Map.of();
        }
        boolean ehcache = present(EHCACHE) && (present("org.hibernate.cache.jcache.internal.JCacheRegionFactory")
                || present("org.hibernate.cache.jcache.JCacheRegionFactory"));
        boolean hazelcast = present(HAZELCAST);
        Object factory = settings.get(FACTORY);
        Object cacheProvider = settings.getOrDefault(PROVIDER, settings.get("hibernate.jakarta.cache.provider"));
        if (factory != null) {
            ehcache &= "jcache".equals(factory) || "org.hibernate.cache.jcache.internal.JCacheRegionFactory".equals(factory)
                    || "org.hibernate.cache.jcache.JCacheRegionFactory".equals(factory);
            hazelcast &= HAZELCAST.equals(factory);
        }
        if (cacheProvider != null) {
            ehcache &= EHCACHE.equals(cacheProvider);
            hazelcast = false;
        }
        if (ehcache == hazelcast) return Map.of();

        settings.putIfAbsent(FACTORY, ehcache ? "jcache" : HAZELCAST);
        if (ehcache) {
            settings.putIfAbsent(PROVIDER, EHCACHE);
            if (!settings.containsKey("hibernate.jakarta.cache.missing_cache_strategy")) {
                settings.putIfAbsent("hibernate.javax.cache.missing_cache_strategy", "create");
            }
        }
        settings.putIfAbsent(SECOND_LEVEL, "true");
        settings.putIfAbsent("hibernate.cache.use_query_cache", "false");
        if (unit.getSharedCacheMode() == null && !settings.containsKey("javax.persistence.sharedCache.mode")) {
            settings.putIfAbsent(MODE, "ENABLE_SELECTIVE");
        }
        return Map.of();
    }

    protected boolean present(String name) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try {
            Class.forName(name, false, loader == null ? HibernateCacheDefaults.class.getClassLoader() : loader);
            return true;
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return false;
        }
    }

    @Override
    public Integer sortOrder() {
        return Integer.MAX_VALUE;
    }
}
