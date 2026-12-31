package io.micronaut.jackson.databind;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonMerge;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonValue;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import io.micronaut.json.JsonReadOptions.CoercionMode;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.tree.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;
import tools.jackson.dataformat.xml.XmlMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonReadOptionsTest {

    @Test
    void rejectsNullOptions() {
        JsonMapper specialized = new JacksonDatabindMapper().createSpecific(Argument.STRING);
        JsonMapper xml = new JacksonDatabindMapper(new XmlMapper());
        for (JsonMapper mapper : List.of(new JacksonDatabindMapper(), specialized, xml)) {
            NullPointerException e = assertThrows(NullPointerException.class, () -> mapper.cloneWithReadOptions(null));
            assertEquals("options", e.getMessage());
        }
    }

    @Test
    void rejectsOptionsAfterSpecialization() {
        JacksonDatabindMapper original = new JacksonDatabindMapper();
        for (JsonMapper specialized : List.of(original.createSpecific(Argument.STRING), original.cloneWithViewClass(Object.class))) {
            for (JsonReadOptions options : List.of(JsonReadOptions.strict(8), JsonReadOptions.DEFAULT)) {
                UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
                    () -> specialized.cloneWithReadOptions(options));
                assertEquals("Call cloneWithReadOptions before createSpecific or cloneWithViewClass", e.getMessage());
            }
        }
    }

    @Test
    void specializedMappersKeepReadOptions() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        JsonMapper specialized = strict.createSpecific(Argument.STRING);
        assertEquals("1", specialized.readValue("\"1\"", String.class));
        assertThrows(MismatchedInputException.class, () -> specialized.readValue("1", String.class));
        assertThrows(MismatchedInputException.class, () -> specialized.readValue("\"1\" \"2\"", String.class));
        assertThrows(JsonSyntaxException.class, () -> specialized.readValue("/* comment */ \"1\"", String.class));
    }

    @Test
    void viewMappersKeepReadOptions() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        JacksonDatabindMapper view = (JacksonDatabindMapper) strict.cloneWithViewClass(Object.class);
        // readValue on a view mapper fails without a type, with or without read options, so
        // check the reader it uses
        ObjectReader reader = view.createReader(Argument.STRING).forType(String.class);
        assertEquals("1", reader.readValue("\"1\""));
        assertThrows(MismatchedInputException.class, () -> reader.readValue("1"));
        assertThrows(MismatchedInputException.class, () -> reader.readValue("\"1\" \"2\""));
        assertThrows(StreamReadException.class, () -> reader.readValue("/* comment */ \"1\""));
        assertThrows(StreamConstraintsException.class, () -> reader.forType(Object.class).readValue("[[[[[[[[[1]]]]]]]]]"));
        assertEquals("\"1\"", view.writeValueAsString("1"));
    }

    @Test
    void rejectsMappersWithoutAStandardJsonFactory() {
        JsonFactory customFactory = new JsonFactory() { };
        JsonMapper custom = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder(customFactory).build());
        JsonMapper xml = new JacksonDatabindMapper(new XmlMapper());
        tools.jackson.databind.json.JsonMapper subclass = new tools.jackson.databind.json.JsonMapper() { };
        Map<JsonMapper, String> found = Map.of(
            custom, "tools.jackson.databind.json.JsonMapper with " + customFactory.getClass().getName(),
            xml, "tools.jackson.dataformat.xml.XmlMapper with tools.jackson.dataformat.xml.XmlFactory",
            new JacksonDatabindMapper(subclass), subclass.getClass().getName() + " with tools.jackson.core.json.JsonFactory");
        found.forEach((mapper, classes) -> {
            for (JsonReadOptions options : List.of(JsonReadOptions.strict(8), JsonReadOptions.DEFAULT)) {
                UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
                    () -> mapper.cloneWithReadOptions(options));
                assertEquals("Read options require a Jackson JsonMapper with a standard JsonFactory, found " + classes, e.getMessage());
            }
        });
    }

    @Test
    void defaultOptionsReturnTheSameMapper() {
        JsonMapper original = new JacksonDatabindMapper();
        assertSame(original, original.cloneWithReadOptions(JsonReadOptions.DEFAULT));
        assertNotSame(original, original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withMaximumNestingDepth(64)));
    }

    @Test
    void readsATreeWithStrictOptions() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(2));
        JsonNode document = strict.readValue("{\"a\":[1]}".getBytes(StandardCharsets.UTF_8), JsonNode.class);
        assertTrue(document.isObject());
        assertEquals(1, document.get("a").get(0).getIntValue());
        assertThrows(MismatchedInputException.class, () -> strict.readValue("{} {}".getBytes(StandardCharsets.UTF_8), JsonNode.class));
        assertThrows(JsonSyntaxException.class, () -> strict.readValue("{\"a\":[1,]}".getBytes(StandardCharsets.UTF_8), JsonNode.class));
        assertThrows(StreamConstraintsException.class, () -> strict.readValue("{\"a\":[[1]]}".getBytes(StandardCharsets.UTF_8), JsonNode.class));
    }

    @Test
    void typedReadWithoutACurrentTokenReportsAMismatch() {
        SimpleModule module = new SimpleModule();
        module.addDeserializer(DoubleHolder.class, new ValueDeserializer<>() {
            @Override
            public DoubleHolder deserialize(JsonParser parser, DeserializationContext context) {
                ValueDeserializer<Object> doubles = context.findRootValueDeserializer(context.constructType(Double.class));
                parser.clearCurrentToken();
                return new DoubleHolder(doubles.deserializeWithType(parser, context, null));
            }
        });
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().addModule(module).build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (JsonMapper mapper : List.of(original, strict)) {
            assertThrows(MismatchedInputException.class, () -> mapper.readValue("1.5", DoubleHolder.class));
        }
    }

    record DoubleHolder(Object value) {
    }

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
    void laterReadOptionsKeepStrictCoercion() throws IOException {
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfig(Integer.class, config -> config.setCoercion(CoercionInputShape.String, CoercionAction.TryConvert))
            .build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(CoercionMode.STRICT));
        for (JsonReadOptions later : List.of(
            JsonReadOptions.DEFAULT.withMaximumNestingDepth(8),
            JsonReadOptions.DEFAULT.withFailOnTrailingTokens(true),
            JsonReadOptions.strict(8))) {
            JsonMapper restricted = strict.cloneWithReadOptions(later);
            assertThrows(MismatchedInputException.class, () -> restricted.readValue("\"1\"", Integer.class), later::toString);
            assertThrows(MismatchedInputException.class, () -> restricted.readValue("[1]", String.class), later::toString);
            assertEquals(1, restricted.readValue("1", Integer.class));
        }
        assertEquals(1, original.readValue("\"1\"", Integer.class));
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
    void nullTokensReachTheTextDeserializerUnchanged() {
        SimpleModule module = new SimpleModule();
        module.addDeserializer(TextHolder.class, new ValueDeserializer<>() {
            @Override
            public TextHolder deserialize(JsonParser parser, DeserializationContext context) {
                // call the deserializer on a null token directly, as a container or update path could
                ValueDeserializer<Object> text = context.findRootValueDeserializer(context.constructType(StringBuilder.class));
                parser.nextToken();
                TextHolder holder = new TextHolder(text.deserialize(parser, context));
                parser.nextToken();
                return holder;
            }
        });
        JsonMapper original = new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder().addModule(module).build());
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        for (JsonMapper mapper : List.of(original, strict)) {
            MismatchedInputException e = assertThrows(MismatchedInputException.class, () -> mapper.readValue("[null]", TextHolder.class));
            assertTrue(e.getMessage().contains("java.lang.StringBuilder` from Null value"), e.getMessage());
        }
    }

    record TextHolder(Object value) {
    }

    static Stream<Arguments> typesReadFromText() {
        return Stream.of(
            Arguments.of(URI.class, "https://example.com", URI.create("https://example.com")),
            Arguments.of(Locale.class, "en-GB", Locale.forLanguageTag("en-GB")),
            Arguments.of(File.class, "a", new File("a")),
            Arguments.of(Path.class, "a", Path.of("a")),
            Arguments.of(UUID.class, "6f1c1e4e-3c55-4b52-9a65-0f7a2d1b8c90", UUID.fromString("6f1c1e4e-3c55-4b52-9a65-0f7a2d1b8c90")));
    }

    @ParameterizedTest
    @MethodSource("typesReadFromText")
    void typesReadFromTextRequireAStringToken(Class<?> type, String text, Object value) throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", type));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("true", type));
        assertNull(strict.readValue("null", type));
        assertEquals(value, strict.readValue("\"" + text + "\"", type));
    }

    @Test
    void patternsRequireAStringToken() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", Pattern.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("true", Pattern.class));
        assertEquals("a+", strict.readValue("\"a+\"", Pattern.class).pattern());
    }

    @Test
    void propertiesReadFromTextRequireAStringToken() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("{\"uri\":1}", UriHolder.class));
        assertEquals(URI.create("123"), original.readValue("123", URI.class));
        assertEquals(URI.create("1"), original.readValue("{\"uri\":1}", UriHolder.class).uri);
    }

    static final class UriHolder {
        public URI uri;
    }

    @Test
    void enumsRejectNumericIndexes() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", Color.class));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"1\"", Color.class));
        assertEquals(Color.GREEN, strict.readValue("\"GREEN\"", Color.class));
        assertEquals(Color.GREEN, original.readValue("1", Color.class));
        assertEquals(Color.GREEN, original.readValue("\"1\"", Color.class));
        // numbers that are the declared values of constants still read
        assertEquals(Code.TWO, strict.readValue("2", Code.class));
        assertEquals(Named.TWO, strict.readValue("\"2\"", Named.class));
    }

    enum Color {
        RED, GREEN
    }

    enum Code {
        ONE(1), TWO(2);

        private final int value;

        Code(int value) {
            this.value = value;
        }

        @JsonValue
        int value() {
            return value;
        }
    }

    enum Named {
        @JsonProperty("1") ONE,
        @JsonProperty("2") TWO
    }

    private static JsonMapper emptyValuesAsNull() {
        return new JacksonDatabindMapper(tools.jackson.databind.json.JsonMapper.builder()
            .withCoercionConfigDefaults(c -> c.setCoercion(CoercionInputShape.EmptyString, CoercionAction.AsNull)
                .setCoercion(CoercionInputShape.EmptyArray, CoercionAction.AsNull))
            .build());
    }

    static Stream<Argument<?>> structuredTypes() {
        return Stream.of(Argument.of(UriHolder.class), Argument.mapOf(String.class, String.class),
            Argument.listOf(String.class), Argument.of(String[].class), Argument.of(Color.class));
    }

    @ParameterizedTest
    @MethodSource("structuredTypes")
    void emptyStringsAreNotNullObjectsDespiteMapperDefaults(Argument<?> type) throws IOException {
        JsonMapper original = emptyValuesAsNull();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(CoercionMode.STRICT));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("\"\"", type));
        assertNull(original.readValue("\"\"", type));
    }

    static Stream<Argument<?>> objectTypes() {
        return Stream.of(Argument.of(UriHolder.class), Argument.mapOf(String.class, String.class));
    }

    @ParameterizedTest
    @MethodSource("objectTypes")
    void emptyArraysAreNotNullObjectsDespiteMapperDefaults(Argument<?> type) throws IOException {
        JsonMapper original = emptyValuesAsNull();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(CoercionMode.STRICT));
        assertThrows(MismatchedInputException.class, () -> strict.readValue("[]", type));
        assertNull(original.readValue("[]", type));
    }

    @Test
    void emptyContainersStillRead() throws IOException {
        JsonMapper strict = emptyValuesAsNull().cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(CoercionMode.STRICT));
        assertEquals(List.of(), strict.readValue("[]", Argument.listOf(String.class)));
        assertArrayEquals(new String[0], strict.readValue("[]", String[].class));
        assertEquals(Map.of(), strict.readValue("{}", Argument.mapOf(String.class, String.class)));
    }

    @Test
    void everySingleValueReadAppliesTheOptions() throws IOException {
        JsonMapper strict = new JacksonDatabindMapper().cloneWithReadOptions(JsonReadOptions.strict(2));
        Map<String, Class<? extends Exception>> rejected = Map.of(
            "{} {}", MismatchedInputException.class,
            "[/* comment */1]", JsonSyntaxException.class,
            "[[[1]]]", StreamConstraintsException.class);
        for (Map.Entry<String, Class<? extends Exception>> input : rejected.entrySet()) {
            byte[] bytes = input.getKey().getBytes(StandardCharsets.UTF_8);
            Class<? extends Exception> expected = input.getValue();
            assertThrows(expected, () -> strict.readValue(new ByteArrayInputStream(bytes), Object.class), input::getKey);
            assertThrows(expected, () -> strict.readValue(ReadBufferFactory.getJdkFactory().adapt(bytes), Argument.OBJECT_ARGUMENT), input::getKey);
        }
        byte[] valid = "[[1]]".getBytes(StandardCharsets.UTF_8);
        assertEquals(List.of(List.of(1)), strict.readValue(new ByteArrayInputStream(valid), Object.class));
        assertEquals(List.of(List.of(1)), strict.readValue(ReadBufferFactory.getJdkFactory().adapt(valid), Argument.OBJECT_ARGUMENT));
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

    @Test
    void checksScalarValuesOfPropertiesWithTypeInformation() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertEquals(1.5, strict.readValue("{\"number\":1.5}", TypedValues.class).number);
        assertThrows(MismatchedInputException.class, () -> strict.readValue("{\"number\":\"NaN\"}", TypedValues.class));
        assertTrue(original.readValue("{\"number\":\"NaN\"}", TypedValues.class).number.isNaN());

        // a value wrapped with its type id is checked once Jackson has unwrapped it
        String wrapped = "{\"text\":[\"java.lang.StringBuilder\",%s]}";
        assertEquals("a", strict.readValue(wrapped.formatted("\"a\""), TypedValues.class).text.toString());
        assertThrows(MismatchedInputException.class, () -> strict.readValue(wrapped.formatted("1"), TypedValues.class));
        assertEquals("1", original.readValue(wrapped.formatted("1"), TypedValues.class).text.toString());
    }

    static final class TypedValues {
        @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
        public Double number;

        @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, include = JsonTypeInfo.As.WRAPPER_ARRAY)
        public StringBuilder text;
    }

    @Test
    void checksElementsMergedIntoAnExistingArray() throws IOException {
        JsonMapper original = new JacksonDatabindMapper();
        JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertArrayEquals(new double[]{1, 2}, strict.readValue("{\"values\":[2]}", MergedVector.class).values);
        assertThrows(MismatchedInputException.class, () -> strict.readValue("{\"values\":[\"NaN\"]}", MergedVector.class));
        assertTrue(Double.isNaN(original.readValue("{\"values\":[\"NaN\"]}", MergedVector.class).values[1]));
    }

    static final class MergedVector {
        @JsonMerge
        public double[] values = {1};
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
            .withCoercionConfig(LogicalType.Enum, c -> c.setCoercion(CoercionInputShape.Integer, CoercionAction.TryConvert))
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
        assertThrows(MismatchedInputException.class, () -> strict.readValue("1", Color.class));
        assertEquals("1", strict.readValue("\"1\"", String.class));
        assertEquals("1", original.readValue("1", String.class));
        assertEquals(1, original.readValue("\"1\"", Integer.class));
        assertTrue(original.readValue("1", Boolean.class));
        assertEquals(1.5, original.readValue("\"1.5\"", Double.class));
        assertEquals('A', original.readValue("65", Character.class));
        assertEquals(Color.GREEN, original.readValue("1", Color.class));
    }
}
