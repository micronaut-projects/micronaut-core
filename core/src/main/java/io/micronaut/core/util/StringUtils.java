/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.core.util;

import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.StringTokenizer;
import java.util.function.Predicate;

/**
 * Utility methods for Strings.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public final class StringUtils {

    /**
     * Constant for the value true.
     */
    public static final String TRUE = "true";
    /**
     * Constant for the value false.
     */
    public static final String FALSE = "false";

    /**
     * Constant for an empty String array.
     */
    public static final String[] EMPTY_STRING_ARRAY = new String[0];

    /**
     * Constant for an empty String.
     */
    public static final String EMPTY_STRING = "";

    /**
     * a space.
     */
    public static final char SPACE = 0x20;

    /**
     * Appended by {@link #sanitizeForLog(String, int)} to text it truncates.
     */
    private static final String LOG_ELLIPSIS = "...";

    /**
     * Return whether the given string is empty.
     *
     * @param str The string
     * @return True if str is empty or null
     */
    @Contract("null -> true")
    public static boolean isEmpty(@Nullable CharSequence str) {
        return str == null || str.isEmpty();
    }

    /**
     * Return whether the given string is not empty.
     *
     * @param str The string
     * @return True if str is not null and not empty
     */
    @Contract("null -> false")
    public static boolean isNotEmpty(@Nullable CharSequence str) {
        return !isEmpty(str);
    }

    /**
     * Return whether the given string has non whitespace characters.
     *
     * @param str The string
     * @return True if str contains any non whitespace characters
     */
    @Contract("null -> false")
    public static boolean hasText(@Nullable CharSequence str) {
        if (isEmpty(str)) {
            return false;
        }

        int strLen = str.length();
        for (int i = 0; i < strLen; i++) {
            if (!Character.isWhitespace(str.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Converts the given objects into a set of interned strings contained within an internal pool of sets. See {@link String#intern()}.
     *
     * @param objects The objects
     * @return An unmodifiable, pooled set of strings
     */
    @SuppressWarnings("unused")
    public static List<String> internListOf(Object... objects) {
        if (objects == null || objects.length == 0) {
            return Collections.emptyList();
        }
        List<String> strings = new ArrayList<>(objects.length);
        for (Object object : objects) {
            strings.add(object.toString());
        }
        return Collections.unmodifiableList(strings);
    }

    /**
     * Converts the given objects into a map of interned strings. See {@link String#intern()}.
     *
     * @param values The objects
     * @return An unmodifiable set of strings
     * @see CollectionUtils#mapOf(Object...)
     */
    @SuppressWarnings("unused")
    public static Map<String, Object> internMapOf(Object... values) {
        if (values == null) {
            return Collections.emptyMap();
        }
        int len = values.length;
        if (len % 2 != 0) {
            throw new IllegalArgumentException("Number of arguments should be an even number representing the keys and values");
        }

        Map<String, Object> answer = HashMap.newHashMap(len / 2);
        int i = 0;
        while (i < values.length - 1) {
            String key = values[i++].toString();
            Object val = values[i++];
            answer.put(key, val);
        }
        return answer;
    }

    /**
     * Is the given string a series of digits.
     *
     * @param str The string
     * @return True if it is a series of digits
     */
    public static boolean isDigits(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        for (int i = 0, len = str.length(); i < len; i++) {
            char c = str.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * Parse the given {@code String} value into a {@link Locale}, accepting
     * the {@link Locale#toString} format as well as BCP 47 language tags.
     *
     * @param localeValue the locale value: following either {@code Locale's}
     *                    {@code toString()} format ("en", "en_UK", etc.), also accepting spaces as
     *                    separators (as an alternative to underscores), or BCP 47 (e.g. "en-UK")
     *                    as specified by {@link Locale#forLanguageTag} on Java 7+
     *                    <p>Copied from the Spring Framework while retaining all license, copyright and author information.</p>
     * @return a corresponding {@code Locale} instance, or {@code null} if none
     * @throws IllegalArgumentException in case of an invalid locale specification
     * @see Locale#forLanguageTag
     * @since 2.3.0
     */
    @Nullable
    public static Locale parseLocale(String localeValue) {
        String[] tokens = tokenizeToStringArray(localeValue, "_ ", false, false);
        if (tokens.length == 1) {
            validateLocalePart(localeValue);
            Locale resolved = Locale.forLanguageTag(localeValue);
            if (resolved.getLanguage().length() > 0) {
                return resolved;
            }
        }
        String language = (tokens.length > 0 ? tokens[0] : "");
        String country = (tokens.length > 1 ? tokens[1] : "");
        validateLocalePart(language);
        validateLocalePart(country);

        String variant = "";
        if (tokens.length > 2) {
            // There is definitely a variant, and it is everything after the country
            // code sans the separator between the country code and the variant.
            int endIndexOfCountryCode = localeValue.indexOf(country, language.length()) + country.length();
            // Strip off any leading '_' and whitespace, what's left is the variant.
            variant = trimLeadingWhitespace(localeValue.substring(endIndexOfCountryCode));
            if (variant.startsWith("_")) {
                variant = trimLeadingCharacter(variant, '_');
            }
        }

        if (variant.isEmpty() && country.startsWith("#")) {
            variant = country;
            country = "";
        }

        return (language.length() > 0 ? new Locale(language, country, variant) : null);
    }

    /**
     * <p>Copied from the Spring Framework while retaining all license, copyright and author information.</p>
     */
    private static void validateLocalePart(String localePart) {
        for (int i = 0; i < localePart.length(); i++) {
            char ch = localePart.charAt(i);
            if (ch != ' ' && ch != '_' && ch != '-' && ch != '#' && !Character.isLetterOrDigit(ch)) {
                throw new IllegalArgumentException(
                        "Locale part \"" + localePart + "\" contains invalid characters");
            }
        }
    }

    /**
     * Returns a new string without any leading whitespace.
     *
     * @param str The string
     * @return The string without leading whitespace
     * @since 2.3.0
     */
    public static String trimLeadingWhitespace(String str) {
        if (isEmpty(str)) {
            return str;
        }
        int len = str.length();
        int i = 0;
        while (i < len && Character.isWhitespace(str.charAt(i))) {
            i++;
        }
        return i == 0 ? str : str.substring(i);
    }

    /**
     * Returns a new string without any leading characters that match the supplied character.
     *
     * @param str The string
     * @param c   The character to remove
     * @return The string without leading characters matching the supplied character.
     * @since 2.3.0
     */
    public static String trimLeadingCharacter(String str, char c) {
        if (isEmpty(str)) {
            return str;
        }
        int len = str.length();
        int i = 0;
        while (i < len && str.charAt(i) == c) {
            i++;
        }
        return i == 0 ? str : str.substring(i);
    }

    /**
     * Returns a new string without a single trailing character that matches the supplied character.
     *
     * @param str The string
     * @param c   The character to remove
     * @return The string without a trailing character matching the supplied character, or {@code null} when the input is {@code null}.
     * @since 5.1.6
     */
    @Nullable
    public static String trimTrailingCharacter(@Nullable String str, char c) {
        if (isEmpty(str)) {
            return str;
        }
        int length = str.length();
        if (str.charAt(length - 1) == c) {
            return str.substring(0, length - 1);
        }
        return str;
    }

    /**
     * Returns a new string without a single trailing slash character, unless the string is a single slash.
     *
     * @param str The string
     * @return The string without a trailing slash character, or {@code null} when the input is {@code null}.
     * @since 5.1.6
     */
    @Nullable
    public static String trimTrailingSlashExceptRoot(@Nullable String str) {
        if (isEmpty(str)) {
            return str;
        }
        return str.length() > 1 ? trimTrailingCharacter(str, '/') : str;
    }

    /**
     * Makes untrusted text safer to include in a log message or an exception message: the text cannot break the log
     * line or start a new entry, it cannot use bidirectional formatting characters to reorder the entry, and its
     * length is capped. An exception message that is later written to an HTTP response still needs the encoding of
     * that response.
     *
     * <p>Use it for text that the application does not control, such as a header, a request parameter, a file name or
     * an error message returned by a remote service, before you log it or put it in an exception message. It does two
     * things:</p>
     * <ul>
     *     <li>It replaces every ISO control character (see {@link Character#isISOControl(char)}), such as a line feed,
     *     a carriage return, a tab or a {@code NUL}, the Unicode line and paragraph separators ({@code U+2028},
     *     {@code U+2029}) and the bidirectional formatting characters ({@code U+061C}, {@code U+200E},
     *     {@code U+200F}, {@code U+202A} to {@code U+202E}, {@code U+2066} to {@code U+2069}) with a space. Without
     *     this, text that contains a line break can start what looks like a new log entry, and bidirectional
     *     formatting characters can make the displayed entry read differently from what it contains, which an
     *     attacker can use to forge log entries
     *     (<a href="https://cwe.mitre.org/data/definitions/117.html">CWE-117</a>). The replacement is lossy: the log
     *     does not show which character was replaced, so {@code "a\nb"} and {@code "a b"} log the same.</li>
     *     <li>If the text is longer than {@code maxChars}, it keeps the first {@code maxChars} characters and appends
     *     {@code ...}, so that a large payload cannot flood the logs. When the cut would split a surrogate pair, it
     *     keeps one character less, so the result never ends with half of that pair. Unpaired surrogates elsewhere
     *     in the text are kept unchanged.</li>
     * </ul>
     *
     * <p>Lengths count UTF-16 {@code char} values, like {@link String#length()}. A truncated result is therefore at
     * most {@code maxChars + 3} characters long. The appended {@code ...} cannot be told apart from text that already
     * ends with {@code ...}. When the text needs no change, the method returns the same instance.</p>
     *
     * <p>Pick the shortest {@code maxChars} that still lets an operator recognise the value, for example 100 to 200
     * for a header or a file name, and up to 1000 for an error message from a remote service. A very large value,
     * such as {@link Integer#MAX_VALUE}, turns off the protection against flooding the log.</p>
     *
     * <pre>{@code
     * StringUtils.sanitizeForLog("Invalid name\nINFO Login succeeded", 100); // "Invalid name INFO Login succeeded"
     * StringUtils.sanitizeForLog("abcdef", 3);                               // "abc..."
     * StringUtils.sanitizeForLog(null, 3);                                   // null
     * }</pre>
     *
     * <p>Pass the result as a parameter of the log call, not as its message pattern, for example
     * {@code LOG.warn("Invalid name {}", StringUtils.sanitizeForLog(name, 100))}: the method does not remove
     * placeholders such as {@code {}}. The method runs even when the log level is disabled, so guard debug and
     * trace calls on hot paths, for example
     * {@code if (LOG.isDebugEnabled()) { LOG.debug("Invalid name {}", StringUtils.sanitizeForLog(name, 100)); }}.</p>
     *
     * <p>The method keeps the text on one line; it does not stop the text from imitating fields of that line. Spaces,
     * quotes and {@code =} are kept, so in a {@code key=value} or delimited layout put the untrusted value last, or
     * log it as a structured argument that the encoder escapes. Runs of spaces are kept too, so in a viewer that wraps
     * long lines, text after them can appear to start a line of its own; keep {@code maxChars} below a typical line
     * width for a value that precedes other fields.</p>
     *
     * <p>Other invisible format characters, such as zero-width spaces and joiners and the tag characters
     * {@code U+E0000} to {@code U+E007F}, are kept, and right-to-left letters can still reorder the digits and
     * punctuation next to them, so do not rely on how a value looks in a log viewer. The set of replaced characters
     * may grow in later releases, so do not depend on the exact output.</p>
     *
     * <p>This method does not escape text for HTML, JSON, SQL or any other output format. Use an encoder meant for
     * that format instead, such as {@code io.micronaut.http.util.HtmlSanitizer} in {@code micronaut-http} for
     * HTML.</p>
     *
     * @param str      The text to sanitize, can be {@code null}
     * @param maxChars The maximum number of characters to keep from {@code str}, not counting the appended
     *                 {@code ...}. Zero keeps no characters.
     * @return The text with the characters listed above replaced by spaces, cut after at most {@code maxChars}
     * characters and followed by {@code ...} when cut; {@code null} when {@code str} is {@code null}, and never
     * {@code null} otherwise
     * @throws IllegalArgumentException if {@code maxChars} is negative
     * @since 5.3.3
     */
    @Contract("null, _ -> null; !null, _ -> !null")
    @Nullable
    public static String sanitizeForLog(@Nullable String str, int maxChars) {
        if (maxChars < 0) {
            throw new IllegalArgumentException("maxChars must not be negative: " + maxChars);
        }
        if (str == null) {
            return null;
        }
        int end = str.length();
        boolean truncated = end > maxChars;
        if (truncated) {
            end = maxChars;
            if (end > 0 && Character.isSurrogatePair(str.charAt(end - 1), str.charAt(end))) {
                end--;
            }
        }
        StringBuilder sb = null;
        for (int i = 0; i < end; i++) {
            if (isUnsafeForLog(str.charAt(i))) {
                if (sb == null) {
                    sb = new StringBuilder(truncated ? end + LOG_ELLIPSIS.length() : end).append(str, 0, i);
                }
                sb.append(SPACE);
            } else if (sb != null) {
                sb.append(str.charAt(i));
            }
        }
        if (sb == null) {
            return truncated ? str.substring(0, end) + LOG_ELLIPSIS : str;
        }
        if (truncated) {
            sb.append(LOG_ELLIPSIS);
        }
        return sb.toString();
    }

    private static boolean isUnsafeForLog(char c) {
        return Character.isISOControl(c)
            || c == '\u2028' // LINE SEPARATOR
            || c == '\u2029' // PARAGRAPH SEPARATOR
            || c == '\u061C' // ARABIC LETTER MARK
            || c == '\u200E' || c == '\u200F' // LEFT-TO-RIGHT and RIGHT-TO-LEFT MARK
            || (c >= '\u202A' && c <= '\u202E') // bidirectional embeddings and overrides
            || (c >= '\u2066' && c <= '\u2069'); // bidirectional isolates
    }

    /**
     * Returns a new string without any leading characters that match the supplied predicate.
     *
     * @param str       The string
     * @param predicate The predicate to test characters against
     * @return The string without leading characters matching the supplied predicate.
     * @since 2.3.0
     */
    public static String trimLeading(String str, Predicate<Character> predicate) {
        if (isEmpty(str)) {
            return str;
        }
        for (int i = 0; i < str.length(); i++) {
            if (!predicate.test(str.charAt(i))) {
                return str.substring(i);
            }
        }
        return "";
    }

    /**
     * Tokenize the given String into a String array via a StringTokenizer.
     * Trims tokens and omits empty tokens.
     * <p>The given delimiters string is supposed to consist of any number of
     * delimiter characters. Each of those characters can be used to separate
     * tokens. A delimiter is always a single character; for multi-character
     * delimiters, consider using {@code delimitedListToStringArray}
     *
     * <p>Copied from the Spring Framework while retaining all license, copyright and author information.
     *
     * @param str        the String to tokenize
     * @param delimiters the delimiter characters, assembled as String
     *                   (each of those characters is individually considered as delimiter).
     * @return an array of the tokens
     * @see java.util.StringTokenizer
     * @see java.lang.String#trim()
     */
    public static String[] tokenizeToStringArray(String str, String delimiters) {
        return tokenizeToStringArray(str, delimiters, true, true);
    }

    /**
     * Tokenize the given String into a String array via a StringTokenizer.
     * <p>The given delimiters string is supposed to consist of any number of
     * delimiter characters. Each of those characters can be used to separate
     * tokens. A delimiter is always a single character; for multi-character
     * delimiters, consider using {@code delimitedListToStringArray}
     *
     * <p>Copied from the Spring Framework while retaining all license, copyright and author information.
     *
     * @param str               the String to tokenize
     * @param delimiters        the delimiter characters, assembled as String
     *                          (each of those characters is individually considered as delimiter)
     * @param trimTokens        trim the tokens via String's {@code trim}
     * @param ignoreEmptyTokens omit empty tokens from the result array
     *                          (only applies to tokens that are empty after trimming; StringTokenizer
     *                          will not consider subsequent delimiters as token in the first place).
     * @return an array of the tokens ({@code null} if the input String
     * was {@code null})
     * @see java.util.StringTokenizer
     * @see java.lang.String#trim()
     */
    public static String[] tokenizeToStringArray(
            String str, String delimiters, boolean trimTokens, boolean ignoreEmptyTokens) {

        //noinspection ConstantValue
        if (str == null) {
            return EMPTY_STRING_ARRAY;
        }
        if (trimTokens && ignoreEmptyTokens && isAscii(delimiters)) {
            return tokenizeTrimmed(str, delimiters);
        }
        StringTokenizer st = new StringTokenizer(str, delimiters);
        List<String> tokens = new ArrayList<>();
        while (st.hasMoreTokens()) {
            String token = st.nextToken();
            if (trimTokens) {
                token = token.trim();
            }
            if (!ignoreEmptyTokens || !token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens.toArray(EMPTY_STRING_ARRAY);
    }

    private static boolean isAscii(String delimiters) {
        for (int i = 0; i < delimiters.length(); i++) {
            if (delimiters.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }

    /**
     * Tokenizes like a {@link StringTokenizer} with the ASCII delimiters, trimming the tokens and
     * omitting the empty ones, into one array, without the tokenizer and the list of the tokens:
     * this runs for every request that matches a path against a pattern.
     */
    private static String[] tokenizeTrimmed(String str, String delimiters) {
        int length = str.length();
        int count = 0;
        int i = 0;
        while (i < length) {
            while (i < length && delimiters.indexOf(str.charAt(i)) >= 0) {
                i++;
            }
            int start = i;
            while (i < length && delimiters.indexOf(str.charAt(i)) < 0) {
                i++;
            }
            if (i > start && !isBlank(str, start, i)) {
                count++;
            }
        }
        if (count == 0) {
            return EMPTY_STRING_ARRAY;
        }
        String[] tokens = new String[count];
        int n = 0;
        i = 0;
        while (i < length) {
            while (i < length && delimiters.indexOf(str.charAt(i)) >= 0) {
                i++;
            }
            int start = i;
            while (i < length && delimiters.indexOf(str.charAt(i)) < 0) {
                i++;
            }
            if (i > start) {
                // the trim of a String: characters up to the space
                int from = start;
                int to = i;
                while (from < to && str.charAt(from) <= ' ') {
                    from++;
                }
                while (to > from && str.charAt(to - 1) <= ' ') {
                    to--;
                }
                if (to > from) {
                    tokens[n++] = str.substring(from, to);
                }
            }
        }
        return tokens;
    }

    private static boolean isBlank(String str, int start, int end) {
        for (int i = start; i < end; i++) {
            if (str.charAt(i) > ' ') {
                return false;
            }
        }
        return true;
    }

    /**
     * Replace the dots in the property with underscore and
     * transform to uppercase using {@link Locale#ROOT}.
     *
     * @param dottedProperty The property with dots, example - a.b.c
     * @return The converted value
     */
    public static String convertDotToUnderscore(String dottedProperty) {
        return convertDotToUnderscore(dottedProperty, true);
    }

    /**
     * Replace the dots in the property with underscore and
     * transform to uppercase based on given flag. The uppercase transformation uses
     * {@link Locale#ROOT}, so the result does not depend on the default locale.
     *
     * @param dottedProperty The property with dots, example - a.b.c
     * @param uppercase      To transform to uppercase string
     * @return The converted value
     */
    public static String convertDotToUnderscore(String dottedProperty, boolean uppercase) {
        if (dottedProperty == null) {
            return dottedProperty;
        }
        dottedProperty = dottedProperty.replace('.', '_');
        return uppercase ? dottedProperty.toUpperCase(Locale.ROOT) : dottedProperty;
    }

    /**
     * Prepends a partial uri and normalizes / characters.
     * For example, if the base uri is "/foo/" and the uri
     * is "/bar/", the output will be "/foo/bar/". Similarly,
     * if the base uri is "/foo" and the uri is "bar", the
     * output will be "/foo/bar"
     *
     * @param baseUri The uri to prepend. E.g. /foo
     * @param uri     The uri to combine with the baseUri. E.g. /bar
     * @return A combined uri string
     */
    public static String prependUri(String baseUri, String uri) {
        StringBuilder builder = new StringBuilder(baseUri);
        if (!uri.isEmpty() && (uri.length() != 1 || uri.charAt(0) != '/')) {
            if (!uri.startsWith("/") && !uri.startsWith("?")) {
                builder.append('/');
            }
            builder.append(uri);
        }
        if (builder.isEmpty()) {
            return "";
        }

        int i = 0;
        if (builder.charAt(0) != '/' && builder.indexOf("://") != -1) {
            // skip until after scheme
            while (i < builder.length() && builder.charAt(i) != ':') {
                i++;
            }
            i += 2;
        }
        // replace double slashes
        for (; i < builder.length() - 1; i++) {
            if (builder.charAt(i) == '/' && builder.charAt(i + 1) == '/') {
                builder.deleteCharAt(i);
                i--;
            } else if (builder.charAt(i) == '?') {
                break;
            }
        }
        return builder.toString();
    }

    /**
     * Capitalizes the first character of the provided string.
     *
     * @param str The string to capitalize
     * @return The capitalized string
     */
    public static String capitalize(String str) {
        if (str.isEmpty()) {
            return str;
        }
        char first = str.charAt(0);
        char upper = Character.toUpperCase(first);
        if (upper == first) {
            return str;
        }
        char[] array = str.toCharArray();
        array[0] = upper;
        return new String(array);
    }

    /**
     * Trims the supplied string. If the string is empty or null before or after
     * trimming, null is returned.
     *
     * @param string the string to trim
     * @return the trimmed string or null
     */
    @Nullable
    public static String trimToNull(@Nullable String string) {
        if (string == null) {
            return null;
        }
        String trimmed = string.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Is the boolean string true. Values that represent true are: yes, y, on, and true.
     *
     * @param booleanString The boolean string
     * @return True if it is a valid value
     */
    public static boolean isTrue(String booleanString) {
        if (booleanString == null) {
            return false;
        }
        switch (booleanString) {
            case "yes":
            case "y":
            case "on":
            case "true":
                return true;
            default:
                return false;
        }
    }

    /**
     * Fast split by one character iterable. Implementation omits empty strings.
     * This should be a fast alternative to {@link String#split(String)} where it's used with one character.
     *
     * @param sequence The sequence to split
     * @param splitCharacter The split character
     * @since 2.5.0
     * @return The iterable of possible sequences
     */
    public static Iterable<String> splitOmitEmptyStrings(final CharSequence sequence, final char splitCharacter) {
        Objects.requireNonNull(sequence);
        return new SplitOmitEmptyIterator(sequence, splitCharacter);
    }

    /**
     * Fast split by one character iterable. Implementation omits empty strings.
     * This should be a fast alternative to {@link String#split(String)} where it's used with one character.
     *
     * @param sequence The sequence to split
     * @param splitCharacter The split character
     * @since 2.5.0
     * @return The list of possible sequences
     */
    public static List<String> splitOmitEmptyStringsList(final CharSequence sequence, final char splitCharacter) {
        Objects.requireNonNull(sequence);
        int count = 0;
        for (int i = 0; i < sequence.length(); i++) {
            if (sequence.charAt(i) == splitCharacter) {
                count++;
            }
        }
        List<String> result = new ArrayList<>(count + 1);
        SplitOmitEmptyIterator iterator = new SplitOmitEmptyIterator(sequence, splitCharacter);
        while (iterator.hasNext()) {
            result.add(iterator.next());
        }
        return result;
    }

    /**
     * Fast split by one character iterator. Implementation omits empty strings.
     * This should be a fast alternative to {@link String#split(String)} where it's used with one character.
     *
     * @param sequence The sequence to split
     * @param splitCharacter The split character
     * @since 2.5.0
     * @return The iterator of possible sequences
     */
    public static Iterator<String> splitOmitEmptyStringsIterator(final CharSequence sequence, final char splitCharacter) {
        Objects.requireNonNull(sequence);
        return new SplitOmitEmptyIterator(sequence, splitCharacter);
    }

    /**
     * Port from Netty StringUtil.
     * @see <a href="https://github.com/netty/netty/blob/4.2/common/src/main/java/io/netty/util/internal/StringUtil.java">Netty StringUtil</a>
     * @param seq String for which you wish to calculate the number of bytes for UTF-8
     * @return  the exact bytes length of UTF8 character sequence.
     */
    public static int utf8Bytes(final CharSequence seq) {
        return utf8ByteCount(seq, 0, seq.length());
    }

    /**
     * Port from Netty StringUtil.
     * @see <a href="https://github.com/netty/netty/blob/4.2/common/src/main/java/io/netty/util/internal/StringUtil.java">Netty StringUtil</a>
     */
    private static int utf8ByteCount(final CharSequence seq, int start, int end) {
        int i = start;
        // ASCII fast path
        while (i < end && seq.charAt(i) < 0x80) {
            ++i;
        }
        // !ASCII is packed in a separate method to let the ASCII case be smaller
        return i < end ? (i - start) + utf8BytesNonAscii(seq, i, end) : i - start;
    }

    /**
     * Determine if {@code c} lies within the range of values defined for.
     * <a href="https://unicode.org/glossary/#surrogate_code_point">Surrogate Code Point</a>.
     * Port from Netty https://github.com/netty/netty/blob/4.2/common/src/main/java/io/netty/util/internal/StringUtil.java
     * @param c the character to check.
     * @return {@code true} if {@code c} lies within the range of values defined for
     * <a href="https://unicode.org/glossary/#surrogate_code_point">Surrogate Code Point</a>. {@code false} otherwise.
     */
    private static boolean isSurrogate(char c) {
        return c >= '\uD800' && c <= '\uDFFF';
    }

    /**
     * Port from Netty StringUtil.
     * @see <a href="https://github.com/netty/netty/blob/4.2/common/src/main/java/io/netty/util/internal/StringUtil.java">Netty StringUtil</a>
     */
    private static int utf8BytesNonAscii(final CharSequence seq, final int start, final int end) {
        int encodedLength = 0;
        for (int i = start; i < end; i++) {
            final char c = seq.charAt(i);
            // making it 100% branchless isn't rewarding due to the many bit operations necessary!
            if (c < 0x800) {
                // branchless version of: (c <= 127 ? 0:1) + 1
                encodedLength += ((0x7f - c) >>> 31) + 1;
            } else if (isSurrogate(c)) {
                if (!Character.isHighSurrogate(c)) {
                    encodedLength++;
                    // WRITE_UTF_UNKNOWN
                    continue;
                }
                // Surrogate Pair consumes 2 characters.
                if (++i == end) {
                    encodedLength++;
                    // WRITE_UTF_UNKNOWN
                    break;
                }
                if (!Character.isLowSurrogate(seq.charAt(i))) {
                    // WRITE_UTF_UNKNOWN + (Character.isHighSurrogate(c2) ? WRITE_UTF_UNKNOWN : c2)
                    encodedLength += 2;
                    continue;
                }
                // See https://www.unicode.org/versions/Unicode7.0.0/ch03.pdf#G2630.
                encodedLength += 4;
            } else {
                encodedLength += 3;
            }
        }
        return encodedLength;
    }

    /**
     * Fast split by one character iterator.
     *
     * @author Denis Stepanov
     * @since 2.5.0
     */
    private static final class SplitOmitEmptyIterator implements Iterator<String>, Iterable<String> {

        private final CharSequence sequence;
        private final char splitCharacter;
        private final int length;
        private int index = 0;
        private int fromIndex = 0;
        private int toIndex = 0;
        private boolean end = false;
        private boolean hasNext = true;
        private boolean adjust = true;

        private SplitOmitEmptyIterator(CharSequence sequence, char splitCharacter) {
            this.sequence = sequence;
            this.splitCharacter = splitCharacter;
            this.length = sequence.length();
        }

        @Override
        public boolean hasNext() {
            if (adjust) {
                adjust();
            }
            return hasNext;
        }

        @Override
        public String next() {
            if (adjust) {
                adjust();
            }
            if (!hasNext) {
                throw new NoSuchElementException();
            }
            hasNext = false;
            adjust = !end;
            if (fromIndex == 0 && toIndex == length) {
                return sequence.toString();
            }
            return sequence.subSequence(fromIndex, toIndex).toString();
        }

        private void adjust() {
            adjust = false;
            hasNext = false;
            fromIndex = index;
            while (index < length) {
                if (sequence.charAt(index) == splitCharacter) {
                    if (fromIndex == index) {
                        index++;
                        fromIndex = index;
                        continue; // Empty string
                    }
                    hasNext = true;
                    toIndex = index;
                    index++;
                    return;
                } else {
                    index++;
                }
            }
            if (fromIndex != index) {
                toIndex = length;
                hasNext = true;
            }
            end = true;
        }

        @Override
        public Iterator<String> iterator() {
            if (index == 0) {
                return this;
            }
            return new SplitOmitEmptyIterator(sequence, splitCharacter);
        }
    }
}
