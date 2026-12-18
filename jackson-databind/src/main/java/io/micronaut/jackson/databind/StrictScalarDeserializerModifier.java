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
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.util.JsonParserDelegate;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.deser.jdk.JDKFromStringDeserializer;
import tools.jackson.databind.deser.jdk.NumberDeserializers;
import tools.jackson.databind.deser.jdk.PatternDeserializer;
import tools.jackson.databind.deser.jdk.PrimitiveArrayDeserializers;
import tools.jackson.databind.deser.jdk.UUIDDeserializer;
import tools.jackson.databind.deser.std.DelegatingDeserializer;
import tools.jackson.databind.jsontype.TypeDeserializer;
import tools.jackson.databind.type.ArrayType;

/**
 * Check tokens for Jackson built-ins that bypass coercion settings. Leave application
 * deserializers in charge of their own conversions.
 */
@Internal
final class StrictScalarDeserializerModifier extends ValueDeserializerModifier {
    static final StrictScalarDeserializerModifier INSTANCE = new StrictScalarDeserializerModifier();

    @Override
    public ValueDeserializer<?> modifyDeserializer(DeserializationConfig config,
                                                    BeanDescription.Supplier bean,
                                                    ValueDeserializer<?> deserializer) {
        if (deserializer instanceof JDKFromStringDeserializer
            || deserializer instanceof PatternDeserializer
            || deserializer instanceof UUIDDeserializer) {
            return new StrictDeserializer(deserializer, Expected.STRING);
        }
        if (deserializer instanceof NumberDeserializers.FloatDeserializer
            || deserializer instanceof NumberDeserializers.DoubleDeserializer) {
            return new StrictDeserializer(deserializer, Expected.NUMBER);
        }
        return deserializer;
    }

    @Override
    public ValueDeserializer<?> modifyArrayDeserializer(DeserializationConfig config,
                                                        ArrayType type,
                                                        BeanDescription.Supplier bean,
                                                        ValueDeserializer<?> deserializer) {
        if (deserializer instanceof PrimitiveArrayDeserializers<?> && (type.hasRawClass(float[].class) || type.hasRawClass(double[].class))) {
            return new StrictDeserializer(deserializer, Expected.NUMBER_ELEMENTS);
        }
        return deserializer;
    }

    /**
     * The JSON tokens a wrapped deserializer may read.
     */
    private enum Expected {
        /**
         * Deserializers of types read from text, such as URI, Locale, Path or StringBuilder,
         * call getValueAsString, which returns the text of numbers and booleans too.
         */
        STRING,
        /** Jackson recognizes quoted NaN and infinities before checking string coercion. */
        NUMBER,
        /**
         * Numbers inside a JSON array. A whole vector can be a Base64 string
         * ({@code @JsonFormat(shape = BINARY)}), so only tokens inside an array are checked.
         */
        NUMBER_ELEMENTS
    }

    private static final class StrictDeserializer extends DelegatingDeserializer {
        private final Expected expected;

        StrictDeserializer(ValueDeserializer<?> delegate, Expected expected) {
            super(delegate);
            this.expected = expected;
        }

        @Override
        protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> delegate) {
            return new StrictDeserializer(delegate, expected);
        }

        @Override
        public Object deserialize(JsonParser parser, DeserializationContext context) {
            return super.deserialize(checkTokens(parser, context), context);
        }

        @Override
        public Object deserialize(JsonParser parser, DeserializationContext context, Object intoValue) {
            return super.deserialize(checkTokens(parser, context), context, intoValue);
        }

        @Override
        public Object deserializeWithType(JsonParser parser, DeserializationContext context, TypeDeserializer typeDeserializer) {
            // Let Jackson unwrap type information before checking the value inside the wrapper.
            JsonToken token = parser.currentToken();
            if (token != null && token.isScalarValue()) {
                checkTokens(parser, context);
            }
            return super.deserializeWithType(parser, context, typeDeserializer);
        }

        private JsonParser checkTokens(JsonParser parser, DeserializationContext context) {
            return switch (expected) {
                case STRING -> isNumberOrBoolean(parser.currentToken())
                    ? context.reportInputMismatch(this, "Expected a JSON string for %s", handledType().getName())
                    : parser;
                case NUMBER -> parser.hasToken(JsonToken.VALUE_STRING)
                    ? context.reportInputMismatch(this, "Expected a JSON number for %s", handledType().getName())
                    : parser;
                case NUMBER_ELEMENTS -> parser.isExpectedStartArrayToken() ? numberElements(parser, context) : parser;
            };
        }

        private static boolean isNumberOrBoolean(@Nullable JsonToken token) {
            return token != null && (token.isNumeric() || token.isBoolean());
        }

        private JsonParser numberElements(JsonParser parser, DeserializationContext context) {
            return new JsonParserDelegate(parser) {
                @Override
                public JsonToken nextToken() {
                    JsonToken token = super.nextToken();
                    if (token == JsonToken.VALUE_STRING) {
                        return context.reportInputMismatch(StrictDeserializer.this, "Expected a JSON number in %s", handledType().getName());
                    }
                    return token;
                }
            };
        }
    }
}
