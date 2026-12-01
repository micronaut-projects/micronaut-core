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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes what a native image needs to know of the Java that the JavaScript of a compilation reaches. GraalJS finds
 * the members of a Java object by reflection, and a native image has only the members it was told of when it was
 * built. The build knows which those can be:
 *
 * <ul>
 * <li>The Java types the build wrote for the TypeScript ones, whose constructors, methods and fields JavaScript and
 * the run time use.</li>
 * <li>The Java types the sources import, and those the Java types of the TypeScript classes name. Of each, the
 * public methods and fields whose name the emitted JavaScript reads from an object, and then the same of every type
 * such a method takes or returns: {@code request.getHeaders().get("Accept")} names {@code getHeaders} and {@code get},
 * so what the first returns has the second. A member is registered on the type that declares it, which is where the
 * engine finds it for an object of any class that has it from there.</li>
 * <li>The functional interfaces a function may be handed to, each of which is implemented by a proxy class. An
 * interface that describes a type, as {@code java.lang.reflect.GenericArrayType} does, is none of them, since a
 * proxy class of one breaks the build of an image.</li>
 * </ul>
 *
 * <p>What the run time itself needs is in the metadata of its own module. A member whose name the JavaScript computes
 * is not found here, and is registered by hand.</p>
 */
@Internal
final class TypeScriptNativeImage {

    /**
     * Where the metadata of compilations is kept, below {@code META-INF}, for which the build names no group.
     */
    static final String DEFAULT_GROUP = "io.micronaut.typescript";

    private static final String TYPE_ENTRY_START = "    { \"type\": \"";
    // a name read from an object, as in request.getHeaders or request?.getHeaders, and one written as a string, as
    // in request["getHeaders"]
    private static final Pattern MEMBER = Pattern.compile("\\.\\s*([A-Za-z_$][\\w$]*)|[\"'`]([A-Za-z_$][\\w$]*)[\"'`]");
    // what JavaScript has as a value of its own and never as a Java object
    private static final Set<String> VALUES = Set.of("java.lang.String", "java.lang.Boolean", "java.lang.Byte", "java.lang.Short", "java.lang.Integer",
        "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Character", "java.lang.Void", "java.lang.Number");
    // what a signature names of the run time, as the Java types of the TypeScript classes do: JavaScript is not handed
    // it, unless a source imports it
    private static final List<String> RUN_TIME = List.of("io.micronaut.context.typescript.", "io.micronaut.context.polyglot.", "org.graalvm.polyglot.");
    private static final String CONSTRUCTOR = "<init>";

    private final Elements elements;
    private final Types types;
    private final Set<String> names;
    private final Set<String> written;
    // the members registered of each type, by its binary name
    private final Map<String, Members> registered = new TreeMap<>();
    private final Deque<TypeElement> pending = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();
    private final Set<Element> seenVariables = new HashSet<>();

    private TypeScriptNativeImage(Elements elements, Types types, Set<String> names, Set<String> written) {
        this.elements = elements;
        this.types = types;
        this.names = names;
        this.written = written;
    }

    /**
     * Finds the names of the members a module reads from objects, whatever the objects are.
     *
     * @param javaScript The JavaScript of a module
     * @return The names that follow a dot, and those written as a string
     */
    static Set<String> memberNames(String javaScript) {
        Set<String> names = new HashSet<>();
        Matcher member = MEMBER.matcher(javaScript);
        while (member.find()) {
            names.add(member.group(1) != null ? member.group(1) : member.group(2));
        }
        return names;
    }

    /**
     * Writes the metadata of a compilation.
     *
     * @param elements The elements of the compilation
     * @param types The types of the compilation
     * @param written The names of the Java types the build wrote for the TypeScript ones
     * @param imported The names of the Java types the sources import
     * @param constructed Those of them the emitted JavaScript has as a value, which it may create an object of
     * @param names The names of the members the emitted JavaScript reads
     * @param functions The binary names of the functional interfaces a function may be handed to
     * @return The metadata, as the content of a {@code reachability-metadata.json} file
     */
    static String metadata(Elements elements, Types types, Collection<String> written, Collection<String> imported, Collection<String> constructed,
                           Set<String> names, Collection<String> functions) {
        TypeScriptNativeImage metadata = new TypeScriptNativeImage(elements, types, names, new TreeSet<>(written));
        for (String name : metadata.written) {
            // what the Java type of a TypeScript class names is what TypeScript is handed and hands over
            TypeElement type = elements.getTypeElement(name);
            if (type != null) {
                metadata.mentionSignatures(type);
            }
        }
        Set<String> created = new HashSet<>(constructed);
        for (String name : new TreeSet<>(imported)) {
            TypeElement type = elements.getTypeElement(name.replace('$', '.'));
            if (type != null) {
                metadata.enqueue(type);
                if (created.contains(name)) {
                    metadata.constructors(type);
                }
            }
        }
        metadata.close();
        return metadata.write(new TreeSet<>(functions));
    }

    /**
     * Names the directory of a compilation that has no name of its own.
     *
     * @param metadata The content of the file
     * @return A name by what the metadata lists, so that the application and its tests, which are compiled apart, do
     *     not write to one path
     */
    static String nameOf(String metadata) {
        try {
            return "sources-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(metadata.getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void close() {
        while (!pending.isEmpty()) {
            TypeElement type = pending.poll();
            String name = elements.getBinaryName(type).toString();
            if (isPublic(type)) {
                // a type that is registered has every member looked up, and a call of one that is not registered
                // fails with an error that names it, where a type that is not registered seems to have no members
                members(name);
            }
            if (type.getKind() == ElementKind.ANNOTATION_TYPE) {
                // an annotation is a class where Java takes one, and JavaScript calls nothing of it
                continue;
            }
            for (TypeElement declaring : hierarchy(type)) {
                if (isPublic(declaring)) {
                    register(declaring, elements.getBinaryName(declaring).toString(), false);
                } else if (isPublic(type) && declaring.getKind() == ElementKind.CLASS) {
                    // A class that is not public, as AbstractNettyHttpRequest, whose public methods the public class
                    // has: Java writes a bridge of each into the public class, which is where the engine finds it.
                    // Java bridges no field.
                    register(declaring, name, true);
                }
            }
        }
    }

    // The members of one type that the JavaScript may name, registered on the type of that name: its instance
    // methods alone where that is a public class that has them through bridges
    private void register(TypeElement declaring, String name, boolean bridged) {
        for (Element member : declaring.getEnclosedElements()) {
            if (!member.getModifiers().contains(Modifier.PUBLIC) || !names.contains(member.getSimpleName().toString())
                || bridged && (member.getKind() != ElementKind.METHOD || member.getModifiers().contains(Modifier.STATIC))) {
                continue;
            }
            if (member.getKind() == ElementKind.METHOD) {
                ExecutableElement method = (ExecutableElement) member;
                members(name).methods.add(signature(method.getSimpleName().toString(), method));
                mention(method.getReturnType());
                method.getParameters().forEach(parameter -> mention(parameter.asType()));
            } else if (member.getKind() == ElementKind.FIELD || member.getKind() == ElementKind.ENUM_CONSTANT) {
                members(name).fields.add(member.getSimpleName().toString());
                mention(member.asType());
            } else if (member instanceof TypeElement nested) {
                enqueue(nested);
            }
        }
    }

    private void constructors(TypeElement type) {
        if (!isPublic(type) || type.getModifiers().contains(Modifier.ABSTRACT)) {
            return;
        }
        String name = elements.getBinaryName(type).toString();
        for (Element member : type.getEnclosedElements()) {
            if (member.getKind() == ElementKind.CONSTRUCTOR && member.getModifiers().contains(Modifier.PUBLIC)) {
                ExecutableElement constructor = (ExecutableElement) member;
                members(name).methods.add(signature(CONSTRUCTOR, constructor));
                constructor.getParameters().forEach(parameter -> mention(parameter.asType()));
            }
        }
    }

    // Every type the public members of a written type name, and what the type extends and implements
    private void mentionSignatures(TypeElement type) {
        for (TypeMirror supertype : types.directSupertypes(type.asType())) {
            mention(supertype);
        }
        for (Element member : type.getEnclosedElements()) {
            if (!member.getModifiers().contains(Modifier.PUBLIC)) {
                continue;
            }
            if (member instanceof ExecutableElement executable) {
                mention(executable.getReturnType());
                executable.getParameters().forEach(parameter -> mention(parameter.asType()));
            } else if (member.getKind() == ElementKind.FIELD) {
                mention(member.asType());
            }
        }
    }

    private void mention(TypeMirror type) {
        switch (type.getKind()) {
            case DECLARED -> {
                DeclaredType declared = (DeclaredType) type;
                TypeElement named = (TypeElement) declared.asElement();
                if (RUN_TIME.stream().noneMatch(named.getQualifiedName().toString()::startsWith)) {
                    enqueue(named);
                }
                declared.getTypeArguments().forEach(this::mention);
            }
            case ARRAY -> mention(((ArrayType) type).getComponentType());
            case TYPEVAR -> {
                TypeVariable variable = (TypeVariable) type;
                if (seenVariables.add(variable.asElement())) {
                    mention(variable.getUpperBound());
                }
            }
            case WILDCARD -> {
                WildcardType wildcard = (WildcardType) type;
                if (wildcard.getExtendsBound() != null) {
                    mention(wildcard.getExtendsBound());
                }
                if (wildcard.getSuperBound() != null) {
                    mention(wildcard.getSuperBound());
                }
            }
            case INTERSECTION -> ((IntersectionType) type).getBounds().forEach(this::mention);
            default -> {
                // a primitive, or nothing
            }
        }
    }

    private void enqueue(TypeElement type) {
        String name = elements.getBinaryName(type).toString();
        if (!VALUES.contains(name) && !written.contains(type.getQualifiedName().toString()) && seen.add(name)) {
            pending.add(type);
        }
    }

    // A type with everything it extends and implements, each once
    private Set<TypeElement> hierarchy(TypeElement type) {
        Set<TypeElement> all = new LinkedHashSet<>();
        Deque<TypeElement> next = new ArrayDeque<>();
        next.add(type);
        while (!next.isEmpty()) {
            TypeElement current = next.poll();
            if (!all.add(current)) {
                continue;
            }
            for (TypeMirror supertype : types.directSupertypes(current.asType())) {
                if (supertype.getKind() == TypeKind.DECLARED) {
                    next.add((TypeElement) ((DeclaredType) supertype).asElement());
                }
            }
        }
        return all;
    }

    // Whether the engine reads the members of the type: it does of a public type, and of a nested one whose
    // enclosing types are public too
    private static boolean isPublic(TypeElement type) {
        for (Element current = type; current instanceof TypeElement; current = current.getEnclosingElement()) {
            if (!current.getModifiers().contains(Modifier.PUBLIC)) {
                return false;
            }
        }
        return true;
    }

    private Members members(String type) {
        return registered.computeIfAbsent(type, ignored -> new Members());
    }

    private String signature(String name, ExecutableElement executable) {
        StringBuilder signature = new StringBuilder("{ \"name\": \"").append(name).append("\", \"parameterTypes\": [");
        String separator = "";
        for (VariableElement parameter : executable.getParameters()) {
            signature.append(separator).append('"').append(typeName(types.erasure(parameter.asType()))).append('"');
            separator = ", ";
        }
        return signature.append("] }").toString();
    }

    // The name the metadata has for the type of a parameter
    private String typeName(TypeMirror erased) {
        return switch (erased.getKind()) {
            case ARRAY -> typeName(((ArrayType) erased).getComponentType()) + "[]";
            case DECLARED -> elements.getBinaryName((TypeElement) ((DeclaredType) erased).asElement()).toString();
            case TYPEVAR -> typeName(types.erasure(((TypeVariable) erased).getUpperBound()));
            default -> erased.toString();
        };
    }

    private String write(Set<String> functions) {
        StringBuilder json = new StringBuilder("{\n  \"reflection\": [");
        String separator = "\n";
        for (String type : written) {
            json.append(separator).append(TYPE_ENTRY_START).append(binaryName(type))
                .append("\", \"allPublicConstructors\": true, \"allPublicMethods\": true, \"allPublicFields\": true }");
            separator = ",\n";
        }
        for (Map.Entry<String, Members> type : registered.entrySet()) {
            json.append(separator).append(TYPE_ENTRY_START).append(type.getKey()).append('"');
            Members members = type.getValue();
            if (!members.methods.isEmpty()) {
                json.append(", \"methods\": [\n      ").append(String.join(",\n      ", members.methods)).append("\n    ]");
            }
            if (!members.fields.isEmpty()) {
                json.append(", \"fields\": [");
                String between = "";
                for (String field : members.fields) {
                    json.append(between).append("{ \"name\": \"").append(field).append("\" }");
                    between = ", ";
                }
                json.append(']');
            }
            json.append(" }");
            separator = ",\n";
        }
        for (String function : functions) {
            // only one that a type JavaScript reaches has a method of: a proxy class of every functional interface of
            // the class path is a class each in the image, of which a small application uses a few
            if (describesType(function) || !seen.contains(function) && !registered.containsKey(function)) {
                continue;
            }
            // the engine implements the interface with a proxy class, and reads its method to do so
            if (!registered.containsKey(function)) {
                json.append(separator).append(TYPE_ENTRY_START).append(function).append("\" }");
                separator = ",\n";
            }
            json.append(separator).append("    { \"type\": { \"proxy\": [\"").append(function).append("\"] } }");
            separator = ",\n";
        }
        return json.append("\n  ]\n}\n").toString();
    }

    /**
     * Whether an interface is one of those of reflection that describe a type. No function is handed over as one,
     * and a proxy class of one breaks the build of an image: the engine asks a generic array type for the type of
     * its components in the code it compiles as the application runs, and with a proxy class among the classes
     * that could answer, that code reaches every invocation handler of the image. The build of an image refuses
     * that ("Blocklisted methods are reachable for runtime compilation").
     *
     * @param function The binary name of a functional interface
     * @return Whether it is {@code java.lang.reflect.Type}, or extends it
     */
    private boolean describesType(String function) {
        TypeElement described = elements.getTypeElement(java.lang.reflect.Type.class.getName());
        TypeElement type = elements.getTypeElement(function.replace('$', '.'));
        return described != null && type != null && types.isSubtype(types.erasure(type.asType()), types.erasure(described.asType()));
    }

    private String binaryName(String qualifiedName) {
        TypeElement type = elements.getTypeElement(qualifiedName);
        return type == null ? qualifiedName : elements.getBinaryName(type).toString();
    }

    private static final class Members {
        final Set<String> methods = new TreeSet<>();
        final Set<String> fields = new TreeSet<>();
    }
}
