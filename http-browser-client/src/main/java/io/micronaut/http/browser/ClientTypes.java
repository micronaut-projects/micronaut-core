/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.http.browser;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.PropertyElement;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The types of the routes as a page sees them. What a route takes and returns reaches the browser as JSON, so a
 * class of the server is an interface of its properties here, whatever language it is written in, and none of its
 * methods exist.
 */
@Internal
final class ClientTypes {

    private static final Set<String> TEXT = Set.of("java.lang.String", "java.lang.CharSequence", "java.lang.Character", "char",
        "java.util.UUID", "java.net.URI", "java.net.URL", "java.util.Date", "java.util.Locale");
    private static final Set<String> SINGLE_PUBLISHERS = Set.of("reactor.core.publisher.Mono", "io.reactivex.rxjava3.core.Single", "io.reactivex.rxjava3.core.Maybe");
    private static final String PUBLISHER = "org.reactivestreams.Publisher";
    private static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";
    private static final String HTTP_RESPONSE = "io.micronaut.http.HttpResponse";
    private static final String HTTP_STATUS = "io.micronaut.http.HttpStatus";
    private static final String SSE_EVENT = "io.micronaut.http.sse.Event";
    // The annotations that decide the names of JSON, read by their names: this module depends on neither library
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    private static final List<String> NAMING_ANNOTATIONS = List.of(SERDE_CONFIG,
        "com.fasterxml.jackson.databind.annotation.JsonNaming", "tools.jackson.databind.annotation.JsonNaming");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    // the interface written for each class of the server, by the name of the class
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<String, String> declarations = new LinkedHashMap<>();

    /**
     * @return The declarations of the interfaces the types of the routes refer to, in the order they were met
     */
    List<String> declarations() {
        return new ArrayList<>(declarations.values());
    }

    /**
     * @param type What a route returns
     * @return What the request for it delivers: the value a future completes with, the body of a response
     */
    static ClassElement delivered(ClassElement type) {
        ClassElement current = type;
        for (int depth = 0; depth < 4; depth++) {
            if (is(current, COMPLETION_STAGE) || is(current, HTTP_RESPONSE)) {
                Optional<ClassElement> argument = current.getFirstTypeArgument();
                if (argument.isEmpty()) {
                    return current;
                }
                current = argument.get();
            } else {
                return current;
            }
        }
        return current;
    }

    /**
     * @param type What a route that publishes server-sent events returns
     * @return What one event carries: the item of the publisher, or what an item holds where it is an event with a
     *     name or an id
     */
    static ClassElement event(ClassElement type) {
        ClassElement item = is(type, PUBLISHER) || is(type, "java.lang.Iterable") ? type.getFirstTypeArgument().orElse(type) : type;
        return is(item, SSE_EVENT) ? item.getFirstTypeArgument().orElse(item) : item;
    }

    /**
     * @param type A type of a route
     * @return Whether a request for it delivers nothing to read
     */
    static boolean isNothing(ClassElement type) {
        return type.isVoid() || type.getName().equals("java.lang.Void") || type.getName().equals(HTTP_STATUS)
            || (is(type, HTTP_RESPONSE) && type.getFirstTypeArgument().isEmpty());
    }

    /**
     * @param type A type of a route, as Micronaut has it
     * @return The type a page writes for it
     */
    String type(ClassElement type) {
        if (type.isArray()) {
            ClassElement component = type.fromArray();
            // an array of bytes is written into JSON as text
            return component.getName().equals("byte") ? "string" : array(type(component));
        }
        String name = type.getName();
        if (type.isPrimitive()) {
            return switch (name) {
                case "boolean" -> "boolean";
                case "char" -> "string";
                case "void" -> "void";
                default -> "number";
            };
        }
        if (name.equals("java.lang.Boolean")) {
            return "boolean";
        }
        if (name.equals("java.lang.Void")) {
            return "void";
        }
        if (TEXT.contains(name) || name.startsWith("java.time.")) {
            return "string";
        }
        if (name.equals("java.lang.Object") || name.equals(SSE_EVENT) || type.isGenericPlaceholder()) {
            return "unknown";
        }
        if (is(type, "java.lang.Number")) {
            return "number";
        }
        if (is(type, "java.util.Optional")) {
            return type.getFirstTypeArgument().map(this::type).orElse("unknown") + " | null";
        }
        if (is(type, "java.util.Map")) {
            return "Record<string, " + Optional.ofNullable(type.getTypeArguments().get("V")).map(this::type).orElse("unknown") + ">";
        }
        if (is(type, "java.lang.Iterable")) {
            return array(type.getFirstTypeArgument().map(this::type).orElse("unknown"));
        }
        if (is(type, PUBLISHER)) {
            // a publisher of one item is that item in the body of the response; any other is an array of its items
            String item = type.getFirstTypeArgument().map(this::type).orElse("unknown");
            return SINGLE_PUBLISHERS.stream().anyMatch(single -> is(type, single)) ? item : array(item);
        }
        if (is(type, COMPLETION_STAGE) || is(type, HTTP_RESPONSE)) {
            return type.getFirstTypeArgument().map(this::type).orElse("unknown");
        }
        if (type instanceof EnumElement constants) {
            // A constant is its name in JSON, unless the element says what value stands for it: the member of an
            // enum of TypeScript is a string or a number there
            List<EnumConstantElement> elements = constants.elements();
            if (elements.size() == constants.values().size()) {
                return elements.stream().map(ClientTypes::literal).collect(Collectors.joining(" | "));
            }
            return constants.values().stream().map(ClientTypes::quoted).collect(Collectors.joining(" | "));
        }
        return declared(type);
    }

    // The interface of a class of the server: one for each class, written when the class is first met
    private String declared(ClassElement type) {
        String known = names.get(type.getName());
        if (known != null) {
            return known;
        }
        String name = type.getSimpleName().replace('$', '_');
        for (int suffix = 2; names.containsValue(name); suffix++) {
            name = type.getSimpleName().replace('$', '_') + suffix;
        }
        // named before its properties are read, so that a class that refers to itself ends
        names.put(type.getName(), name);
        StringBuilder declaration = new StringBuilder("export interface ").append(name).append(" {\n");
        String naming = naming(type);
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.isWriteOnly() || isIgnored(property)) {
                continue;
            }
            ClassElement propertyType = property.getGenericType();
            String written = type(propertyType);
            boolean nullable = property.isNullable() && !written.endsWith(" | null");
            // a page reads JSON, so a property has the name JSON gives it, which need not be the name in the class
            String jsonName = jsonName(property, naming);
            declaration.append("    ").append(IDENTIFIER.matcher(jsonName).matches() ? jsonName : "\"" + jsonName.replace("\"", "\\\"") + "\"")
                .append(": ").append(written).append(nullable ? " | null" : "").append(";\n");
        }
        declaration.append("}\n");
        declarations.put(type.getName(), declaration.toString());
        return name;
    }

    // The name a property has in JSON: the one an annotation gives it, or its own name as the naming of its class
    // writes it
    private static String jsonName(PropertyElement property, @Nullable String naming) {
        for (String annotation : List.of(JSON_PROPERTY, SERDE_CONFIG)) {
            Optional<String> named = annotation.equals(JSON_PROPERTY) ? property.stringValue(annotation) : property.stringValue(annotation, "property");
            if (named.isPresent() && !named.get().isEmpty()) {
                return named.get();
            }
        }
        String name = property.getName();
        if (naming == null) {
            return name;
        }
        // the strategies of Jackson and of Micronaut Serialization have the same names for the same forms
        return switch (naming.substring(Math.max(naming.lastIndexOf('.'), naming.lastIndexOf('$')) + 1)) {
            case "SnakeCaseStrategy" -> separated(name, '_');
            case "KebabCaseStrategy" -> separated(name, '-');
            case "LowerDotCaseStrategy" -> separated(name, '.');
            case "LowerCaseStrategy" -> name.toLowerCase(Locale.ROOT);
            case "UpperCamelCaseStrategy" -> Character.toUpperCase(name.charAt(0)) + name.substring(1);
            case "UpperSnakeCaseStrategy" -> separated(name, '_').toUpperCase(Locale.ROOT);
            default -> name;
        };
    }

    private static boolean isIgnored(PropertyElement property) {
        return property.booleanValue(JSON_IGNORE).orElse(property.hasAnnotation(JSON_IGNORE))
            || property.booleanValue(SERDE_CONFIG, "ignored").orElse(false);
    }

    // How the properties of a class are named in JSON, where the class says so
    private static @Nullable String naming(ClassElement type) {
        for (String annotation : NAMING_ANNOTATIONS) {
            Optional<String> strategy = annotation.equals(SERDE_CONFIG) ? type.stringValue(annotation, "naming") : type.stringValue(annotation);
            if (strategy.isPresent()) {
                return strategy.get();
            }
        }
        return null;
    }

    // pageCount as page_count, page-count or page.count
    private static String separated(String name, char separator) {
        StringBuilder separatedName = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) {
                    separatedName.append(separator);
                }
                separatedName.append(Character.toLowerCase(c));
            } else {
                separatedName.append(c);
            }
        }
        return separatedName.toString();
    }

    // A constant of an enum as the value that stands for it in JSON: its name, unless it has a value of its own
    private static String literal(EnumConstantElement constant) {
        Object value = constant.getConstantValue();
        if (value instanceof Number number) {
            return number.doubleValue() == Math.rint(number.doubleValue()) && !Double.isInfinite(number.doubleValue())
                ? String.valueOf(number.longValue()) : String.valueOf(number.doubleValue());
        }
        return quoted(value instanceof String text ? text : constant.getName());
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String array(String item) {
        return (item.contains(" ") ? "(" + item + ")" : item) + "[]";
    }

    private static boolean is(ClassElement type, String className) {
        return type.getName().equals(className) || type.isAssignable(className);
    }
}
