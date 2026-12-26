package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.inject.Singleton;

/**
 * Replaces an instance registered twice under one of its registrations only.
 */
@Singleton
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
@Requires(property = "observed.wrap-readers", value = "true")
public class ReaderWrapper implements BeanCreatedEventListener<EngineFactory.Reader> {
    @Override
    public EngineFactory.Reader onCreated(BeanCreatedEvent<EngineFactory.Reader> event) {
        return new WrappedReader(event.getBean());
    }

    record WrappedReader(EngineFactory.Reader delegate) implements EngineFactory.Reader {
        @Override
        public int timeout() {
            return delegate.timeout();
        }
    }
}
