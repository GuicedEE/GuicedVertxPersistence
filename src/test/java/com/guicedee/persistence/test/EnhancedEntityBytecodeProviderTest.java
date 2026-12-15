package com.guicedee.persistence.test;

import com.guicedee.persistence.implementations.EnhancedEntityBytecodeProvider;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.bytecode.enhance.spi.EnhancementEnvironment;
import org.hibernate.bytecode.enhance.spi.EnhancementModel;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.boot.registry.StandardServiceInitiator;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.registry.classloading.spi.ClassLoaderService;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.hibernate.cfg.BytecodeSettings;
import com.guicedee.persistence.implementations.VertxServiceContributor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SuppressWarnings("removal")
class EnhancedEntityBytecodeProviderTest {

    @Test
    void resetBeforeFirstUseDoesNotInitializeByteBuddy() {
        var count = new AtomicInteger();
        var provider = new EnhancedEntityBytecodeProvider(() -> {
            count.incrementAndGet();
            return mock(BytecodeProvider.class);
        });
        provider.resetCaches();
        assertEquals(0, count.get());
    }

    @Test
    void serializingTheRuntimeProviderFailsWithoutCreatingItsDelegate() throws Exception {
        var provider = new EnhancedEntityBytecodeProvider(() -> {
            throw new AssertionError("Serialization must not create the delegate");
        });
        try (var output = new ObjectOutputStream(new ByteArrayOutputStream())) {
            var failure = assertThrows(NotSerializableException.class, () -> output.writeObject(provider));
            assertEquals(EnhancedEntityBytecodeProvider.class.getName(), failure.getMessage());
        }
    }

    @Test
    void ordinaryClassesProxiesAndEnhancementKeepTheOriginalProvider() {
        var upstream = mock(BytecodeProvider.class);
        var count = new AtomicInteger();
        var provider = new EnhancedEntityBytecodeProvider(() -> {
            count.incrementAndGet();
            return upstream;
        });
        provider.getProxyFactoryFactory();
        var model = mock(EnhancementModel.class);
        var environment = mock(EnhancementEnvironment.class);
        provider.createEnhancementSession(model, environment);
        provider.resetCaches();
        assertEquals(1, count.get());
        verify(upstream).getProxyFactoryFactory();
        verify(upstream).createEnhancementSession(model, environment);
        verify(upstream).resetCaches();
    }

    private StandardServiceInitiator<BytecodeProvider> initiator() {
        var builder = mock(StandardServiceRegistryBuilder.class);
        var selected = new AtomicReference<StandardServiceInitiator<BytecodeProvider>>();
        doAnswer(call -> {
                    selected.set(call.getArgument(0));
                    return builder;
                })
                .when(builder)
                .addInitiator(any());
        new VertxServiceContributor().contribute(builder);
        return selected.get();
    }

    @Test
    void explicitProviderIsUsedWithoutDiscovery() {
        var custom = mock(BytecodeProvider.class);
        var registry = mock(ServiceRegistryImplementor.class);
        assertSame(
                custom,
                initiator().initiateService(Map.of(BytecodeSettings.BYTECODE_PROVIDER_INSTANCE, custom), registry));
        verifyNoInteractions(registry);
        assertThrows(
                IllegalArgumentException.class,
                () -> initiator()
                        .initiateService(Map.of(BytecodeSettings.BYTECODE_PROVIDER_INSTANCE, "invalid"), registry));
    }

    @Test
    void standardLoaderDefersTheDefaultProviderWithoutConsultingTheRegistry() {
        var registry = mock(ServiceRegistryImplementor.class);
        assertInstanceOf(
                EnhancedEntityBytecodeProvider.class,
                initiator().initiateService(Map.of("guicedee.persistence.standard_loader", true), registry));
        verifyNoInteractions(registry);
    }

    @Test
    void optOutUsesHibernatesNormalProviderDiscovery() {
        var custom = mock(BytecodeProvider.class);
        var registry = mock(ServiceRegistryImplementor.class);
        var loader = mock(ClassLoaderService.class);
        when(registry.requireService(ClassLoaderService.class)).thenReturn(loader);
        when(loader.loadJavaServices(BytecodeProvider.class)).thenReturn(java.util.List.of(custom));
        assertSame(
                custom,
                initiator()
                        .initiateService(Map.of("guicedee.persistence.optimize_enhanced_entities", "false"), registry));
        verify(loader).loadJavaServices(BytecodeProvider.class);
    }

    @Test
    void unknownLoaderArrangementPreservesTheDiscoveredProvider() {
        var custom = mock(BytecodeProvider.class);
        var registry = mock(ServiceRegistryImplementor.class);
        var loader = mock(ClassLoaderService.class);
        when(registry.requireService(ClassLoaderService.class)).thenReturn(loader);
        when(loader.loadJavaServices(BytecodeProvider.class)).thenReturn(java.util.List.of(custom));
        assertSame(custom, initiator().initiateService(Map.of(), registry));
        verify(loader).loadJavaServices(BytecodeProvider.class);
        verifyNoInteractions(custom);
    }
}
