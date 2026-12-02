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

import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.converters.MultiValuesConverterFactory;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.convert.format.FormattingTypeConverter;
import io.micronaut.core.convert.format.ReadableBytes;
import io.micronaut.core.convert.format.ReadableBytesTypeConverter;
import io.micronaut.core.convert.value.ConvertibleValues;
import io.micronaut.core.convert.value.ConvertibleValuesMap;
import io.micronaut.core.io.IOUtils;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.CopyOnWriteMap;
import io.micronaut.core.util.ObjectUtils;
import io.micronaut.core.util.StringUtils;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.DecimalFormat;
import java.text.NumberFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Currency;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.Queue;
import java.util.SequencedSet;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static io.micronaut.core.reflect.ReflectionUtils.EMPTY_CLASS_ARRAY;

/**
 * The default conversion service. Handles basic type conversion operations.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public class DefaultMutableConversionService implements MutableConversionService {

    static final TypeConverter UNCONVERTIBLE = (object, targetType, context) -> Optional.empty();
    private static final int CACHE_MAX = 256;
    private static final int CACHE_EVICTION_BATCH = 64;
    /**
     * The maximum length of a string converted to {@link BigInteger} or {@link BigDecimal}. Parsing
     * costs quadratic time in the number of digits.
     */
    private static final int MAX_BIG_NUMBER_LENGTH = 1000;
    private static final Optional<Optional<?>> EMPTY_OPTIONAL = Optional.of(Optional.empty());
    private static final Optional<OptionalInt> EMPTY_OPTIONAL_INT = Optional.of(OptionalInt.empty());
    private static final Optional<OptionalLong> EMPTY_OPTIONAL_LONG = Optional.of(OptionalLong.empty());
    private static final Argument<String> DEFAULT_MAP_KEY_ARGUMENT = Argument.of(String.class, "K");
    private static final Argument<String> DEFAULT_PROPERTIES_VAL_ARGUMENT = Argument.of(String.class, "V");
    private static final Argument<Object> DEFAULT_MAP_VAL_ARGUMENT = Argument.of(Object.class, "V");

    private static final Map<Class<?>, List<Class<?>>> COMMON_TYPE_HIERARCHY = HashMap.newHashMap(48);

    static {
        // Optimize common hierarchy scenarios
        COMMON_TYPE_HIERARCHY.put(Object.class, List.of(Object.class));
        COMMON_TYPE_HIERARCHY.put(String.class, List.of(String.class, CharSequence.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(CharSequence.class, List.of(CharSequence.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Boolean.class, List.of(Boolean.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Character.class, List.of(Character.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Number.class, List.of(Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Integer.class, List.of(Integer.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Double.class, List.of(Double.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Float.class, List.of(Float.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Long.class, List.of(Long.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Short.class, List.of(Short.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Byte.class, List.of(Byte.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(BigInteger.class, List.of(BigInteger.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(BigDecimal.class, List.of(BigDecimal.class, Number.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Optional.class, List.of(Optional.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(OptionalInt.class, List.of(OptionalInt.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(OptionalLong.class, List.of(OptionalLong.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(URI.class, List.of(URI.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(URL.class, List.of(URL.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(UUID.class, List.of(UUID.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Duration.class, List.of(Duration.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Instant.class, List.of(Instant.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(LocalDate.class, List.of(LocalDate.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(LocalDateTime.class, List.of(LocalDateTime.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Date.class, List.of(Date.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(String[].class, List.of(String[].class, Object[].class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Object[].class, List.of(Object[].class, Object.class));
        COMMON_TYPE_HIERARCHY.put(byte[].class, List.of(byte[].class, Object.class));
        COMMON_TYPE_HIERARCHY.put(int[].class, List.of(int[].class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Iterable.class, List.of(Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Collection.class, List.of(Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(List.class, List.of(List.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Set.class, List.of(Set.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(ArrayList.class, List.of(ArrayList.class, List.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(LinkedList.class, List.of(LinkedList.class, List.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(HashSet.class, List.of(HashSet.class, Set.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(LinkedHashSet.class, List.of(LinkedHashSet.class, Set.class, Collection.class, Iterable.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(Map.class, List.of(Map.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(HashMap.class, List.of(HashMap.class, Map.class, Object.class));
        COMMON_TYPE_HIERARCHY.put(LinkedHashMap.class, List.of(LinkedHashMap.class, Map.class, Object.class));
    }

    /**
     * The converters looked up for pairs, replaced by a new generation after each registration or removal of a
     * converter: a lookup writes what it found to the generation it started with, so that what it read before a
     * change does not outlive it.
     */
    @SuppressWarnings("java:S3077") // the generation is replaced, not mutated through the field: volatile only publishes it
    volatile ConverterCache converterCache = new ConverterCache();

    /**
     * The internal converters added during the startup.
     * The collection should be modified in the synchronous way only during the startup, after that it should be immutable.
     */
    private final Map<ConvertiblePair, TypeConverter> internalConverters = HashMap.newHashMap(300);

    /**
     * Two-level identity lookup for unformatted internal converters: avoids ConvertiblePair allocation on hot lookups.
     */
    private final IdentityHashMap<Class<?>, IdentityHashMap<Class<?>, TypeConverter>> internalUnformatted = new IdentityHashMap<>(32);

    /**
     * The custom converters added after the startup or in a way we cannot prevent concurrent access.
     */
    private final Map<ConvertiblePair, TypeConverter> customConverters = new ConcurrentHashMap<>();

    /**
     * Two-level concurrent lookup for unformatted custom converters.
     */
    private final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, TypeConverter>> customUnformatted = new ConcurrentHashMap<>();

    private volatile boolean hasCustomConverters;

    /**
     * True while batch-registering internal converters during startup/reset so cache invalidation runs once.
     */
    private boolean batchRegistering;

    /**
     * The converter each pair was registered for: the pair's own converter, or the one a variation of
     * the source type was registered with, so that a removal takes the variations that still belong
     * to the converter and leaves a pair something else registered since.
     */
    private final Map<ConvertiblePair, Registration> internalConverterOwners = CollectionUtils.newHashMap(300);
    private final Map<ConvertiblePair, Registration> customConverterOwners = new ConcurrentHashMap<>();

    /**
     * The converters of strings to the primitive arguments, which {@link #resolveConverter(Class, Argument)}
     * returns for {@link Argument#INT} and the other constants: they look up the converter on the first
     * conversion, like any resolved converter.
     */
    private final DefaultConversionServiceConverters.CachingResolvedConverter<String, Integer> stringToInt =
        new DefaultConversionServiceConverters.CachingResolvedConverter<>(this, String.class, Argument.INT);
    private final DefaultConversionServiceConverters.CachingResolvedConverter<String, Long> stringToLong =
        new DefaultConversionServiceConverters.CachingResolvedConverter<>(this, String.class, Argument.LONG);
    private final DefaultConversionServiceConverters.CachingResolvedConverter<String, Double> stringToDouble =
        new DefaultConversionServiceConverters.CachingResolvedConverter<>(this, String.class, Argument.DOUBLE);
    private final DefaultConversionServiceConverters.CachingResolvedConverter<String, Boolean> stringToBoolean =
        new DefaultConversionServiceConverters.CachingResolvedConverter<>(this, String.class, Argument.BOOLEAN);

    /**
     * Whether this is the default conversion service itself, not a subclass that may override a conversion.
     */
    private final boolean exactClass = getClass() == DefaultMutableConversionService.class;

    /**
     * The mutable conversion service which is adding new converters to the internal collection which is not synchronized.
     */
    private final MutableConversionService internalMutableConversionService = new MutableConversionService() {

        @Override
        public <S, T> void addConverter(Class<S> sourceType, Class<T> targetType, Function<S, T> typeConverter) {
            addInternalConverter(sourceType, targetType, typeConverter);
        }

        @Override
        public <S, T> void addConverter(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
            addInternalConverter(sourceType, targetType, typeConverter);
        }

        @Override
        public <S, T> boolean removeConverter(Class<S> sourceType, Class<T> targetType) {
            return removeConverterAnalyzeSource(internalConverters, sourceType, targetType, null);
        }

        @Override
        public <S, T> boolean removeConverter(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
            return removeConverterAnalyzeSource(internalConverters, sourceType, targetType, typeConverter);
        }

        @Override
        public <T> Optional<T> convert(@Nullable Object object, Class<T> targetType, ConversionContext context) {
            return DefaultMutableConversionService.this.convert(object, targetType, context);
        }

        @Override
        public <S, T> Optional<T> convert(@Nullable S object, Class<? super S> sourceType, Class<T> targetType, ConversionContext context) {
            return DefaultMutableConversionService.this.convert(object, sourceType, targetType, context);
        }

        @Override
        public <S, T> boolean canConvert(Class<S> sourceType, Class<T> targetType) {
            return DefaultMutableConversionService.this.canConvert(sourceType, targetType);
        }

        @Override
        public <T> Optional<T> convert(@Nullable Object object, Class<T> targetType) {
            return DefaultMutableConversionService.this.convert(object, targetType);
        }

        @Override
        public <T> Optional<T> convert(@Nullable Object object, Argument<T> targetType) {
            return DefaultMutableConversionService.this.convert(object, targetType);
        }

        @Override
        public <T> Optional<T> convert(@Nullable Object object, ArgumentConversionContext<T> context) {
            return DefaultMutableConversionService.this.convert(object, context);
        }

        @Override
        public <T> T convertRequired(@Nullable Object value, Class<T> type) {
            return DefaultMutableConversionService.this.convertRequired(value, type);
        }

        @Override
        public <T> T convertRequired(@Nullable Object value, Argument<T> argument) {
            return DefaultMutableConversionService.this.convertRequired(value, argument);
        }

        @Override
        public <T> T convertRequired(@Nullable Object value, ArgumentConversionContext<T> context) {
            return DefaultMutableConversionService.this.convertRequired(value, context);
        }
    };

    /**
     * Constructor.
     */
    public DefaultMutableConversionService() {
        registerDefaultConverters();
    }

    @SuppressWarnings("unchecked")
    @Override
    public <S, T> Optional<T> convert(@Nullable S object, Class<? super S> sourceType, Class<T> targetType, ConversionContext context) {
        if (object == null || targetType == null || context == null) {
            return Optional.empty();
        }
        targetType = targetType.isPrimitive() ? (Class<T>) ReflectionUtils.getWrapperType(targetType) : targetType;
        if (isUnchanged(object, targetType)) {
            return Optional.of((T) object);
        }

        String formattingAnnotation = context == ConversionContext.DEFAULT ? null : formattingAnnotation(context.getAnnotationMetadata());
        TypeConverter<Object, T> typeConverter = resolveTypeConverter(sourceType, targetType, formattingAnnotation);
        if (typeConverter == UNCONVERTIBLE) {
            return Optional.empty();
        }
        return typeConverter.convert(object, targetType, context);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Optional<T> convert(@Nullable Object object, Argument<T> targetType) {
        if (object == null) {
            return Optional.empty();
        }
        if (exactClass) {
            Class<T> type = targetType.getType();
            Class<T> wrappedType = type.isPrimitive() ? (Class<T>) ReflectionUtils.getWrapperType(type) : type;
            if (isUnchanged(object, wrappedType)) {
                return Optional.of((T) object);
            }
            return convert(object, (Class<Object>) object.getClass(), wrappedType, ImmutableArgumentConversionContext.of(targetType));
        }
        return MutableConversionService.super.convert(object, targetType);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <S, T> Optional<T> convert(@Nullable S object, Class<? super S> sourceType, Argument<T> targetType) {
        if (object == null) {
            return Optional.empty();
        }
        if (exactClass) {
            Class<T> type = targetType.getType();
            Class<T> wrappedType = type.isPrimitive() ? (Class<T>) ReflectionUtils.getWrapperType(type) : type;
            if (isUnchanged(object, wrappedType)) {
                return Optional.of((T) object);
            }
            return convert(object, sourceType, wrappedType, ImmutableArgumentConversionContext.of(targetType));
        }
        return MutableConversionService.super.convert(object, sourceType, targetType);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T convertRequired(@Nullable Object value, Class<T> type) {
        if (exactClass && value != null) {
            Class<T> wrappedType = type.isPrimitive() ? (Class<T>) ReflectionUtils.getWrapperType(type) : type;
            if (isUnchanged(value, wrappedType)) {
                return (T) value;
            }
        }
        return MutableConversionService.super.convertRequired(value, type);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <S, T> TypeConverter<S, T> resolveConverter(Class<S> sourceType, Argument<T> argument) {
        if (!exactClass) {
            // a subclass may override the conversion: it converts every value
            return MutableConversionService.super.resolveConverter(sourceType, argument);
        }
        if (sourceType == String.class) {
            // shared: the values of requests convert strings to these arguments, e.g. with NamedValues.getInt
            if (argument == Argument.INT) {
                return (TypeConverter<S, T>) stringToInt;
            } else if (argument == Argument.LONG) {
                return (TypeConverter<S, T>) stringToLong;
            } else if (argument == Argument.DOUBLE) {
                return (TypeConverter<S, T>) stringToDouble;
            } else if (argument == Argument.BOOLEAN) {
                return (TypeConverter<S, T>) stringToBoolean;
            }
        }
        return new DefaultConversionServiceConverters.CachingResolvedConverter<>(this, sourceType, argument);
    }

    @Nullable
    static String formattingAnnotation(AnnotationMetadata annotationMetadata) {
        if (annotationMetadata == AnnotationMetadata.EMPTY_METADATA) {
            return null;
        }
        if (annotationMetadata.hasStereotypeNonRepeating(Format.class)) {
            return annotationMetadata.getAnnotationNameByStereotype(Format.class).orElse(null);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private <T> TypeConverter<Object, T> resolveTypeConverter(Class<?> sourceType, Class<T> targetType, @Nullable String formattingAnnotation) {
        if (formattingAnnotation == null) {
            IdentityHashMap<Class<?>, TypeConverter> targetMap = internalUnformatted.get(sourceType);
            if (targetMap != null) {
                TypeConverter<Object, T> converter = targetMap.get(targetType);
                if (converter != null) {
                    return converter;
                }
            }
            return resolveUnformattedFromCache(sourceType, targetType, converterCache);
        }
        return resolveTypeConverter(sourceType, targetType, formattingAnnotation, converterCache);
    }

    @SuppressWarnings("unchecked")
    private <T> TypeConverter<Object, T> resolveUnformattedFromCache(Class<?> sourceType, Class<T> targetType, ConverterCache cache) {
        TypeConverter<Object, T> typeConverter = cache.getUnformatted(sourceType, targetType);
        if (typeConverter == null) {
            if (hasCustomConverters) {
                ConcurrentHashMap<Class<?>, TypeConverter> customTargets = customUnformatted.get(sourceType);
                if (customTargets != null) {
                    typeConverter = customTargets.get(targetType);
                }
            }
            if (typeConverter == null) {
                typeConverter = findTypeConverter(sourceType, targetType, null);
            }
            cache.putUnformatted(sourceType, targetType, typeConverter);
        }
        return typeConverter;
    }

    @SuppressWarnings("unchecked")
    final <T> TypeConverter<Object, T> resolveTypeConverter(Class<?> sourceType, Class<T> targetType, @Nullable String formattingAnnotation, ConverterCache cache) {
        if (formattingAnnotation == null) {
            IdentityHashMap<Class<?>, TypeConverter> targetMap = internalUnformatted.get(sourceType);
            if (targetMap != null) {
                TypeConverter<Object, T> converter = targetMap.get(targetType);
                if (converter != null) {
                    return converter;
                }
            }
            return resolveUnformattedFromCache(sourceType, targetType, cache);
        }
        ConvertiblePair pair = new ConvertiblePair(sourceType, targetType, formattingAnnotation);
        TypeConverter<Object, T> typeConverter = findConverter(pair, cache);
        if (typeConverter == null) {
            // the exact pair first: the hierarchy of a primitive source type is empty
            typeConverter = hasCustomConverters ? customConverters.get(pair) : null;
            if (typeConverter == null) {
                typeConverter = findTypeConverter(sourceType, targetType, formattingAnnotation);
            }
            cache.put(pair, typeConverter);
        }
        return typeConverter;
    }

    @Override
    public <S, T> boolean canConvert(Class<S> sourceType, Class<T> targetType) {
        return resolveTypeConverter(sourceType, targetType, null) != UNCONVERTIBLE;
    }

    @Nullable
    private <T, S> TypeConverter<T, S> findConverter(ConvertiblePair pair, ConverterCache cache) {
        TypeConverter typeConverter = internalConverters.get(pair);
        if (typeConverter != null) {
            return typeConverter;
        }
        return cache.converters.get(pair);
    }

    @Nullable
    private <T, S> TypeConverter<T, S> findRegisteredConverter(ConvertiblePair pair) {
        TypeConverter typeConverter = internalConverters.get(pair);
        if (typeConverter != null) {
            return typeConverter;
        }
        return hasCustomConverters ? customConverters.get(pair) : null;
    }

    @Override
    public <S, T> void addConverter(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
        // a registration and a removal of custom converters do not overlap: a removal takes what it read
        synchronized (customConverterOwners) {
            addConverterAnalyzeSource(customConverters, sourceType, targetType, typeConverter, new Registration(typeConverter, sourceType, targetType));
            hasCustomConverters = true;
            invalidateConverterCache();
        }
    }

    @Override
    public <S, T> boolean removeConverter(Class<S> sourceType, Class<T> targetType) {
        synchronized (customConverterOwners) {
            boolean removed = removeConverterAnalyzeSource(customConverters, sourceType, targetType, null);
            if (removed) {
                hasCustomConverters = !customConverters.isEmpty();
            }
            return removed;
        }
    }

    @Override
    public <S, T> boolean removeConverter(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
        synchronized (customConverterOwners) {
            boolean removed = removeConverterAnalyzeSource(customConverters, sourceType, targetType, typeConverter);
            if (removed) {
                hasCustomConverters = !customConverters.isEmpty();
            }
            return removed;
        }
    }

    /**
     * Add internal converter.
     *
     * @param sourceType    The source type
     * @param targetType    The target type
     * @param typeConverter The converter
     * @param <S>           The source type
     * @param <T>           The target type
     */
    @Internal
    public <S, T> void addInternalConverter(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
        addConverterAnalyzeSource(internalConverters, sourceType, targetType, typeConverter, new Registration(typeConverter, sourceType, targetType));
        if (!batchRegistering) {
            invalidateConverterCache();
        }
    }

    private <S, T> void addConverterAnalyzeSource(Map<ConvertiblePair, TypeConverter> typeConverters,
                                                  Class<S> sourceType,
                                                  Class<T> targetType,
                                                  TypeConverter<S, T> typeConverter,
                                                  Registration owner) {
        addConverterToMap(typeConverters, sourceType, targetType, typeConverter, owner);
        // Add variations of common representations of the source type
        if (sourceType == CharSequence.class) {
            TypeConverter<String, T> converter;
            if (typeConverter instanceof FormattingTypeConverter<S, T, ?> formattingTypeConverter) {
                converter = new FormattingTypeConverter<>() {

                    @Override
                    public Class<Annotation> annotationType() {
                        return (Class<Annotation>) formattingTypeConverter.annotationType();
                    }

                    @Override
                    public Optional<T> convert(String value, Class<T> targetType, ConversionContext context) {
                        return typeConverter.convert((S) value.toString(), (Class<T>) CharSequence.class, context);
                    }
                };
            } else {
                // a String is already a CharSequence: register directly without wrapper lambda
                converter = (TypeConverter) typeConverter;
            }
            addConverterToMap(typeConverters, String.class, targetType, converter, owner);
        } else if (sourceType == String.class) {
            addConverterToMap(typeConverters, CharSequence.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Iterable.class) {
            // Recursively add implementations
            addConverterAnalyzeSource(typeConverters, Collection.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Collection.class) {
            // Recursively add implementations
            addConverterAnalyzeSource(typeConverters, List.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterAnalyzeSource(typeConverters, Set.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterAnalyzeSource(typeConverters, Queue.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterAnalyzeSource(typeConverters, Deque.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Queue.class) {
            // Recursively add implementations
            addConverterAnalyzeSource(typeConverters, Deque.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == List.class) {
            addConverterToMap(typeConverters, ArrayList.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterToMap(typeConverters, LinkedList.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Set.class) {
            addConverterToMap(typeConverters, HashSet.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterToMap(typeConverters, LinkedHashSet.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Map.class) {
            addConverterToMap(typeConverters, HashMap.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterToMap(typeConverters, LinkedHashMap.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterToMap(typeConverters, ConcurrentHashMap.class, targetType, (TypeConverter) typeConverter, owner);
        } else if (sourceType == Deque.class) {
            addConverterToMap(typeConverters, LinkedList.class, targetType, (TypeConverter) typeConverter, owner);
            addConverterToMap(typeConverters, ArrayDeque.class, targetType, (TypeConverter) typeConverter, owner);
        }
    }

    /**
     * Removes the converters registered for the source and target types, whatever formatting annotation
     * they carry, or only the given one when it is not null, and the variations
     * {@link #addConverterAnalyzeSource} registered with each of them that still belong to it: a variation
     * something else registered over since is left alone, and so is the same converter registered for
     * other types.
     */
    private boolean removeConverterAnalyzeSource(Map<ConvertiblePair, TypeConverter> typeConverters, Class<?> sourceType, Class<?> targetType, @Nullable TypeConverter<?, ?> converter) {
        Map<ConvertiblePair, Registration> owners = ownersOf(typeConverters);
        // the registrations for these types themselves, not a variation another registered over the pair
        Set<Registration> removed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Registration registration : owners.values()) {
            if (registration.source == sourceType && registration.target == targetType && (converter == null || registration.converter == converter)) {
                removed.add(registration);
            }
        }
        if (removed.isEmpty()) {
            return false;
        }
        boolean isInternal = typeConverters == internalConverters;
        owners.entrySet().removeIf(entry -> {
            if (!removed.contains(entry.getValue())) {
                return false;
            }
            ConvertiblePair pair = entry.getKey();
            typeConverters.remove(pair);
            if (pair.formattingAnnotation == null) {
                if (isInternal) {
                    IdentityHashMap<Class<?>, TypeConverter> targets = internalUnformatted.get(pair.source);
                    if (targets != null) {
                        targets.remove(pair.target);
                    }
                } else {
                    ConcurrentHashMap<Class<?>, TypeConverter> targets = customUnformatted.get(pair.source);
                    if (targets != null) {
                        targets.remove(pair.target);
                    }
                }
            }
            return true;
        });
        invalidateConverterCache();
        return true;
    }

    private Map<ConvertiblePair, Registration> ownersOf(Map<ConvertiblePair, TypeConverter> typeConverters) {
        return typeConverters == internalConverters ? internalConverterOwners : customConverterOwners;
    }

    private <S, T> void addConverterToMap(Map<ConvertiblePair, TypeConverter> typeConverters,
                                          Class<S> sourceType,
                                          Class<T> targetType,
                                          TypeConverter<S, T> typeConverter,
                                          Registration owner) {
        ConvertiblePair pair = newPair(sourceType, targetType, typeConverter);
        typeConverters.put(pair, typeConverter);
        ownersOf(typeConverters).put(pair, owner);
        if (pair.formattingAnnotation == null) {
            if (typeConverters == internalConverters) {
                IdentityHashMap<Class<?>, TypeConverter> targets = internalUnformatted.get(sourceType);
                if (targets == null) {
                    targets = new IdentityHashMap<>(8);
                    internalUnformatted.put(sourceType, targets);
                }
                targets.put(targetType, typeConverter);
            } else {
                customUnformatted.computeIfAbsent(sourceType, k -> new ConcurrentHashMap<>())
                    .put(targetType, typeConverter);
            }
        }
    }

    @Override
    public <S, T> void addConverter(Class<S> sourceType, Class<T> targetType, Function<S, T> function) {
        addConverter(sourceType, targetType, TypeConverter.of(sourceType, targetType, function));
    }

    /**
     * Add internal converter.
     *
     * @param sourceType The source type
     * @param targetType The target type
     * @param function   The converter function
     * @param <S>        The source type
     * @param <T>        The target type
     */
    @Internal
    public <S, T> void addInternalConverter(Class<S> sourceType, Class<T> targetType, Function<S, T> function) {
        addInternalConverter(sourceType, targetType, TypeConverter.of(sourceType, targetType, function));
    }

    /**
     * Replaces the converters looked up so far, after the registered converters changed: a lookup that read
     * them before still writes to the generation it started with.
     */
    private void invalidateConverterCache() {
        converterCache = new ConverterCache();
    }

    /**
     * Default Converters.
     */
    @SuppressWarnings({"OptionalIsPresent", "unchecked"})
    private void registerDefaultConverters() {
        batchRegistering = true;
        try {
            registerDefaultConvertersInternal();
        } finally {
            batchRegistering = false;
            invalidateConverterCache();
        }
    }

    @SuppressWarnings({"OptionalIsPresent", "unchecked"})
    private void registerDefaultConvertersInternal() {
        LinkedHashMap<Class<?>, Class<?>> primitiveArrays = new LinkedHashMap<>();
        primitiveArrays.put(Boolean[].class, boolean[].class);
        primitiveArrays.put(Byte[].class, byte[].class);
        primitiveArrays.put(Character[].class, char[].class);
        primitiveArrays.put(Double[].class, double[].class);
        primitiveArrays.put(Float[].class, float[].class);
        primitiveArrays.put(Integer[].class, int[].class);
        primitiveArrays.put(Long[].class, long[].class);
        primitiveArrays.put(Short[].class, short[].class);

        // primitive array to wrapper array
        @SuppressWarnings("rawtypes")
        Function primitiveArrayToWrapperArray = ArrayUtils::toWrapperArray;
        // wrapper to primitive array converters
        Function<Object[], Object> wrapperArrayToPrimitiveArray = ArrayUtils::toPrimitiveArray;
        for (Map.Entry<Class<?>, Class<?>> e : primitiveArrays.entrySet()) {
            Class<?> wrapperArray = e.getKey();
            Class<?> primitiveArray = e.getValue();
            addInternalConverter(primitiveArray, wrapperArray, primitiveArrayToWrapperArray);
            addInternalConverter(wrapperArray, primitiveArray, (Function) wrapperArrayToPrimitiveArray);
        }

        // Object -> List
        addInternalConverter(Object.class, List.class, (object, targetType, context) -> {
            Optional<Argument<?>> firstTypeVariable = context.getFirstTypeVariable();
            Argument<?> argument = firstTypeVariable.orElse(Argument.OBJECT_ARGUMENT);
            Optional converted = DefaultMutableConversionService.this.convert(object, context.with(argument));
            if (converted.isPresent()) {
                return Optional.of(Collections.singletonList(converted.get()));
            }
            return Optional.empty();
        });

        addInternalConverter(byte[].class, String.class, (bytes, targetType, context) -> Optional.of(new String(bytes, context.getCharset())));

        // String -> Class
        addInternalConverter(CharSequence.class, Class.class, (object, targetType, context) -> {
            ClassLoader classLoader = targetType.getClassLoader();
            if (classLoader == null) {
                classLoader = DefaultMutableConversionService.class.getClassLoader();
            }
            //noinspection rawtypes
            return (Optional) ClassUtils.forName(object.toString(), classLoader);
        });

        // AnnotationClassValue -> Class
        addInternalConverter(AnnotationClassValue.class, Class.class, (object, targetType, context) -> object.getType());
        addInternalConverter(AnnotationClassValue.class, Object.class, (object, targetType, context) -> {
            if (targetType.equals(Class.class)) {
                return object.getType();
            } else if (CharSequence.class.isAssignableFrom(targetType)) {
                return Optional.of(object.getName());
            } else if (targetType.isArray() && CharSequence.class.isAssignableFrom(targetType.getComponentType())) {
                return Optional.of(new String[] {object.getName()});
            } else {
                Optional i = object.getInstance();
                if (i.isPresent() && targetType.isInstance(i.get())) {
                    return i;
                }
                return Optional.empty();
            }
        });
        addInternalConverter(AnnotationClassValue[].class, Class.class, (object, targetType, context) -> {
            if (object.length > 0) {
                final AnnotationClassValue o = object[0];
                if (o != null) {
                    return o.getType();
                }
            }
            return Optional.empty();
        });
        addInternalConverter(AnnotationClassValue[].class, Class[].class, (object, targetType, context) -> {
            List<Class<?>> classes = new ArrayList<>(object.length);
            for (AnnotationClassValue<?> annotationClassValue : object) {
                if (annotationClassValue != null) {
                    final Optional<? extends Class<?>> type = annotationClassValue.getType();
                    if (type.isPresent()) {
                        classes.add(type.get());
                    }
                }
            }
            return Optional.of(classes.toArray(EMPTY_CLASS_ARRAY));
        });

        // URI -> URL
        addInternalConverter(URI.class, URL.class, uri -> {
            try {
                return uri.toURL();
            } catch (MalformedURLException e) {
                return null;
            }
        });

        // InputStream -> String
        addInternalConverter(InputStream.class, String.class, (object, targetType, context) -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(object, context.getCharset()))) {
                return Optional.of(IOUtils.readText(reader));
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            }
        });

        // String -> byte[]
        addInternalConverter(CharSequence.class, byte[].class, (object, targetType, context) -> Optional.of(object.toString().getBytes(context.getCharset())));
        addInternalConverter(Integer.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Integer.BYTES).putInt(object).array()));
        addInternalConverter(Character.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Integer.BYTES).putChar(object).array()));
        addInternalConverter(Long.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Long.BYTES).putLong(object).array()));
        addInternalConverter(Short.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Short.BYTES).putShort(object).array()));
        addInternalConverter(Double.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Double.BYTES).putDouble(object).array()));
        addInternalConverter(Float.class, byte[].class, (object, targetType, context) -> Optional.of(ByteBuffer.allocate(Float.BYTES).putFloat(object).array()));

        // InputStream -> Number
        addInternalConverter(InputStream.class, Number.class, (object, targetType, context) -> {
            Optional<String> convert = DefaultMutableConversionService.this.convert(object, String.class, context);
            if (convert.isPresent()) {
                return convert.flatMap(val -> DefaultMutableConversionService.this.convert(val, targetType, context));
            }
            return Optional.empty();
        });

        // Reader -> String
        addInternalConverter(Reader.class, String.class, (object, targetType, context) -> {
            try (BufferedReader reader = object instanceof BufferedReader bufferedReader ? bufferedReader : new BufferedReader(object)) {
                return Optional.of(IOUtils.readText(reader));
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            }
        });

        // CharSequence -> String
        addInternalConverter(CharSequence.class, String.class, (object, targetType, context) -> Optional.of(object.toString()));

        // String -> File
        addInternalConverter(CharSequence.class, File.class, (object, targetType, context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            return Optional.of(new File(object.toString()));
        });

        // String[] -> Enum
        addInternalConverter(String[].class, Enum.class, (object, targetType, context) -> {
            if (object == null || object.length == 0) {
                return Optional.empty();
            }

            StringJoiner joiner = new StringJoiner("");
            for (String string : object) {
                joiner.add(string);
            }
            final String val = joiner.toString();
            return convert(val, targetType, context);
        });

        addInternalConverter(String[].class, CharSequence.class, (object, targetType, context) -> {
            if (object == null || object.length == 0) {
                return Optional.empty();
            }

            StringJoiner joiner = new StringJoiner("");
            for (String string : object) {
                joiner.add(string);
            }
            return convert(joiner.toString(), targetType, context);
        });

        // CharSequence -> Long for bytes
        ReadableBytesTypeConverter readableBytesTypeConverter = new ReadableBytesTypeConverter();
        addInternalConverter(CharSequence.class, Number.class, readableBytesTypeConverter);
        addInternalConverter(CharSequence.class, Long.class, new FormattingTypeConverter<CharSequence, Long, ReadableBytes>() {

            @Override
            public Class<ReadableBytes> annotationType() {
                return readableBytesTypeConverter.annotationType();
            }

            @Override
            public Optional<Long> convert(CharSequence object, Class<Long> targetType, ConversionContext context) {
                return readableBytesTypeConverter.convert(object, Number.class, context).map(Number::longValue);
            }
        });
        addInternalConverter(CharSequence.class, Integer.class, new FormattingTypeConverter<CharSequence, Integer, ReadableBytes>() {

            @Override
            public Class<ReadableBytes> annotationType() {
                return readableBytesTypeConverter.annotationType();
            }

            @Override
            public Optional<Integer> convert(CharSequence object, Class<Integer> targetType, ConversionContext context) {
                return readableBytesTypeConverter.convert(object, Number.class, context).map(Number::intValue);
            }
        });

        // CharSequence -> Date
        addInternalConverter(
                CharSequence.class,
                Date.class,
                (object, targetType, context) -> {
                    if (StringUtils.isEmpty(object)) {
                        return Optional.empty();
                    }
                    try {
                        SimpleDateFormat format = resolveFormat(context);
                        return Optional.of(format.parse(object.toString()));
                    } catch (ParseException e) {
                        context.reject(object, e);
                        return Optional.empty();
                    }
                }
        );

        // Date -> CharSequence
        addInternalConverter(
                Date.class,
                CharSequence.class,
                (object, targetType, context) -> {
                    SimpleDateFormat format = resolveFormat(context);
                    return Optional.of(format.format(object));
                }
        );

        // Number -> CharSequence
        addInternalConverter(
                Number.class,
                CharSequence.class,
                (object, targetType, context) -> {
                    NumberFormat format = resolveNumberFormat(context);
                    if (format != null) {
                        return Optional.of(format.format(object));
                    } else {
                        return Optional.of(object.toString());
                    }
                }
        );

        // String -> Path
        addInternalConverter(
                CharSequence.class,
                Path.class, (object, targetType, context) -> {
                    if (StringUtils.isEmpty(object)) {
                        return Optional.empty();
                    }
                    try {
                        return Optional.of(Paths.get(object.toString()));
                    } catch (Exception e) {
                        context.reject("Invalid path [" + object + " ]: " + e.getMessage(), e);
                        return Optional.empty();
                    }
                });
        addInternalConverter(
                Path.class,
                CharSequence.class,
                (object, targetType, context) -> Optional.of(object.toString())
        );

        // String -> Integer
        addInternalConverter(CharSequence.class, Integer.class, new DefaultConversionServiceConverters.CharSequenceToIntegerConverter());

        // String -> BigInteger
        addInternalConverter(CharSequence.class, BigInteger.class, (CharSequence object, Class<BigInteger> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            if (object.length() > MAX_BIG_NUMBER_LENGTH) {
                context.reject(object, new NumberFormatException("Number exceeds the maximum length of " + MAX_BIG_NUMBER_LENGTH + " characters"));
                return Optional.empty();
            }
            try {
                BigInteger converted = new BigInteger(object.toString());
                return Optional.of(converted);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Float
        addInternalConverter(CharSequence.class, Float.class, (CharSequence object, Class<Float> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                Float converted = Float.valueOf(object.toString());
                return Optional.of(converted);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Double
        addInternalConverter(CharSequence.class, Double.class, new DefaultConversionServiceConverters.CharSequenceToDoubleConverter());

        // String -> Long
        addInternalConverter(CharSequence.class, Long.class, new DefaultConversionServiceConverters.CharSequenceToLongConverter());

        // String -> Short
        addInternalConverter(CharSequence.class, Short.class, (CharSequence object, Class<Short> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                Short converted = Short.valueOf(object.toString());
                return Optional.of(converted);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Byte
        addInternalConverter(CharSequence.class, Byte.class, (CharSequence object, Class<Byte> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                Byte converted = Byte.valueOf(object.toString());
                return Optional.of(converted);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> BigDecimal
        addInternalConverter(CharSequence.class, BigDecimal.class, (CharSequence object, Class<BigDecimal> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            if (object.length() > MAX_BIG_NUMBER_LENGTH) {
                context.reject(object, new NumberFormatException("Number exceeds the maximum length of " + MAX_BIG_NUMBER_LENGTH + " characters"));
                return Optional.empty();
            }
            try {
                BigDecimal converted = new BigDecimal(object.toString());
                return Optional.of(converted);
            } catch (NumberFormatException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Boolean
        addInternalConverter(CharSequence.class, Boolean.class, new DefaultConversionServiceConverters.CharSequenceToBooleanConverter());

        // String -> URL
        addInternalConverter(CharSequence.class, URL.class, (CharSequence object, Class<URL> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                String spec = object.toString();
                if (!spec.contains("://")) {
                    spec = "http://" + spec;
                }
                return Optional.of(new URL(spec));
            } catch (MalformedURLException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> URI
        addInternalConverter(CharSequence.class, URI.class, (CharSequence object, Class<URI> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                return Optional.of(new URI(object.toString()));
            } catch (URISyntaxException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Locale
        addInternalConverter(CharSequence.class, Locale.class, (CharSequence object, Class<Locale> targetType, ConversionContext context) -> {
            try {
                return Optional.ofNullable(StringUtils.parseLocale(object.toString()));
            } catch (IllegalArgumentException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> UUID
        addInternalConverter(CharSequence.class, UUID.class, (CharSequence object, Class<UUID> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                return Optional.of(UUID.fromString(object.toString()));
            } catch (IllegalArgumentException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Currency
        addInternalConverter(CharSequence.class, Currency.class, (CharSequence object, Class<Currency> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                return Optional.of(Currency.getInstance(object.toString()));
            } catch (IllegalArgumentException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> TimeZone
        addInternalConverter(CharSequence.class, TimeZone.class, (CharSequence object, Class<TimeZone> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            return Optional.of(TimeZone.getTimeZone(object.toString()));
        });

        // String -> Charset
        addInternalConverter(CharSequence.class, Charset.class, (CharSequence object, Class<Charset> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                return Optional.of(Charset.forName(object.toString()));
            } catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        // String -> Character
        addInternalConverter(CharSequence.class, Character.class, (CharSequence object, Class<Character> targetType, ConversionContext context) -> {
            String str = object.toString();
            if (str.length() == 1) {
                return Optional.of(str.charAt(0));
            } else {
                return Optional.empty();
            }
        });

        // String -> Array
        addInternalConverter(CharSequence.class, Object[].class, (CharSequence object, Class<Object[]> targetType, ConversionContext context) -> {
            if (object instanceof AnnotationClassValue<?> annotationClassValue && targetType.equals(AnnotationClassValue[].class)) {
                AnnotationClassValue<?>[] array = new AnnotationClassValue<?>[1];
                array[0] = annotationClassValue;
                return Optional.of(array);
            }

            String str = object.toString();
            Class<?> componentType = ReflectionUtils.getWrapperType(targetType.getComponentType());
            int firstComma = str.indexOf(',');
            if (firstComma < 0) {
                Object[] newArray = (Object[]) Array.newInstance(componentType, 1);
                Optional<?> converted = convert(str, componentType);
                if (converted.isPresent()) {
                    newArray[0] = converted.get();
                }
                return Optional.of(newArray);
            }
            // Match str.split(",") semantics (drops trailing empty strings, keeps leading/middle empty strings)
            int endLimit = str.length();
            while (endLimit > 0 && str.charAt(endLimit - 1) == ',') {
                endLimit--;
            }
            if (endLimit == 0) {
                return Optional.of((Object[]) Array.newInstance(componentType, 0));
            }
            int count = countOf(str, ',', endLimit) + 1;
            Object[] newArray = (Object[]) Array.newInstance(componentType, count);
            TypeConverter<Object, Object> elementConverter = exactClass ? resolveTypeConverter(String.class, (Class) componentType, null) : null;
            int idx = 0;
            int start = 0;
            while (idx < count) {
                int end = str.indexOf(',', start);
                String token = (end < 0 || end >= endLimit) ? str.substring(start, endLimit) : str.substring(start, end);
                Optional<?> converted;
                if (exactClass) {
                    if (isUnchanged(token, componentType)) {
                        newArray[idx++] = token;
                        if (end < 0 || end >= endLimit) {
                            break;
                        }
                        start = end + 1;
                        continue;
                    }
                    converted = (elementConverter == null || elementConverter == UNCONVERTIBLE) ? Optional.empty() : elementConverter.convert(token, (Class) componentType, ConversionContext.DEFAULT);
                } else {
                    converted = convert(token, componentType);
                }
                if (converted.isPresent()) {
                    newArray[idx] = converted.get();
                }
                idx++;
                if (end < 0 || end >= endLimit) {
                    break;
                }
                start = end + 1;
            }
            return Optional.of(newArray);
        });

        // String -> Int Array
        addInternalConverter(CharSequence.class, int[].class, (CharSequence object, Class<int[]> targetType, ConversionContext context) -> {
            String str = object.toString();
            int endLimit = str.length();
            while (endLimit > 0 && str.charAt(endLimit - 1) == ',') {
                endLimit--;
            }
            if (endLimit == 0) {
                if (str.isEmpty()) {
                    int[] newArray = new int[1];
                    Optional<?> converted = convert(str, int.class);
                    if (converted.isPresent()) {
                        newArray[0] = (Integer) converted.get();
                    }
                    return Optional.of(newArray);
                }
                return Optional.of(new int[0]);
            }
            int count = countOf(str, ',', endLimit) + 1;
            int[] newArray = new int[count];
            TypeConverter<Object, Integer> intConverter = exactClass ? resolveTypeConverter(String.class, Integer.class, null) : null;
            PrimitiveTargetTypeConverter<CharSequence, Integer> primitiveParser =
                intConverter instanceof PrimitiveTargetTypeConverter<?, ?> p ? (PrimitiveTargetTypeConverter<CharSequence, Integer>) p.primitiveParser() : null;
            int idx = 0;
            int start = 0;
            while (idx < count) {
                int end = str.indexOf(',', start);
                int tokenEnd = (end < 0 || end >= endLimit) ? endLimit : end;
                if (primitiveParser != null) {
                    if (tokenEnd > start) {
                        OptionalInt parsed = primitiveParser.findInt(str.substring(start, tokenEnd), ConversionContext.DEFAULT);
                        if (parsed.isPresent()) {
                            newArray[idx] = parsed.getAsInt();
                        }
                    }
                } else {
                    String token = str.substring(start, tokenEnd);
                    Optional<?> converted = convert(token, int.class);
                    if (converted.isPresent()) {
                        newArray[idx] = (Integer) converted.get();
                    }
                }
                idx++;
                if (end < 0 || end >= endLimit) {
                    break;
                }
                start = end + 1;
            }
            return Optional.of(newArray);
        });

        // String -> Char Array
        addInternalConverter(String.class, char[].class, (String object, Class<char[]> targetType, ConversionContext context) -> Optional.of(object.toCharArray()));

        // Object[] -> String[]
        addInternalConverter(Object[].class, String[].class, (Object[] object, Class<String[]> targetType, ConversionContext context) -> {
            String[] strings = new String[object.length];
            for (int i = 0; i < object.length; i++) {
                Object o = object[i];
                if (o != null) {
                    strings[i] = o.toString();
                }
            }
            return Optional.of(strings);
        });

        // Collection -> String[]
        addInternalConverter(Collection.class, String[].class, (Collection collection, Class<String[]> targetType, ConversionContext context) -> {
            String[] strings = new String[collection.size()];
            int i = 0;
            for (Object o : collection) {
                if (o != null) {
                    strings[i++] = o.toString();
                }
            }
            return Optional.of(strings);
        });

        // String -> Enum
        addInternalConverter(CharSequence.class, Enum.class, new CharSequenceToEnumConverter<>());

        // Object -> String
        addInternalConverter(Object.class, String.class, (Object object, Class<String> targetType, ConversionContext context) -> Optional.of(object.toString()));

        // Number -> Number
        addInternalConverter(Number.class, Number.class, (Number object, Class<Number> targetType, ConversionContext context) -> {
            Class<?> targetNumberType = ReflectionUtils.getWrapperType(targetType);
            if (targetNumberType.isInstance(object)) {
                return Optional.of(object);
            }
            if (targetNumberType == Integer.class) {
                return Optional.of(object.intValue());
            }
            if (targetNumberType == Long.class) {
                return Optional.of(object.longValue());
            }
            if (targetNumberType == Short.class) {
                return Optional.of(object.shortValue());
            }
            if (targetNumberType == Byte.class) {
                return Optional.of(object.byteValue());
            }
            if (targetNumberType == Float.class) {
                return Optional.of(object.floatValue());
            }
            if (targetNumberType == Double.class) {
                return Optional.of(object.doubleValue());
            }
            if (targetNumberType == BigInteger.class) {
                if (object instanceof BigDecimal bigDecimal) {
                    return Optional.of(bigDecimal.toBigInteger());
                }
                return Optional.of(BigInteger.valueOf(object.longValue()));
            }
            if (targetNumberType == BigDecimal.class) {
                return Optional.of(new BigDecimal(object.toString()));
            }
            return Optional.empty();
        });

        // String -> List/Iterable
        addInternalConverter(CharSequence.class, Iterable.class, (CharSequence object, Class<Iterable> targetType, ConversionContext context) -> {
            Argument<?> componentType = firstTypeVariableOrObject(context);
            Class<?> targetComponentType = ReflectionUtils.getWrapperType(componentType.getType());
            // the tokens of split(",", -1), empty ones included, without the intermediate array
            String text = object.toString();
            int firstComma = text.indexOf(',');
            List<Object> list = new ArrayList<>(firstComma < 0 ? 1 : countOf(text, ',') + 1);
            if (exactClass && (targetComponentType == String.class || targetComponentType == Object.class || targetComponentType == CharSequence.class)) {
                if (firstComma < 0) {
                    list.add(text);
                } else {
                    int start = 0;
                    int end = firstComma;
                    while (true) {
                        list.add(end < 0 ? text.substring(start) : text.substring(start, end));
                        if (end < 0) {
                            break;
                        }
                        start = end + 1;
                        end = text.indexOf(',', start);
                    }
                }
                return CollectionUtils.convertCollection((Class) targetType, list);
            }
            ConversionContext newContext = context.with(componentType);
            if (exactClass) {
                TypeConverter<Object, Object> elementConverter = resolveTypeConverter(
                    String.class,
                    (Class) targetComponentType,
                    formattingAnnotation(newContext.getAnnotationMetadata())
                );
                if (elementConverter != UNCONVERTIBLE) {
                    if (firstComma < 0) {
                        Optional<?> converted = elementConverter.convert(text, (Class) targetComponentType, newContext);
                        if (converted.isPresent()) {
                            list.add(converted.get());
                        }
                    } else {
                        int start = 0;
                        int end = firstComma;
                        while (true) {
                            String token = end < 0 ? text.substring(start) : text.substring(start, end);
                            Optional<?> converted = elementConverter.convert(token, (Class) targetComponentType, newContext);
                            if (converted.isPresent()) {
                                list.add(converted.get());
                            }
                            if (end < 0) {
                                break;
                            }
                            start = end + 1;
                            end = text.indexOf(',', start);
                        }
                    }
                }
                return CollectionUtils.convertCollection((Class) targetType, list);
            }
            int start = 0;
            while (true) {
                int end = text.indexOf(',', start);
                String token = end < 0 ? text.substring(start) : text.substring(start, end);
                Optional<?> converted = convert(token, targetComponentType, newContext);
                if (converted.isPresent()) {
                    list.add(converted.get());
                }
                if (end < 0) {
                    break;
                }
                start = end + 1;
            }
            return CollectionUtils.convertCollection((Class) targetType, list);
        });

        TypeConverter<Object, Optional> objectToOptionalConverter = (object, targetType, context) -> {
            Argument<?> componentType = firstTypeVariableOrObject(context);
            Class<?> targetComponentType = ReflectionUtils.getWrapperType(componentType.getType());
            if (exactClass && isUnchanged(object, targetComponentType)) {
                return Optional.of(Optional.of(object));
            }
            AnnotationMetadata outerMetadata = context.getAnnotationMetadata();
            ArgumentConversionContext<?> argContext = context.with(componentType);
            ConversionContext newContext = (outerMetadata != componentType.getAnnotationMetadata() && !outerMetadata.isEmpty())
                ? argContext.with(outerMetadata)
                : argContext;
            Optional converted = convert(object, targetComponentType, newContext);
            if (converted.isPresent()) {
                return Optional.of(converted);
            }
            return (Optional) EMPTY_OPTIONAL;
        };

        // Optional handling
        addInternalConverter(Object.class, Optional.class, objectToOptionalConverter);

        addInternalConverter(Object.class, OptionalInt.class, (object, targetType, context) -> {
            Optional<Integer> converted = convert(object, Integer.class, context);
            return converted.isPresent() ? Optional.of(OptionalInt.of(converted.get())) : EMPTY_OPTIONAL_INT;
        });

        addInternalConverter(Object.class, OptionalLong.class, (object, targetType, context) -> {
            Optional<Long> converted = convert(object, Long.class, context);
            return converted.isPresent() ? Optional.of(OptionalLong.of(converted.get())) : EMPTY_OPTIONAL_LONG;
        });

        // Iterable -> String
        addInternalConverter(Iterable.class, String.class, (object, targetType, context) -> Optional.of(CollectionUtils.toString(object)));

        // Iterable -> Object
        addInternalConverter(Iterable.class, Object.class, (object, targetType, context) -> {
            if (Optional.class.isAssignableFrom(targetType)) {
                return objectToOptionalConverter.convert(object, (Class) targetType, context);
            }
            Iterator<?> i = object.iterator();
            int count = 0;
            Object value = null;
            while (i.hasNext()) {
                if (count > 0) {
                    context.reject(object, new ConversionErrorException(Argument.of(targetType), new IllegalArgumentException("Cannot convert an iterable with more than 1 value to a non collection object")));
                    return Optional.empty();
                }
                count++;
                value = i.next();
            }
            return convert(value, targetType, context);
        });

        // Iterable -> Iterable (inner type conversion)
        addInternalConverter(Iterable.class, Iterable.class, (object, targetType, context) -> {
            if (ConvertibleValues.class.isAssignableFrom(targetType)) {
                if (object instanceof ConvertibleValues) {
                    return Optional.of(object);
                }
                return Optional.empty();
            }
            Argument<?> componentType = firstTypeVariableOrObject(context);
            Class<?> targetComponentType = ReflectionUtils.getWrapperType(componentType.getType());

            if (targetType.isInstance(object) && targetComponentType == Object.class) {
                return Optional.of(object);
            }
            int sizeHint = object instanceof Collection<?> collection ? collection.size() : 10;
            Class<?> rawTargetType = targetType;
            Collection<Object> targetCollection;
            if (rawTargetType == Set.class) {
                targetCollection = HashSet.newHashSet(sizeHint);
            } else if (rawTargetType == LinkedHashSet.class || rawTargetType == SequencedSet.class) {
                targetCollection = LinkedHashSet.newLinkedHashSet(sizeHint);
            } else {
                targetCollection = new ArrayList<>(sizeHint);
            }
            ConversionContext newContext = null;
            String elemFormat = null;
            Class<?> lastSourceType = null;
            TypeConverter<Object, Object> lastConverter = null;
            for (Object o : object) {
                if (exactClass && o != null && isUnchanged(o, targetComponentType)) {
                    // the element as convert returns it, without converting it: a subclass may override convert
                    targetCollection.add(o);
                    continue;
                }
                if (newContext == null) {
                    newContext = context.with(componentType);
                    elemFormat = formattingAnnotation(newContext.getAnnotationMetadata());
                }
                Optional<?> converted;
                if (exactClass && o != null) {
                    Class<?> srcClass = o.getClass();
                    if (srcClass != lastSourceType) {
                        lastSourceType = srcClass;
                        lastConverter = resolveTypeConverter(srcClass, (Class) targetComponentType, elemFormat);
                    }
                    converted = (lastConverter == null || lastConverter == UNCONVERTIBLE) ? Optional.empty() : lastConverter.convert(o, (Class) targetComponentType, newContext);
                } else {
                    converted = convert(o, targetComponentType, newContext);
                }
                if (converted.isPresent()) {
                    targetCollection.add(converted.get());
                }
            }
            return CollectionUtils.convertCollection((Class) targetType, targetCollection);
        });

        // Object[] -> String
        addInternalConverter(Object[].class, String.class, (object, targetType, context) -> Optional.of(ArrayUtils.toString(object)));

        // Object[] -> Object[] (inner type conversion)
        addInternalConverter(Object[].class, Object[].class, (object, targetType, context) -> {
            Class<?> targetComponentType = targetType.getComponentType();
            List<Object> results = new ArrayList<>(object.length);
            for (Object o : object) {
                Optional<?> converted = convert(o, targetComponentType, context);
                if (converted.isPresent()) {
                    results.add(converted.get());
                }
            }
            return Optional.of(results.toArray((Object[]) Array.newInstance(targetComponentType, results.size())));
        });

        // Iterable -> Object[]
        addInternalConverter(Iterable.class, Object[].class, (object, targetType, context) -> {
            Class<?> targetComponentType = targetType.getComponentType();
            List<Object> results = new ArrayList<>();
            for (Object o : object) {
                Optional<?> converted = convert(o, targetComponentType, context);
                if (converted.isPresent()) {
                    results.add(converted.get());
                }
            }
            return Optional.of(results.toArray((Object[]) Array.newInstance(targetComponentType, results.size())));
        });

        addInternalConverter(Object[].class, Iterable.class, (object, targetType, context) ->
                convert(Arrays.asList(object), targetType, context)
        );

        addInternalConverter(Object.class, Object[].class, (object, targetType, context) -> {
            Class<?> targetComponentType = targetType.getComponentType();
            Optional<?> converted = convert(object, targetComponentType);
            if (converted.isPresent()) {
                Object[] result = (Object[]) Array.newInstance(targetComponentType, 1);
                result[0] = converted.get();
                return Optional.of(result);
            }
            return Optional.empty();
        });

        // Map -> Map (inner type conversion)
        addInternalConverter(Map.class, Map.class, (object, targetType, context) -> {
            Map<String, Argument<?>> typeVars = context.getTypeVariables();
            Argument<?> keyArgument = typeVars.isEmpty() ? DEFAULT_MAP_KEY_ARGUMENT : typeVars.getOrDefault("K", DEFAULT_MAP_KEY_ARGUMENT);
            boolean isProperties = targetType.equals(Properties.class);
            Argument<?> valArgument = typeVars.isEmpty()
                ? (isProperties ? DEFAULT_PROPERTIES_VAL_ARGUMENT : DEFAULT_MAP_VAL_ARGUMENT)
                : typeVars.getOrDefault("V", isProperties ? DEFAULT_PROPERTIES_VAL_ARGUMENT : DEFAULT_MAP_VAL_ARGUMENT);
            Class<?> keyType = isProperties ? Object.class : keyArgument.getType();
            Class<?> valueType = isProperties ? Object.class : valArgument.getType();
            ConversionContext keyContext = null;
            ConversionContext valContext = null;

            Map<Object, Object> newMap = isProperties ? new Properties() : LinkedHashMap.newLinkedHashMap(object.size());
            // Only an explicitly nullable value type opts into keeping null entries.
            boolean keepsNull = !isProperties && valArgument.isNullable();

            for (Object o : object.entrySet()) {
                Map.Entry<?, ?> entry = (Map.Entry) o;
                Object key = entry.getKey();
                Object value = entry.getValue();
                if (!keyType.isInstance(key)) {
                    if (keyContext == null) {
                        keyContext = context.with(keyArgument);
                    }
                    Optional<?> convertedKey = convert(key, keyType, keyContext);
                    if (convertedKey.isPresent()) {
                        key = convertedKey.get();
                    } else {
                        continue;
                    }
                }
                if (value == null) {
                    if (!keepsNull) {
                        continue;
                    }
                } else if (!valueType.isInstance(value) || value instanceof Map || value instanceof Collection) {
                    if (valContext == null) {
                        valContext = context.with(valArgument);
                    }
                    Optional<?> converted = convert(value, valueType, valContext);
                    if (converted.isPresent()) {
                        value = converted.get();
                    } else {
                        continue;
                    }
                }
                newMap.put(key, value);
            }
            return Optional.of(newMap);
        });

        addInternalConverter(Map.class, ConvertibleValues.class, (object, targetType, context) -> Optional.of(new ConvertibleValuesMap<Object>(object)));

        // Micronaut ByteBuffer -> byte for streamed results from HTTP clients
        addInternalConverter(io.micronaut.core.io.buffer.ByteBuffer.class, byte[].class, (object, targetType, context) -> {
            byte[] result = object.toByteArray();
            if (object instanceof ReferenceCounted counted) {
                counted.release();
            }
            return Optional.of(result);
        });

        // ConvertibleMultiValues -> [?]
        addInternalConverter(io.micronaut.core.convert.value.ConvertibleMultiValues.class, Iterable.class,
                new MultiValuesConverterFactory.MultiValuesToIterableConverter(this));
        addInternalConverter(io.micronaut.core.convert.value.ConvertibleMultiValues.class, Map.class,
                new MultiValuesConverterFactory.MultiValuesToMapConverter(this));
        addInternalConverter(io.micronaut.core.convert.value.ConvertibleMultiValues.class, Object.class,
                new MultiValuesConverterFactory.MultiValuesToObjectConverter(this));

        // [?] -> ConvertibleMultiValues
        addInternalConverter(Iterable.class, io.micronaut.core.convert.value.ConvertibleMultiValues.class,
                new MultiValuesConverterFactory.IterableToMultiValuesConverter(this));
        addInternalConverter(Map.class, io.micronaut.core.convert.value.ConvertibleMultiValues.class,
                new MultiValuesConverterFactory.MapToMultiValuesConverter(this));
        addInternalConverter(Object.class, io.micronaut.core.convert.value.ConvertibleMultiValues.class,
                new MultiValuesConverterFactory.ObjectToMultiValuesConverter(this));

        // CharSequence -> java.net.Proxy.Type
        addInternalConverter(CharSequence.class, Proxy.Type.class, new CharSequenceToEnumConverter<>());
        // Boolean -> String
        addInternalConverter(Boolean.class, String.class, Object::toString);

        // ReadBuffer
        addInternalConverter(ReadBuffer.class, byte[].class, (object, targetType, context) -> Optional.of(object.toArray()));
        addInternalConverter(ReadBuffer.class, String.class, (object, targetType, context) -> Optional.of(object.toString(context.getCharset())));
        addInternalConverter(ReadBuffer.class, InputStream.class, (object, targetType, context) -> Optional.of(object.toInputStream()));

        Collection<TypeConverterRegistrar> registrars = new ArrayList<>();
        SoftServiceLoader.load(TypeConverterRegistrar.class)
                .disableFork()
                .collectAll(registrars);
        for (TypeConverterRegistrar registrar : registrars) {
            registrar.register(internalMutableConversionService);
        }
    }

    /**
     * Register converters using the internal mutable conversion service.
     *
     * @param registrars The converters
     * @since 4.2.0
     */
    @Internal
    public void registerInternalTypeConverters(Collection<TypeConverterRegistrar> registrars) {
        if (registrars.isEmpty()) {
            return;
        }
        batchRegistering = true;
        try {
            for (TypeConverterRegistrar registrar : registrars) {
                registrar.register(internalMutableConversionService);
            }
        } finally {
            batchRegistering = false;
            invalidateConverterCache();
        }
    }

    /**
     * Find the type converter.
     *
     * @param sourceType           sourceType
     * @param targetType           targetType
     * @param formattingAnnotation formattingAnnotation
     * @param <T>                  Generic type
     * @return type converter
     */
    @SuppressWarnings("unchecked")
    protected <T> TypeConverter<Object, T> findTypeConverter(Class<?> sourceType, Class<T> targetType, @Nullable String formattingAnnotation) {
        List<Class<?>> sourceHierarchy = resolveHierarchy(sourceType);
        List<Class<?>> targetHierarchy = resolveHierarchy(targetType);
        if (formattingAnnotation == null) {
            return findUnformattedTypeConverter(sourceHierarchy, targetHierarchy);
        }
        for (Class<?> sourceSuperType : sourceHierarchy) {
            for (Class<?> targetSuperType : targetHierarchy) {
                ConvertiblePair pair = new ConvertiblePair(sourceSuperType, targetSuperType, formattingAnnotation);
                TypeConverter<Object, T> typeConverter = findRegisteredConverter(pair);
                if (typeConverter != null) {
                    return typeConverter;
                }
            }
        }
        return findUnformattedTypeConverter(sourceHierarchy, targetHierarchy);
    }

    @SuppressWarnings("unchecked")
    private <T> TypeConverter<Object, T> findUnformattedTypeConverter(List<Class<?>> sourceHierarchy, List<Class<?>> targetHierarchy) {
        boolean checkCustom = hasCustomConverters;
        for (Class<?> sourceSuperType : sourceHierarchy) {
            IdentityHashMap<Class<?>, TypeConverter> internalTargets = internalUnformatted.get(sourceSuperType);
            ConcurrentHashMap<Class<?>, TypeConverter> customTargets = checkCustom ? customUnformatted.get(sourceSuperType) : null;
            if (internalTargets == null && customTargets == null) {
                continue;
            }
            for (Class<?> targetSuperType : targetHierarchy) {
                if (internalTargets != null) {
                    TypeConverter<Object, T> typeConverter = internalTargets.get(targetSuperType);
                    if (typeConverter != null) {
                        return typeConverter;
                    }
                }
                if (customTargets != null) {
                    TypeConverter<Object, T> typeConverter = customTargets.get(targetSuperType);
                    if (typeConverter != null) {
                        return typeConverter;
                    }
                }
            }
        }
        return UNCONVERTIBLE;
    }

    private static Argument<?> firstTypeVariableOrObject(ConversionContext context) {
        if (context instanceof ArgumentConversionContext<?> argContext) {
            Argument<?>[] params = argContext.getArgument().getTypeParameters();
            if (params.length > 0) {
                return params[0];
            }
        }
        return context.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
    }

    /**
     * Whether {@link #convert(Object, Class, Class, ConversionContext)} returns the value as it is: the
     * target is {@link Object}, or the value is an instance of it that is not a collection or a map, since
     * those convert their elements.
     */
    private static boolean isUnchanged(Object value, Class<?> wrappedTargetType) {
        return wrappedTargetType == Object.class
            || wrappedTargetType.isInstance(value) && !(value instanceof Iterable) && !(value instanceof Map);
    }

    private static int countOf(String text, char character) {
        return countOf(text, character, text.length());
    }

    private static int countOf(String text, char character, int limit) {
        int count = 0;
        for (int i = text.indexOf(character); i >= 0 && i < limit; i = text.indexOf(character, i + 1)) {
            count++;
        }
        return count;
    }

    private List<Class<?>> resolveHierarchy(Class<?> sourceType) {
        List<Class<?>> hierarchy = COMMON_TYPE_HIERARCHY.get(sourceType);
        if (hierarchy != null) {
            return hierarchy;
        }
        return ClassUtils.resolveHierarchy(sourceType);
    }

    private SimpleDateFormat resolveFormat(ConversionContext context) {
        AnnotationMetadata annotationMetadata = context.getAnnotationMetadata();
        Optional<String> format = annotationMetadata.stringValue(Format.class);
        return format
                .map(pattern -> new SimpleDateFormat(pattern, context.getLocale()))
                .orElseGet(() -> new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", context.getLocale()));
    }

    @Nullable
    private NumberFormat resolveNumberFormat(ConversionContext context) {
        return context.getAnnotationMetadata().stringValue(Format.class)
                .map(DecimalFormat::new)
                .orElse(null);
    }

    private <S, T> ConvertiblePair newPair(Class<S> sourceType, Class<T> targetType, TypeConverter<S, T> typeConverter) {
        ConvertiblePair pair;
        if (typeConverter instanceof FormattingTypeConverter<S, T, ?> formattingTypeConverter) {
            pair = new ConvertiblePair(sourceType, targetType, formattingTypeConverter.annotationType().getName());
        } else {
            pair = new ConvertiblePair(sourceType, targetType);
        }
        return pair;
    }

    /**
     * Reset the internal state.
     */
    public final void reset() {
        internalConverters.clear();
        internalUnformatted.clear();
        customConverters.clear();
        customUnformatted.clear();
        hasCustomConverters = false;
        internalConverterOwners.clear();
        customConverterOwners.clear();
        registerDefaultConverters();
    }

    /**
     * A converter as registered: the converter, and the source and target types it was registered for.
     *
     * @param converter The converter
     * @param source The source type it was registered for
     * @param target The target type it was registered for
     */
    private record Registration(TypeConverter<?, ?> converter, Class<?> source, Class<?> target) {
    }

    /**
     * A generation of the converters looked up for pairs.
     */
    static final class ConverterCache {
        private static final AtomicLong NEXT_GENERATION = new AtomicLong();
        /**
         * Identifies the generation without holding its converters, for a resolution that outlives it.
         */
        final long generation = NEXT_GENERATION.incrementAndGet();
        private final Map<ConvertiblePair, TypeConverter> converters = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, TypeConverter>> unformatted = new ConcurrentHashMap<>();
        private final AtomicInteger unformattedCount = new AtomicInteger();

        @SuppressWarnings("unchecked")
        @Nullable
        <T> TypeConverter<Object, T> getUnformatted(Class<?> sourceType, Class<T> targetType) {
            ConcurrentHashMap<Class<?>, TypeConverter> targets = unformatted.get(sourceType);
            return targets != null ? targets.get(targetType) : null;
        }

        void putUnformatted(Class<?> sourceType, Class<?> targetType, TypeConverter<?, ?> typeConverter) {
            ConcurrentHashMap<Class<?>, TypeConverter> targets = unformatted.computeIfAbsent(sourceType, k -> new ConcurrentHashMap<>());
            if (targets.put(targetType, typeConverter) == null) {
                if (unformattedCount.incrementAndGet() > CACHE_MAX) {
                    evictUnformatted();
                }
            }
        }

        private void evictUnformatted() {
            int remaining = CACHE_EVICTION_BATCH;
            for (ConcurrentHashMap<Class<?>, TypeConverter> targets : unformatted.values()) {
                int size = targets.size();
                if (size == 0) {
                    continue;
                }
                int toEvict = Math.min(size, remaining);
                CopyOnWriteMap.evict(targets, toEvict);
                unformattedCount.addAndGet(-toEvict);
                remaining -= toEvict;
                if (remaining <= 0) {
                    break;
                }
            }
        }

        void put(ConvertiblePair pair, TypeConverter<?, ?> typeConverter) {
            converters.put(pair, typeConverter);
            if (converters.size() > CACHE_MAX) {
                CopyOnWriteMap.evict(converters, CACHE_EVICTION_BATCH);
            }
        }
    }

    private static final class ConvertiblePair {
        final Class<?> source;
        final Class<?> target;
        @Nullable
        final String formattingAnnotation;
        final int hashCode;

        ConvertiblePair(Class<?> source, Class<?> target) {
            this(source, target, null);
        }

        ConvertiblePair(Class<?> source, Class<?> target, @Nullable String formattingAnnotation) {
            this.source = source;
            this.target = target;
            this.formattingAnnotation = formattingAnnotation;
            this.hashCode = ObjectUtils.hash(source, target, formattingAnnotation);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            ConvertiblePair pair = (ConvertiblePair) o;
            if (!source.equals(pair.source)) {
                return false;
            }
            if (!target.equals(pair.target)) {
                return false;
            }
            return Objects.equals(formattingAnnotation, pair.formattingAnnotation);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }
}
