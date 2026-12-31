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

import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.TypeConverter;
import io.micronaut.core.convert.ConversionServiceAware;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * An implementation of {@link ConvertibleMultiValues} that uses a backing {@link LinkedHashMap}.
 *
 * @param <V> The generic value
 * @author Graeme Rocher
 * @since 1.0
 */
public class ConvertibleMultiValuesMap<V> implements ConvertibleMultiValues<V>, ConversionServiceAware {
    @SuppressWarnings("java:S1845")
    public static final ConvertibleMultiValues EMPTY = new ConvertibleMultiValuesMap(Collections.emptyMap()) {
        @Override
        public void setConversionService(ConversionService conversionService) {
            // not needed
        }
    };

    protected final Map<CharSequence, List<V>> values;
    private ConversionService conversionService;

    /**
     * Construct an empty {@link ConvertibleValuesMap}.
     */
    public ConvertibleMultiValuesMap() {
        this(new LinkedHashMap<>(), ConversionService.SHARED);
    }

    /**
     * Construct a {@link ConvertibleValuesMap} from the given map.
     *
     * @param values The map
     */
    public ConvertibleMultiValuesMap(Map<CharSequence, List<V>> values) {
        this(values, ConversionService.SHARED);
    }

    /**
     * Construct a {@link ConvertibleValuesMap} from the given map and conversion service.
     *
     * @param values            The map
     * @param conversionService The conversion service
     */
    public ConvertibleMultiValuesMap(Map<CharSequence, List<V>> values, ConversionService conversionService) {
        this.values = wrapValues(values);
        this.conversionService = conversionService;
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext) {
        return getValue(name, conversionContext, null);
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext, TypeConverter<String, T> converter) {
        if (getClass() != ConvertibleMultiValuesMap.class && getClass() != MutableConvertibleMultiValuesMap.class) {
            // a subclass may override the lookup of a value
            return get(name, conversionContext);
        }
        return getValue(name, conversionContext, converter);
    }

    private boolean isDirectMap() {
        Class<?> type = getClass();
        return type == ConvertibleMultiValuesMap.class || type == MutableConvertibleMultiValuesMap.class;
    }

    private <T> Optional<T> getValue(CharSequence name, ArgumentConversionContext<T> conversionContext, @Nullable TypeConverter<String, T> converter) {
        List<V> list = isDirectMap() ? values.get(name) : getAll(name);
        if (list != null && !list.isEmpty()) {
            boolean hasSingleEntry = list.size() == 1;
            if (hasSingleEntry) {
                final V v = list.get(0);
                Class<T> type = conversionContext.getArgument().getType();
                if (type.isInstance(v)) {
                    return Optional.of((T) v);
                } else if (converter != null && v instanceof String string) {
                    return converter.convert(string, type, conversionContext);
                } else {
                    return conversionService.convert(v, conversionContext);
                }
            } else {
                return conversionService.convert(isDirectMap() ? Collections.unmodifiableList(list) : list, conversionContext);
            }
        } else {
            Argument<T> argument = conversionContext.getArgument();
            if (Map.class.isAssignableFrom(argument.getType())) {
                Argument valueType = argument.getTypeVariable("V").orElse(Argument.OBJECT_ARGUMENT);
                Map map = subMap(name.toString(), valueType);
                if (map.isEmpty()) {
                    return Optional.empty();
                } else {
                    return Optional.of((T) map);
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean isEmpty() {
        return isDirectMap() ? values.isEmpty() : ConvertibleMultiValues.super.isEmpty();
    }

    @Override
    public boolean contains(String name) {
        if (isDirectMap()) {
            List<V> list = values.get(name);
            return list != null && !list.isEmpty();
        }
        return ConvertibleMultiValues.super.contains(name);
    }

    @Override
    public List<V> getAll(CharSequence name) {
        List<V> value = values.get(name);
        if (value != null) {
            return Collections.unmodifiableList(value);
        } else {
            return Collections.emptyList();
        }
    }

    @Override
    @Nullable
    public V get(CharSequence name) {
        if (isDirectMap()) {
            List<V> list = values.get(name);
            return (list == null || list.isEmpty()) ? null : list.get(0);
        }
        List<V> all = getAll(name);
        if (all.isEmpty()) {
            return null;
        }
        return all.get(0);
    }

    @Override
    public Set<String> names() {
        if (values.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = LinkedHashSet.newLinkedHashSet(values.size());
        for (CharSequence key : values.keySet()) {
            result.add(key.toString());
        }
        return result;
    }

    @Override
    public void forEach(BiConsumer<String, List<V>> action) {
        if (isDirectMap()) {
            values.forEach((k, v) -> action.accept(k.toString(), Collections.unmodifiableList(v)));
        } else {
            ConvertibleMultiValues.super.forEach(action);
        }
    }

    @Override
    public void forEachValue(BiConsumer<String, V> action) {
        if (isDirectMap()) {
            for (Map.Entry<CharSequence, List<V>> entry : values.entrySet()) {
                String name = entry.getKey().toString();
                for (V v : entry.getValue()) {
                    action.accept(name, v);
                }
            }
        } else {
            ConvertibleMultiValues.super.forEachValue(action);
        }
    }

    @Override
    public Collection<List<V>> values() {
        return Collections.unmodifiableCollection(values.values());
    }

    /**
     * Wraps the values (by default in an unmodifiable map).
     * @param values The values
     * @return The wrapped values.
     */
    protected Map<CharSequence, List<V>> wrapValues(Map<CharSequence, List<V>> values) {
        return Collections.unmodifiableMap(values);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ConvertibleMultiValuesMap<?> that = (ConvertibleMultiValuesMap<?>) o;
        return values.equals(that.values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(values);
    }

    @Override
    public ConversionService getConversionService() {
        return conversionService;
    }

    @Override
    public void setConversionService(ConversionService conversionService) {
        this.conversionService = conversionService;
    }
}
