package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import lombok.AllArgsConstructor;

@AllArgsConstructor
class MutableParent {

    @Named("first")
    QualifiedService service;
}
