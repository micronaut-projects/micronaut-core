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

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
    private static final String ITERABLE = "java.lang.Iterable";
    private static final Set<String> BYTES = Set.of("java.io.InputStream", "java.nio.ByteBuffer", "io.micronaut.http.server.types.files.FileCustomizableResponseType");
    private static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";
    private static final String HTTP_RESPONSE = "io.micronaut.http.HttpResponse";
    private static final String HTTP_STATUS = "io.micronaut.http.HttpStatus";
    private static final String SSE_EVENT = "io.micronaut.http.sse.Event";
    private static final String UNKNOWN = "unknown";
    private static final String OR_NULL = " | null";
    private static final String STRING = "string";
    private static final String BOOLEAN = "boolean";
    // The annotations that decide the names of JSON, read by their names: this module depends on neither library
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String JSON_VALUE = "com.fasterxml.jackson.annotation.JsonValue";
    private static final String JSON_UNWRAPPED = "com.fasterxml.jackson.annotation.JsonUnwrapped";
    private static final String JSON_TYPE_INFO = "com.fasterxml.jackson.annotation.JsonTypeInfo";
    private static final String JSON_TYPE_NAME = "com.fasterxml.jackson.annotation.JsonTypeName";
    private static final String JSON_SUB_TYPES = "com.fasterxml.jackson.annotation.JsonSubTypes";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    private static final List<String> NAMING_ANNOTATIONS = List.of(SERDE_CONFIG,
        "com.fasterxml.jackson.databind.annotation.JsonNaming", "tools.jackson.databind.annotation.JsonNaming");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    // the interface written for each class of the server, by the name of the class
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<String, String> declarations = new LinkedHashMap<>();
    private final Set<String> reserved;
    // the type variables of the class whose properties are being written
    private Set<String> variables = Set.of();
    private @Nullable VisitorContext context;
    private @Nullable String naming;

    /**
     * @param reserved The names the client declares itself
     */
    ClientTypes(Set<String> reserved) {
        this.reserved = reserved;
    }

    /**
     * @param visitorContext The context of the compilation, through which the subclasses a class names are found
     * @param applicationNaming How the application names the properties of a class that does not say, or null
     */
    void use(VisitorContext visitorContext, @Nullable String applicationNaming) {
        this.context = visitorContext;
        this.naming = applicationNaming;
    }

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
        ClassElement item = is(type, PUBLISHER) || is(type, ITERABLE) ? item(type).orElse(type) : type;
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
     * @param mediaType A media type
     * @return Whether it is one of JSON
     */
    static boolean isJson(String mediaType) {
        return mediaType.equals("application/json") || mediaType.endsWith("+json");
    }

    /**
     * @param type What a route takes as its body or returns
     * @return Whether it is bytes, which pass as they are where the route does not say JSON
     */
    static boolean isBytes(ClassElement type) {
        return type.isArray() && type.getName().equals("byte") && type.getArrayDimensions() == 1 || BYTES.stream().anyMatch(name -> is(type, name));
    }

    /**
     * @param type The type of a parameter of a route that takes a form with files
     * @return Whether it is a file, or several
     */
    static boolean isFile(ClassElement type) {
        if (isBytes(type) || type.getName().startsWith("io.micronaut.http.multipart.")) {
            return true;
        }
        return isSeveral(type) && item(type).map(ClientTypes::isFile).orElse(false);
    }

    /**
     * @param type The type of a parameter of a route
     * @return Whether it is several values
     */
    static boolean isSeveral(ClassElement type) {
        return !isBytes(type) && !type.getName().startsWith("io.micronaut.http.multipart.")
            && (is(type, PUBLISHER) && SINGLE_PUBLISHERS.stream().noneMatch(single -> is(type, single)) || is(type, ITERABLE));
    }

    /**
     * @param type A type of a route, as Micronaut has it
     * @return The type a page writes for it
     */
    String type(ClassElement type) {
        if (type.isArray()) {
            ClassElement component = type.fromArray();
            // an array of bytes is written into JSON as text
            return component.getName().equals("byte") ? STRING : array(type(component));
        }
        String name = type.getName();
        if (type.isPrimitive()) {
            return switch (name) {
                case BOOLEAN -> BOOLEAN;
                case "char" -> STRING;
                case "void" -> "void";
                default -> "number";
            };
        }
        if (name.equals("java.lang.Boolean")) {
            return BOOLEAN;
        }
        if (name.equals("java.lang.Void")) {
            return "void";
        }
        if (TEXT.contains(name) || name.startsWith("java.time.")) {
            return STRING;
        }
        if (type instanceof GenericPlaceholderElement placeholder && variables.contains(placeholder.getVariableName())) {
            return placeholder.getVariableName();
        }
        if (name.equals("java.lang.Object") || name.equals(SSE_EVENT) || type.isGenericPlaceholder()) {
            return UNKNOWN;
        }
        if (is(type, "java.lang.Number")) {
            return "number";
        }
        if (is(type, "java.util.Optional")) {
            return type.getFirstTypeArgument().map(this::type).orElse(UNKNOWN) + OR_NULL;
        }
        if (is(type, "java.util.Map")) {
            return "Record<string, " + argument(type, "java.util.Map", "V").map(this::type).orElse(UNKNOWN) + ">";
        }
        if (is(type, ITERABLE)) {
            return array(argument(type, ITERABLE, "T").map(this::type).orElse(UNKNOWN));
        }
        if (is(type, PUBLISHER)) {
            // a publisher of one item is that item in the body of the response; any other is an array of its items
            String item = argument(type, PUBLISHER, "T").map(this::type).orElse(UNKNOWN);
            return SINGLE_PUBLISHERS.stream().anyMatch(single -> is(type, single)) ? item : array(item);
        }
        if (is(type, COMPLETION_STAGE) || is(type, HTTP_RESPONSE)) {
            return type.getFirstTypeArgument().map(this::type).orElse(UNKNOWN);
        }
        // a class that is written as a value of its own, and not as its properties
        Optional<MethodElement> value = type.getEnclosedElement(ElementQuery.ALL_METHODS.annotated(metadata -> metadata.booleanValue(JSON_VALUE).orElse(metadata.hasAnnotation(JSON_VALUE))));
        // An enum whose constants are known by their values is written as those, also where a method answers them:
        // that of an enum of TypeScript does, and the type of what it returns says less than the members do
        boolean members = type instanceof EnumElement known && !known.elements().isEmpty()
            && known.elements().stream().allMatch(constant -> constant.getConstantValue() != null);
        if (value.isPresent() && !members) {
            return type(value.get().getGenericReturnType());
        }
        if (type instanceof EnumElement constants) {
            // A constant is its name in JSON, unless the element says what value stands for it: the member of an
            // enum of TypeScript is a string or a number there
            List<EnumConstantElement> elements = constants.elements();
            String values = elements.size() == constants.values().size() ? elements.stream().map(ClientTypes::literal).collect(Collectors.joining(" | "))
                : constants.values().stream().map(ClientTypes::quoted).collect(Collectors.joining(" | "));
            String known = names.get(type.getName());
            if (known == null) {
                known = name(type);
                declarations.put(type.getName(), "export type " + known + " = " + values + ";\n");
            }
            return known;
        }
        return declared(type);
    }

    // The interface of a class of the server: one for each class, written when the class is first met
    private String declared(ClassElement type) {
        String known = names.get(type.getName());
        if (known != null) {
            return known + arguments(type);
        }
        // named before its properties are read, so that a class that refers to itself ends
        String name = name(type);
        // it keeps the place in which it was met
        declarations.put(type.getName(), "");
        List<String> subtypes = subtypes(type);
        if (!subtypes.isEmpty()) {
            declarations.put(type.getName(), "export type " + name + " = " + String.join(" | ", subtypes) + ";\n");
            return name;
        }
        // a generic class is declared once, with its type variables, and named with what it is used with
        List<String> declared = type.getDeclaredGenericPlaceholders().stream().map(GenericPlaceholderElement::getVariableName).toList();
        Set<String> outer = variables;
        variables = Set.copyOf(declared);
        StringBuilder declaration = new StringBuilder("export interface ").append(name).append(declared.isEmpty() ? "" : "<" + String.join(", ", declared) + ">").append(" {\n");
        discriminator(type, declaration);
        properties(declared.isEmpty() ? type : type.getRawClassElement(), "", "", declaration);
        variables = outer;
        declaration.append("}\n");
        declarations.put(type.getName(), declaration.toString());
        return name + arguments(type);
    }

    // The name of the type written for a class, which no other has
    private String name(ClassElement type) {
        String name = type.getSimpleName().replace('$', '_');
        for (int suffix = 2; names.containsValue(name) || reserved.contains(name); suffix++) {
            name = type.getSimpleName().replace('$', '_') + suffix;
        }
        names.put(type.getName(), name);
        return name;
    }

    private void properties(ClassElement type, String prefix, String suffix, StringBuilder declaration) {
        String classNaming = naming(type);
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.isWriteOnly() || isIgnored(property)) {
                continue;
            }
            if (property.hasAnnotation(JSON_UNWRAPPED) && property.booleanValue(JSON_UNWRAPPED, "enabled").orElse(true)) {
                // its properties are those of the object it is in
                properties(property.getType(), prefix + property.stringValue(JSON_UNWRAPPED, "prefix").orElse(""),
                    property.stringValue(JSON_UNWRAPPED, "suffix").orElse("") + suffix, declaration);
                continue;
            }
            String written = type(property.getGenericType());
            boolean nullable = property.isNullable() && !written.endsWith(OR_NULL);
            // a page reads JSON, so a property has the name JSON gives it, which need not be the name in the class
            declaration.append("    ").append(key(prefix + jsonName(property, classNaming == null ? naming : classNaming) + suffix))
                .append(": ").append(written).append(nullable ? OR_NULL : "").append(";\n");
        }
    }

    // What a generic class is used with, as <Book>
    private String arguments(ClassElement type) {
        List<String> arguments = new ArrayList<>();
        Map<String, ClassElement> bound = type.getTypeArguments();
        for (GenericPlaceholderElement placeholder : type.getDeclaredGenericPlaceholders()) {
            ClassElement argument = bound.get(placeholder.getVariableName());
            arguments.add(argument == null ? UNKNOWN : type(argument));
        }
        return arguments.isEmpty() ? "" : "<" + String.join(", ", arguments) + ">";
    }

    // The classes a class says it may be in JSON, each the interface of its own, told apart by a property they have
    private List<String> subtypes(ClassElement type) {
        AnnotationValue<?> named = type.getAnnotation(JSON_SUB_TYPES);
        if (context == null || named == null || !type.hasDeclaredAnnotation(JSON_SUB_TYPES) || discriminatorProperty(type) == null) {
            return List.of();
        }
        List<String> subtypes = new ArrayList<>();
        for (AnnotationValue<?> subtype : named.getAnnotations("value")) {
            subtype.stringValue().flatMap(context::getClassElement).ifPresent(element -> subtypes.add(type(element)));
        }
        return subtypes;
    }

    // The property that says which class an object is, with the name that stands for the class
    private void discriminator(ClassElement type, StringBuilder declaration) {
        String property = discriminatorProperty(type);
        String value = property == null ? null : discriminatorValue(type);
        if (property != null && value != null && type.getBeanProperties().stream().noneMatch(declared -> declared.getName().equals(property))) {
            declaration.append("    ").append(key(property)).append(": ").append(quoted(value)).append(";\n");
        }
    }

    private static @Nullable String discriminatorProperty(ClassElement type) {
        // an annotation of a class its subclasses do not have themselves
        AnnotationValue<?> info = above(type).map(declaring -> declaring.getAnnotation(JSON_TYPE_INFO)).filter(Objects::nonNull).findFirst().orElse(null);
        if (info == null) {
            return null;
        }
        String include = info.stringValue("include").orElse("PROPERTY");
        String use = info.stringValue("use").orElse("");
        // other forms wrap the object, or write the name of the Java class, which a page has no use for
        if (!use.equals("NAME") || !include.equals("PROPERTY") && !include.equals("EXISTING_PROPERTY")) {
            return null;
        }
        return info.stringValue("property").filter(name -> !name.isEmpty()).orElse("@type");
    }

    private @Nullable String discriminatorValue(ClassElement type) {
        Optional<String> own = type.stringValue(JSON_TYPE_NAME).filter(name -> !name.isEmpty());
        if (own.isPresent()) {
            return own.get();
        }
        for (ClassElement above : above(type).toList()) {
            AnnotationValue<?> named = above.getAnnotation(JSON_SUB_TYPES);
            if (named == null) {
                continue;
            }
            for (AnnotationValue<?> subtype : named.getAnnotations("value")) {
                if (subtype.stringValue().filter(type.getName()::equals).isPresent()) {
                    return subtype.stringValue("name").filter(name -> !name.isEmpty())
                        .orElse(type.getName().substring(Math.max(type.getName().lastIndexOf('.'), type.getName().lastIndexOf('$')) + 1));
                }
            }
        }
        return null;
    }

    // A class, the classes it extends and the interfaces of all of them
    private static Stream<ClassElement> above(ClassElement type) {
        return Stream.concat(Stream.of(type), Stream.concat(type.getSuperType().stream(), type.getInterfaces().stream()).flatMap(ClientTypes::above));
    }

    /**
     * @param name The name of a property
     * @return The name as the key of an object or of an interface: as it is where it is an identifier, and as a
     *     string otherwise
     */
    static String key(String name) {
        return IDENTIFIER.matcher(name).matches() ? name : quoted(name);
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
        // The strategies of Jackson and of Micronaut Serialization have the same names for the same forms. They
        // write letters in capitals that follow each other as one word: URLParser is urlparser, pageURL is page_url.
        // Jackson's kebab and dot cases alone take the last of them for the start of the next word, url-parser.
        boolean jackson = naming.contains("jackson");
        return switch (naming.substring(Math.max(naming.lastIndexOf('.'), naming.lastIndexOf('$')) + 1)) {
            case "SnakeCaseStrategy", "SNAKE_CASE" -> separated(name, '_');
            case "KebabCaseStrategy", "KEBAB_CASE" -> jackson ? separatedWords(name, '-') : separated(name, '-');
            case "LowerDotCaseStrategy", "LOWER_DOT_CASE" -> jackson ? separatedWords(name, '.') : separated(name, '.');
            case "LowerCaseStrategy", "LOWER_CASE" -> name.toLowerCase(Locale.ROOT);
            case "UpperCamelCaseStrategy", "UPPER_CAMEL_CASE" -> Character.toUpperCase(name.charAt(0)) + name.substring(1);
            case "UpperSnakeCaseStrategy", "UPPER_SNAKE_CASE" -> separated(name, '_').toUpperCase(Locale.ROOT);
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

    // pageCount as page_count, page-count or page.count, and pageURL as page_url: a capital starts a word where the
    // letter before it is none, as Micronaut Serialization and the snake case of Jackson write it
    static String separated(String name, char separator) {
        StringBuilder separatedName = new StringBuilder();
        boolean capital = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (!capital && !separatedName.isEmpty() && separatedName.charAt(separatedName.length() - 1) != separator) {
                    separatedName.append(separator);
                }
                separatedName.append(Character.toLowerCase(c));
                capital = true;
            } else {
                separatedName.append(c);
                capital = false;
            }
        }
        return separatedName.toString();
    }

    // URLParser as url-parser, as the kebab and dot cases of Jackson write it: of capitals that follow each other, the
    // last starts the next word where a small letter follows it
    static String separatedWords(String name, char separator) {
        StringBuilder separatedName = new StringBuilder();
        int capitals = 0;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            char lower = Character.toLowerCase(c);
            if (lower == c) {
                if (capitals > 1) {
                    separatedName.insert(separatedName.length() - 1, separator);
                }
                capitals = 0;
            } else {
                if (capitals == 0 && i > 0) {
                    separatedName.append(separator);
                }
                capitals++;
            }
            separatedName.append(lower);
        }
        return separatedName.toString();
    }

    // A constant of an enum as the value that stands for it in JSON: its name, unless it has a value of its own
    private static String literal(EnumConstantElement constant) {
        Object value = constant.getConstantValue();
        // a number is one, whatever an annotation says of it as text
        if (value instanceof Number number) {
            return number.doubleValue() == Math.rint(number.doubleValue()) && !Double.isInfinite(number.doubleValue())
                ? String.valueOf(number.longValue()) : String.valueOf(number.doubleValue());
        }
        return constant.stringValue(JSON_PROPERTY)
            .filter(name -> !name.isEmpty())
            .map(ClientTypes::quoted)
            .orElseGet(() -> quoted(value instanceof String text ? text : constant.getName()));
    }

    /**
     * @param text A text
     * @return The text as a string of TypeScript, in double quotes
     */
    static String quoted(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> quoted.append("\\\\");
                case '"' -> quoted.append("\\\"");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                default -> {
                    // a line separator ends a line of a string as a line feed does
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        quoted.append(String.format("\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }

    private static String array(String item) {
        return (item.contains(" ") ? "(" + item + ")" : item) + "[]";
    }

    // What a type gives a type variable of a class or an interface it is or extends: a class that implements the
    // interface may have type variables of its own, in another order. Where that is not known, as where the variable
    // is bound to a variable of a type between them, it is the first argument of the type, or none.
    private static Optional<ClassElement> argument(ClassElement type, String declaring, String variable) {
        ClassElement argument = type.getTypeArguments(declaring).get(variable);
        return argument != null && !argument.isGenericPlaceholder() ? Optional.of(argument) : type.getFirstTypeArgument();
    }

    // The item of several values: of an iterable, or of a publisher
    private static Optional<ClassElement> item(ClassElement type) {
        return is(type, PUBLISHER) ? argument(type, PUBLISHER, "T") : argument(type, ITERABLE, "T");
    }

    private static boolean is(ClassElement type, String className) {
        return type.getName().equals(className) || type.isAssignable(className);
    }
}
