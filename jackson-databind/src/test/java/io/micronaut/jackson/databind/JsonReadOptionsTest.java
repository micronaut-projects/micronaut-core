package io.micronaut.jackson.databind;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import io.micronaut.json.JsonReadOptions.CoercionMode;
import io.micronaut.json.JsonSyntaxException;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonReadOptionsTest {

    @Test
    void preservesTighterFactoryLimit() throws IOException {
        JsonFactory factory = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(1).build())
            .build();
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(factory).build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertEquals(List.of(1), strict.readValue("[1]", Object.class));
        assertThrows(StreamConstraintsException.class, () -> strict.readValue("[[]]", Object.class));
    }

    @Test
    void countsOpenContainersAndPreservesTighterLimits() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper limited = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withMaximumNestingDepth(2));
        JsonMapper strict = limited.cloneWithReadOptions(JsonReadOptions.strict(64));
        for (JsonMapper mapper : List.of(limited, strict)) {
            assertEquals(Map.of("a", List.of("b")), mapper.readValue("{\"a\":[\"b\"]}", Object.class));
            assertThrows(StreamConstraintsException.class, () -> mapper.readValue("{\"a\":[{}]}", Object.class));
        }
        assertEquals(Map.of("a", List.of(Map.of())), original.readValue("{\"a\":[{}]}", Object.class));
    }

    @Test
    void disablesExtensionsEnabledOnTheFactoryOrMapper() throws IOException {
        JsonFactory factory = JsonFactory.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(factory)
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withStrictSyntax(true));
        for (String json : List.of("[/* comment */1]", "[1,]")) {
            assertThrows(JsonSyntaxException.class, () -> strict.readValue(json, Object.class));
            assertEquals(List.of(1), original.readValue(json, Object.class));
        }
        assertEquals(List.of(1), strict.readValue("[1]", Object.class));
    }

    @Test
    void requiresOneRootValueWithoutChangingOtherSettings() throws IOException {
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
            .build());
        JsonMapper single = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withFailOnTrailingTokens(true));
        assertThrows(MismatchedInputException.class, () -> single.readValue("1 2", Integer.class));
        assertThrows(MismatchedInputException.class, () -> single.readValue("{} {}", Object.class));
        assertThrows(JsonSyntaxException.class, () -> single.readValue("{} trailing", Object.class));
        assertEquals(Map.of(), single.readValue("{} \r\n", Object.class));
        assertEquals(1, single.readValue("1 /* comment */\n", Integer.class));
        assertEquals(1, original.readValue("1 2", Integer.class));
    }

    @Test
    void defaultCoercionModeKeepsMapperRules() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper single = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withFailOnTrailingTokens(true));
        assertEquals("1", single.readValue("[1]", String.class));
        JsonMapper strict = single.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[1]", String.class));
        assertEquals("1", single.readValue("[1]", String.class));
    }

    @Test
    void strictCopyPreservesOriginalArrayCoercions() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(CoercionMode.STRICT));
        Argument<List<String>> strings = Argument.listOf(String.class);
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[\"a\"]", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"a\"", strings));
        assertEquals(List.of("a"), strict.readValue("[\"a\"]", strings));
        assertEquals("a", strict.readValue("\"a\"", String.class));
        assertEquals("a", original.readValue("[\"a\"]", String.class));
        assertEquals(List.of("a"), original.readValue("\"a\"", strings));
    }

    @Test
    void strictReadsPreserveScalarTypes() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        assertEquals("1", strict.readValue("\"1\"", String.class));
        assertEquals(1, strict.readValue("1", Integer.class));
        assertTrue(strict.readValue("true", Boolean.class));
        assertEquals(1.5, strict.readValue("1.5", Double.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("true", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"1\"", Integer.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1.5", Integer.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", Boolean.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"NaN\"", Double.class));
    }

    @Test
    void mutableTextRequiresAStringToken() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (Class<?> type : List.of(StringBuilder.class, StringBuffer.class)) {
            assertThrows(MismatchedInputException.class, () -> strict.readValue("1", type));
            assertThrows(MismatchedInputException.class, () -> strict.readValue("true", type));
            assertEquals("1", strict.readValue("\"1\"", type).toString());
            assertNull(strict.readValue("null", type));
            assertEquals("1", original.readValue("1", type).toString());
        }
    }

    @Test
    void leavesExplicitDeserializersInControl() throws IOException {
        SimpleModule module = new SimpleModule();
        module.addDeserializer(StringBuilder.class, new ValueDeserializer<>() {
            @Override
            public StringBuilder deserialize(JsonParser parser, DeserializationContext context) {
                return new StringBuilder("value=").append(parser.getIntValue());
            }
        });
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().addModule(module).build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertEquals("value=1", strict.readValue("1", StringBuilder.class).toString());
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", StringBuffer.class));
    }

    @Test
    void rejectsQuotedNonFiniteFloatingPointNumbers() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (Class<? extends Number> type : List.of(float.class, Float.class, double.class, Double.class)) {
            for (String json : List.of("\"NaN\"", "\"Infinity\"", "\"-Infinity\"")) {
                assertThrows(MismatchedInputException.class, () -> strict.readValue(json, type));
                assertFalse(Double.isFinite(original.readValue(json, type).doubleValue()));
            }
            assertEquals(1.5, strict.readValue("1.5", type).doubleValue());
            assertEquals(1.0, strict.readValue("1", type).doubleValue());
        }
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[\"NaN\"]", Argument.listOf(Double.class)));
    }

    @Test
    void rejectsQuotedNumbersInPrimitiveArrays() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[\"NaN\"]", double[].class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[\"Infinity\"]", float[].class));
        assertArrayEquals(new double[]{1.5, 2}, strict.readValue("[1.5,2]", double[].class));
        assertArrayEquals(new float[]{1.5f, 2}, strict.readValue("[1.5,2]", float[].class));
    }

    @Test
    void roundTripsExplicitBinaryArrayProperties() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        BinaryVectors vectors = new BinaryVectors();
        vectors.floats = new float[]{1.5f, -2};
        vectors.doubles = new double[]{3.5, 4};
        byte[] json = strict.writeValueAsBytes(vectors);
        Map<String, Object> properties = strict.readValue(json, Argument.mapOf(String.class, Object.class));
        assertTrue(properties.get("floats") instanceof String);
        assertTrue(properties.get("doubles") instanceof String);
        BinaryVectors decoded = strict.readValue(json, BinaryVectors.class);
        assertArrayEquals(vectors.floats, decoded.floats);
        assertArrayEquals(vectors.doubles, decoded.doubles);
    }

    static final class BinaryVectors {
        @JsonFormat(shape = JsonFormat.Shape.BINARY)
        public float[] floats;

        @JsonFormat(shape = JsonFormat.Shape.BINARY)
        public double[] doubles;
    }

    @Test
    void strictCoercionTakesPrecedenceOverMapperRules() throws IOException {
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfig(String.class, c -> c.setCoercion(CoercionInputShape.Integer, CoercionAction.TryConvert))
            .withCoercionConfig(LogicalType.Integer, c -> c.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert))
            .withCoercionConfig(Double.class, c -> c.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert))
            .withCoercionConfigDefaults(c -> c.setCoercion(CoercionInputShape.Integer, CoercionAction.TryConvert))
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"1\"", Integer.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", Boolean.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"1.5\"", Double.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("65", Character.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("true", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1.5", Integer.class));
        assertEquals("1", strict.readValue("\"1\"", String.class));
        assertEquals("1", original.readValue("1", String.class));
        assertEquals(1, original.readValue("\"1\"", Integer.class));
        assertTrue(original.readValue("1", Boolean.class));
        assertEquals(1.5, original.readValue("\"1.5\"", Double.class));
        assertEquals('A', original.readValue("65", Character.class));
    }
}
