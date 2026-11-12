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
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.PropertyElement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
            return constants.values().stream().map(constant -> "\"" + constant + "\"").collect(Collectors.joining(" | "));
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
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.isWriteOnly()) {
                continue;
            }
            ClassElement propertyType = property.getGenericType();
            String written = type(propertyType);
            boolean nullable = property.isNullable() && !written.endsWith(" | null");
            declaration.append("    ").append(property.getName()).append(": ").append(written).append(nullable ? " | null" : "").append(";\n");
        }
        declaration.append("}\n");
        declarations.put(type.getName(), declaration.toString());
        return name;
    }

    private static String array(String item) {
        return (item.contains(" ") ? "(" + item + ")" : item) + "[]";
    }

    private static boolean is(ClassElement type, String className) {
        return type.getName().equals(className) || type.isAssignable(className);
    }
}
