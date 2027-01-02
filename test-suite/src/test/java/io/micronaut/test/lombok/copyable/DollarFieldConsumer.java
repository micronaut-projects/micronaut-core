package io.micronaut.test.lombok.copyable;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.experimental.FieldDefaults;

@Singleton
@FieldDefaults(makeFinal = true)
class DollarFieldConsumer {

    @Inject
    @Named("first")
    QualifiedService $service;
}
