package com.guicedee.persistence.test;

import com.guicedee.persistence.implementations.HibernateCacheDefaults;
import jakarta.persistence.SharedCacheMode;
import java.util.Properties;
import java.util.Set;
import org.hibernate.jpa.boot.internal.ParsedPersistenceXmlDescriptor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HibernateCacheDefaultsTest {
    private static final String EHCACHE = "org.ehcache.jsr107.EhcacheCachingProvider";
    private static final String JCACHE = "org.hibernate.cache.jcache.internal.JCacheRegionFactory";
    private static final String HAZELCAST = "com.hazelcast.hibernate.HazelcastCacheRegionFactory";
    private static final String FACTORY = "hibernate.cache.region.factory_class";
    private static final String SECOND_LEVEL = "hibernate.cache.use_second_level_cache";
    private final ParsedPersistenceXmlDescriptor unit = new ParsedPersistenceXmlDescriptor(null);
    private final Properties settings = new Properties();

    private void apply(String... available) {
        var classes = Set.of(available);
        var reader = new HibernateCacheDefaults() {
            @Override
            protected boolean present(String name) {
                return classes.contains(name);
            }
        };
        if (reader.applicable(unit)) reader.processProperties(unit, settings);
    }

    @Test
    void ehcacheRequiresTheBridgeAndHonoursQueryChoice() {
        apply(EHCACHE);
        assertTrue(settings.isEmpty());
        settings.put("hibernate.cache.use_query_cache", "true");
        apply(EHCACHE, JCACHE);
        assertEquals("jcache", settings.get(FACTORY));
        assertEquals(EHCACHE, settings.get("hibernate.javax.cache.provider"));
        assertEquals("true", settings.get(SECOND_LEVEL));
        assertEquals("true", settings.get("hibernate.cache.use_query_cache"));
        assertEquals("ENABLE_SELECTIVE", settings.get("jakarta.persistence.sharedCache.mode"));
    }

    @Test
    void hazelcastUsesNativeFactoryAndKeepsXmlMode() {
        unit.setSharedCacheMode(SharedCacheMode.ALL);
        apply(HAZELCAST);
        assertEquals(HAZELCAST, settings.get(FACTORY));
        assertEquals("false", settings.get("hibernate.cache.use_query_cache"));
        assertFalse(settings.containsKey("jakarta.persistence.sharedCache.mode"));
    }

    @Test
    void ambiguousIntegrationsNeedAChoice() {
        apply(HAZELCAST, EHCACHE, JCACHE);
        assertTrue(settings.isEmpty());
        settings.put(FACTORY, "jcache");
        apply(HAZELCAST, EHCACHE, JCACHE);
        assertEquals(EHCACHE, settings.get("hibernate.javax.cache.provider"));
    }

    @Test
    void explicitDisableAndCustomFactoriesWin() {
        settings.put(FACTORY, "custom");
        apply(HAZELCAST);
        assertEquals(1, settings.size());
        assertEquals("custom", settings.remove(FACTORY));
        settings.put(SECOND_LEVEL, false);
        apply(EHCACHE, JCACHE);
        assertEquals(1, settings.size());
        settings.clear();
        unit.setSharedCacheMode(SharedCacheMode.NONE);
        apply(HAZELCAST);
        assertTrue(settings.isEmpty());
    }
}
