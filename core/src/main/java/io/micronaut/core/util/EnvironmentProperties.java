/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.core.util;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A mapping from environment variable names to Micronaut
 * property names. Those can be precomputed, or computed
 * on-the-fly when missing.
 *
 * @since 3.2.0
 */
@Internal
public final class EnvironmentProperties {
    private static final int SHARED_CACHE_MAX_SIZE = 512;
    private static final Map<String, List<String>> SHARED_CACHE = new ConcurrentHashMap<>();
    @Nullable
    private final EnvironmentProperties delegate;

    private final Map<String, List<String>> cache = new HashMap<>();

    private EnvironmentProperties(@Nullable EnvironmentProperties delegate) {
        this.delegate = delegate;
    }

    /**
     * Creates a new environment to property names cache with the
     * supplied set of precomputed values.
     * @param preComputed a map from environment variable name to Micronaut property names
     * @return an environment properties cache
     */
    public static EnvironmentProperties of(Map<String, List<String>> preComputed) {
        EnvironmentProperties current = new EnvironmentProperties(null);
        current.cache.putAll(preComputed);
        return current;
    }

    /**
     * Returns an immutable view of the environment variable names
     * to Micronaut property names cache.
     * @return the current state of the cache
     */
    public Map<String, List<String>> asMap() {
        return Collections.unmodifiableMap(cache);
    }

    /**
     * Creates a new environment properties cache which delegates
     * queries to the delegate, but will cache values into its
     * own cache when they are missing.
     * @param delegate the delegate
     * @return a new environment properties cache
     */
    public static EnvironmentProperties fork(EnvironmentProperties delegate) {
        return new EnvironmentProperties(delegate);
    }

    /**
     * Creates a new empty cache of environment variable names to Micronaut
     * properties cache.
     * @return an empty cache
     */
    public static EnvironmentProperties empty() {
        return new EnvironmentProperties(null);
    }

    /**
     * Returns, for an environment variable, the list of deduced Micronaut
     * property names. The list is cached, so any further requests are
     * guaranteed to return in constant time.
     * @param env the name of the environment variable
     * @return the list of deduced Micronaut property names
     */
    public List<String> findPropertyNamesForEnvironmentVariable(String env) {
        if (delegate != null) {
            List<String> result = delegate.cache.get(env);
            if (result != null) {
                return result;
            }
        }
        List<String> result = cache.get(env);
        if (result == null) {
            result = SHARED_CACHE.get(env);
            if (result == null) {
                result = computePropertiesFor(env);
                if (SHARED_CACHE.size() < SHARED_CACHE_MAX_SIZE) {
                    SHARED_CACHE.putIfAbsent(env, result);
                }
            }
            cache.put(env, result);
        }
        return result;
    }

    private static List<String> computePropertiesFor(String env) {
        String lower = env.toLowerCase(Locale.ENGLISH);
        int len = lower.length();
        int firstUnderscore = lower.indexOf('_');
        if (firstUnderscore == -1) {
            return List.of(lower);
        }

        char[] charArray = lower.toCharArray();
        int[] separatorIndexes = new int[len];
        int separatorCount = 0;
        for (int i = firstUnderscore; i < len; i++) {
            if (charArray[i] == '_') {
                separatorIndexes[separatorCount++] = i;
                charArray[i] = '.';
            }
        }

        int permutations = 1 << separatorCount;
        String[] properties = new String[permutations];
        properties[0] = new String(charArray);

        int last = separatorCount - 1;
        for (int i = 1; i < permutations; i++) {
            int tz = Integer.numberOfTrailingZeros(i);
            charArray[separatorIndexes[last - tz]] = '-';
            for (int k = 0; k < tz; k++) {
                charArray[separatorIndexes[last - k]] = '.';
            }
            properties[i] = new String(charArray);
        }

        return Collections.unmodifiableList(Arrays.asList(properties));
    }
}
