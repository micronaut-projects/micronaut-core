package io.micronaut.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.StringTokenizer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class StringUtilsTest {
    @Test
    void byteCount() {
        StringBuilder sb = new StringBuilder();
        while (sb.toString().getBytes(StandardCharsets.UTF_8).length < 4096) {
            sb.append('a');
        }
        assertEquals(4096, StringUtils.utf8Bytes(sb.toString()));
    }

    @ParameterizedTest
    @MethodSource("trimTrailingCharacterArguments")
    void trimTrailingCharacter(String input, char character, String expected) {
        assertEquals(expected, StringUtils.trimTrailingCharacter(input, character));
    }

    private static Stream<Arguments> trimTrailingCharacterArguments() {
        return Stream.of(
            Arguments.of("abc", 'c', "ab"),
            Arguments.of("abc", 'd', "abc"),
            Arguments.of("abc ", ' ', "abc"),
            Arguments.of("aa", 'a', "a"),
            Arguments.of("", 'a', ""),
            Arguments.of(null, 'a', null)
        );
    }

    @ParameterizedTest
    @MethodSource("sanitizeForLogArguments")
    void sanitizeForLog(String input, int maxChars, String expected) {
        assertEquals(expected, StringUtils.sanitizeForLog(input, maxChars));
    }

    private static Stream<Arguments> sanitizeForLogArguments() {
        return Stream.of(
            // null, empty text and the length limit
            Arguments.of(null, 10, null),
            Arguments.of("", 10, ""),
            Arguments.of("abc", 10, "abc"),
            Arguments.of("abc", 3, "abc"),
            Arguments.of("abcd", 3, "abc..."),
            Arguments.of("abc", 0, "..."),
            Arguments.of("a\nb", Integer.MAX_VALUE, "a b"),
            // ISO control characters become spaces
            Arguments.of("line1\nFORGED", 20, "line1 FORGED"),
            Arguments.of("a\r\nb\tc\u0000d\u007Fe\u0085f", 20, "a  b c d e f"),
            Arguments.of("a\nbcdef", 3, "a b..."),
            Arguments.of("a\u009Fb\u00A0c", 10, "a b\u00A0c"),
            Arguments.of("a\u001Fb\u0080c d", 20, "a b c d"),
            // a surrogate pair is never split by the cut, also after a replacement; an unpaired high surrogate is kept
            Arguments.of("ab\uD83D\uDE00c", 3, "ab..."),
            Arguments.of("\uD83D\uDE00x", 1, "..."),
            Arguments.of("ab\uD83D\uDE00c", 4, "ab\uD83D\uDE00..."),
            Arguments.of("ab\uD83D\uDE00", 4, "ab\uD83D\uDE00"),
            Arguments.of("ab\uD83Dcd", 3, "ab\uD83D..."),
            Arguments.of("a\n\uD83D\uDE00c", 3, "a ..."),
            Arguments.of("\n\uD83D\uDE00\uD83D\uDE00", 2, " ..."),
            // Unicode line/paragraph separators and bidirectional formatting characters become spaces
            Arguments.of("a\u2028b\u2029c", 20, "a b c"),
            Arguments.of("a\u061Cb\u200Ec\u200Fd\u202Ae\u202Ef\u2066g\u2069h", 20, "a b c d e f g h"),
            Arguments.of("a\u202Bb\u202Cc\u202Dd\u2067e\u2068f", 20, "a b c d e f"),
            Arguments.of("a\u2029", 1, "a..."),
            // code points next to the replaced ones are kept
            Arguments.of("\u061B\u061D\u200D\u2010\u2027\u2029\u202F\u2065\u206A", 20, "\u061B\u061D\u200D\u2010\u2027 \u202F\u2065\u206A")
        );
    }

    @Test
    void sanitizeForLogReturnsSameInstanceWhenUnchanged() {
        String str = "safe text";
        assertSame(str, StringUtils.sanitizeForLog(str, 100));
        assertSame(str, StringUtils.sanitizeForLog(str, str.length()));
    }

    @Test
    void sanitizeForLogRejectsNegativeMaxChars() {
        assertThrows(IllegalArgumentException.class, () -> StringUtils.sanitizeForLog("abc", -1));
        assertThrows(IllegalArgumentException.class, () -> StringUtils.sanitizeForLog(null, -1));
    }

    @ParameterizedTest
    @MethodSource("trimTrailingSlashExceptRootArguments")
    void trimTrailingSlashExceptRoot(String input, String expected) {
        assertEquals(expected, StringUtils.trimTrailingSlashExceptRoot(input));
    }

    private static Stream<Arguments> trimTrailingSlashExceptRootArguments() {
        return Stream.of(
            Arguments.of("/admin/secret/", "/admin/secret"),
            Arguments.of("/admin/secret", "/admin/secret"),
            Arguments.of("path/", "path"),
            Arguments.of("path//", "path/"),
            Arguments.of("/", "/"),
            Arguments.of(null, null)
        );
    }

    @Test
    void tokenizeToStringArrayKeepsTheTokenizerSemantics() {
        // trimmed tokens, no empty ones, any of the delimiter characters separates, like the
        // StringTokenizer it replaces for the ASCII delimiters
        char[] alphabet = {'/', '/', 'a', 'b', ' ', '*', '?', '\t', '{', '}', '-', '.', '\u0001', '\u00e9'};
        String[] delimiters = {"/", "/ ", ",", ", \t"};
        Random random = new Random(42);
        for (int i = 0; i < 20_000; i++) {
            StringBuilder sb = new StringBuilder();
            for (int n = random.nextInt(14); n > 0; n--) {
                sb.append(alphabet[random.nextInt(alphabet.length)]);
            }
            String str = sb.toString();
            String delimiter = delimiters[random.nextInt(delimiters.length)];
            StringTokenizer tokenizer = new StringTokenizer(str, delimiter);
            List<String> expected = new ArrayList<>();
            while (tokenizer.hasMoreTokens()) {
                String token = tokenizer.nextToken().trim();
                if (!token.isEmpty()) {
                    expected.add(token);
                }
            }
            assertArrayEquals(expected.toArray(new String[0]), StringUtils.tokenizeToStringArray(str, delimiter), "[" + str + "] by [" + delimiter + "]");
        }
    }
}
