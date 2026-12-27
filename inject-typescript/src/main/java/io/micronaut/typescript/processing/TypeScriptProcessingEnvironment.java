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
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptDocumentation;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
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

    // injected last by a class that has injected fields: see TypeScriptTypeClassifier#addInjectionHooks
    private static final Method INJECTION_HOOK = new Method(INJECTION_HOOK_NAME, false, false, List.of(), List.of(), TypeReference.VOID,
        List.of(new Annotation("jakarta.inject.Inject", Map.of())));

    private final JavaVisitorContext java;
    private final Map<String, Type> types = new LinkedHashMap<>();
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
    // the interfaces and object type aliases that are data by their shape
    private final Set<String> shapes = new LinkedHashSet<>();
    // the interfaces and object type aliases that have nothing but properties, whether they are data or not
    private final Set<String> propertiesOnly = new HashSet<>();
    // the aliases of unions of string literals that a signature names, which are enums to Java
    private final Set<String> unions = new HashSet<>();
    // the types of sources that were compiled before, whose Java types are on the class path
    private final Set<String> compiledBefore = new HashSet<>();
    // those of them that are of the sources this compilation keeps the output of and does not compile again now
    private final Set<String> kept = new HashSet<>();
    // what visitors annotated the type of a member with, by the member
    private final Map<String, ElementAnnotationMetadata> typeUses = new HashMap<>();
    private final TypeScriptStubs stubs;
    private final TypeScriptAnnotationMetadataBuilder metadataBuilder;
    private final TypeScriptTypeClassifier classifier;
    private final TypeScriptTypeResolver resolver;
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
        TypeScriptShapeResolver.resolve(types, shapes, propertiesOnly, unions);
        // A shape has a Java type from the moment a signature names it. One that the sources compiled before declare
        // and that only these sources name has none yet, so it is written with the types of these sources.
        compiledBefore.removeIf(name -> (shapes.contains(name) || unions.contains(name)) && java.getElements().getTypeElement(name) == null);
        types.replaceAll((name, type) -> withOptionalParameters(type, false));
        // a type whose Java type is not where it should be is left to the Java compiler to miss, where it is named
        this.stubs = new TypeScriptStubs(java.getElements(), types, this::isData, this::isInjected, this::isInjection, this::isConfiguration, this::isDataMethod,
            type -> hasJavaType(type) && (!compiledBefore.contains(type.qualifiedName()) || java.getElements().getTypeElement(type.qualifiedName()) != null));
        this.metadataBuilder = new TypeScriptAnnotationMetadataBuilder(java, stubs, extensions);
        this.classifier = new TypeScriptTypeClassifier(java, types, shapes, metadataBuilder);
        TypeScriptOverrides.apply(types, TypeScriptTypeResolver.BOXED, classifier::isConfigurationInterface);
        this.resolver = new TypeScriptTypeResolver(this, java, types);
        this.metadataFactory = new TypeScriptElementAnnotationMetadataFactory(false, metadataBuilder, java.getElementAnnotationMetadataFactory());
        this.visitorContext = new TypeScriptVisitorContext(this);
        // Java creates the objects of data too, as where a request is read: what it has nothing for is null to the
        // constructor, which then leaves the property as the class starts it
        types.replaceAll((name, type) -> type.isClass() ? withOptionalParameters(type, true) : type);
        classifier.addInjectionHooks(INJECTION_HOOK);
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
     * Says that some of the sources compiled before are of this compilation, which keeps its output and compiles
     * some of its sources: their Java types were written knowing the types of the others.
     *
     * @param modules The model of the sources of the compilation
     */
    void keeps(Collection<Module> modules) {
        modules.forEach(module -> module.types().forEach(type -> kept.add(type.qualifiedName())));
    }

    /**
     * @param type A type
     * @return Whether it is one of sources that were compiled before this compilation had any of its own, as those
     *     of an application are for its tests: its Java type was written without knowing the types of these
     */
    boolean isOfEarlierCompilation(Type type) {
        return compiledBefore.contains(type.qualifiedName()) && !kept.contains(type.qualifiedName());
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
        return classifier.isData(type);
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
        return classifier.isConfigurationInterface(type);
    }

    /**
     * Whether the Java type of a class that names a type in its implements clause implements the Java type of that
     * one: an interface that is no data, or a class the build writes as an interface. Any other class only
     * contributes its shape there.
     *
     * @param type A type of the sources
     * @return Whether it is an interface that a Java class implements
     */
    boolean isImplemented(Type type) {
        return (type.kind() == TypeKind.INTERFACE && !isData(type) && hasJavaType(type)) || isConfigurationInterface(type);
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
        return classifier.isReflectedInterface(type);
    }

    /**
     * @param type A type of the sources
     * @return Whether its Java type is a class with the annotations of the source, which a framework reads by
     *     reflection: a class marked {@code @AllowsReflection} that is neither data nor such an interface
     */
    boolean isReflectedClass(Type type) {
        return classifier.isReflectedClass(type);
    }

    /**
     * @param type A type of the sources
     * @return Whether it is a test JUnit runs: a method of it, or of a class it extends, is called by JUnit
     */
    boolean isTest(Type type) {
        return classifier.isTest(type);
    }

    /**
     * @param method A method
     * @return Whether JUnit calls it: it carries an annotation of JUnit, such as {@code @Test} or {@code @BeforeEach},
     *     or an annotation that carries one
     */
    boolean isTestMethod(Method method) {
        return classifier.isTestMethod(method);
    }

    /**
     * @param annotation The name of an annotation
     * @return Whether it is read from the Java class of a test and not from the annotation metadata: JUnit reads
     *     its own and those that carry one, and Micronaut Test reads its own and the properties of a test
     */
    boolean isReadFromTestClass(String annotation) {
        return classifier.isReadFromTestClass(annotation);
    }

    /**
     * @param test A test class
     * @return Whether JUnit creates one object of it for all its tests, by an annotation of it or by one that carries it
     */
    boolean hasOneObjectForAllTests(Type test) {
        return classifier.hasOneObjectForAllTests(test);
    }

    /**
     * @param test A test class
     * @return Whether its context is built again before each test, by an annotation of it or by one that carries it
     */
    boolean isContextRebuilt(Type test) {
        return classifier.isContextRebuilt(test);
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
        return classifier.isException(type);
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
        return classifier.isInjected(field);
    }

    /**
     * @param method A method of a class
     * @return Whether Micronaut calls it while it creates the bean: it is injected, or marked to run after injection,
     *     by the annotation itself or by one that carries it
     */
    boolean isCalledAtCreation(Method method) {
        return classifier.isCalledAtCreation(method);
    }

    /**
     * @param declared A class
     * @return Whether it is a factory, whose methods and fields make beans: marked so, or by an annotation that is, as
     *     a test is
     */
    boolean isFactory(@Nullable Type declared) {
        return classifier.isFactory(declared);
    }

    /**
     * @param method A method
     * @return Whether it is marked to run after injection. One that returns a promise is waited for where a thread
     *     can wait, as the method of a test is: to Java it returns nothing.
     */
    static boolean isAfterInjection(Method method) {
        return TypeScriptTypeClassifier.isAfterInjection(method);
    }

    /**
     * @param typeName The class that declares the method
     * @param method A method
     * @return Whether it runs before a bean is destroyed: it is marked so, or @Bean names it, on the class or on a
     *     method of a factory that makes an object of it
     */
    boolean isBeforeDestruction(String typeName, Method method) {
        return classifier.isBeforeDestruction(typeName, method);
    }

    /**
     * @param type A class of the sources
     * @return Whether the configuration is bound to it, by the annotation it carries or one that carries that. Such
     *     a class is a bean, of which there is one object, and data, which JavaScript has a copy of.
     */
    boolean isConfiguration(Type type) {
        return classifier.isConfiguration(type);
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
        return classifier.isDataMethod(type, method);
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
        return TypeScriptTypeClassifier.isObjectMethod(name, parameters);
    }

    /**
     * Whether a method of a name and a number of parameters is one that {@code Object} declares final.
     *
     * @param name The name of a method
     * @param parameters How many parameters it has
     * @return Whether no Java type may declare it
     */
    static boolean isFinalObjectMethod(String name, int parameters) {
        return TypeScriptTypeClassifier.isFinalObjectMethod(name, parameters);
    }

    /**
     * Whether a method of a class cannot be a method of its Java type, because Object has one of its name: a final one,
     * or one that the method would override with another return type, as {@code hashCode(): number} would.
     *
     * @param method A method of a class
     * @return Whether the Java type leaves it out
     */
    static boolean clashesWithObject(Method method) {
        return TypeScriptTypeClassifier.clashesWithObject(method);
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
        return classifier.isInjection(annotation);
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
     * @param name The qualified name of a Java class
     * @return Whether the build writes the class to help one of the TypeScript types, such as the bean that converts
     *     to it: nobody declared it, so whoever asks for the types of a package is not given it
     */
    boolean isHelper(String name) {
        if (helps(name, TypeScriptMappingStubs.MAPPING_SUFFIX) != null) {
            return true;
        }
        Type converted = helps(name, TypeScriptEnumStubs.CONVERTER_SUFFIX);
        return converted != null && converted.isEnum();
    }

    private @Nullable Type helps(String name, String suffix) {
        return name.endsWith(suffix) && !types.containsKey(name) ? types.get(name.substring(0, name.length() - suffix.length())) : null;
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
        return resolver.resolve(reference, variables, boxed);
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
        return resolver.resolveDeclared(reference, variables, boxed);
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
        return resolver.supertype(reference, variables);
    }
}
