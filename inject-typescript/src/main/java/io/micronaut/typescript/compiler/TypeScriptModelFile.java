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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.utils.JsonWriter;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.StaticCall;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscApiClient;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The model of a compilation as a file. A build writes it beside the classes of its sources. A later build, whose
 * sources import from those, reads what each of their types is from the file: what the compilation that wrote the
 * Java types took a type to be, also where the type was left to the compiler, and not what another release of the
 * compiler would make of the same source.
 *
 * <p>The file is JSON. A module is named by the path of its source below the source directory.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptModelFile {

    /**
     * The form of the file. A build that reads a file of another form takes it to say nothing.
     */
    public static final int VERSION = 1;

    private static final String PACKAGE = "package";
    private static final String REASSIGNED = "reassigned";
    private static final String TYPE_PARAMETERS = "typeParameters";
    private static final String STATIC = "static";
    private static final String ANNOTATIONS = "annotations";
    private static final String ANNOTATION = "annotation";

    private TypeScriptModelFile() {
    }

    /**
     * @param modules The model of every source, by the path of the source below the source directory
     * @return The file
     */
    public static String write(Map<String, Module> modules) {
        List<Object> written = new ArrayList<>();
        modules.forEach((path, module) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("file", path);
            map.put(PACKAGE, module.packageName());
            map.put("types", list(module.types(), TypeScriptModelFile::type));
            put(map, REASSIGNED, module.reassignedVariables());
            put(map, "javaImports", list(module.javaImports(), imported -> List.of(imported.packageName(), imported.name())));
            put(map, "lines", module.lines());
            Map<String, Object> superArguments = new LinkedHashMap<>();
            module.superArguments().forEach((name, arguments) ->
                superArguments.put(name, list(arguments, argument -> List.of(argument.kind().name(), argument.text()))));
            put(map, "superArguments", superArguments);
            put(map, "documentation", module.documentation());
            written.add(map);
        });
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("version", VERSION);
        // for whoever reads the file: the release of the compiler that read the sources
        file.put("typescript", TscApiClient.COMPILER_VERSION);
        file.put("modules", written);
        return new JsonWriter().value(file).toString();
    }

    /**
     * @param file The file
     * @return The model of every source, by the path of the source below the source directory, which is also the
     *     name of the file each module has. Empty where the file is of a form this build does not read.
     * @throws IOException If the file is not JSON
     */
    public static Map<String, Module> read(String file) throws IOException {
        JsonNode node = Mapper.INSTANCE.readValue(file.getBytes(StandardCharsets.UTF_8), Argument.of(JsonNode.class));
        Map<String, Module> modules = new LinkedHashMap<>();
        if (node == null || !(node.getValue() instanceof Map<?, ?> map) || !(map.get("version") instanceof Number version) || version.intValue() != VERSION) {
            return modules;
        }
        for (Object written : items(map.get("modules"))) {
            Map<?, ?> module = (Map<?, ?>) written;
            String path = text(module, "file");
            Map<String, List<SuperArgument>> superArguments = new LinkedHashMap<>();
            entries(module.get("superArguments")).forEach((name, arguments) -> superArguments.put(name, read(arguments, argument -> {
                List<?> pair = (List<?>) argument;
                return new SuperArgument(superArgumentKind(String.valueOf(pair.get(0))), String.valueOf(pair.get(1)));
            })));
            Map<String, Integer> lines = new LinkedHashMap<>();
            entries(module.get("lines")).forEach((name, line) -> lines.put(name, ((Number) line).intValue()));
            Map<String, String> documentation = new LinkedHashMap<>();
            entries(module.get("documentation")).forEach((name, text) -> documentation.put(name, String.valueOf(text)));
            modules.put(path, new Module(path, text(module, PACKAGE), read(module.get("types"), TypeScriptModelFile::type),
                read(module.get(REASSIGNED), String.class::cast),
                read(module.get("javaImports"), imported -> new JavaImport(String.valueOf(((List<?>) imported).get(0)), String.valueOf(((List<?>) imported).get(1)))),
                lines, superArguments, documentation));
        }
        return modules;
    }

    private static Map<String, Object> type(Type type) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(PACKAGE, type.packageName());
        map.put("name", type.name());
        map.put("kind", type.kind().name());
        put(map, TYPE_PARAMETERS, list(type.typeParameters(), TypeScriptModelFile::typeParameter));
        put(map, "superclass", type.superclass() == null ? null : reference(type.superclass()));
        put(map, "interfaces", list(type.interfaces(), TypeScriptModelFile::reference));
        put(map, ANNOTATIONS, list(type.annotations(), TypeScriptModelFile::value));
        put(map, "constructor", type.constructor() == null ? null : method(type.constructor()));
        put(map, "methods", list(type.methods(), TypeScriptModelFile::method));
        put(map, "constants", type.enumConstants());
        put(map, "defaults", values(type.memberDefaults()));
        put(map, "export", type.exportName());
        put(map, "fields", list(type.fields(), TypeScriptModelFile::field));
        put(map, "otherConstructors", list(type.otherConstructors(), TypeScriptModelFile::method));
        return map;
    }

    private static Type type(Object written) {
        Map<?, ?> map = (Map<?, ?>) written;
        Object superclass = map.get("superclass");
        Object constructor = map.get("constructor");
        Map<String, Object> defaults = new LinkedHashMap<>();
        entries(map.get("defaults")).forEach((name, value) -> defaults.put(name, readValue(value)));
        return new Type(text(map, PACKAGE), text(map, "name"), typeKind(text(map, "kind")),
            read(map.get(TYPE_PARAMETERS), TypeScriptModelFile::typeParameter), superclass == null ? null : reference(superclass),
            read(map.get("interfaces"), TypeScriptModelFile::reference), read(map.get(ANNOTATIONS), value -> (Annotation) readValue(value)),
            constructor == null ? null : method(constructor), read(map.get("methods"), TypeScriptModelFile::method),
            read(map.get("constants"), String.class::cast), defaults, (String) map.get("export"), read(map.get("fields"), TypeScriptModelFile::field),
            read(map.get("otherConstructors"), TypeScriptModelFile::method));
    }

    private static Map<String, Object> field(Field field) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", field.name());
        map.put("type", reference(field.type()));
        flag(map, STATIC, field.isStatic());
        flag(map, "readonly", field.readonly());
        flag(map, "public", field.isPublic());
        flag(map, REASSIGNED, field.reassigned());
        flag(map, "parameter", field.parameter());
        put(map, ANNOTATIONS, list(field.annotations(), TypeScriptModelFile::value));
        return map;
    }

    private static Field field(Object written) {
        Map<?, ?> map = (Map<?, ?>) written;
        return new Field(text(map, "name"), reference(map.get("type")), flag(map, STATIC), flag(map, "readonly"), flag(map, "public"),
            flag(map, REASSIGNED), flag(map, "parameter"), read(map.get(ANNOTATIONS), value -> (Annotation) readValue(value)));
    }

    private static Map<String, Object> method(Method method) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", method.name());
        flag(map, STATIC, method.isStatic());
        flag(map, "abstract", method.isAbstract());
        flag(map, "protected", method.isProtected());
        put(map, TYPE_PARAMETERS, list(method.typeParameters(), TypeScriptModelFile::typeParameter));
        put(map, "parameters", list(method.parameters(), parameter -> {
            Map<String, Object> written = new LinkedHashMap<>();
            written.put("name", parameter.name());
            written.put("type", reference(parameter.type()));
            put(written, ANNOTATIONS, list(parameter.annotations(), TypeScriptModelFile::value));
            flag(written, "rest", parameter.rest());
            flag(written, "defaulted", parameter.defaulted());
            return written;
        }));
        map.put("returns", reference(method.returnType()));
        put(map, ANNOTATIONS, list(method.annotations(), TypeScriptModelFile::value));
        put(map, "property", method.property());
        put(map, "thrown", method.thrown().isEmpty() ? null : method.thrown());
        return map;
    }

    private static Method method(Object written) {
        Map<?, ?> map = (Map<?, ?>) written;
        return new Method(text(map, "name"), flag(map, STATIC), flag(map, "abstract"), read(map.get(TYPE_PARAMETERS), TypeScriptModelFile::typeParameter),
            read(map.get("parameters"), parameter -> {
                Map<?, ?> read = (Map<?, ?>) parameter;
                return new Parameter(text(read, "name"), reference(read.get("type")), read(read.get(ANNOTATIONS), value -> (Annotation) readValue(value)), flag(read, "rest"),
                    flag(read, "defaulted"));
            }), reference(map.get("returns")), read(map.get(ANNOTATIONS), value -> (Annotation) readValue(value)), flag(map, "protected"),
            (String) map.get("property"), map.get("thrown") instanceof List<?> thrown ? thrown.stream().map(String::valueOf).toList() : List.of());
    }

    private static Map<String, Object> typeParameter(TypeParameter parameter) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", parameter.name());
        put(map, "bound", parameter.bound() == null ? null : reference(parameter.bound()));
        return map;
    }

    private static TypeParameter typeParameter(Object written) {
        Map<?, ?> map = (Map<?, ?>) written;
        Object bound = map.get("bound");
        return new TypeParameter(text(map, "name"), bound == null ? null : reference(bound));
    }

    // A type without arguments that is neither a type variable nor nullable is its name
    private static Object reference(TypeReference type) {
        if (type.arguments().isEmpty() && !type.typeVariable() && !type.nullable() && !type.keyed() && !type.dictionary()) {
            return type.name();
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", type.name());
        put(map, "arguments", list(type.arguments(), TypeScriptModelFile::reference));
        flag(map, "variable", type.typeVariable());
        flag(map, "nullable", type.nullable());
        flag(map, "keyed", type.keyed());
        flag(map, "dictionary", type.dictionary());
        return map;
    }

    private static TypeReference reference(@Nullable Object written) {
        if (written instanceof String name) {
            return new TypeReference(name, List.of(), false, false);
        }
        if (!(written instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("The file of a model has no type where it needs one");
        }
        return new TypeReference(text(map, "name"), read(map.get("arguments"), TypeScriptModelFile::reference), flag(map, "variable"), flag(map, "nullable"),
            flag(map, "keyed"), flag(map, "dictionary"));
    }

    private static Map<String, Object> values(Map<String, Object> values) {
        Map<String, Object> written = new LinkedHashMap<>();
        values.forEach((name, value) -> written.put(name, value(value)));
        return written;
    }

    // The value of a member of an annotation or of an enum. A string and a boolean are themselves, and everything
    // else says what it is, so that a number comes back as the kind of number it was.
    private static Object value(Object value) {
        return switch (value) {
            case String text -> text;
            case Boolean flag -> flag;
            case Integer number -> Map.of("int", number);
            case Long number -> Map.of("long", number.toString());
            case Double number -> Map.of("double", number.toString());
            case Float number -> Map.of("float", number.toString());
            case BigInteger number -> Map.of("integer", number.toString());
            case BigDecimal number -> Map.of("decimal", number.toString());
            case ClassValue type -> Map.of("class", type.name());
            case EnumValue constant -> {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("enum", constant.type());
                map.put("constant", constant.constant());
                yield map;
            }
            case StaticCall call -> {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("call", call.type());
                map.put("method", call.method());
                yield map;
            }
            case Annotation annotation -> {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put(ANNOTATION, annotation.name());
                map.put("members", values(annotation.members()));
                yield map;
            }
            case List<?> list -> list(list, TypeScriptModelFile::value);
            default -> throw new IllegalArgumentException("A model holds a value that has no place in its file: " + value.getClass().getName());
        };
    }

    private static Object readValue(Object written) {
        if (written instanceof List<?> list) {
            return read(list, TypeScriptModelFile::readValue);
        }
        if (!(written instanceof Map<?, ?> map)) {
            return written;
        }
        if (map.containsKey(ANNOTATION)) {
            Map<String, Object> members = new LinkedHashMap<>();
            entries(map.get("members")).forEach((name, value) -> members.put(name, readValue(value)));
            return new Annotation(text(map, ANNOTATION), members);
        }
        if (map.containsKey("enum")) {
            return new EnumValue(text(map, "enum"), text(map, "constant"));
        }
        if (map.containsKey("call")) {
            return new StaticCall(text(map, "call"), text(map, "method"));
        }
        Map.Entry<?, ?> tagged = map.entrySet().iterator().next();
        String value = String.valueOf(tagged.getValue());
        return switch (String.valueOf(tagged.getKey())) {
            case "int" -> Integer.valueOf(value);
            case "long" -> Long.valueOf(value);
            case "double" -> Double.valueOf(value);
            case "float" -> Float.valueOf(value);
            case "integer" -> new BigInteger(value);
            case "decimal" -> new BigDecimal(value);
            case "class" -> new ClassValue(value);
            default -> throw new IllegalArgumentException("The file of a model holds a value this build does not read: " + tagged.getKey());
        };
    }

    private static <T> List<Object> list(List<T> items, Function<T, Object> write) {
        List<Object> written = new ArrayList<>(items.size());
        for (T item : items) {
            written.add(write.apply(item));
        }
        return written;
    }

    private static <T> List<T> read(@Nullable Object written, Function<Object, T> read) {
        List<T> items = new ArrayList<>();
        for (Object item : items(written)) {
            items.add(read.apply(item));
        }
        return List.copyOf(items);
    }

    private static List<?> items(@Nullable Object written) {
        return written instanceof List<?> list ? list : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entries(@Nullable Object written) {
        return written instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    // What is empty, absent or false is left out of the file
    private static void put(Map<String, Object> map, String name, @Nullable Object value) {
        if (value == null || value instanceof List<?> list && list.isEmpty() || value instanceof Map<?, ?> entries && entries.isEmpty()) {
            return;
        }
        map.put(name, value);
    }

    private static void flag(Map<String, Object> map, String name, boolean value) {
        if (value) {
            map.put(name, true);
        }
    }

    private static String text(Map<?, ?> map, String name) {
        if (map.get(name) instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("The file of a model has no [" + name + "] where it needs one");
    }

    private static TypeKind typeKind(String name) {
        return switch (name) {
            case "CLASS" -> TypeKind.CLASS;
            case "ABSTRACT_CLASS" -> TypeKind.ABSTRACT_CLASS;
            case "INTERFACE" -> TypeKind.INTERFACE;
            case "ENUM" -> TypeKind.ENUM;
            case "ANNOTATION" -> TypeKind.ANNOTATION;
            case "UNION" -> TypeKind.UNION;
            default -> throw new IllegalArgumentException("The file of a model names a kind of type this build does not know: " + name);
        };
    }

    private static SuperArgument.Kind superArgumentKind(String name) {
        return switch (name) {
            case "PARAMETER" -> SuperArgument.Kind.PARAMETER;
            case "STRING" -> SuperArgument.Kind.STRING;
            case "NUMBER" -> SuperArgument.Kind.NUMBER;
            case "BOOLEAN" -> SuperArgument.Kind.BOOLEAN;
            case "NULL" -> SuperArgument.Kind.NULL;
            default -> SuperArgument.Kind.OTHER;
        };
    }

    private static boolean flag(Map<?, ?> map, String name) {
        return Boolean.TRUE.equals(map.get(name));
    }

    /**
     * The mapper is looked up on first use, so a missing implementation fails the read that needed it.
     */
    private static final class Mapper {
        static final JsonMapper INSTANCE = JsonMapper.createDefault();
    }
}
