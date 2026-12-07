/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.python;

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * The Java view of a Python {@code dict} attribute: reads convert the Python keys and values to the
 * declared types, writes convert the Java values for the Python context. Serialization writes a plain
 * {@link LinkedHashMap} copy of the entries.
 *
 * @param <K> The key type
 * @param <V> The value type
 * @since 5.2.0
 */
@Internal
@SuppressWarnings("java:S2160") // AbstractMap provides value-based equality over this view's entries.
final class PythonMapView<K, V> extends AbstractMap<K, V> implements PythonCollectionView, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient Value dict;
    private final transient Class<K> keyType;
    private final transient Class<V> valueType;

    PythonMapView(Value dict, Class<K> keyType, Class<V> valueType) {
        this.dict = dict;
        this.keyType = keyType;
        this.valueType = valueType;
    }

    @Override
    public Value pythonValue() {
        return dict;
    }

    @Override
    public int size() {
        return PythonContextRegistry.withExecutionFrame(dict.getContext(), () -> (int) dict.getHashSize());
    }

    @Override
    public boolean containsKey(@Nullable Object key) {
        Context context = dict.getContext();
        return PythonContextRegistry.withExecutionFrame(context, () -> dict.hasHashEntry(pythonValue(key, context)));
    }

    @Override
    public @Nullable V get(@Nullable Object key) {
        Context context = dict.getContext();
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Object pythonKey = pythonValue(key, context);
            if (!dict.hasHashEntry(pythonKey)) {
                return null;
            }
            return PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType);
        });
    }

    @Override
    public @Nullable V put(@Nullable K key, @Nullable V value) {
        Context context = dict.getContext();
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Object pythonKey = pythonValue(key, context);
            V previous = dict.hasHashEntry(pythonKey)
                ? PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType)
                : null;
            dict.putHashEntry(pythonKey, pythonValue(value, context));
            return previous;
        });
    }

    @Override
    public @Nullable V remove(@Nullable Object key) {
        Context context = dict.getContext();
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Object pythonKey = pythonValue(key, context);
            if (!dict.hasHashEntry(pythonKey)) {
                return null;
            }
            V previous = PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType);
            dict.removeHashEntry(pythonKey);
            return previous;
        });
    }

    @Override
    public void clear() {
        PythonContextRegistry.withExecutionFrame(dict.getContext(), () -> {
            dict.invokeMember("clear");
            return null;
        });
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return new EntrySet();
    }

    private static Object pythonValue(@Nullable Object value, Context context) {
        Object coerced = PythonCoercion.viewValue(value, context);
        return coerced == null ? PythonContextRuntime.none(context) : coerced;
    }

    @Serial
    private Object writeReplace() {
        return new LinkedHashMap<>(this);
    }

    /**
     * The entries in Python iteration order; an entry writes its value through to the dict.
     */
    private final class EntrySet extends AbstractSet<Entry<K, V>> {

        @Override
        public Iterator<Entry<K, V>> iterator() {
            Context context = dict.getContext();
            Value entries = PythonContextRegistry.withExecutionFrame(context, dict::getHashEntriesIterator);
            return new Iterator<>() {
                private @Nullable Value lastKey;
                private boolean canRemove;

                @Override
                public boolean hasNext() {
                    return PythonContextRegistry.withExecutionFrame(context, entries::hasIteratorNextElement);
                }

                @Override
                public Entry<K, V> next() {
                    return PythonContextRegistry.withExecutionFrame(context, () -> {
                        if (!entries.hasIteratorNextElement()) {
                            throw new NoSuchElementException();
                        }
                        Value entry = entries.getIteratorNextElement();
                        Value pythonKey = entry.getArrayElement(0);
                        K key = PythonCoercion.viewElement(pythonKey, keyType);
                        V value = PythonCoercion.viewElement(entry.getArrayElement(1), valueType);
                        lastKey = pythonKey;
                        canRemove = true;
                        return new SimpleEntry<>(key, value) {
                            @Serial
                            private static final long serialVersionUID = 1L;

                            @Override
                            public @Nullable V setValue(@Nullable V newValue) {
                                return PythonContextRegistry.withExecutionFrame(context, () -> {
                                    dict.putHashEntry(pythonKey, pythonValue(newValue, context));
                                    return super.setValue(newValue);
                                });
                            }
                        };
                    });
                }

                @Override
                public void remove() {
                    if (!canRemove || lastKey == null) {
                        throw new IllegalStateException();
                    }
                    Value keyToRemove = lastKey;
                    PythonContextRegistry.withExecutionFrame(context, () -> {
                        dict.removeHashEntry(keyToRemove);
                        return null;
                    });
                    canRemove = false;
                }
            };
        }

        @Override
        public boolean contains(@Nullable Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            Context context = dict.getContext();
            return PythonContextRegistry.withExecutionFrame(context, () -> {
                Object pythonKey = pythonValue(entry.getKey(), context);
                if (!dict.hasHashEntry(pythonKey)) {
                    return false;
                }
                V value = PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType);
                return Objects.equals(value, entry.getValue());
            });
        }

        @Override
        public boolean remove(@Nullable Object o) {
            if (!(o instanceof Entry<?, ?> entry)) {
                return false;
            }
            Context context = dict.getContext();
            return PythonContextRegistry.withExecutionFrame(context, () -> {
                Object pythonKey = pythonValue(entry.getKey(), context);
                if (!dict.hasHashEntry(pythonKey)) {
                    return false;
                }
                V value = PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType);
                if (!Objects.equals(value, entry.getValue())) {
                    return false;
                }
                dict.removeHashEntry(pythonKey);
                return true;
            });
        }

        @Override
        public int size() {
            return PythonMapView.this.size();
        }
    }
}
