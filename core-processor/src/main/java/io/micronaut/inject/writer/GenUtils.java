/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.inject.writer;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The expressions utils.
 *
 * @author Denis Stepanov
 * @since 4.8
 */
@NullUnmarked
@Internal
public final class GenUtils {

    private static final ClassTypeDef MAP_TYPE = ClassTypeDef.of(Map.class);
    private static final ClassTypeDef MAP_ENTRY_TYPE = ClassTypeDef.of(Map.Entry.class);
    private static final ClassTypeDef LIST_TYPE = ClassTypeDef.of(List.class);
    private static final ClassTypeDef SET_TYPE = ClassTypeDef.of(Set.class);

    private GenUtils() {
    }

    /**
     * Create a map of a string key expression.
     *
     * @param map             The map
     * @param skipEmpty       Should skip empty value entry
     * @param empty           Replace the empty entry value with
     * @param objAsExpression The object to expression mapper
     * @param <T>             The value type
     * @return The expression
     */
    public static <T> ExpressionDef stringMapOf(
                                                Map<? extends CharSequence, T> map,
                                                boolean skipEmpty,
                                                @Nullable T empty,
                                                Function<T, ExpressionDef> objAsExpression) {
        return stringMapOf(map, skipEmpty, empty, null, objAsExpression);
    }

    /**
     * Create a map of a string key expression.
     *
     * @param map             The map
     * @param skipEmpty       Should skip empty value entry
     * @param empty           Replace the empty entry value with
     * @param valuePredicate  The value predicate
     * @param objAsExpression The object to expression mapper
     * @param <T>             The value type
     * @return The expression
     */
    public static <T> ExpressionDef stringMapOf(
                                                Map<? extends CharSequence, T> map,
                                                boolean skipEmpty,
                                                @Nullable T empty,
                                                @Nullable
                                                Predicate<T> valuePredicate,
                                                Function<T, ExpressionDef> objAsExpression) {
        if (map == null || map.isEmpty()) {
            return MAP_TYPE.invokeStatic("of", MAP_TYPE);
        }
        Set<Map.Entry<String, T>> entrySet = new TreeSet<>(Map.Entry.comparingByKey());
        for (Map.Entry<? extends CharSequence, T> e : map.entrySet()) {
            CharSequence k = e.getKey();
            T v = e.getValue();
            if (skipEmpty && (k == null || (valuePredicate != null && !valuePredicate.test(v)))) {
                continue;
            }
            entrySet.add(new AbstractMap.SimpleEntry<>(k.toString(), v == null && empty != null ? empty : v));
        }
        if (entrySet.isEmpty()) {
            return MAP_TYPE.invokeStatic("of", MAP_TYPE);
        }
        int size = entrySet.size();
        if (size < 11) {
            List<TypeDef> parameterTypes = new ArrayList<>(size * 2);
            List<ExpressionDef> values = new ArrayList<>(size * 2);
            for (Map.Entry<String, T> entry : entrySet) {
                parameterTypes.add(TypeDef.OBJECT);
                parameterTypes.add(TypeDef.OBJECT);
                values.add(ExpressionDef.constant(entry.getKey()));
                values.add(objAsExpression.apply(entry.getValue()));
            }
            return MAP_TYPE.invokeStatic("of", parameterTypes, MAP_TYPE, values);
        }
        List<ExpressionDef> entries = new ArrayList<>(size);
        for (Map.Entry<String, T> e : entrySet) {
            entries.add(mapEntry(
                ExpressionDef.constant(e.getKey()),
                objAsExpression.apply(e.getValue())
            ));
        }
        return MAP_TYPE.invokeStatic("ofEntries",
            List.of(MAP_ENTRY_TYPE.array()),
            MAP_TYPE,
            MAP_ENTRY_TYPE
                .array()
                .instantiate(entries)
        );
    }

    /**
     * The map entry expression.
     *
     * @param key   The key
     * @param value The value
     * @return the expression
     */
    public static ExpressionDef mapEntry(ExpressionDef key, ExpressionDef value) {
        return MAP_TYPE.invokeStatic(
            "entry",
            List.of(TypeDef.OBJECT, TypeDef.OBJECT),
            MAP_ENTRY_TYPE,
            key,
            value
        );
    }

    /**
     * The list of string expression.
     * @param strings The strings
     * @return the expression
     */
    public static ExpressionDef listOfString(List<String> strings) {
        if (strings.isEmpty()) {
            return LIST_TYPE.invokeStatic("of", LIST_TYPE);
        }
        List<ExpressionDef> expressions = new ArrayList<>(strings.size());
        for (String s : strings) {
            if (s != null) {
                expressions.add(ExpressionDef.constant(s));
            }
        }
        return listOf(expressions);
    }

    /**
     * The list of expression.
     * @param values The values
     * @return the expression
     */
    public static ExpressionDef listOf(List<ExpressionDef> values) {
        values = filterNonNull(values);
        if (values == null || values.isEmpty()) {
            return LIST_TYPE.invokeStatic("of", LIST_TYPE);
        }
        if (values.size() < 11) {
            List<TypeDef> parameterTypes = new ArrayList<>(values.size());
            for (int i = 0, len = values.size(); i < len; i++) {
                parameterTypes.add(TypeDef.OBJECT);
            }
            return LIST_TYPE.invokeStatic("of", parameterTypes, LIST_TYPE, values);
        } else {
            return LIST_TYPE.invokeStatic("of", List.of(TypeDef.OBJECT.array()), LIST_TYPE,
                TypeDef.OBJECT.array().instantiate(values)
            );
        }
    }

    /**
     * The set of expression.
     * @param values The values
     * @return the expression
     */
    public static ExpressionDef setOf(List<ExpressionDef> values) {
        values = filterNonNull(values);
        if (values == null || values.isEmpty()) {
            return SET_TYPE.invokeStatic("of", SET_TYPE);
        }
        if (values.size() < 11) {
            List<TypeDef> parameterTypes = new ArrayList<>(values.size());
            for (int i = 0, len = values.size(); i < len; i++) {
                parameterTypes.add(TypeDef.OBJECT);
            }
            return SET_TYPE.invokeStatic("of", parameterTypes, SET_TYPE, values);
        } else {
            // The component type of a uniform array lets `Set.of(E...)` infer the element type in source
            TypeDef componentType = values.getFirst().type();
            boolean uniform = !componentType.isPrimitive() && values.stream().allMatch(v -> v.type().equals(componentType));
            return setOfArray((uniform ? componentType : TypeDef.OBJECT).array().instantiate(values));
        }
    }

    @Nullable
    private static List<ExpressionDef> filterNonNull(@Nullable List<ExpressionDef> values) {
        if (values == null || values.isEmpty()) {
            return values;
        }
        boolean hasNull = false;
        for (int i = 0, len = values.size(); i < len; i++) {
            if (values.get(i) == null) {
                hasNull = true;
                break;
            }
        }
        if (!hasNull) {
            return values;
        }
        List<ExpressionDef> filtered = new ArrayList<>(values.size());
        for (int i = 0, len = values.size(); i < len; i++) {
            ExpressionDef v = values.get(i);
            if (v != null) {
                filtered.add(v);
            }
        }
        return filtered;
    }

    /**
     * The set of expression.
     * @param array The array
     * @return the expression
     */
    public static ExpressionDef setOfArray(ExpressionDef array) {
        if (!array.type().isArray()) {
            throw new IllegalArgumentException("Argument must be an array");
        }
        return SET_TYPE.invokeStatic("of", List.of(TypeDef.OBJECT.array()), SET_TYPE, array);
    }

}
