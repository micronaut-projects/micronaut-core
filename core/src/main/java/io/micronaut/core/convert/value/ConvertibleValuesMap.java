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
package io.micronaut.core.convert.value;

import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionServiceAware;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * An implementation of {@link ConvertibleValues} backed by a map.
 *
 * @author Graeme Rocher
 * @param <V> generic value
 * @since 1.0
 */
public class ConvertibleValuesMap<V> implements ConvertibleValues<V>, ConversionServiceAware {

    /**
     * The hash code of an empty map, {@code Objects.hash(Collections.emptyMap())}, which {@link ConvertibleValues#EMPTY}
     * shares. A constant, so that reading it does not initialize this class.
     */
    static final int EMPTY_HASH_CODE = 31;

    protected final Map<? extends CharSequence, V> map;
    private ConversionService conversionService;

    /**
     * Constructor.
     */
    public ConvertibleValuesMap() {
        this(new LinkedHashMap<>(), ConversionService.SHARED);
    }

    /**
     * Constructor.
     * @param map map of values.
     */
    public ConvertibleValuesMap(Map<? extends CharSequence, V> map) {
        this(map, ConversionService.SHARED);
    }

    /**
     * Constructor.
     * @param map map of values.
     * @param conversionService conversionService
     */
    public ConvertibleValuesMap(Map<? extends CharSequence, V> map, ConversionService conversionService) {
        this.map = map;
        this.conversionService = conversionService;
    }

    @Nullable
    @Override
    public V getValue(CharSequence name) {
        return name != null ? map.get(name) : null;
    }

    @Override
    public boolean contains(String name) {
        return name != null && map.containsKey(name);
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext) {
        V value = map.get(name);
        if (value != null) {
            return conversionService.convert(value, conversionContext);
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Optional<T> get(CharSequence name, Class<T> requiredType) {
        Class<?> type = getClass();
        if (type != ConvertibleValuesMap.class && type != MutableConvertibleValuesMap.class) {
            // a subclass may override the conversion context variant, which this method went through before
            return get(name, ConversionContext.of(Argument.of(requiredType)));
        }
        V value = map.get(name);
        if (value == null) {
            return Optional.empty();
        }
        // Fast path mirroring the conversion service: avoid creating an argument and
        // a conversion context when the value is already of the required type
        if (requiredType == Object.class) {
            return Optional.of((T) value);
        }
        Class<?> wrapperType = requiredType.isPrimitive() ? ReflectionUtils.getWrapperType(requiredType) : requiredType;
        if (wrapperType.isInstance(value) && !(value instanceof Iterable) && !(value instanceof Map)) {
            return Optional.of((T) value);
        }
        return conversionService.convert(value, ConversionContext.of(Argument.of(requiredType)));
    }

    @Override
    public boolean isEmpty() {
        Class<?> type = getClass();
        if (type == ConvertibleValuesMap.class || type == MutableConvertibleValuesMap.class) {
            return map.isEmpty();
        }
        return ConvertibleValues.super.isEmpty();
    }

    @Override
    public Set<String> names() {
        if (map.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = HashSet.newHashSet(map.size());
        for (CharSequence key : map.keySet()) {
            result.add(key.toString());
        }
        return result;
    }

    @Override
    public Collection<V> values() {
        return Collections.unmodifiableCollection(map.values());
    }

    /**
     * An empty {@link ConvertibleValuesMap}. It is equal to {@link ConvertibleValues#EMPTY}.
     *
     * @param <V> The generic type
     * @return The empty {@link ConvertibleValuesMap}
     */
    @SuppressWarnings("unchecked")
    public static <V> ConvertibleValues<V> empty() {
        return (ConvertibleValues<V>) EmptyHolder.EMPTY;
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (o == ConvertibleValues.EMPTY) {
            return getClass() == ConvertibleValuesMap.class && map.isEmpty();
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ConvertibleValuesMap<?> that = (ConvertibleValuesMap<?>) o;
        return map.equals(that.map);
    }

    @Override
    public int hashCode() {
        return Objects.hash(map);
    }

    @Override
    public void setConversionService(ConversionService conversionService) {
        this.conversionService = conversionService;
    }

    @Override
    public void forEach(BiConsumer<String, V> action) {
        map.forEach((k, v) -> action.accept(k.toString(), v));
    }

    /**
     * Holds the empty map, created on first use, so that initializing this class does not create a map and
     * initialize the shared conversion service.
     */
    private static final class EmptyHolder {
        private static final ConvertibleValuesMap<Object> EMPTY = new ConvertibleValuesMap<>(Collections.emptyMap());
    }
}
