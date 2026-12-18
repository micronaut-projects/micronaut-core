package io.micronaut.json;

import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonReadOptions.CoercionMode;
import io.micronaut.json.tree.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonReadOptionsTest {

    @Test
    void defaultOptionsKeepEveryMapperSetting() {
        JsonReadOptions options = JsonReadOptions.DEFAULT;
        assertEquals(Integer.MAX_VALUE, options.maximumNestingDepth());
        assertEquals(CoercionMode.DEFAULT, options.coercionMode());
        assertFalse(options.strictSyntax());
        assertFalse(options.failOnTrailingTokens());
    }

    @Test
    void strictOptionsEnableEveryRestriction() {
        JsonReadOptions strict = JsonReadOptions.strict(64);
        assertEquals(64, strict.maximumNestingDepth());
        assertEquals(CoercionMode.STRICT, strict.coercionMode());
        assertTrue(strict.strictSyntax());
        assertTrue(strict.failOnTrailingTokens());
    }

    @Test
    void eachWithMethodChangesOneOptionOnACopy() {
        JsonReadOptions base = JsonReadOptions.DEFAULT;
        assertEquals(List.of(1, CoercionMode.DEFAULT, false, false), values(base.withMaximumNestingDepth(1)));
        assertEquals(List.of(Integer.MAX_VALUE, CoercionMode.STRICT, false, false), values(base.withCoercionMode(CoercionMode.STRICT)));
        assertEquals(List.of(Integer.MAX_VALUE, CoercionMode.DEFAULT, true, false), values(base.withStrictSyntax(true)));
        assertEquals(List.of(Integer.MAX_VALUE, CoercionMode.DEFAULT, false, true), values(base.withFailOnTrailingTokens(true)));
        assertEquals(List.of(Integer.MAX_VALUE, CoercionMode.DEFAULT, false, false), values(base), "the original is unchanged");
        assertEquals(List.of(8, CoercionMode.STRICT, false, true), values(JsonReadOptions.strict(8).withStrictSyntax(false)));
    }

    @Test
    void optionsWithTheSameValuesAreEqual() {
        JsonReadOptions strict = JsonReadOptions.strict(8);
        JsonReadOptions same = JsonReadOptions.DEFAULT.withFailOnTrailingTokens(true)
            .withStrictSyntax(true)
            .withCoercionMode(CoercionMode.STRICT)
            .withMaximumNestingDepth(8);
        assertEquals(strict, same);
        assertEquals(strict.hashCode(), same.hashCode());
        assertNotEquals(strict, JsonReadOptions.strict(9));
        assertNotEquals(strict, strict.withCoercionMode(CoercionMode.DEFAULT));
        assertNotEquals(strict, strict.withStrictSyntax(false));
        assertNotEquals(strict, strict.withFailOnTrailingTokens(false));
        assertNotEquals(strict, "strict");
        assertEquals("JsonReadOptions{maximumNestingDepth=8, coercionMode=STRICT, strictSyntax=true, failOnTrailingTokens=true}",
            strict.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nestingDepthMustBePositive(int depth) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JsonReadOptions.DEFAULT.withMaximumNestingDepth(depth));
        assertEquals("maximumNestingDepth must be at least 1, was " + depth, e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> JsonReadOptions.strict(depth));
    }

    @Test
    void coercionModeIsRequired() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> JsonReadOptions.DEFAULT.withCoercionMode(null));
        assertEquals("coercionMode", e.getMessage());
    }

    @Test
    void mapperWithoutReadOptionsRejectsThem() {
        UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
            () -> new MinimalMapper().cloneWithReadOptions(JsonReadOptions.strict(8)));
        assertEquals("JSON mapper " + MinimalMapper.class.getName() + " does not support read options", e.getMessage());
    }

    private static List<Object> values(JsonReadOptions options) {
        return List.of(options.maximumNestingDepth(), options.coercionMode(), options.strictSyntax(), options.failOnTrailingTokens());
    }

    /**
     * A mapper that implements only the abstract methods, so the default methods apply.
     */
    private static final class MinimalMapper implements JsonMapper {
        @Override
        public <T> T readValueFromTree(JsonNode tree, Argument<T> type) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T readValue(InputStream inputStream, Argument<T> type) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T readValue(byte[] byteArray, Argument<T> type) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JsonNode writeValueToTree(Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> JsonNode writeValueToTree(Argument<T> type, T value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void writeValue(OutputStream outputStream, Object object) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> void writeValue(OutputStream outputStream, Argument<T> type, T object) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] writeValueAsBytes(Object object) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> byte[] writeValueAsBytes(Argument<T> type, T object) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JsonStreamConfig getStreamConfig() {
            return JsonStreamConfig.DEFAULT;
        }
    }
}
