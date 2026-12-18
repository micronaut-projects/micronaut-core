package io.micronaut.jackson.databind;

import io.micronaut.json.JsonReadOptions;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.PackageVersion;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadOptionsBuilderTest {

    @Test
    void strictCoercionRejectsEveryProbe() {
        JsonMapper strict = (JsonMapper) ((JacksonDatabindMapper) new JacksonDatabindMapper()
            .cloneWithReadOptions(JsonReadOptions.DEFAULT.withCoercionMode(JsonReadOptions.CoercionMode.STRICT))).getObjectMapper();
        assertEquals(List.of(), ReadOptionsBuilder.strictnessGaps(strict));
        assertDoesNotThrow(() -> ReadOptionsBuilder.checkStrictCoercion(List.of()));
    }

    @Test
    void aMapperWithoutStrictCoercionHasGaps() {
        List<String> gaps = ReadOptionsBuilder.strictnessGaps(JsonMapper.builder().build());
        assertTrue(gaps.contains("1 as java.util.regex.Pattern"), gaps::toString);
        assertTrue(gaps.contains("\"1\" as java.lang.Integer"), gaps::toString);
        assertTrue(gaps.contains("65 as char"), gaps::toString);
    }

    @Test
    void aMissingJacksonClassIsAGap() {
        // as a Jackson version without a class that the strict deserializers refer to
        JsonMapper mapper = JsonMapper.builder()
            .addModule(new SimpleModule().addDeserializer(Pattern.class, new ValueDeserializer<>() {
                @Override
                public Pattern deserialize(JsonParser parser, DeserializationContext context) {
                    throw new NoClassDefFoundError("tools/jackson/databind/deser/jdk/PatternDeserializer");
                }
            }))
            .build();
        assertTrue(ReadOptionsBuilder.strictnessGaps(mapper)
                .contains("1 as java.util.regex.Pattern (java.lang.NoClassDefFoundError: tools/jackson/databind/deser/jdk/PatternDeserializer)"));
    }

    @Test
    void gapsMakeStrictCoercionUnsupported() {
        UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
            () -> ReadOptionsBuilder.checkStrictCoercion(List.of("1 as java.util.regex.Pattern", "65 as char")));
        assertEquals("Strict coercion does not support Jackson " + PackageVersion.VERSION
            + ", which accepts 1 as java.util.regex.Pattern, 65 as char", e.getMessage());
    }
}
