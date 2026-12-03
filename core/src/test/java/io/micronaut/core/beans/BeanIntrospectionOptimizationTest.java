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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.exceptions.IntrospectionException;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BeanIntrospectionOptimizationTest {

    @Test
    void beanIntrospectionMapCoversAllMapOperationsWithoutStreams() {
        SampleBean bean = new SampleBean("alpha", 7, null, List.of("a", "b"));
        SampleIntrospection introspection = new SampleIntrospection();
        BeanIntrospectionMap<SampleBean> map = new BeanIntrospectionMap<>(introspection, bean);

        assertEquals(4, map.size());
        assertFalse(map.isEmpty());
        assertTrue(map.containsKey("name"));
        assertTrue(map.containsKey("count"));
        assertFalse(map.containsKey("missing"));
        assertFalse(map.containsKey(null));

        assertEquals("alpha", map.get("name"));
        assertEquals(7, map.get("count"));
        assertNull(map.get("optional"));
        assertNull(map.get("missing"));
        assertNull(map.get(null));

        assertTrue(map.containsValue("alpha"));
        assertTrue(map.containsValue(7));
        assertFalse(map.containsValue("beta"));
        assertFalse(map.containsValue(null));

        Set<String> keys = map.keySet();
        assertEquals(4, keys.size());
        assertTrue(keys.contains("name"));
        assertFalse(keys.contains("missing"));
        assertEquals(Set.of("name", "count", "optional", "items"), keys);

        Collection<Object> values = map.values();
        assertEquals(3, values.size());
        assertTrue(values.contains("alpha"));
        assertTrue(values.contains(7));
        assertTrue(values.contains(List.of("a", "b")));

        Set<Map.Entry<String, Object>> entries = map.entrySet();
        assertEquals(4, entries.size());
        assertTrue(entries.contains(Map.entry("name", "alpha")));
        assertFalse(entries.contains(Map.entry("name", "wrong")));
        assertFalse(entries.contains(Map.entry("missing", "alpha")));

        Map<String, Object> collected = new HashMap<>();
        for (Map.Entry<String, Object> entry : entries) {
            collected.put(entry.getKey(), entry.getValue());
            if ("name".equals(entry.getKey())) {
                assertEquals(Map.entry("name", "alpha"), entry);
                assertEquals(Map.entry("name", "alpha").hashCode(), entry.hashCode());
                entry.setValue("updated");
            }
        }
        assertEquals("alpha", collected.get("name"));
        assertEquals("updated", bean.name);

        map.put("count", "42");
        assertEquals(42, bean.count);
        map.put("name", "final");
        assertEquals("final", bean.name);
        assertNull(map.put(null, "ignored"));
    }

    @Test
    void beanPropertyAndWrapperFastPathsAndConversionFallbacks() {
        SampleBean bean = new SampleBean("123", 5, null, List.of("1", "2"));
        SampleIntrospection introspection = new SampleIntrospection();
        BeanWrapper<SampleBean> wrapper = new DefaultBeanWrapper<>(bean, introspection);

        BeanProperty<SampleBean, Object> nameProp = introspection.getRequiredProperty("name", Object.class);
        BeanProperty<SampleBean, Object> countProp = introspection.getRequiredProperty("count", Object.class);
        BeanProperty<SampleBean, Object> optionalProp = introspection.getRequiredProperty("optional", Object.class);
        BeanProperty<SampleBean, Object> itemsProp = introspection.getRequiredProperty("items", Object.class);

        // Same-type and supertype fast paths
        assertEquals(Optional.of("123"), nameProp.get(bean, String.class));
        assertEquals(Optional.of("123"), nameProp.get(bean, CharSequence.class));
        assertEquals(Optional.of("123"), nameProp.get(bean, Object.class));
        assertEquals("123", nameProp.get(bean, String.class, "fallback"));

        // Conversion fallback and null handling
        assertEquals(Optional.of(123), nameProp.get(bean, Integer.class));
        assertEquals(123, nameProp.get(bean, Integer.class, 0));
        assertEquals(Optional.of(5), countProp.get(bean, int.class));
        assertEquals(Optional.of("5"), countProp.get(bean, String.class));
        assertTrue(optionalProp.get(bean, String.class).isEmpty());
        assertEquals("default", optionalProp.get(bean, String.class, "default"));

        // convertAndSet same-type, primitive wrapper, conversion, and null
        nameProp.convertAndSet(bean, "hello");
        assertEquals("hello", bean.name);
        countProp.convertAndSet(bean, 11);
        assertEquals(11, bean.count);
        countProp.convertAndSet(bean, "99");
        assertEquals(99, bean.count);
        optionalProp.convertAndSet(bean, null);
        assertNull(bean.optional);

        // Iterable must still go through ConversionService for element type conversion
        itemsProp.convertAndSet(bean, List.of(10, 20));
        assertEquals(List.of("10", "20"), bean.items);

        // BeanWrapper typed lookups & setProperty
        assertEquals(Optional.of("hello"), wrapper.getProperty("name", String.class));
        assertEquals(Optional.of(99), wrapper.getProperty("count", int.class));
        assertEquals(Optional.of("99"), wrapper.getProperty("count", String.class));
        assertTrue(wrapper.getProperty("missing", String.class).isEmpty());
        assertEquals("hello", wrapper.getRequiredProperty("name", String.class));
        assertEquals("99", wrapper.getRequiredProperty("count", String.class));
        assertThrows(IntrospectionException.class, () -> wrapper.getRequiredProperty("missing", String.class));

        wrapper.setProperty("name", "viaWrapper");
        assertEquals("viaWrapper", bean.name);

        // Default BeanIntrospection methods
        assertArrayEquals(new String[]{"name", "count", "optional", "items"}, introspection.getPropertyNames());
        assertArrayEquals(new String[]{"name", "count", "optional", "items"}, introspection.getReadPropertyNames());
        assertTrue(introspection.getProperty("count", int.class).isPresent());
        assertTrue(introspection.getProperty("count", Integer.class).isPresent());
        assertTrue(introspection.getProperty("name", CharSequence.class).isPresent());
        assertTrue(introspection.getProperty("name", Integer.class).isEmpty());
    }

    @Test
    void findIntrospectionsByPackagesPrecomputesPrefixesAndHandlesEmpty() {
        BeanIntrospector introspector = new BeanIntrospector() {
            @Override
            public Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter) {
                return Collections.emptyList();
            }

            @Override
            public Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter) {
                return Collections.emptyList();
            }

            @Override
            public <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType) {
                return Optional.empty();
            }
        };

        assertTrue(introspector.findIntrospections(Introspected.class).isEmpty());
        assertTrue(introspector.findIntrospections(Introspected.class, new String[0]).isEmpty());
        assertTrue(introspector.findIntrospections(Introspected.class, "io.micronaut.core.beans").isEmpty());
    }

    private static final class SampleBean {
        @Nullable
        String name;
        int count;
        @Nullable
        String optional;
        List<String> items;

        SampleBean(@Nullable String name, int count, @Nullable String optional, List<String> items) {
            this.name = name;
            this.count = count;
            this.optional = optional;
            this.items = items;
        }
    }

    private static final class SampleIntrospection implements BeanIntrospection<SampleBean> {
        private final List<BeanProperty<SampleBean, Object>> properties = List.of(
            new SimpleProperty<>(this, Argument.of(String.class, "name"), b -> b.name, (b, v) -> b.name = (String) v),
            new SimpleProperty<>(this, Argument.of(int.class, "count"), b -> b.count, (b, v) -> b.count = v == null ? 0 : (Integer) v),
            new SimpleProperty<>(this, Argument.of(String.class, "optional"), b -> b.optional, (b, v) -> b.optional = (String) v),
            new SimpleProperty<>(this, Argument.listOf(String.class).withName("items"), b -> b.items, (b, v) -> {
                @SuppressWarnings("unchecked")
                List<String> list = (List<String>) v;
                b.items = list == null ? List.of() : list;
            })
        );

        @Override
        public Collection<BeanProperty<SampleBean, Object>> getBeanProperties() {
            return properties;
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<BeanReadProperty<SampleBean, Object>> getBeanReadProperties() {
            return (List<BeanReadProperty<SampleBean, Object>>) (List<?>) properties;
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<BeanWriteProperty<SampleBean, Object>> getBeanWriteProperties() {
            return (List<BeanWriteProperty<SampleBean, Object>>) (List<?>) properties;
        }

        @Override
        public Collection<BeanProperty<SampleBean, Object>> getIndexedProperties(Class<? extends Annotation> annotationType) {
            return Collections.emptyList();
        }

        @Override
        public Optional<BeanProperty<SampleBean, Object>> getIndexedProperty(Class<? extends Annotation> annotationType, String annotationValue) {
            return Optional.empty();
        }

        @Override
        public SampleBean instantiate() {
            return new SampleBean(null, 0, null, List.of());
        }

        @Override
        public SampleBean instantiate(boolean strictNullable, @Nullable Object... arguments) {
            return instantiate();
        }

        @Override
        public Builder<SampleBean> builder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Class<SampleBean> getBeanType() {
            return SampleBean.class;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return AnnotationMetadata.EMPTY_METADATA;
        }
    }

    private static final class SimpleProperty<P> implements BeanProperty<SampleBean, Object> {
        private final BeanIntrospection<SampleBean> introspection;
        private final Argument<P> argument;
        private final java.util.function.Function<SampleBean, @Nullable Object> getter;
        private final java.util.function.BiConsumer<SampleBean, @Nullable Object> setter;

        private SimpleProperty(BeanIntrospection<SampleBean> introspection,
                               Argument<P> argument,
                               java.util.function.Function<SampleBean, @Nullable Object> getter,
                               java.util.function.BiConsumer<SampleBean, @Nullable Object> setter) {
            this.introspection = introspection;
            this.argument = argument;
            this.getter = getter;
            this.setter = setter;
        }

        @Override
        public BeanIntrospection<SampleBean> getDeclaringBean() {
            return introspection;
        }

        @Override
        public @Nullable Object get(SampleBean bean) {
            return getter.apply(bean);
        }

        @Override
        public void set(SampleBean bean, @Nullable Object value) {
            setter.accept(bean, value);
        }

        @Override
        @SuppressWarnings("unchecked")
        public Class<Object> getType() {
            return (Class<Object>) argument.getType();
        }

        @Override
        @SuppressWarnings("unchecked")
        public Argument<Object> asArgument() {
            return (Argument<Object>) argument;
        }

        @Override
        public String getName() {
            return argument.getName();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return AnnotationMetadata.EMPTY_METADATA;
        }
    }
}
