package io.micronaut.jackson.databind;

import io.micronaut.core.type.Argument;
import io.micronaut.jackson.codec.JacksonFeatures;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.tree.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks that each restriction of the strict read options holds for every input it claims to
 * reject, whatever the original mapper allows.
 */
class JsonReadOptionsStrictnessTest {

    /**
     * An input that only parses with the given feature. The switch has no default branch, so a
     * syntax extension added by a later Jackson version fails to compile here until it is
     * covered.
     */
    private static String extensionInput(JsonReadFeature feature) {
        return switch (feature) {
            case ALLOW_JAVA_COMMENTS -> "/* comment */ [1]";
            case ALLOW_YAML_COMMENTS -> "# comment\n[1]";
            case ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER -> "[\"\\q\"]";
            case ALLOW_SINGLE_QUOTES -> "['a']";
            case ALLOW_RS_CONTROL_CHAR -> (char) 0x1E + "[1]";
            case ALLOW_UNESCAPED_CONTROL_CHARS -> "[\"a" + (char) 0x09 + "b\"]";
            case ALLOW_UNQUOTED_PROPERTY_NAMES -> "{a:1}";
            case ALLOW_HEXADECIMAL_NUMBERS -> "[0x1F]";
            case ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS -> "[.5]";
            case ALLOW_LEADING_PLUS_SIGN_FOR_NUMBERS -> "[+1]";
            case ALLOW_LEADING_ZEROS_FOR_NUMBERS -> "[01]";
            case ALLOW_NON_NUMERIC_NUMBERS -> "[NaN]";
            case ALLOW_TRAILING_DECIMAL_POINT_FOR_NUMBERS -> "[1.]";
            case ALLOW_MISSING_VALUES -> "[1,,2]";
            case ALLOW_TRAILING_COMMA -> "[1,]";
        };
    }

    @ParameterizedTest
    @EnumSource(JsonReadFeature.class)
    void strictSyntaxDisablesEverySyntaxExtension(JsonReadFeature feature) throws IOException {
        String json = extensionInput(feature);
        JsonMapper onFactory = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(
            JsonFactory.builder().enable(feature).build()).build());
        JsonMapper onMapper = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().enable(feature).build());
        for (JsonMapper original : List.of(onFactory, onMapper)) {
            // the input exercises the feature: the original mapper reads it
            original.readValue(json, Object.class);
            JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withStrictSyntax(true));
            assertThrows(JsonSyntaxException.class, () -> strict.readValue(json, Object.class));
        }
    }

    static Stream<Arguments> scalarTargets() {
        List<String> integerRejected = List.of("\"1\"", "true", "1.5", "\"\"");
        List<String> floatRejected = List.of("\"1.5\"", "true", "\"\"");
        List<String> booleanRejected = List.of("\"true\"", "1", "1.5", "\"\"");
        List<String> textRejected = List.of("1", "1.5", "true");
        Stream<Arguments> integers = Stream.of(byte.class, Byte.class, short.class, Short.class, int.class, Integer.class,
                long.class, Long.class, BigInteger.class, AtomicInteger.class, AtomicLong.class)
            .map(type -> Arguments.of(type, "\"1\"", integerRejected));
        Stream<Arguments> floats = Stream.of(float.class, Float.class, double.class, Double.class, BigDecimal.class, Number.class)
            .map(type -> Arguments.of(type, "\"1.5\"", floatRejected));
        Stream<Arguments> booleans = Stream.of(boolean.class, Boolean.class, AtomicBoolean.class)
            .map(type -> Arguments.of(type, "\"true\"", booleanRejected));
        Stream<Arguments> texts = Stream.of(String.class, CharSequence.class, StringBuilder.class, StringBuffer.class,
                char.class, Character.class)
            .map(type -> Arguments.of(type, "1", textRejected));
        return Stream.of(integers, floats, booleans, texts).flatMap(s -> s);
    }

    @ParameterizedTest
    @MethodSource("scalarTargets")
    void strictCoercionOverridesClassRulesOfTheMapper(Class<?> type, String converted, List<String> rejected) {
        var builder = tools.jackson.databind.json.JsonMapper.builder();
        for (CoercionInputShape shape : List.of(CoercionInputShape.Integer, CoercionInputShape.Float,
            CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString)) {
            builder.withCoercionConfig(type, config -> config.setCoercion(shape, CoercionAction.TryConvert));
        }
        JsonMapper original = new JacksonDatabindMapper(builder.build());
        assertDoesNotThrow(() -> original.readValue(converted, type));
        for (JsonMapper mapper : List.of(original, new JacksonDatabindMapper())) {
            JsonMapper strict = mapper.cloneWithReadOptions(JsonReadOptions.strict(8));
            for (String json : rejected) {
                assertThrows(MismatchedInputException.class, () -> strict.readValue(json, type), json);
            }
        }
    }

    @Test
    void strictCoercionKeepsRejectionsTheMapperAlreadyMakes() throws IOException {
        // every input shape fails by default, so the copy needs no rule of its own
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfigDefaults(config -> {
                for (CoercionInputShape shape : CoercionInputShape.values()) {
                    config.setCoercion(shape, CoercionAction.Fail);
                }
            })
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", String.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"1\"", Integer.class));
        assertEquals("a", strict.readValue("\"a\"", String.class));
        assertEquals(1, strict.readValue("1", Integer.class));
    }

    @Test
    void strictCoercionRejectsNumbersForCharactersWhenTheMapperAllowsIntegers() throws IOException {
        // Jackson looks up the coercion of a number into a char with the Integer logical type
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfig(LogicalType.Integer, config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.TryConvert))
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(JsonReadOptions.CoercionMode.STRICT));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("65", Character.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("65", char.class));
        assertEquals('A', strict.readValue("\"A\"", Character.class));
        assertEquals('A', original.readValue("65", Character.class));
    }

    @Test
    void strictCoercionDoesNotUnwrapSingleValueArrays() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[1]", Integer.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[1]", long.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[{}]", Numbers.class));
        assertEquals(1, original.readValue("[1]", Integer.class));
        assertEquals(1L, original.readValue("[1]", long.class));
        assertEquals(0, original.readValue("[{}]", Numbers.class).count);
    }

    @Test
    void strictCoercionAppliesInsideObjectsAndContainers() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (String json : List.of("{\"count\":\"1\"}", "{\"byName\":{\"a\":\"1\"}}", "{\"values\":[\"1\"]}")) {
            assertThrows(MismatchedInputException.class, () -> strict.readValue(json, Numbers.class), json);
            assertDoesNotThrow(() -> original.readValue(json, Numbers.class), json);
        }
        Numbers numbers = strict.readValue("{\"count\":1,\"byName\":{\"a\":2},\"values\":[3]}", Numbers.class);
        assertEquals(1, numbers.count);
        assertEquals(Map.of("a", 2), numbers.byName);
        assertEquals(List.of(3), numbers.values);
    }

    static final class Numbers {
        public int count;
        public Map<String, Integer> byName;
        public List<Integer> values;
    }

    @Test
    void mappersDerivedFromAStrictMapperKeepItsOptions() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        JsonMapper withFeatures = strict.cloneWithFeatures(new JacksonFeatures());
        assertThrows(MismatchedInputException.class, () -> withFeatures.readValue("1", String.class));
        assertThrows(MismatchedInputException.class, () -> withFeatures.readValue("[1] [2]", Object.class));
        assertThrows(JsonSyntaxException.class, () -> withFeatures.readValue("[1,]", Object.class));

        // a feature enabled afterwards relaxes the copy, as documented
        JsonMapper relaxed = strict.cloneWithFeatures(new JacksonFeatures()
            .addFeature(DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS, true));
        assertEquals(1, relaxed.readValue("[1]", Integer.class));
    }

    @Test
    void updatingFromATreeAppliesStrictCoercion() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        Numbers numbers = new Numbers();
        assertThrows(MismatchedInputException.class,
            () -> strict.updateValueFromTree(numbers, JsonNode.createObjectNode(Map.of("count", JsonNode.createStringNode("1")))));
        strict.updateValueFromTree(numbers, JsonNode.createObjectNode(Map.of("count", JsonNode.createNumberNode(2))));
        assertEquals(2, numbers.count);
    }

    /**
     * Inputs that strict read options accept on purpose or are not designed to check. A change
     * here is a change of the documented behaviour.
     */
    @Test
    void documentedLimitsOfStrictReads() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        // date and time types keep their numeric timestamp formats, quoted or not
        assertEquals(Instant.ofEpochSecond(1), strict.readValue("1", Instant.class));
        assertEquals(Instant.ofEpochSecond(1), strict.readValue("\"1\"", Instant.class));
        // integers convert to floating-point types
        assertEquals(1.0, strict.readValue("1", Double.class));
        // duplicate member names are not rejected: the last value wins
        assertEquals(Map.of("a", 2), strict.readValue("{\"a\":1,\"a\":2}", Argument.mapOf(String.class, Integer.class)));
    }
}
