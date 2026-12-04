/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.core.convert;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;

import java.util.Optional;

/**
 * A service for allowing conversion from one type to another.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public interface ConversionService {

    /**
     * The default shared conversion service.
     */
    // SHARED must stay a DefaultMutableConversionService; MutableConversionService.create() initializes this interface first
    @SuppressWarnings("ClassInitializationDeadlock")
    ConversionService SHARED = new DefaultMutableConversionService();

    /**
     * Attempts to convert the given object to the given target type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object     The object to convert
     * @param targetType The target type
     * @param context    The conversion context
     * @param <T>        The target type
     * @return The optional
     */
    default <T> Optional<T> convert(@Nullable Object object, Class<T> targetType, ConversionContext context) {
        if (object == null) {
            return Optional.empty();
        }
        return convert(object, (Class<Object>) object.getClass(), targetType, context);
    }

    /**
     * Attempts to convert the given object to the given target type from the given source type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object     The object to convert
     * @param sourceType The source type
     * @param targetType The target type
     * @param context    The conversion context
     * @param <S>        The source type
     * @param <T>        The target type
     * @return The optional
     * @since 4.2.0
     */
    default <S, T> Optional<T> convert(@Nullable S object, Class<? super S> sourceType, Class<T> targetType, ConversionContext context) {
        return convert(object, targetType, context);
    }

    /**
     * Return whether the given source type is convertible to the given target type.
     *
     * @param sourceType The source type
     * @param targetType The target type
     * @param <S>        The generic source type
     * @param <T>        The target source type
     * @return True if it can be converted
     */
    <S, T> boolean canConvert(Class<S> sourceType, Class<T> targetType);

    /**
     * Resolves the converter of values of the source type to the argument once, for a call site that
     * converts to the same argument repeatedly, such as an argument binder. The converter converts as
     * {@link #convert(Object, ArgumentConversionContext)} does with a context of the argument, or
     * {@link #convert(Object, Class, ConversionContext)} with another context, including with the converters
     * added later, without looking up the converter for every value. It is meant to be called with the type
     * of the argument and a context with its annotation metadata: another target type or annotation metadata
     * is converted by this service as is.
     *
     * @param sourceType The type of the values the converter is used for
     * @param argument   The target argument
     * @param <S>        The source type
     * @param <T>        The target type
     * @return The converter
     * @since 5.3.0
     */
    @Experimental
    @SuppressWarnings("unchecked")
    default <S, T> TypeConverter<S, T> resolveConverter(Class<S> sourceType, Argument<T> argument) {
        return (value, targetType, context) -> {
            if (context instanceof ArgumentConversionContext<?> argumentContext && argumentContext.getArgument().getType() == targetType) {
                // converted as a call site with the context of the argument converts it
                return convert(value, (ArgumentConversionContext<T>) argumentContext);
            }
            return convert(value, targetType, context);
        };
    }

    /**
     * Attempts to convert the given object to the given target type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object     The object to convert
     * @param targetType The target type
     * @param <T>        The generic type
     * @return The optional
     */
    default <T> Optional<T> convert(@Nullable Object object, Class<T> targetType) {
        return convert(object, targetType, ConversionContext.DEFAULT);
    }

    /**
     * Attempts to convert the given object to the given target type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object     The object to convert
     * @param targetType The target type
     * @param <T>        The generic type
     * @return The optional
     */
    default <T> Optional<T> convert(@Nullable Object object, Argument<T> targetType) {
        return convert(object, targetType.getType(), ConversionContext.of(targetType));
    }

    /**
     * Attempts to convert the given object to the given target type from the given source type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object     The object to convert
     * @param sourceType The source type
     * @param targetType The target type
     * @param <S>        The source type
     * @param <T>        The target type
     * @return The optional
     * @since 4.2.0
     */
    default <S, T> Optional<T> convert(@Nullable S object, Class<? super S> sourceType, Argument<T> targetType) {
        return convert(object, sourceType, targetType.getType(), ConversionContext.of(targetType));
    }

    /**
     * Attempts to convert the given object to the given target type. If conversion fails or is not possible an empty {@link Optional} is returned.
     *
     * @param object  The object to convert
     * @param context The {@link ArgumentConversionContext}
     * @param <T>     The generic type
     * @return The optional
     */
    default <T> Optional<T> convert(@Nullable Object object, ArgumentConversionContext<T> context) {
        return convert(object, context.getArgument().getType(), context);
    }

    /**
     * Convert the value to the given type.
     * @param value The value
     * @param type The type
     * @param <T> The generic type
     * @return The converted value
     * @throws ConversionErrorException if the value cannot be converted
     * @since 1.1.4
     */
    default <T> T convertRequired(@Nullable Object value, Class<T> type) {
        return convertRequired(value, Argument.of(type));
    }

    /**
     * Convert the value to the given type.
     * @param value The value
     * @param argument The argument
     * @param <T> The generic type
     * @return The converted value
     * @throws ConversionErrorException if the value cannot be converted
     * @since 1.1.4
     */
    default <T> T convertRequired(@Nullable Object value, Argument<T> argument) {
        ArgumentConversionContext<T> context = ConversionContext.of(argument);
        return convertRequired(value, context);
    }

    /**
     * Convert the value to the given type.
     * @param value The value
     * @param context The conversion context
     * @param <T> The generic type
     * @return The converted value
     * @throws ConversionErrorException if the value cannot be converted
     * @since 4.1.0
     */
    default <T> T convertRequired(@Nullable Object value, ArgumentConversionContext<T> context) {
        Argument<T> argument = context.getArgument();
        Optional<T> result = convert(
            value,
            argument.getType(),
            context
        );
        if (result.isPresent()) {
            return result.get();
        }
        throw newConversionError(context, argument, value);
    }

    private static <T> ConversionErrorException newConversionError(ArgumentConversionContext<T> context, Argument<T> argument, @Nullable Object value) {
        Optional<ConversionError> lastError = context.getLastError();
        return lastError.map(conversionError -> new ConversionErrorException(context.getArgument(), conversionError)).orElseGet(() -> new ConversionErrorException(context.getArgument(), new IllegalArgumentException("Cannot convert type [" + (value == null ? "null" : value.getClass()) + "] to target type: " + argument.getType() + ". Considering defining a TypeConverter bean to handle this case.")));
    }
}
