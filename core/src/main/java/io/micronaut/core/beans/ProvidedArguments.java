/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.core.beans;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.reflect.exception.InstantiationException;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Map;

/**
 * Support for {@link BeanIntrospection#instantiateProvided(boolean, Object[], boolean[])}: the values
 * passed for the arguments that were not provided.
 *
 * @author Graeme Rocher
 * @since 5.3.3
 */
@Internal
public final class ProvidedArguments {

    private static final Map<Class<?>, Object> ZERO_VALUES = Map.of(
        boolean.class, false,
        char.class, (char) 0,
        byte.class, (byte) 0,
        short.class, (short) 0,
        int.class, 0,
        long.class, 0L,
        float.class, 0F,
        double.class, 0D
    );

    private ProvidedArguments() {
    }

    /**
     * Checks that there is one presence flag for each argument.
     *
     * @param arguments The arguments
     * @param provided  Whether each argument was provided
     * @throws InstantiationException If they differ in length
     */
    public static void requireMatchingLengths(@Nullable Object[] arguments, boolean[] provided) {
        ArgumentUtils.requireNonNull("arguments", arguments);
        ArgumentUtils.requireNonNull("provided", provided);
        if (provided.length != arguments.length) {
            throw new InstantiationException("Provided flag count [" + provided.length + "] doesn't match argument count: " + arguments.length);
        }
    }

    /**
     * Replaces the value of each argument that was not provided with {@link #absentValue(Argument)}. The
     * arguments are copied into an {@code Object[]}, since the caller's array may be of a narrower
     * component type, on the first argument that was not provided: when all were, they are returned as
     * they are.
     *
     * @param arguments            The arguments
     * @param provided             Whether each argument was provided, one entry for each argument
     * @param constructorArguments The constructor arguments
     * @return The arguments to pass
     */
    public static @Nullable Object[] withAbsentValues(@Nullable Object[] arguments, boolean[] provided, Argument<?>[] constructorArguments) {
        @Nullable Object[] values = arguments;
        for (int i = 0; i < provided.length; i++) {
            if (!provided[i]) {
                if (values == arguments) {
                    values = Arrays.copyOf(arguments, arguments.length, Object[].class);
                }
                values[i] = i < constructorArguments.length ? absentValue(constructorArguments[i]) : null;
            }
        }
        return values;
    }

    /**
     * The value passed for an argument that was not provided: {@code null}, which reads as "take the
     * default", except for a primitive parameter that is not declared nullable. Such a parameter
     * declares no default (one with a default is reported nullable), so it receives the zero value of
     * its type, which it cannot receive as {@code null}.
     *
     * @param argument The constructor argument
     * @return The value
     */
    public static @Nullable Object absentValue(Argument<?> argument) {
        return argument.isDeclaredNullable() ? null : ZERO_VALUES.get(argument.getType());
    }
}
