package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
class MutableSubclass extends MutableParent {

    MutableSubclass(@Named("second") QualifiedService service) {
        super(service);
    }
}
