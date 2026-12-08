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

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonValueBatchReader;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A deserializer that reads through the parser, e.g. with {@link JsonParser#readValueAs(Class)},
 * reads a value of a batch as it reads the value on its own: with the configuration of the
 * reader, and with the object ids of that value only.
 */
class JacksonBatchReaderContextTest {

    @Test
    void aDeserializerThatReadsThroughTheParserReadsWithTheViewOfTheReader() throws IOException {
        readsWithTheViewOfTheReader(true);
        readsWithTheViewOfTheReader(false);
    }

    @Test
    void aDeserializerThatReadsThroughTheParserHasTheObjectIdsOfItsValueOnly() throws IOException {
        hasTheObjectIdsOfItsValueOnly(true);
        hasTheObjectIdsOfItsValueOnly(false);
    }

    private static void readsWithTheViewOfTheReader(boolean arrayElements) throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(JsonMapper.builder().disable(MapperFeature.DEFAULT_VIEW_INCLUSION).build(), true);
        Argument<Object> type = BeanIntrospection.getIntrospection(Envelope.class).getRequiredProperty("holder", Object.class).asArgument();
        String first = "{\"child\":{\"a\":\"1\",\"b\":\"2\"}}";
        String second = "{\"child\":{\"a\":\"3\",\"b\":\"4\"}}";

        // on its own, the property outside the view is not read
        Holder alone = (Holder) mapper.readValue(first.getBytes(StandardCharsets.UTF_8), type);
        assertEquals("1", alone.child.a);
        assertNull(alone.child.b);

        List<Object> batch = readAll(mapper, first + (arrayElements ? "," : " ") + second, arrayElements, type);
        assertEquals(2, batch.size());
        assertEquals("1", ((Holder) batch.get(0)).child.a);
        assertNull(((Holder) batch.get(0)).child.b);
        assertEquals("3", ((Holder) batch.get(1)).child.a);
        assertNull(((Holder) batch.get(1)).child.b);
    }

    private static void hasTheObjectIdsOfItsValueOnly(boolean arrayElements) throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(JsonMapper.builder().build());
        // each value is serialized on its own, so their ids both start at 1
        String first = "{\"node\":{\"@id\":1,\"name\":\"a\"}}";
        String second = "{\"node\":{\"@id\":1,\"name\":\"b\"}}";
        List<NodeHolder> batch = readAll(mapper, first + (arrayElements ? "," : " ") + second, arrayElements, Argument.of(NodeHolder.class));
        assertEquals(List.of("a", "b"), batch.stream().map(h -> h.node.name).toList());
        assertNotSame(batch.get(0).node, batch.get(1).node);
    }

    private static <T> List<T> readAll(JacksonDatabindMapper mapper, String json, boolean arrayElements, Argument<T> type) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        List<T> values = new ArrayList<>();
        try (JsonValueBatchReader<T> reader = mapper.createBatchReader(bytes, 0, bytes.length, arrayElements, false, type)) {
            T value;
            while ((value = reader.next()) != null) {
                values.add(value);
            }
        }
        return values;
    }

    public static class Summary {
    }

    @Introspected
    public record Envelope(@JsonView(Summary.class) Holder holder) {
    }

    @JsonDeserialize(using = HolderDeserializer.class)
    public static class Holder {
        public Child child;
    }

    public static class Child {
        @JsonView(Summary.class)
        public String a;
        public String b;
    }

    @JsonDeserialize(using = NodeHolderDeserializer.class)
    public static class NodeHolder {
        public Node node;
    }

    @JsonIdentityInfo(generator = ObjectIdGenerators.IntSequenceGenerator.class, property = "@id")
    public static class Node {
        public String name;
    }

    /**
     * Reads {@code {"child": {...}}}, the child through the parser.
     */
    public static class HolderDeserializer extends ValueDeserializer<Holder> {
        @Override
        public Holder deserialize(JsonParser p, DeserializationContext ctxt) {
            Holder holder = new Holder();
            p.nextToken(); // the property name
            p.nextToken(); // the start of the child
            holder.child = p.readValueAs(Child.class);
            p.nextToken(); // the end of the holder
            return holder;
        }
    }

    /**
     * Reads {@code {"node": {...}}}, the node through the parser.
     */
    public static class NodeHolderDeserializer extends ValueDeserializer<NodeHolder> {
        @Override
        public NodeHolder deserialize(JsonParser p, DeserializationContext ctxt) {
            NodeHolder holder = new NodeHolder();
            p.nextToken(); // the property name
            p.nextToken(); // the start of the node
            holder.node = p.readValueAs(Node.class);
            p.nextToken(); // the end of the holder
            return holder;
        }
    }
}
