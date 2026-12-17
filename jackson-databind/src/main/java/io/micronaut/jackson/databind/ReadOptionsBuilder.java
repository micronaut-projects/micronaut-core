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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/**
 * Jackson's builder has no public setter for the stream factory. Copy its state so the
 * parser can enforce a lower nesting limit while retaining the mapper's modules and settings.
 */
@Internal
final class ReadOptionsBuilder extends JsonMapper.Builder {

    private ReadOptionsBuilder(JsonMapper mapper, JsonReadOptions options) {
        super(new StateImpl(mapper.rebuild()));
        JsonFactory factory = mapper.tokenStreamFactory();
        JsonFactoryBuilder parser = factory.rebuild();
        StreamReadConstraints constraints = factory.streamReadConstraints();
        if (options.maximumNestingDepth() < constraints.getMaxNestingDepth()) {
            parser.streamReadConstraints(constraints.rebuild().maxNestingDepth(options.maximumNestingDepth()).build());
        }
        if (options.strictSyntax()) {
            // A feature can be enabled on either the factory or the mapper.
            for (JsonReadFeature feature : JsonReadFeature.values()) {
                parser.disable(feature);
                disable(feature);
            }
        }
        _streamFactory = parser.build();
        if (options.failOnTrailingTokens()) {
            enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        }
        if (options.coercionMode() == JsonReadOptions.CoercionMode.STRICT) {
            disableCoercions();
        }
    }

    static JsonMapper apply(ObjectMapper mapper, JsonReadOptions options) {
        if (!(mapper instanceof JsonMapper jsonMapper) || mapper.tokenStreamFactory().getClass() != JsonFactory.class) {
            throw new UnsupportedOperationException("Read options require a Jackson JSON mapper with a standard JSON factory");
        }
        return new ReadOptionsBuilder(jsonMapper, options).build();
    }

    private void disableCoercions() {
        disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT,
            DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY,
            DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS,
            DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT,
            DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT);
        // ALLOW_COERCION_OF_SCALARS does not cover conversions to String.
        withCoercionConfig(LogicalType.Textual, config -> config
            .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
            .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
            .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
    }
}
