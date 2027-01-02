package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Retain;
import jakarta.inject.Singleton;

/**
 * Two retained beans that are one instance, which only one of them configures from injected configuration.
 */
@Factory
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
public class EngineFactory {
    private final Engine engine = new Engine();

    @Singleton
    @Retain
    Reader reader(ClientSettings settings) {
        engine.timeout = settings.getTimeout();
        return engine;
    }

    @Singleton
    @Retain
    Writer writer() {
        return engine;
    }

    /**
     * The bean configured from the settings.
     */
    public interface Reader {
        int timeout();
    }

    /**
     * The bean that names none.
     */
    public interface Writer {
    }

    /**
     * The instance both are.
     */
    static final class Engine implements Reader, Writer {
        private int timeout;

        @Override
        public int timeout() {
            return timeout;
        }
    }
}
