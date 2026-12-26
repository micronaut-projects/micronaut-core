package io.micronaut.reflection;

import io.micronaut.core.type.TypeInformationProvider;

/**
 * Declares {@link Wrapped} as a wrapper type.
 */
public final class WrappedTypeInformationProvider implements TypeInformationProvider {

    @Override
    public boolean isWrapperType(Class<?> type) {
        return type == Wrapped.class;
    }
}
