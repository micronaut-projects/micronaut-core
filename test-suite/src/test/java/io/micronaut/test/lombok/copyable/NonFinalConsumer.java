package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.AllArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;

@Singleton
@AllArgsConstructor
@FieldDefaults(makeFinal = true)
class NonFinalConsumer {

    @NonFinal
    @Named("first")
    QualifiedService service;
}
