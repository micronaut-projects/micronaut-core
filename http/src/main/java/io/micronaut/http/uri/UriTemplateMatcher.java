/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.http.uri;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Implementation of the paths matching <a href="https://tools.ietf.org/html/rfc6570">rfc6570</a>.
 *
 * @author Denis Stepanov
 * @since 4.6.0
 */
@NullUnmarked
@Internal
public final class UriTemplateMatcher implements UriMatcher, Comparable<UriTemplateMatcher> {

    /**
     * Marker returned by {@link #matchSegments(String)} for a successful match of a template without a regexp segment.
     */
    private static final Matcher NO_REGEXP_MATCH = Pattern.compile("").matcher("");

    private final String templateString;
    private final List<UriTemplateParser.Part> parts;
    private final List<UriMatchVariable> variables;
    private final boolean hasVariables;
    private final Segment[] segments;
    private final boolean isRoot;
    private final @Nullable String[] uniquePathVariableNames;

    // Matches cache
    private UriMatchInfo rootMatchInfo;
    private UriMatchInfo exactMatchInfo;
    /**
     * The facts of the order of templates, computed once, or {@code null}.
     */
    private @Nullable OrderFacts orderFacts;
    /**
     * The variables by name, shared by the matches, computed once, or {@code null}.
     */
    private @Nullable Map<String, UriMatchVariable> variableMap;

    /**
     * Construct a new URI template for the given template.
     *
     * @param templateString The template string
     */
    public UriTemplateMatcher(String templateString) {
        this(templateString, UriTemplateParser.parse(templateString));
    }

    /**
     * Construct a new URI template for the given template.
     *
     * @param parts The parsed parts
     */
    private UriTemplateMatcher(String templateString, List<UriTemplateParser.Part> parts) {
        this.templateString = templateString;
        this.parts = parts;
        List<UriMatchVariable> variables = new ArrayList<>();
        this.segments = provideMatchSegments(parts, variables);
        this.isRoot = segments.length == 0 || segments.length == 1 && segments[0].type == SegmentType.LITERAL && isRoot(segments[0].value);
        this.hasVariables = !variables.isEmpty();
        this.variables = Collections.unmodifiableList(variables);
        this.uniquePathVariableNames = computeUniquePathVariableNames(this.segments, variables);
    }

    private static @Nullable String[] computeUniquePathVariableNames(Segment[] segments, List<UriMatchVariable> variables) {
        if (variables.isEmpty()) {
            return null;
        }
        for (Segment segment : segments) {
            if (segment.type == SegmentType.REGEXP) {
                return null;
            }
        }
        String[] names = new String[variables.size()];
        if (names.length == 1) {
            names[0] = variables.get(0).getName();
            return names;
        }
        if (names.length == 2) {
            String n0 = variables.get(0).getName();
            String n1 = variables.get(1).getName();
            if (n0.equals(n1)) {
                return null;
            }
            names[0] = n0;
            names[1] = n1;
            return names;
        }
        Set<String> seen = new HashSet<>(names.length * 2);
        for (int i = 0; i < names.length; i++) {
            String name = variables.get(i).getName();
            if (!seen.add(name)) {
                return null;
            }
            names[i] = name;
        }
        return names;
    }

    private static Segment[] provideMatchSegments(List<UriTemplateParser.Part> parts, List<UriMatchVariable> variables) {
        List<Segment> segments = new ArrayList<>();
        List<String> regexpVariables = new ArrayList<>();
        StringBuilder regexp = null;
        for (int i = 0; i < parts.size(); i++) {
            UriTemplateParser.Part part = parts.get(i);
            if (part instanceof UriTemplateParser.Literal literal) {
                if (regexp == null) {
                    segments.add(new Segment(SegmentType.LITERAL, literal.text(), null, null));
                } else {
                    regexp.append(Pattern.quote(literal.text()));
                }
            } else if (part instanceof UriTemplateParser.Expression expression) {
                if (regexp == null && allowPathSegment(expression, parts, i)) {
                    for (UriTemplateParser.Variable variable : expression.variables()) {
                        variables.add(new UriMatchVariable(
                                variable.name(),
                                variable.explode() ? '*' : '0',
                                expression.type().getOperator()
                            )
                        );
                        segments.add(new Segment(SegmentType.PATH, variable.name(), null, null));
                    }
                    continue;
                }
                if (regexp == null) {
                    regexp = new StringBuilder();
                }
                for (UriTemplateParser.Variable variable : expression.variables()) {
                    variables.add(new UriMatchVariable(
                            variable.name(),
                            variable.explode() ? '*' : '0',
                            expression.type().getOperator()
                        )
                    );
                    appendRegexp(regexp, expression.type(), variable, regexpVariables);
                }
            }
        }
        if (regexp != null) {
            segments.add(new Segment(SegmentType.REGEXP, null, Pattern.compile(regexp.toString()), regexpVariables.toArray(String[]::new)));
        }

        return segments.toArray(Segment[]::new);
    }

    private static boolean allowPathSegment(UriTemplateParser.Expression expression,
                                     List<UriTemplateParser.Part> parts,
                                     int index) {
        if (expression.type() != UriTemplateParser.ExpressionType.NONE) {
            return false; // Only this on is supported
        }
        if (!expression.variables().stream().allMatch(v -> v.modifier() == null)) {
            return false; // Cannot have any kind of pattern
        }
        if (parts.size() == index + 1) {
            return true; // Last path
        }
        if (parts.get(index + 1) instanceof UriTemplateParser.Literal literal && literal.text().startsWith("/")) {
            return true; // It can absorb everything till the next one
        }
        return false;
    }

    @SuppressWarnings("MissingSwitchDefault")
    private static void appendRegexp(StringBuilder regexpBuilder,
                                     UriTemplateParser.ExpressionType type,
                                     UriTemplateParser.Variable variable,
                                     List<String> variables) {

        switch (type) {
            case PATH_STYLE_PARAMETER_EXPANSION:
            case FORM_STYLE_PARAMETER_EXPANSION:
            case FORM_STYLE_QUERY_CONTINUATION:
            case FRAGMENT_EXPANSION:
                return; // Unsupported types
        }

        Integer limit = null;
        String pattern = null;
        String modifier = variable.modifier();
        if (StringUtils.isNotEmpty(modifier)) {
            try {
                limit = Integer.parseInt(modifier);
            } catch (Exception ignore) {
                // Ignore
            }
            if (limit == null) {
                pattern = modifier;
            }
        }

        // Code originally from UriMatchTemplate

        String operatorPrefix = "";
        String operatorQuantifier = "";
        String variableQuantifier = "+?)";
        String variablePattern = null;
        if (pattern != null) {
            char firstChar = pattern.charAt(0);
            if (firstChar == '?') {
                operatorQuantifier = "";
            } else {
                int patternLength = pattern.length();
                char lastChar = pattern.charAt(patternLength - 1);
                if (lastChar == '*' ||
                    (patternLength > 1 && lastChar == '?'
                        && (pattern.charAt(patternLength - 2) == '*' || pattern.charAt(patternLength - 2) == '+'))) {
                    operatorQuantifier = "?";
                }
                String s = (firstChar == '^') ? pattern.substring(1) : pattern;
                char operator = type.getOperator();
                if (operator == '/' || operator == '.') {
                    variablePattern = "(" + s + ")";
                } else {
                    operatorPrefix = "(";
                    variablePattern = s + ")";
                }
                variableQuantifier = StringUtils.EMPTY_STRING;
            }
        } else if (limit != null) {
            variableQuantifier = "{1," + limit + "})";
        }

        variables.add(variable.name());

        boolean operatorAppended = false;
        switch (type) {
            case LABEL_EXPANSION:
            case PATH_SEGMENT_EXPANSION:
                regexpBuilder
                    .append('(')
                    .append(operatorPrefix)
                    .append('\\')
                    .append(type.getOperator())
                    .append(operatorQuantifier);
                operatorAppended = true;
                // fall through
            case RESERVED_EXPANSION:
            case NONE:
                if (!operatorAppended) {
                    regexpBuilder.append('(').append(operatorPrefix);
                }
                if (variablePattern == null) {
                    if (type == UriTemplateParser.ExpressionType.RESERVED_EXPANSION) {
                        // Allow reserved characters. See https://tools.ietf.org/html/rfc6570#section-3.2.3
                        variablePattern = "([\\S]";
                    } else {
                        variablePattern = "([^/?#(!{)&;+]";
                    }
                }
                regexpBuilder
                    .append(variablePattern)
                    .append(variableQuantifier)
                    .append(')');
                break;
            default:
                throw new IllegalStateException("Unsupported regexp expression type: " + type);
        }
        if (type == UriTemplateParser.ExpressionType.PATH_SEGMENT_EXPANSION || pattern != null && pattern.equals("?")) {
            regexpBuilder.append('?');
        }
    }

    /**
     * Match the given URI string.
     *
     * @param uri The uRI
     * @return an optional match
     */
    @Override
    public Optional<UriMatchInfo> match(String uri) {
        return Optional.ofNullable(tryMatch(uri));
    }

    /**
     * Match the given URI string.
     *
     * @param uri The uRI
     * @return a match or null
     */
    @Nullable
    public UriMatchInfo tryMatch(String uri) {
        int length = uri.length();
        if (length > 1 && uri.charAt(length - 1) == '/') {
            uri = uri.substring(0, length - 1);
        }
        if (isRoot && isRoot(uri)) {
            if (rootMatchInfo == null) {
                rootMatchInfo = new DefaultUriMatchInfo(uri, Collections.emptyMap(), variables);
            }
            return rootMatchInfo;
        }
        // Remove any url parameters before matching
        int parameterIndex = uri.indexOf('?');
        if (parameterIndex > -1) {
            uri = uri.substring(0, parameterIndex);
            length = uri.length();
            if (length > 1 && uri.charAt(length - 1) == '/') {
                uri = uri.substring(0, length - 1);
            }
        }
        if (!hasVariables) {
            if (uri.equals(templateString)) {
                if (exactMatchInfo == null) {
                    exactMatchInfo = new DefaultUriMatchInfo(uri, Collections.emptyMap(), variables);
                }
                return exactMatchInfo;
            }
            return null;
        }
        Map<String, Object> variableMap;
        if (uniquePathVariableNames != null) {
            variableMap = matchPathVariables(uri, uniquePathVariableNames);
            if (variableMap == null) {
                return null;
            }
        } else {
            // Match first without allocating; only a successful match builds the variable map
            Matcher regexpMatcher = matchSegments(uri);
            if (regexpMatcher == null) {
                return null;
            }
            if (variables.size() == 1 && regexpMatcher == NO_REGEXP_MATCH) {
                variableMap = collectSinglePathVariable(uri);
            } else {
                variableMap = CollectionUtils.newLinkedHashMap(variables.size());
                collectVariables(uri, regexpMatcher, variableMap);
            }
        }
        Map<String, UriMatchVariable> byName = this.variableMap;
        if (byName == null) {
            byName = DefaultUriMatchInfo.variableMap(variables);
            this.variableMap = byName;
        }
        return new DefaultUriMatchInfo(uri, variableMap, variables, byName);
    }

    private @Nullable Map<String, Object> matchPathVariables(String uri, String[] names) {
        int length = uri.length();
        int pos = 0;
        if (names.length == 1) {
            int s0 = -1;
            int e0 = -1;
            for (int i = 0; i < segments.length; i++) {
                Segment segment = segments[i];
                if (segment.type == SegmentType.LITERAL) {
                    if (!uri.startsWith(segment.value, pos)) {
                        return null;
                    }
                    pos += segment.value.length();
                } else {
                    int end = readText(uri, pos, i + 1 != segments.length);
                    if (end <= pos || decodesToDotSegment(uri, pos, end) || startsWithEncodedSeparator(uri, pos)) {
                        return null;
                    }
                    s0 = pos;
                    e0 = end;
                    pos = end;
                }
            }
            if (pos != length || s0 < 0) {
                return null;
            }
            return Collections.singletonMap(names[0], uri.substring(s0, e0));
        }
        if (names.length == 2) {
            int s0 = -1;
            int e0 = -1;
            int s1 = -1;
            int e1 = -1;
            for (int i = 0; i < segments.length; i++) {
                Segment segment = segments[i];
                if (segment.type == SegmentType.LITERAL) {
                    if (!uri.startsWith(segment.value, pos)) {
                        return null;
                    }
                    pos += segment.value.length();
                } else {
                    int end = readText(uri, pos, i + 1 != segments.length);
                    if (end <= pos || decodesToDotSegment(uri, pos, end) || startsWithEncodedSeparator(uri, pos)) {
                        return null;
                    }
                    if (s0 < 0) {
                        s0 = pos;
                        e0 = end;
                    } else {
                        s1 = pos;
                        e1 = end;
                    }
                    pos = end;
                }
            }
            if (pos != length || s1 < 0) {
                return null;
            }
            return new TwoVariableMap(names[0], uri.substring(s0, e0), names[1], uri.substring(s1, e1));
        }
        // allocated once a variable is reached, so that a miss on the leading literal allocates nothing
        int[] bounds = null;
        int vi = 0;
        for (int i = 0; i < segments.length; i++) {
            Segment segment = segments[i];
            if (segment.type == SegmentType.LITERAL) {
                if (!uri.startsWith(segment.value, pos)) {
                    return null;
                }
                pos += segment.value.length();
            } else {
                int end = readText(uri, pos, i + 1 != segments.length);
                if (end <= pos || decodesToDotSegment(uri, pos, end) || startsWithEncodedSeparator(uri, pos)) {
                    return null;
                }
                if (bounds == null) {
                    bounds = new int[names.length * 2];
                }
                bounds[vi++] = pos;
                bounds[vi++] = end;
                pos = end;
            }
        }
        if (pos != length || bounds == null || vi != bounds.length) {
            return null;
        }
        Object[] values = new Object[names.length];
        for (int i = 0; i < names.length; i++) {
            values[i] = uri.substring(bounds[i * 2], bounds[i * 2 + 1]);
        }
        return new ArrayVariableMap(names, values);
    }

    private Map<String, Object> collectSinglePathVariable(String uri) {
        int pos = 0;
        for (int i = 0; i < segments.length; i++) {
            Segment segment = segments[i];
            if (segment.type == SegmentType.LITERAL) {
                pos += segment.value.length();
            } else {
                int end = readText(uri, pos, i + 1 != segments.length);
                return Collections.singletonMap(segment.value, uri.substring(pos, end));
            }
        }
        return Collections.emptyMap();
    }

    /**
     * Matches the URI against the segments without extracting the variable values.
     *
     * @param uri The URI
     * @return {@code null} if the URI doesn't match, the matched regexp matcher if the template ends with a regexp segment,
     * otherwise {@link #NO_REGEXP_MATCH}
     */
    @Nullable
    private Matcher matchSegments(String uri) {
        int length = uri.length();
        int pos = 0;
        for (int i = 0; i < segments.length; i++) {
            Segment segment = segments[i];
            switch (segment.type) {
                case LITERAL -> {
                    if (uri.startsWith(segment.value, pos)) {
                        pos += segment.value.length();
                    } else {
                        return null;
                    }
                }
                case PATH -> {
                    boolean requiresSlash = i + 1 != segments.length;
                    int end = readText(uri, pos, requiresSlash);
                    if (end > pos) { // Deny empty path
                        if (decodesToDotSegment(uri, pos, end) || startsWithEncodedSeparator(uri, pos)) {
                            // the handler receives the decoded value, an encoded separator may be part of it
                            // (see the raw values of a route), but never to climb out of the segment
                            return null;
                        }
                        pos = end;
                    } else {
                        return null;
                    }
                }
                case REGEXP -> {
                    Matcher matcher = segment.pattern.matcher(uri);
                    matcher.region(pos, length);
                    if (!matcher.matches()) {
                        return null;
                    }
                    if (uri.indexOf('%', pos) != -1
                        && (!matchesDecoded(segment, uri.substring(pos), matcher)
                            || needsSeparatorCheck(segment, uri, pos, length, matcher) && !matchesWithSeparators(segment, uri.substring(pos), matcher))) {
                        // the handler receives the decoded values: an encoded backslash must still satisfy
                        // the template, and an encoded slash may be part of them (see the raw values of a
                        // route), but never to climb out of a template that does not take a slash itself
                        return null;
                    }
                    return matcher;
                }
                default -> throw new IllegalStateException("Unsupported segment type: " + segment.type);
            }
        }
        return pos == length ? NO_REGEXP_MATCH : null;
    }

    private void collectVariables(String uri, Matcher regexpMatcher, Map<String, Object> variableMap) {
        int pos = 0;
        for (int i = 0; i < segments.length; i++) {
            Segment segment = segments[i];
            switch (segment.type) {
                case LITERAL -> pos += segment.value.length();
                case PATH -> {
                    int end = readText(uri, pos, i + 1 != segments.length);
                    variableMap.put(segment.value, uri.substring(pos, end));
                    pos = end;
                }
                case REGEXP -> {
                    int groupInx = 2;
                    for (String matchingVariable : segment.regexpVariables) {
                        variableMap.put(matchingVariable, regexpMatcher.group(groupInx));
                        groupInx += 2;
                    }
                    return;
                }
                default -> throw new IllegalStateException("Unsupported segment type: " + segment.type);
            }
        }
    }

    private static boolean decodesToDotSegment(String uri, int from, int to) {
        int percent = uri.indexOf('%', from);
        if (percent == -1 || percent >= to) {
            return false;
        }
        String raw = uri.substring(from, to);
        String decoded = decodeSeparators(raw);
        if (decoded.length() == raw.length()) {
            // no encoded separator: a literal one is matched by the template as it is
            return false;
        }
        for (String part : decoded.split("[/\\\\]", -1)) {
            String name = part.replace("%2E", ".").replace("%2e", ".");
            if (name.equals(".") || name.equals("..")) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithEncodedSeparator(String uri, int pos) {
        // a decoded value that starts with a separator is an absolute path, e.g. for Path.resolve
        return uri.regionMatches(true, pos, "%2F", 0, 3) || uri.regionMatches(true, pos, "%5C", 0, 3);
    }

    private static boolean needsSeparatorCheck(Segment segment, String uri, int pos, int length, Matcher rawMatcher) {
        if (decodesToDotSegment(uri, pos, length)) {
            return true;
        }
        int groupInx = 2;
        for (int i = 0; i < segment.regexpVariables.length; i++) {
            int start = rawMatcher.start(groupInx);
            if (start != -1 && startsWithEncodedSeparator(uri, start)) {
                return true;
            }
            groupInx += 2;
        }
        return false;
    }

    /**
     * Whether the template matches the value with its separators decoded, binding each variable
     * to its decoded raw value: a dot segment or an absolute path must not span the variables.
     */
    private static boolean matchesWithSeparators(Segment segment, String uri, Matcher rawMatcher) {
        Matcher decodedMatcher = segment.pattern.matcher(decodeSeparators(uri));
        if (!decodedMatcher.matches()) {
            return false;
        }
        int groupInx = 2;
        for (int i = 0; i < segment.regexpVariables.length; i++) {
            String rawGroup = rawMatcher.group(groupInx);
            String decodedGroup = decodedMatcher.group(groupInx);
            if (rawGroup == null ? decodedGroup != null : !Objects.equals(decodeSeparators(rawGroup), decodedGroup)) {
                return false;
            }
            groupInx += 2;
        }
        return true;
    }

    private static boolean matchesDecoded(Segment segment, String uri, Matcher rawMatcher) {
        String decodedUri = decodeBackslashes(uri);
        Matcher decodedMatcher = segment.pattern.matcher(decodedUri);
        if (!decodedMatcher.matches()) {
            return false;
        }
        int groupInx = 2;
        for (int i = 0; i < segment.regexpVariables.length; i++) {
            String rawGroup = rawMatcher.group(groupInx);
            String decodedGroup = decodedMatcher.group(groupInx);
            if (rawGroup == null ? decodedGroup != null : !Objects.equals(decodeBackslashes(rawGroup), decodedGroup)) {
                return false;
            }
            groupInx += 2;
        }
        return true;
    }

    /**
     * Decode the percent-encoded path separators of a value, which a template must not see
     * encoded when the handler receives them decoded.
     *
     * @param value The raw value
     * @return The value with {@code %2F} and {@code %5C} decoded
     */
    private static String decodeSeparators(String value) {
        return value.replace("%2F", "/").replace("%2f", "/").replace("%5C", "\\").replace("%5c", "\\");
    }

    /**
     * @param value The raw value
     * @return The value with {@code %5C} decoded
     */
    private static String decodeBackslashes(String value) {
        return value.replace("%5C", "\\").replace("%5c", "\\");
    }

    private static int readText(String input, int from, boolean requiresSlash) {
        // NOTE: Micronaut doesn't allow some of the character in the path value
        int length = input.length();
        for (int i = from; i < length; i++) {
            char c = input.charAt(i);
            if (requiresSlash && c == '/') {
                return i;
            }
            if (rejectCharacter(c, input, i)) {
                return -1;
            }
        }
        return length;
    }

    private static boolean rejectCharacter(char c, String input, int i) {
        switch (c) {
            case '/':
            case '?':
            case '{':
            case '}':
            case '&':
            case ';':
            case '+':
                return true;
            case '#':
                if (i + 1 < input.length()) {
                    c = input.charAt(i + 1);
                    if (c != '{') {
                        return true;
                    }
                }
                return false;
            default:
                return false;
        }
    }

    /**
     * Nests another URI template with this template.
     *
     * @param uriTemplate The URI template. If it does not begin with forward slash it will automatically be appended with forward slash
     * @return The new URI template
     */
    public UriTemplateMatcher nest(CharSequence uriTemplate) {
        List<UriTemplateParser.Part> newParts = UriTemplateParser.parse(uriTemplate.toString());
        return new UriTemplateMatcher(templateString + uriTemplate, UriTemplateParser.concat(parts, newParts));
    }

    /**
     * Returns the path string excluding any query variables.
     *
     * @return The path string
     */
    public String toPathString() {
        StringBuilder builder = new StringBuilder();
        visitParts(parts, new UriTemplateParser.PartVisitor() {
            @Override
            public void visitLiteral(String literal) {
                builder.append(literal);
            }

            @Override
            public void visitExpression(UriTemplateParser.ExpressionType type, List<UriTemplateParser.Variable> variables) {
                builder.append('{');
                if (type != UriTemplateParser.ExpressionType.NONE) {
                    builder.append(type.getOperator());
                }
                for (Iterator<UriTemplateParser.Variable> iterator = variables.iterator(); iterator.hasNext(); ) {
                    UriTemplateParser.Variable variable = iterator.next();
                    builder.append(variable.name());
                    if (variable.explode()) {
                        builder.append('*');
                    }
                    if (variable.modifier() != null) {
                        builder.append(':');
                        builder.append(variable.modifier());
                    }
                    if (iterator.hasNext()) {
                        builder.append(',');
                    }
                }
                builder.append('}');
            }
        });
        return builder.toString();
    }

    /**
     * Expand the string with the given parameters.
     *
     * @param parameters The parameters
     * @return The expanded URI
     */
    public String expand(Map<String, Object> parameters) {
        UriTemplateExpander uriTemplateExpander = new UriTemplateExpander(parameters);
        visitParts(parts, uriTemplateExpander);
        return uriTemplateExpander.toString();
    }

    @Override
    public int compareTo(UriTemplateMatcher o) {
        if (this == o) {
            return 0;
        }

        OrderFacts thisFacts = orderFacts();
        OrderFacts thatFacts = o.orderFacts();

        // using that.compareTo because more raw length should have higher precedence
        int rawCompare = Integer.compare(thatFacts.rawLength(), thisFacts.rawLength());
        if (rawCompare == 0) {
            int variableCompare = Integer.compare(thisFacts.variableCount(), thatFacts.variableCount());
            if (variableCompare == 0) {
                // fewer variables constrained by a regular expression is more specific
                return Integer.compare(thisFacts.patternVariableCount(), thatFacts.patternVariableCount());
            }
            return variableCompare;
        }
        return rawCompare;
    }

    @Override
    public String toString() {
        return toPathString();
    }

    private static void visitParts(List<UriTemplateParser.Part> parts, UriTemplateParser.PartVisitor visitor) {
        for (UriTemplateParser.Part part : parts) {
            part.visit(visitor);
        }
    }

    /**
     * A literal that every URI this template matches starts with, once the URI is normalised with
     * {@link #normalizeForMatching(String)}. Routers use it to skip templates that cannot match.
     *
     * @return The prefix, or an empty string if there is none
     * @since 5.3.0
     */
    public String getRequiredPrefix() {
        if (isRoot) {
            return "";
        }
        if (variables.isEmpty()) {
            // matched by equality
            return templateString;
        }
        if (segments.length > 0 && segments[0].type == SegmentType.LITERAL) {
            return segments[0].value;
        }
        return "";
    }

    /**
     * @return The length of the literal parts, the first key of the order of templates, see
     * {@link #compareTo(UriTemplateMatcher)}
     * @since 5.3.0
     */
    public int getRawLength() {
        return orderFacts().rawLength();
    }

    /**
     * @return The number of path variables, the second key of the order of templates, see
     * {@link #compareTo(UriTemplateMatcher)}
     * @since 5.3.0
     */
    public int getPathVariableCount() {
        return orderFacts().variableCount();
    }

    /**
     * The number of path variables constrained by a regular expression, e.g. {@code {id:.+}}: the
     * third key of the order of templates, see {@link #compareTo(UriTemplateMatcher)}. Among
     * templates with the same literal length and number of variables, the one with fewer such
     * variables sorts first, so {@code /t/{id}} is ordered before {@code /t/{id:.+}}. It only
     * orders templates: a request that both match stays ambiguous. A
     * numeric modifier, e.g. {@code {id:3}}, limits the length of the value and is not a
     * regular expression: it is not counted.
     *
     * @return The number of path variables with a regular expression
     * @since 5.3.0
     */
    public int getPatternVariableCount() {
        return orderFacts().patternVariableCount();
    }

    /**
     * @return The facts of the order of templates, computed once: the router reads them to order its routes
     */
    private OrderFacts orderFacts() {
        OrderFacts facts = orderFacts;
        if (facts == null) {
            // an immutable record: a race computes it twice, never half
            PathEvaluator evaluator = new PathEvaluator();
            visitParts(parts, evaluator);
            facts = new OrderFacts(evaluator.rawLength, evaluator.variableCount, evaluator.patternVariableCount);
            orderFacts = facts;
        }
        return facts;
    }

    /**
     * Whether the modifier of a variable is a regular expression, rather than a numeric length
     * limit, see {@link #getPatternVariableCount()}.
     *
     * @param modifier The modifier
     * @return Whether it is a regular expression
     */
    private static boolean isPatternModifier(@Nullable String modifier) {
        if (StringUtils.isEmpty(modifier)) {
            return false;
        }
        // the same interpretation as the matcher: a modifier that parses as a number is a limit
        try {
            Integer.parseInt(modifier);
            return false;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /**
     * Normalise a URI the way {@link #tryMatch(String)} does before it matches the segments: the
     * query and a trailing slash are removed.
     *
     * @param uri The URI
     * @return The normalised URI
     * @since 5.3.0
     */
    public static String normalizeForMatching(String uri) {
        int parameterIndex = uri.indexOf('?');
        if (parameterIndex > -1) {
            uri = uri.substring(0, parameterIndex);
        }
        int length = uri.length();
        if (length > 1 && uri.charAt(length - 1) == '/') {
            uri = uri.substring(0, length - 1);
        }
        return uri;
    }

    private boolean isRoot(String uri) {
        int length = uri.length();
        return length == 0 || length == 1 && uri.charAt(0) == '/';
    }

    /**
     * /**
     * Create a new {@link UriTemplate} for the given URI.
     *
     * @param uri The URI
     * @return The template
     */
    public static UriTemplateMatcher of(String uri) {
        return new UriTemplateMatcher(uri);
    }

    /**
     * The facts of the order of templates.
     *
     * @param rawLength            The length of the literal parts
     * @param variableCount        The number of path variables
     * @param patternVariableCount The number of path variables with a regular expression
     */
    private record OrderFacts(int rawLength, int variableCount, int patternVariableCount) {
    }

    private static final class PathEvaluator implements UriTemplateParser.PartVisitor {

        int variableCount = 0;
        int patternVariableCount = 0;
        int rawLength = 0;

        @Override
        public void visitLiteral(String literal) {
            rawLength += literal.length();
        }

        @Override
        public void visitExpression(UriTemplateParser.ExpressionType type, List<UriTemplateParser.Variable> variables) {
            if (!type.isQueryPart()) {
                variableCount += variables.size();
                for (UriTemplateParser.Variable variable : variables) {
                    if (isPatternModifier(variable.modifier())) {
                        patternVariableCount++;
                    }
                }
            }
        }
    }

    private record Segment(SegmentType type, String value,
                           @Nullable Pattern pattern, @Nullable String[] regexpVariables) {
    }

    private enum SegmentType {
        LITERAL, PATH, REGEXP
    }

    /**
     * Compact insertion-ordered unmodifiable map for two unique non-null path variables.
     */
    private static final class TwoVariableMap extends AbstractMap<String, Object> {
        private final String k0;
        private final Object v0;
        private final String k1;
        private final Object v1;

        TwoVariableMap(String k0, Object v0, String k1, Object v1) {
            this.k0 = k0;
            this.v0 = v0;
            this.k1 = k1;
            this.v1 = v1;
        }

        @Override
        public int size() {
            return 2;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean containsKey(Object key) {
            return k0.equals(key) || k1.equals(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return v0.equals(value) || v1.equals(value);
        }

        @Override
        public @Nullable Object get(Object key) {
            if (k0.equals(key)) {
                return v0;
            }
            if (k1.equals(key)) {
                return v1;
            }
            return null;
        }

        @Override
        public void forEach(BiConsumer<? super String, ? super Object> action) {
            action.accept(k0, v0);
            action.accept(k1, v1);
        }

        @Override
        public Collection<Object> values() {
            return List.of(v0, v1);
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<String, Object>> iterator() {
                    return new Iterator<>() {
                        private int index;

                        @Override
                        public boolean hasNext() {
                            return index < 2;
                        }

                        @Override
                        public Entry<String, Object> next() {
                            if (index == 0) {
                                index = 1;
                                return Map.entry(k0, v0);
                            }
                            if (index == 1) {
                                index = 2;
                                return Map.entry(k1, v1);
                            }
                            throw new NoSuchElementException();
                        }
                    };
                }

                @Override
                public int size() {
                    return 2;
                }
            };
        }
    }

    /**
     * Compact insertion-ordered unmodifiable map for 3+ unique non-null path variables.
     */
    private static final class ArrayVariableMap extends AbstractMap<String, Object> {
        private final String[] keys;
        private final Object[] variableValues;

        ArrayVariableMap(String[] keys, Object[] variableValues) {
            this.keys = keys;
            this.variableValues = variableValues;
        }

        @Override
        public int size() {
            return keys.length;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean containsKey(Object key) {
            for (String k : keys) {
                if (k.equals(key)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean containsValue(Object value) {
            for (Object v : variableValues) {
                if (v.equals(value)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public @Nullable Object get(Object key) {
            for (int i = 0; i < keys.length; i++) {
                if (keys[i].equals(key)) {
                    return variableValues[i];
                }
            }
            return null;
        }

        @Override
        public void forEach(BiConsumer<? super String, ? super Object> action) {
            for (int i = 0; i < keys.length; i++) {
                action.accept(keys[i], variableValues[i]);
            }
        }

        @Override
        public Collection<Object> values() {
            return Collections.unmodifiableList(Arrays.asList(variableValues));
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<String, Object>> iterator() {
                    return new Iterator<>() {
                        private int index;

                        @Override
                        public boolean hasNext() {
                            return index < keys.length;
                        }

                        @Override
                        public Entry<String, Object> next() {
                            int i = index;
                            if (i >= keys.length) {
                                throw new NoSuchElementException();
                            }
                            index = i + 1;
                            return Map.entry(keys[i], variableValues[i]);
                        }
                    };
                }

                @Override
                public int size() {
                    return keys.length;
                }
            };
        }
    }

}
