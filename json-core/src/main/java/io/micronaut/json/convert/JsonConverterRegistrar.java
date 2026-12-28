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
package io.micronaut.json.convert;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.bind.BeanPropertyBinder;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.TypeConverter;
import io.micronaut.core.convert.TypeConverterRegistrar;
import io.micronaut.core.convert.value.ConvertibleValues;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Converter registrar for json.
 *
 * @author Jonas Konrad
 * @since 3.1
 */
@Experimental
@Prototype
public final class JsonConverterRegistrar implements TypeConverterRegistrar {
    private final BeanProvider<JsonMapper> objectCodecProvider;
    @Nullable
    private JsonMapper objectCodec;
    private final ConversionService conversionService;
    private final BeanProvider<BeanPropertyBinder> beanPropertyBinder;

    @Inject
    public JsonConverterRegistrar(
        BeanProvider<JsonMapper> objectCodec,
        ConversionService conversionService,
        BeanProvider<BeanPropertyBinder> beanPropertyBinder
    ) {
        this.objectCodecProvider = objectCodec;
        this.conversionService = conversionService;
        this.beanPropertyBinder = beanPropertyBinder;
    }

    private JsonMapper objectCodec() {
        // JsonMapper is immutable, so we don't need safe publication here
        JsonMapper objectCodec = this.objectCodec;
        if (objectCodec == null) {
            objectCodec = objectCodecProvider.get();
            this.objectCodec = objectCodec;
        }
        return objectCodec;
    }

    @Override
    public void register(MutableConversionService conversionService) {
        conversionService.addConverter(
            JsonNode.class,
            ConvertibleValues.class,
            objectNodeToConvertibleValuesConverter()
        );
        conversionService.addConverter(
            LazyJsonNode.class,
            ConvertibleValues.class,
            unparsedNodeToConvertibleValuesConverter()
        );
        conversionService.addConverter(
            JsonNode.class,
            Object.class,
            jsonNodeToObjectConverter()
        );
        conversionService.addConverter(
            JsonNode.class,
            String.class,
            jsonNodeToStringConverter()
        );
        conversionService.addConverter(
            LazyJsonNode.class,
            Object.class,
            unparsedJsonNodeToObjectConverter()
        );
        conversionService.addConverter(
            LazyJsonNode.class,
            String.class,
            unparsedJsonNodeToStringConverter()
        );
        // need to register the Object[] conversions explicitly because there is also an Object->Object[] converter
        conversionService.addConverter(
            JsonNode.class,
            Object[].class,
            (TypeConverter) jsonNodeToObjectConverter()
        );
        conversionService.addConverter(
            LazyJsonNode.class,
            Object[].class,
            (TypeConverter) unparsedJsonNodeToObjectConverter()
        );
        conversionService.addConverter(
            Map.class,
            Object.class,
            mapToObjectConverter()
        );
        conversionService.addConverter(
            Object.class,
            JsonNode.class,
            objectToJsonNodeConverter()
        );
    }

    /**
     * @return A converter that converts object nodes to convertible values
     */
    private TypeConverter<JsonNode, ConvertibleValues> objectNodeToConvertibleValuesConverter() {
        return (object, targetType, context) -> {
            if (object.isObject()) {
                return Optional.of(new JsonNodeConvertibleValues<>(object, conversionService));
            } else {
                // ConvertibleValues only works for objects
                return Optional.empty();
            }
        };
    }

    /**
     * @return A converter that converts object nodes to convertible values
     */
    private TypeConverter<LazyJsonNode, ConvertibleValues> unparsedNodeToConvertibleValuesConverter() {
        return (node, targetType, context) -> {
            // this is a bit convoluted, only release if we can convert or there is an error
            try {
                if (!node.isObject()) {
                    // ConvertibleValues only works for objects
                    return Optional.empty();
                }
            } catch (JsonSyntaxException e) {
                node.tryRelease();
                context.reject(e);
                return Optional.empty();
            }
            try {
                return Optional.of(new JsonNodeConvertibleValues<>(node.toJsonNode(objectCodec()), conversionService));
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            } finally {
                node.tryRelease();
            }
        };
    }

    /**
     * @return The map to object converter
     */
    private TypeConverter<Map, Object> mapToObjectConverter() {
        return (map, targetType, context) -> {
            ArgumentConversionContext<Object> conversionContext;
            if (context instanceof ArgumentConversionContext argumentConversionContext) {
                conversionContext = argumentConversionContext;
            } else {
                conversionContext = ConversionContext.of(targetType);
            }
            ArgumentBinder binder = this.beanPropertyBinder.get();
            ArgumentBinder.BindingResult result = binder.bind(conversionContext, correctKeys(map));
            return result.getValue();
        };
    }

    private Map<?, ?> correctKeys(Map<?, ?> map) {
        Map<Object, Object> mapWithExtraProps = null;
        int index = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = entry.getKey();
            String keyStr = key.toString();
            String correctedKey = correctKey(keyStr);
            Object origValue = entry.getValue();
            Object correctedValue = correctKeys(origValue);
            if (mapWithExtraProps == null && (!correctedKey.equals(key) || correctedValue != origValue)) {
                mapWithExtraProps = CollectionUtils.newLinkedHashMap(map.size());
                int i = 0;
                for (Map.Entry<?, ?> prev : map.entrySet()) {
                    if (i++ == index) {
                        break;
                    }
                    mapWithExtraProps.put(prev.getKey(), prev.getValue());
                }
            }
            if (mapWithExtraProps != null) {
                mapWithExtraProps.put(correctedKey, correctedValue);
            }
            index++;
        }
        return mapWithExtraProps != null ? mapWithExtraProps : map;
    }

    private static String correctKey(String key) {
        // a key that the correction keeps: it capitalizes the first letter and decapitalizes it
        // again unless the next characters are upper case, so e.g. "aB" becomes "AB"
        int length = key.length();
        if (length == 0 || (key.indexOf('-') == -1 && key.charAt(0) >= 'a' && key.charAt(0) <= 'z'
            && (length == 1 || !Character.isUpperCase(key.charAt(1))))) {
            return key;
        }
        int open = key.indexOf('[');
        if (open > 0 && key.indexOf(']', open) != -1) {
            return correctIndexedKey(key, open);
        }
        // null only for a null name
        return Objects.requireNonNull(NameUtils.decapitalize(NameUtils.dehyphenate(key)));
    }

    /**
     * Correct the property names of a key such as {@code first-names[en-US].given-name}, and keep
     * the text in brackets, which can be the key of a map.
     */
    private static String correctIndexedKey(String key, int firstOpen) {
        var corrected = new StringBuilder(key.length()).append(correctKey(key.substring(0, firstOpen)));
        int open = firstOpen;
        while (open != -1) {
            int close = key.indexOf(']', open);
            if (close == -1) {
                return corrected.append(key, open, key.length()).toString();
            }
            corrected.append(key, open, close);
            open = key.indexOf('[', close);
            corrected.append(NameUtils.dehyphenate(key.substring(close, open == -1 ? key.length() : open)));
        }
        return corrected.toString();
    }

    private List<?> correctKeys(List<?> list) {
        // iterated, as any list may be given, e.g. a linked one
        List<Object> newList = null;
        int index = 0;
        for (Object orig : list) {
            Object corrected = correctKeys(orig);
            if (newList == null && corrected != orig) {
                newList = new ArrayList<>(list.size());
                Iterator<?> prefix = list.iterator();
                for (int j = 0; j < index; j++) {
                    newList.add(prefix.next());
                }
            }
            if (newList != null) {
                newList.add(corrected);
            }
            index++;
        }
        return newList != null ? newList : list;
    }

    private Object correctKeys(Object o) {
        if (o instanceof List<?> list) {
            return correctKeys(list);
        } else if (o instanceof Map<?, ?> map) {
            return correctKeys(map);
        }
        return o;
    }

    /**
     * @return A converter that converts an object to a json node
     */
    private TypeConverter<Object, JsonNode> objectToJsonNodeConverter() {
        return (object, targetType, context) -> {
            try {
                return Optional.of(objectCodec().writeValueToTree(object));
            } catch (IllegalArgumentException | IOException e) {
                context.reject(e);
                return Optional.empty();
            }
        };
    }

    private static <K> Argument<K> argument(Class<K> targetType, ConversionContext context) {
        if (context instanceof ArgumentConversionContext<?> argumentConversionContext) {
            Argument<?> argument = argumentConversionContext.getArgument();
            if (targetType == argument.getType()) {
                return (Argument<K>) argument;
            }
        }
        return Argument.of(targetType);
    }

    /**
     * @return The JSON node to object converter
     */
    private TypeConverter<JsonNode, Object> jsonNodeToObjectConverter() {
        return (node, targetType, context) -> {
            try {
                if (CharSequence.class.isAssignableFrom(targetType) && node.isObject()) {
                    return Optional.of(new String(objectCodec().writeValueAsBytes(node), StandardCharsets.UTF_8));
                } else {
                    return Optional.ofNullable(objectCodec().readValueFromTree(node, argument(targetType, context)));
                }
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            }
        };
    }

    /**
     * @return The JSON node to String converter
     */
    private TypeConverter<JsonNode, String> jsonNodeToStringConverter() {
        return (node, targetType, context) -> {
            try {
                if (node.isString()) {
                    return Optional.of(node.getStringValue());
                }
                if (node.isObject()) {
                    return Optional.of(new String(objectCodec().writeValueAsBytes(node), StandardCharsets.UTF_8));
                } else {
                    return Optional.ofNullable(objectCodec().readValueFromTree(node, argument(targetType, context)));
                }
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            }
        };
    }

    /**
     * @return The JSON node to object converter
     */
    private TypeConverter<LazyJsonNode, Object> unparsedJsonNodeToObjectConverter() {
        return (node, targetType, context) -> {
            try {
                JsonMapper mapper = objectCodec();
                if (CharSequence.class.isAssignableFrom(targetType) && node.isObject()) {
                    // parse once to JsonNode to ensure validity & sanitize the input
                    byte[] sanitized = mapper.writeValueAsBytes(node.toJsonNode(mapper));
                    return Optional.of(new String(sanitized, StandardCharsets.UTF_8));
                } else {
                    return Optional.ofNullable(node.parse(mapper, argument(targetType, context)));
                }
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            } finally {
                node.tryRelease();
            }
        };
    }

    /**
     * @return The JSON node to String
     */
    private TypeConverter<LazyJsonNode, String> unparsedJsonNodeToStringConverter() {
        return (node, targetType, context) -> {
            try {
                JsonMapper mapper = objectCodec();
                if (node.isObject()) {
                    // parse once to JsonNode to ensure validity & sanitize the input
                    byte[] sanitized = mapper.writeValueAsBytes(node.toJsonNode(mapper));
                    return Optional.of(new String(sanitized, StandardCharsets.UTF_8));
                } else {
                    return Optional.ofNullable(node.parse(mapper, argument(targetType, context)));
                }
            } catch (IOException e) {
                context.reject(e);
                return Optional.empty();
            } finally {
                node.tryRelease();
            }
        };
    }
}
