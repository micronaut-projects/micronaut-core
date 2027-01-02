package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Retain;
import jakarta.inject.Singleton;

/**
 * A retained bean that holds an instance under the registration that received no configuration.
 */
@Singleton
@Retain
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
public class WriterUser {
    final EngineFactory.Writer writer;

    WriterUser(EngineFactory.Writer writer) {
        this.writer = writer;
    }
}
