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
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonFactoryBuilder;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionConfigs;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.ConfigOverrides;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.cfg.PackageVersion;
import tools.jackson.databind.deser.BasicDeserializerFactory;
import tools.jackson.databind.deser.DeserializerFactory;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.introspect.ClassIntrospector;
import tools.jackson.databind.introspect.MixInHandler;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.SubtypeResolver;
import tools.jackson.databind.type.LogicalType;
import tools.jackson.databind.type.TypeFactory;
import tools.jackson.databind.util.RootNameLookup;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Jackson's builder has no public setter for the stream factory. Copy its state so the
 * parser can enforce a lower nesting limit while retaining the mapper's modules and settings.
 */
@Internal
final class ReadOptionsBuilder extends JsonMapper.Builder {

    /**
     * One input for each mechanism: the token checks of the deserializer modifier, the
     * coercion configs that answer before the mapper's class rules, and its blank string and
     * character rules.
     */
    private static final List<Map.Entry<String, Class<?>>> PROBES = List.of(
        Map.entry("1", Pattern.class),
        Map.entry("1", UUID.class),
        Map.entry("1", URI.class),
        Map.entry("\"NaN\"", double.class),
        Map.entry("[\"NaN\"]", double[].class),
        Map.entry("\"1\"", Integer.class),
        Map.entry("\" \"", Long.class),
        Map.entry("65", char.class)
    );

    private final boolean strictCoercion;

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
        // rebuild() drops the strict coercion configs: options that say nothing about coercion must
        // not relax a mapper that has them, nor add them to one that cloneWithFeatures derived
        boolean requestsStrict = options.coercionMode() == JsonReadOptions.CoercionMode.STRICT;
        strictCoercion = requestsStrict || StrictCoercionConfigs.isActive(mapper.deserializationConfig());
        if (requestsStrict) {
            if (!hasStrictModifier(deserializerFactory())) {
                deserializerFactory(deserializerFactory().withDeserializerModifier(StrictScalarDeserializerModifier.INSTANCE));
            }
            disableCoercions();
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
        if (options.coercionMode() == JsonReadOptions.CoercionMode.STRICT) {
            checkStrictCoercion(SelfCheck.GAPS);
        }
        return new ReadOptionsBuilder((JsonMapper) mapper, options).build();
    }

    /**
     * Throw if strict coercion does not reject every probe with the Jackson version in use.
     *
     * @param gaps The probes that a mapper with strict coercion accepts
     */
    static void checkStrictCoercion(List<String> gaps) {
        if (!gaps.isEmpty()) {
            throw new UnsupportedOperationException("Strict coercion does not support Jackson " + PackageVersion.VERSION
                + ", which accepts " + String.join(", ", gaps));
        }
    }

    /**
     * Read inputs that strict coercion must reject. Strict coercion depends on Jackson classes
     * and methods that another Jackson version may move or change without an error, so check
     * that each mechanism still applies.
     *
     * @param strict A mapper with strict coercion
     * @return The inputs the mapper accepts, empty if it rejects them all
     */
    static List<String> strictnessGaps(JsonMapper strict) {
        List<String> gaps = new ArrayList<>();
        for (Map.Entry<String, Class<?>> probe : PROBES) {
            String accepted = probe.getKey() + " as " + probe.getValue().getName();
            try {
                strict.readValue(probe.getKey(), probe.getValue());
                gaps.add(accepted);
            } catch (JacksonException e) {
                // rejected, as expected
            } catch (LinkageError e) {
                gaps.add(accepted + " (" + e + ")");
            }
        }
        return gaps;
    }

    @Override
    public DeserializationConfig buildDeserializationConfig(ConfigOverrides configOverrides, MixInHandler mixins, TypeFactory tf,
                                                            ClassIntrospector classIntr, SubtypeResolver str, RootNameLookup rootNames,
                                                            CoercionConfigs coercionConfigs) {
        // Jackson consults the rules of the original mapper for a class before those for its
        // logical type, so answer the strict coercions before either.
        return super.buildDeserializationConfig(configOverrides, mixins, tf, classIntr, str, rootNames,
            strictCoercion ? new StrictCoercionConfigs(coercionConfigs) : coercionConfigs);
    }

    private static boolean hasStrictModifier(DeserializerFactory deserializerFactory) {
        if (deserializerFactory instanceof BasicDeserializerFactory factory) {
            for (ValueDeserializerModifier modifier : factory.getFactoryConfig().deserializerModifiers()) {
                if (modifier == StrictScalarDeserializerModifier.INSTANCE) {
                    return true;
                }
            }
        }
        return false;
    }

    private void disableCoercions() {
        disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT,
            DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY,
            DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS,
            DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT,
            DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT);
        disable(EnumFeature.READ_ENUM_KEYS_USING_INDEX);
        // Mappers derived with rebuild(), such as by cloneWithFeatures, drop the strict
        // coercion configs, but keep these logical type rules.
        for (LogicalType type : LogicalType.values()) {
            for (CoercionInputShape input : CoercionInputShape.values()) {
                if (StrictCoercionConfigs.rejects(type, input)) {
                    withCoercionConfig(type, config -> config.setCoercion(input, CoercionAction.Fail));
                }
            }
        }
    }

    /**
     * Checks once per class loader whether strict coercion works with the Jackson version in use.
     */
    private static final class SelfCheck {
        static final List<String> GAPS = strictnessGaps(new ReadOptionsBuilder(
            JsonMapper.builder()
                .withCoercionConfig(Integer.class, config -> config.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert))
                .build(),
            JsonReadOptions.DEFAULT.withCoercionMode(JsonReadOptions.CoercionMode.STRICT)).build());
    }
}
