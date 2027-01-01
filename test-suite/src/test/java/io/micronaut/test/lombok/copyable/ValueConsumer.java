package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.Value;

@Singleton
@Value
class ValueConsumer {

    @Named("first")
    QualifiedService service;
}
