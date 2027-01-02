package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Retain;
import jakarta.inject.Singleton;

/**
 * A bean that copied a value its configuration took from other configuration.
 */
@Singleton
@Retain
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
public class Relay {
    public final int timeout;

    Relay(RelaySettings settings) {
        this.timeout = settings.timeout();
    }
}
