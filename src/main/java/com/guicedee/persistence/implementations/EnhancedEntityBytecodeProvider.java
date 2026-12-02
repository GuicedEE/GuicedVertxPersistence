package com.guicedee.persistence.implementations;

import org.hibernate.bytecode.enhance.spi.EnhancementEnvironment;
import org.hibernate.bytecode.enhance.spi.EnhancementModel;
import org.hibernate.bytecode.enhance.spi.EnhancementSession;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import java.util.function.Supplier;

/** Defers the default provider until Hibernate needs runtime proxies or enhancement. */
public final class EnhancedEntityBytecodeProvider implements BytecodeProvider {
    private final Supplier<BytecodeProvider> factory;
    private volatile BytecodeProvider delegate;

    public EnhancedEntityBytecodeProvider(Supplier<BytecodeProvider> factory) {
        this.factory = factory;
    }

    private BytecodeProvider delegate() {
        BytecodeProvider current = delegate;
        if (current == null) {
            synchronized (this) {
                current = delegate;
                if (current == null) delegate = current = factory.get();
            }
        }
        return current;
    }

    @Override
    public ProxyFactoryFactory getProxyFactoryFactory() {
        return delegate().getProxyFactoryFactory();
    }

    @Override
    public EnhancementSession createEnhancementSession(EnhancementModel model, EnhancementEnvironment environment) {
        return delegate().createEnhancementSession(model, environment);
    }

    @Override
    public void resetCaches() {
        BytecodeProvider current = delegate;
        if (current != null) current.resetCaches();
    }
}
