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
package io.micronaut.context.env;

import io.micronaut.context.env.exp.RandomPropertyExpressionResolver;
import io.micronaut.context.exceptions.ConfigurationException;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.PropertyResolver;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The default {@link PropertyPlaceholderResolver}.
 *
 * @author graemerocher
 * @since 1.0
 */
public class DefaultPropertyPlaceholderResolver implements PropertyPlaceholderResolver, AutoCloseable {

    /**
     * Prefix for placeholder in properties.
     */
    public static final String PREFIX = "${";

    /**
     * Suffix for placeholder in properties.
     */
    public static final String SUFFIX = "}";

    private static final Pattern ESCAPE_SEQUENCE = Pattern.compile("(.+)?:`([^`]+?)`");
    private static final List<PropertyExpressionResolver> DEFAULT_EXPRESSION_RESOLVERS = List.of(
        new RandomPropertyExpressionResolver()
    );
    private static final char COLON = ':';

    private final PropertyResolver environment;
    private final ConversionService conversionService;
    private final String prefix;
    @Nullable
    private final ClassLoader classLoader;
    @Nullable
    @SuppressWarnings("java:S3077") // holds an immutable List.copyOf of the loaded resolvers, published once under double checked locking
    private volatile Collection<PropertyExpressionResolver> expressionResolvers;

    /**
     * @param environment The property resolver for the environment
     * @param conversionService The conversion service
     */
    public DefaultPropertyPlaceholderResolver(PropertyResolver environment, ConversionService conversionService) {
        this(environment, conversionService, null);
    }

    /**
     * @param environment The property resolver for the environment
     * @param conversionService The conversion service
     * @param classLoader The class loader to use for expression resolver service loading
     */
    public DefaultPropertyPlaceholderResolver(PropertyResolver environment, ConversionService conversionService, @Nullable ClassLoader classLoader) {
        this.environment = environment;
        this.conversionService = conversionService;
        this.prefix = PREFIX;
        this.classLoader = classLoader;
    }

    private Collection<PropertyExpressionResolver> getExpressionResolvers() {
        Collection<PropertyExpressionResolver> exResolvers = this.expressionResolvers;
        if (exResolvers == null) {
            synchronized (this) { // double check
                exResolvers = this.expressionResolvers;
                if (exResolvers == null) {
                    var loaded = new ArrayList<>(DEFAULT_EXPRESSION_RESOLVERS);
                    ClassLoader classLoader = this.classLoader != null ? this.classLoader :
                        (environment instanceof Environment e) ? e.getClassLoader() : environment.getClass().getClassLoader();
                    SoftServiceLoader.load(PropertyExpressionResolver.class, classLoader).collectAll(loaded);
                    exResolvers = List.copyOf(loaded);
                    this.expressionResolvers = exResolvers;
                }
            }
        }
        return exResolvers;
    }

    @Override
    public String getPrefix() {
        return this.prefix;
    }

    @Override
    public Optional<String> resolvePlaceholders(String str) {
        if (str.indexOf(PREFIX) == -1) {
            return Optional.of(str);
        }
        List<Segment> segments = buildSegments(str, false);
        StringBuilder value = new StringBuilder(str.length());
        for (Segment segment: segments) {
            Optional<String> resolved = segment.findValue(String.class);
            if (resolved.isPresent()) {
                value.append(resolved.get());
            } else {
                return Optional.empty();
            }
        }
        return Optional.of(value.toString());
    }

    @Override
    public String resolveRequiredPlaceholders(String str) throws ConfigurationException {
        if (str.indexOf(PREFIX) == -1) {
            return str;
        }
        List<Segment> segments = buildSegments(str);
        return resolveRequiredPlaceholdersString(segments);
    }

    @Override
    public Object resolveRequiredPlaceholdersObject(String str) throws ConfigurationException {
        if (str.indexOf(PREFIX) == -1) {
            return str;
        }
        List<Segment> segments = buildSegments(str);
        return resolveRequiredPlaceholdersObject(segments);
    }

    /**
     * Resolves the placeholders of a property's text as {@link #resolveRequiredPlaceholdersObject(String)}
     * does, but looks the properties they name up in the given resolver. A lookup passes a resolver
     * that reads the same properties it read the text from, so that a refresh published meanwhile
     * cannot mix in values of the new properties. The expression resolvers that remember what an
     * expression resolves to keep it in the given memory.
     *
     * @param str     The text
     * @param lookups Where the properties that the placeholders name are looked up
     * @param memory  The memory of the expressions of the text, {@code null} if nothing is remembered
     * @return The resolved value
     * @throws ConfigurationException If the placeholders cannot be resolved
     */
    Object resolveRequiredPlaceholdersObject(String str, PropertyResolver lookups, @Nullable PlaceholderMemory memory) throws ConfigurationException {
        if (str.indexOf(PREFIX) == -1) {
            return str;
        }
        List<Segment> segments = buildSegments(str, true, lookups, memory);
        return resolveRequiredPlaceholdersObject(segments);
    }

    private static Object resolveRequiredPlaceholdersObject(List<Segment> segments) {
        if (segments.size() == 1) {
            return segments.getFirst().getValue(Object.class);
        }
        return resolveRequiredPlaceholdersString(segments);
    }

    private static String resolveRequiredPlaceholdersString(List<Segment> segments) {
        StringBuilder value = new StringBuilder();
        for (Segment segment: segments) {
            value.append(segment.getValue(String.class));
        }
        return value.toString();
    }

    @Override
    public <T> T resolveRequiredPlaceholder(String str, Class<T> type) throws ConfigurationException {
        List<Segment> segments = buildSegments(str);
        if (segments.size() == 1) {
            return segments.getFirst().getValue(type);
        } else {
            throw new ConfigurationException("Cannot convert a multi segment placeholder to a specified type");
        }
    }

    @Override
    public <T> Optional<T> resolveOptionalPlaceholder(String str, Class<T> type) throws ConfigurationException {
        List<Segment> segments = buildSegments(str, false);
        if (segments.size() == 1) {
            return segments.getFirst().findValue(type);
        } else {
            return Optional.empty();
        }
    }

    /**
     * Split a placeholder value into logic segments.
     *
     * @param str The placeholder
     * @return The list of segments
     */
    public List<Segment> buildSegments(String str) {
        return buildSegments(str, true);
    }

    /**
     * Split a placeholder value into logic segments.
     *
     * @param str The placeholder
     * @param failOnIncomplete True if should fail on incomplete placeholder, empty list will be returned otherwise
     * @return The list of segments
     * @since 4.2.0
     */
    @Internal
    public List<Segment> buildSegments(String str, boolean failOnIncomplete) {
        return buildSegments(str, failOnIncomplete, null, null);
    }

    /**
     * Split a placeholder value into logic segments.
     *
     * @param str The placeholder
     * @param failOnIncomplete True if should fail on incomplete placeholder, empty list will be returned otherwise
     * @param lookups Where the properties that the placeholders name are looked up, {@code null} for the environment
     * @param memory The memory of the expressions of the text, {@code null} if nothing is remembered
     * @return The list of segments
     */
    private List<Segment> buildSegments(String str, boolean failOnIncomplete, @Nullable PropertyResolver lookups, @Nullable PlaceholderMemory memory) {
        int i = str.indexOf(PREFIX);
        if (i == -1) {
            return str.isEmpty() ? List.of() : List.of(new RawSegment(str));
        }
        List<Segment> segments = new ArrayList<>(4);
        int pos = 0;
        int len = str.length();
        while (i > -1) {
            // the text before the prefix
            if (i > pos) {
                segments.add(new RawSegment(str.substring(pos, i)));
            }
            int exprStart = i + PREFIX.length();
            int suffixIdx = str.indexOf(SUFFIX, exprStart);
            if (suffixIdx > -1) {
                String expr = str.substring(exprStart, suffixIdx).trim();
                segments.add(new PlaceholderSegment(expr, lookups, memory, segments.size()));
                pos = suffixIdx + SUFFIX.length();
            } else if (failOnIncomplete) {
                throw new ConfigurationException("Incomplete placeholder definitions detected: " + str);
            } else {
                return List.of();
            }
            i = str.indexOf(PREFIX, pos);
        }
        if (pos < len) {
            segments.add(new RawSegment(str.substring(pos)));
        }
        return segments;
    }

    /**
     * Resolves a single expression.
     *
     * @param context The context of the expression
     * @param expression The expression
     * @param type The class
     * @param <T> The type the expression should be converted to
     * @return The resolved and converted expression
     */
    @Nullable
    protected <T> T resolveExpression(String context, String expression, Class<T> type) {
        return resolveExpression(context, expression, type, environment, null);
    }

    /**
     * Resolves a single expression, which the expression resolvers that remember what an
     * expression resolves to keep in the given memory.
     *
     * @param context The context of the expression
     * @param expression The expression
     * @param type The class
     * @param lookups Where the property that the expression names is looked up
     * @param memory The memory of the expression, {@code null} if nothing is remembered
     * @param <T> The type the expression should be converted to
     * @return The resolved and converted expression
     */
    @Nullable
    private <T> T resolveExpression(String context, String expression, Class<T> type, PropertyResolver lookups,
                                    RememberingPropertyExpressionResolver.@Nullable Memory memory) {
        for (PropertyExpressionResolver expressionResolver : getExpressionResolvers()) {
            Optional<T> value = memory != null && expressionResolver instanceof RememberingPropertyExpressionResolver remembering
                ? remembering.resolve(lookups, conversionService, expression, type, memory)
                : expressionResolver.resolve(lookups, conversionService, expression, type);
            if (value.isPresent()) {
                return value.get();
            }
        }
        if (lookups.containsProperty(expression)) {
            return lookups.getProperty(expression, type)
                    .orElseThrow(() ->
                            new ConfigurationException("Could not resolve expression: [" + expression + "] in placeholder ${" + context + "}"));
        }
        if (NameUtils.isEnvironmentName(expression)) {
            String envVar = CachedEnvironment.getenv(expression);
            if (StringUtils.isNotEmpty(envVar)) {
                return conversionService.convert(envVar, type)
                        .orElseThrow(() ->
                                new ConfigurationException("Could not resolve expression: [" + expression + "] in placeholder ${" + context + "}"));
            }
        }
        return null;
    }

    /**
     * Resolves a single optional expression.
     *
     * @param expression The expression
     * @param type The class
     * @param <T> The type the expression should be converted to
     * @return The resolved and converted expression
     */
    private <T> Optional<T> resolveOptionalExpression(String expression, Class<T> type) {
        for (PropertyExpressionResolver expressionResolver : getExpressionResolvers()) {
            Optional<T> value = expressionResolver.resolve(environment, conversionService, expression, type);
            if (value.isPresent()) {
                return value;
            }
        }
        Optional<T> property = environment.getProperty(expression, type);
        if (property.isPresent()) {
            return property;
        }
        if (NameUtils.isEnvironmentName(expression)) {
            String envVar = CachedEnvironment.getenv(expression);
            if (StringUtils.isNotEmpty(envVar)) {
                return conversionService.convert(envVar, type);
            }
        }
        return Optional.empty();
    }

    @Override
    public void close() throws Exception {
        if (expressionResolvers != null) {
            for (PropertyExpressionResolver expressionResolver : expressionResolvers) {
                if (expressionResolver instanceof AutoCloseable closeable) {
                    closeable.close();
                }
            }
        }
    }

    /**
     * Where the expressions of the placeholders of a property's text keep what they resolve to,
     * for the {@link RememberingPropertyExpressionResolver}s.
     */
    @FunctionalInterface
    interface PlaceholderMemory {

        /**
         * The memory of an expression of the text.
         *
         * @param placeholder The index of the placeholder among the segments of the text
         * @param expression  The index of the expression among those of the placeholder
         * @return The memory of the expression
         */
        RememberingPropertyExpressionResolver.Memory forExpression(int placeholder, int expression);
    }

    /**
     * A segment of placeholder resolution.
     *
     * @author James Kleeh
     * @since 1.1.0
     */
    public interface Segment {

        /**
         * Returns the value of a given segment converted to
         * the provided type.
         *
         * @param type The class
         * @param <T> The type to convert the value to
         * @return The converted value
         * @throws ConfigurationException If any error occurs
         */
       <T> T getValue(Class<T> type) throws ConfigurationException;

        /**
         * Returns the optional value of a given segment converted to
         * the provided type. Any conversions errors are ignored.
         *
         * @param type The class
         * @param <T> The type to convert the value to
         * @return The converted optional value
         * @since 4.2.0
         */
       default <T> Optional<T> findValue(Class<T> type) {
           try {
               return Optional.of(getValue(type));
           } catch (ConfigurationException e) {
               return Optional.empty();
           }
       }
    }

    /**
     * A segment that represents static text.
     *
     * @author James Kleeh
     * @since 1.1.0
     */
    public class RawSegment implements Segment {

        private final String text;

        /**
         * Default constructor.
         *
         * @param text The static text
         */
        RawSegment(String text) {
            this.text = text;
        }

        @Override
        public <T> T getValue(Class<T> type) throws ConfigurationException {
            if (type.isInstance(text)) {
                return (T) text;
            } else {
                return conversionService.convert(text, type)
                        .orElseThrow(() ->
                                new ConfigurationException("Could not convert: [" + text + "] to the required type: [" + type.getName() + "]"));
            }
        }

        @Override
        public <T> Optional<T> findValue(Class<T> type) {
            if (type.isInstance(text)) {
                return Optional.of((T) text);
            } else {
                return Optional.empty();
            }
        }
    }

    /**
     * A segment that represents one or more expressions
     * that should be searched for in the environment.
     *
     * @author James Kleeh
     * @since 1.1.0
     */
    public class PlaceholderSegment implements Segment {

        private final String placeholder;
        private final List<String> expressions = new ArrayList<>();
        @Nullable
        private String defaultValue;
        @Nullable
        private final PropertyResolver lookups;
        @Nullable
        private final PlaceholderMemory memory;
        private final int index;

        /**
         * Default constructor.
         *
         * @param placeholder The placeholder value without
         *                    any prefix or suffix
         */
        PlaceholderSegment(String placeholder) {
            this(placeholder, null, null, 0);
        }

        /**
         * @param placeholder The placeholder value without any prefix or suffix
         * @param lookups     Where the properties that the expressions name are looked up, {@code null} for the environment
         * @param memory      The memory of the expressions of the text, {@code null} if nothing is remembered
         * @param index       The index of the placeholder among the segments of the text
         */
        PlaceholderSegment(String placeholder, @Nullable PropertyResolver lookups, @Nullable PlaceholderMemory memory, int index) {
            this.placeholder = placeholder;
            this.lookups = lookups;
            this.memory = memory;
            this.index = index;
            findExpressions(placeholder);
        }

        /**
         * @return The list of expressions that may be looked
         * up in the environment
         */
        public List<String> getExpressions() {
            return Collections.unmodifiableList(expressions);
        }

        @Override
        public <T> T getValue(Class<T> type) throws ConfigurationException {
            for (int i = 0; i < expressions.size(); i++) {
                String expression = expressions.get(i);
                // the expressions are resolved in order, so one is only resolved if those before it are not set
                T value;
                if (lookups == null && memory == null) {
                    value = resolveExpression(placeholder, expression, type);
                } else {
                    PropertyResolver from = lookups != null ? lookups : environment;
                    value = resolveExpression(placeholder, expression, type, from, memory != null ? memory.forExpression(index, i) : null);
                }
                if (value != null) {
                    return value;
                }
            }
            if (defaultValue != null) {
                return conversionService.convert(defaultValue, type)
                        .orElseThrow(() ->
                                new ConfigurationException("Could not convert default value [%s] in placeholder ${%s}".formatted(defaultValue, placeholder)));
            } else {
                throw new ConfigurationException("Could not resolve placeholder ${" + placeholder + "}");
            }
        }

        @Override
        public <T> Optional<T> findValue(Class<T> type) {
            try {
                for (String expression: expressions) {
                    Optional<T> optionalValue = resolveOptionalExpression(expression, type);
                    if (optionalValue.isPresent()) {
                        return optionalValue;
                    }
                }
                if (defaultValue != null) {
                    return conversionService.convert(defaultValue, type);
                }
            } catch (ConfigurationException e) {
                // Swallow exception.
            }
            return Optional.empty();
        }

        private void findExpressions(String placeholder) {
            String defaultValue = null;
            String expression;
            boolean escaped = false;
            if (placeholder.indexOf(":`") > -1) {
                Matcher matcher = ESCAPE_SEQUENCE.matcher(placeholder);
                if (matcher.find()) {
                    defaultValue = matcher.group(2);
                    expression = matcher.group(1);
                    escaped = true;
                } else {
                    int j = placeholder.indexOf(COLON);
                    if (j > -1) {
                        defaultValue = placeholder.substring(j + 1);
                        expression = placeholder.substring(0, j);
                    } else {
                        expression = placeholder;
                    }
                }
            } else {
                int j = placeholder.indexOf(COLON);
                if (j > -1) {
                    defaultValue = placeholder.substring(j + 1);
                    expression = placeholder.substring(0, j);
                } else {
                    expression = placeholder;
                }
            }

            expressions.add(expression);

            if (defaultValue != null) {
                if (!escaped && (defaultValue.indexOf(COLON) > -1 || (defaultValue.indexOf(":`") > -1 && ESCAPE_SEQUENCE.matcher(defaultValue).find()))) {
                    findExpressions(defaultValue);
                } else {
                    this.defaultValue = defaultValue;
                }
            }
        }
    }
}
