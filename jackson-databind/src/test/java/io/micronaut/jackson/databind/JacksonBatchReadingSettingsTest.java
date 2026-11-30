package io.micronaut.jackson.databind;

import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.http.body.PieceReader;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.JsonValueBatchReader;
import io.micronaut.json.body.JsonMessageHandler;
import org.junit.jupiter.api.Test;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.io.IOContext;
import tools.jackson.core.io.InputDecorator;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The elements of a JSON array read piecewise are what reading them one by one gives, whatever
 * the settings of the parser: they are only read in one batch when the settings allow it.
 */
class JacksonBatchReadingSettingsTest {

    @Test
    void theDefaultSettingsReadInBatches() {
        assertTrue(new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().build()).supportsBatchReading());
    }

    @Test
    void aTokenLimitAppliesToEachElement() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxTokenCount(2).build());
        assertFalse(mapper.supportsBatchReading());
        // each element is one token, the array seven
        assertEquals(List.of(1, 2, 3, 4, 5), readPiecewise(mapper, "[1,2,3,4,5]", Integer.class));
    }

    @Test
    void aLimitThatTheNextElementExceedsDoesNotHideTheElementBeforeIt() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxNumberLength(2).build());
        // in one batch, and with each element framed on its own
        for (List<String> pieces : List.of(List.of("[1,123]"), List.of("[1,", "123]"))) {
            try (PieceReader<Integer> reader = new JsonMessageHandler<Integer>(mapper).openPieceReader(Argument.of(Integer.class), null, null, Long.MAX_VALUE)) {
                for (String piece : pieces) {
                    reader.read(ReadBufferFactory.getJdkFactory().adapt(piece.getBytes(StandardCharsets.UTF_8)));
                }
                reader.complete();
                assertEquals(1, reader.poll(), () -> "the first element of " + pieces);
                assertThrows(Exception.class, reader::poll, () -> "returned the number of " + pieces);
            }
        }
    }

    @Test
    void aValueBeforeAMalformedOneIsBoundOnce() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().build());
        // in one batch, and with each element framed on its own
        for (List<String> pieces : List.of(List.of("[{\"v\":1},?]"), List.of("[{\"v\":1},", "?]"))) {
            Counted.CALLS.set(0);
            try (PieceReader<Counted> reader = new JsonMessageHandler<Counted>(mapper).openPieceReader(Argument.of(Counted.class), null, null, Long.MAX_VALUE)) {
                for (String piece : pieces) {
                    reader.read(ReadBufferFactory.getJdkFactory().adapt(piece.getBytes(StandardCharsets.UTF_8)));
                }
                reader.complete();
                Counted first = reader.poll();
                assertEquals(1, first == null ? null : first.v(), () -> "the first element of " + pieces);
                assertEquals(1, Counted.CALLS.get(), () -> "bound the first element of " + pieces + " again");
                assertThrows(Exception.class, reader::poll, () -> "returned the malformed element of " + pieces);
                assertEquals(1, Counted.CALLS.get(), () -> "bound the first element of " + pieces + " again");
            }
        }
    }

    @Test
    void skippingAStringDecodesIt() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().build());
        byte[] bytes = "\"a\\x\"".getBytes(StandardCharsets.UTF_8);
        // the elements of an array, and a JSON stream
        for (boolean arrayElements : new boolean[] {true, false}) {
            try (JsonValueBatchReader<String> reader = mapper.createBatchReader(bytes, 0, bytes.length, arrayElements, Argument.STRING)) {
                assertThrows(JsonSyntaxException.class, reader::skip, () -> "skipped a malformed escape, array elements: " + arrayElements);
            }
        }
    }

    @Test
    void theValueBeforeAMalformedOneIsReadOnceByTheBatchReader() throws IOException {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        JsonMapper mapper = countingReads(new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().build()), reads);
        assertTrue(mapper.supportsBatchReading());
        // in one batch: the value is checked again on its own, by skipping it
        try (PieceReader<Integer> reader = new JsonMessageHandler<Integer>(mapper).openPieceReader(Argument.of(Integer.class), null, null, Long.MAX_VALUE)) {
            reader.read(ReadBufferFactory.getJdkFactory().adapt("[1,?]".getBytes(StandardCharsets.UTF_8)));
            reader.complete();
            assertEquals(1, reader.poll());
            assertEquals(1, reads.get(), "the first element was read again");
            assertThrows(Exception.class, reader::poll);
            assertEquals(1, reads.get(), "the first element was read again");
        }
    }

    @Test
    void aBatchReaderHasNoSkipThatFallsBackToReading() throws NoSuchMethodException {
        // a default could only skip a value by reading it with next(), which binds it
        assertFalse(JsonValueBatchReader.class.getMethod("skip").isDefault());
    }

    /**
     * @return A mapper that counts the values its batch readers read, also once specialized
     */
    private static JsonMapper countingReads(JsonMapper delegate, java.util.concurrent.atomic.AtomicInteger reads) {
        return (JsonMapper) java.lang.reflect.Proxy.newProxyInstance(JsonMapper.class.getClassLoader(), new Class<?>[] {JsonMapper.class}, (proxy, method, args) -> {
            Object result;
            try {
                result = method.invoke(delegate, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
            if (method.getName().equals("createSpecific")) {
                return countingReads((JsonMapper) result, reads);
            }
            if (method.getName().equals("createBatchReader")) {
                JsonValueBatchReader<?> batch = (JsonValueBatchReader<?>) result;
                return new JsonValueBatchReader<Object>() {
                    @Override
                    public boolean hasNext() throws IOException {
                        return batch.hasNext();
                    }

                    @Override
                    public Object next() throws IOException {
                        reads.incrementAndGet();
                        return batch.next();
                    }

                    @Override
                    public void skip() throws IOException {
                        batch.skip();
                    }

                    @Override
                    public void close() {
                        batch.close();
                    }
                };
            }
            return result;
        });
    }

    @Test
    void aMapperThatDoesNotReadInBatchesRefusesToCreateABatchReader() {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxTokenCount(2).build());
        assertFalse(mapper.supportsBatchReading());
        byte[] bytes = "1,2".getBytes(StandardCharsets.UTF_8);
        assertThrows(UnsupportedOperationException.class, () -> mapper.createBatchReader(bytes, 0, bytes.length, true, Argument.of(Integer.class)));
        assertThrows(UnsupportedOperationException.class, () -> mapper.createBatchReader(bytes, 0, bytes.length, false, Argument.of(Integer.class)));
    }

    @Test
    void aDocumentLengthLimitAppliesToEachElement() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxDocumentLength(4).build());
        assertFalse(mapper.supportsBatchReading());
        assertEquals(List.of(100, 200, 300), readPiecewise(mapper, "[100,200,300]", Integer.class));
    }

    @Test
    void anElementHasTheNestingDepthItHasOnItsOwn() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxNestingDepth(2).build());
        assertTrue(mapper.supportsBatchReading());
        // each element is two levels deep, as deep as allowed; the array around them is a third
        assertEquals(List.of(List.of(List.of(1)), List.of(List.of(2))), readPiecewise(mapper, "[[[1]],[[2]]]", Object.class));
        byte[] elements = "[[1]],[[2]]".getBytes(StandardCharsets.UTF_8);
        List<Object> values = new ArrayList<>();
        try (JsonValueBatchReader<Object> reader = mapper.createBatchReader(elements, 0, elements.length, true, Argument.OBJECT_ARGUMENT)) {
            while (reader.hasNext()) {
                values.add(reader.next());
            }
        }
        assertEquals(List.of(List.of(List.of(1)), List.of(List.of(2))), values);
        // an element deeper than allowed is still refused, also in a batch with another element
        assertThrows(Exception.class, () -> readPiecewise(mapper, "[[[[1]]]]", Object.class));
        assertThrows(Exception.class, () -> readPiecewise(mapper, "[[[1]],[[[2]]]]", Object.class));
        byte[] deeper = "[[1]],[[[2]]]".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<Object> reader = mapper.createBatchReader(deeper, 0, deeper.length, true, Argument.OBJECT_ARGUMENT)) {
            assertTrue(reader.hasNext());
            assertEquals(List.of(List.of(1)), reader.next());
            assertThrows(Exception.class, () -> {
                reader.hasNext();
                reader.next();
            });
        }
    }

    @Test
    void singleQuotedStringsAreReadTheSameInOnePieceAndSplit() {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .build());
        assertFalse(mapper.supportsBatchReading());
        // the elements are split by standard JSON, which does not know single quotes: a parser of
        // the whole piece would read one string where the elements are two, and then a null
        assertEquals(outcome(mapper, "['a,", "b','c']"), outcome(mapper, "['a,b','c']"));
    }

    @Test
    void anInputDecoratorDecoratesEachElement() throws IOException {
        InputDecorator inArray = new InputDecorator() {
            @Override
            public InputStream decorate(IOContext ctxt, InputStream in) {
                return new SequenceInputStream(Collections.enumeration(List.of(
                    new ByteArrayInputStream(new byte[] {'['}), in, new ByteArrayInputStream(new byte[] {']'}))));
            }

            @Override
            public InputStream decorate(IOContext ctxt, byte[] src, int offset, int length) {
                return decorate(ctxt, new ByteArrayInputStream(src, offset, length));
            }

            @Override
            public Reader decorate(IOContext ctxt, Reader r) {
                throw new UnsupportedOperationException();
            }
        };
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(JsonFactory.builder()
            .inputDecorator(inArray)
            .build()).build());
        assertFalse(mapper.supportsBatchReading());
        assertEquals(List.of(List.of(1), List.of(2)), readPiecewise(mapper, "[1,2]", Object.class));
    }

    @Test
    void aNulAtTheStartOfALaterElementIsRefusedWhenStringsMayHoldControlCharacters() {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .build());
        assertFalse(mapper.supportsBatchReading());
        JsonSyntaxException e = assertThrows(JsonSyntaxException.class, () -> readPiecewise(mapper, "[\"a\",\"\u0000b\"]", String.class));
        assertTrue(e.getMessage().contains("Input must be legal UTF-8 JSON"), e.getMessage());
    }

    @Test
    void aMapperSpecializedTwiceReadsWithItsReader() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper();
        Argument<Integer> type = Argument.of(Integer.class);
        JsonMapper twice = mapper.createSpecific(type).createSpecific(type);
        assertEquals(42, twice.readValue("42".getBytes(StandardCharsets.UTF_8), type));
        assertEquals(List.of(1, 2), readPiecewise(twice, "[1,2]", Integer.class));
    }

    @Test
    void hasNextTellsANullValueFromTheEnd() throws IOException {
        byte[] bytes = "1 null 2".getBytes(StandardCharsets.UTF_8);
        try (JsonValueBatchReader<Integer> reader = new JacksonDatabindMapper().createBatchReader(bytes, 0, bytes.length, false, Argument.of(Integer.class))) {
            assertTrue(reader.hasNext());
            assertEquals(1, reader.next());
            assertTrue(reader.hasNext());
            assertTrue(reader.hasNext(), "hasNext does not consume the value");
            assertNull(reader.next());
            assertTrue(reader.hasNext());
            assertEquals(2, reader.next());
            assertFalse(reader.hasNext());
            assertNull(reader.next());
        }
    }

    /**
     * @return The strings of a JSON array read piecewise from the given pieces, or the failure
     */
    /**
     * Counts its bindings.
     */
    record Counted(int v) {
        static final java.util.concurrent.atomic.AtomicInteger CALLS = new java.util.concurrent.atomic.AtomicInteger();

        Counted {
            CALLS.incrementAndGet();
        }
    }

    private static Object outcome(JsonMapper mapper, String... pieces) {
        try {
            return readPiecewise(mapper, String.class, pieces);
        } catch (Exception e) {
            String message = String.valueOf(e.getMessage());
            return e.getClass().getName() + ": " + message.lines().findFirst().orElse(message);
        }
    }

    private static JacksonDatabindMapper mapper(StreamReadConstraints constraints) {
        return new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(constraints)
            .build()).build());
    }

    private static <T> List<T> readPiecewise(JsonMapper mapper, String json, Class<T> elementType) throws IOException {
        return readPiecewise(mapper, elementType, json);
    }

    private static <T> List<T> readPiecewise(JsonMapper mapper, Class<T> elementType, String... pieces) throws IOException {
        JsonMessageHandler<T> handler = new JsonMessageHandler<>(mapper);
        List<T> values = new ArrayList<>();
        try (PieceReader<T> reader = handler.openPieceReader(Argument.of(elementType), null, null, Long.MAX_VALUE)) {
            for (String piece : pieces) {
                reader.read(ReadBufferFactory.getJdkFactory().adapt(piece.getBytes(StandardCharsets.UTF_8)));
                T value;
                while ((value = reader.poll()) != null) {
                    values.add(value);
                }
            }
            reader.complete();
            T value;
            while ((value = reader.poll()) != null) {
                values.add(value);
            }
        }
        return values;
    }
}
