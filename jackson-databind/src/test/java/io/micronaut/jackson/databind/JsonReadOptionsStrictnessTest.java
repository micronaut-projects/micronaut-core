package io.micronaut.jackson.databind;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.micronaut.core.type.Argument;
import io.micronaut.jackson.codec.JacksonFeatures;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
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
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.type.LogicalType;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        // Jackson reads empty and blank strings on separate paths
        List<String> integerRejected = List.of("\"1\"", "true", "1.5", "\"\"", "\" \"", "\"\\t\"", "[]");
        List<String> floatRejected = List.of("\"1.5\"", "true", "\"\"", "\" \"", "\"\\t\"", "[]");
        List<String> booleanRejected = List.of("\"true\"", "1", "1.5", "\"\"", "\" \"", "\"\\t\"", "[]");
        List<String> textRejected = List.of("1", "1.5", "true", "[]");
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
            CoercionInputShape.Boolean, CoercionInputShape.String, CoercionInputShape.EmptyString, CoercionInputShape.EmptyArray)) {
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
        // strict rules must not reject the values of the right type that the mapper reads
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

    enum Level {
        LOW, HIGH
    }

    record Settings(@Nullable Boolean enabled, @Nullable Integer maxAge, OptionalInt retries, Optional<Long> expiresAt) {
    }

    @Test
    void blankStringsAreNotNullScalars() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        for (String json : List.of("{\"enabled\":\" \"}", "{\"maxAge\":\"\\t\"}", "{\"retries\":\" \"}", "{\"expiresAt\":\"\\n \"}")) {
            assertThrows(MismatchedInputException.class, () -> strict.readValue(json, Settings.class), json);
        }
        assertEquals(new Settings(true, 1, OptionalInt.of(2), Optional.of(3L)),
            strict.readValue("{\"enabled\":true,\"maxAge\":1,\"retries\":2,\"expiresAt\":3}", Settings.class));
    }

    static Stream<Arguments> classRulesOfTheMapper() {
        return Stream.of(
            Arguments.of(Level.class, Argument.of(Level.class), List.of("0", "\"\"", "[]")),
            Arguments.of(Numbers.class, Argument.of(Numbers.class), List.of("\"\"", "[]")),
            Arguments.of(LinkedHashMap.class, Argument.mapOf(String.class, String.class), List.of("\"\"", "[]")),
            Arguments.of(ArrayList.class, Argument.listOf(String.class), List.of("\"\"")),
            Arguments.of(UUID.class, Argument.of(UUID.class), List.of("\"\"", "\" \"", "[]")),
            Arguments.of(Instant.class, Argument.of(Instant.class), List.of("\"\"", "\" \"", "[]")),
            Arguments.of(OptionalInt.class, Argument.of(OptionalInt.class), List.of("\"1\"", "\"\"")));
    }

    @ParameterizedTest
    @MethodSource("classRulesOfTheMapper")
    void strictCoercionOverridesClassRulesOfTheMapperForEveryType(Class<?> ruleClass, Argument<?> type, List<String> rejected) throws IOException {
        var builder = tools.jackson.databind.json.JsonMapper.builder();
        builder.withCoercionConfig(ruleClass, config -> {
            config.setCoercion(CoercionInputShape.Integer, CoercionAction.TryConvert);
            config.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert);
            config.setCoercion(CoercionInputShape.EmptyString, CoercionAction.AsNull);
            config.setCoercion(CoercionInputShape.EmptyArray, CoercionAction.AsNull);
        });
        JsonMapper original = new JacksonDatabindMapper(builder.build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (String json : rejected) {
            assertDoesNotThrow(() -> original.readValue(json, type), json);
            assertThrows(MismatchedInputException.class, () -> strict.readValue(json, type), json);
        }
    }

    static Stream<Arguments> emptyArraysForScalars() {
        return Stream.of(String.class, Integer.class, Long.class, Boolean.class, Double.class, BigDecimal.class, Level.class,
            UUID.class, URI.class, Locale.class, StringBuilder.class, Instant.class, Date.class, Pattern.class)
            .map(Arguments::of);
    }

    @ParameterizedTest
    @MethodSource("emptyArraysForScalars")
    void emptyArraysAreNotNullScalarsDespiteMapperDefaults(Class<?> type) throws IOException {
        JsonMapper original = emptyValuesAsNull();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(JsonReadOptions.CoercionMode.STRICT));
        assertNull(original.readValue("[]", type));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[]", type));
    }

    static Stream<Arguments> emptyStringsForTextTypes() {
        List<String> emptyAndBlank = List.of("\"\"", "\" \"");
        return Stream.concat(
            Stream.of(UUID.class, Class.class, Currency.class, TimeZone.class, File.class, InetAddress.class,
                Instant.class, Duration.class, LocalDate.class, Date.class).map(type -> Arguments.of(type, emptyAndBlank)),
            // a blank pattern is a pattern
            Stream.of(Arguments.of(Pattern.class, List.of("\"\""))));
    }

    @ParameterizedTest
    @MethodSource("emptyStringsForTextTypes")
    void emptyStringsAreNotNullForTypesReadFromText(Class<?> type, List<String> nullValues) throws IOException {
        for (JsonMapper original : List.of(new JacksonDatabindMapper(), emptyValuesAsNull())) {
            JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(JsonReadOptions.CoercionMode.STRICT));
            for (String json : nullValues) {
                assertNull(original.readValue(json, type), json);
                assertThrows(MismatchedInputException.class, () -> strict.readValue(json, type), json);
            }
        }
    }

    private static JsonMapper emptyValuesAsNull() {
        return new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfigDefaults(c -> c.setCoercion(CoercionInputShape.EmptyString, CoercionAction.AsNull)
                .setCoercion(CoercionInputShape.EmptyArray, CoercionAction.AsNull))
            .build());
    }

    static final class Vectors {
        public double[] doubles;
        public float[] floats;
        @JsonFormat(shape = JsonFormat.Shape.BINARY)
        public double[] packed;
    }

    @Test
    void floatingPointArraysAreBase64OnlyWithABinaryShape() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        // NaN and infinity
        String doubles = "\"f/gAAAAAAAB/8AAAAAAAAA==\"";
        for (String json : List.of("{\"doubles\":" + doubles + "}", "{\"floats\":\"f8AAAD+AAAA=\"}", "{\"doubles\":\"\"}")) {
            assertDoesNotThrow(() -> original.readValue(json, Vectors.class), json);
            assertThrows(MismatchedInputException.class, () -> strict.readValue(json, Vectors.class), json);
        }
        assertThrows(MismatchedInputException.class, () -> strict.readValue(doubles, double[].class));
        Vectors vectors = strict.readValue("{\"doubles\":[1.5],\"floats\":[2.5],\"packed\":" + doubles + "}", Vectors.class);
        assertArrayEquals(new double[] {1.5}, vectors.doubles);
        assertArrayEquals(new float[] {2.5f}, vectors.floats);
        assertArrayEquals(new double[] {Double.NaN, Double.POSITIVE_INFINITY}, vectors.packed);
    }

    @Test
    void enumMapKeysAreNotReadByIndex() throws IOException {
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .enable(EnumFeature.READ_ENUM_KEYS_USING_INDEX)
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        Argument<Map<Level, String>> type = Argument.mapOf(Level.class, String.class);
        assertEquals(Map.of(Level.HIGH, "x"), original.readValue("{\"1\":\"x\"}", type));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("{\"1\":\"x\"}", type));
        assertEquals(Map.of(Level.HIGH, "x"), strict.readValue("{\"HIGH\":\"x\"}", type));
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
        assertThrows(MismatchedInputException.class, () -> withFeatures.readValue("\" \"", Integer.class));

        // a feature enabled afterwards relaxes the copy, as documented
        JsonMapper relaxed = strict.cloneWithFeatures(new JacksonFeatures()
            .addFeature(DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS, true));
        assertEquals(1, relaxed.readValue("[1]", Integer.class));

        // so do the coercion rules of the mapper for a class, as documented
        JsonMapper lenient = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfig(Integer.class, config -> config.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert))
            .build());
        JsonMapper strictLenient = lenient.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strictLenient.readValue("\"1\"", Integer.class));
        JsonMapper derived = strictLenient.cloneWithFeatures(new JacksonFeatures());
        assertEquals(1, derived.readValue("\"1\"", Integer.class));
        // a nesting limit changes nothing else, on a derived mapper or a strict one
        JsonReadOptions depthOnly = JsonReadOptions.DEFAULT.withMaximumNestingDepth(4);
        assertEquals(1, derived.cloneWithReadOptions(depthOnly).readValue("\"1\"", Integer.class));
        assertThrows(MismatchedInputException.class, () -> strictLenient.cloneWithReadOptions(depthOnly).readValue("\"1\"", Integer.class));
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
        // java.time types read an empty array as null on their own
        assertNull(strict.readValue("[]", LocalDate.class));
        // a month reads from its number, quoted or not, unlike other enums
        assertEquals(Month.JANUARY, strict.readValue("1", Month.class));
        assertEquals(Month.JANUARY, strict.readValue("\"1\"", Month.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", DayOfWeek.class));
        // an empty string is an empty URI and the root locale, which are not null
        assertEquals(URI.create(""), strict.readValue("\"\"", URI.class));
        assertEquals(Locale.ROOT, strict.readValue("\"\"", Locale.class));
        assertEquals(" ", strict.readValue("\" \"", Pattern.class).pattern());
    }
}
