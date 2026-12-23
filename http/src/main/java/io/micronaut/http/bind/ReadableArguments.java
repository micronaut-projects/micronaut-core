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
package io.micronaut.http.bind;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.io.Readable;
import io.micronaut.core.type.Argument;

import java.util.List;
import java.util.Optional;

/**
 * Refuses to bind a {@link Readable} from a value of the request, such as a query value or a header. The
 * conversion from text to {@link Readable} is meant for configuration and opens the resource that the text
 * names, which is not for the client to choose.
 *
 * @since 5.3.4
 */
@Internal
public final class ReadableArguments {

    private ReadableArguments() {
    }

    /**
     * @param argument The argument
     * @return Whether the argument is a {@link Readable}, or an array or a generic type of them
     */
    public static boolean isReadable(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (type == Readable.class || type == Readable[].class) {
            return true;
        }
        for (Argument<?> typeParameter : argument.getTypeParameters()) {
            // a type parameter that is the type itself, e.g. of a recursive bound, is not followed
            if (typeParameter != argument && isReadable(typeParameter)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param argument The argument
     * @return The error that explains why the argument is not bound
     */
    public static IllegalArgumentException error(Argument<?> argument) {
        return new IllegalArgumentException("Argument [" + argument + "] cannot be bound from a value of the request: a Readable can only be the content of the body or of a part");
    }

    /**
     * @param context The conversion context of the argument
     * @param <T>     The argument type
     * @return The result of an argument that is not bound
     */
    public static <T> ArgumentBinder.BindingResult<T> refuse(ArgumentConversionContext<T> context) {
        IllegalArgumentException error = error(context.getArgument());
        List<ConversionError> errors = List.of(() -> error);
        return new ArgumentBinder.BindingResult<>() {
            @Override
            public Optional<T> getValue() {
                return Optional.empty();
            }

            @Override
            public List<ConversionError> getConversionErrors() {
                return errors;
            }
        };
    }
}
