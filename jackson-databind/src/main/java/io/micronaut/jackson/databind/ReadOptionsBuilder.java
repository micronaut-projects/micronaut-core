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
package io.micronaut.jackson.databind;

import io.micronaut.core.annotation.Internal;
import io.micronaut.json.JsonReadOptions;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonFactoryBuilder;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.MutableCoercionConfig;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Jackson's builder has no public setter for the stream factory. Copy its state so the
 * parser can enforce a lower nesting limit while retaining the mapper's modules and settings.
 */
@Internal
final class ReadOptionsBuilder extends JsonMapper.Builder {

    /**
     * The coercions strict mode rejects. Jackson consults class rules before logical type
     * rules, then defaults, then feature flags, so a rule of the original mapper at any of these
     * levels can allow an input. Rejecting integers also rejects quoted enum indexes such as "1".
     */
    private static final List<Rejection> REJECTIONS = List.of(
        new Rejection(LogicalType.Enum, List.of(), Set.of(CoercionInputShape.Integer, CoercionInputShape.EmptyString)),
        new Rejection(LogicalType.POJO, List.of(), Set.of(CoercionInputShape.EmptyString, CoercionInputShape.EmptyArray)),
        new Rejection(LogicalType.Map, List.of(), Set.of(CoercionInputShape.EmptyString, CoercionInputShape.EmptyArray)),
        new Rejection(LogicalType.Collection, List.of(), Set.of(CoercionInputShape.EmptyString)),
        new Rejection(LogicalType.Array, List.of(), Set.of(CoercionInputShape.EmptyString)),
        new Rejection(LogicalType.Textual, List.of(String.class, CharSequence.class, StringBuilder.class,
                StringBuffer.class, char.class, Character.class),
            Set.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean)),
        new Rejection(LogicalType.Boolean, List.of(boolean.class, Boolean.class, AtomicBoolean.class),
            Set.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.String, CoercionInputShape.EmptyString)),
        new Rejection(LogicalType.Integer, List.of(byte.class, Byte.class, short.class, Short.class, int.class, Integer.class,
                long.class, Long.class, BigInteger.class, AtomicInteger.class, AtomicLong.class),
            Set.of(CoercionInputShape.Float, CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString)),
        new Rejection(LogicalType.Float, List.of(float.class, Float.class, double.class, Double.class, BigDecimal.class, Number.class),
            Set.of(CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString))
    );

    /**
     * Classes whose Jackson deserializer looks up coercions with another logical type than the
     * one they are rejected under. Number is one too, but its type rejects the same inputs.
     */
    private static final Map<Class<?>, LogicalType> DESERIALIZER_TYPES = Map.of(
        char.class, LogicalType.Integer,
        Character.class, LogicalType.Integer
    );

    private ReadOptionsBuilder(JsonMapper mapper, JsonReadOptions options, Rules rules) {
        super(new StateImpl(mapper.rebuild()));
        JsonFactory factory = mapper.tokenStreamFactory();
        JsonFactoryBuilder factoryBuilder = factory.rebuild();
        StreamReadConstraints constraints = factory.streamReadConstraints();
        if (options.maximumNestingDepth() < constraints.getMaxNestingDepth()) {
            factoryBuilder.streamReadConstraints(constraints.rebuild().maxNestingDepth(options.maximumNestingDepth()).build());
        }
        if (options.strictSyntax()) {
            // A feature can be enabled on either the factory or the mapper.
            for (JsonReadFeature feature : JsonReadFeature.values()) {
                factoryBuilder.disable(feature);
                disable(feature);
            }
        }
        _streamFactory = factoryBuilder.build();
        if (options.failOnTrailingTokens()) {
            enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        }
        if (options.coercionMode() == JsonReadOptions.CoercionMode.STRICT) {
            disableCoercions(rules);
        }
    }

    /**
     * Throw if read options cannot be applied to the given mapper.
     *
     * @param mapper The mapper
     */
    static void checkSupported(ObjectMapper mapper) {
        // rebuild() returns a plain mapper with a copy of the factory, which would drop the
        // overrides of a subclass of either
        if (mapper.getClass() != JsonMapper.class || mapper.tokenStreamFactory().getClass() != JsonFactory.class) {
            throw new UnsupportedOperationException("Read options require a Jackson JsonMapper with a standard JsonFactory, found "
                + mapper.getClass().getName() + " with " + mapper.tokenStreamFactory().getClass().getName());
        }
    }

    static JsonMapper apply(ObjectMapper mapper, JsonReadOptions options) {
        checkSupported(mapper);
        JsonMapper source = (JsonMapper) mapper;
        JsonMapper copy = new ReadOptionsBuilder(source, options, Rules.NONE).build();
        if (options.coercionMode() != JsonReadOptions.CoercionMode.STRICT) {
            return copy;
        }
        // Add only the rules that change an answer of the copy: Jackson consults its rules for
        // every coercion check, including each integer read into a floating-point type, and a
        // class rule costs a map lookup. Class rules override logical type rules, so look for
        // them once the logical type rules are in place.
        Map<LogicalType, Set<CoercionInputShape>> perType = new HashMap<>();
        for (Rejection rejection : REJECTIONS) {
            for (CoercionInputShape input : rejection.inputs()) {
                if (allows(copy, rejection.type(), null, input)) {
                    perType.computeIfAbsent(rejection.type(), type -> new HashSet<>()).add(input);
                }
            }
        }
        if (!perType.isEmpty()) {
            copy = new ReadOptionsBuilder(source, options, new Rules(perType, Map.of())).build();
        }
        Map<Class<?>, Set<CoercionInputShape>> perClass = new HashMap<>();
        for (Rejection rejection : REJECTIONS) {
            for (Class<?> target : rejection.classes()) {
                for (CoercionInputShape input : rejection.inputs()) {
                    if (allows(copy, DESERIALIZER_TYPES.getOrDefault(target, rejection.type()), target, input)) {
                        perClass.computeIfAbsent(target, type -> new HashSet<>()).add(input);
                    }
                }
            }
        }
        return perClass.isEmpty() ? copy : new ReadOptionsBuilder(source, options, new Rules(perType, perClass)).build();
    }

    private static boolean allows(JsonMapper mapper, LogicalType type, @Nullable Class<?> target, CoercionInputShape input) {
        return mapper.deserializationConfig().findCoercionAction(type, target, input) != CoercionAction.Fail;
    }

    private void disableCoercions(Rules rules) {
        deserializerFactory(deserializerFactory().withDeserializerModifier(StrictScalarDeserializerModifier.INSTANCE));
        disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT,
            DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY,
            DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS,
            DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT,
            DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT);
        rules.perType().forEach((type, inputs) -> withCoercionConfig(type, reject(inputs)));
        rules.perClass().forEach((target, inputs) -> withCoercionConfig(target, reject(inputs)));
    }

    private static Consumer<MutableCoercionConfig> reject(Set<CoercionInputShape> inputs) {
        return config -> {
            for (CoercionInputShape input : inputs) {
                config.setCoercion(input, CoercionAction.Fail);
            }
        };
    }

    /**
     * Inputs to reject for a logical type and, when the original mapper overrides it, for the
     * classes of that type.
     *
     * @param type The logical type
     * @param classes The classes of the type that the original mapper may have rules for
     * @param inputs The input shapes to reject
     */
    private record Rejection(LogicalType type, List<Class<?>> classes, Set<CoercionInputShape> inputs) {
    }

    /**
     * The rejection rules to add to the copy.
     *
     * @param perType The input shapes to reject per logical type
     * @param perClass The input shapes to reject per class
     */
    private record Rules(Map<LogicalType, Set<CoercionInputShape>> perType,
                         Map<Class<?>, Set<CoercionInputShape>> perClass) {
        static final Rules NONE = new Rules(Map.of(), Map.of());
    }
}
