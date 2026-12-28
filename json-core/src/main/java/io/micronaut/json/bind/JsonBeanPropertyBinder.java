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
package io.micronaut.json.bind;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Primary;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.bind.BeanPropertyBinder;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.json.JsonConfiguration;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * An {@link io.micronaut.core.bind.ArgumentBinder} capable of binding from an object from a map.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
@Singleton
@Primary
final class JsonBeanPropertyBinder implements BeanPropertyBinder {

    /**
     * The maximum number of nested objects and arrays a single key may describe.
     */
    private static final int MAX_NESTING_DEPTH = 100;

    private final JsonMapper jsonMapper;
    private final int arraySizeThreshold;
    private final BeanProvider<JsonBeanPropertyBinderExceptionHandler> exceptionHandlers;

    /**
     * @param jsonMapper To read/write JSON
     * @param configuration The configuration for Jackson JSON parser
     * @param exceptionHandlers Exception handlers for binding exceptions
     */
    JsonBeanPropertyBinder(JsonMapper jsonMapper, JsonConfiguration configuration, BeanProvider<JsonBeanPropertyBinderExceptionHandler> exceptionHandlers) {
        this.jsonMapper = jsonMapper;
        this.arraySizeThreshold = configuration.getArraySizeThreshold();
        this.exceptionHandlers = exceptionHandlers;
    }

    @Override
    public BindingResult<Object> bind(ArgumentConversionContext<Object> context, Map<CharSequence, ? super Object> source) {
        try {
            Object result = readValue(context.getArgument(), source.entrySet());
            return () -> Optional.ofNullable(result);
        } catch (Exception e) {
            context.reject(e);
            return new BindingResult<>() {
                @Override
                public List<ConversionError> getConversionErrors() {
                    return CollectionUtils.iterableToList(context);
                }

                @Override
                public boolean isSatisfied() {
                    return false;
                }

                @Override
                public Optional<Object> getValue() {
                    return Optional.empty();
                }
            };
        }
    }

    @Override
    public <T2> T2 bind(Class<T2> type, Set<? extends Map.Entry<? extends CharSequence, Object>> source) throws ConversionErrorException {
        try {
            return Objects.requireNonNull(readValue(Argument.of(type), source));
        } catch (Exception e) {
            throw newConversionError(null, e);
        }
    }

    @Override
    public <T2> T2 bind(T2 object, ArgumentConversionContext<T2> context, Set<? extends Map.Entry<? extends CharSequence, Object>> source) {
        try {
            JsonNode objectNode = buildUpdateNode(object, source);
            jsonMapper.updateValueFromTree(object, objectNode);
        } catch (Exception e) {
            context.reject(e);
        }
        return object;
    }

    @Override
    public <T2> T2 bind(T2 object, Set<? extends Map.Entry<? extends CharSequence, Object>> source) throws ConversionErrorException {
        try {
            JsonNode objectNode = buildUpdateNode(object, source);
            jsonMapper.updateValueFromTree(object, objectNode);
        } catch (Exception e) {
            throw newConversionError(object, e);
        }
        return object;
    }

    /**
     * @param object The bean
     * @param e The exception object
     * @return The new conversion error
     */
    private ConversionErrorException newConversionError(@Nullable Object object, Exception e) {
        for (JsonBeanPropertyBinderExceptionHandler exceptionHandler : exceptionHandlers) {
            Optional<ConversionErrorException> handled = exceptionHandler.toConversionError(object, e);
            if (handled.isPresent()) {
                return handled.get();
            }
        }
        Class<?> type = object != null ? object.getClass() : Object.class;
        return new ConversionErrorException(Argument.of(type), e);
    }

    private <T2> @Nullable T2 readValue(Argument<T2> type, Set<? extends Map.Entry<? extends CharSequence, Object>> source) throws IOException {
        var indexedKeys = new IndexedKeys(false);
        try {
            return jsonMapper.readValueFromTree(buildSourceObjectNode(source, type, indexedKeys), type);
        } catch (Exception e) {
            if (!indexedKeys.assumedArray) {
                throw e;
            }
            // the type has no introspection that says whether "a[0]" is an element of a list or
            // an entry of a map: it was read as a list, which failed, so try a map
            try {
                return jsonMapper.readValueFromTree(buildSourceObjectNode(source, type, new IndexedKeys(true)), type);
            } catch (Exception ignored) {
                throw e;
            }
        }
    }

    /**
     * Build the node to update an existing object with. Where the type does not say how to read a
     * numeric index, it is tried on a new instance, as a failed update can leave the object
     * partially updated.
     *
     * @param object The object to update
     * @param source The source
     * @return The node
     */
    private JsonNode buildUpdateNode(Object object, Set<? extends Map.Entry<? extends CharSequence, Object>> source) throws IOException {
        Argument<?> type = Argument.of(object.getClass());
        var indexedKeys = new IndexedKeys(false);
        JsonNode arrays = null;
        try {
            arrays = buildSourceObjectNode(source, type, indexedKeys);
            if (indexedKeys.assumedArray) {
                jsonMapper.readValueFromTree(arrays, type);
            }
            return arrays;
        } catch (Exception e) {
            if (!indexedKeys.assumedArray) {
                throw e;
            }
            try {
                JsonNode maps = buildSourceObjectNode(source, type, new IndexedKeys(true));
                jsonMapper.readValueFromTree(maps, type);
                return maps;
            } catch (Exception ignored) {
                if (arrays == null) {
                    throw e;
                }
                return arrays;
            }
        }
    }

    private JsonNode buildSourceObjectNode(Set<? extends Map.Entry<? extends CharSequence, Object>> source, Argument<?> type, IndexedKeys indexedKeys) throws IOException {
        if (isFlatSource(source)) {
            Map<String, JsonNode> values = CollectionUtils.newLinkedHashMap(source.size());
            for (Map.Entry<? extends CharSequence, Object> entry : source) {
                String property = entry.getKey().toString();
                if (property.isEmpty()) {
                    continue;
                }
                JsonNode valueNode = jsonMapper.writeValueToTree(entry.getValue());
                if (valueNode.isValueNode()) {
                    // Store root values as an array of a single value to
                    // simplify deserialization cases of usersId=1&usersId=2 vs usersId=1 into a collection
                    values.put(property, JsonNode.createArrayNode(List.of(valueNode)));
                } else {
                    values.put(property, valueNode);
                }
            }
            return JsonNode.createObjectNode(values);
        }
        var rootNode = new ObjectBuilder(type);
        // array padding is bounded by the threshold plus the size of the keys, so a key can not
        // allocate much more than its own length, however deeply it nests indexed segments
        long paddingBudget = arraySizeThreshold;
        for (Map.Entry<? extends CharSequence, ? super Object> entry : source) {
            CharSequence key = entry.getKey();
            Object value = entry.getValue();
            String property = key.toString();
            paddingBudget += property.length();
            int depth = 0;
            ObjectBuilder current = rootNode;
            String index = null;
            Iterator<String> tokenIterator = StringUtils.splitOmitEmptyStringsIterator(property, '.');
            while (tokenIterator.hasNext()) {
                String token = tokenIterator.next();
                if (++depth > MAX_NESTING_DEPTH) {
                    throw new IllegalArgumentException(
                        "Property " + property.substring(0, Math.min(property.length(), 100)) + " exceeds the maximum nesting depth of " + MAX_NESTING_DEPTH
                    );
                }
                int j = token.indexOf('[');
                if (j > -1 && token.endsWith("]")) {
                    index = token.substring(j + 1, token.length() - 1);
                    token = token.substring(0, j);
                }

                if (!tokenIterator.hasNext()) {
                    JsonNode valueNode = jsonMapper.writeValueToTree(value);
                    if (index != null) {
                        if (index.isEmpty()) {
                            // "a[]" names no element
                            continue;
                        }
                        if (isArrayIndex(current, token, index, indexedKeys)) {
                            ArrayBuilder arrayNode = getOrCreateArrayAtKey(current, token);
                            int arrayIndex = Integer.parseInt(index);
                            paddingBudget -= padArray(arrayIndex, arrayNode, paddingBudget);
                            arrayNode.values.set(arrayIndex, new FixedValue(valueNode));
                        } else {
                            getOrCreateObjectAtKey(current, token).values.put(index, new FixedValue(valueNode));
                        }
                    } else if (current == rootNode && valueNode.isValueNode()) {
                        // Store root values as an array of a single value to
                        // simplify deserialization cases of usersId=1&usersId=2 vs usersId=1 into a collection
                        ArrayBuilder array = new ArrayBuilder(null, false);
                        array.values.add(new FixedValue(valueNode));
                        current.values.put(token, array);
                    } else {
                        current.values.put(token, new FixedValue(valueNode));
                    }
                } else {
                    if (index != null) {
                        if (isArrayIndex(current, token, index, indexedKeys)) {
                            ArrayBuilder arrayNode = getOrCreateArrayAtKey(current, token);
                            int arrayIndex = Integer.parseInt(index);
                            paddingBudget -= padArray(arrayIndex, arrayNode, paddingBudget);
                            current = getOrCreateNodeAtIndex(arrayNode, arrayIndex);
                        } else {
                            ObjectBuilder objectNode = getOrCreateObjectAtKey(current, token);
                            current = getOrCreateObjectAtKey(objectNode, index);
                        }
                        index = null;
                    } else {
                        current = getOrCreateObjectAtKey(current, token);
                    }
                }
            }
        }
        return rootNode.build();
    }

    private static boolean isFlatSource(Set<? extends Map.Entry<? extends CharSequence, Object>> source) {
        for (Map.Entry<? extends CharSequence, Object> entry : source) {
            CharSequence key = entry.getKey();
            for (int i = 0, len = key.length(); i < len; i++) {
                char c = key.charAt(i);
                if (c == '.' || c == '[') {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether the index of a key such as {@code a[0]} is a position in an array, and not the key of a map.
     *
     * @param parent      The object that has the property
     * @param property    The name of the property
     * @param index       The text between the brackets
     * @param indexedKeys How to read an index of a property of an unknown type
     * @return Whether the index is a position in an array
     */
    private static boolean isArrayIndex(ObjectBuilder parent, String property, String index, IndexedKeys indexedKeys) {
        if (!StringUtils.isDigits(index)) {
            return false;
        }
        Argument<?> type = parent.typeOf(property);
        if (type != null) {
            return !Map.class.isAssignableFrom(type.getType());
        }
        if (indexedKeys.unknownAsMap || parent.values.get(property) instanceof ObjectBuilder) {
            return false;
        }
        indexedKeys.assumedArray = true;
        return true;
    }

    private ObjectBuilder getOrCreateObjectAtKey(ObjectBuilder objectNode, String key) {
        ValueBuilder valueBuilder = objectNode.values.get(key);
        if (valueBuilder instanceof ObjectBuilder objectBuilder) {
            return objectBuilder;
        }
        ObjectBuilder objectBuilder = new ObjectBuilder(objectNode.typeOf(key));
        if (valueBuilder instanceof ArrayBuilder arrayBuilder && arrayBuilder.indexed) {
            // a key that is not numeric shows that the numeric keys before it were not indexes
            for (int i = 0; i < arrayBuilder.values.size(); i++) {
                ValueBuilder element = arrayBuilder.values.get(i);
                if (element != FixedValue.NULL) {
                    objectBuilder.values.put(Integer.toString(i), element);
                }
            }
        }
        objectNode.values.put(key, objectBuilder);
        return objectBuilder;
    }

    private ArrayBuilder getOrCreateArrayAtKey(ObjectBuilder objectNode, String key) {
        ValueBuilder valueBuilder = objectNode.values.get(key);
        if (valueBuilder instanceof ArrayBuilder arrayBuilder) {
            return arrayBuilder;
        }
        var arrayBuilder = new ArrayBuilder(elementType(objectNode.typeOf(key)), true);
        objectNode.values.put(key, arrayBuilder);
        return arrayBuilder;
    }

    private ObjectBuilder getOrCreateNodeAtIndex(ArrayBuilder arrayNode, int arrayIndex) {
        ValueBuilder jsonNode = arrayNode.values.get(arrayIndex);
        if (jsonNode instanceof ObjectBuilder objectBuilder) {
            return objectBuilder;
        }
        var objectBuilder = new ObjectBuilder(arrayNode.elementType);
        arrayNode.values.set(arrayIndex, objectBuilder);
        return objectBuilder;
    }

    private int padArray(int arrayIndex, ArrayBuilder arrayNode, long paddingBudget) {
        int added = expandArrayToThreshold(arrayIndex, arrayNode);
        if (added > paddingBudget) {
            throw new IllegalArgumentException(
                "Array indexes exceed the maximum allowed threshold of " + arraySizeThreshold
            );
        }
        return added;
    }

    private int expandArrayToThreshold(int arrayIndex, ArrayBuilder arrayNode) {
        if (arrayIndex >= arraySizeThreshold) {
            throw new IllegalArgumentException(
                "Array index " + arrayIndex + " exceeds the maximum allowed threshold of " + arraySizeThreshold
            );
        }
        int added = 0;
        while (arrayNode.values.size() < arrayIndex + 1) {
            arrayNode.values.add(FixedValue.NULL);
            added++;
        }
        return added;
    }

    private static @Nullable Argument<?> elementType(@Nullable Argument<?> type) {
        if (type == null) {
            return null;
        }
        if (type.getType().isArray()) {
            return Argument.of(type.getType().getComponentType());
        }
        return Iterable.class.isAssignableFrom(type.getType()) ? type.getFirstTypeVariable().orElse(null) : null;
    }

    /**
     * The type of a property as it is named in the source.
     *
     * @param type     The type that has the property, or {@code null} if unknown
     * @param property The name of the property
     * @return The type, or {@code null} if unknown
     */
    private static @Nullable Argument<?> propertyType(@Nullable Argument<?> type, String property) {
        if (type == null) {
            return null;
        }
        Argument<?> propertyType;
        if (Map.class.isAssignableFrom(type.getType())) {
            propertyType = type.getTypeVariable("V").orElse(null);
        } else {
            BeanIntrospection<?> introspection = BeanIntrospector.SHARED.findIntrospection(type.getType()).orElse(null);
            propertyType = introspection == null ? null : introspection.getProperty(property).map(BeanProperty::asArgument).orElse(null);
        }
        if (propertyType != null && propertyType.isOptional()) {
            propertyType = propertyType.getFirstTypeVariable().orElse(null);
        }
        // anything can be assigned to an Object, so it says nothing about the structure
        return propertyType == null || propertyType.getType() == Object.class ? null : propertyType;
    }

    /**
     * How the numeric indexes of the properties of an unknown type are read.
     */
    private static final class IndexedKeys {
        final boolean unknownAsMap;
        boolean assumedArray;

        IndexedKeys(boolean unknownAsMap) {
            this.unknownAsMap = unknownAsMap;
        }
    }

    private interface ValueBuilder {
        JsonNode build();
    }

    private static final class FixedValue implements ValueBuilder {
        static final FixedValue NULL = new FixedValue(JsonNode.nullNode());

        final JsonNode value;

        FixedValue(JsonNode value) {
            this.value = value;
        }

        @Override
        public JsonNode build() {
            return value;
        }
    }

    private static final class ObjectBuilder implements ValueBuilder {
        final Map<String, ValueBuilder> values = new LinkedHashMap<>();
        final @Nullable Argument<?> type;

        ObjectBuilder(@Nullable Argument<?> type) {
            this.type = type;
        }

        @Nullable Argument<?> typeOf(String key) {
            return propertyType(type, key);
        }

        @Override
        public JsonNode build() {
            var built = CollectionUtils.<String, JsonNode>newLinkedHashMap(values.size());
            for (Map.Entry<String, ValueBuilder> entry : values.entrySet()) {
                built.put(entry.getKey(), entry.getValue().build());
            }
            return JsonNode.createObjectNode(built);
        }
    }

    private static final class ArrayBuilder implements ValueBuilder {
        final List<ValueBuilder> values = new ArrayList<>();
        final @Nullable Argument<?> elementType;

        /**
         * Whether the values were set by index, and not by repeating the field.
         */
        final boolean indexed;

        ArrayBuilder(@Nullable Argument<?> elementType, boolean indexed) {
            this.elementType = elementType;
            this.indexed = indexed;
        }

        @Override
        public JsonNode build() {
            return JsonNode.createArrayNode(values.stream().map(ValueBuilder::build).toList());
        }
    }
}
