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
import tools.jackson.core.FormatSchema;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.TreeNode;
import tools.jackson.core.tree.ArrayTreeNode;
import tools.jackson.core.tree.ObjectTreeNode;
import tools.jackson.core.type.ResolvedType;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.deser.DeserializationContextExt;

import java.io.InputStream;
import java.io.Reader;

/**
 * The reader of the values of a batch, which are read one after the other from one parser.
 * {@link DeserializationFeature#FAIL_ON_TRAILING_TOKENS} is disabled, as the values follow each
 * other.
 *
 * <p>A value read on its own has one deserialization context, which the parser it is read from
 * also holds: a deserializer that reads through the parser, e.g. with
 * {@link JsonParser#readValueAs(Class)}, reads with the configuration of the reader, such as its
 * view, and with the object ids of the value. The parser of a batch is created with an
 * {@link ElementContext}, which delegates to the context each value is read with, so that each
 * value is read as it is on its own.
 */
@Internal
final class BatchObjectReader extends ObjectReader {

    /**
     * @param base The reader of a value read on its own
     */
    BatchObjectReader(ObjectReader base) {
        super(base, base.getConfig().without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
    }

    /**
     * @return The context to create the parser of a batch with
     */
    ElementContext newElementContext() {
        return new ElementContext(_deserializationContext());
    }

    /**
     * Create the parser of a batch of values with the factory of this reader.
     *
     * @param context The context of the batch
     * @param bytes   The bytes
     * @param offset  The offset of the values
     * @param length  The length of the values
     * @return The parser
     */
    JsonParser createParser(ElementContext context, byte[] bytes, int offset, int length) {
        return _parserFactory.createParser(context, bytes, offset, length);
    }

    /**
     * Read the value the parser is at, in a deserialization context of its own, which the parser
     * delegates to while the value is read.
     *
     * @param parser  The parser of the batch, created with the context
     * @param context The context of the batch
     * @param <T>     The value type
     * @return The value
     */
    @SuppressWarnings("unchecked")
    <T> T readElement(JsonParser parser, ElementContext context) {
        DeserializationContextExt ctxt = _deserializationContext(parser);
        context.current = ctxt;
        return (T) _bind(ctxt, parser, _valueToUpdate);
    }

    /**
     * The context of the parser of a batch: it delegates to the deserialization context of the
     * value being read. Used by one thread at a time, as the parser is.
     */
    static final class ElementContext implements ObjectReadContext {
        private ObjectReadContext current;

        private ElementContext(ObjectReadContext initial) {
            this.current = initial;
        }

        @Override
        public FormatSchema getSchema() {
            return current.getSchema();
        }

        @Override
        public int getStreamReadFeatures(int defaults) {
            return current.getStreamReadFeatures(defaults);
        }

        @Override
        public int getFormatReadFeatures(int defaults) {
            return current.getFormatReadFeatures(defaults);
        }

        @Override
        public TokenStreamFactory tokenStreamFactory() {
            return current.tokenStreamFactory();
        }

        @Override
        public StreamReadConstraints streamReadConstraints() {
            return current.streamReadConstraints();
        }

        @Override
        public JsonParser createParser(InputStream in) throws JacksonException {
            return current.createParser(in);
        }

        @Override
        public JsonParser createParser(Reader r) throws JacksonException {
            return current.createParser(r);
        }

        @Override
        public JsonParser createParser(String content) throws JacksonException {
            return current.createParser(content);
        }

        @Override
        public JsonParser createParser(byte[] content) throws JacksonException {
            return current.createParser(content);
        }

        @Override
        public JsonParser createParser(byte[] content, int offset, int length) throws JacksonException {
            return current.createParser(content, offset, length);
        }

        @Override
        public ArrayTreeNode createArrayNode() {
            return current.createArrayNode();
        }

        @Override
        public ObjectTreeNode createObjectNode() {
            return current.createObjectNode();
        }

        @Override
        public <T extends TreeNode> T readTree(JsonParser p) throws JacksonException {
            return current.readTree(p);
        }

        @Override
        public JsonParser treeAsTokens(TreeNode n) {
            return current.treeAsTokens(n);
        }

        @Override
        public <T> T readValue(JsonParser p, Class<T> valueType) throws JacksonException {
            return current.readValue(p, valueType);
        }

        @Override
        public <T> T readValue(JsonParser p, TypeReference<T> valueTypeRef) throws JacksonException {
            return current.readValue(p, valueTypeRef);
        }

        @Override
        public <T> T readValue(JsonParser p, ResolvedType type) throws JacksonException {
            return current.readValue(p, type);
        }
    }
}
