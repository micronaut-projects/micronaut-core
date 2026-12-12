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
package io.micronaut.core.convert;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * Package-private converter implementations supporting {@link DefaultMutableConversionService}.
 */
@Internal
@NullUnmarked
final class DefaultConversionServiceConverters {

    private DefaultConversionServiceConverters() {
    }

    /**
     * A converter resolved with {@link DefaultMutableConversionService#resolveConverter(Class, Argument)}:
     * it holds the converter of the values of the source type to the argument, looked up on the first conversion
     * and again after a converter was registered or removed.
     *
     * @param <S> The source type
     * @param <T> The target type
     */
    static final class CachingResolvedConverter<S, T> implements PrimitiveTargetTypeConverter<S, T> {

        private final DefaultMutableConversionService conversionService;
        private final Class<S> sourceType;
        private final Class<T> argumentType;
        private final AnnotationMetadata annotationMetadata;
        private final Class<T> targetType;
        private final boolean unchanged;
        @Nullable
        private final String formattingAnnotation;
        @Nullable
        @SuppressWarnings("java:S3077") // holds an immutable value: volatile only publishes it
        private volatile Resolution<T> resolution;

        @SuppressWarnings("unchecked")
        CachingResolvedConverter(DefaultMutableConversionService conversionService, Class<S> sourceType, Argument<T> argument) {
            this.conversionService = conversionService;
            this.sourceType = sourceType;
            this.argumentType = argument.getType();
            this.annotationMetadata = argument.getAnnotationMetadata();
            this.targetType = argumentType.isPrimitive() ? (Class<T>) ReflectionUtils.getWrapperType(argumentType) : argumentType;
            this.unchanged = targetType == Object.class
                || targetType.isAssignableFrom(sourceType) && !Iterable.class.isAssignableFrom(sourceType) && !Map.class.isAssignableFrom(sourceType);
            this.formattingAnnotation = unchanged ? null : DefaultMutableConversionService.formattingAnnotation(annotationMetadata);
        }

        @SuppressWarnings("unchecked")
        @Override
        public Optional<T> convert(@Nullable S value, Class<T> type, ConversionContext context) {
            if (value == null) {
                return Optional.empty();
            }
            if (value.getClass() != sourceType || type != argumentType || context.getAnnotationMetadata() != annotationMetadata) {
                return conversionService.convert(value, type, context);
            }
            if (unchanged) {
                return Optional.of((T) value);
            }
            TypeConverter<Object, T> typeConverter = typeConverter();
            if (typeConverter == DefaultMutableConversionService.UNCONVERTIBLE) {
                return Optional.empty();
            }
            return typeConverter.convert(value, targetType, context);
        }

        @Override
        public OptionalInt findInt(S value, ConversionContext context) {
            if (targetType != Integer.class) {
                return OptionalInt.empty();
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Integer.class, context);
            return primitive != null ? primitive.findInt(value, context) : PrimitiveTargetTypeConverter.super.findInt(value, context);
        }

        @Override
        public int getInt(S value, ConversionContext context) {
            if (targetType != Integer.class) {
                throw notConvertible(Argument.INT, value);
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Integer.class, context);
            return primitive != null ? primitive.getInt(value, context) : PrimitiveTargetTypeConverter.super.getInt(value, context);
        }

        @Override
        public OptionalLong findLong(S value, ConversionContext context) {
            if (targetType != Long.class) {
                return OptionalLong.empty();
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Long.class, context);
            return primitive != null ? primitive.findLong(value, context) : PrimitiveTargetTypeConverter.super.findLong(value, context);
        }

        @Override
        public long getLong(S value, ConversionContext context) {
            if (targetType != Long.class) {
                throw notConvertible(Argument.LONG, value);
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Long.class, context);
            return primitive != null ? primitive.getLong(value, context) : PrimitiveTargetTypeConverter.super.getLong(value, context);
        }

        @Override
        public OptionalDouble findDouble(S value, ConversionContext context) {
            if (targetType != Double.class) {
                return OptionalDouble.empty();
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Double.class, context);
            return primitive != null ? primitive.findDouble(value, context) : PrimitiveTargetTypeConverter.super.findDouble(value, context);
        }

        @Override
        public double getDouble(S value, ConversionContext context) {
            if (targetType != Double.class) {
                throw notConvertible(Argument.DOUBLE, value);
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Double.class, context);
            return primitive != null ? primitive.getDouble(value, context) : PrimitiveTargetTypeConverter.super.getDouble(value, context);
        }

        @Override
        public boolean getBoolean(S value, ConversionContext context) {
            if (targetType != Boolean.class) {
                throw notConvertible(Argument.BOOLEAN, value);
            }
            PrimitiveTargetTypeConverter<Object, T> primitive = heldParser(value, Boolean.class, context);
            return primitive != null ? primitive.getBoolean(value, context) : PrimitiveTargetTypeConverter.super.getBoolean(value, context);
        }

        @SuppressWarnings("unchecked")
        @Override
        public @Nullable PrimitiveTargetTypeConverter<S, T> primitiveParser() {
            if (unchanged || !(typeConverter() instanceof PrimitiveTargetTypeConverter<?, ?> primitive)) {
                return null;
            }
            return (PrimitiveTargetTypeConverter<S, T>) primitive.primitiveParser();
        }

        private static ConversionErrorException notConvertible(Argument<?> primitive, @Nullable Object value) {
            return new ConversionErrorException(primitive, new IllegalArgumentException("Cannot convert [" + value + "] to " + primitive.getTypeName()));
        }

        @SuppressWarnings("unchecked")
        @Nullable
        private PrimitiveTargetTypeConverter<Object, T> heldParser(@Nullable S value, Class<?> wrapperType, ConversionContext context) {
            if (value == null || unchanged || targetType != wrapperType || value.getClass() != sourceType
                || context.getAnnotationMetadata() != annotationMetadata) {
                return null;
            }
            return typeConverter() instanceof PrimitiveTargetTypeConverter<?, ?> primitive ? (PrimitiveTargetTypeConverter<Object, T>) primitive : null;
        }

        private TypeConverter<Object, T> typeConverter() {
            DefaultMutableConversionService.ConverterCache cache = conversionService.converterCache;
            Resolution<T> current = resolution;
            if (current == null || current.generation != cache.generation) {
                current = new Resolution<>(cache.generation, conversionService.resolveTypeConverter(sourceType, targetType, formattingAnnotation, cache));
                resolution = current;
            }
            return current.typeConverter;
        }

        private record Resolution<T>(long generation, TypeConverter<Object, T> typeConverter) {
        }
    }

    /**
     * Converts a {@link CharSequence} to an {@link Integer}, or an {@code int} without boxing it.
     */
    static final class CharSequenceToIntegerConverter implements PrimitiveTargetTypeConverter<CharSequence, Integer> {

        @Override
        public PrimitiveTargetTypeConverter<CharSequence, Integer> primitiveParser() {
            return this;
        }

        @Override
        public Optional<Integer> convert(CharSequence object, Class<Integer> targetType, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                int parsed = object instanceof String s ? Integer.parseInt(s) : Integer.parseInt(object, 0, object.length(), 10);
                return Optional.of(parsed);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        }

        @Override
        public OptionalInt findInt(CharSequence object, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return OptionalInt.empty();
            }
            try {
                int parsed = object instanceof String s ? Integer.parseInt(s) : Integer.parseInt(object, 0, object.length(), 10);
                return OptionalInt.of(parsed);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return OptionalInt.empty();
            }
        }

        @Override
        public int getInt(CharSequence object, ConversionContext context) {
            if (!StringUtils.isEmpty(object)) {
                try {
                    return object instanceof String s ? Integer.parseInt(s) : Integer.parseInt(object, 0, object.length(), 10);
                } catch (NumberFormatException e) {
                    // converted again below, which rejects it and fails as a conversion does
                }
            }
            return PrimitiveTargetTypeConverter.super.getInt(object, context);
        }
    }

    /**
     * Converts a {@link CharSequence} to a {@link Long}, or a {@code long} without boxing it.
     */
    static final class CharSequenceToLongConverter implements PrimitiveTargetTypeConverter<CharSequence, Long> {

        @Override
        public PrimitiveTargetTypeConverter<CharSequence, Long> primitiveParser() {
            return this;
        }

        @Override
        public Optional<Long> convert(CharSequence object, Class<Long> targetType, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                long parsed = object instanceof String s ? Long.parseLong(s) : Long.parseLong(object, 0, object.length(), 10);
                return Optional.of(parsed);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        }

        @Override
        public OptionalLong findLong(CharSequence object, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return OptionalLong.empty();
            }
            try {
                long parsed = object instanceof String s ? Long.parseLong(s) : Long.parseLong(object, 0, object.length(), 10);
                return OptionalLong.of(parsed);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return OptionalLong.empty();
            }
        }

        @Override
        public long getLong(CharSequence object, ConversionContext context) {
            if (!StringUtils.isEmpty(object)) {
                try {
                    return object instanceof String s ? Long.parseLong(s) : Long.parseLong(object, 0, object.length(), 10);
                } catch (NumberFormatException e) {
                    // converted again below, which rejects it and fails as a conversion does
                }
            }
            return PrimitiveTargetTypeConverter.super.getLong(object, context);
        }
    }

    /**
     * Converts a {@link CharSequence} to a {@link Double}, or a {@code double} without boxing it.
     */
    static final class CharSequenceToDoubleConverter implements PrimitiveTargetTypeConverter<CharSequence, Double> {

        @Override
        public PrimitiveTargetTypeConverter<CharSequence, Double> primitiveParser() {
            return this;
        }

        @Override
        public Optional<Double> convert(CharSequence object, Class<Double> targetType, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                return Optional.of(Double.valueOf(object.toString()));
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        }

        @Override
        public OptionalDouble findDouble(CharSequence object, ConversionContext context) {
            if (StringUtils.isEmpty(object)) {
                return OptionalDouble.empty();
            }
            try {
                return OptionalDouble.of(Double.parseDouble(object.toString()));
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return OptionalDouble.empty();
            }
        }

        @Override
        public double getDouble(CharSequence object, ConversionContext context) {
            if (!StringUtils.isEmpty(object)) {
                try {
                    return Double.parseDouble(object.toString());
                } catch (NumberFormatException e) {
                    // converted again below, which rejects it and fails as a conversion does
                }
            }
            return PrimitiveTargetTypeConverter.super.getDouble(object, context);
        }
    }

    /**
     * Converts a {@link CharSequence} to a {@link Boolean}, or a {@code boolean}: yes, y, on and
     * true, in any case, are true, and anything else is false.
     */
    static final class CharSequenceToBooleanConverter implements PrimitiveTargetTypeConverter<CharSequence, Boolean> {

        @Override
        public PrimitiveTargetTypeConverter<CharSequence, Boolean> primitiveParser() {
            return this;
        }

        @Override
        public Optional<Boolean> convert(CharSequence object, Class<Boolean> targetType, ConversionContext context) {
            return Optional.of(getBoolean(object, context));
        }

        @Override
        public boolean getBoolean(CharSequence object, ConversionContext context) {
            return switch (object.length()) {
                case 1 -> (object.charAt(0) | 0x20) == 'y';
                case 2 -> (object.charAt(0) | 0x20) == 'o' && (object.charAt(1) | 0x20) == 'n';
                case 3 -> (object.charAt(0) | 0x20) == 'y' && (object.charAt(1) | 0x20) == 'e' && (object.charAt(2) | 0x20) == 's';
                case 4 -> (object.charAt(0) | 0x20) == 't' && (object.charAt(1) | 0x20) == 'r' && (object.charAt(2) | 0x20) == 'u' && (object.charAt(3) | 0x20) == 'e';
                default -> false;
            };
        }
    }
}
