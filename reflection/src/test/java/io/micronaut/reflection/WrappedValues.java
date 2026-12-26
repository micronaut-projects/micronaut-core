package io.micronaut.reflection;

import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Optional;
import java.util.OptionalInt;

/**
 * A bean with configuration values of wrapper types.
 */
@Singleton
public class WrappedValues {

    final Wrapped<Integer> wrapped;
    final Optional<Integer> optional;
    final OptionalInt number;

    @Inject
    public WrappedValues(@Value("${wrapped.count}") Wrapped<Integer> wrapped,
                         @Value("${wrapped.count}") Optional<Integer> optional,
                         @Value("${wrapped.count}") OptionalInt number) {
        this.wrapped = wrapped;
        this.optional = optional;
        this.number = number;
    }
}
