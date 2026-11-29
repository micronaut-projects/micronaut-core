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
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        // an element deeper than allowed is still refused
        assertThrows(Exception.class, () -> readPiecewise(mapper, "[[[[1]]]]", Object.class));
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
        JsonMessageHandler<T> handler = new JsonMessageHandler<>(mapper);
        List<T> values = new ArrayList<>();
        try (PieceReader<T> reader = handler.openPieceReader(Argument.of(elementType), null, null, Long.MAX_VALUE)) {
            reader.read(ReadBufferFactory.getJdkFactory().adapt(json.getBytes(StandardCharsets.UTF_8)));
            reader.complete();
            T value;
            while ((value = reader.poll()) != null) {
                values.add(value);
            }
        }
        return values;
    }
}
