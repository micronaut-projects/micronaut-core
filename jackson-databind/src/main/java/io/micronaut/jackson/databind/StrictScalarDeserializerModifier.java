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
import tools.jackson.databind.deser.jdk.PrimitiveArrayDeserializers;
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
        Class<?> type = bean.getBeanClass();
        if ((deserializer instanceof JDKFromStringDeserializer && (type == StringBuilder.class || type == StringBuffer.class))
            || deserializer instanceof NumberDeserializers.FloatDeserializer
            || deserializer instanceof NumberDeserializers.DoubleDeserializer) {
            return new StrictDeserializer(deserializer);
        }
        return deserializer;
    }

    @Override
    public ValueDeserializer<?> modifyArrayDeserializer(DeserializationConfig config,
                                                        ArrayType type,
                                                        BeanDescription.Supplier bean,
                                                        ValueDeserializer<?> deserializer) {
        if (deserializer instanceof PrimitiveArrayDeserializers<?> && (type.hasRawClass(float[].class) || type.hasRawClass(double[].class))) {
            return new StrictDeserializer(deserializer);
        }
        return deserializer;
    }

    private static final class StrictDeserializer extends DelegatingDeserializer {
        StrictDeserializer(ValueDeserializer<?> delegate) {
            super(delegate);
        }

        @Override
        protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> delegate) {
            return new StrictDeserializer(delegate);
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
            if (_delegatee instanceof JDKFromStringDeserializer) {
                // Mutable text deserializers call getValueAsString even for numbers and booleans.
                if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                    return context.reportInputMismatch(this, "Expected a JSON string for %s", handledType().getName());
                }
            } else if (_delegatee instanceof PrimitiveArrayDeserializers<?>) {
                // A whole vector can be a Base64 string (@JsonFormat(shape = BINARY)).
                // Only check individual tokens inside a JSON array.
                if (!parser.isExpectedStartArrayToken()) {
                    return parser;
                }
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
            } else if (parser.hasToken(JsonToken.VALUE_STRING)) {
                // Jackson recognizes quoted NaN and infinities before checking string coercion.
                return context.reportInputMismatch(this, "Expected a JSON number for %s", handledType().getName());
            }
            return parser;
        }
    }
}
