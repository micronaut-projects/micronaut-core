package io.micronaut.reflection;

/**
 * A wrapper type which is not one of the JDK.
 *
 * @param value The value
 * @param <T>   The type of the value
 */
public record Wrapped<T>(T value) {
}
