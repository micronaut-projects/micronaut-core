package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
class FieldDefaultsSubclass extends FieldDefaultsParent {

    FieldDefaultsSubclass(@Named("first") QualifiedService service) {
        super(service);
    }
}
