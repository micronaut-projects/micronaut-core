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

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptDocumentation;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the elements of one compilation share: the model of the TypeScript sources, the Java compilation that hosts
 * them, and how a type a source names becomes an element.
 */
@Internal
final class TypeScriptProcessingEnvironment {

    static final String JS_ERROR = "io.micronaut.context.typescript.JsError";
    /**
     * What the constructor of the Java type of a test takes after the parameters of the TypeScript constructor.
     * JUnit creates the object of a test, so no application context gives it event loops as it gives them to a
     * bean it creates. Micronaut Test resolves the parameters of the constructor as it injects a bean, and the
     * run time is the one of the application the test runs in.
     */
    static final String INJECTION_HOOK_NAME = "micronautFieldsInjected";
    static final Parameter TEST_RUNTIME = new Parameter("micronautRuntime",
        new TypeReference("io.micronaut.context.typescript.JsRuntime", List.of(), false, false), List.of());
    private static final String JUNIT = "org.junit.jupiter.";
    private static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    // a class the configuration is bound to keeps its values where the framework sets them, in Java
    private static final String CONFIGURATION_READER = "io.micronaut.context.annotation.ConfigurationReader";
    private static final Set<String> DATA_STEREOTYPES = Set.of(INTROSPECTED, CONFIGURATION_READER);
    private static final String POST_CONSTRUCT = "jakarta.annotation.PostConstruct";
    private static final Set<String> PARAMETER_INJECTION_STEREOTYPES = Set.of("jakarta.inject.Inject", "jakarta.inject.Qualifier",
        "io.micronaut.context.annotation.Value", "io.micronaut.context.annotation.Property", "io.micronaut.context.annotation.Parameter");
    private static final String CONFIGURATION_INJECT = "io.micronaut.context.annotation.ConfigurationInject";
    private static final String PARAMETER = "io.micronaut.context.annotation.Parameter";
    private static final String FACTORY = "io.micronaut.context.annotation.Factory";
    private static final String BEAN = "io.micronaut.context.annotation.Bean";
    private static final String PRE_DESTROY = "jakarta.annotation.PreDestroy";
    private static final String BINDABLE = "io.micronaut.core.bind.annotation.Bindable";
    // injected last by a class that has injected fields: see addInjectionHooks
    private static final Method INJECTION_HOOK = new Method(INJECTION_HOOK_NAME, false, false, List.of(), List.of(), TypeReference.VOID,
        List.of(new Annotation("jakarta.inject.Inject", Map.of())));
    // what makes a method one that Micronaut calls while it creates a bean
    private static final Set<String> CREATION_STEREOTYPES = Set.of("jakarta.inject.Inject", POST_CONSTRUCT);
    // the methods every Java object has that a method of TypeScript cannot stand in for, those the build writes for
    // data, and those of an exception
    private static final Set<String> OBJECT_METHODS = Set.of("getClass", "notify", "notifyAll", "wait", "finalize", "hashCode");
    // the methods of Object by their name and the number of their parameters
    private static final Set<String> OBJECT_SIGNATURES = Set.of("getClass/0", "notify/0", "notifyAll/0", "wait/0", "wait/1", "wait/2",
        "finalize/0", "clone/0", "hashCode/0", "toString/0", "equals/1");
    // those of them that are final
    private static final Set<String> FINAL_OBJECT_SIGNATURES = Set.of("getClass/0", "notify/0", "notifyAll/0", "wait/0", "wait/1", "wait/2");
    private static final Set<String> GENERATED_METHODS = Set.of("fromPolyglotValue", "asPolyglotValue", "readPolyglotValue");
    private static final Set<String> THROWABLE_METHODS = Set.of("getMessage", "getLocalizedMessage", "getCause", "initCause", "toString", "printStackTrace",
        "fillInStackTrace", "getStackTrace", "setStackTrace", "addSuppressed", "getSuppressed", "getName", "micronautThrown", "micronautMessage");
    // what makes a field of a Java class one that Micronaut injects
    private static final Set<String> INJECTED_STEREOTYPES = Set.of("jakarta.inject.Inject", "jakarta.inject.Qualifier",
        "io.micronaut.context.annotation.Value", "io.micronaut.context.annotation.Property");
    private static final Map<String, String> BOXED = Map.of(
        "int", "java.lang.Integer", "long", "java.lang.Long", "double", "java.lang.Double",
        "boolean", "java.lang.Boolean", "void", "java.lang.Void"
    );

    private static final String BYTES = "byte[]";
    // what the configuration is bound to an interface of getters by
    private static final Set<String> ALLOWS_REFLECTION = Set.of("io.micronaut.core.annotation.AllowsReflection");
    private static final Set<String> CONFIGURATION_INTERFACES = Set.of("io.micronaut.context.annotation.ConfigurationProperties", "io.micronaut.context.annotation.EachProperty");

    private final JavaVisitorContext java;
    private final Map<String, Type> types = new LinkedHashMap<>();
    // the methods @Bean names to run before destruction, by their names, with the types they are named for
    private @Nullable Map<String, Set<String>> namedBeforeDestruction;
    private final Map<String, String> modulePaths = new HashMap<>();
    // how many arguments the constructor of a class passes to super(), by the name of the class
    private final Map<String, List<SuperArgument>> superArguments = new HashMap<>();
    private final Set<String> refusedJavaBases = new HashSet<>();
    private final Map<String, String> sources = new HashMap<>();
    // what keeps the types of the sources from being Java types of their own
    private final List<String> conflicts = new ArrayList<>();
    private final Map<String, Integer> lines = new HashMap<>();
    private final Map<String, String> documentation = new HashMap<>();
    private final Map<String, TypeScriptClassElement> classes = new HashMap<>();
    private final Map<String, Boolean> data = new HashMap<>();
    // the interfaces and object type aliases that are data by their shape
    private final Set<String> shapes = new LinkedHashSet<>();
    // the interfaces and object type aliases that have nothing but properties, whether they are data or not
    private final Set<String> propertiesOnly = new HashSet<>();
    // the aliases of unions of string literals that a signature names, which are enums to Java
    private final Set<String> unions = new HashSet<>();
    // the types of sources that were compiled before, whose Java types are on the class path
    private final Set<String> compiledBefore = new HashSet<>();
    // what visitors annotated the type of a member with, by the member
    private final Map<String, ElementAnnotationMetadata> typeUses = new HashMap<>();
    private final TypeScriptStubs stubs;
    private final TypeScriptAnnotationMetadataBuilder metadataBuilder;
    private final TypeScriptElementAnnotationMetadataFactory metadataFactory;
    private final TypeScriptVisitorContext visitorContext;
    private boolean addedMembersHidden;

    /**
     * @param java The context of the Java compilation
     * @param modules The model of the sources being compiled
     * @param library The model of the sources that were compiled before and that the sources import from, such as
     *     those of an application for its tests. A type of theirs is to the sources what it was where it was
     *     compiled, and nothing is written for it again.
     * @param extensions What the compilation has beside what the class path of the build registers
     */
    TypeScriptProcessingEnvironment(JavaVisitorContext java, List<Module> modules, List<Module> library, TypeScriptProcessingExtensions extensions) {
        this.java = java;
        library.forEach(module -> module.types().forEach(type -> compiledBefore.add(type.qualifiedName())));
        // a type of the sources being compiled replaces one of that name
        modules.forEach(module -> module.types().forEach(type -> compiledBefore.remove(type.qualifiedName())));
        Set<Type> ofLibrary = new HashSet<>();
        library.forEach(module -> ofLibrary.addAll(module.types()));
        List<Module> all = new ArrayList<>(library);
        all.addAll(modules);
        for (Module module : all) {
            String file = fileName(module);
            String path = "/" + (module.packageName().isEmpty() ? "" : module.packageName().replace('.', '/') + "/")
                + (file.contains(".") ? file.substring(0, file.lastIndexOf('.')) : file) + ".js";
            String source = source(module);
            for (Type type : module.types()) {
                Type declared = types.get(type.qualifiedName());
                if (declared != null && declared.isClass() && type.isClass() && declared.exportName() != null && !compiledBefore.contains(type.qualifiedName())
                    && !source.equals(sources.get(type.qualifiedName())) && modules.contains(module) && !ofLibrary.contains(declared)) {
                    if (type.exportName() == null) {
                        // the class that its module keeps to itself is nothing to Java beside the one that is exported
                        continue;
                    }
                    conflicts.add("The class [" + type.qualifiedName() + "] is exported by [" + sources.get(type.qualifiedName()) + "] and by [" + source
                        + "], which are one Java package: to Java they are one class. Give one of them another name, or declare it in another directory");
                }
                types.put(type.qualifiedName(), type);
                modulePaths.put(type.qualifiedName(), path);
                List<SuperArgument> passed = module.superArguments().get(type.name());
                if (passed != null) {
                    superArguments.put(type.qualifiedName(), passed);
                }
                sources.put(type.qualifiedName(), source);
                String prefix = type.name() + ".";
                module.lines().forEach((key, line) -> {
                    if (key.equals(type.name()) || key.startsWith(prefix)) {
                        lines.put(type.qualifiedName() + key.substring(type.name().length()), line);
                    }
                });
                module.documentation().forEach((key, comment) -> {
                    if (key.equals(type.name()) || key.startsWith(prefix)) {
                        documentation.put(type.qualifiedName() + key.substring(type.name().length()), comment);
                    }
                });
            }
        }
        resolveShapes();
        // A shape has a Java type from the moment a signature names it. One that the sources compiled before declare
        // and that only these sources name has none yet, so it is written with the types of these sources.
        compiledBefore.removeIf(name -> (shapes.contains(name) || unions.contains(name)) && java.getElements().getTypeElement(name) == null);
        types.replaceAll((name, type) -> withOptionalParameters(type, false));
        TypeScriptOverrides.apply(types, BOXED);
        // a type whose Java type is not where it should be is left to the Java compiler to miss, where it is named
        this.stubs = new TypeScriptStubs(java.getElements(), types, this::isData, this::isInjected, this::isInjection, this::isConfiguration, this::isDataMethod,
            type -> hasJavaType(type) && (!compiledBefore.contains(type.qualifiedName()) || java.getElements().getTypeElement(type.qualifiedName()) != null));
        this.metadataBuilder = new TypeScriptAnnotationMetadataBuilder(java, stubs, extensions);
        this.metadataFactory = new TypeScriptElementAnnotationMetadataFactory(false, metadataBuilder, java.getElementAnnotationMetadataFactory());
        this.visitorContext = new TypeScriptVisitorContext(this);
        // Java creates the objects of data too, as where a request is read: what it has nothing for is null to the
        // constructor, which then leaves the property as the class starts it
        types.replaceAll((name, type) -> type.isClass() ? withOptionalParameters(type, true) : type);
        addInjectionHooks();
    }

    // A parameter with a default value may be left out, which is null to Java: JavaScript is given undefined for it,
    // and the default applies
    private static Type withOptionalParameters(Type type, boolean ofConstructor) {
        Method constructor = ofConstructor && type.constructor() != null ? withOptionalParameters(type.constructor()) : type.constructor();
        List<Method> methods = ofConstructor || type.isAnnotation() ? type.methods() : type.methods().stream().map(TypeScriptProcessingEnvironment::withOptionalParameters).toList();
        return new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(), type.annotations(), constructor,
            methods, type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors());
    }

    private static Method withOptionalParameters(Method method) {
        if (method.parameters().stream().noneMatch(Parameter::defaulted)) {
            return method;
        }
        List<Parameter> parameters = method.parameters().stream()
            .map(parameter -> parameter.defaulted() ? parameter.with(parameter.type().asNullable(), parameter.annotations()) : parameter).toList();
        return new Method(method.name(), method.isStatic(), method.isAbstract(), method.typeParameters(), parameters, method.returnType(), method.annotations(),
            method.isProtected(), method.property(), method.thrown());
    }

    JavaVisitorContext java() {
        return java;
    }

    Map<String, Type> types() {
        return types;
    }

    /**
     * Whether a type has a Java type. An interface or an alias of an object type that has nothing but properties has
     * one where it is data, which is when a signature names it. Before that Java sees nothing of it: a Java
     * interface without methods would be in the way of the data class a later source set needs under that name.
     * An alias of a union of string literals is an enum to Java from the moment a signature names it, in the same
     * way: nothing of it exists in JavaScript, so until then there is nothing for Java to have.
     *
     * @param type A type of the sources, or of the sources compiled before
     * @return Whether a Java type stands for it
     */
    boolean hasJavaType(Type type) {
        if (type.kind() == TypeKind.UNION) {
            return unions.contains(type.qualifiedName());
        }
        return !propertiesOnly.contains(type.qualifiedName()) || shapes.contains(type.qualifiedName());
    }

    /**
     * @param type A type of the sources, or of the sources compiled before
     * @return Whether this compilation writes its Java type, and what belongs to it: it has one, which is not on the
     *     class path already
     */
    boolean isWritten(Type type) {
        return hasJavaType(type) && !compiledBefore.contains(type.qualifiedName());
    }

    /**
     * @param type A type
     * @return Whether it is one of the sources compiled before, whose Java type is on the class path
     */
    boolean isCompiledBefore(Type type) {
        return compiledBefore.contains(type.qualifiedName());
    }

    /**
     * @return The types of the sources compiled before whose Java types are not on the class path, where they
     *     should be: those sources were not compiled, or these are not compiled against their classes
     */
    List<String> missingJavaTypes() {
        List<String> missing = new ArrayList<>();
        for (Type type : types.values()) {
            if (compiledBefore.contains(type.qualifiedName()) && hasJavaType(type) && java.getElements().getTypeElement(type.qualifiedName()) == null) {
                missing.add(type.qualifiedName());
            }
        }
        return missing;
    }

    /**
     * @return What keeps the types of the sources from being Java types of their own
     */
    List<String> conflicts() {
        return conflicts;
    }

    /**
     * Where a declaration is written, for a message of the build to name.
     *
     * @param qualifiedName The name of a type of the sources
     * @param member The name of a member of the type, {@code constructor} for its constructor, or null for the type
     * @return The source and the line, as {@code app/books.ts:12}, the line of the type where the member's is not
     *     known, or null for a type that is not of the sources
     */
    @Nullable String position(String qualifiedName, @Nullable String member) {
        String source = sources.get(qualifiedName);
        if (source == null) {
            return null;
        }
        Integer line = member == null ? null : lines.get(qualifiedName + "." + member);
        if (line == null) {
            line = lines.get(qualifiedName);
        }
        return line == null ? source : source + ":" + line;
    }

    /**
     * @param module A module of the sources
     * @return The source as a message names it: its path below the source directory
     */
    static String source(Module module) {
        return (module.packageName().isEmpty() ? "" : module.packageName().replace('.', '/') + "/") + fileName(module);
    }

    // The name of the file of a module, without its directory, whichever separator the path of the file has
    private static String fileName(Module module) {
        String path = module.fileName().replace('\\', '/');
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /**
     * @param qualifiedName The name of a type of the sources
     * @param member The name of a member of it, {@code constructor} for its constructor, or null for the type itself
     * @return The documentation comment of the declaration, without its markers, or null if it has none
     */
    @Nullable String documentation(String qualifiedName, @Nullable String member) {
        return documentation.get(member == null ? qualifiedName : qualifiedName + "." + member);
    }

    /**
     * @param qualifiedName The name of a class of the sources
     * @param callable The name of a method of it, or {@code constructor}
     * @param parameter The name of a parameter of that method
     * @return What the sources say about the parameter: in a comment of its own, or in a {@code @param} tag of the
     *     comment of the method. Null if they say nothing.
     */
    @Nullable String parameterDocumentation(String qualifiedName, String callable, String parameter) {
        String own = documentation.get(qualifiedName + "." + callable + "(" + parameter + ")");
        if (own != null) {
            return TypeScriptDocumentation.description(own);
        }
        String ofCallable = documentation.get(qualifiedName + "." + callable);
        return ofCallable == null ? null : TypeScriptDocumentation.parameter(ofCallable, parameter);
    }

    /**
     * @param qualifiedName The name of a class of the sources
     * @return What its constructor passes to {@code super()}, or null if it has no constructor that calls it
     */
    @Nullable List<SuperArgument> superArguments(String qualifiedName) {
        return superArguments.get(qualifiedName);
    }

    /**
     * Says that a class cannot extend the Java class it names, which the build has reported. The class is then
     * treated as one that extends nothing, so that the one message is not followed by others.
     *
     * @param qualifiedName The name of the class
     */
    void refuseJavaBase(String qualifiedName) {
        refusedJavaBases.add(qualifiedName);
    }

    boolean isJavaBaseRefused(String qualifiedName) {
        return refusedJavaBases.contains(qualifiedName);
    }

    /**
     * @param qualifiedName The name of a type of the sources
     * @return The absolute path the JavaScript module that declares it is imported by at run time
     */
    String modulePath(String qualifiedName) {
        String path = modulePaths.get(qualifiedName);
        if (path == null) {
            throw new IllegalArgumentException("Not a type of the sources: " + qualifiedName);
        }
        return path;
    }

    /**
     * Whether the objects of a class are data: the class, or one it extends, is marked as introspected or as a class
     * the configuration is bound to, by the annotation itself or by one that carries it. The Java type of such a class keeps the values of the properties,
     * and an object is copied when it passes between Java and JavaScript. It is decided from the decorators as they
     * are written, since it shapes the Java type and is asked before that type exists.
     *
     * @param type A type of the sources
     * @return Whether its objects are data
     */
    boolean isData(Type type) {
        if (!type.isClass()) {
            return shapes.contains(type.qualifiedName());
        }
        if (isConfigurationInterface(type)) {
            return false;
        }
        Boolean known = data.get(type.qualifiedName());
        if (known == null) {
            // a class that extends itself is refused by the compiler, so the chain ends
            data.put(type.qualifiedName(), false);
            TypeReference superclass = type.superclass();
            Type extended = superclass == null ? null : types.get(superclass.name());
            known = isIntrospected(type.annotations(), new HashSet<>()) || extended != null && isData(extended) || isException(type);
            data.put(type.qualifiedName(), known);
        }
        return known;
    }

    /**
     * Whether a class is the TypeScript form of an interface the configuration is bound to: an abstract class marked
     * with {@code @ConfigurationProperties} or {@code @EachProperty} that has no fields, no superclass and no constructor that takes anything,
     * and only methods the framework provides. Micronaut implements such a type when it is an interface, which is
     * what the build writes for it, and the class is never created.
     *
     * @param type A type of the sources
     * @return Whether it is written as an interface the configuration is bound to
     */
    boolean isConfigurationInterface(Type type) {
        if (type.kind() != TypeKind.ABSTRACT_CLASS || type.superclass() != null || !type.fields().isEmpty() || type.methods().isEmpty()
            || type.constructor() != null && !type.constructor().parameters().isEmpty()) {
            return false;
        }
        return type.methods().stream().allMatch(method -> !method.isStatic() && method.isAbstract())
            && (type.annotations().stream().anyMatch(annotation -> CONFIGURATION_INTERFACES.contains(annotation.name())) || allowsReflection(type));
    }

    /**
     * Whether a framework reads the Java type of an abstract class by reflection, and so needs it to be a Java
     * interface that carries the annotations of the source: the class is one whose every method the framework
     * implements, and it is marked {@code @AllowsReflection}, by itself, by an annotation that carries the hint, as
     * the one of an AI service does, or by a mapper of the build. A proxy of the JDK implements an interface and
     * nothing else, and what creates it reads the annotations from the interface and not from Micronaut.
     *
     * @param type A type of the sources
     * @return Whether its Java type is an interface with the annotations of the source
     */
    boolean isReflectedInterface(Type type) {
        return allowsReflection(type) && isConfigurationInterface(type);
    }

    private boolean allowsReflection(Type type) {
        return hasStereotype(type.annotations(), ALLOWS_REFLECTION, new HashSet<>());
    }

    /**
     * Finds the interfaces and the aliases of object types that are data by their shape: they declare properties and
     * no method, and a signature the build sees names them, of a class, of an interface with methods, or of another
     * such shape. A type argument of what a class extends or implements names them too, and the bound of a type
     * variable, since Java has to have a type there. A shape cannot carry a decorator, so there is nothing else to
     * go by. The signatures of the sources compiled before count as those of the sources do. The model of each is replaced
     * by one that has the properties of the interfaces it extends as its own, and a constructor that takes every
     * property: its Java type is written as that of a data class, and an object of it in JavaScript is a plain
     * object.
     */
    private void resolveShapes() {
        Map<String, List<Field>> candidates = new LinkedHashMap<>();
        for (Type type : List.copyOf(types.values())) {
            List<Field> properties = shapeProperties(type, new HashSet<>());
            if (properties != null && !properties.isEmpty()) {
                candidates.put(type.qualifiedName(), properties);
                propertiesOnly.add(type.qualifiedName());
            }
        }
        Deque<String> named = new ArrayDeque<>();
        for (Type type : types.values()) {
            if (candidates.containsKey(type.qualifiedName())) {
                continue;
            }
            if (type.isAnnotation()) {
                // a member of a union that has a name is of the Java enum, as a member of an enum is
                type.methods().forEach(member -> names(member.returnType(), named));
                continue;
            }
            Method constructor = type.constructor();
            if (constructor != null) {
                constructor.parameters().forEach(parameter -> names(parameter.type(), named));
            }
            // What a class or an interface extends or implements has the shape it names and is no value of it. What
            // it passes as a type argument, and what bounds a type variable, is a type Java has to have.
            if (type.superclass() != null) {
                type.superclass().arguments().forEach(argument -> names(argument, named));
            }
            type.interfaces().forEach(extended -> extended.arguments().forEach(argument -> names(argument, named)));
            type.typeParameters().forEach(parameter -> bounds(parameter, named));
            for (Method method : type.methods()) {
                names(method.returnType(), named);
                for (Parameter parameter : method.parameters()) {
                    names(parameter.type(), named);
                    // what the schema that checks a parameter takes is what a caller sends: Java has a type for it,
                    // which the annotation of the parameter names
                    for (Annotation annotation : parameter.annotations()) {
                        if (annotation.name().equals(io.micronaut.typescript.compiler.TypeScriptModel.CHECKED)
                            && annotation.members().get("input") instanceof io.micronaut.typescript.compiler.TypeScriptModel.ClassValue input) {
                            named.add(input.name());
                        }
                    }
                }
                method.typeParameters().forEach(parameter -> bounds(parameter, named));
            }
            type.fields().forEach(field -> names(field.type(), named));
        }
        while (!named.isEmpty()) {
            String name = named.poll();
            List<Field> properties = candidates.get(name);
            if (properties != null && shapes.add(name)) {
                // what a shape holds is data with it
                properties.forEach(property -> names(property.type(), named));
            }
            Type union = properties == null ? types.get(name) : null;
            if (union != null && union.kind() == TypeKind.UNION) {
                unions.add(name);
            }
        }
        for (String name : shapes) {
            Type shape = types.get(name);
            List<Field> properties = candidates.get(name);
            if (shape == null || properties == null) {
                continue;
            }
            List<Parameter> parameters = new ArrayList<>();
            properties.forEach(property -> parameters.add(new Parameter(property.name(), property.type(), List.of())));
            Method constructor = new Method("constructor", false, false, List.of(), parameters, TypeReference.VOID, List.of());
            types.put(name, new Type(shape.packageName(), shape.name(), shape.kind(), shape.typeParameters(), null, List.of(), shape.annotations(), constructor,
                List.of(), List.of(), Map.of(), shape.exportName(), properties));
        }
    }

    // The properties of an interface that has nothing but properties, those of the interfaces it extends first, or
    // null if it is no such interface
    private @Nullable List<Field> shapeProperties(Type type, Set<String> visiting) {
        if (type.kind() != TypeKind.INTERFACE || !type.methods().isEmpty() || !visiting.add(type.qualifiedName())) {
            return null;
        }
        Map<String, Field> properties = new LinkedHashMap<>();
        for (TypeReference extended : type.interfaces()) {
            Type parent = types.get(extended.name());
            List<Field> inherited = parent == null ? null : shapeProperties(parent, visiting);
            if (parent == null || inherited == null) {
                return null;
            }
            // what the type variables of the interface it extends stand for here: Page<Book> has a list of books
            Map<String, TypeReference> arguments = new HashMap<>();
            for (int i = 0; i < parent.typeParameters().size() && i < extended.arguments().size(); i++) {
                arguments.put(parent.typeParameters().get(i).name(), extended.arguments().get(i));
            }
            for (Field property : inherited) {
                properties.put(property.name(), arguments.isEmpty() ? property
                    : new Field(property.name(), bound(property.type(), arguments), property.isStatic(), property.readonly(), property.isPublic(),
                        property.reassigned(), property.parameter(), property.annotations()));
            }
        }
        for (Field property : type.fields()) {
            if (!SourceVersion.isIdentifier(property.name())) {
                // a property Java could not name
                return null;
            }
            properties.put(property.name(), property);
        }
        visiting.remove(type.qualifiedName());
        return List.copyOf(properties.values());
    }

    // A type with its type variables replaced by what they stand for
    private static TypeReference bound(TypeReference type, Map<String, TypeReference> arguments) {
        if (type.typeVariable()) {
            TypeReference argument = arguments.get(type.name());
            return argument == null ? type : type.nullable() ? argument.asNullable() : argument;
        }
        if (type.arguments().isEmpty()) {
            return type;
        }
        List<TypeReference> replaced = new ArrayList<>();
        type.arguments().forEach(argument -> replaced.add(bound(argument, arguments)));
        return new TypeReference(type.name(), replaced, false, type.nullable(), type.keyed());
    }

    private static void bounds(TypeParameter parameter, Deque<String> named) {
        if (parameter.bound() != null) {
            names(parameter.bound(), named);
        }
    }

    private static void names(TypeReference reference, Deque<String> named) {
        named.add(reference.name());
        reference.arguments().forEach(argument -> names(argument, named));
    }

    /**
     * @param type A type of the sources
     * @return Whether it is a test JUnit runs: a method of it, or of a class it extends, is called by JUnit
     */
    boolean isTest(Type type) {
        Type current = type;
        for (int depth = 0; current != null && current.isClass() && depth < 64; depth++) {
            if (current.methods().stream().anyMatch(TypeScriptProcessingEnvironment::isTestMethod)) {
                return true;
            }
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : types.get(superclass.name());
        }
        return false;
    }

    /**
     * @param method A method
     * @return Whether JUnit calls it: it carries an annotation of JUnit, such as {@code @Test} or {@code @BeforeEach}
     */
    static boolean isTestMethod(Method method) {
        return method.annotations().stream().anyMatch(annotation -> annotation.name().startsWith(JUNIT));
    }

    /**
     * @param annotation The name of an annotation
     * @return Whether it is read from the Java class of a test and not from the annotation metadata: JUnit reads
     *     its own, and Micronaut Test reads its own and the properties of a test
     */
    static boolean isReadFromTestClass(String annotation) {
        return annotation.startsWith("org.junit.") || annotation.startsWith("io.micronaut.test.")
            || annotation.equals("io.micronaut.context.annotation.Property") || annotation.equals("io.micronaut.context.annotation.PropertySource");
    }

    /**
     * Whether a class is an exception to Java: it extends {@code Error}, itself or through the classes it extends,
     * and its module exports it. Its Java type is written like that of a data class, on top of the Java exception
     * every error of TypeScript is, so an error is copied to Java with its properties and caught there by its type.
     * A class the module keeps to itself has no such type, since the run time could not tell its errors from others.
     *
     * @param type A type of the sources
     * @return Whether its objects are exceptions Java knows by their type
     */
    boolean isException(Type type) {
        Type current = type;
        for (int depth = 0; current != null && current.isClass() && current.exportName() != null && depth < 64; depth++) {
            TypeReference superclass = current.superclass();
            if (superclass == null) {
                return false;
            }
            if (superclass.name().equals(JS_ERROR)) {
                return true;
            }
            current = types.get(superclass.name());
        }
        return false;
    }

    private boolean isIntrospected(List<Annotation> annotations, Set<String> seen) {
        return hasStereotype(annotations, DATA_STEREOTYPES, seen);
    }

    /**
     * Whether Micronaut gives a field of a bean its value: it is declared in the body of a class, and marked to be
     * injected, to be given a value of the configuration, or with a qualifier, by the annotation itself or by one
     * that carries it. Those are the fields Micronaut injects in a Java class. The Java type of the class has a
     * field for each, which Micronaut sets, and the JavaScript object of each event loop is assigned what it was set
     * to. It is decided from the decorators as they are written, since it shapes the Java type.
     *
     * @param field A field of a class whose objects are not data
     * @return Whether it is injected
     */
    boolean isInjected(Field field) {
        return !field.isStatic() && !field.parameter() && !field.name().startsWith("#") && !field.annotations().isEmpty()
            && hasStereotype(field.annotations(), INJECTED_STEREOTYPES, new HashSet<>());
    }

    /**
     * @param method A method of a class
     * @return Whether Micronaut calls it while it creates the bean: it is injected, or marked to run after injection,
     *     by the annotation itself or by one that carries it
     */
    boolean isCalledAtCreation(Method method) {
        return !method.isStatic() && !method.annotations().isEmpty() && hasStereotype(method.annotations(), CREATION_STEREOTYPES, new HashSet<>());
    }

    /**
     * @param declared A class
     * @return Whether it is a factory, whose methods and fields make beans: marked so, or by an annotation that is, as
     *     a test is
     */
    boolean isFactory(@Nullable Type declared) {
        return declared != null && hasStereotype(declared.annotations(), Set.of(FACTORY), new HashSet<>());
    }

    private static boolean isBeanField(Field field) {
        return !field.isStatic() && !field.name().startsWith("#") && field.annotations().stream().anyMatch(annotation -> annotation.name().equals(BEAN));
    }

    /**
     * @param method A method
     * @return Whether it is marked to run after injection. One that returns a promise is waited for where a thread
     *     can wait, as the method of a test is: to Java it returns nothing.
     */
    static boolean isAfterInjection(Method method) {
        return method.annotations().stream().anyMatch(annotation -> annotation.name().equals(POST_CONSTRUCT));
    }

    // A parameter of the constructor that declares a property of a data class carries the decorators of the property. One
    // that says what is bound to it, as @QueryValue does, belongs to the property alone: a bean of a request is bound by
    // its properties, and refused where a parameter of its constructor says what is bound to it.
    private Type withoutBindings(Type type, Method constructor) {
        boolean changed = false;
        List<Parameter> parameters = new ArrayList<>();
        for (Parameter parameter : constructor.parameters()) {
            boolean property = type.fields().stream().anyMatch(field -> field.parameter() && field.name().equals(parameter.name()));
            List<Annotation> kept = !property ? parameter.annotations() : parameter.annotations().stream()
                .filter(annotation -> annotation.name().equals(BINDABLE) || !hasStereotype(List.of(annotation), Set.of(BINDABLE), new HashSet<>())).toList();
            changed |= kept.size() != parameter.annotations().size();
            parameters.add(parameter.with(parameter.type(), kept));
        }
        return !changed ? type : new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(), type.annotations(),
            new Method(constructor.name(), constructor.isStatic(), constructor.isAbstract(), constructor.typeParameters(), parameters,
                constructor.returnType(), constructor.annotations(), constructor.isProtected(), constructor.property()),
            type.methods(), type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors());
    }

    /**
     * @param typeName The class that declares the method
     * @param method A method
     * @return Whether it runs before a bean is destroyed: it is marked so, or @Bean names it, on the class or on a
     *     method of a factory that makes an object of it
     */
    boolean isBeforeDestruction(String typeName, Method method) {
        if (method.isStatic()) {
            return false;
        }
        if (method.annotations().stream().anyMatch(annotation -> annotation.name().equals(PRE_DESTROY))) {
            return true;
        }
        Map<String, Set<String>> named = namedBeforeDestruction;
        if (named == null) {
            named = new HashMap<>();
            for (Type type : types.values()) {
                addNamedBeforeDestruction(type.annotations(), type.qualifiedName(), named);
                for (Method maker : type.methods()) {
                    addNamedBeforeDestruction(maker.annotations(), maker.returnType().name(), named);
                }
            }
            namedBeforeDestruction = named;
        }
        Set<String> declared = named.get(method.name());
        return declared != null && method.parameters().isEmpty()
            && declared.stream().anyMatch(target -> extendsType(target, typeName) || extendsType(typeName, target));
    }

    private static void addNamedBeforeDestruction(List<Annotation> annotations, String typeName, Map<String, Set<String>> named) {
        for (Annotation annotation : annotations) {
            if (annotation.name().equals(BEAN) && annotation.members().get("preDestroy") instanceof String method && !method.isEmpty()) {
                named.computeIfAbsent(method, ignored -> new HashSet<>()).add(typeName);
            }
        }
    }

    // Whether a TypeScript type is another one, or extends or implements it
    private boolean extendsType(String name, String other) {
        if (name.equals(other)) {
            return true;
        }
        Type type = types.get(name);
        if (type == null) {
            return false;
        }
        TypeReference superclass = type.superclass();
        return superclass != null && extendsType(superclass.name(), other)
            || type.interfaces().stream().anyMatch(implemented -> extendsType(implemented.name(), other));
    }

    /**
     * Gives every class that has injected fields a method Micronaut injects after them, which takes nothing. Micronaut
     * sets a field of the Java type and tells nobody, also when it injects a bean a second time: a bean it refreshes,
     * or one that depends on what was built again. The method is how the Java type learns that its fields were set,
     * so that the JavaScript objects the event loops already have are given what the fields hold now.
     */
    private void addInjectionHooks() {
        for (Type type : List.copyOf(types.values())) {
            if (type.isClass() && type.fields().stream().anyMatch(TypeScriptProcessingEnvironment::isBeanField)
                && isFactory(type)) {
                // A field of a factory that is marked as a bean, a test among the factories. Java would read the
                // field of its own object, which never holds what the class assigned: the field is read from the
                // JavaScript object as a method without parameters is called, and makes its bean as a method of
                // the factory does.
                List<Method> methods = new ArrayList<>(type.methods());
                List<Field> fields = new ArrayList<>();
                for (Field field : type.fields()) {
                    if (isBeanField(field)) {
                        methods.add(new Method(field.name(), false, false, List.of(), List.of(), field.type(), field.annotations(), false, field.name()));
                    } else {
                        fields.add(field);
                    }
                }
                type = new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(),
                    type.annotations(), type.constructor(), methods, type.enumConstants(), type.memberDefaults(), type.exportName(), fields, type.otherConstructors());
                types.put(type.qualifiedName(), type);
            }
            Method constructor = type.constructor();
            if (isConfiguration(type) && constructor != null && !constructor.parameters().isEmpty()
                && !constructor.parameters().stream().allMatch(parameter -> parameter.annotations().stream().anyMatch(annotation -> annotation.name().equals(PARAMETER)))
                && constructor.annotations().stream().noneMatch(annotation -> annotation.name().equals(CONFIGURATION_INJECT))) {
                // The constructor of a class the configuration is bound to declares properties, as that of a
                // record does: it is given the configuration, and not beans. TypeScript has no place to say so on
                // a constructor, where Java writes @ConfigurationInject.
                // It is left unmarked where every parameter is an @Parameter value of the entry, such as its name:
                // as in Java, the object is then created once and its properties are bound again in place.
                List<Annotation> annotations = new ArrayList<>(constructor.annotations());
                annotations.add(new Annotation(CONFIGURATION_INJECT, Map.of()));
                type = new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(), type.annotations(),
                    new Method(constructor.name(), constructor.isStatic(), constructor.isAbstract(), constructor.typeParameters(), constructor.parameters(),
                        constructor.returnType(), annotations, constructor.isProtected(), constructor.property()),
                    type.methods(), type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors());
                types.put(type.qualifiedName(), type);
            }
            if (constructor != null && isData(type) && !isConfiguration(type)) {
                type = withoutBindings(type, constructor);
                types.put(type.qualifiedName(), type);
            }
            // A class the configuration is bound to is bound again in place when the configuration changes, which
            // nobody is told of either: the copies the event loops have of it are brought up to date the same way
            boolean injected = isData(type) ? isConfiguration(type) : type.fields().stream().anyMatch(this::isInjected);
            if (!type.isClass() || !injected || type.methods().stream().anyMatch(method -> method.name().equals(INJECTION_HOOK.name()))) {
                continue;
            }
            List<Method> methods = new ArrayList<>(type.methods());
            methods.add(INJECTION_HOOK);
            types.put(type.qualifiedName(), new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(),
                type.annotations(), type.constructor(), methods, type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors()));
        }
    }

    /**
     * @param type A class of the sources
     * @return Whether the configuration is bound to it, by the annotation it carries or one that carries that. Such
     *     a class is a bean, of which there is one object, and data, which JavaScript has a copy of.
     */
    boolean isConfiguration(Type type) {
        return type.isClass() && hasStereotype(type.annotations(), Set.of(CONFIGURATION_READER), new HashSet<>());
    }

    /**
     * Whether the Java type of a class whose objects are data declares a method of the class. It does not where it
     * has a method of that name already: the getter or setter of a property, a method every Java object has that the
     * method cannot stand in for, or one of an exception. Such a method is called in TypeScript alone.
     *
     * @param type A class whose objects are data
     * @param method A method the class declares
     * @return Whether Java can call the method on an object of the generated type
     */
    boolean isDataMethod(Type type, Method method) {
        if (!type.isClass() || type.exportName() == null || method.isProtected() || isInjectionHook(method) || SourceVersion.isKeyword(method.name())) {
            return false;
        }
        String name = method.name();
        int parameters = method.parameters().size();
        TypeReference returned = method.returnType();
        if (name.equals("toString") && parameters == 0) {
            return returned.name().equals(String.class.getName());
        }
        if (name.equals("equals") && parameters == 1) {
            return returned.name().equals("boolean") && !returned.nullable();
        }
        if (OBJECT_METHODS.contains(name) || GENERATED_METHODS.contains(name) || isException(type) && THROWABLE_METHODS.contains(name)) {
            return false;
        }
        Type current = type;
        for (int depth = 0; current != null && isData(current) && depth < 64; depth++) {
            for (Field field : current.fields()) {
                if (TypeScriptStubs.isProperty(field)
                    && (name.equals(TypeScriptPropertyElement.getter(field).name()) || name.equals(TypeScriptPropertyElement.setter(field).name()))) {
                    return false;
                }
            }
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : types.get(superclass.name());
        }
        return true;
    }

    /**
     * Whether a method of a name and a number of parameters is one that {@code Object} declares.
     *
     * @param name The name of a method
     * @param parameters How many parameters it has
     * @return Whether it is a method of {@code Object}, which a Java interface neither needs nor, where it is final,
     *     may declare
     */
    static boolean isObjectMethod(String name, int parameters) {
        return OBJECT_SIGNATURES.contains(name + "/" + parameters);
    }

    /**
     * Whether a method of a name and a number of parameters is one that {@code Object} declares final.
     *
     * @param name The name of a method
     * @param parameters How many parameters it has
     * @return Whether no Java type may declare it
     */
    static boolean isFinalObjectMethod(String name, int parameters) {
        return FINAL_OBJECT_SIGNATURES.contains(name + "/" + parameters);
    }

    /**
     * Whether a method of a class cannot be a method of its Java type, because Object has one of its name: a final one,
     * or one that the method would override with another return type, as {@code hashCode(): number} would.
     *
     * @param method A method of a class
     * @return Whether the Java type leaves it out
     */
    static boolean clashesWithObject(Method method) {
        int parameters = method.parameters().size();
        if (isFinalObjectMethod(method.name(), parameters)) {
            return true;
        }
        String returned = method.returnType().name();
        return switch (method.name() + "/" + parameters) {
            case "hashCode/0" -> !returned.equals("int");
            case "toString/0" -> !returned.equals(String.class.getName());
            case "equals/1" -> !returned.equals("boolean") || method.returnType().nullable();
            default -> false;
        };
    }

    /**
     * @param method A method of a class
     * @return Whether it is the method the build adds to learn that Micronaut has injected the fields of a bean
     */
    static boolean isInjectionHook(Method method) {
        return method == INJECTION_HOOK;
    }

    /**
     * Says whether the elements of the classes leave out the members the build adds to them, such as the method that
     * learns of injected fields. A visitor is handed what the source declares; a bean definition has both.
     *
     * @param hidden Whether the members are left out from now on
     */
    void hideAddedMembers(boolean hidden) {
        addedMembersHidden = hidden;
    }

    boolean areAddedMembersHidden() {
        return addedMembersHidden;
    }

    /**
     * @param annotation A decorator
     * @return Whether it says how a field or a parameter is injected: it marks it to be injected, to be given a
     *     value of the configuration or the name a bean is bound for, or it is a qualifier
     */
    boolean isInjection(Annotation annotation) {
        return hasStereotype(List.of(annotation), PARAMETER_INJECTION_STEREOTYPES, new HashSet<>());
    }

    // Whether one of the annotations is one of the named ones, or carries one of them
    private boolean hasStereotype(List<Annotation> annotations, Set<String> stereotypes, Set<String> seen) {
        for (Annotation annotation : annotations) {
            String name = annotation.name();
            if (stereotypes.contains(name)) {
                return true;
            }
            if (!seen.add(name)) {
                continue;
            }
            Type declared = types.get(name);
            if (declared != null ? hasStereotype(declared.annotations(), stereotypes, seen)
                : java.getClassElement(name).filter(type -> stereotypes.stream().anyMatch(type::hasStereotype)).isPresent()) {
                return true;
            }
            // an annotation a mapper of the build adds, as it adds @Introspected to an @Entity
            if (hasStereotype(metadataBuilder.mapped(annotation, declared), stereotypes, seen)) {
                return true;
            }
        }
        return false;
    }

    TypeScriptStubs stubs() {
        return stubs;
    }

    TypeScriptAnnotationMetadataBuilder metadataBuilder() {
        return metadataBuilder;
    }

    TypeScriptElementAnnotationMetadataFactory metadataFactory() {
        return metadataFactory;
    }

    TypeScriptVisitorContext visitorContext() {
        return visitorContext;
    }

    /**
     * @return The classes and interfaces the sources declare that this compilation writes Java types for
     */
    Collection<TypeScriptClassElement> classElements() {
        List<TypeScriptClassElement> elements = new ArrayList<>();
        for (Type type : types.values()) {
            if (!type.isAnnotation() && isWritten(type)) {
                elements.add(classElement(type));
            }
        }
        return elements;
    }

    /**
     * @param type A type of the sources
     * @return Its element, with its type parameters unbound
     */
    TypeScriptClassElement classElement(Type type) {
        return classes.computeIfAbsent(type.qualifiedName(), ignored -> TypeScriptClassElement.of(this, type, null, 0));
    }

    /**
     * @param name A qualified name
     * @return The element of the TypeScript type of that name, or null if the sources declare none
     */
    @Nullable TypeScriptClassElement findClassElement(String name) {
        Type type = types.get(name);
        return type == null || type.isAnnotation() ? null : classElement(type);
    }

    /**
     * Turns a type a source names into an element.
     *
     * @param reference The type
     * @param variables What the type variables in scope stand for
     * @param boxed Whether a primitive has to be an object, as it has as a type argument
     * @return The element: of a TypeScript type, of a Java type, or what a type variable stands for
     */
    ClassElement resolve(TypeReference reference, Map<String, ClassElement> variables, boolean boxed) {
        String name = reference.name();
        if (reference.typeVariable()) {
            ClassElement bound = variables.get(name);
            return bound != null ? bound : javaType(Object.class.getName());
        }
        if (name.equals(BYTES)) {
            // the bytes of the helper module: Java's own array, which is no list of numbers
            return PrimitiveElement.BYTE.toArray();
        }
        String wrapper = BOXED.get(name);
        if (wrapper != null) {
            boolean isVoid = name.equals("void");
            if (!boxed && (isVoid || !reference.nullable())) {
                return isVoid ? PrimitiveElement.VOID : PrimitiveElement.valueOf(name);
            }
            name = wrapper;
        }
        List<ClassElement> arguments = new ArrayList<>(reference.arguments().size());
        for (TypeReference argument : reference.arguments()) {
            arguments.add(use(argument, resolve(argument, variables, true)));
        }
        TypeScriptClassElement declared = findClassElement(name);
        if (declared != null && !hasJavaType(declared.getNativeType())) {
            // nothing of Java stands for it
            return javaType(declared.getNativeType().kind() == TypeKind.UNION ? String.class.getName() : Object.class.getName());
        }
        ClassElement element = declared != null ? declared : declaredAnnotation(name) ? annotationType(name) : javaType(name);
        if (arguments.isEmpty()) {
            // a generic type named without type arguments is a raw type, as it is in Java
            return element.getDeclaredGenericPlaceholders().isEmpty() ? element : element.withTypeArguments(Map.of());
        }
        List<? extends GenericPlaceholderElement> placeholders = element.getDeclaredGenericPlaceholders();
        if (arguments.size() != placeholders.size() || arguments.stream().anyMatch(PrimitiveElement.class::isInstance)) {
            // Bytes as a type argument, a publisher of them: an array of a primitive has no type of the Java
            // compiler behind it, which binding by position asks every argument for. And a type parameter of
            // TypeScript that has a default may be given no argument, Box<number> for Box<T, U = string>: Java
            // has no default, and the parameter stands for what it is bound by.
            Map<String, ClassElement> bound = new LinkedHashMap<>();
            for (int i = 0; i < placeholders.size(); i++) {
                GenericPlaceholderElement placeholder = placeholders.get(i);
                List<? extends ClassElement> bounds = placeholder.getBounds();
                bound.put(placeholder.getVariableName(), i < arguments.size() ? arguments.get(i)
                    : bounds.isEmpty() ? javaType(Object.class.getName()) : bounds.get(0));
            }
            return element.withTypeArguments(bound);
        }
        return element.withTypeArguments(arguments);
    }

    /**
     * Turns the type a member is declared with into an element, which says whether the type may be null.
     *
     * @param reference The type
     * @param variables What the type variables in scope stand for
     * @param boxed Whether a primitive has to be an object, as where the member stands for one of a type variable
     * @return The element
     */
    ClassElement resolveDeclared(TypeReference reference, Map<String, ClassElement> variables, boolean boxed) {
        return use(reference, resolve(reference, variables, boxed));
    }

    // A Java type that may be null, such as the response of Promise<HttpResponse | null>, says so where it is used,
    // which is where Micronaut reads it: Java writes the annotation on the type. A TypeScript class or enum carries
    // the mark itself, since the build asks what it is by its class, and so does a type variable.
    private ClassElement use(TypeReference reference, ClassElement type) {
        if (!reference.nullable() || type.isPrimitive() || type.isArray()) {
            return type;
        }
        if (type instanceof TypeScriptGenericPlaceholderElement variable) {
            return variable.withTypeUse(nullable());
        }
        if (type instanceof TypeScriptClassElement typeScript) {
            return reference.typeVariable() ? type : typeScript.withTypeUse(java.getElementAnnotationMetadataFactory().buildMutable(nullable()));
        }
        // the build asks whether a type of Java is a type variable by its class too: the use of an enum is an enum
        return reference.typeVariable() || type instanceof GenericPlaceholderElement ? type
            : TypeUseClassElement.of(type, java.getElementAnnotationMetadataFactory().buildMutable(nullable()));
    }

    /**
     * The type of a member, as that member uses it: what a visitor annotates it with is kept for the member and not
     * put on the class.
     *
     * @param type The type
     * @param member The member
     * @return The type of that use
     */
    ClassElement typeOf(ClassElement type, String member) {
        if (type instanceof TypeScriptClassElement declared) {
            return declared.usedBy(member);
        }
        return type instanceof TypeScriptGenericPlaceholderElement variable ? variable.usedBy(member) : type;
    }

    /**
     * @param member A member
     * @return What the type of the member was annotated with, or null if nothing annotated it
     */
    @Nullable ElementAnnotationMetadata typeUse(String member) {
        return typeUses.get(member);
    }

    /**
     * @param member A member
     * @param use What the type is annotated with where the member uses it, or null if with nothing
     * @return What the type of the member is annotated with, to add to
     */
    ElementAnnotationMetadata writableTypeUse(String member, @Nullable ElementAnnotationMetadata use) {
        return typeUses.computeIfAbsent(member,
            ignored -> use != null ? use : java.getElementAnnotationMetadataFactory().buildMutable(new MutableAnnotationMetadata()));
    }

    private static MutableAnnotationMetadata nullable() {
        MutableAnnotationMetadata nullable = new MutableAnnotationMetadata();
        nullable.addDeclaredAnnotation(AnnotationUtil.NULLABLE, Map.of());
        return nullable;
    }

    private boolean declaredAnnotation(String name) {
        Type type = types.get(name);
        return type != null && type.isAnnotation();
    }

    // An annotation the sources declare is a Java type once its source is compiled. Until then, where the sources
    // of the classes are written, it is named, which is all that the type argument of a supertype asks of it.
    private ClassElement annotationType(String name) {
        return java.getClassElement(name).orElseGet(() -> ClassElement.of(name));
    }

    /**
     * @param name The qualified name of a Java type
     * @return The type, where the class path has it
     */
    Optional<ClassElement> findJavaType(String name) {
        return java.getClassElement(name);
    }

    /**
     * Resolves what a class extends or implements. A generic type of Java that is named there without type
     * arguments is no raw type, as it is anywhere else: TypeScript reads the defaults of its declaration, which are
     * {@code any}, and the class writes the methods it inherits with those. A raw supertype would erase them, and
     * a method written with the types of the declaration would override nothing. Each type variable is bound to its
     * first bound, which is {@code Object} for most.
     *
     * @param reference What the class names
     * @param variables The type variables of the class
     * @return The supertype
     */
    ClassElement supertype(TypeReference reference, Map<String, ClassElement> variables) {
        ClassElement resolved = resolve(reference, variables, true);
        if (!reference.arguments().isEmpty() || resolved instanceof TypeScriptClassElement) {
            return resolved;
        }
        List<? extends GenericPlaceholderElement> placeholders = resolved.getDeclaredGenericPlaceholders();
        if (placeholders.isEmpty()) {
            return resolved;
        }
        Map<String, ClassElement> bound = new LinkedHashMap<>();
        for (GenericPlaceholderElement placeholder : placeholders) {
            List<? extends ClassElement> bounds = placeholder.getBounds();
            bound.put(placeholder.getVariableName(), bounds.isEmpty() ? javaType(Object.class.getName()) : bounds.get(0));
        }
        return resolved.withTypeArguments(bound);
    }

    private ClassElement javaType(String name) {
        return java.getClassElement(name)
            .orElseThrow(() -> new IllegalStateException("The type " + name + " is neither a type of the application nor on its class path"));
    }
}
