package com.guicedee.persistence.test;

import com.guicedee.persistence.DatabaseModule;

import com.guicedee.client.Environment;
import com.guicedee.client.annotations.PersistenceDefaults;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PersistenceDefaultsTest {
    private abstract static class Probe extends DatabaseModule<Probe> {
        static void apply(Properties props) { applyPropertyDefaults(props); }
    }

    @PersistenceDefaults(hibernateReactive = "false", optimizeEnhancedEntities = "false",
            hibernateAccessorStrategy = "reflection")
    static class App {}

    @Test
    void suppliesMissingPersistencePropertiesAndPreservesExplicitUnitSettings() {
        try {
            Environment.configureApplication(App.class);
            var properties = new Properties();
            properties.setProperty("hibernate.reactive", "true");
            Probe.apply(properties);
            assertEquals("true", properties.getProperty("hibernate.reactive"));
            assertEquals("reflection", properties.getProperty("hibernate.accessor.strategy"));
            assertEquals("false", properties.getProperty("guicedee.persistence.optimize_enhanced_entities"));
        } finally {
            Environment.configureApplication(PersistenceDefaultsTest.class);
        }
    }
}
