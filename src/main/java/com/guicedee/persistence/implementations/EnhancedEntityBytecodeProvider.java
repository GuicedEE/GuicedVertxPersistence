package com.guicedee.persistence.implementations;

import org.hibernate.bytecode.enhance.spi.EnhancementEnvironment;
import org.hibernate.bytecode.enhance.spi.EnhancementModel;
import org.hibernate.bytecode.enhance.spi.EnhancementSession;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.io.Serial;
import java.util.function.Supplier;

/** Defers the default provider until Hibernate needs runtime proxies or enhancement. */
public final class EnhancedEntityBytecodeProvider implements BytecodeProvider {
    @Serial
    private static final long serialVersionUID = 1L;

    private final transient Supplier<BytecodeProvider> factory;
    private transient BytecodeProvider delegate;

    public EnhancedEntityBytecodeProvider(Supplier<BytecodeProvider> factory) {
        this.factory = factory;
    }

    private synchronized BytecodeProvider delegate() {
        if (delegate == null) delegate = factory.get();
        return delegate;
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
        BytecodeProvider current;
        synchronized (this) {
            current = delegate;
        }
        if (current != null) current.resetCaches();
    }

    @Serial
    private void writeObject(ObjectOutputStream stream) throws NotSerializableException {
        throw new NotSerializableException(getClass().getName());
    }
}
