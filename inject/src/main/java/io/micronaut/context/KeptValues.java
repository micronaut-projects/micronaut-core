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
package io.micronaut.context;

import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySourcePropertyResolver;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * The values an executable method or a bean definition keeps for the next calls, laid out in one array that its owner
 * holds in a volatile field: the revision and the token they were computed for, then key, kind and value triples.
 * The array is never modified once published: a new key gives a longer copy, a new token or revision a new array.
 *
 * <p>Reads need no lock. The owner adds a value under its own lock, the one its configuration takes, after checking
 * that the token and the revision it computed the value for are still current: see {@link #with}.</p>
 *
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
final class KeptValues {

    /**
     * A revision for which values are not kept.
     */
    static final long NOT_CACHEABLE = -1;
    /**
     * Values are not kept.
     */
    static final byte CACHE_NEVER = 0;
    /**
     * Values are kept for good: they depend on nothing that changes.
     */
    static final byte CACHE_STATIC = 1;
    /**
     * Values are kept until the properties change.
     */
    static final byte CACHE_PER_REVISION = 2;

    /**
     * A value kept by {@code getCachedValue}.
     */
    static final byte VALUE = 0;
    /**
     * An annotation value kept by {@code getCachedAnnotationValue}.
     */
    static final byte ANNOTATION_VALUE = 1;
    /**
     * An annotation kept by {@code getCachedAnnotation}.
     */
    static final byte ANNOTATION = 2;
    /**
     * A value kept by {@code getCachedUnevaluatedValue}.
     */
    static final byte UNEVALUATED_VALUE = 3;

    /**
     * Stands for a kept {@code null}, so that {@code null} means "not kept" in {@link #find}.
     */
    private static final Object NULL_VALUE = new Object();

    private KeptValues() {
    }

    /**
     * Immutable snapshot of kept values for a token and revision. Stores the first entry inline
     * without boxing primitive revision or kind values, and overflows additional entries into an array.
     */
    static final class Snapshot {
        final long revision;
        final @Nullable Object token;
        final Object key0;
        final byte kind0;
        final Object value0;
        final Entry @Nullable [] extra;

        Snapshot(long revision, @Nullable Object token, Object key0, byte kind0, Object value0, Entry @Nullable [] extra) {
            this.revision = revision;
            this.token = token;
            this.key0 = key0;
            this.kind0 = kind0;
            this.value0 = value0;
            this.extra = extra;
        }
    }

    private static final class Entry {
        final Object key;
        final byte kind;
        final Object value;

        Entry(Object key, byte kind, Object value) {
            this.key = key;
            this.kind = kind;
            this.value = value;
        }
    }

    /**
     * The properties of an environment that keep a revision, which the values depending on property placeholders are
     * kept for.
     *
     * @param environment The environment
     * @return The properties, or {@code null} when the environment keeps no revision
     */
    static @Nullable PropertySourcePropertyResolver propertiesOf(@Nullable Environment environment) {
        return environment instanceof PropertyResolverDelegate delegate
            && delegate.delegate() instanceof PropertySourcePropertyResolver resolver ? resolver : null;
    }

    /**
     * The revision values are kept for in the given mode.
     *
     * @param mode       The cache mode
     * @param properties The properties, required by {@link #CACHE_PER_REVISION}
     * @return The revision, or {@link #NOT_CACHEABLE}
     */
    static long revision(byte mode, @Nullable PropertySourcePropertyResolver properties) {
        return switch (mode) {
            case CACHE_STATIC -> 0;
            case CACHE_PER_REVISION -> properties != null ? properties.getRevision() : NOT_CACHEABLE;
            default -> NOT_CACHEABLE;
        };
    }

    /**
     * Finds a kept value.
     *
     * @param values   The kept values snapshot, or {@code null}
     * @param token    The token the value was computed for, compared by identity
     * @param revision The revision the value was computed for
     * @param key      The key
     * @param kind     The kind of value
     * @return The kept value, masked, or {@code null} when none is kept
     */
    static @Nullable Object find(@Nullable Snapshot values, @Nullable Object token, long revision, Object key, byte kind) {
        if (values != null && values.token == token && values.revision == revision) {
            if (values.key0 == key && values.kind0 == kind) {
                return values.value0;
            }
            Entry[] extra = values.extra;
            if (extra != null) {
                for (Entry entry : extra) {
                    if (entry.key == key && entry.kind == kind) {
                        return entry.value;
                    }
                }
            }
        }
        return null;
    }

    /**
     * The values with one more, dropping the values of another token or revision. Called under the lock of the
     * owner, once {@link #find} has not found the key.
     *
     * @param values   The kept values snapshot, or {@code null}
     * @param token    The token the value was computed for
     * @param revision The revision the value was computed for
     * @param key      The key
     * @param kind     The kind of value
     * @param value    The value, masked
     * @return The new snapshot, to publish
     */
    static Snapshot with(@Nullable Snapshot values, @Nullable Object token, long revision, Object key, byte kind, Object value) {
        if (values == null || values.token != token || values.revision != revision) {
            return new Snapshot(revision, token, key, kind, value, null);
        }
        Entry newEntry = new Entry(key, kind, value);
        Entry[] oldExtra = values.extra;
        Entry[] newExtra;
        if (oldExtra == null) {
            newExtra = new Entry[] {newEntry};
        } else {
            newExtra = Arrays.copyOf(oldExtra, oldExtra.length + 1);
            newExtra[oldExtra.length] = newEntry;
        }
        return new Snapshot(revision, token, values.key0, values.kind0, values.value0, newExtra);
    }

    /**
     * @param value A value
     * @return The value to keep, never {@code null}
     */
    static Object mask(@Nullable Object value) {
        return value != null ? value : NULL_VALUE;
    }

    /**
     * @param value A kept value
     * @return The value
     */
    static @Nullable Object unmask(Object value) {
        return value == NULL_VALUE ? null : value;
    }
}
