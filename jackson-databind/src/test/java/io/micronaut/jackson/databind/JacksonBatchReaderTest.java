package io.micronaut.jackson.databind;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonRootName;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.JsonValueBatchReader;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A batch reader decodes each value of a batch as it would decode the value on its own.
 */
class JacksonBatchReaderTest {

    private static final JacksonDatabindMapper MAPPER = new JacksonDatabindMapper(JsonMapper.builder().build());

    @Test
    void aStreamWhoseFirstValueIsAnArrayReadsTheArrayAsOneValue() throws IOException {
        List<List<Integer>> values = readAll(MAPPER, " [1,2]\n[3]  [] ", false, Argument.listOf(Integer.class));
        assertEquals(List.of(List.of(1, 2), List.of(3), List.of()), values);
    }

    @Test
    void aStreamReadsEveryValueAfterAnArray() throws IOException {
        List<Object> values = readAll(MAPPER, "[1,2]\n3\n{\"a\":4}", false, Argument.OBJECT_ARGUMENT);
        assertEquals(3, values.size());
        assertEquals(List.of(1, 2), values.get(0));
        assertEquals(3, values.get(1));
    }

    @Test
    void enclosedArrayElementsAreReadInPlace() throws IOException {
        byte[] bytes = "x[[1],[2,3]]y".getBytes(StandardCharsets.UTF_8);
        List<List<Integer>> values = new ArrayList<>();
        try (JsonValueBatchReader<List<Integer>> reader = MAPPER.createBatchReader(bytes, 2, 9, true, true, Argument.listOf(Integer.class))) {
            List<Integer> value;
            while ((value = reader.next()) != null) {
                values.add(value);
            }
        }
        assertEquals(List.of(List.of(1), List.of(2, 3)), values);
    }

    @Test
    void theBytesAroundABatchThatIsNotEnclosedAreNotRead() throws IOException {
        // the brackets around the range belong to someone else: they are not read
        byte[] bytes = "[1,2]".getBytes(StandardCharsets.UTF_8);
        assertEquals(List.of(1, 2), readAll(MAPPER, bytes, 1, 3, true, Argument.INT));
        bytes[0] = '{';
        bytes[4] = '5';
        assertEquals(List.of(1, 2), readAll(MAPPER, bytes, 1, 3, true, Argument.INT));
    }

    @Test
    void arrayElementsAreReadOneByOne() throws IOException {
        List<List<Integer>> values = readAll(MAPPER, "[1],[2,3] , []", true, Argument.listOf(Integer.class));
        assertEquals(List.of(List.of(1), List.of(2, 3), List.of()), values);
    }

    @Test
    void aJsonNullIsANullValue() throws IOException {
        byte[] bytes = "1 null 2".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<Integer> reader = MAPPER.createBatchReader(bytes, 0, bytes.length, false, false, Argument.of(Integer.class))) {
            assertEquals(1, reader.next());
            assertNull(reader.next());
            assertEquals(2, reader.next());
            assertNull(reader.next());
        }
    }

    @Test
    void hasNextTellsANullValueFromTheEnd() throws IOException {
        byte[] bytes = "[1] null".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<List<Integer>> reader = MAPPER.createBatchReader(bytes, 0, bytes.length, false, false, Argument.listOf(Integer.class))) {
            assertTrue(reader.hasNext());
            assertTrue(reader.hasNext(), "hasNext does not consume the value");
            assertEquals(List.of(1), reader.next());
            assertTrue(reader.hasNext());
            assertNull(reader.next());
            assertFalse(reader.hasNext());
        }
    }

    @Test
    void anEmptyBatchHasNoValue() throws IOException {
        byte[] bytes = "   ".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<Integer> reader = MAPPER.createBatchReader(bytes, 0, bytes.length, false, false, Argument.of(Integer.class))) {
            assertNull(reader.next());
        }
    }

    @Test
    void theBatchIsTheGivenRangeOfTheArray() throws IOException {
        byte[] bytes = "xx[1] 2yy".getBytes(StandardCharsets.UTF_8);
        assertEquals(List.of(List.of(1), 2), readAll(MAPPER, bytes, 2, 5, false, Argument.OBJECT_ARGUMENT));
    }

    @Test
    void theRootValueOfEachValueIsUnwrapped() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(JsonMapper.builder()
            .enable(DeserializationFeature.UNWRAP_ROOT_VALUE)
            .build());
        List<Book> stream = readAll(mapper, "{\"book\":{\"title\":\"a\"}} {\"book\":{\"title\":\"b\"}}", false, Argument.of(Book.class));
        assertEquals(List.of("a", "b"), stream.stream().map(b -> b.title).toList());
        List<Book> array = readAll(mapper, "{\"book\":{\"title\":\"a\"}},{\"book\":{\"title\":\"b\"}}", true, Argument.of(Book.class));
        assertEquals(List.of("a", "b"), array.stream().map(b -> b.title).toList());
    }

    @Test
    void objectIdsDoNotCarryOverToTheNextValue() throws IOException {
        // each value is serialized on its own, so their ids both start at 1
        List<Node> nodes = readAll(MAPPER, "{\"@id\":1,\"name\":\"a\"},{\"@id\":1,\"name\":\"b\"}", true, Argument.of(Node.class));
        assertEquals(List.of("a", "b"), nodes.stream().map(n -> n.name).toList());
        assertNotSame(nodes.get(0), nodes.get(1));
    }

    @Test
    void trailingTokensDoNotFailABatch() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build());
        assertEquals(List.of(1, 2, 3), readAll(mapper, "1 2 3", false, Argument.INT));
        assertEquals(List.of(1, 2, 3), readAll(mapper, "1,2,3", true, Argument.INT));
    }

    @Test
    void theReaderOfABatchIsCreatedOncePerType() {
        // FAIL_ON_TRAILING_TOKENS is enabled by default in Jackson 3
        JacksonDatabindMapper mapper = new JacksonDatabindMapper();
        Argument<Book> type = Argument.of(Book.class);
        ObjectReader batch = mapper.createBatchObjectReader(type);
        assertFalse(batch.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertSame(batch, mapper.createBatchObjectReader(Argument.of(Book.class)));
        assertTrue(mapper.createReader(type).isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));

        JacksonDatabindMapper specific = (JacksonDatabindMapper) mapper.createSpecific(type);
        assertSame(batch, specific.createBatchObjectReader(type));
        assertSame(specific.createBatchObjectReader(type), specific.createBatchObjectReader(type));
    }

    @Test
    void mappersSpecializedForATypeShareItsBatchReader() {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper();
        Argument<Book> type = Argument.of(Book.class);
        // specialized before the general mapper created the batch reader
        JacksonDatabindMapper first = (JacksonDatabindMapper) mapper.createSpecific(type);
        JacksonDatabindMapper second = (JacksonDatabindMapper) mapper.createSpecific(type);
        ObjectReader batch = first.createBatchObjectReader(type);
        assertSame(batch, second.createBatchObjectReader(type));
        assertSame(batch, mapper.createBatchObjectReader(type));
        assertSame(batch, ((JacksonDatabindMapper) first.createSpecific(type)).createBatchObjectReader(type));
    }

    @Test
    void aSyntaxErrorIsAJsonSyntaxException() throws IOException {
        byte[] bytes = "1 {\"a\": } 3".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<Object> reader = MAPPER.createBatchReader(bytes, 0, bytes.length, false, false, Argument.OBJECT_ARGUMENT)) {
            assertEquals(1, reader.next());
            assertThrows(JsonSyntaxException.class, reader::next);
        }
    }

    private static <T> List<T> readAll(JacksonDatabindMapper mapper, String json, boolean arrayElements, Argument<T> type) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return readAll(mapper, bytes, 0, bytes.length, arrayElements, type);
    }

    private static <T> List<T> readAll(JacksonDatabindMapper mapper, byte[] bytes, int offset, int length, boolean arrayElements, Argument<T> type) throws IOException {
        List<T> values = new ArrayList<>();
        try (JsonValueBatchReader<T> reader = mapper.createBatchReader(bytes, offset, length, arrayElements, false, type)) {
            T value;
            while ((value = reader.next()) != null) {
                values.add(value);
            }
        }
        return values;
    }

    @JsonRootName("book")
    public static class Book {
        public String title;
    }

    @JsonIdentityInfo(generator = ObjectIdGenerators.IntSequenceGenerator.class, property = "@id")
    public static class Node {
        public String name;
    }
}
