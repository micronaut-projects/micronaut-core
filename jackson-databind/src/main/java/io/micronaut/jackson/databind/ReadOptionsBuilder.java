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
import java.util.List;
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

    private ReadOptionsBuilder(JsonMapper mapper, JsonReadOptions options) {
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
            disableCoercions();
        }
    }

    static JsonMapper apply(ObjectMapper mapper, JsonReadOptions options) {
        // rebuild() returns a plain mapper with a copy of the factory, which would drop the
        // overrides of a subclass of either
        if (mapper.getClass() != JsonMapper.class || mapper.tokenStreamFactory().getClass() != JsonFactory.class) {
            throw new UnsupportedOperationException("Read options require a Jackson JsonMapper with a standard JsonFactory, found "
                + mapper.getClass().getName() + " with " + mapper.tokenStreamFactory().getClass().getName());
        }
        return new ReadOptionsBuilder((JsonMapper) mapper, options).build();
    }

    private void disableCoercions() {
        deserializerFactory(deserializerFactory().withDeserializerModifier(StrictScalarDeserializerModifier.INSTANCE));
        disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT,
            DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY,
            DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS,
            DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT,
            DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT);
        // Jackson consults class rules before logical type rules, then defaults, then the
        // feature flags above. Override conflicting scalar rules at both levels on the copy,
        // and the empty value rules of structured types at the logical type level.
        // Rejecting integers also rejects quoted enum indexes such as "1".
        reject(LogicalType.Enum, List.of(), CoercionInputShape.Integer, CoercionInputShape.EmptyString);
        reject(LogicalType.POJO, List.of(), CoercionInputShape.EmptyString, CoercionInputShape.EmptyArray);
        reject(LogicalType.Map, List.of(), CoercionInputShape.EmptyString, CoercionInputShape.EmptyArray);
        reject(LogicalType.Collection, List.of(), CoercionInputShape.EmptyString);
        reject(LogicalType.Array, List.of(), CoercionInputShape.EmptyString);
        reject(LogicalType.Textual, List.of(String.class, CharSequence.class, StringBuilder.class,
                StringBuffer.class, char.class, Character.class),
            CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean);
        reject(LogicalType.Boolean, List.of(boolean.class, Boolean.class, AtomicBoolean.class),
            CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.String, CoercionInputShape.EmptyString);
        reject(LogicalType.Integer, List.of(byte.class, Byte.class, short.class, Short.class, int.class, Integer.class,
                long.class, Long.class, BigInteger.class, AtomicInteger.class, AtomicLong.class),
            CoercionInputShape.Float, CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString);
        reject(LogicalType.Float, List.of(float.class, Float.class, double.class, Double.class, BigDecimal.class, Number.class),
            CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString);
    }

    private void reject(LogicalType type, List<Class<?>> targets, CoercionInputShape... inputs) {
        Consumer<MutableCoercionConfig> rejectInputs = config -> {
            for (CoercionInputShape input : inputs) {
                config.setCoercion(input, CoercionAction.Fail);
            }
        };
        withCoercionConfig(type, rejectInputs);
        for (Class<?> target : targets) {
            withCoercionConfig(target, rejectInputs);
        }
    }
}
