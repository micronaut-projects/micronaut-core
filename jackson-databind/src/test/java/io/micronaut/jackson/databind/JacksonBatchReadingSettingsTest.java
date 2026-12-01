package io.micronaut.jackson.databind;

import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.http.body.PieceReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.JsonValueBatchReader;
import io.micronaut.json.body.JsonMessageHandler;
import io.micronaut.json.body.JsonStreamMessageHandler;
import org.junit.jupiter.api.Test;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.io.IOContext;
import tools.jackson.core.io.InputDecorator;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The elements of a JSON array read piecewise, and the values of a JSON stream read whole, are
 * what reading them one by one gives, whatever the settings of the parser: they are only read in
 * one batch when the settings allow it.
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
        assertEquals(List.of(1, 2, 3, 4, 5), readStreamWhole(mapper, "1 2 3 4 5", Integer.class));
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
        // in one batch, and with each element framed on its own, of an array and of a JSON stream
        for (List<String> pieces : List.of(List.of("[{\"v\":1},?]"), List.of("[{\"v\":1},", "?]"), List.of("{\"v\":1} ?\n"), List.of("{\"v\":1} ", "?"))) {
            Counted.CALLS.set(0);
            Argument<Counted> type = Argument.of(Counted.class);
            boolean array = pieces.get(0).startsWith("[");
            try (PieceReader<Counted> reader = array
                ? new JsonMessageHandler<Counted>(mapper).openPieceReader(type, null, null, Long.MAX_VALUE)
                : new JsonStreamMessageHandler<Counted>(mapper).openPieceReader(type, null, null, Long.MAX_VALUE)) {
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
            try (JsonValueBatchReader<String> reader = mapper.createBatchReader(bytes, 0, bytes.length, arrayElements, false, Argument.STRING)) {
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
        assertThrows(UnsupportedOperationException.class, () -> mapper.createBatchReader(bytes, 0, bytes.length, true, false, Argument.of(Integer.class)));
        assertThrows(UnsupportedOperationException.class, () -> mapper.createBatchReader(bytes, 0, bytes.length, false, false, Argument.of(Integer.class)));
    }

    @Test
    void aDocumentLengthLimitAppliesToEachElement() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxDocumentLength(4).build());
        assertFalse(mapper.supportsBatchReading());
        assertEquals(List.of(100, 200, 300), readPiecewise(mapper, "[100,200,300]", Integer.class));
        assertEquals(List.of(100, 200, 300), readStreamWhole(mapper, "100 200 300", Integer.class));
    }

    @Test
    void anElementHasTheNestingDepthItHasOnItsOwn() throws IOException {
        JacksonDatabindMapper mapper = mapper(StreamReadConstraints.builder().maxNestingDepth(2).build());
        assertTrue(mapper.supportsBatchReading());
        // each element is two levels deep, as deep as allowed; the array around them is a third
        assertEquals(List.of(List.of(List.of(1)), List.of(List.of(2))), readPiecewise(mapper, "[[[1]],[[2]]]", Object.class));
        byte[] array = "[[[1]],[[2]]]".getBytes(StandardCharsets.UTF_8);
        for (boolean enclosed : new boolean[] {false, true}) {
            List<Object> values = new ArrayList<>();
            try (JsonValueBatchReader<Object> reader = mapper.createBatchReader(array, 1, array.length - 2, true, enclosed, Argument.OBJECT_ARGUMENT)) {
                while (reader.hasNext()) {
                    values.add(reader.next());
                }
            }
            assertEquals(List.of(List.of(List.of(1)), List.of(List.of(2))), values, "enclosed: " + enclosed);
        }
        // an element deeper than allowed is still refused, also in a batch with another element
        assertThrows(Exception.class, () -> readPiecewise(mapper, "[[[[1]]]]", Object.class));
        assertThrows(Exception.class, () -> readPiecewise(mapper, "[[[1]],[[[2]]]]", Object.class));
        byte[] deeper = "[[[1]],[[[2]]]]".getBytes(StandardCharsets.UTF_8);
        for (boolean enclosed : new boolean[] {false, true}) {
            try (JsonValueBatchReader<Object> reader = mapper.createBatchReader(deeper, 1, deeper.length - 2, true, enclosed, Argument.OBJECT_ARGUMENT)) {
                assertTrue(reader.hasNext());
                assertEquals(List.of(List.of(1)), reader.next());
                assertThrows(Exception.class, () -> {
                    reader.hasNext();
                    reader.next();
                }, "enclosed: " + enclosed);
            }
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
        assertEquals(streamOutcome(mapper, "'hello ", "world' 'x'"), streamOutcome(mapper, "'hello world' 'x'"));
        // the stream is split at the space in the string, read in one buffer too
        assertFailed(streamOutcome(mapper, "'hello world' 'x'"));
        assertFailed(wholeStreamOutcome(mapper, "'hello world' 'x'"));
    }

    @Test
    void aStreamReadWholeGivesTheMapperTheRangeOfItsValuesOnly() {
        List<int[]> ranges = new ArrayList<>();
        JsonMapper delegate = new JacksonDatabindMapper();
        JsonMapper bounded = (JsonMapper) Proxy.newProxyInstance(JsonMapper.class.getClassLoader(), new Class<?>[] {JsonMapper.class}, (proxy, method, args) -> {
            if (method.getName().equals("createBatchReader")) {
                // the offset is at the first value, the length through the end of the last
                byte[] bytes = (byte[]) args[0];
                int offset = (int) args[1];
                int length = (int) args[2];
                ranges.add(new int[] {offset, length});
                assertTrue(length > 0, "an empty range");
                assertFalse(Character.isWhitespace(bytes[offset]), "the range starts with whitespace");
                assertFalse(Character.isWhitespace(bytes[offset + length - 1]), "the range ends with whitespace");
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        assertEquals(List.of(1, 2), readStreamWhole(bounded, " 1 2\n", Integer.class));
        assertEquals(1, ranges.size());
        assertEquals(List.of(), readStreamWhole(bounded, " \r\n\t", Integer.class));
        assertEquals(1, ranges.size(), "the mapper was asked to read a stream of whitespace only");
    }

    @Test
    void aTopLevelKeywordNeedsWhitespaceBeforeTheNextValueOfAStream() {
        keywordsNeedWhitespace(new JacksonDatabindMapper());
    }

    @Test
    void aTopLevelKeywordNeedsWhitespaceAlsoWhenTheParserDecodesTheBytesToCharacters() throws IOException {
        // without canonicalized property names, Jackson reads bytes through a parser of
        // characters, which has no byte offsets
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(JsonFactory.builder()
            .disable(TokenStreamFactory.Feature.CANONICALIZE_PROPERTY_NAMES)
            .build()).build());
        assertEquals(List.of(true, false, true), readStreamWhole(mapper, "true false\ntrue", Boolean.class));
        keywordsNeedWhitespace(mapper);
    }

    private static void keywordsNeedWhitespace(JacksonDatabindMapper mapper) {
        assertTrue(mapper.supportsBatchReading());
        // scalars are coerced to strings
        assertEquals(List.of("true", "x", "false", "y"), wholeStreamOutcome(mapper, "true \"x\"\nfalse \"y\""));
        assertEquals(List.of("true", "x", "false", "y"), streamOutcome(mapper, "true \"x\"\nfalse \"y\""));
        for (String json : List.of("true\"false\"", "\"a\" false\"x\"", "true{}", "false[]")) {
            assertFailed(streamOutcome(mapper, json));
            assertFailed(wholeStreamOutcome(mapper, json));
        }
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
    void aStreamPaddedBeforeInputThatIsNotUtf8IsRefusedAlsoWhenItIsReadWhole() {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().build());
        assertTrue(mapper.supportsBatchReading());
        // the whitespace passes the check of the first bytes, and a parser given the range from the
        // first value would take the input as UTF-16
        byte[] utf16 = "1 2".getBytes(StandardCharsets.UTF_16LE);
        byte[] json = new byte[4 + utf16.length];
        java.util.Arrays.fill(json, 0, 4, (byte) ' ');
        System.arraycopy(utf16, 0, json, 4, utf16.length);
        JsonStreamMessageHandler<Object> handler = new JsonStreamMessageHandler<>(mapper);
        CodecException whole = assertThrows(CodecException.class, () -> handler.read((Argument<Object>) (Argument<?>) Argument.listOf(Integer.class), null, null, ByteArrayBufferFactory.INSTANCE.wrap(json)));
        assertTrue(whole.getMessage().contains("Input must be legal UTF-8 JSON"), whole.getMessage());
        assertThrows(Exception.class, () -> {
            try (PieceReader<Integer> reader = new JsonStreamMessageHandler<Integer>(mapper).openPieceReader(Argument.of(Integer.class), null, null, Long.MAX_VALUE)) {
                reader.read(ReadBufferFactory.getJdkFactory().adapt(json));
                reader.complete();
                while (reader.poll() != null) {
                    // drain
                }
            }
        });
    }

    @Test
    void aNulAtTheStartOfALaterElementIsRefusedWhenStringsMayHoldControlCharacters() {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .build());
        assertFalse(mapper.supportsBatchReading());
        JsonSyntaxException e = assertThrows(JsonSyntaxException.class, () -> readPiecewise(mapper, "[\"a\",\"\u0000b\"]", String.class));
        assertTrue(e.getMessage().contains("Input must be legal UTF-8 JSON"), e.getMessage());
        CodecException whole = assertThrows(CodecException.class, () -> readStreamWhole(mapper, "\"a\" \"\u0000b\"", String.class));
        assertTrue(whole.getMessage().contains("Input must be legal UTF-8 JSON"), whole.getMessage());
    }

    @Test
    void aMapperSpecializedTwiceReadsWithItsReader() throws IOException {
        JacksonDatabindMapper mapper = new JacksonDatabindMapper();
        Argument<Integer> type = Argument.of(Integer.class);
        JsonMapper twice = mapper.createSpecific(type).createSpecific(type);
        assertEquals(42, twice.readValue("42".getBytes(StandardCharsets.UTF_8), type));
        assertEquals(List.of(1, 2), readPiecewise(twice, "[1,2]", Integer.class));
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

    /**
     * @return The strings of a JSON stream read piecewise from the given pieces, or the failure
     */
    private static Object streamOutcome(JsonMapper mapper, String... pieces) {
        List<String> values = new ArrayList<>();
        try (PieceReader<String> reader = new JsonStreamMessageHandler<String>(mapper).openPieceReader(Argument.STRING, null, null, Long.MAX_VALUE)) {
            for (String piece : pieces) {
                reader.read(ReadBufferFactory.getJdkFactory().adapt(piece.getBytes(StandardCharsets.UTF_8)));
                String value;
                while ((value = reader.poll()) != null) {
                    values.add(value);
                }
            }
            reader.complete();
            String value;
            while ((value = reader.poll()) != null) {
                values.add(value);
            }
        } catch (Exception e) {
            String message = String.valueOf(e.getMessage());
            return e.getClass().getName() + ": " + message.lines().findFirst().orElse(message);
        }
        return values;
    }

    /**
     * @return The strings of a JSON stream read in one buffer, or the failure
     */
    private static Object wholeStreamOutcome(JsonMapper mapper, String json) {
        try {
            return readStreamWhole(mapper, json, String.class);
        } catch (Exception e) {
            String message = String.valueOf(e.getMessage());
            return e.getClass().getName() + ": " + message.lines().findFirst().orElse(message);
        }
    }

    private static void assertFailed(Object outcome) {
        assertInstanceOf(String.class, outcome, () -> "expected a failure, read " + outcome);
    }

    private static JacksonDatabindMapper mapper(StreamReadConstraints constraints) {
        return new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(constraints)
            .build()).build());
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> readStreamWhole(JsonMapper mapper, String json, Class<T> elementType) {
        JsonStreamMessageHandler<Object> handler = new JsonStreamMessageHandler<>(mapper);
        return (List<T>) handler.read((Argument<Object>) (Argument<?>) Argument.listOf(elementType), null, null, ByteArrayBufferFactory.INSTANCE.wrap(json.getBytes(StandardCharsets.UTF_8)));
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
