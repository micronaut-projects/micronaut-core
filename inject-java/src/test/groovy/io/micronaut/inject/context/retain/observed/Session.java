package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Retain;
import jakarta.inject.Singleton;

/**
 * A bean that holds another retained bean, and received configuration of its own.
 */
@Singleton
@Retain
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
public class Session {
    public final PoolUser pool;
    public final int timeout;

    Session(PoolUser pool, ClientSettings settings) {
        this.pool = pool;
        this.timeout = settings.getTimeout();
    }
}
