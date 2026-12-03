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
package io.micronaut.core.annotation;
import org.jspecify.annotations.Nullable;

import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * The immutable map which is using the advantage of compile-time processing an ability to have
 * map's keys sorted.
 * <p>
 * The implementation uses compact parallel arrays and an open-addressed power-of-two index table
 * (or linear scan for very small maps) for fast O(1) lookups with minimal heap footprint.
 *
 * @param <V> The value type
 * @author Denis Stepanov
 * @since 3.0
 */
@SuppressWarnings("ParameterNumber")
@Internal
@UsedByGeneratedCode
final class ImmutableSortedStringsArrayMap<V> implements Map<String, V> {

    private static final int LINEAR_SCAN_THRESHOLD = 4;

    final String[] keys;
    final Object[] values;
    private final byte @Nullable [] byteIndex;
    private final int @Nullable [] intIndex;
    private final int mask;

    ImmutableSortedStringsArrayMap(String[] keys, Object[] values) {
        this.keys = keys;
        this.values = values;
        int len = keys.length;
        if (len <= LINEAR_SCAN_THRESHOLD) {
            this.byteIndex = null;
            this.intIndex = null;
            this.mask = 0;
        } else {
            int tableSize = tableSizeFor(len);
            int tableMask = tableSize - 1;
            this.mask = tableMask;
            if (len <= Byte.MAX_VALUE) {
                byte[] table = new byte[tableSize];
                Arrays.fill(table, (byte) -1);
                for (int i = 0; i < len; i++) {
                    int slot = spread(keys[i].hashCode()) & tableMask;
                    while (table[slot] != -1) {
                        slot = (slot + 1) & tableMask;
                    }
                    table[slot] = (byte) i;
                }
                this.byteIndex = table;
                this.intIndex = null;
            } else {
                int[] table = new int[tableSize];
                Arrays.fill(table, -1);
                for (int i = 0; i < len; i++) {
                    int slot = spread(keys[i].hashCode()) & tableMask;
                    while (table[slot] != -1) {
                        slot = (slot + 1) & tableMask;
                    }
                    table[slot] = i;
                }
                this.byteIndex = null;
                this.intIndex = table;
            }
        }
    }

    private static int tableSizeFor(int len) {
        int minCapacity = len * 2 + 1;
        int highest = Integer.highestOneBit(minCapacity - 1);
        int size = highest << 1;
        return size > 0 ? size : (1 << 30);
    }

    private static int spread(int h) {
        return h ^ (h >>> 16);
    }

    private int findKeyIndex(Object key) {
        if (!(key instanceof String)) {
            return -1;
        }
        String[] k = this.keys;
        byte[] bIdx = this.byteIndex;
        if (bIdx != null) {
            int m = this.mask;
            int slot = spread(key.hashCode()) & m;
            while (true) {
                int v = bIdx[slot];
                if (v < 0) {
                    return -1;
                }
                if (k[v].equals(key)) {
                    return v;
                }
                slot = (slot + 1) & m;
            }
        }
        int[] iIdx = this.intIndex;
        if (iIdx != null) {
            int m = this.mask;
            int slot = spread(key.hashCode()) & m;
            while (true) {
                int v = iIdx[slot];
                if (v < 0) {
                    return -1;
                }
                if (k[v].equals(key)) {
                    return v;
                }
                slot = (slot + 1) & m;
            }
        }
        for (int i = 0, len = k.length; i < len; i++) {
            if (k[i].equals(key)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int size() {
        return keys.length;
    }

    @Override
    public boolean isEmpty() {
        return keys.length == 0;
    }

    @Override
    public boolean containsKey(Object key) {
        return findKeyIndex(key) > -1;
    }

    @Override
    public boolean containsValue(Object value) {
        Objects.requireNonNull(value);
        for (int i = 0; i < values.length; i += 1) {
            Object tableValue = values[i];
            if (tableValue.equals(value)) {
                return true;
            }
        }
        return false;
    }

    @Override
    @Nullable
    public V get(Object key) {
        Objects.requireNonNull(key);
        int keyIndex = findKeyIndex(key);
        if (keyIndex < 0) {
            return null;
        }
        return (V) values[keyIndex];
    }

    @Nullable
    @Override
    public V put(String key, V value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public V remove(Object key) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void putAll(Map<? extends String, ? extends V> m) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Set<String> keySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<String> iterator() {
                return new Iterator<>() {
                    private int index = 0;

                    @Override
                    public boolean hasNext() {
                        return index < keys.length;
                    }

                    @Override
                    public String next() {
                        if (index < keys.length) {
                            return keys[index++];
                        }
                        throw new NoSuchElementException();
                    }
                };
            }

            @Override
            public int size() {
                return keys.length;
            }

            @Override
            public boolean isEmpty() {
                return keys.length == 0;
            }

            @Override
            public boolean contains(Object o) {
                return findKeyIndex(o) >= 0;
            }
        };
    }

    @Override
    public Collection<V> values() {
        return new AbstractCollection<>() {
            @Override
            public Iterator<V> iterator() {
                return new Iterator<>() {
                    private int index = 0;

                    @Override
                    public boolean hasNext() {
                        return index < values.length;
                    }

                    @Override
                    public V next() {
                        if (hasNext()) {
                            V v = (V) values[index];
                            index += 1;
                            return v;
                        }
                        throw new NoSuchElementException();
                    }

                    @Override
                    public void remove() {
                        throw new UnsupportedOperationException();
                    }
                };
            }

            @Override
            public int size() {
                return ImmutableSortedStringsArrayMap.this.size();
            }

            @Override
            public boolean isEmpty() {
                return ImmutableSortedStringsArrayMap.this.isEmpty();
            }

            @Override
            public void clear() {
                ImmutableSortedStringsArrayMap.this.clear();
            }

            @Override
            public boolean contains(Object v) {
                return ImmutableSortedStringsArrayMap.this.containsValue(v);
            }
        };
    }

    @Override
    public void forEach(BiConsumer<? super String, ? super V> action) {
        for (int i = 0; i < keys.length; i += 1) {
            action.accept(keys[i], (V) values[i]);
        }
    }

    @Override
    public Set<Entry<String, V>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, V>> iterator() {
                return new Iterator<>() {
                    private int index = 0;

                    @Override
                    public boolean hasNext() {
                        return index < keys.length;
                    }

                    @Override
                    @SuppressWarnings("unchecked")
                    public Entry<String, V> next() {
                        if (index < keys.length) {
                            int i = index++;
                            return new AbstractMap.SimpleImmutableEntry<>(keys[i], (V) values[i]);
                        }
                        throw new NoSuchElementException();
                    }
                };
            }

            @Override
            public int size() {
                return keys.length;
            }

            @Override
            public boolean isEmpty() {
                return keys.length == 0;
            }

            @Override
            public boolean contains(Object o) {
                if (!(o instanceof Entry<?, ?> entry)) {
                    return false;
                }
                Object k = entry.getKey();
                if (k == null) {
                    return false;
                }
                int idx = findKeyIndex(k);
                return idx >= 0 && Objects.equals(values[idx], entry.getValue());
            }
        };
    }

    @Override
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof Map<?, ?> other)) {
            return false;
        }
        if (other.size() != keys.length) {
            return false;
        }
        if (other instanceof ImmutableSortedStringsArrayMap<?> otherArray) {
            return Arrays.equals(keys, otherArray.keys) && Arrays.equals(values, otherArray.values);
        }
        for (int i = 0; i < keys.length; i++) {
            Object val = values[i];
            //noinspection ConstantValue
            if (val == null) {
                if (other.get(keys[i]) != null || !other.containsKey(keys[i])) {
                    return false;
                }
            } else if (!val.equals(other.get(keys[i]))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (int i = 0; i < keys.length; i++) {
            h += keys[i].hashCode() ^ Objects.hashCode(values[i]);
        }
        return h;
    }

}
