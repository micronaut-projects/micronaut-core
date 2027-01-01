package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

interface QualifiedService {

    @Singleton
    @Named("first")
    class First implements QualifiedService {
    }

    @Singleton
    @Named("second")
    class Second implements QualifiedService {
    }
}
