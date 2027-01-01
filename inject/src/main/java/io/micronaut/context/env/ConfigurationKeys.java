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
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.value.PropertyResolver;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Finds the key that configures a property of a configuration bean.
 *
 * @since 5.3.4
 */
@Internal
public final class ConfigurationKeys {

    /**
     * Limits the number of keys that are tried.
     */
    private static final int MAX_NUMBERS = 4;

    private ConfigurationKeys() {
    }

    /**
     * The bean property {@code foo123Bar} has the name {@code foo123-bar}, but the key can also be configured as
     * {@code foo-123-bar}. The second form is only used if nothing is configured with the first one. Of several numbers
     * any can be separated: {@code oauth2Client1} is also found as {@code oauth2-client-1}. This is limited to the
     * first four numbers. A name without a prefix, such as a command line option, is kept.
     *
     * @param propertyResolver  The property resolver
     * @param conversionService The conversion service of the property resolver
     * @param name              The name of the bean property, with its prefix
     * @param argument          The bean property
     * @return The name to look the value up with
     */
    public static String resolve(PropertyResolver propertyResolver, ConversionService conversionService, String name, Argument<?> argument) {
        List<Integer> numbers = findNumbers(name);
        return numbers.isEmpty() ? name : find(propertyResolver, name, numbers, isMultiValue(conversionService, argument));
    }

    /**
     * Variant of {@link #resolve(PropertyResolver, ConversionService, String, Argument)} for a property whose type is not known.
     *
     * @param propertyResolver The property resolver
     * @param name             The name of the bean property, with its prefix
     * @param multiValue       Whether the value can also be configured with keys below the name
     * @return The name to look the value up with
     */
    public static String resolve(PropertyResolver propertyResolver, String name, boolean multiValue) {
        List<Integer> numbers = findNumbers(name);
        return numbers.isEmpty() ? name : find(propertyResolver, name, numbers, multiValue);
    }

    private static String find(PropertyResolver propertyResolver, String name, List<Integer> numbers, boolean multiValue) {
        if (isConfigured(propertyResolver, name, multiValue)) {
            return name;
        }
        // Each bit says whether one of the numbers is separated, starting with all of them
        int all = (1 << numbers.size()) - 1;
        for (int separated = all; separated > 0; separated--) {
            String key = separate(name, numbers, separated);
            if (isConfigured(propertyResolver, key, multiValue)) {
                return key;
            }
        }
        return name;
    }

    /**
     * Whether a value of this type can also be configured with keys below its name. Apart from collections and
     * arrays these are the types that {@link PropertySourcePropertyResolver} creates from a map.
     */
    private static boolean isMultiValue(ConversionService conversionService, Argument<?> argument) {
        Class<?> type = (argument.isOptional() ? argument.getFirstTypeVariable().orElse(argument) : argument).getType();
        if (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type) || type.isArray()
            || PropertyResolver.class.isAssignableFrom(type)) {
            return true;
        }
        // With JSON support everything can be converted from a map, but these types are configured with a single value
        boolean singleValue = type.isPrimitive() || type.isEnum() || type.getName().startsWith("java.");
        return !singleValue && PropertySourcePropertyResolver.isMapConvertible(conversionService, type);
    }

    private static boolean isConfigured(PropertyResolver propertyResolver, String name, boolean multiValue) {
        return multiValue ? propertyResolver.containsProperties(name) : propertyResolver.containsProperty(name);
    }

    /**
     * Finds the numbers in the last segment that follow a letter. The other segments are not searched, because they
     * can be names chosen by the user: {@code datasources.db1.url} must not find {@code datasources.db-1.url}.
     */
    private static List<Integer> findNumbers(String name) {
        int prefixEnd = name.lastIndexOf('.');
        if (prefixEnd == -1) {
            return List.of();
        }
        List<Integer> numbers = new ArrayList<>(2);
        for (int i = prefixEnd + 2; i < name.length() && numbers.size() < MAX_NUMBERS; i++) {
            if (isDigit(name.charAt(i)) && isLetter(name.charAt(i - 1))) {
                numbers.add(i);
            }
        }
        return numbers;
    }

    private static String separate(String name, List<Integer> numbers, int separated) {
        StringBuilder key = new StringBuilder(name);
        for (int i = numbers.size() - 1; i >= 0; i--) {
            if ((separated & 1 << i) != 0) {
                key.insert(numbers.get(i).intValue(), '-');
            }
        }
        return key.toString();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }
}
