package io.micronaut.test.lombok.copyable;

import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Singleton
@Getter
@RequiredArgsConstructor
class PrivateFinalConsumer {

    @Named("first")
    private final QualifiedService service;
}
