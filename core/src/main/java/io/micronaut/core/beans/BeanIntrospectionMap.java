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
package io.micronaut.core.beans;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.util.ObjectUtils;
import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;

/**
 * An implementation of {@link BeanMap} that uses a backing {@link BeanIntrospection}.
 *
 * @param <T> The bean type
 * @since 1.1
 * @author graemerocher
 */
@Internal
final class BeanIntrospectionMap<T> implements BeanMap<T> {
    private final BeanIntrospection<T> beanIntrospection;
    private final T bean;

    /**
     * Default constructor.
     * @param beanIntrospection The introspection
     * @param bean The bean
     */
    BeanIntrospectionMap(BeanIntrospection<T> beanIntrospection, T bean) {
        this.beanIntrospection = beanIntrospection;
        this.bean = bean;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        BeanIntrospectionMap<?> that = (BeanIntrospectionMap<?>) o;
        return beanIntrospection.equals(that.beanIntrospection) &&
                bean.equals(that.bean);
    }

    @Override
    public int hashCode() {
        return ObjectUtils.hash(beanIntrospection, bean);
    }

    @Override
    public Class<T> getBeanType() {
        return beanIntrospection.getBeanType();
    }

    @Override
    public int size() {
        return beanIntrospection.getBeanProperties().size();
    }

    @Override
    public boolean isEmpty() {
        return beanIntrospection.getBeanProperties().isEmpty();
    }

    @Override
    public boolean containsKey(@Nullable Object key) {
        if (key == null) {
            return false;
        }
        return beanIntrospection.propertyIndexOf(key.toString()) >= 0;
    }

    @Override
    public boolean containsValue(@Nullable Object value) {
        if (value == null) {
            return false;
        }
        for (BeanProperty<T, Object> property : beanIntrospection.getBeanProperties()) {
            if (value.equals(property.get(bean))) {
                return true;
            }
        }
        return false;
    }

    @Override
    @Nullable
    public Object get(@Nullable Object key) {
        if (key == null) {
            return null;
        }
        BeanProperty<T, Object> property = findProperty(key.toString());
        return property != null ? property.get(bean) : null;
    }

    @Override
    @Nullable
    public Object put(@Nullable String key, @Nullable Object value) {
        if (key == null) {
            return null;
        }
        BeanProperty<T, Object> property = findProperty(key);
        if (property != null) {
            setPropertyValue(property, value);
        }
        return null;
    }

    @Nullable
    private BeanProperty<T, Object> findProperty(String name) {
        Collection<BeanProperty<T, Object>> properties = beanIntrospection.getBeanProperties();
        if (properties instanceof List<BeanProperty<T, Object>> list && properties instanceof RandomAccess) {
            int index = beanIntrospection.propertyIndexOf(name);
            return index >= 0 ? list.get(index) : null;
        }
        return beanIntrospection.getProperty(name).orElse(null);
    }

    private void setPropertyValue(BeanProperty<T, Object> bp, @Nullable Object value) {
        final Class<Object> propertyType = bp.getType();
        if (value != null && !propertyType.isInstance(value)) {
            Object converted = ConversionService.SHARED.convert(value, propertyType).orElse(null);
            if (converted != null) {
                bp.set(bean, converted);
            }
        } else {
            bp.set(bean, value);
        }
    }

    @Override
    public Object remove(Object key) {
        throw new UnsupportedOperationException("Removal is not supported");
    }

    @Override
    public void putAll(Map<? extends String, ?> m) {
        for (Entry<? extends String, ?> entry : m.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("Removal is not supported");
    }

    @Override
    public Set<String> keySet() {
        Collection<BeanProperty<T, Object>> properties = beanIntrospection.getBeanProperties();
        if (properties.isEmpty()) {
            return Collections.emptySet();
        }
        return new AbstractSet<>() {
            @Override
            public Iterator<String> iterator() {
                Iterator<BeanProperty<T, Object>> it = properties.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return it.hasNext();
                    }

                    @Override
                    public String next() {
                        return it.next().getName();
                    }
                };
            }

            @Override
            public int size() {
                return properties.size();
            }

            @Override
            public boolean contains(Object o) {
                return o instanceof String name && beanIntrospection.propertyIndexOf(name) >= 0;
            }
        };
    }

    @Override
    public Collection<Object> values() {
        Collection<BeanProperty<T, Object>> properties = beanIntrospection.getBeanProperties();
        int size = properties.size();
        if (size == 0) {
            return Collections.emptyList();
        }
        List<Object> values = new ArrayList<>(size);
        for (BeanProperty<T, Object> property : properties) {
            Object value = property.get(bean);
            if (value != null) {
                values.add(value);
            }
        }
        return values;
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
        Collection<BeanProperty<T, Object>> properties = beanIntrospection.getBeanProperties();
        if (properties.isEmpty()) {
            return Collections.emptySet();
        }
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, Object>> iterator() {
                Iterator<BeanProperty<T, Object>> it = properties.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return it.hasNext();
                    }

                    @Override
                    public Entry<String, Object> next() {
                        return new BeanPropertyEntry(it.next());
                    }
                };
            }

            @Override
            public int size() {
                return properties.size();
            }

            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Entry<?, ?> entry)) {
                    return false;
                }
                Object key = entry.getKey();
                if (!(key instanceof String name)) {
                    return false;
                }
                BeanProperty<T, Object> property = findProperty(name);
                return property != null && Objects.equals(property.get(bean), entry.getValue());
            }
        };
    }

    private final class BeanPropertyEntry implements Entry<String, Object> {
        private final BeanProperty<T, Object> property;

        private BeanPropertyEntry(BeanProperty<T, Object> property) {
            this.property = property;
        }

        @Override
        public String getKey() {
            return property.getName();
        }

        @Override
        @Nullable
        public Object getValue() {
            return property.get(bean);
        }

        @Override
        @Nullable
        public Object setValue(@Nullable Object value) {
            setPropertyValue(property, value);
            return null;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Entry<?, ?> other)) {
                return false;
            }
            return Objects.equals(getKey(), other.getKey()) && Objects.equals(getValue(), other.getValue());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(getKey()) ^ Objects.hashCode(getValue());
        }
    }
}
