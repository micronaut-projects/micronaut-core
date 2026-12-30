package io.micronaut.visitors.asynctype;

import io.micronaut.core.type.TypeInformationProvider;

/**
 * A type that a module on the classpath of the annotation processor declares to be asynchronous.
 *
 * @param <T> The type of the value
 */
public abstract class Task<T> {

    /**
     * An interface that is asynchronous too.
     *
     * @param <T> The type of the value
     */
    public interface Awaitable<T> {
    }

    public static final class Provider implements TypeInformationProvider {
        @Override
        public boolean isAsync(Class<?> type) {
            return Task.class.isAssignableFrom(type) || Awaitable.class.isAssignableFrom(type);
        }
    }
}
