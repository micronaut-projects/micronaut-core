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
import io.micronaut.core.annotation.Experimental;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a TypeScript module with which a page calls the controllers of the application: a function for each route
 * and an interface for each type a route takes or returns. A change to a controller that a page does not follow is
 * then an error when the page is compiled.
 *
 * <p>It reads the routes as Micronaut has them, as elements, so a controller may be written in any language the
 * framework compiles. The module is written to {@value #RESOURCE} in the output of the build and, where the option
 * {@value #DIRECTORY_OPTION} names a directory, to {@value #FILE_NAME} there, which is where a front end keeps its
 * sources.</p>
 *
 * <p>It knows path variables, query values, a body of JSON, of text, of bytes, of a form or of a form with files, and
 * results of JSON, text or bytes, server-sent events and streams of JSON. A WebSocket is a function that opens it.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class BrowserClientVisitor implements TypeElementVisitor<Object, Object> {

    /**
     * The option that names a directory to write the client to, beside the output of the build.
     */
    public static final String DIRECTORY_OPTION = "micronaut.http.browser.client.directory";

    /**
     * The option that says how the properties of a class are named in JSON where the class does not say, as the
     * configuration of the application does with {@code jackson.property-naming-strategy} or
     * {@code micronaut.serde.property-naming-strategy}, which the build does not read: {@code SNAKE_CASE}, say.
     */
    public static final String NAMING_OPTION = "micronaut.http.browser.client.naming";

    /**
     * The option that names controllers of libraries whose routes are in the client beside those the build compiles:
     * the names of classes, separated by commas, or of packages, as {@code com.example.shop.*}.
     */
    public static final String INCLUDE_OPTION = "micronaut.http.browser.client.include";

    /**
     * Where the client is written in the output of the build.
     */
    public static final String RESOURCE = "META-INF/micronaut/http/browser-client.ts";

    /**
     * The name of the file written to the directory of {@link #DIRECTORY_OPTION}.
     */
    public static final String FILE_NAME = "server.ts";

    private static final String SERVER_WEB_SOCKET = "io.micronaut.websocket.annotation.ServerWebSocket";
    private static final String ON_MESSAGE = "io.micronaut.websocket.annotation.OnMessage";
    private static final String CONTROLLER = "io.micronaut.http.annotation.Controller";
    private static final String METHOD_MAPPING = "io.micronaut.http.annotation.HttpMethodMapping";
    private static final String CUSTOM_METHOD = "io.micronaut.http.annotation.CustomHttpMethod";
    private static final Set<String> HTTP_METHODS = Set.of("Get", "Post", "Put", "Delete", "Patch", "Head", "Options", "Trace").stream()
        .map(name -> "io.micronaut.http.annotation." + name).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private static final String BODY = "io.micronaut.http.annotation.Body";
    // of Micronaut Views, which Core does not depend on
    private static final String VIEW = "io.micronaut.views.View";
    private static final String QUERY_VALUE = "io.micronaut.http.annotation.QueryValue";
    private static final String PATH_VARIABLE = "io.micronaut.http.annotation.PathVariable";
    private static final String PRODUCES = "io.micronaut.http.annotation.Produces";
    private static final String CONSUMES = "io.micronaut.http.annotation.Consumes";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String MULTIPART = "multipart/form-data";
    private static final String JSON_STREAM = "application/x-json-stream";
    private static final String BINDABLE = "io.micronaut.core.bind.annotation.Bindable";
    private static final String EVENT_STREAM = "text/event-stream";
    private static final String UNDEFINED = "undefined";
    private static final String OR_NULL = " | null";
    private static final String STRING = "string";
    // the modifier of a variable of a URI template, :length or *, after its name
    private static final String VARIABLE_MODIFIER = "[:*].*$";
    private static final String DOC_COMMENT = "    /** ";
    private static final String END_OF_METHOD = "    }";
    private static final Set<String> WITHOUT_BODY = Set.of("GET", "HEAD", "DELETE", "OPTIONS", "TRACE");
    // {name}, {+name}, {/name}, {?a,b} and {&a,b}: a variable of a URI template, with what expands it
    private static final Pattern VARIABLE = Pattern.compile("\\{([+/?&#.;]?)([^}]+)}");

    private static final Pattern DECLARED = Pattern.compile("(?m)^(?:export )?(?:async )?(?:function\\*? |class |interface |let )(\\w+)");
    // the words JavaScript keeps that Java does not
    private static final Set<String> JAVASCRIPT_NAMES = Set.of("arguments", "await", "debugger", "delete", "eval", "export", "function", "in", "let", "typeof", UNDEFINED,
        "var", "with", "yield");

    private final Map<String, Controller> controllers = new LinkedHashMap<>();
    // the part of the client that sends a request, and the names it declares, which nothing written for a route may take
    private final String runtime = runtime();
    private final Set<String> reserved = reserved(runtime);
    private final ClientTypes types = new ClientTypes(reserved);
    private @Nullable Controller current;
    private boolean included;
    // whether a route, or the type of a page, was met since the client was last written
    private boolean pending;

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(CONTROLLER, METHOD_MAPPING, SERVER_WEB_SOCKET);
    }

    @Override
    public Set<String> getSupportedOptions() {
        return Set.of(DIRECTORY_OPTION, NAMING_OPTION, INCLUDE_OPTION);
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        current = null;
        // what a socket sends is a type too, whose subclasses are found through the context
        types.use(context, context.getOptions().get(NAMING_OPTION));
        if (element.hasAnnotation(SERVER_WEB_SOCKET) && !element.isAbstract()) {
            Controller socket = new Controller(element.getSimpleName(), element.stringValue(SERVER_WEB_SOCKET).orElse("/ws"), new ArrayList<>(), new HashSet<>());
            if (controllers.putIfAbsent(element.getName(), socket) == null) {
                socket.routes().add(socket(element, socket.uri()));
                pending = true;
            }
            return;
        }
        if (element.hasStereotype(CONTROLLER) && !element.isAbstract()) {
            current = controllers.computeIfAbsent(element.getName(), name ->
                new Controller(element.getSimpleName(), element.stringValue(CONTROLLER).orElse("/"), new ArrayList<>(), new HashSet<>()));
        }
    }

    @Override
    public void visitMethod(MethodElement element, VisitorContext context) {
        Controller controller = current;
        if (controller == null || !element.hasStereotype(METHOD_MAPPING)) {
            return;
        }
        String method = null;
        String uri = "/";
        for (String annotation : element.getAnnotationNamesByStereotype(METHOD_MAPPING)) {
            AnnotationValue<?> mapping = element.getAnnotation(annotation);
            // a handler of errors is mapped as a route is, and is nothing a page can ask for
            if (mapping == null || !(annotation.equals(CUSTOM_METHOD) || HTTP_METHODS.contains(annotation))) {
                continue;
            }
            method = annotation.equals(CUSTOM_METHOD)
                ? mapping.stringValue("method").orElse("GET").toUpperCase(Locale.ROOT)
                : annotation.substring(annotation.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
            uri = mapping.stringValue().or(() -> Arrays.stream(mapping.stringValues("uris")).findFirst()).orElse("/");
            break;
        }
        if (method == null) {
            return;
        }
        if (element.hasAnnotation(VIEW)) {
            // A route that answers with a page of Micronaut Views. What it returns is what the page is rendered
            // from on the server, and the route answers HTML: a page has nothing to call, and wants the type of
            // what it is rendered from, which is declared as the type of any route is.
            ClassElement model = ClientTypes.delivered(element.getGenericReturnType());
            if (!ClientTypes.isNothing(model)) {
                types.type(model);
                pending = true;
            }
            return;
        }
        controller.routes().add(route(controller, element, method, uri));
        pending = true;
    }

    @Override
    public void finish(VisitorContext context) {
        if (!included) {
            // a visitor is told of the end more than once
            included = true;
            include(context);
        }
        // written where a route was met since it was last, or a page of Micronaut Views: an application whose routes
        // are pages alone has the types the pages are rendered from
        if (!pending) {
            return;
        }
        pending = false;
        String module = module();
        try {
            Optional<GeneratedFile> resource = context.visitMetaInfFile(RESOURCE.substring("META-INF/".length()), io.micronaut.inject.ast.Element.EMPTY_ELEMENT_ARRAY);
            if (resource.isPresent()) {
                resource.get().write(writer -> writer.write(module));
            }
            String directory = context.getOptions().get(DIRECTORY_OPTION);
            if (directory != null && !directory.isBlank()) {
                Path target = Path.of(directory);
                Files.createDirectories(target);
                Path file = target.resolve(FILE_NAME);
                // a file that is written again is a change to the tools that watch the sources of a front end
                if (!Files.isRegularFile(file) || !Files.readString(file, StandardCharsets.UTF_8).equals(module)) {
                    Files.writeString(file, module, StandardCharsets.UTF_8);
                }
            }
        } catch (IOException e) {
            context.fail("Failed to write the client for the browser: " + e.getMessage(), null);
        }
        controllers.clear();
    }

    // The routes of the controllers of libraries the build names
    private void include(VisitorContext context) {
        String names = context.getOptions().get(INCLUDE_OPTION);
        if (names == null || names.isBlank()) {
            return;
        }
        for (String name : names.split(",", -1)) {
            String trimmed = name.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            List<ClassElement> found = new ArrayList<>();
            if (trimmed.endsWith(".*")) {
                // the controllers of the package, and its WebSockets
                for (String stereotype : List.of(CONTROLLER, SERVER_WEB_SOCKET)) {
                    for (ClassElement element : context.getClassElements(trimmed.substring(0, trimmed.length() - 2), stereotype)) {
                        if (found.stream().noneMatch(known -> known.getName().equals(element.getName()))) {
                            found.add(element);
                        }
                    }
                }
            } else {
                context.getClassElement(trimmed).ifPresent(found::add);
            }
            if (found.isEmpty()) {
                context.warn("The client for the browser is to include the controllers of [" + trimmed + "], and there are none on the class path", null);
            }
            for (ClassElement controller : found) {
                if (controllers.containsKey(controller.getName())) {
                    continue;
                }
                visitClass(controller, context);
                controller.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAccessible()).forEach(method -> visitMethod(method, context));
            }
        }
    }

    // The function that opens a WebSocket: what it is given are the variables of its path, as they are named there
    private String socket(ClassElement element, String uri) {
        List<String> parameters = new ArrayList<>();
        Set<String> variables = new HashSet<>();
        Set<String> names = new HashSet<>();
        StringBuilder path = new StringBuilder();
        Matcher variable = VARIABLE.matcher(uri);
        int end = 0;
        while (variable.find()) {
            path.append(literal(uri.substring(end, variable.start())));
            end = variable.end();
            for (String declared : variable.group(2).split(",")) {
                String name = declared.replaceAll(VARIABLE_MODIFIER, "").trim();
                variables.add(name);
                String identifier = identifier(name, names);
                parameters.add(identifier + ": string");
                path.append(variable.group(1).equals("/") ? "/" : "").append("${encodeURIComponent(").append(identifier).append(")}");
            }
        }
        path.append(literal(uri.substring(end)));
        // what it is sent is what its method for messages takes, beside the session and the variables
        String message = "string | Blob";
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.annotated(metadata -> metadata.hasAnnotation(ON_MESSAGE)))) {
            for (ParameterElement parameter : method.getParameters()) {
                String name = parameter.stringValue(PATH_VARIABLE).filter(value -> !value.isEmpty()).orElse(parameter.getName());
                if (!parameter.getType().getName().startsWith("io.micronaut.") && !parameter.hasStereotype(BINDABLE)
                    && !variables.contains(name)) {
                    message = ClientTypes.isBytes(parameter.getGenericType()) ? "Blob" : types.type(parameter.getGenericType());
                }
            }
        }
        return "    /** WebSocket " + uri.replace("*/", "*\\/") + " */\n"
            + "    connect(" + String.join(", ", parameters) + "): Socket<" + message + "> {\n"
            + "        return connect(`" + path + "`);\n    }";
    }

    // One function of the client: what it is given, what it asks for and what it returns
    private String route(Controller controller, MethodElement element, String method, String uri) {
        String template = join(controller.uri(), uri);
        Set<String> pathVariables = new LinkedHashSet<>();
        Set<String> queryVariables = new LinkedHashSet<>();
        Matcher variable = VARIABLE.matcher(template);
        while (variable.find()) {
            for (String declared : variable.group(2).split(",")) {
                // a variable may limit its length, repeat, or say what it matches: none of that is part of its name
                String name = declared.replaceAll(VARIABLE_MODIFIER, "").trim();
                (variable.group(1).equals("?") || variable.group(1).equals("&") ? queryVariables : pathVariables).add(name);
            }
        }

        List<String> consumed = mediaTypes(element, CONSUMES);
        boolean multipart = consumed.contains(MULTIPART);
        List<String> parameters = new ArrayList<>();
        // the names the function declares, and what each variable of the path is in it
        Set<String> names = new HashSet<>();
        Map<String, String> bound = new LinkedHashMap<>();
        List<String> query = new ArrayList<>();
        List<String> bodyProperties = new ArrayList<>();
        String body = null;
        for (ParameterElement parameter : element.getParameters()) {
            String name = parameter.getName();
            // what the server binds the parameter from, which may be no name of TypeScript, as user-id
            String pathName = parameter.stringValue(PATH_VARIABLE).filter(value -> !value.isEmpty()).orElse(name);
            String queryName = parameter.stringValue(QUERY_VALUE).filter(value -> !value.isEmpty()).orElse(name);
            boolean inPath = pathVariables.contains(pathName) || parameter.hasAnnotation(PATH_VARIABLE);
            boolean isBody = parameter.hasAnnotation(BODY);
            boolean isQuery = parameter.hasAnnotation(QUERY_VALUE) || queryVariables.contains(queryName);
            if (!inPath && !isBody && !isQuery) {
                // what the server binds from elsewhere, such as a header or the request itself, is not the page's to give
                boolean file = multipart && ClientTypes.isFile(parameter.getGenericType());
                if (parameter.hasStereotype(BINDABLE) || !file && parameter.getType().getName().startsWith("io.micronaut.http.")
                    || parameter.getType().isAssignable("java.security.Principal")) {
                    continue;
                }
            }
            // the name of the parameter in TypeScript: one that is a word JavaScript keeps, or a name the client
            // declares, is followed by an underscore
            String identifier = identifier(name, names);
            if (!inPath && !isBody && !isQuery) {
                // an unannotated parameter is a query value where the request has no body, and a property of the body where it has
                if (WITHOUT_BODY.contains(method)) {
                    isQuery = true;
                } else {
                    bodyProperties.add(property(name, identifier));
                }
            }
            boolean bytes = isBody && consumed.stream().noneMatch(ClientTypes::isJson) && ClientTypes.isBytes(parameter.getGenericType());
            String type = bytes ? "Blob" : multipart && !inPath && !isQuery && ClientTypes.isFile(parameter.getGenericType())
                ? ClientTypes.isSeveral(parameter.getGenericType()) ? "Blob[]" : "Blob" : types.type(parameter.getGenericType());
            parameters.add(identifier + ": " + type + (parameter.isNullable() && !type.endsWith(OR_NULL) ? OR_NULL : ""));
            if (inPath) {
                bound.putIfAbsent(pathName, identifier);
            }
            if (isBody) {
                body = type.equals(STRING) && !consumed.isEmpty() && consumed.get(0).startsWith("text/")
                    ? "plain(" + identifier + ", " + ClientTypes.quoted(consumed.get(0)) + ")" : identifier;
            } else if (isQuery) {
                query.add(property(queryName, identifier));
            }
        }
        if (body == null && !bodyProperties.isEmpty()) {
            body = "{ " + String.join(", ", bodyProperties) + " }";
        }
        // the path, with what the function is given for each variable of it: a variable that no parameter is bound
        // from is a name of its own
        StringBuilder path = new StringBuilder();
        variable = VARIABLE.matcher(template);
        int end = 0;
        while (variable.find()) {
            path.append(literal(template.substring(end, variable.start())));
            end = variable.end();
            String operator = variable.group(1);
            if (operator.equals("?") || operator.equals("&")) {
                continue;
            }
            for (String declared : variable.group(2).split(",")) {
                String name = declared.replaceAll(VARIABLE_MODIFIER, "").trim();
                String value = bound.computeIfAbsent(name, unbound -> identifier(unbound, names));
                path.append(switch (operator) {
                    case "+" -> "${" + value + "}";
                    case "/" -> "/${encodeURIComponent(String(" + value + "))}";
                    default -> "${encodeURIComponent(String(" + value + "))}";
                });
            }
        }
        path.append(literal(template.substring(end)));
        if (body != null && (multipart || consumed.contains(FORM))) {
            body = (multipart ? "multipart(" : "form(") + body + ")";
        }
        // what one call asks for comes last, under a name no parameter of the route has
        String options = "options";
        while (!names.add(options)) {
            options = "_" + options;
        }
        String call = ", " + options + ");\n";
        String asked = ClientTypes.quoted(method) + ", `" + path + "`, " + (query.isEmpty() ? UNDEFINED : "{ " + String.join(", ", query) + " }") + ", " + (body == null ? UNDEFINED : body);

        // a method of the object of the controller: the overloads of a Java method are functions of their own, the
        // second named with a 2
        String function = element.getName();
        for (int suffix = 2; !controller.functions().add(function); suffix++) {
            function = element.getName() + suffix;
        }
        String secured = secured(element);
        String note = secured == null ? "" : ". Secured: " + secured;
        // the path as the comment of the function says it, which it does not end
        String documented = template.replace("*/", "*\\/");
        List<String> produced = mediaTypes(element, PRODUCES);
        if (produced.contains(EVENT_STREAM)) {
            // A route that publishes events is not one result but many, over a response that stays open: the page
            // is given what it can iterate, and ends the request by leaving the loop
            String item = types.type(ClientTypes.event(element.getGenericReturnType()));
            parameters.add(options + "?: EventOptions");
            return DOC_COMMENT + method + " " + documented + ", as server-sent events" + note + " */\n"
                + "    " + function + "(" + String.join(", ", parameters) + "): AsyncGenerator<ServerEvent<" + item + ">, void, undefined> {\n"
                + "        return events(" + asked + ", \"" + (item.equals(STRING) ? "text" : "json") + "\"" + call
                + END_OF_METHOD;
        }
        parameters.add(options + "?: CallOptions");
        if (produced.contains(JSON_STREAM)) {
            String item = types.type(ClientTypes.event(element.getGenericReturnType()));
            return DOC_COMMENT + method + " " + documented + ", as a stream of JSON" + note + " */\n"
                + "    " + function + "(" + String.join(", ", parameters) + "): AsyncGenerator<" + item + ", void, undefined> {\n"
                + "        return values(" + asked + call
                + END_OF_METHOD;
        }
        ClassElement delivered = ClientTypes.delivered(element.getGenericReturnType());
        boolean nothing = ClientTypes.isNothing(delivered);
        boolean blob = !nothing && produced.stream().noneMatch(ClientTypes::isJson) && ClientTypes.isBytes(delivered);
        String returned = nothing ? "void" : blob ? "Blob" : types.type(delivered);
        // Micronaut writes a string as it is, whatever the content type of the route, so it is read as text
        boolean text = !nothing && !blob && (returned.equals(STRING)
            || produced.stream().findFirst().map(type -> type.startsWith("text/")).orElse(false));
        boolean nullable = !nothing && (element.isNullable() || returned.endsWith(OR_NULL));
        if (nullable && !returned.endsWith(OR_NULL)) {
            returned += OR_NULL;
        }
        return DOC_COMMENT + method + " " + documented + note + " */\n"
            + "    " + function + "(" + String.join(", ", parameters) + "): Promise<" + returned + "> {\n"
            + "        return request(" + asked + ", \"" + (nothing ? "none" : blob ? "blob" : text ? "text" : "json") + "\", " + nullable + call
            + END_OF_METHOD;
    }

    private String module() {
        StringBuilder module = new StringBuilder("// Written by the build from the routes of the application. Do not edit: it is written again when they change.\n\n");
        List<String> objects = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        for (Controller controller : controllers.values()) {
            if (controller.routes().isEmpty()) {
                continue;
            }
            String name = controller.name();
            for (String suffix : List.of("Controller", "ServerWebSocket", "WebSocket")) {
                if (name.endsWith(suffix) && name.length() > suffix.length()) {
                    name = name.substring(0, name.length() - suffix.length());
                    break;
                }
            }
            name = Character.toLowerCase(name.charAt(0)) + name.substring(1);
            // such as the routes of a FormController, or of two controllers of one name in two packages
            if (SourceVersion.isKeyword(name) || reserved.contains(name) || JAVASCRIPT_NAMES.contains(name)) {
                name += "Routes";
            }
            String unique = name;
            for (int suffix = 2; !taken.add(unique); suffix++) {
                unique = name + suffix;
            }
            name = unique;
            objects.add("/** The routes of " + controller.name() + ". */\nexport const " + name + " = {\n" + String.join(",\n\n", controller.routes()) + "\n};\n");
        }
        for (String declaration : types.declarations()) {
            module.append(declaration).append('\n');
        }
        for (String object : objects) {
            module.append(object).append('\n');
        }
        return module.append(runtime).toString();
    }

    private static String runtime() {
        try (InputStream runtime = BrowserClientVisitor.class.getResourceAsStream("runtime.ts")) {
            if (runtime == null) {
                throw new IllegalStateException("The part of the client that sends a request is missing");
            }
            return new String(runtime.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read the part of the client that sends a request", e);
        }
    }

    private static Set<String> reserved(String runtime) {
        Set<String> names = new HashSet<>();
        Matcher declared = DECLARED.matcher(runtime);
        while (declared.find()) {
            names.add(declared.group(1));
        }
        return names;
    }

    // What a route asks of who calls it, as the annotations of Micronaut Security and of Jakarta say it. The client
    // cannot enforce it, and says it where a developer reads what a function does.
    private static @Nullable String secured(MethodElement element) {
        for (String annotation : List.of("io.micronaut.security.annotation.Secured", "jakarta.annotation.security.RolesAllowed")) {
            String[] rules = element.stringValues(annotation);
            if (rules.length > 0) {
                return String.join(", ", rules);
            }
        }
        if (element.hasAnnotation("jakarta.annotation.security.DenyAll")) {
            return "nobody is allowed";
        }
        return null;
    }

    // The media types of a route, or of its controller where the route names none
    private static List<String> mediaTypes(MethodElement element, String annotation) {
        String[] ofRoute = element.stringValues(annotation);
        return List.of(ofRoute.length > 0 ? ofRoute : element.getOwningType().stringValues(annotation));
    }

    // The path of a route below the path of its controller
    private static String join(String base, String uri) {
        String left = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        String right = uri.equals("/") || uri.isEmpty() ? "" : uri.startsWith("/") || uri.startsWith("{") ? uri : "/" + uri;
        String joined = left + right;
        return joined.isEmpty() ? "/" : joined;
    }

    // A name of the parameters of a function, which none of them has and which is a name in TypeScript: a name the
    // server knows that is none, as user-id, has an underscore for what it cannot have, and one that is a word
    // JavaScript keeps, as delete, or a name the client declares, as request, is followed by one
    private String identifier(String name, Set<String> taken) {
        StringBuilder identifier = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            identifier.append(i == 0 ? (Character.isJavaIdentifierStart(c) ? c : '_') : (Character.isJavaIdentifierPart(c) ? c : '_'));
        }
        String candidate = identifier.isEmpty() ? "_" : identifier.toString();
        if (SourceVersion.isKeyword(candidate) || JAVASCRIPT_NAMES.contains(candidate) || reserved.contains(candidate)) {
            candidate += "_";
        }
        while (!taken.add(candidate)) {
            candidate += "_";
        }
        return candidate;
    }

    // A property of an object the function sends, by the name the server knows, with the value of a parameter
    private static String property(String name, String identifier) {
        return name.equals(identifier) ? identifier : ClientTypes.key(name) + ": " + identifier;
    }

    // Text between the variables of a path, as part of a template literal
    private static String literal(String text) {
        return text.replace("\\", "\\\\").replace("`", "\\`").replace("${", "\\${");
    }

    private record Controller(String name, String uri, List<String> routes, Set<String> functions) {
    }
}
