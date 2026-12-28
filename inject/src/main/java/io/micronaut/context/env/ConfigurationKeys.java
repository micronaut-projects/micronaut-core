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
package io.micronaut.context.env;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.value.PropertyResolver;
import org.jspecify.annotations.Nullable;

/**
 * Finds the key that configures a property of a configuration bean.
 *
 * @since 5.3.4
 */
@Internal
public final class ConfigurationKeys {

    private ConfigurationKeys() {
    }

    /**
     * The bean property {@code foo123Bar} has the name {@code foo123-bar}, but the key can also be configured as
     * {@code foo-123-bar}. The second form is only used if nothing is configured with the first one.
     *
     * @param propertyResolver The property resolver
     * @param name             The name of the bean property, with its prefix
     * @return The name to look the value up with
     */
    public static String resolve(PropertyResolver propertyResolver, String name) {
        String separated = separateDigits(name);
        if (separated == null || propertyResolver.containsProperties(name) || !propertyResolver.containsProperties(separated)) {
            return name;
        }
        return separated;
    }

    /**
     * Separates each number in the last segment from the letter before it. The other segments are kept, because they
     * can be names chosen by the user: {@code datasources.db1.url} must not find {@code datasources.db-1.url}.
     */
    private static @Nullable String separateDigits(String name) {
        StringBuilder separated = null;
        for (int i = name.lastIndexOf('.') + 2; i < name.length(); i++) {
            char c = name.charAt(i);
            if (isDigit(c) && isLetter(name.charAt(i - 1))) {
                if (separated == null) {
                    separated = new StringBuilder(name.length() + 2).append(name, 0, i);
                }
                separated.append('-');
            }
            if (separated != null) {
                separated.append(c);
            }
        }
        return separated == null ? null : separated.toString();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }
}
