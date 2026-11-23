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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.InterfaceDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import io.micronaut.typescript.processing.TypeScriptFieldElement.FieldMember;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Builds the Java type that stands for each TypeScript type: the same name, type parameters, supertypes, constructor
 * and methods, read from the elements of the TypeScript source. How a type of a signature is written in Java is
 * decided by {@link JavaSignatures}, which the guest languages share. The types carry none of the annotations the
 * decorators name, so the Java annotation processors pass them by: they are what the Java compiler and the generated
 * classes refer to, while the bean definitions are built from the TypeScript elements. An annotation declared in
 * TypeScript becomes a Java annotation type, with the annotations that make it a stereotype.
 *
 * <p>A class holds no JavaScript object. Its constructor names the module and the class, the application context gives
 * it the event loops as it creates the bean, each loop creates its JavaScript object when it is first called, and
 * each method asks for the method of the same name to be called. What is given and returned is converted there. Static methods only throw for now.</p>
 */
@Internal
final class TypeScriptStubGenerator {

    private static final String RUNTIME_PACKAGE = "io.micronaut.context.typescript.";
    private static final String TEST_INSTANCE = "org.junit.jupiter.api.TestInstance";
    private static final ClassTypeDef JS_BEAN = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBean");
    private static final ClassTypeDef JS_INJECTED_FIELDS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsInjectedFields");
    private static final String CONFIGURATION_BUILDER = "io.micronaut.context.annotation.ConfigurationBuilder";
    private static final ClassTypeDef JS_BEAN_HOLDER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBeanHolder");
    private static final ClassTypeDef JS_SHARED_DATA = ClassTypeDef.of(RUNTIME_PACKAGE + "JsSharedData");
    private static final ClassTypeDef JS_DATA_OBJECT = ClassTypeDef.of(RUNTIME_PACKAGE + "JsDataObject");
    private static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConversions");
    private static final ClassTypeDef JS_EVENT_LOOP = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEventLoop");
    private static final ClassTypeDef JS_RUNTIME = ClassTypeDef.of(RUNTIME_PACKAGE + "JsRuntime");
    private static final ClassTypeDef JS_EVENT_LOOP_GROUP = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEventLoopGroup");
    private static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    private static final ClassTypeDef CONVERTER = ClassTypeDef.of("io.micronaut.context.polyglot.PolyglotValueConverter");
    private static final ClassTypeDef TARGET_TYPE_MAPPING = ClassTypeDef.of("io.micronaut.context.polyglot.TargetTypeMapping");
    private static final ClassTypeDef JS_ERROR = ClassTypeDef.of(RUNTIME_PACKAGE + "JsError");
    private static final ClassTypeDef JS_EXCEPTION_MAPPING = ClassTypeDef.of(RUNTIME_PACKAGE + "JsExceptionMapping");
    private static final String ADOPT = "micronautAdopt";
    private static final ClassTypeDef JS_JAVA_BASE_MAPPING = ClassTypeDef.of(RUNTIME_PACKAGE + "JsJavaBaseMapping");
    private static final ClassTypeDef JS_CLASS_MAPPING = ClassTypeDef.of(RUNTIME_PACKAGE + "JsClassMapping");
    // the names the Python generator gives the same two conversions
    private static final String FROM_POLYGLOT_VALUE = GuestConversions.FROM_POLYGLOT_VALUE;
    private static final String AS_POLYGLOT_VALUE = "asPolyglotValue";
    private static final String READ_POLYGLOT_VALUE = "readPolyglotValue";
    private static final String RESULT_FIELD = "micronautResult";

    // the accessors of a polyglot value the run time has under the same name, answering for no value too
    private static final Set<String> NULL_SAFE_ACCESSORS = Set.of("asInt", "asLong", "asFloat", "asBoolean", "asDouble");
    private static final String CONVERTER_FIELD = "micronautConverter";
    private static final Set<String> SCALARS = Set.of("java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Double", "java.lang.Float",
        "java.lang.Short", "java.lang.Byte", "java.lang.Boolean", "java.lang.Character", "java.lang.Void", "java.math.BigInteger");
    private static final String BEAN = "micronautJsBean";
    private static final Set<String> CONTAINERS = Set.of("java.util.List", "java.util.Collection", "java.util.Set", "java.util.Map", "java.util.Optional",
        "java.lang.Iterable");
    private static final Map<String, String> PRIMITIVES = Map.of("java.lang.Byte", "byte", "java.lang.Short", "short", "java.lang.Integer", "int",
        "java.lang.Long", "long", "java.lang.Float", "float", "java.lang.Double", "double");
    private static final String SUPER_PREFIX = "micronautSuper$";
    // how the name of an inherited method is told the number of parameters of an overload: one that takes varargs,
    // and one that does not (JsBean.extending reads them)
    private static final String VARARGS_ARITY = "/";
    private static final String FIXED_ARITY = "#";
    private static final TypeDef.Array OBJECT_ARRAY = TypeDef.OBJECT.array();
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    private static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";
    private static final String COMPLETABLE_FUTURE = "java.util.concurrent.CompletableFuture";
    private static final String PUBLISHER = "org.reactivestreams.Publisher";
    private static final String EVERY_LOOP = RUNTIME_PACKAGE + "EveryLoop";
    private static final String ONE_OBJECT = RUNTIME_PACKAGE + "OneObject";
    private static final ClassTypeDef JS_BLOCKING_CALLS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingCalls");
    private static final ClassTypeDef JS_BLOCKING_METHODS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingMethods");
    private static final ClassTypeDef JS_BLOCKING_BUILDER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingMethods.Builder");
    private static final String BLOCKING_FIELD = "micronautBlocking";
    private static final String ARGUMENT_FIELD = "micronautArgument";
    private static final ClassTypeDef JS_PROVIDED_CALLS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsProvidedCalls");
    private static final int MAX_RESULT_VIEWS = 32;
    private static final TypeDef ARGUMENT_LIST = TypeDef.parameterized(java.util.List.class, TypeDef.wildcard());
    private static final ClassTypeDef MARKER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConstruction");

    private final TypeScriptProcessingEnvironment environment;
    private final TypeScriptAnnotationStubs annotations;
    // the Java types TypeScript is given a view of, with what they extend and implement, by binary name
    private final Set<String> viewedTypes = new java.util.TreeSet<>();

    TypeScriptStubGenerator(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
        this.annotations = new TypeScriptAnnotationStubs(environment);
    }

    /**
     * @return The Java types TypeScript is given a view of, once the definitions are generated: an object the
     *     class is injected with whose methods block, or are given or return what TypeScript has an object of
     */
    Set<String> viewedTypes() {
        return viewedTypes;
    }

    /**
     * @return The definition of the Java type of every TypeScript type and annotation
     */
    List<ObjectDef> generate() {
        List<ObjectDef> definitions = new ArrayList<>();
        for (Type type : environment.types().values()) {
            if (!environment.isWritten(type)) {
                // it has no Java type, or the sources compiled before have written it
                continue;
            }
            if (type.isAnnotation()) {
                definitions.add(annotations.annotationType(type));
                continue;
            }
            TypeScriptClassElement element = environment.classElement(type);
            if (type.isEnum()) {
                definitions.add(TypeScriptEnumStubs.enumType(type, environment));
                definitions.add(TypeScriptEnumStubs.mappingType(type));
                definitions.add(TypeScriptEnumStubs.converterType(type));
                continue;
            }
            definitions.add(switch (type.kind()) {
                // an interface that is data by its shape is written as a data class is
                case INTERFACE -> environment.isData(type) ? dataType(element) : interfaceType(element);
                // an abstract class the configuration is bound to, whose methods the framework provides
                default -> environment.isData(type) ? dataType(element) : environment.isConfigurationInterface(type) ? interfaceType(element) : classType(element);
            });
            if (environment.isData(type)) {
                definitions.add(mappingType(element));
            } else if (isHandedOver(element) && type.exportName() != null && !type.packageName().isEmpty() && !TypeScriptTestFiles.isConfiguration(type, environment)) {
                definitions.add(objectMappingType(element));
            }
        }
        return definitions;
    }

    private InterfaceDef interfaceType(TypeScriptClassElement element) {
        InterfaceDef.InterfaceDefBuilder builder = InterfaceDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(typeVariable(placeholder));
        }
        for (ClassElement extended : element.getInterfaces()) {
            builder.addSuperinterface(JavaSignatures.parameterizedType(extended));
        }
        for (MethodElement method : declaredMethods(element)) {
            if (!method.isStatic()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
            }
        }
        return builder.build();
    }

    private ClassDef classType(TypeScriptClassElement element) {
        ClassDef.ClassDefBuilder builder = ClassDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        if (element.isAbstract()) {
            builder.addModifiers(Modifier.ABSTRACT);
        }
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(typeVariable(placeholder));
        }
        Optional<ClassElement> superType = element.getSuperType();
        if (superType.isPresent() && JavaSignatures.parameterizedType(superType.get()) instanceof ClassTypeDef superclass) {
            builder.superclass(superclass);
        }
        for (ClassElement implemented : element.getInterfaces()) {
            if (!implemented.getName().equals(TypeScriptClassElement.JS_BEAN_HOLDER)) {
                builder.addSuperinterface(JavaSignatures.parameterizedType(implemented));
            }
        }
        Type declared = environment.types().get(element.getName());
        // JUnit and Micronaut Test read their annotations from the class of a test, which is this one
        boolean test = declared != null && environment.isTest(declared);
        if (declared != null && test) {
            // The annotations that make the test a bean are among them. Its bean definition is the one written for
            // the TypeScript class, so the Java processor is told to leave this class alone.
            builder.addAnnotation(AnnotationDef.builder(ClassTypeDef.of("io.micronaut.core.annotation.Vetoed")).build());
            for (Annotation annotation : declared.annotations()) {
                if (annotation.name().equals(TEST_INSTANCE) && annotation.members().get("value") instanceof EnumValue lifecycle && lifecycle.constant().equals("PER_CLASS")) {
                    environment.java().fail("The test [" + element.getName() + "] cannot have one object for all its tests: JUnit creates that object before"
                        + " Micronaut starts the application, whose event loop the object lives on. Keep what the tests share in a static field", element);
                }
                if (annotation.name().equals(TypeScriptTestFiles.MICRONAUT_TEST) && Boolean.TRUE.equals(annotation.members().get("rebuildContext"))) {
                    environment.java().fail("The test [" + element.getName() + "] cannot have its context built again before each test: the object of a test lives on"
                        + " an event loop of the context it was created with. Start a context of its own in the test", element);
                }
                if (TypeScriptProcessingEnvironment.isReadFromTestClass(annotation.name())) {
                    builder.addAnnotation(annotations.annotation(annotation));
                }
            }
        }
        // A subclass passes the marker constructor on, so that only the constructor Micronaut calls creates the object
        boolean stubSuperclass = !element.holdsJavaScriptObject();
        if (!stubSuperclass) {
            // the first class of a chain holds the JavaScript objects, of whichever class of the chain was created
            builder.addSuperinterface(JS_BEAN_HOLDER);
            builder.addField(FieldDef.builder(BEAN, JS_BEAN).addModifiers(Modifier.PROTECTED).build());
            builder.addMethod(MethodDef.builder(BEAN).addModifiers(Modifier.PUBLIC).returns(JS_BEAN)
                .build((aThis, parameters) -> aThis.field(BEAN, JS_BEAN).returning()));
        }
        String modulePath = environment.modulePath(element.getName());
        // a class the module keeps to itself is asked for by its name, which the runtime refuses with a message
        String exportName = declared != null && declared.exportName() != null ? declared.exportName() : element.getSimpleName();
        // the class a test extends, if that is a test too: it has the one constructor JUnit takes a test to have
        MethodElement testSuperConstructor = test && stubSuperclass && superType.get() instanceof TypeScriptClassElement extended
            && environment.isTest(extended.getNativeType()) ? extended.getPrimaryConstructor().orElse(null) : null;
        // The constructor of the Java class the class extends, itself or through classes of the application, takes
        // what the TypeScript constructor passes to super(). The Java object is created first, so the build passes the
        // same on: a class that extends a class of the application hands it to the constructor a subclass calls.
        JavaSuperConstructor.Resolution javaConstructor = test ? null : JavaSuperConstructor.of(element, environment);
        MethodElement javaSuper = javaConstructor == null ? null : javaConstructor.constructor();
        ClassElement extendedJava = element.javaBase();
        List<ClassElement> javaParameterTypes = new ArrayList<>();
        List<TypeDef> javaParameterDefs = new ArrayList<>();
        if (javaSuper != null && extendedJava != null) {
            JavaMethod bound = new JavaMethod(javaSuper, TypeScriptClassElement.typeArguments(extendedJava, javaSuper));
            for (ParameterElement parameter : javaSuper.getParameters()) {
                ClassElement type = bound.bound(parameter.getGenericType());
                javaParameterTypes.add(type);
                javaParameterDefs.add(JavaSignatures.sourceSignatureType(type));
            }
        }
        if (!test) {
            MethodDef.MethodDefBuilder marker = MethodDef.constructor().addModifiers(Modifier.PROTECTED).addParameter("internal", MARKER);
            for (int i = 0; i < javaParameterDefs.size(); i++) {
                marker.addParameter("javaArgument" + i, javaParameterDefs.get(i));
            }
            builder.addMethod(marker.build((aThis, parameters) -> {
                if (javaParameterDefs.isEmpty()) {
                    return superCall(aThis.superRef(), stubSuperclass);
                }
                List<ExpressionDef> handedOn = new ArrayList<>(parameters);
                return javaSuperCall(aThis.superRef(), stubSuperclass, javaParameterDefs, handedOn.subList(1, handedOn.size()));
            }));
        }
        // The methods of the Java class the class extends, itself or through the classes of the application it
        // extends. JavaScript cannot extend a Java class, so the Java type does, and has a method for each that calls
        // the method of the Java class: what the JavaScript object runs for a method it inherits, and for
        // super.method() of one it overrides. The class that names the Java class declares them, for the classes
        // that extend it too, so that the one a subclass overrides is still the method of the Java class.
        ClassElement javaBase = element.javaBase();
        Set<String> javaMethods = new LinkedHashSet<>();
        // the numbers of parameters of the overloads of each name, those that take varargs apart
        Map<String, Set<String>> arities = new LinkedHashMap<>();
        if (javaBase != null) {
            Set<String> bridged = new HashSet<>();
            for (MethodElement method : javaBase.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                if (method.isStatic() || method.isAbstract() || !(method.isPublic() || method.isProtected()) || SourceVersion.isKeyword(method.getName())
                    || method.getDeclaringType().getName().equals(Object.class.getName())
                    // a name with a $ is a placeholder to what writes the Java source, and is left to Java
                    || method.getName().indexOf('$') >= 0) {
                    continue;
                }
                javaMethods.add(method.getName());
                arities.computeIfAbsent(method.getName(), ignored -> new LinkedHashSet<>())
                    .add((method.isVarArgs() ? VARARGS_ARITY : FIXED_ARITY) + method.getParameters().length);
                if (element.directJavaBase() != null && bridged.add(erasedSignature(method))) {
                    builder.addMethod(superBridge(new JavaMethod(method, TypeScriptClassElement.typeArguments(javaBase, method))));
                }
            }
        }
        // the methods of the class, and of the classes it extends, that are left to the framework to implement
        Set<String> provided = new LinkedHashSet<>();
        // Those of them that are given data, or a list or a map. The engine would hand the implementation a view of
        // a JavaScript array or map, which is good on the event loop alone; the generated type calls these itself,
        // with each argument copied to Java as its type says.
        Map<String, MethodElement> converted = new LinkedHashMap<>();
        List<MethodElement> members = element.getEnclosedElements(ElementQuery.ALL_METHODS);
        // a name the class writes is the method of the class in JavaScript, which has one method of a name
        Set<String> writtenNames = new HashSet<>();
        for (MethodElement method : members) {
            if (method instanceof TypeScriptMethodElement && !method.isAbstract()) {
                writtenNames.add(method.getName());
            }
        }
        for (MethodElement method : members) {
            // and a method a Java interface implements, which runs in Java: the JavaScript object is given it too,
            // so that the class calls it on itself
            boolean javaMethod = !(method instanceof TypeScriptMethodElement);
            if ((method.isAbstract() || javaMethod) && !method.isStatic() && !SourceVersion.isKeyword(method.getName()) && !javaMethods.contains(method.getName())
                && !(javaMethod && writtenNames.contains(method.getName()))) {
                provided.add(method.getName());
                if (!javaMethod && method.isAbstract() && takesCopies(method)) {
                    converted.putIfAbsent(method.getName(), method);
                }
            }
        }
        // The blocking methods of the Java objects the class is given, numbered across the class
        List<BlockingCall> blockingCalls = new ArrayList<>();
        // and the types those methods return whose objects hand out data in turn, each with its methods
        List<ResultView> resultViews = new ArrayList<>();
        // The fields Micronaut injects, of the class and of the classes it extends. The Java type has a field for each
        // that it declares, which Micronaut sets as it sets the field of a Java class. The JavaScript object of an
        // event loop is assigned what the fields hold when the loop creates it.
        List<InjectedField> injectedFields = injectedFields(element);
        Map<InjectedField, List<BlockingCall>> fieldViews = new LinkedHashMap<>();
        for (InjectedField field : injectedFields) {
            if (field.declaring().equals(element.getNativeType())) {
                builder.addField(FieldDef.builder(field.javaName(), JavaSignatures.sourceSignatureType(field.type())).addModifiers(Modifier.PUBLIC).build());
            }
            List<BlockingCall> calls = isContainer(field.type()) ? List.of() : viewCalls(field.type(), field.javaName(), blockingCalls, resultViews);
            if (!calls.isEmpty()) {
                fieldViews.put(field, calls);
                viewedTypes.addAll(JavaObjectMethods.withSupertypes(field.type()));
            }
        }
        if (!injectedFields.isEmpty()) {
            builder.addSuperinterface(JS_INJECTED_FIELDS);
            builder.addMethod(MethodDef.builder("micronautJsFields").addModifiers(Modifier.PUBLIC).returns(OBJECT_ARRAY)
                .build((aThis, parameters) -> {
                    // the name of each field and what it holds, as JavaScript is given it
                    List<ExpressionDef> named = new ArrayList<>();
                    for (InjectedField field : injectedFields) {
                        ExpressionDef value = aThis.field(field.javaName(), JavaSignatures.sourceSignatureType(field.type()));
                        List<BlockingCall> calls = fieldViews.get(field);
                        named.add(ExpressionDef.constant(field.name()));
                        named.add(calls != null ? view(value, aThis, calls) : field.plan() != null || holdsObjects(field.type()) ? copied(value, field.plan()) : value);
                    }
                    return OBJECT_ARRAY.instantiate(named).returning();
                }));
        }
        // a constructor of an overload signature has the first parameters of the one of the body, and their fields
        Set<String> blockingFields = new HashSet<>();
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            addParameters(definition, constructor);
            ParameterElement[] constructorParameters = constructor.getParameters();
            // the constructor of a test takes the run time last, which the TypeScript constructor is not given
            int injected = test ? constructorParameters.length - 1 : constructorParameters.length;
            // by the position of the parameter: the field that keeps the Java object, and its blocking methods
            Map<Integer, List<BlockingCall>> blocking = new LinkedHashMap<>();
            for (int i = 0; i < injected; i++) {
                List<BlockingCall> calls = isContainer(constructorParameters[i].getType()) ? List.of()
                    : viewCalls(constructorParameters[i].getType(), BLOCKING_FIELD + i, blockingCalls, resultViews);
                if (!calls.isEmpty()) {
                    blocking.put(i, calls);
                    viewedTypes.addAll(JavaObjectMethods.withSupertypes(constructorParameters[i].getType()));
                }
            }
            blocking.values().stream().filter(calls -> blockingFields.add(calls.get(0).field()))
                .forEach(calls -> builder.addField(FieldDef.builder(calls.get(0).field(), calls.get(0).fieldType()).addModifiers(Modifier.PRIVATE).build()));
            builder.addMethod(definition.build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                if (testSuperConstructor != null) {
                    statements.add(testSuperCall(aThis.superRef(), testSuperConstructor, parameters.get(injected)));
                } else if (javaConstructor == null || javaParameterDefs.isEmpty()) {
                    statements.add(superCall(aThis.superRef(), stubSuperclass));
                } else {
                    statements.add(javaSuperCall(aThis.superRef(), stubSuperclass, javaParameterDefs,
                        javaArguments(javaConstructor.arguments(), javaParameterTypes, constructorParameters, parameters)));
                }
                List<ExpressionDef> dependencies = new ArrayList<>(parameters.subList(0, injected));
                for (int i = 0; i < injected; i++) {
                    String plan = copyPlan(constructorParameters[i]);
                    if (plan != null || holdsObjects(constructorParameters[i].getType())) {
                        // a list of data or of beans is an array of the objects JavaScript has for them
                        dependencies.set(i, copied(parameters.get(i), plan));
                    }
                }
                blocking.forEach((position, calls) -> {
                    ExpressionDef dependency = parameters.get(position);
                    statements.add(aThis.field(calls.get(0).field(), calls.get(0).fieldType()).assign(dependency));
                    dependencies.set(position, view(dependency, aThis, calls));
                });
                // JUnit creates the object of a test, so it is bound here to the event loops no context will give it
                ExpressionDef bean = test
                    ? JS_BEAN.instantiate(parameters.get(injected).invoke("group", JS_EVENT_LOOP_GROUP),
                        ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), OBJECT_ARRAY.instantiate(dependencies))
                        .invoke("onOneLoop", JS_BEAN)
                    : JS_BEAN.instantiate(
                        ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), OBJECT_ARRAY.instantiate(dependencies));
                if (!provided.isEmpty()) {
                    // The methods the framework implements for the class, in a type that extends this one: the
                    // JavaScript object is given them, so that TypeScript calls its own class and reaches Java
                    List<ExpressionDef> named = new ArrayList<>();
                    named.add(aThis);
                    provided.forEach(name -> named.add(ExpressionDef.constant(name)));
                    bean = bean.invoke("provided", JS_BEAN, named);
                    if (!converted.isEmpty()) {
                        bean = bean.invoke("converted", JS_BEAN, converted.keySet().stream().map(name -> (ExpressionDef) ExpressionDef.constant(name)).toList());
                    }
                }
                if (!injectedFields.isEmpty()) {
                    bean = bean.invoke("injected", JS_BEAN, aThis);
                }
                // the JavaScript object of each loop is told of the Java object, which it reaches Java as
                bean = TypeScriptExecutors.executedOn(bean.invoke("holder", JS_BEAN, aThis), JS_BEAN, declared, environment.types(), environment.java().getElements());
                if (element.getNativeType().annotations().stream().anyMatch(annotation -> annotation.name().equals(ONE_OBJECT))) {
                    // the class keeps what its calls leave in its fields, so it has one object, as a Java bean has
                    bean = bean.invoke("oneObject", JS_BEAN);
                }
                if (javaBase != null) {
                    List<ExpressionDef> named = new ArrayList<>();
                    named.add(aThis);
                    javaMethods.forEach(name -> named.add(ExpressionDef.constant(name)));
                    // A bridge has an array where the Java method has varargs, which no model of a Java method can
                    // declare: where a name has such an overload, JavaScript is told the numbers of parameters of
                    // each, and packs what a call gives beyond them into the array
                    arities.forEach((name, counts) -> {
                        if (counts.stream().anyMatch(count -> count.startsWith(VARARGS_ARITY))) {
                            counts.forEach(count -> named.add(ExpressionDef.constant(name + count)));
                        }
                    });
                    bean = bean.invoke("extending", JS_BEAN, named);
                }
                statements.add(aThis.field(BEAN, JS_BEAN).assign(bean));
                return StatementDef.multi(statements);
            }));
        }
        if (!blockingCalls.isEmpty()) {
            builder.addSuperinterface(JS_BLOCKING_CALLS);
            builder.addMethod(MethodDef.builder("blockingCall").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                .addParameter("method", TypeDef.primitive("int"))
                .addParameter("target", TypeDef.OBJECT)
                .addParameter("arguments", ARGUMENT_LIST)
                .addThrows(ClassTypeDef.of(Exception.class))
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (BlockingCall call : blockingCalls) {
                        List<ExpressionDef> arguments = new ArrayList<>();
                        ParameterElement[] methodParameters = call.method().getParameters();
                        for (int i = 0; i < methodParameters.length; i++) {
                            arguments.add(parameters.get(2).invoke("get", TypeDef.OBJECT, ExpressionDef.constant(i)).cast(literalType(methodParameters[i].getGenericType())));
                        }
                        // the object the class was given, or one that a method of such an object returned
                        ExpressionDef.InvokeInstanceMethod invocation = parameters.get(1).cast(call.fieldType())
                            .invoke(call.method().getName(), JavaSignatures.sourceSignatureType(call.method().getReturnType()), arguments);
                        StatementDef body = call.method().getReturnType().isVoid()
                            ? StatementDef.multi(invocation, ExpressionDef.nullValue().returning())
                            : invocation.returning();
                        statements.add(parameters.get(0).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, ExpressionDef.constant(call.number())).doIf(body));
                    }
                    statements.add(ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant("Not a blocking method of " + element.getName())).doThrow());
                    return StatementDef.multi(statements);
                }));
        }
        if (!converted.isEmpty()) {
            builder.addSuperinterface(JS_PROVIDED_CALLS);
            ClassTypeDef thisType = ClassTypeDef.of(element.getName());
            // how each argument becomes Java, decided from the declared type and kept once for the class
            List<MethodElement> convertedMethods = List.copyOf(converted.values());
            List<List<ExpressionDef>> converters = new ArrayList<>();
            int fields = 0;
            for (MethodElement method : convertedMethods) {
                List<ExpressionDef> ofMethod = new ArrayList<>();
                for (ParameterElement parameter : method.getParameters()) {
                    ClassElement type = parameter.getGenericType();
                    if (type.isPrimitive() && !type.isArray()) {
                        ofMethod.add(ExpressionDef.nullValue());
                        continue;
                    }
                    String field = ARGUMENT_FIELD + fields++;
                    builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(converter(type, 0)).build());
                    ofMethod.add(thisType.getStaticField(field, CONVERTER));
                }
                converters.add(ofMethod);
            }
            builder.addMethod(MethodDef.builder("providedCall").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                .addParameter("method", TypeDef.primitive("int"))
                .addParameter("arguments", VALUE.array())
                .addThrows(ClassTypeDef.of(Exception.class))
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (int number = 0; number < convertedMethods.size(); number++) {
                        MethodElement method = convertedMethods.get(number);
                        List<ExpressionDef> ofMethod = converters.get(number);
                        ParameterElement[] methodParameters = method.getParameters();
                        List<ExpressionDef> arguments = new ArrayList<>();
                        for (int i = 0; i < methodParameters.length; i++) {
                            ClassElement type = methodParameters[i].getGenericType();
                            ExpressionDef given = JS_CONVERSIONS.invokeStatic("at", VALUE, parameters.get(1), ExpressionDef.constant(i));
                            if (type.isPrimitive() && !type.isArray()) {
                                String accessor = GuestConversions.valueAccessor(type.getName());
                                String conversion = accessor != null && NULL_SAFE_ACCESSORS.contains(accessor) ? accessor : "asDouble";
                                arguments.add(JS_CONVERSIONS.invokeStatic(conversion, TypeDef.primitive(type.getName()), given));
                            } else {
                                arguments.add(ofMethod.get(i).invoke("convert", TypeDef.OBJECT, given).cast(literalType(type)));
                            }
                        }
                        ExpressionDef.InvokeInstanceMethod invocation = aThis.invoke(method.getName(), JavaSignatures.sourceSignatureType(method.getReturnType()), arguments);
                        StatementDef body = method.getReturnType().isVoid()
                            ? StatementDef.multi(invocation, ExpressionDef.nullValue().returning())
                            : invocation.returning();
                        statements.add(parameters.get(0).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, ExpressionDef.constant(number)).doIf(body));
                    }
                    statements.add(ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant("Not a method the framework implements for " + element.getName())).doThrow());
                    return StatementDef.multi(statements);
                }));
        }
        if (!resultViews.isEmpty()) {
            // What a method returned, with the methods of the type the method declares: TypeScript is given a view
            // of the object, so that the data it hands out is converted as the data the bean itself hands out is
            builder.addMethod(MethodDef.builder("blockingView").addModifiers(Modifier.PUBLIC).returns(JS_BLOCKING_METHODS)
                .addParameter("view", TypeDef.primitive("int"))
                .addParameter("target", TypeDef.OBJECT)
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (int i = 0; i < resultViews.size(); i++) {
                        statements.add(parameters.get(0).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, ExpressionDef.constant(i))
                            .doIf(view(parameters.get(1), aThis, resultViews.get(i).calls()).returning()));
                    }
                    statements.add(ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant("Not a view of " + element.getName())).doThrow());
                    return StatementDef.multi(statements);
                }));
        }
        if (isHandedOver(element)) {
            builder.addMethod(fromJavaScriptObject(element));
        }
        if (!test && javaBase != null && !element.isAbstract() && declared != null && declared.exportName() != null) {
            // Where TypeScript creates an object of the class with new, the JavaScript object comes first. Its Java
            // object is created as the constructor calls super(), with what the constructor passes: the constructor
            // of the Java class is the one the build chose, and is handed the values as it takes them.
            ClassTypeDef thisType = ClassTypeDef.of(element.getName());
            builder.addMethod(MethodDef.builder(ADOPT).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter(ParameterDef.of("object", VALUE)).addParameter(ParameterDef.of("arguments", VALUE)).returns(thisType)
                .buildStatic(parameters -> {
                    List<ExpressionDef> values = new ArrayList<>();
                    values.add(MARKER.getStaticField("BY_SUBCLASS", MARKER));
                    for (int i = 0; i < javaParameterTypes.size(); i++) {
                        values.add(JS_CONVERSIONS.invokeStatic("argument", TypeDef.OBJECT, parameters.get(1), ExpressionDef.constant(i), classLiteral(javaParameterTypes.get(i)))
                            .cast(javaParameterDefs.get(i)));
                    }
                    List<ExpressionDef> named = new ArrayList<>();
                    return thisType.instantiate(values).newLocal("adopted", adopted -> {
                        named.add(adopted);
                        javaMethods.forEach(name -> named.add(ExpressionDef.constant(name)));
                        return StatementDef.multi(
                            adopted.field(BEAN, JS_BEAN).assign(JS_BEAN.invokeStatic("ofObject", JS_BEAN, parameters.get(0),
                                ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), adopted).invoke("extending", JS_BEAN, named)),
                            adopted.returning());
                    });
                }));
        }
        int converterFields = 0;
        for (MethodElement method : declaredMethods(element)) {
            if (method.getNativeType() instanceof Method hook && TypeScriptProcessingEnvironment.isInjectionHook(hook)) {
                // Micronaut calls it when it has injected the fields, the first time and every time after: the
                // objects the event loops have by then are given what the fields hold now
                builder.addMethod(signature(method, Modifier.PUBLIC).build((aThis, parameters) -> aThis.field(BEAN, JS_BEAN).invoke("fieldsInjected", TypeDef.VOID)));
            } else if (method.isAbstract()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
            } else {
                // A static method is called on the class each loop has, as a method is on the object each loop has
                boolean isStatic = method.isStatic();
                boolean everyLoop = isEveryLoop(method);
                boolean everyObject = !isStatic && !everyLoop && isBeforeDestruction(method);
                // What is returned is copied to Java on the event loop, with everything it holds, so that the caller is
                // never left with a view of a JavaScript object. How is decided here, from the declared type, and
                // kept once for the class.
                ClassElement returned = resultType(method.getReturnType());
                ExpressionDef described;
                if (!everyLoop && !everyObject && isCopied(returned)) {
                    String field = CONVERTER_FIELD + converterFields++;
                    builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(converter(returned, 0)).build());
                    described = ClassTypeDef.of(element.getName()).getStaticField(field, CONVERTER);
                } else {
                    described = null;
                }
                MethodDef.MethodDefBuilder definition = isStatic ? signature(method, Modifier.PUBLIC, Modifier.STATIC) : signature(method, Modifier.PUBLIC);
                if (test && method.getNativeType() instanceof Method written) {
                    for (Annotation annotation : written.annotations()) {
                        if (TypeScriptProcessingEnvironment.isReadFromTestClass(annotation.name())) {
                            definition.addAnnotation(annotations.annotation(annotation));
                        }
                    }
                }
                // JUnit calls a static method of a test, such as one that runs before all tests, when there is no
                // object of the test. It is handed the run time of the application the tests run in, as the
                // constructor of the test is, which Micronaut Test resolves as it resolves any bean.
                boolean testStatic = isStatic && test && method.getNativeType() instanceof Method written && TypeScriptProcessingEnvironment.isTestMethod(written);
                if (testStatic) {
                    definition.addParameter(TypeScriptProcessingEnvironment.TEST_RUNTIME.name(), JS_RUNTIME);
                }
                int declaredParameters = method.getParameters().length;
                // a test that returns a promise ends when the promise settles: JUnit takes nothing back
                boolean awaited = method instanceof TypeScriptMethodElement declaredMethod && declaredMethod.isAwaited();
                // A method Micronaut calls while it creates the bean, when the bean has no event loops yet: the run
                // time keeps the call for the object of every loop
                boolean atCreation = !isStatic && method.getReturnType().isVoid() && method.getNativeType() instanceof Method written && environment.isCalledAtCreation(written);
                java.util.function.BiFunction<ExpressionDef, List<? extends ExpressionDef>, StatementDef> body = (bean, parameters) -> {
                    if (atCreation) {
                        return bean.invoke("callDuringCreation", TypeDef.VOID,
                            ExpressionDef.constant(method.getName()), arguments(method, given(method, parameters)));
                    }
                    if (awaited) {
                        return bean.invoke("callAwaited", TypeDef.VOID,
                            ExpressionDef.constant(method.getName()), arguments(method, given(method, parameters)));
                    }
                    if (everyLoop || everyObject) {
                        return callOnEveryLoop(method, bean, parameters, everyLoop ? "Loop" : "Object");
                    }
                    return call(method, bean, parameters, described, isStatic ? TypeScriptExecutors.isCreator(method) : environment.isFactory(declared));
                };
                if (testStatic) {
                    // on the loop the objects of the test are on, so that both see the static fields of the class
                    builder.addMethod(definition.buildStatic(parameters -> body.apply(
                        parameters.get(declaredParameters).invoke("group", JS_EVENT_LOOP_GROUP)
                            .invoke("statics", JS_BEAN, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName))
                            .invoke("onOneLoop", JS_BEAN),
                        parameters.subList(0, declaredParameters))));
                } else if (isStatic) {
                    builder.addMethod(definition.buildStatic(parameters -> body.apply(
                        JS_RUNTIME.invokeStatic("statics", JS_BEAN, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName)), parameters)));
                } else {
                    builder.addMethod(definition.build((aThis, parameters) -> body.apply(aThis.field(BEAN, JS_BEAN), parameters)));
                }
                if (!isStatic && method instanceof TypeScriptMethodElement written) {
                    // A TypeScript class has one implementation of a name, where Java may have several methods of
                    // it. The one stands for each of them that the class has to implement: the Java type implements
                    // every one, and each calls the method of the class with the arguments it was given.
                    MethodElement implemented = written.javaMethod();
                    // what is written already: a generic interface and a plain one may come to the same method
                    Set<List<String>> writtenSignatures = new HashSet<>();
                    writtenSignatures.add(erased(Arrays.stream(method.getParameters()).map(ParameterElement::getType).toList()));
                    for (JavaMethod overload : element.javaMethods(method.getName())) {
                        MethodElement javaMethod = overload.method();
                        if (!javaMethod.isAbstract() || implemented != null && erasedSignature(javaMethod).equals(erasedSignature(implemented))) {
                            continue;
                        }
                        ClassElement returnType = overload.bound(javaMethod.getGenericReturnType());
                        List<ClassElement> parameterTypes = new ArrayList<>();
                        for (ParameterElement parameter : javaMethod.getParameters()) {
                            parameterTypes.add(overload.bound(parameter.getGenericType()));
                        }
                        if (!writtenSignatures.add(erased(parameterTypes))) {
                            continue;
                        }
                        ExpressionDef converts;
                        if (isCopied(resultType(returnType))) {
                            String field = CONVERTER_FIELD + converterFields++;
                            builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                                .initializer(converter(resultType(returnType), 0)).build());
                            converts = ClassTypeDef.of(element.getName()).getStaticField(field, CONVERTER);
                        } else {
                            converts = null;
                        }
                        builder.addMethod(javaSignature(overload).build((aThis, parameters) -> call(jsName(method), returnType,
                            !javaMethod.getDeclaredTypeVariables().isEmpty(), arguments(method, given(parameterTypes, parameters)), aThis.field(BEAN, JS_BEAN), converts)));
                    }
                }
            }
        }
        return builder.build();
    }

    /**
     * The Java type of a class whose objects are data: a field and a getter for each property, a setter for each that
     * is not {@code readonly}, and the constructor of the class, which keeps the arguments that are properties. It
     * runs no JavaScript. An object of it is a copy of a JavaScript object, made as that object left its event loop,
     * or what a JavaScript object is created from as the copy enters one.
     *
     * <p>Both copies are written here, where the type of every property is known, as the Python generator writes
     * them for a dataclass: {@code fromPolyglotValue} reads a JavaScript object into a new object of the type, and
     * {@code asPolyglotValue} creates the JavaScript object on a loop. Nothing is looked up when they run.</p>
     */
    private ClassDef dataType(TypeScriptClassElement element) {
        Type type = element.getNativeType();
        ClassTypeDef thisType = ClassTypeDef.of(element.getName());
        ClassDef.ClassDefBuilder builder = ClassDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        if (element.isAbstract()) {
            builder.addModifiers(Modifier.ABSTRACT);
        }
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(typeVariable(placeholder));
        }
        Optional<ClassElement> superType = element.getSuperType();
        boolean dataSuperclass = superType.isPresent() && superType.get() instanceof TypeScriptClassElement extended && extended.isData();
        if (dataSuperclass && JavaSignatures.parameterizedType(superType.get()) instanceof ClassTypeDef superclass) {
            builder.superclass(superclass);
        } else {
            builder.addSuperinterface(JS_DATA_OBJECT);
        }
        // a Java interface the class implements: the methods it declares for it are methods of the Java type too
        element.getInterfaces().forEach(implemented -> builder.addSuperinterface(JavaSignatures.parameterizedType(implemented)));
        // An exported class that extends Error is an exception to Java. It is copied like data, on top of the Java
        // exception that every error of TypeScript is, which keeps the message and the error that was thrown.
        boolean exception = environment.isException(type);
        if (exception && !dataSuperclass) {
            builder.superclass(JS_ERROR);
        }
        if (type.methods().stream().anyMatch(TypeScriptProcessingEnvironment::isInjectionHook)) {
            // A class the configuration is bound to is one object, which Micronaut binds again in place. Every event
            // loop has one copy of it, which is brought up to date when Micronaut has injected the object.
            builder.addSuperinterface(JS_SHARED_DATA);
            builder.addMethod(MethodDef.builder(TypeScriptProcessingEnvironment.INJECTION_HOOK_NAME).addModifiers(Modifier.PUBLIC).returns(TypeDef.VOID)
                .build((aThis, parameters) -> JS_RUNTIME.invokeStatic("dataInjected", TypeDef.VOID, aThis)));
        }
        List<DataProperty> properties = dataProperties(environment, element);
        for (DataProperty property : properties) {
            if (!property.owner().equals(type)) {
                continue;
            }
            Field field = property.field();
            String name = property.javaName();
            TypeDef fieldType = JavaSignatures.sourceSignatureType(property.type());
            // a subclass keeps the properties its constructor is given, and reads and writes all of them, so the field is open to it
            FieldDef.FieldDefBuilder kept = FieldDef.builder(name, fieldType).addModifiers(Modifier.PROTECTED);
            Object written = property.owner().memberDefaults().get(field.name());
            ExpressionDef initial = written instanceof ClassValue created && created.name().equals(property.type().getName())
                && property.type() instanceof TypeScriptClassElement declared && declared.isData() && !declared.isAbstract()
                ? ClassTypeDef.of(created.name()).instantiate()
                : field.annotations().stream().anyMatch(annotation -> annotation.name().equals(CONFIGURATION_BUILDER)) ? TypeScriptExecutors.javaBuilder(environment, written, property.type())
                : TypeScriptExecutors.initialValue(written, property.type().getName());
            // what the class writes as a literal is what the field starts as in Java too, which creates such an
            // object where it binds the configuration or instantiates one through its introspection
            builder.addField(initial == null ? kept.build() : kept.initializer(initial).build());
            if (property.hidden()) {
                // what the class keeps to itself is kept for it, and is nothing Java reads or writes
                continue;
            }
            builder.addMethod(MethodDef.builder(TypeScriptPropertyElement.getter(field).name()).addModifiers(Modifier.PUBLIC).returns(fieldType)
                .build((aThis, parameters) -> aThis.field(name, fieldType).returning()));
            if (!field.readonly()) {
                builder.addMethod(MethodDef.builder(TypeScriptPropertyElement.setter(field).name()).addModifiers(Modifier.PUBLIC).returns(TypeDef.VOID)
                    .addParameter(name, fieldType)
                    .build((aThis, parameters) -> aThis.field(name, fieldType).assign(parameters.get(0))));
            }
        }
        addDataMethods(builder, element);
        Map<String, DataProperty> byName = new LinkedHashMap<>();
        properties.forEach(property -> byName.put(property.field().name(), property));
        builder.addMethod(MethodDef.constructor()
            .addModifiers(Modifier.PROTECTED)
            .addParameter("internal", MARKER)
            .build((aThis, parameters) -> superCall(aThis.superRef(), dataSuperclass)));
        ParameterElement[] created = new ParameterElement[0];
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            addParameters(definition, constructor);
            ParameterElement[] constructorParameters = constructor.getParameters();
            if (constructorParameters.length >= created.length) {
                // the constructor of the body, which has every parameter: the one an object of JavaScript is copied with
                created = constructorParameters;
            }
            builder.addMethod(definition.build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                statements.add(superCall(aThis.superRef(), dataSuperclass));
                for (int i = 0; i < constructorParameters.length; i++) {
                    DataProperty property = byName.get(constructorParameters[i].getName());
                    if (property != null) {
                        statements.add(aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(constructorParameters[i].getType())).assign(parameters.get(i)));
                    } else if (exception && isMessage(constructorParameters[i])) {
                        // what the constructor of an error passes on to Error
                        statements.add(aThis.invoke("micronautMessage", TypeDef.VOID, parameters.get(i)));
                    }
                }
                return StatementDef.multi(statements);
            }));
        }
        List<TypeScriptClassElement> subclasses = dataSubclasses(type);
        if (element.isAbstract()) {
            // nothing creates an object of it: an object of a class that extends it is what is copied
            builder.addMethod(MethodDef.builder(FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC).addParameter("value", VALUE).returns(thisType)
                .buildStatic(parameters -> {
                    List<StatementDef> statements = new ArrayList<>(received(parameters.get(0), thisType, subclasses));
                    statements.add(ClassTypeDef.of(ClassCastException.class)
                        .instantiate(ExpressionDef.constant("Not an object of a class that extends the abstract class " + element.getName())).doThrow());
                    return StatementDef.multi(statements);
                }));
            return builder.build();
        }
        // How each value of JavaScript becomes Java, decided from the declared type and kept once for the class
        Map<String, ExpressionDef> converters = new LinkedHashMap<>();
        Set<String> given = new LinkedHashSet<>();
        for (ParameterElement parameter : created) {
            given.add(parameter.getName());
            addConverter(builder, thisType, converters, parameter.getName(), parameter.getType());
        }
        for (DataProperty property : properties) {
            addConverter(builder, thisType, converters, property.field().name(), property.type());
        }
        ParameterElement[] constructorParameters = created;
        String modulePath = environment.modulePath(element.getName());
        // a class the module keeps to itself fails the build once the elements are checked
        String exportName = type.exportName() != null ? type.exportName() : element.getSimpleName();
        // JavaScript makes the copy of an object whose properties the constructor is all given (D39)
        var jsCopy = copiedByJs(element)
            ? TypeScriptDataCopies.add(builder, thisType, modulePath, exportName, constructorParameters, declared -> converter(declared, 0), this::copiedByJs) : null;
        builder.addMethod(MethodDef.builder(FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC).addParameter("value", VALUE).returns(thisType)
            .buildStatic(parameters -> {
                ExpressionDef value = parameters.get(0);
                List<ExpressionDef> arguments = new ArrayList<>();
                for (ParameterElement parameter : constructorParameters) {
                    arguments.add(read(value, parameter.getName(), parameter.getType(), converters));
                }
                List<StatementDef> body = new ArrayList<>();
                if (jsCopy != null) {
                    body.add(jsCopy.apply(value));
                }
                body.addAll(received(value, thisType, subclasses));
                body.add(
                    thisType.instantiate(arguments).newLocal("copy", copy -> {
                        List<StatementDef> statements = new ArrayList<>();
                        for (DataProperty property : properties) {
                            if (!given.contains(property.field().name())) {
                                statements.add(copy.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type()))
                                    .assign(read(value, property.field().name(), property.type(), converters)));
                            }
                        }
                        if (exception) {
                            // the message and the name of the error, and the error itself for the way back
                            statements.add(copy.invoke("micronautThrown", TypeDef.VOID, value));
                        }
                        statements.add(copy.returning());
                        return StatementDef.multi(statements);
                    })
                );
                return StatementDef.multi(body);
            }));
        if (type.isClass() && properties.stream().anyMatch(property -> !property.field().readonly())) {
            // What a method of the class assigned is read back when it has run: the method ran on a JavaScript object
            // that was created from this one, which Java does not hold
            builder.addMethod(MethodDef.builder(READ_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC).addParameter("object", VALUE).returns(TypeDef.VOID)
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (DataProperty property : properties) {
                        if (!property.field().readonly()) {
                            ExpressionDef value = read(parameters.get(0), property.field().name(), property.type(), converters);
                            TypeDef fieldType = JavaSignatures.sourceSignatureType(property.type());
                            // the type variables of the class are in scope here, where the cast to a bound is not enough
                            statements.add(aThis.field(property.javaName(), fieldType)
                                .assign(property.type() instanceof GenericPlaceholderElement ? value.cast(fieldType) : value));
                        }
                    }
                    return StatementDef.multi(statements);
                }));
        }
        builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC).addParameter("loop", JS_EVENT_LOOP).returns(VALUE)
            .build((aThis, parameters) -> {
                ExpressionDef loop = parameters.get(0);
                List<ExpressionDef> arguments = new ArrayList<>();
                for (ParameterElement parameter : constructorParameters) {
                    DataProperty property = byName.get(parameter.getName());
                    if (property != null) {
                        arguments.add(written(loop, aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type())), property.type(),
                            property.field().type().propertyPlan()));
                    } else {
                        arguments.add(exception && isMessage(parameter) ? aThis.invoke("getMessage", TypeDef.STRING) : ExpressionDef.nullValue());
                    }
                }
                // A shape has no class in JavaScript: an object of it is a plain object with the properties
                boolean shape = !type.isClass();
                ExpressionDef creation = shape ? loop.invoke("newObject", VALUE)
                    : loop.invoke("exported", VALUE, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName))
                        .invoke("newInstance", VALUE, OBJECT_ARRAY.instantiate(arguments));
                StatementDef newObject = creation
                    .newLocal("object", object -> {
                        List<StatementDef> statements = new ArrayList<>();
                        for (DataProperty property : properties) {
                            // the constructor has what it was given, and sets what the class declares readonly itself
                            if (!shape && (given.contains(property.field().name()) || property.field().readonly())) {
                                continue;
                            }
                            ExpressionDef field = aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type()));
                            StatementDef assign = object.invoke("putMember", TypeDef.VOID, ExpressionDef.constant(property.field().name()), written(loop, field, property.type(), property.field().type().propertyPlan()));
                            // what Java does not have is left as the class starts it
                            statements.add(property.type().isPrimitive() && !property.type().isArray() ? assign : field.isNonNull().doIf(assign));
                        }
                        statements.add(object.returning());
                        return StatementDef.multi(statements);
                    });
                if (!exception) {
                    return newObject;
                }
                // an error that was thrown on this loop is handed back as the error it is
                return StatementDef.multi(
                    aThis.invoke("micronautThrown", VALUE, loop).newLocal("thrown", thrown -> thrown.isNonNull().doIf(thrown.returning())),
                    newObject);
            }));
        return builder.build();
    }

    /**
     * The methods of a class whose objects are data. The Java object is a copy and runs no JavaScript, so each
     * method runs on a JavaScript object of the class that the run time creates from the copy, on the calling event
     * loop or, for a thread that is none, on a loop of the application. What the method assigned is read back into
     * the copy. A static method is called on the class, as that of any class is.
     */
    private void addDataMethods(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element) {
        Type type = element.getNativeType();
        if (!type.isClass() || type.exportName() == null) {
            // a shape has no methods, and a class the module keeps to itself fails the build
            return;
        }
        ExpressionDef modulePath = ExpressionDef.constant(environment.modulePath(element.getName()));
        ExpressionDef exportName = ExpressionDef.constant(type.exportName());
        int results = 0;
        for (Method declared : type.methods()) {
            if (declared.isProtected() || TypeScriptProcessingEnvironment.isInjectionHook(declared) || SourceVersion.isKeyword(declared.name())) {
                continue;
            }
            MethodElement method = new TypeScriptMethodElement(environment, new Member(type, declared, false), element, element);
            if (!environment.isDataMethod(type, declared)) {
                environment.java().warn("The method [" + declared.name() + "] of the TypeScript class [" + element.getName()
                    + "] is not one Java can call: the Java type of the class has a method of that name already", (io.micronaut.inject.ast.Element) null);
                continue;
            }
            if (declared.isAbstract()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
                continue;
            }
            // what is returned is copied to Java on the event loop, as what a method of a bean returns is
            ClassElement returned = resultType(method.getReturnType());
            ExpressionDef described;
            if (isCopied(returned)) {
                String field = RESULT_FIELD + results++;
                builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(converter(returned, 0)).build());
                described = ClassTypeDef.of(element.getName()).getStaticField(field, CONVERTER);
            } else {
                described = null;
            }
            if (declared.isStatic()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.STATIC).buildStatic(parameters -> call(method,
                    JS_RUNTIME.invokeStatic("statics", JS_BEAN, modulePath, exportName), parameters, described)));
            } else {
                builder.addMethod(signature(method, Modifier.PUBLIC).build((aThis, parameters) -> call(method,
                    JS_RUNTIME.invokeStatic("data", JS_BEAN, aThis, modulePath, exportName), parameters, described)));
            }
        }
    }

    // Whether the Java copy of an object keeps a field the class keeps to itself: one of a type a copy can hold,
    // which is a value, an enum, data, or a list, a map or an optional of those
    private static boolean isKept(ClassElement type, int depth) {
        if (type.getArrayDimensions() > 0 || type instanceof GenericPlaceholderElement || depth > 8) {
            return false;
        }
        if (type.isPrimitive() || SCALARS.contains(type.getName())) {
            return true;
        }
        if (type instanceof TypeScriptClassElement declared) {
            return declared.isData() || declared.getNativeType().isEnum();
        }
        if (!CONTAINERS.contains(type.getName()) || type.getTypeArguments().isEmpty()) {
            return false;
        }
        for (ClassElement argument : type.getTypeArguments().values()) {
            if (!isKept(argument, depth + 1)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMessage(ParameterElement parameter) {
        return parameter.getName().equals("message") && parameter.getType().getName().equals(String.class.getName());
    }

    /**
     * The bean that tells the run time how an object of JavaScript handed to a Java method becomes the Java type of
     * a data class: by the {@code fromPolyglotValue} of that type. The Java processor of the compilation writes its
     * bean definition, so the run time finds every data class of an application by asking the context.
     */
    private ClassDef mappingType(TypeScriptClassElement element) {
        ClassTypeDef dataType = ClassTypeDef.of(element.getName());
        Type declared = element.getNativeType();
        boolean exception = environment.isException(declared);
        // an exported class can be asked whether an object is one of its own; an interface or a type alias cannot
        boolean known = exception || declared.isClass() && declared.exportName() != null;
        ClassDef.ClassDefBuilder mapping = GuestConversions.targetTypeMapping(element.getName() + "TargetTypeMapping",
            exception ? JS_EXCEPTION_MAPPING : known ? JS_CLASS_MAPPING : TARGET_TYPE_MAPPING, dataType);
        if (known) {
            // how the run time knows an object of the class: an error when one is thrown, and data that is handed to
            // a Java method which declares no type for it
            mapping.addMethod(MethodDef.builder("isInstance").addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of("value", VALUE)).returns(TypeDef.Primitive.BOOLEAN)
                .build((aThis, parameters) -> JS_CONVERSIONS.invokeStatic("isInstance", TypeDef.Primitive.BOOLEAN, parameters.get(0),
                    ExpressionDef.constant(environment.modulePath(element.getName())),
                    ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName())).returning()));
            TypeScriptLaterSubclasses.declare(mapping, declared, environment);
        }
        return mapping.build();
    }

    // How a conversion starts, whatever the class: nothing is nothing, a Java object of the class that went to
    // JavaScript and comes back is the object it was, and an object of a class that extends this one is copied as
    // that class, the most derived first
    private List<StatementDef> received(ExpressionDef value, ClassTypeDef thisType, List<TypeScriptClassElement> subclasses) {
        List<StatementDef> statements = new ArrayList<>();
        statements.add(JS_CONVERSIONS.invokeStatic("isNull", TypeDef.Primitive.BOOLEAN, value).isTrue().doIf(ExpressionDef.nullValue().returning()));
        statements.add(JS_CONVERSIONS.invokeStatic("hostObject", TypeDef.OBJECT, value, new ExpressionDef.Constant(CLASS, thisType))
            .newLocal("host", host -> host.isNonNull().doIf(host.cast(thisType).returning())));
        for (TypeScriptClassElement subclass : subclasses) {
            Type declared = subclass.getNativeType();
            ClassTypeDef subclassType = ClassTypeDef.of(subclass.getName());
            statements.add(JS_CONVERSIONS.invokeStatic("isInstance", TypeDef.Primitive.BOOLEAN, value,
                    ExpressionDef.constant(environment.modulePath(subclass.getName())),
                    ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : subclass.getSimpleName()))
                .isTrue().doIf(subclassType.invokeStatic(FROM_POLYGLOT_VALUE, subclassType, value).returning()));
        }
        statements.add(TypeScriptLaterSubclasses.asked(value, thisType));
        return statements;
    }

    // Whether JavaScript makes the Java copy of an object of the type (D39): a class that can be created, with no
    // type variable, no error and no class the configuration is bound to, whose properties its widest constructor is
    // all given, of types the function reads
    private boolean copiedByJs(ClassElement declared) {
        if (!(declared instanceof TypeScriptClassElement element) || declared.getArrayDimensions() != 0 || !element.isData() || element.isAbstract()
            || !element.getDeclaredGenericPlaceholders().isEmpty()) {
            return false;
        }
        Type type = element.getNativeType();
        ParameterElement[] widest = new ParameterElement[0];
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            widest = constructor.getParameters().length >= widest.length ? constructor.getParameters() : widest;
        }
        Set<String> given = new HashSet<>();
        for (ParameterElement parameter : widest) {
            given.add(parameter.getName());
        }
        return type.isClass() && !environment.isException(type) && type.methods().stream().noneMatch(TypeScriptProcessingEnvironment::isInjectionHook)
            && TypeScriptDataCopies.supports(widest) && dataProperties(environment, element).stream().allMatch(property -> given.contains(property.field().name()));
    }

    // The data classes that extend a class and can be created, the most derived first
    private List<TypeScriptClassElement> dataSubclasses(Type type) {
        Map<TypeScriptClassElement, Integer> depths = new LinkedHashMap<>();
        for (Type candidate : environment.types().values()) {
            if (!candidate.isClass() || candidate.kind() == io.micronaut.typescript.compiler.TypeScriptModel.TypeKind.ABSTRACT_CLASS || candidate.equals(type)) {
                continue;
            }
            Type current = candidate;
            for (int depth = 0; current != null && depth < 64; depth++) {
                if (current.equals(type)) {
                    depths.put(environment.classElement(candidate), depth);
                    break;
                }
                TypeReference superclass = current.superclass();
                current = superclass == null ? null : environment.types().get(superclass.name());
            }
        }
        List<TypeScriptClassElement> subclasses = new ArrayList<>(depths.keySet());
        subclasses.sort((left, right) -> depths.getOrDefault(right, 0) - depths.getOrDefault(left, 0));
        return subclasses;
    }

    // The fields of a bean that Micronaut injects, those of the first class of its chain first. A class that declares
    // a field of a class it extends again has the one field in JavaScript: its own.
    private List<InjectedField> injectedFields(TypeScriptClassElement element) {
        List<Type> chain = new ArrayList<>();
        Type current = element.getNativeType();
        for (int depth = 0; current != null && current.isClass() && !environment.isData(current) && depth < 64; depth++) {
            chain.add(0, current);
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
        }
        Map<String, InjectedField> fields = new LinkedHashMap<>();
        for (Type declaring : chain) {
            TypeScriptClassElement declaringElement = declaring.equals(element.getNativeType()) ? element : environment.classElement(declaring);
            for (Field field : declaring.fields()) {
                if (environment.isInjected(field)) {
                    ClassElement type = new TypeScriptFieldElement(environment, new FieldMember(declaring, field), declaringElement, element).getGenericType();
                    fields.remove(field.name());
                    fields.put(field.name(), new InjectedField(declaring, field.name(), TypeScriptStubs.javaFieldName(field), type, field.type().copyPlan()));
                }
            }
        }
        return List.copyOf(fields.values());
    }

    // Calls a method of the Java class the generated type extends, as the Java class implements it
    private static MethodDef superBridge(JavaMethod inherited) {
        MethodElement method = inherited.method();
        Set<Integer> erasedParameters = inherited.erasedParameters();
        ClassElement returned = method.getGenericReturnType();
        TypeDef returns = erasedParameters.contains(TypeScriptMethodElement.RETURN_TYPE) ? ClassTypeDef.of(returned.getName())
            : JavaSignatures.sourceSignatureType(inherited.bound(returned));
        MethodDef.MethodDefBuilder definition = MethodDef.builder(SUPER_PREFIX + method.getName()).addModifiers(Modifier.PUBLIC).returns(returns);
        typeVariables(inherited).forEach(definition::addTypeVariable);
        ParameterElement[] declared = method.getParameters();
        boolean erased = erasedParameters.stream().anyMatch(index -> index >= 0);
        for (int i = 0; i < declared.length; i++) {
            ClassElement parameterType = declared[i].getGenericType();
            // a wildcard bounded by what the class passes as a type argument, as in Function<? super K, ? extends V>,
            // has no element of its own: the parameter is the type without its arguments
            definition.addParameter("argument" + i, erasedParameters.contains(i) ? ClassTypeDef.of(parameterType.getName()) : JavaSignatures.sourceSignatureType(inherited.bound(parameterType)));
        }
        for (ClassElement thrown : method.getThrownTypes()) {
            definition.addThrows(ClassTypeDef.of(thrown.getName()));
        }
        return definition.build((aThis, parameters) -> {
            ExpressionDef.InvokeInstanceMethod call = aThis.superRef().invoke(method.getName(), erased && !method.getReturnType().isVoid() ? TypeDef.OBJECT : returns, parameters);
            if (method.getReturnType().isVoid()) {
                return call;
            }
            // what a method returns that is given a type without its arguments is erased too
            return (erased ? call.cast(returns) : call).returning();
        });
    }

    private static String erasedSignature(MethodElement method) {
        StringBuilder signature = new StringBuilder(method.getName()).append('(');
        for (ParameterElement parameter : method.getParameters()) {
            signature.append(parameter.getType().getName()).append(parameter.getType().getArrayDimensions()).append(',');
        }
        return signature.append(')').toString();
    }

    // Whether a type only holds other values: a collection, a map, an optional or an array. JavaScript is given it
    // as it is, or as a copy that holds the objects JavaScript has for what it holds, and never as a view whose
    // methods are called in Java: a list is an array to TypeScript.
    private static boolean isContainer(ClassElement type) {
        return type.isArray() || CONTAINERS.contains(type.getName());
    }

    private static boolean holdsObjects(ClassElement type) {
        return isContainer(type) && mentionsData(type, 0);
    }

    // The methods of a Java object that JavaScript calls through a view of it: the blocking ones, which the view
    // answers with a promise, and those that are given or return data. They are added to the calls of the class,
    // which numbers them. The field is the one of the generated type that keeps the object.
    private static List<BlockingCall> viewCalls(ClassElement dependency, String field, List<BlockingCall> blockingCalls, List<ResultView> views) {
        List<BlockingCall> calls = new ArrayList<>();
        List<MethodElement> blockingMethods = JavaObjectMethods.blocking(dependency);
        for (MethodElement method : blockingMethods) {
            calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, false, -1, false));
        }
        // A method marked as giving one result returns a publisher whose type does not say so: it is called through
        // the generated type as well, so that TypeScript is handed what it can await
        List<MethodElement> singleMethods = new ArrayList<>(JavaObjectMethods.single(dependency));
        // A method that is given or returns data is called through the generated type too, on the loop: the
        // build knows the types a generic method only declares as type variables, so a JavaScript object
        // arrives as the Java type of its class and what is returned goes back as a JavaScript object
        for (MethodElement method : dataMethods(dependency)) {
            if (!blockingMethods.contains(method)) {
                calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true, -1,
                    singleMethods.remove(method)));
            }
        }
        for (MethodElement method : singleMethods) {
            if (!blockingMethods.contains(method)) {
                calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true, -1, true));
            }
        }
        blockingCalls.addAll(calls);
        // A method may return a Java object that hands out data in turn, as a repository returns a page. The type
        // the method declares names the data class, so its methods are numbered too, and TypeScript is given a
        // view of what was returned. The number of a call is its place among the calls of the class.
        for (int i = 0; i < calls.size(); i++) {
            BlockingCall call = calls.get(i);
            int view = resultView(call.method().getGenericReturnType(), blockingCalls, views);
            if (view >= 0) {
                BlockingCall viewed = new BlockingCall(call.number(), call.field(), call.fieldType(), call.method(), call.direct(), view, call.single());
                calls.set(i, viewed);
                blockingCalls.set(call.number(), viewed);
            }
        }
        // A bean that a method returns by a type variable of its own, as getBean(Vehicle): the engine calls it, and
        // the view hands TypeScript the object of its loop. Such a name has no number.
        Set<String> called = calls.stream().map(call -> call.method().getName()).collect(java.util.stream.Collectors.toSet());
        JavaObjectMethods.returningObjects(dependency, TypeScriptStubGenerator::isContainer, called).forEach(method ->
            calls.add(new BlockingCall(-1, field, JavaSignatures.sourceSignatureType(dependency), method, true, -1, false)));
        return calls;
    }

    // The number of the view of what a method returns, or -1 where TypeScript is handed the value as it is: data and
    // what holds it are converted, and an object of a type that names no data class hands none out
    private static int resultView(ClassElement returned, List<BlockingCall> blockingCalls, List<ResultView> views) {
        String name = returned.getName();
        if (returned instanceof TypeScriptClassElement || returned instanceof GenericPlaceholderElement || returned.isPrimitive() || returned.isArray()
            || isContainer(returned) || SCALARS.contains(name) || name.equals(Object.class.getName())
            || name.equals(COMPLETION_STAGE) || name.equals(COMPLETABLE_FUTURE) || name.equals(PUBLISHER) || !mentionsData(returned, 0)) {
            return -1;
        }
        String signature = signature(returned, 0);
        for (int i = 0; i < views.size(); i++) {
            if (views.get(i).signature().equals(signature)) {
                // also while its methods are still being numbered: a type whose method returns the type again
                return i;
            }
        }
        if (views.size() >= MAX_RESULT_VIEWS
            || JavaObjectMethods.blocking(returned).isEmpty() && dataMethods(returned).isEmpty() && JavaObjectMethods.single(returned).isEmpty()) {
            return -1;
        }
        ResultView view = new ResultView(signature, new ArrayList<>());
        views.add(view);
        view.calls().addAll(viewCalls(returned, "", blockingCalls, views));
        return views.indexOf(view);
    }

    private static String signature(ClassElement type, int depth) {
        StringBuilder text = new StringBuilder(type.getName());
        if (depth < 8 && !type.getTypeArguments().isEmpty()) {
            text.append('<');
            for (ClassElement argument : type.getTypeArguments().values()) {
                text.append(signature(argument, depth + 1)).append(',');
            }
            text.append('>');
        }
        return text.toString();
    }

    // Whether a method the framework implements is given what the engine would hand over as a view of a JavaScript
    // object: data, a list, a map, or an optional
    private static boolean takesCopies(MethodElement method) {
        for (ParameterElement parameter : method.getParameters()) {
            ClassElement type = parameter.getGenericType();
            if (isContainer(type) || mentionsData(type, 0)) {
                return true;
            }
        }
        return false;
    }

    // What JavaScript is given for a Java object: a view of it whose blocking methods return promises, and whose
    // methods that take or return data have it converted
    private static ExpressionDef view(ExpressionDef dependency, ExpressionDef holder, List<BlockingCall> calls) {
        // the generated type calls the methods that have a number, and is not asked where a view has none of them
        ExpressionDef view = calls.stream().anyMatch(call -> call.number() >= 0) ? JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency, holder)
            : JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency);
        for (BlockingCall call : calls) {
            if (call.number() < 0) {
                view = view.invoke("returning", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.method().getName()));
                continue;
            }
            List<ExpressionDef> description = new ArrayList<>();
            description.add(ExpressionDef.constant(call.method().getName()));
            description.add(ExpressionDef.constant(call.number()));
            for (ParameterElement parameter : call.method().getParameters()) {
                description.add(classLiteral(parameter.getGenericType()));
            }
            view = view.invoke(call.direct() ? "direct" : "method", JS_BLOCKING_BUILDER, description);
            if (call.view() >= 0) {
                view = view.invoke("viewed", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(call.view()));
            }
            if (call.single()) {
                view = view.invoke("single", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()));
            }
        }
        return view.invoke("build", JS_BLOCKING_METHODS);
    }

    // The properties of a data class, those of the first class of its chain first. They are read from the fields as
    // declared: the property elements cannot be asked while the Java types are still being written.
    private static List<DataProperty> dataProperties(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        List<Type> chain = new ArrayList<>();
        Type current = element.getNativeType();
        for (int depth = 0; current != null && environment.isData(current) && depth < 64; depth++) {
            chain.add(0, current);
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
        }
        Map<String, DataProperty> properties = new LinkedHashMap<>();
        for (Type declaring : chain) {
            TypeScriptClassElement declaringElement = declaring.equals(element.getNativeType()) ? element : environment.classElement(declaring);
            for (Field field : declaring.fields()) {
                if (field.isStatic() || field.name().startsWith("#")) {
                    // a private name is one nothing outside the class reads
                    continue;
                }
                // A field the class keeps to itself is no property, and the copy keeps it all the same where it can:
                // an object that came from JavaScript and goes back is then the object it was. Java cannot set such
                // a field, so the copy has to tell a value from none: an object Java created has none, and its
                // JavaScript object keeps what the class starts the field with.
                boolean hidden = !TypeScriptStubs.isProperty(field);
                Field typed = hidden ? new Field(field.name(), field.type().asNullable(), false, field.readonly(), false, field.reassigned(), field.parameter(), field.annotations())
                    : field;
                ClassElement propertyType = new TypeScriptFieldElement(environment, new FieldMember(declaring, typed), declaringElement, element).getGenericType();
                if (!hidden || isKept(propertyType, 0)) {
                    properties.put(field.name(), new DataProperty(declaring, field, propertyType, TypeScriptStubs.javaFieldName(field), hidden));
                }
            }
        }
        return List.copyOf(properties.values());
    }

    /**
     * @param environment The types of the compilation
     * @param element A class whose objects are data
     * @return The names of the fields the class keeps to itself that the Java copy of an object keeps all the same
     */
    static Set<String> keptFields(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        Set<String> kept = new LinkedHashSet<>();
        for (DataProperty property : dataProperties(environment, element)) {
            if (property.hidden()) {
                kept.add(property.field().name());
            }
        }
        return kept;
    }

    /**
     * The fields a class whose objects are data declares that the Java copy of an object does not keep, though the
     * class may change them: a field with a private name, which nothing outside the class reads, and a field that
     * holds what cannot be copied. A field declared {@code readonly} is left out, since the class sets it itself
     * each time an object is created.
     *
     * @param environment The types of the compilation
     * @param element A class whose objects are data
     * @return The names of the fields, each with why the copy does not keep it
     */
    static Map<String, String> lostFields(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        Map<String, String> lost = new LinkedHashMap<>();
        Type declaring = element.getNativeType();
        for (Field field : declaring.fields()) {
            if (field.isStatic() || field.readonly() || TypeScriptStubs.isProperty(field)) {
                continue;
            }
            if (field.name().startsWith("#")) {
                lost.put(field.name(), "nothing outside the class reads a private name");
            } else if (!isKept(new TypeScriptFieldElement(environment, new FieldMember(declaring, field), element, element).getGenericType(), 0)) {
                lost.put(field.name(), "it holds what is neither a value nor data");
            }
        }
        return lost;
    }

    // Keeps the converter of a property or a constructor parameter in a static field of the generated type
    private void addConverter(ClassDef.ClassDefBuilder builder, ClassTypeDef owner, Map<String, ExpressionDef> converters, String name, ClassElement type) {
        if (type.isPrimitive() && !type.isArray() || converters.containsKey(name)) {
            return;
        }
        String field = CONVERTER_FIELD + converters.size();
        builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(converter(type, 0)).build());
        converters.put(name, owner.getStaticField(field, CONVERTER));
    }

    // The member of a JavaScript object, as the Java value of the declared type
    private static ExpressionDef read(ExpressionDef object, String name, ClassElement type, Map<String, ExpressionDef> converters) {
        ExpressionDef member = object.invoke("getMember", VALUE, ExpressionDef.constant(name));
        if (type.isPrimitive() && !type.isArray()) {
            // the accessor the guest languages share, where the run time has one that also answers for no value
            String accessor = GuestConversions.valueAccessor(type.getName());
            String conversion = accessor != null && NULL_SAFE_ACCESSORS.contains(accessor) ? accessor : "asDouble";
            return JS_CONVERSIONS.invokeStatic(conversion, TypeDef.primitive(type.getName()), member);
        }
        ExpressionDef converter = converters.get(name);
        if (converter == null) {
            throw new IllegalStateException("No converter was written for " + name);
        }
        // the cast names the class alone: a type variable of the class is out of scope where an object is created
        return converter.invoke("convert", TypeDef.OBJECT, member).cast(literalType(type));
    }

    // The value of a Java field, as JavaScript is given it: a value as it is, anything else copied with what it holds
    private static ExpressionDef written(ExpressionDef loop, ExpressionDef field, ClassElement type, @Nullable String plan) {
        if (plan == null && (type.isPrimitive() || SCALARS.contains(type.getName()))) {
            return field;
        }
        // Java has one map where TypeScript tells a Map from an object used as one: the declared type says which
        return plan == null ? JS_CONVERSIONS.invokeStatic("copyToJs", TypeDef.OBJECT, loop, field)
            : JS_CONVERSIONS.invokeStatic("copyToJs", TypeDef.OBJECT, loop, field, ExpressionDef.constant(plan));
    }

    // A value marked to be copied for JavaScript with what it holds, as the declared type says where it says more
    // than the value does
    private static ExpressionDef copied(ExpressionDef value, @Nullable String plan) {
        return plan == null ? JS_BEAN.invokeStatic("copied", TypeDef.OBJECT, value) : JS_BEAN.invokeStatic("copied", TypeDef.OBJECT, value, ExpressionDef.constant(plan));
    }

    private static @Nullable String copyPlan(ParameterElement parameter) {
        return parameter.getNativeType() instanceof io.micronaut.typescript.compiler.TypeScriptModel.Parameter written ? written.type().copyPlan() : null;
    }

    /**
     * How a value of JavaScript becomes a Java value of a type, as an expression the generated type evaluates once: a
     * data class by its {@code fromPolyglotValue}, a list, a set, a map or an optional by the converter of what it
     * holds, and a type the build knows nothing more of by the run time.
     */
    private ExpressionDef converter(ClassElement type, int depth) {
        if (depth > 8) {
            return runtimeConverter(type);
        }
        // which conversion a declared type gets is decided as for every guest language
        return switch (GuestConversions.kindOf(type, declared -> isDataType(declared) || isHandedOver(declared) || isEnumType(declared))) {
            case GUEST -> GuestConversions.fromPolyglotValueConverter(CONVERTER, ClassTypeDef.of(type.getName()));
            case STRING -> JS_CONVERSIONS.getStaticField("STRING", CONVERTER);
            case BOXED -> switch (type.getName()) {
                case "java.lang.Integer" -> JS_CONVERSIONS.getStaticField("INTEGER", CONVERTER);
                case "java.lang.Long" -> JS_CONVERSIONS.getStaticField("LONG", CONVERTER);
                case "java.lang.Double" -> JS_CONVERSIONS.getStaticField("DOUBLE", CONVERTER);
                case "java.lang.Boolean" -> JS_CONVERSIONS.getStaticField("BOOLEAN", CONVERTER);
                default -> runtimeConverter(type);
            };
            case LIST -> JS_CONVERSIONS.invokeStatic("listOf", CONVERTER, argumentConverter(type, 0, depth));
            case SET -> JS_CONVERSIONS.invokeStatic("setOf", CONVERTER, argumentConverter(type, 0, depth));
            case OPTIONAL -> JS_CONVERSIONS.invokeStatic("optionalOf", CONVERTER, argumentConverter(type, 0, depth));
            case MAP -> JS_CONVERSIONS.invokeStatic("mapOf", CONVERTER, argumentConverter(type, 0, depth), argumentConverter(type, 1, depth));
            // a Java collection that is no list is copied as one
            default -> isJavaType(type) && (type.getName().equals("java.util.Collection") || type.getName().equals("java.lang.Iterable"))
                ? JS_CONVERSIONS.invokeStatic("listOf", CONVERTER, argumentConverter(type, 0, depth))
                : runtimeConverter(type);
        };
    }

    private static boolean isDataType(ClassElement type) {
        return type instanceof TypeScriptClassElement declared && declared.isData();
    }

    // an enum of TypeScript, whose constant is found by the value JavaScript has for the member
    private static boolean isEnumType(ClassElement type) {
        return type instanceof TypeScriptClassElement declared && type.getArrayDimensions() == 0
            && declared.getNativeType().isEnum();
    }

    /**
     * Whether an object of a class that JavaScript created reaches Java as an object of the generated type that
     * stands for it: a class that is not data, which would be copied. A test is created by JUnit alone. An object of
     * a class that extends a Java class has its Java object from the moment it is created, by whoever creates it.
     */
    private boolean isHandedOver(ClassElement type) {
        // an interface the configuration is bound to is implemented by the framework, and no JavaScript object of it exists
        return type instanceof TypeScriptClassElement declared && type.getArrayDimensions() == 0 && declared.getNativeType().isClass() && !declared.isData()
            && !environment.isTest(declared.getNativeType()) && !environment.isConfigurationInterface(declared.getNativeType());
    }

    /**
     * The bean that tells the run time how an object of a class that is not data becomes the Java type of the class
     * where TypeScript hands it to a Java method: by the {@code fromPolyglotValue} of that type, which gives the
     * Java object that stands for that one JavaScript object. It serves a Java method that declares the type, one of
     * the interfaces the class implements, a Java class it extends, or no more than {@code Object}.
     */
    private ClassDef objectMappingType(TypeScriptClassElement element) {
        ClassTypeDef type = ClassTypeDef.of(element.getName());
        Type declared = element.getNativeType();
        boolean adopts = element.javaBase() != null && !element.isAbstract();
        ClassDef.ClassDefBuilder mapping = GuestConversions.targetTypeMapping(element.getName() + "TargetTypeMapping", adopts ? JS_JAVA_BASE_MAPPING : JS_CLASS_MAPPING, type);
        if (adopts) {
            // how TypeScript creates an object of the class with new: the Java object is created for it
            mapping.addMethod(MethodDef.builder("isClass").addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of("type", VALUE)).returns(TypeDef.Primitive.BOOLEAN)
                .build((aThis, parameters) -> JS_CONVERSIONS.invokeStatic("isClass", TypeDef.Primitive.BOOLEAN, parameters.get(0),
                    ExpressionDef.constant(environment.modulePath(element.getName())), ExpressionDef.constant(declared.exportName())).returning()));
            mapping.addMethod(MethodDef.builder("adopt").addModifiers(Modifier.PUBLIC)
                .addParameter(ParameterDef.of("object", VALUE)).addParameter(ParameterDef.of("arguments", VALUE)).returns(type)
                .build((aThis, parameters) -> type.invokeStatic(ADOPT, type, parameters.get(0), parameters.get(1)).returning()));
        }
        mapping.addMethod(MethodDef.builder("isInstance").addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of("value", VALUE)).returns(TypeDef.Primitive.BOOLEAN)
            .build((aThis, parameters) -> JS_CONVERSIONS.invokeStatic("isInstance", TypeDef.Primitive.BOOLEAN, parameters.get(0),
                ExpressionDef.constant(environment.modulePath(element.getName())),
                ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName())).returning()));
        Map<String, ClassElement> assignable = new LinkedHashMap<>();
        for (ClassElement current = element; current != null; current = current.getSuperType().orElse(null)) {
            collectInterfaces(current, assignable);
            if (current != element && !(current instanceof TypeScriptClassElement) && !current.getName().equals(Object.class.getName())) {
                // a Java class it extends: the object is handed over as its Java object where Java takes that class,
                // as when a method returns this as the Java class (BL121)
                assignable.putIfAbsent(current.getName(), current);
            }
        }
        if (!assignable.isEmpty()) {
            List<ExpressionDef> literals = new ArrayList<>();
            assignable.values().forEach(target -> literals.add(classLiteral(target)));
            mapping.addMethod(MethodDef.builder("assignableTargetTypes").addModifiers(Modifier.PUBLIC).returns(CLASS.array())
                .build((aThis, parameters) -> CLASS.array().instantiate(literals).returning()));
        }
        TypeScriptLaterSubclasses.declare(mapping, declared, environment);
        return mapping.build();
    }

    private static void collectInterfaces(ClassElement type, Map<String, ClassElement> interfaces) {
        for (ClassElement implemented : type.getInterfaces()) {
            if (!implemented.getName().equals(TypeScriptClassElement.JS_BEAN_HOLDER) && interfaces.putIfAbsent(implemented.getName(), implemented) == null) {
                collectInterfaces(implemented, interfaces);
            }
        }
    }

    // Gives the Java object that stands for a JavaScript object of the class: the bean whose object it is, what Java
    // was handed for it before, or a new object of the generated type that calls this one JavaScript object
    private MethodDef fromJavaScriptObject(TypeScriptClassElement element) {
        ClassTypeDef thisType = ClassTypeDef.of(element.getName());
        Type declared = element.getNativeType();
        // A class its module keeps to itself cannot be asked whether an object is one of its own. An object a method
        // declares to be of the class is taken to be one, which the compiler has checked.
        // An object of a class that extends a Java class is never without its Java object, so none is created here.
        boolean created = declared.kind() != io.micronaut.typescript.compiler.TypeScriptModel.TypeKind.ABSTRACT_CLASS && element.javaBase() == null;
        return MethodDef.builder(FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC).addParameter(ParameterDef.of("value", VALUE)).returns(thisType)
            .buildStatic(parameters -> {
                ExpressionDef value = parameters.get(0);
                List<StatementDef> statements = new ArrayList<>();
                statements.add(JS_CONVERSIONS.invokeStatic("isNull", TypeDef.Primitive.BOOLEAN, value).isTrue().doIf(ExpressionDef.nullValue().returning()));
                statements.add(JS_CONVERSIONS.invokeStatic("javaObject", TypeDef.OBJECT, value, new ExpressionDef.Constant(CLASS, thisType))
                    .newLocal("known", known -> known.isNonNull().doIf(known.cast(thisType).returning())));
                for (TypeScriptClassElement subclass : dataSubclasses(declared)) {
                    Type extending = subclass.getNativeType();
                    if (!isHandedOver(subclass) || extending.exportName() == null) {
                        continue;
                    }
                    ClassTypeDef subclassType = ClassTypeDef.of(subclass.getName());
                    statements.add(JS_CONVERSIONS.invokeStatic("isInstance", TypeDef.Primitive.BOOLEAN, value,
                            ExpressionDef.constant(environment.modulePath(subclass.getName())), ExpressionDef.constant(extending.exportName()))
                        .isTrue().doIf(subclassType.invokeStatic(FROM_POLYGLOT_VALUE, subclassType, value).returning()));
                }
                statements.add(TypeScriptLaterSubclasses.asked(value, thisType));
                if (created) {
                    statements.add(thisType.instantiate(MARKER.getStaticField("BY_SUBCLASS", MARKER)).newLocal("standsFor", standsFor -> StatementDef.multi(
                        standsFor.field(BEAN, JS_BEAN).assign(JS_BEAN.invokeStatic("ofObject", JS_BEAN, value,
                            ExpressionDef.constant(environment.modulePath(element.getName())),
                            ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName()), standsFor)),
                        standsFor.returning())));
                } else {
                    // a class that cannot be created, or that its module keeps to itself: as the engine converts it
                    statements.add(JS_CONVERSIONS.invokeStatic("asType", TypeDef.OBJECT, value, new ExpressionDef.Constant(CLASS, thisType)).cast(thisType).returning());
                }
                return StatementDef.multi(statements);
            });
    }

    private static boolean isJavaType(ClassElement type) {
        return !(type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray());
    }

    // The converter of a type argument by its position, or of any value where the type is named without it
    private ExpressionDef argumentConverter(ClassElement type, int index, int depth) {
        List<ClassElement> arguments = new ArrayList<>(type.getTypeArguments().values());
        return index < arguments.size() ? converter(arguments.get(index), depth + 1) : JS_CONVERSIONS.getStaticField("ANY", CONVERTER);
    }

    // A type the build has no conversion of its own for is left to the run time: any value for Object, and
    // otherwise the type by its class
    private static ExpressionDef runtimeConverter(ClassElement type) {
        return literalType(type) instanceof ClassTypeDef literal && literal.getName().equals(Object.class.getName())
            ? JS_CONVERSIONS.getStaticField("ANY", CONVERTER)
            : JS_CONVERSIONS.invokeStatic("of", CONVERTER, classLiteral(type));
    }

    // Calls the constructor of the Java class, or the constructor of the generated type of the class in between that
    // hands the arguments on to it
    private static StatementDef javaSuperCall(io.micronaut.sourcegen.model.VariableDef.Super superRef, boolean stubSuperclass, List<TypeDef> types,
                                              List<? extends ExpressionDef> arguments) {
        if (!stubSuperclass) {
            return superRef.invokeSuperConstructor(types, arguments.toArray(ExpressionDef[]::new));
        }
        List<TypeDef> withMarker = new ArrayList<>();
        withMarker.add(MARKER);
        withMarker.addAll(types);
        List<ExpressionDef> values = new ArrayList<>();
        values.add(MARKER.getStaticField("BY_SUBCLASS", MARKER));
        values.addAll(arguments);
        return superRef.invokeSuperConstructor(withMarker, values.toArray(ExpressionDef[]::new));
    }

    // What super() of the TypeScript constructor passes, as the Java constructor takes it: a parameter of the
    // constructor, as the number Java asks for where both are numbers, or a literal
    private static List<ExpressionDef> javaArguments(List<SuperArgument> passed, List<ClassElement> types, ParameterElement[] own, List<? extends ExpressionDef> parameters) {
        List<ExpressionDef> arguments = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            ClassElement target = types.get(i);
            SuperArgument argument = i < passed.size() ? passed.get(i) : new SuperArgument(SuperArgument.Kind.NULL, "undefined");
            String primitive = PRIMITIVES.getOrDefault(target.getName(), target.getName());
            boolean number = JavaSuperConstructor.isNumber(target) && !target.getName().equals("java.lang.Number");
            arguments.add(switch (argument.kind()) {
                case STRING -> ExpressionDef.constant(argument.text());
                case BOOLEAN -> ExpressionDef.constant(Boolean.parseBoolean(argument.text()));
                case NUMBER -> number ? ExpressionDef.constant(numberOf(argument.text())).cast(TypeDef.primitive(primitive)) : ExpressionDef.constant(numberOf(argument.text()));
                case PARAMETER -> {
                    ExpressionDef handedOn = ExpressionDef.nullValue();
                    for (int index = 0; index < own.length && index < parameters.size(); index++) {
                        if (own[index].getName().equals(argument.text())) {
                            ClassElement given = own[index].getType();
                            handedOn = number && given.isPrimitive() && !given.getName().equals(primitive) ? parameters.get(index).cast(TypeDef.primitive(primitive)) : parameters.get(index);
                        }
                    }
                    yield handedOn;
                }
                default -> target.isPrimitive() && target.getArrayDimensions() == 0
                    ? target.getName().equals("boolean") ? ExpressionDef.constant(false) : ExpressionDef.constant(0).cast(TypeDef.primitive(target.getName()))
                    : ExpressionDef.nullValue();
            });
        }
        return arguments;
    }

    private static double numberOf(String literal) {
        String digits = literal.replace("_", "");
        try {
            return digits.startsWith("0x") || digits.startsWith("0X") ? Long.decode(digits) : Double.parseDouble(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static StatementDef superCall(io.micronaut.sourcegen.model.VariableDef.Super superRef, boolean stubSuperclass) {
        if (!stubSuperclass) {
            return StatementDef.multi(List.of());
        }
        return superRef.invokeSuperConstructor(List.of(MARKER), MARKER.getStaticField("BY_SUBCLASS", MARKER));
    }

    // The constructor of a test passes the run time to the constructor of the test it extends, and nothing else:
    // the JavaScript object is created by the class of the test that runs, with the dependencies it was given
    private static StatementDef testSuperCall(io.micronaut.sourcegen.model.VariableDef.Super superRef, MethodElement constructor, ExpressionDef runtime) {
        List<TypeDef> types = new ArrayList<>();
        List<ExpressionDef> values = new ArrayList<>();
        ParameterElement[] parameters = constructor.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            ClassElement type = parameters[i].getType();
            types.add(JavaSignatures.sourceSignatureType(type));
            if (i == parameters.length - 1) {
                values.add(runtime);
            } else if (!type.isPrimitive()) {
                values.add(ExpressionDef.nullValue());
            } else {
                values.add(switch (type.getName()) {
                    case "boolean" -> ExpressionDef.constant(false);
                    case "long" -> ExpressionDef.constant(0L);
                    case "float" -> ExpressionDef.constant(0f);
                    case "double" -> ExpressionDef.constant(0d);
                    default -> ExpressionDef.constant(0);
                });
            }
        }
        return superRef.invokeSuperConstructor(types, values);
    }

    /** The body of a method: the call of the method of the same name on the JavaScript object of the loop. */
    private static StatementDef call(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, @Nullable ExpressionDef described) {
        return call(method, bean, parameters, described, false);
    }

    private static StatementDef call(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, @Nullable ExpressionDef described, boolean ofFactory) {
        MethodElement implemented = method instanceof TypeScriptMethodElement written ? written.javaMethod() : null;
        boolean typeVariables = !method.getDeclaredTypeVariables().isEmpty() || implemented != null && !implemented.getDeclaredTypeVariables().isEmpty();
        return call(jsName(method), method.getGenericReturnType(), typeVariables, arguments(method, given(method, parameters)), bean, described, ofFactory);
    }

    // What a method is called by on the JavaScript object. A property that TypeScript writes as an accessor is a
    // method to Java, and is read or written there: the run time knows such a call by how JavaScript names the
    // function of an accessor.
    private static String jsName(MethodElement method) {
        if (method.getNativeType() instanceof Method declared && declared.property() != null) {
            return (declared.returnType().name().equals("void") && declared.parameters().size() == 1 ? "set " : "get ") + declared.property();
        }
        return method.getName();
    }

    private static StatementDef call(String method, ClassElement returnType, boolean typeVariables, ExpressionDef arguments, ExpressionDef bean, @Nullable ExpressionDef described) {
        return call(method, returnType, typeVariables, arguments, bean, described, false);
    }

    private static StatementDef call(String method, ClassElement returnType, boolean typeVariables, ExpressionDef arguments, ExpressionDef bean, @Nullable ExpressionDef described,
                                     boolean ofFactory) {
        ExpressionDef name = ExpressionDef.constant(method);
        TypeDef declared = JavaSignatures.sourceSignatureType(returnType);
        if (returnType.isVoid()) {
            return bean.invoke("callVoid", TypeDef.VOID, name, arguments);
        }
        // a type variable of the method is written by its name: a cast is rendered without the method in scope
        TypeDef cast = typeVariables ? JavaSignatures.typeVariableReferencesAsClassNames(declared) : declared;
        String returnName = returnType.getName();
        // a promise or a publisher of a type variable is asked for as one of objects, which is what the declared type says
        boolean untypedItems = described != null || itemType(returnType) instanceof GenericPlaceholderElement;
        if (returnName.equals(COMPLETION_STAGE) || returnName.equals(COMPLETABLE_FUTURE)) {
            // a promise: the caller is handed a stage and never waits
            return bean.invoke("callAsync", untypedItems ? TypeDef.OBJECT : declared, name, described != null ? described : classLiteral(itemType(returnType)), arguments).cast(cast).returning();
        }
        if (returnName.equals(PUBLISHER)) {
            // an async generator: it starts when Java subscribes
            return bean.invoke("callPublisher", untypedItems ? TypeDef.OBJECT : declared, name, described != null ? described : classLiteral(itemType(returnType)), arguments).cast(cast).returning();
        }
        // A converter kept without its type argument returns an object, which is what the declared type says it is.
        // So does a call for a type variable, which is asked for as an object.
        boolean untyped = described != null || returnType instanceof GenericPlaceholderElement;
        ExpressionDef result = bean.invoke("call", untyped ? TypeDef.OBJECT : declared, name, described != null ? described : classLiteral(returnType), arguments);
        if (ofFactory) {
            // what a factory makes is a bean, which has an object on every loop: each has the method make its own
            result = JS_BEAN.invokeStatic("produced", TypeDef.OBJECT, result, bean, name, arguments);
        }
        return result.cast(cast).returning();
    }

    // Whether a method is marked to run on every event loop. It has nothing to return then: each loop would give its
    // own answer. The decorator is read from the model, since the annotations of an element cannot be read yet.
    private boolean isEveryLoop(MethodElement method) {
        if (!(method.getNativeType() instanceof io.micronaut.typescript.compiler.TypeScriptModel.Method declared)
            || declared.annotations().stream().noneMatch(annotation -> annotation.name().equals(EVERY_LOOP))) {
            return false;
        }
        ClassElement returnType = method.getReturnType();
        String returnName = returnType.getName();
        boolean stage = returnName.equals(COMPLETION_STAGE) || returnName.equals(COMPLETABLE_FUTURE);
        if (returnType.isVoid() || stage && itemType(returnType).getName().equals(Void.class.getName())) {
            return true;
        }
        environment.java().fail("The method [" + method.getName() + "] of [" + method.getDeclaringType().getName()
            + "] runs on every event loop, so it has no one value to return: declare it to return void or Promise<void>", null);
        return false;
    }

    /**
     * Whether Micronaut calls the method before it destroys the bean, and the method returns nothing or a promise of
     * nothing. A bean has an object on every event loop, so each of them is told, and not the one a single call
     * would reach.
     */
    private boolean isBeforeDestruction(MethodElement method) {
        if (!(method.getNativeType() instanceof io.micronaut.typescript.compiler.TypeScriptModel.Method declared)
            || !environment.isBeforeDestruction(method.getDeclaringType().getName(), declared)) {
            return false;
        }
        ClassElement returnType = method.getReturnType();
        String returnName = returnType.getName();
        boolean stage = returnName.equals(COMPLETION_STAGE) || returnName.equals(COMPLETABLE_FUTURE);
        return returnType.isVoid() || stage && itemType(returnType).getName().equals(Void.class.getName());
    }

    /** The body of a method that runs on every event loop, or on every object the loops have. */
    private static StatementDef callOnEveryLoop(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, String every) {
        ExpressionDef name = ExpressionDef.constant(method.getName());
        ExpressionDef arguments = arguments(method, given(method, parameters));
        if (method.getReturnType().isVoid()) {
            return bean.invoke("callOnEvery" + every, TypeDef.VOID, name, arguments);
        }
        TypeDef declared = JavaSignatures.sourceSignatureType(method.getReturnType());
        return bean.invoke("callOnEvery" + every + "Async", declared, name, arguments).cast(declared).returning();
    }

    // What a call gives the run time to convert: the value itself, or what a promise or a publisher delivers
    private static ClassElement resultType(ClassElement returnType) {
        String name = returnType.getName();
        return name.equals(COMPLETION_STAGE) || name.equals(COMPLETABLE_FUTURE) || name.equals(PUBLISHER) ? itemType(returnType) : returnType;
    }

    private static ExpressionDef arguments(MethodElement method, List<ExpressionDef> given) {
        ExpressionDef arguments = OBJECT_ARRAY.instantiate(given);
        return TypeScriptMethodElement.hasRest(method) && given.size() == method.getParameters().length ? JS_BEAN.invokeStatic("spread", OBJECT_ARRAY, arguments) : arguments;
    }

    // The arguments as JavaScript is given them. An object that is data is copied by the run time wherever it is an
    // argument itself; a list, a map or an optional that holds data is marked, so that it is copied with what it holds
    // The types of parameters as Java tells one method from another by them
    private static List<String> erased(List<ClassElement> types) {
        return types.stream().map(type -> type.getName() + type.getArrayDimensions()).toList();
    }

    private static List<ExpressionDef> given(MethodElement method, List<? extends ExpressionDef> parameters) {
        ParameterElement[] declared = method.getParameters();
        List<ClassElement> types = new ArrayList<>(parameters.size());
        for (int i = 0; i < parameters.size(); i++) {
            types.add(declared[i].getGenericType());
        }
        List<ExpressionDef> given = given(types, parameters);
        for (int i = 0; i < parameters.size(); i++) {
            if (i == declared.length - 1 && TypeScriptMethodElement.hasRest(method)) {
                // each of what it takes is an argument itself, which the run time copies where it is data
                given.set(i, parameters.get(i));
                continue;
            }
            String plan = copyPlan(declared[i]);
            if (plan != null) {
                given.set(i, copied(parameters.get(i), plan));
            }
        }
        return given;
    }

    private static List<ExpressionDef> given(List<ClassElement> types, List<? extends ExpressionDef> parameters) {
        List<ExpressionDef> given = new ArrayList<>(parameters.size());
        for (int i = 0; i < parameters.size(); i++) {
            ClassElement type = types.get(i);
            boolean holdsData = !(type instanceof TypeScriptClassElement) && mentionsData(type, 0);
            // a Java exception that is declared is the exception, also where it stands for an error of JavaScript
            boolean thrown = !(type instanceof TypeScriptClassElement) && !type.isPrimitive() && type.isAssignable(Throwable.class);
            given.add(holdsData ? JS_BEAN.invokeStatic("copied", TypeDef.OBJECT, parameters.get(i))
                : thrown ? JS_BEAN.invokeStatic("asJava", TypeDef.OBJECT, parameters.get(i)) : parameters.get(i));
        }
        return given;
    }

    // Whether a value of the type is copied as it leaves the loop: anything but a value Java has a type of its own for
    private static boolean isCopied(ClassElement type) {
        return !(type.isPrimitive() || type instanceof GenericPlaceholderElement || SCALARS.contains(type.getName()));
    }

    // Whether a value of the type is, or holds, what JavaScript has an object of its own for: data, which is copied,
    // and an object of a class or an interface of the application, which stands for a JavaScript object
    private static boolean mentionsData(ClassElement type, int depth) {
        if (type instanceof TypeScriptClassElement declared) {
            // a constant of an enum is the value of the member there, so what holds one is copied as well
            return declared.isData() || depth > 0;
        }
        if (depth > 8 || type instanceof GenericPlaceholderElement || type.isPrimitive()) {
            return false;
        }
        for (ClassElement argument : type.getTypeArguments().values()) {
            if (mentionsData(argument, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private static ClassElement itemType(ClassElement generic) {
        return generic.getFirstTypeArgument().orElseGet(() -> ClassElement.of(Object.class));
    }

    private static ExpressionDef classLiteral(ClassElement type) {
        return new ExpressionDef.Constant(CLASS, literalType(type));
    }

    // The raw type a class literal names. It is taken from the name alone: the annotations of a TypeScript type cannot
    // be read while the Java types are still being written.
    private static TypeDef literalType(ClassElement type) {
        if (type.isArray()) {
            return literalType(type.fromArray()).array();
        }
        if (type.isPrimitive()) {
            return TypeDef.primitive(type.getName());
        }
        if (type instanceof GenericPlaceholderElement placeholder) {
            return literalType(JavaSignatures.resolvedOrFirstBound(placeholder));
        }
        return ClassTypeDef.of(JavaSignatures.javaTypeName(type));
    }

    /**
     * The methods of a Java type that are given data or return it, with the type arguments the type is named with:
     * a parameter or a result that is an object of a data class, or holds one.
     */
    private static List<MethodElement> dataMethods(ClassElement type) {
        if (type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray()) {
            return List.of();
        }
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (!method.isPublic()) {
                continue;
            }
            boolean data = mentionsData(method.getGenericReturnType(), 0);
            for (ParameterElement parameter : method.getParameters()) {
                data |= mentionsData(parameter.getGenericType(), 0);
            }
            if (data) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static List<MethodElement> declaredMethods(TypeScriptClassElement element) {
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            // a name Java reserves cannot be declared; such a method is reached through the TypeScript object only
            if (!SourceVersion.isKeyword(method.getName())) {
                methods.add(method);
            }
        }
        return methods;
    }

    private MethodDef.MethodDefBuilder signature(MethodElement method, Modifier... modifiers) {
        MethodDef.MethodDefBuilder definition = MethodDef.builder(method.getName()).addModifiers(modifiers)
            .returns(JavaSignatures.sourceSignatureType(method.getGenericReturnType()));
        // a method that implements a Java method has the types of that one, and so its type variables
        JavaMethod implemented = method instanceof TypeScriptMethodElement written ? written.javaBinding() : null;
        if (implemented != null) {
            typeVariables(implemented).forEach(definition::addTypeVariable);
            addThrown(definition, implemented.method());
        } else {
            JavaSignatures.addMethodTypeVariables(method, definition);
            // what its documentation comment says it throws (BL82); one that implements a Java method may declare
            // no more than that method, which it declares already
            addThrown(definition, method);
        }
        addParameters(definition, method);
        return definition;
    }

    // The type variables of a Java method as the class has it: a variable bounded by a type variable of the declaring
    // type, as in <S extends E>, is bounded by what the class says that one stands for
    private static List<TypeDef.TypeVariable> typeVariables(JavaMethod implemented) {
        Map<String, ClassElement> bounds = new LinkedHashMap<>();
        for (GenericPlaceholderElement variable : implemented.method().getDeclaredTypeVariables()) {
            for (ClassElement bound : variable.getBounds()) {
                ClassElement replaced = implemented.bound(bound);
                if (replaced != bound) {
                    bounds.put(variable.getVariableName(), replaced);
                    break;
                }
            }
        }
        return JavaSignatures.methodTypeVariables(implemented.method(), implemented.typeArguments(), bounds);
    }

    // The signature of a Java method as the class has it, for the method of the generated type that implements it
    private static MethodDef.MethodDefBuilder javaSignature(JavaMethod implemented) {
        MethodElement method = implemented.method();
        MethodDef.MethodDefBuilder definition = MethodDef.builder(method.getName()).addModifiers(Modifier.PUBLIC)
            .returns(JavaSignatures.sourceSignatureType(implemented.bound(method.getGenericReturnType())));
        typeVariables(implemented).forEach(definition::addTypeVariable);
        addThrown(definition, method);
        for (ParameterElement parameter : method.getParameters()) {
            String name = parameter.getName();
            definition.addParameter(SourceVersion.isKeyword(name) ? name + "_" : name, JavaSignatures.sourceSignatureType(implemented.bound(parameter.getGenericType())));
        }
        return definition;
    }

    // A method that implements a Java method declares the checked exceptions that one declares. TypeScript has no
    // checked exceptions: what a Java method throws into it goes on to the caller as itself, who can then catch it
    // by its type where it holds the generated type and not the Java interface.
    private static void addThrown(MethodDef.MethodDefBuilder definition, MethodElement javaMethod) {
        for (ClassElement thrown : javaMethod.getThrownTypes()) {
            if (!(thrown instanceof GenericPlaceholderElement) && !thrown.isAssignable(RuntimeException.class) && !thrown.isAssignable(Error.class)) {
                definition.addThrows(ClassTypeDef.of(thrown.getName()));
            }
        }
    }

    private void addParameters(MethodDef.MethodDefBuilder definition, MethodElement method) {
        for (ParameterElement parameter : method.getParameters()) {
            String name = parameter.getName();
            definition.addParameter(SourceVersion.isKeyword(name) ? name + "_" : name, JavaSignatures.sourceSignatureType(parameter.getGenericType()));
        }
    }

    private static TypeDef.TypeVariable typeVariable(GenericPlaceholderElement placeholder) {
        List<TypeDef> bounds = new ArrayList<>();
        for (ClassElement bound : placeholder.getBounds()) {
            if (!JavaSignatures.isObjectType(bound)) {
                // a bound is written where the variables it names are not all in scope yet
                bounds.add(JavaSignatures.typeVariableReferencesAsClassNames(JavaSignatures.sourceSignatureType(bound, true, Map.of())));
            }
        }
        return TypeDef.variable(placeholder.getVariableName(), bounds);
    }

    /**
     * One blocking method of a Java object a constructor is given.
     *
     * @param number The number the generated type knows the method by
     * @param field The field of the generated type that keeps the Java object
     * @param fieldType The type of the field
     * @param method The method
     * @param direct Whether the method runs on the event loop, because it does not block and is only called through
     *     the generated type for the data it is given or returns
     * @param view The number of the view TypeScript is given of what the method returns, or -1 where it is handed
     *     the value
     * @param single Whether the method returns a publisher that is marked as giving one result
     */
    private record BlockingCall(int number, String field, TypeDef fieldType, MethodElement method, boolean direct, int view, boolean single) {
    }

    /**
     * A type that a method of a Java object returns, whose objects hand out data in turn.
     *
     * @param signature The type with its type arguments, which tells it from the same type with others
     * @param calls The methods of the type that TypeScript calls through a view of the object
     */
    private record ResultView(String signature, List<BlockingCall> calls) {
    }

    /**
     * A field of a bean that Micronaut injects.
     *
     * @param declaring The class that declares it
     * @param name Its name in TypeScript
     * @param javaName The name of the Java field Micronaut sets
     * @param type Its type
     * @param plan How its value is copied for JavaScript where the declared type says more than the value, or null
     */
    private record InjectedField(Type declaring, String name, String javaName, ClassElement type, @Nullable String plan) {
    }

    /**
     * What the Java copy of an object of a data class keeps: a property, or a field the class keeps to itself.
     *
     * @param owner The class that declares it
     * @param field The field
     * @param type Its type
     * @param javaName The name of the Java field that keeps it
     * @param hidden Whether the class keeps it to itself: the copy keeps the value, and Java neither reads nor
     *     writes it
     */
    private record DataProperty(Type owner, Field field, ClassElement type, String javaName, boolean hidden) {
    }
}
