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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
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
        return PythonContextRegistry.withExecutionFrameOrNull(context, () -> {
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
        return PythonContextRegistry.withExecutionFrameOrNull(context, () -> {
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
        return PythonContextRegistry.withExecutionFrameOrNull(context, () -> {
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
        PythonContextRegistry.runInExecutionFrame(dict.getContext(), () -> dict.invokeMember("clear"));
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
            return new EntryIterator();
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

    /**
     * Iterates over the keys the dict holds when the iteration starts: a live Python iterator fails, or
     * stops silently, once the dict changes size, and {@link Iterator#remove()} changes it. A key removed
     * meanwhile is skipped, and an entry reads the value the dict holds when the iterator reaches it.
     */
    private final class EntryIterator implements Iterator<Entry<K, V>> {
        private final Context context = dict.getContext();
        private final List<Value> keys;
        private int cursor;
        private @Nullable Value pending;
        private @Nullable Value lastKey;

        EntryIterator() {
            keys = PythonContextRegistry.withExecutionFrame(context, () -> {
                List<Value> snapshot = new ArrayList<>((int) dict.getHashSize());
                Value iterator = dict.getHashKeysIterator();
                while (iterator.hasIteratorNextElement()) {
                    snapshot.add(iterator.getIteratorNextElement());
                }
                return snapshot;
            });
        }

        @Override
        public boolean hasNext() {
            if (pending != null) {
                return true;
            }
            pending = PythonContextRegistry.withExecutionFrameOrNull(context, this::nextPresentKey);
            return pending != null;
        }

        private @Nullable Value nextPresentKey() {
            while (cursor < keys.size()) {
                Value key = keys.get(cursor++);
                if (dict.hasHashEntry(key)) {
                    return key;
                }
            }
            return null;
        }

        @Override
        public Entry<K, V> next() {
            PythonEntry<K, V> entry = PythonContextRegistry.withExecutionFrameOrNull(context, this::nextEntry);
            if (entry == null) {
                throw new NoSuchElementException();
            }
            // only an entry returned can be removed: a conversion that failed leaves the last one returned
            lastKey = entry.pythonKey;
            return entry;
        }

        /**
         * The entry of the next key the dict still holds: the key {@link #hasNext()} found is checked again
         * in the frame that reads its value, as the dict may have lost it since.
         *
         * @return The entry, or {@code null} when no key is left
         */
        private @Nullable PythonEntry<K, V> nextEntry() {
            Value pythonKey = pending;
            pending = null;
            if (pythonKey == null || !dict.hasHashEntry(pythonKey)) {
                pythonKey = nextPresentKey();
                if (pythonKey == null) {
                    return null;
                }
            }
            return new PythonEntry<>(
                dict,
                pythonKey,
                PythonCoercion.viewElement(pythonKey, keyType),
                PythonCoercion.viewElement(dict.getHashValue(pythonKey), valueType));
        }

        @Override
        public void remove() {
            Value keyToRemove = lastKey;
            if (keyToRemove == null) {
                throw new IllegalStateException();
            }
            lastKey = null;
            PythonContextRegistry.runInExecutionFrame(context, () -> dict.removeHashEntry(keyToRemove));
        }
    }

    /**
     * An entry of a dict that writes its value through to the dict. Its key and value are None, a Java
     * {@code null}, where the dict holds None.
     *
     * @param <K> The key type
     * @param <V> The value type
     */
    private static final class PythonEntry<K, V> implements Entry<K, V> {
        private final Value dict;
        private final Value pythonKey;
        private final @Nullable K key;
        private @Nullable V value;

        PythonEntry(Value dict, Value pythonKey, @Nullable K key, @Nullable V value) {
            this.dict = dict;
            this.pythonKey = pythonKey;
            this.key = key;
            this.value = value;
        }

        @Override
        public @Nullable K getKey() {
            return key;
        }

        @Override
        public @Nullable V getValue() {
            return value;
        }

        @Override
        public @Nullable V setValue(@Nullable V newValue) {
            Context context = dict.getContext();
            PythonContextRegistry.runInExecutionFrame(context, () -> dict.putHashEntry(pythonKey, pythonValue(newValue, context)));
            V previous = value;
            value = newValue;
            return previous;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            return o instanceof Entry<?, ?> entry && Objects.equals(key, entry.getKey()) && Objects.equals(value, entry.getValue());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(key) ^ Objects.hashCode(value);
        }

        @Override
        public String toString() {
            return key + "=" + value;
        }
    }
}
