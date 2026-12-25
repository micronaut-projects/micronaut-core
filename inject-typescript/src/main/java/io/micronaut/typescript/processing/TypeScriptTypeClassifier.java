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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Classifies TypeScript types, fields, and methods from their decorators and stereotypes before the generated Java
 * types exist.
 */
@Internal
final class TypeScriptTypeClassifier {

    private static final String INJECT = "jakarta.inject.Inject";
    private static final String PROPERTY = "io.micronaut.context.annotation.Property";
    private static final String PARAMETER = "io.micronaut.context.annotation.Parameter";
    private static final String JUNIT = "org.junit.";
    // those that JUnit calls a method for: the others of a test method carry one of them
    private static final Set<String> TEST_METHODS = Stream.of("api.Test", "api.TestFactory", "api.TestTemplate", "api.BeforeAll", "api.BeforeEach", "api.AfterAll",
        "api.AfterEach", "params.BeforeParameterizedClassInvocation", "params.AfterParameterizedClassInvocation").map("org.junit.jupiter."::concat).collect(Collectors.toUnmodifiableSet());
    private static final String TEST_INSTANCE = "org.junit.jupiter.api.TestInstance";
    private static final String REBUILD_CONTEXT = "rebuildContext";
    private static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    // a class the configuration is bound to keeps its values where the framework sets them, in Java
    private static final String CONFIGURATION_READER = "io.micronaut.context.annotation.ConfigurationReader";
    private static final Set<String> DATA_STEREOTYPES = Set.of(INTROSPECTED, CONFIGURATION_READER);
    private static final String POST_CONSTRUCT = "jakarta.annotation.PostConstruct";
    private static final Set<String> PARAMETER_INJECTION_STEREOTYPES = Set.of(INJECT, "jakarta.inject.Qualifier",
        "io.micronaut.context.annotation.Value", PROPERTY, PARAMETER);
    private static final String FACTORY = "io.micronaut.context.annotation.Factory";
    private static final String BEAN = "io.micronaut.context.annotation.Bean";
    private static final String PRE_DESTROY = "jakarta.annotation.PreDestroy";
    private static final String CONFIGURATION_INJECT = "io.micronaut.context.annotation.ConfigurationInject";
    private static final String BINDABLE = "io.micronaut.core.bind.annotation.Bindable";
    // what makes a method one that Micronaut calls while it creates a bean
    private static final Set<String> CREATION_STEREOTYPES = Set.of(INJECT, POST_CONSTRUCT);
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
    private static final Set<String> INJECTED_STEREOTYPES = Set.of(INJECT, "jakarta.inject.Qualifier",
        "io.micronaut.context.annotation.Value", PROPERTY);
    // what the configuration is bound to an interface of getters by
    private static final Set<String> ALLOWS_REFLECTION = Set.of("io.micronaut.core.annotation.AllowsReflection");
    private static final Set<String> CONFIGURATION_INTERFACES = Set.of("io.micronaut.context.annotation.ConfigurationProperties", "io.micronaut.context.annotation.EachProperty");

    private final JavaVisitorContext java;
    private final Map<String, Type> types;
    private final Set<String> shapes;
    private final TypeScriptAnnotationMetadataBuilder metadataBuilder;
    private final Map<String, Boolean> data = new HashMap<>();
    // whether an annotation, by its name, is one of JUnit or of JUnit Jupiter or carries one
    private final Map<String, Boolean> ofJUnit = new HashMap<>();
    private final Map<String, Boolean> ofTestMethods = new HashMap<>();
    // the methods @Bean names to run before destruction, by their names, with the types they are named for
    private @Nullable Map<String, Set<String>> namedBeforeDestruction;

    TypeScriptTypeClassifier(JavaVisitorContext java, Map<String, Type> types, Set<String> shapes, TypeScriptAnnotationMetadataBuilder metadataBuilder) {
        this.java = java;
        this.types = types;
        this.shapes = shapes;
        this.metadataBuilder = metadataBuilder;
    }

    /**
     * Whether the objects of a class are data: the class, or one it extends, is marked as introspected or as a class
     * the configuration is bound to, by the annotation itself or by one that carries it. The Java type of such a class
     * keeps the values of the properties, and an object is copied when it passes between Java and JavaScript. It is
     * decided from the decorators as they are written, since it shapes the Java type and is asked before that type
     * exists.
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
     * with {@code @ConfigurationProperties} or {@code @EachProperty} that has no fields, no superclass and no
     * constructor that takes anything, only methods the framework provides, and no class of the sources that extends
     * it. Micronaut implements such a type when it is an interface, which is what the build writes for it, and the
     * class is never created.
     *
     * @param type A type of the sources
     * @return Whether it is written as an interface the configuration is bound to
     */
    boolean isConfigurationInterface(Type type) {
        if (type.kind() != TypeKind.ABSTRACT_CLASS || type.superclass() != null || !type.fields().isEmpty() || type.methods().isEmpty()
            || type.constructor() != null && !type.constructor().parameters().isEmpty()) {
            return false;
        }
        // what a framework reads by reflection may have static methods, which it calls: a supplier of an AI agent
        boolean reflected = allowsReflection(type);
        return type.methods().stream().allMatch(method -> method.isStatic() ? reflected && !method.isProtected() : method.isAbstract())
            && type.methods().stream().anyMatch(Method::isAbstract)
            && (reflected || type.annotations().stream().anyMatch(annotation -> CONFIGURATION_INTERFACES.contains(annotation.name())))
            && !isExtended(type);
    }

    private boolean isExtended(Type type) {
        return types.values().stream().anyMatch(other -> other.superclass() != null && other.superclass().name().equals(type.qualifiedName()));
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

    /**
     * @param type A type of the sources
     * @return Whether its Java type is a class with the annotations of the source, which a framework reads by
     *     reflection: a class marked {@code @AllowsReflection} that is neither data nor such an interface
     */
    boolean isReflectedClass(Type type) {
        return type.isClass() && allowsReflection(type);
    }

    /**
     * @param type A type of the sources
     * @return Whether it is a test JUnit runs: a method of it, or of a class it extends, is called by JUnit
     */
    boolean isTest(Type type) {
        Type current = type;
        for (int depth = 0; current != null && current.isClass() && depth < 64; depth++) {
            if (current.methods().stream().anyMatch(this::isTestMethod)) {
                return true;
            }
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : types.get(superclass.name());
        }
        return false;
    }

    /**
     * @param method A method
     * @return Whether JUnit calls it: it has an annotation that JUnit does so for, such as {@code @Test} or
     *     {@code @BeforeEach}, or one that carries such an annotation, as {@code @ParameterizedTest} does
     */
    boolean isTestMethod(Method method) {
        return method.annotations().stream().anyMatch(annotation -> carries(annotation.name(), TEST_METHODS::contains, ofTestMethods));
    }

    /**
     * @param annotation The name of an annotation
     * @return Whether it is read from the Java class of a test and not from the annotation metadata: JUnit reads
     *     its own and those that carry one, and Micronaut Test reads its own and the properties of a test
     */
    boolean isReadFromTestClass(String annotation) {
        return annotation.startsWith("io.micronaut.test.") || annotation.equals(PROPERTY)
            || annotation.equals("io.micronaut.context.annotation.PropertySource") || carries(annotation, name -> name.startsWith(JUNIT), ofJUnit);
    }

    /**
     * @param test A test class
     * @return Whether JUnit creates one object of it for all its tests, by an annotation of it or by one that carries it
     */
    boolean hasOneObjectForAllTests(Type test) {
        return lifecycle(test.annotations(), new HashSet<>()).filter("PER_CLASS"::equals).isPresent();
    }

    // The life cycle of the nearest annotation that says one, which is the one JUnit takes
    private Optional<String> lifecycle(List<Annotation> annotations, Set<String> seen) {
        for (Annotation annotation : annotations) {
            if (annotation.name().equals(TEST_INSTANCE)) {
                return annotation.members().get("value") instanceof EnumValue value ? Optional.of(value.constant()) : Optional.empty();
            }
        }
        for (Annotation annotation : annotations) {
            if (seen.add(annotation.name())) {
                Type declared = types.get(annotation.name());
                Optional<String> carried = declared != null ? lifecycle(declared.annotations(), seen)
                    : java.getClassElement(annotation.name()).flatMap(type -> type.stringValue(TEST_INSTANCE));
                if (carried.isPresent()) {
                    return carried;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * @param test A test class
     * @return Whether its context is built again before each test, by an annotation of it or by one that carries it
     */
    boolean isContextRebuilt(Type test) {
        return isContextRebuilt(test.annotations(), new HashSet<>());
    }

    private boolean isContextRebuilt(List<Annotation> annotations, Set<String> seen) {
        // an annotation is read where it is nearest: one that another carries does not count beside it
        Set<String> nearer = new HashSet<>(seen);
        annotations.forEach(annotation -> nearer.add(annotation.name()));
        for (Annotation annotation : annotations) {
            if (!seen.contains(annotation.name()) && isReadFromTestClass(annotation.name())) {
                Type declared = types.get(annotation.name());
                if ((ofMicronaut(annotation.name()) && Boolean.TRUE.equals(annotation.members().get(REBUILD_CONTEXT)))
                    || declared != null && isContextRebuilt(declared.annotations(), nearer)
                    || declared == null && java.getClassElement(annotation.name()).filter(type -> isContextRebuilt(type, nearer)).isPresent()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isContextRebuilt(ClassElement annotation, Set<String> nearer) {
        return Stream.concat(annotation.getAnnotationNames().stream(), annotation.getStereotypeAnnotationNames().stream())
            .anyMatch(name -> !nearer.contains(name) && ofMicronaut(name) && annotation.isTrue(name, REBUILD_CONTEXT) && isReadFromTestClass(name));
    }

    // Micronaut Test has the setting, and so do the annotations of modules that start an application in their own way. That
    // of another library is about a context of its own
    private static boolean ofMicronaut(String annotation) {
        return annotation.startsWith("io.micronaut.");
    }

    // Whether an annotation, or one it carries, itself or through others, is one of the named ones
    private boolean carries(String annotation, Predicate<String> named, Map<String, Boolean> known) {
        if (named.test(annotation)) {
            return true;
        }
        Boolean carried = known.get(annotation);
        if (carried == null) {
            // an annotation that carries itself, through others, does not carry one for that
            known.put(annotation, false);
            Type declared = types.get(annotation);
            carried = declared != null ? declared.annotations().stream().anyMatch(meta -> carries(meta.name(), named, known))
                : java.getClassElement(annotation).filter(type -> Stream.concat(type.getAnnotationNames().stream(), type.getStereotypeAnnotationNames().stream())
                    .anyMatch(named)).isPresent();
            known.put(annotation, carried);
        }
        return carried;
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
            if (superclass.name().equals(TypeScriptProcessingEnvironment.JS_ERROR)) {
                return true;
            }
            current = types.get(superclass.name());
        }
        return false;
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

    static boolean isBeanField(Field field) {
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
        if (!type.isClass() || type.exportName() == null || method.isProtected() || TypeScriptProcessingEnvironment.isInjectionHook(method) || SourceVersion.isKeyword(method.name())) {
            return false;
        }
        String name = method.name();
        int parameters = method.parameters().size();
        TypeReference returned = method.returnType();
        if (method.isStatic() && OBJECT_SIGNATURES.contains(name + "/" + parameters)) {
            // Java has no static method of the signature of one that every object has
            return false;
        }
        if (name.equals("toString") && parameters == 0) {
            return returned.name().equals(String.class.getName());
        }
        if (name.equals("equals") && parameters == 1) {
            return returned.name().equals("boolean") && !returned.nullable();
        }
        if (name.equals("hashCode") && parameters == 0) {
            return returned.name().equals("int") && !returned.nullable();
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
     * Whether a method of a class cannot be a method of its Java type, because Object has one of its name: a final
     * one, or one that the method would override with another return type, as {@code hashCode(): number} would.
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
     * @param annotation A decorator
     * @return Whether it says how a field or a parameter is injected: it marks it to be injected, to be given a
     *     value of the configuration or the name a bean is bound for, or it is a qualifier
     */
    boolean isInjection(Annotation annotation) {
        return hasStereotype(List.of(annotation), PARAMETER_INJECTION_STEREOTYPES, new HashSet<>());
    }

    /**
     * Gives every class that has injected fields a method Micronaut injects after them, which takes nothing. Micronaut
     * sets a field of the Java type and tells nobody, also when it injects a bean a second time: a bean it refreshes,
     * or one that depends on what was built again. The method is how the Java type learns that its fields were set,
     * so that the JavaScript objects the event loops already have are given what the fields hold now.
     *
     * @param injectionHook The synthetic hook method added to classes with injected fields
     */
    void addInjectionHooks(Method injectionHook) {
        for (Type type : List.copyOf(types.values())) {
            if (type.isClass() && type.fields().stream().anyMatch(TypeScriptTypeClassifier::isBeanField)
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
            if (!type.isClass() || !injected || type.methods().stream().anyMatch(method -> method.name().equals(injectionHook.name()))) {
                continue;
            }
            List<Method> methods = new ArrayList<>(type.methods());
            methods.add(injectionHook);
            types.put(type.qualifiedName(), new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(),
                type.annotations(), type.constructor(), methods, type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors()));
        }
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

    private boolean allowsReflection(Type type) {
        return hasStereotype(type.annotations(), ALLOWS_REFLECTION, new HashSet<>());
    }

    private boolean isIntrospected(List<Annotation> annotations, Set<String> seen) {
        return hasStereotype(annotations, DATA_STEREOTYPES, seen);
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
}
