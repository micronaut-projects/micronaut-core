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
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import io.micronaut.typescript.processing.TypeScriptFieldElement.FieldMember;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Generates Java stub classes for non-data TypeScript classes and beans: constructors, injected fields,
 * {@code blockingCall}, {@code providedCall}, {@code blockingView}, and instance/static method dispatchers.
 */
@Internal
final class TypeScriptClassStubs {

    private static final ClassTypeDef JS_INJECTED_FIELDS = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsInjectedFields");
    private static final ClassTypeDef JS_BEAN_HOLDER = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsBeanHolder");
    private static final ClassTypeDef JS_EVENT_LOOP_GROUP = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsEventLoopGroup");
    private static final String CONVERTER_FIELD = "micronautConverter";
    private static final String EVERY_LOOP = TypeScriptStubGenerator.RUNTIME_PACKAGE + "EveryLoop";
    private static final String ONE_OBJECT = TypeScriptStubGenerator.RUNTIME_PACKAGE + "OneObject";
    private static final String REQUEST_SCOPE = "io.micronaut.runtime.http.scope.RequestScope";
    private static final String REQUEST_AWARE = "io.micronaut.runtime.http.scope.RequestAware";
    private static final ClassTypeDef JS_BLOCKING_CALLS = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsBlockingCalls");
    private static final String BLOCKING_FIELD = "micronautBlocking";
    private static final String ARGUMENT_FIELD = "micronautArgument";
    private static final ClassTypeDef JS_PROVIDED_CALLS = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsProvidedCalls");
    private static final TypeDef ARGUMENT_LIST = TypeDef.parameterized(List.class, TypeDef.wildcard());

    private final TypeScriptProcessingEnvironment environment;
    private final TypeScriptAnnotationStubs annotations;
    private final TypeScriptStubConversions conversions;
    private final TypeScriptMappingStubs mappings;
    private final Predicate<ClassElement> handedOver;
    private final Consumer<Collection<String>> viewed;

    TypeScriptClassStubs(TypeScriptProcessingEnvironment environment, TypeScriptAnnotationStubs annotations, TypeScriptStubConversions conversions,
                         TypeScriptMappingStubs mappings, Predicate<ClassElement> handedOver, Consumer<Collection<String>> viewed) {
        this.environment = environment;
        this.annotations = annotations;
        this.conversions = conversions;
        this.mappings = mappings;
        this.handedOver = handedOver;
        this.viewed = viewed;
    }

    ClassDef classType(TypeScriptClassElement element) {
        ClassDef.ClassDefBuilder builder = ClassDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        if (element.isAbstract()) {
            builder.addModifiers(Modifier.ABSTRACT);
        }
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(TypeScriptStubCalls.typeVariable(placeholder));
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
        // What a framework reads by reflection has the annotations of the source (@AllowsReflection)
        boolean reflected = declared != null && environment.isReflectedClass(declared);
        if (declared != null && (test || reflected)) {
            // The annotations that make the class a bean are among them. Its bean definition is the one written for
            // the TypeScript class, so the Java processor is told to leave this class alone.
            builder.addAnnotation(AnnotationDef.builder(ClassTypeDef.of(TypeScriptAnnotationStubs.VETOED)).build());
        }
        if (declared != null && test) {
            addTestAnnotations(builder, element, declared, reflected);
        }
        if (declared != null && reflected) {
            annotations.reflected(declared.annotations(), ElementType.TYPE).forEach(builder::addAnnotation);
        }
        // A subclass passes the marker constructor on, so that only the constructor Micronaut calls creates the object
        boolean stubSuperclass = !element.holdsJavaScriptObject();
        if (!stubSuperclass) {
            // the first class of a chain holds the JavaScript objects, of whichever class of the chain was created
            builder.addSuperinterface(JS_BEAN_HOLDER);
            builder.addField(FieldDef.builder(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).addModifiers(Modifier.PROTECTED).build());
            builder.addMethod(MethodDef.builder(TypeScriptStubGenerator.BEAN).addModifiers(Modifier.PUBLIC).returns(TypeScriptStubGenerator.JS_BEAN)
                .build((aThis, parameters) -> aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).returning()));
        }
        String modulePath = environment.modulePath(element.getName());
        // a class the module keeps to itself is asked for by its name, which the runtime refuses with a message
        String exportName = declared != null && declared.exportName() != null ? declared.exportName() : element.getSimpleName();
        // the class a test extends, if that is a test too: it has the one constructor JUnit takes a test to have
        MethodElement testSuperConstructor = test && stubSuperclass && superType.orElse(null) instanceof TypeScriptClassElement extended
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
            JavaMethod bound = new JavaMethod(environment, javaSuper, TypeScriptClassElement.typeArguments(extendedJava, javaSuper));
            for (ParameterElement parameter : javaSuper.getParameters()) {
                ClassElement type = bound.bound(parameter.getGenericType());
                javaParameterTypes.add(type);
                javaParameterDefs.add(JavaSignatures.sourceSignatureType(type));
            }
        }
        if (!test) {
            MethodDef.MethodDefBuilder marker = MethodDef.constructor().addModifiers(Modifier.PROTECTED).addParameter("internal", TypeScriptStubGenerator.MARKER);
            for (int i = 0; i < javaParameterDefs.size(); i++) {
                marker.addParameter("javaArgument" + i, javaParameterDefs.get(i));
            }
            builder.addMethod(marker.build((aThis, parameters) -> {
                if (javaParameterDefs.isEmpty()) {
                    return TypeScriptStubCalls.superCall(aThis.superRef(), stubSuperclass);
                }
                List<ExpressionDef> handedOn = new ArrayList<>(parameters);
                return TypeScriptJavaBaseStubs.javaSuperCall(aThis.superRef(), stubSuperclass, javaParameterDefs, handedOn.subList(1, handedOn.size()));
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
            TypeScriptJavaBaseStubs.addBridges(builder, element, javaBase, javaMethods, arities);
        }
        // the methods of the class, and of the classes it extends, that are left to the framework to implement
        Set<String> provided = new LinkedHashSet<>();
        // Those of them that are given data, or a list or a map, or that have a rest parameter. The engine would hand the implementation a view of
        // a JavaScript array or map, which is good on the event loop alone; the generated type calls these itself,
        // with each argument copied to Java as its type says.
        Map<String, MethodElement> converted = new LinkedHashMap<>();
        collectProvidedMethods(element, javaMethods, provided, converted);
        List<ExpressionDef> resultPlans = resultPlans(element);
        // The blocking methods of the Java objects the class is given, numbered across the class
        List<TypeScriptResultViews.BlockingCall> blockingCalls = new ArrayList<>();
        // and the types those methods return whose objects hand out data in turn, each with its methods
        List<TypeScriptResultViews.ResultView> resultViews = new ArrayList<>();
        // and the blocking methods of Java that the framework implements for the class itself
        List<TypeScriptResultViews.BlockingCall> providedBlocking = TypeScriptResultViews.providedCalls(JavaTypeNames.of(element.getName()), element, provided, blockingCalls, resultViews);
        Map<String, TypeScriptResultViews.DeclaredResult> declaredResults = test ? Map.of()
            : TypeScriptResultViews.declaredResults(element, provided, blockingCalls, resultViews);
        // The fields Micronaut injects, of the class and of the classes it extends. The Java type has a field for each
        // that it declares, which Micronaut sets as it sets the field of a Java class. The JavaScript object of an
        // event loop is assigned what the fields hold when the loop creates it.
        List<InjectedField> injectedFields = injectedFields(element);
        addInjectedFields(builder, element, injectedFields, blockingCalls, resultViews);
        List<MethodElement> declaredMethods = TypeScriptStubGenerator.declaredMethods(element);
        // the views of the Java objects that the methods are called with, by the position of the parameter
        Map<MethodElement, Map<Integer, Integer>> parameterViews = parameterViews(declaredMethods, blockingCalls, resultViews);
        // a constructor of an overload signature has the first parameters of the one of the body, and their fields
        Set<String> blockingFields = new HashSet<>();
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            TypeScriptStubCalls.addParameters(definition, constructor, reflected, annotations);
            ParameterElement[] constructorParameters = constructor.getParameters();
            // the constructor of a test takes the run time last, which the TypeScript constructor is not given
            int injected = test ? constructorParameters.length - 1 : constructorParameters.length;
            // by the position of the parameter: the field that keeps the Java object, and its blocking methods
            Map<Integer, List<TypeScriptResultViews.BlockingCall>> blocking = new LinkedHashMap<>();
            for (int i = 0; i < injected; i++) {
                List<TypeScriptResultViews.BlockingCall> calls = TypeScriptStubGenerator.isContainer(constructorParameters[i].getType()) ? List.of()
                    : TypeScriptResultViews.viewCalls(constructorParameters[i].getType(), BLOCKING_FIELD + i, blockingCalls, resultViews);
                if (!calls.isEmpty()) {
                    blocking.put(i, calls);
                    viewed.accept(JavaObjectMethods.withSupertypes(constructorParameters[i].getType()));
                }
            }
            blocking.values().stream().filter(calls -> blockingFields.add(calls.get(0).field()))
                .forEach(calls -> builder.addField(FieldDef.builder(calls.get(0).field(), calls.get(0).fieldType()).addModifiers(Modifier.PRIVATE).build()));
            builder.addMethod(definition.build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                if (testSuperConstructor != null) {
                    statements.add(testSuperCall(aThis.superRef(), testSuperConstructor, parameters.get(injected)));
                } else if (javaConstructor == null || javaParameterDefs.isEmpty()) {
                    statements.add(TypeScriptStubCalls.superCall(aThis.superRef(), stubSuperclass));
                } else {
                    statements.add(TypeScriptJavaBaseStubs.javaSuperCall(aThis.superRef(), stubSuperclass, javaParameterDefs,
                        TypeScriptJavaBaseStubs.javaArguments(javaConstructor.arguments(), javaParameterTypes, constructorParameters, parameters)));
                }
                List<ExpressionDef> dependencies = new ArrayList<>(parameters.subList(0, injected));
                for (int i = 0; i < injected; i++) {
                    String plan = TypeScriptStubCalls.copyPlan(constructorParameters[i]);
                    if (plan != null || holdsObjects(constructorParameters[i].getType())) {
                        // a list of data or of beans is an array of the objects JavaScript has for them
                        dependencies.set(i, TypeScriptStubCalls.copied(parameters.get(i), plan));
                    }
                }
                blocking.forEach((position, calls) -> {
                    ExpressionDef dependency = parameters.get(position);
                    statements.add(aThis.field(calls.get(0).field(), calls.get(0).fieldType()).assign(dependency));
                    dependencies.set(position, TypeScriptResultViews.dependency(constructorParameters[position].getType(), dependency, aThis, calls, conversions));
                });
                for (int i = 0; i < injected; i++) {
                    if (TypeScriptStubCalls.isDefaulted(constructorParameters[i])) {
                        dependencies.set(i, TypeScriptStubCalls.orDefault(dependencies.get(i)));
                    }
                }
                // JUnit creates the object of a test, so it is bound here to the event loops no context will give it
                ExpressionDef bean = test
                    ? TypeScriptExecutors.test(TypeScriptStubGenerator.JS_BEAN.instantiate(parameters.get(injected).invoke("group", JS_EVENT_LOOP_GROUP),
                        ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), TypeScriptStubGenerator.OBJECT_ARRAY.instantiate(dependencies)),
                        TypeScriptStubGenerator.JS_BEAN, declared, environment.types(), environment.java().getElements(), environment::isTestMethod)
                    : TypeScriptStubGenerator.JS_BEAN.instantiate(
                        ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), TypeScriptStubGenerator.OBJECT_ARRAY.instantiate(dependencies));
                if (!provided.isEmpty()) {
                    // The methods the framework implements for the class, in a type that extends this one: the
                    // JavaScript object is given them, so that TypeScript calls its own class and reaches Java
                    List<ExpressionDef> named = new ArrayList<>();
                    named.add(aThis);
                    provided.forEach(name -> named.add(ExpressionDef.constant(name)));
                    bean = bean.invoke("provided", TypeScriptStubGenerator.JS_BEAN, named);
                    if (!converted.isEmpty()) {
                        bean = bean.invoke("converted", TypeScriptStubGenerator.JS_BEAN, converted.keySet().stream().map(name -> (ExpressionDef) ExpressionDef.constant(name)).toList());
                    }
                    if (!providedBlocking.isEmpty()) {
                        bean = bean.invoke("providedBlocking", TypeScriptStubGenerator.JS_BEAN, TypeScriptResultViews.view(aThis, aThis, providedBlocking, conversions));
                    }
                }
                if (!resultPlans.isEmpty()) {
                    bean = bean.invoke("returning", TypeScriptStubGenerator.JS_BEAN, resultPlans);
                }
                for (Map.Entry<String, TypeScriptResultViews.DeclaredResult> result : declaredResults.entrySet()) {
                    bean = bean.invoke("viewing", TypeScriptStubGenerator.JS_BEAN, ExpressionDef.constant(result.getKey()),
                        ExpressionDef.constant(result.getValue().view()), ExpressionDef.constant(result.getValue().items()));
                }
                if (!injectedFields.isEmpty()) {
                    bean = bean.invoke("injected", TypeScriptStubGenerator.JS_BEAN, aThis);
                }
                // the JavaScript object of each loop is told of the Java object, which it reaches Java as
                bean = TypeScriptExecutors.executedOn(bean.invoke("holder", TypeScriptStubGenerator.JS_BEAN, aThis), TypeScriptStubGenerator.JS_BEAN, declared,
                    environment.types(), environment.java().getElements());
                if (element.getNativeType().annotations().stream().anyMatch(annotation -> annotation.name().equals(REQUEST_SCOPE))) {
                    // a bean of a request has one object, on the loop that serves the request, whoever has a part in it
                    bean = bean.invoke("oneObjectWhereCreated", TypeScriptStubGenerator.JS_BEAN);
                } else if (element.getNativeType().annotations().stream().anyMatch(annotation -> annotation.name().equals(ONE_OBJECT))) {
                    // the class keeps what its calls leave in its fields, so it has one object, as a Java bean has
                    bean = bean.invoke("oneObject", TypeScriptStubGenerator.JS_BEAN);
                }
                if (javaBase != null) {
                    bean = bean.invoke("extending", TypeScriptStubGenerator.JS_BEAN, TypeScriptJavaBaseStubs.extended(aThis, javaMethods, arities));
                }
                statements.add(aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).assign(bean));
                return StatementDef.multi(statements);
            }));
        }
        if (!blockingCalls.isEmpty()) {
            addBlockingCallMethod(builder, element, blockingCalls);
        }
        if (!converted.isEmpty()) {
            addProvidedCallMethod(builder, element, converted);
        }
        if (!resultViews.isEmpty()) {
            addBlockingViewMethod(builder, element, resultViews);
        }
        if (handedOver.test(element)) {
            builder.addMethod(mappings.fromJavaScriptObject(element));
        }
        if (!test && javaBase != null && !element.isAbstract() && declared != null && declared.exportName() != null) {
            TypeScriptJavaBaseStubs.addAdoptMethod(builder, element, modulePath, exportName, javaParameterTypes, javaParameterDefs, javaMethods, arities);
        }
        addClassMethods(builder, element, declared, test, reflected, modulePath, exportName, declaredMethods, parameterViews);
        return builder.build();
    }

    private void addTestAnnotations(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, Type declared, boolean reflected) {
        if (environment.hasOneObjectForAllTests(declared)) {
            environment.visitorContext().fail("The test [" + element.getName() + "] cannot have one object for all its tests: JUnit creates that object before"
                + " Micronaut starts the application, whose event loop the object lives on. Keep what the tests share in a static field", element);
        }
        if (environment.isContextRebuilt(declared)) {
            environment.visitorContext().fail("The test [" + element.getName() + "] cannot have its context built again before each test: the object of a test lives on"
                + " an event loop of the context it was created with. Start a context of its own in the test", element);
        }
        for (Annotation annotation : declared.annotations()) {
            if (!reflected && environment.isReadFromTestClass(annotation.name())) {
                builder.addAnnotation(annotations.annotation(annotation));
            }
        }
    }

    // The methods the class declares to return a collection of JavaScript, each followed by how such a result is copied. Java
    // runs a method that the framework implements, or that advice runs around, and has a collection of its own for it. The
    // overloads of a name that differ in it are left out.
    private static List<ExpressionDef> resultPlans(TypeScriptClassElement element) {
        Map<String, String> plans = new LinkedHashMap<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method instanceof TypeScriptMethodElement declared && !method.isPrivate()) {
                String plan = declared.getNativeType().returnType().resultPlan();
                plans.merge(method.getName(), plan == null ? "" : plan, (one, other) -> one.equals(other) ? one : "");
            }
        }
        List<ExpressionDef> named = new ArrayList<>();
        plans.forEach((name, plan) -> {
            if (!plan.isEmpty()) {
                named.add(ExpressionDef.constant(name));
                named.add(ExpressionDef.constant(plan));
            }
        });
        return named;
    }

    private static void collectProvidedMethods(TypeScriptClassElement element, Set<String> javaMethods, Set<String> provided, Map<String, MethodElement> converted) {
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
    }

    private void addInjectedFields(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, List<InjectedField> injectedFields,
                                   List<TypeScriptResultViews.BlockingCall> blockingCalls, List<TypeScriptResultViews.ResultView> resultViews) {
        Map<InjectedField, List<TypeScriptResultViews.BlockingCall>> fieldViews = new LinkedHashMap<>();
        for (InjectedField field : injectedFields) {
            if (field.declaring().equals(element.getNativeType())) {
                builder.addField(FieldDef.builder(field.javaName(), JavaSignatures.sourceSignatureType(field.type())).addModifiers(Modifier.PUBLIC).build());
            }
            List<TypeScriptResultViews.BlockingCall> calls = TypeScriptStubGenerator.isContainer(field.type()) ? List.of()
                : TypeScriptResultViews.viewCalls(field.type(), field.javaName(), blockingCalls, resultViews);
            if (!calls.isEmpty()) {
                fieldViews.put(field, calls);
                viewed.accept(JavaObjectMethods.withSupertypes(field.type()));
            }
        }
        if (!injectedFields.isEmpty()) {
            builder.addSuperinterface(JS_INJECTED_FIELDS);
            builder.addMethod(MethodDef.builder("micronautJsFields").addModifiers(Modifier.PUBLIC).returns(TypeScriptStubGenerator.OBJECT_ARRAY)
                .build((aThis, parameters) -> {
                    // the name of each field and what it holds, as JavaScript is given it
                    List<ExpressionDef> named = new ArrayList<>();
                    for (InjectedField field : injectedFields) {
                        ExpressionDef value = aThis.field(field.javaName(), JavaSignatures.sourceSignatureType(field.type()));
                        List<TypeScriptResultViews.BlockingCall> calls = fieldViews.get(field);
                        named.add(ExpressionDef.constant(field.name()));
                        named.add(calls != null ? TypeScriptResultViews.dependency(field.type(), value, aThis, calls, conversions)
                            : field.plan() != null || holdsObjects(field.type()) ? TypeScriptStubCalls.copied(value, field.plan()) : value);
                    }
                    return TypeScriptStubGenerator.OBJECT_ARRAY.instantiate(named).returning();
                }));
        }
    }

    private static void addBlockingCallMethod(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, List<TypeScriptResultViews.BlockingCall> blockingCalls) {
        builder.addSuperinterface(JS_BLOCKING_CALLS);
        builder.addMethod(MethodDef.builder("blockingCall").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
            .addParameter("method", TypeDef.primitive("int"))
            .addParameter("target", TypeDef.OBJECT)
            .addParameter("arguments", ARGUMENT_LIST)
            .addThrows(ClassTypeDef.of(Exception.class))
            .build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                for (TypeScriptResultViews.BlockingCall call : blockingCalls) {
                    List<ExpressionDef> arguments = new ArrayList<>();
                    ParameterElement[] methodParameters = call.method().getParameters();
                    for (int i = 0; i < methodParameters.length; i++) {
                        arguments.add(parameters.get(2).invoke("get", TypeDef.OBJECT, ExpressionDef.constant(i)).cast(TypeScriptStubConversions.literalType(methodParameters[i].getGenericType())));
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

    private void addProvidedCallMethod(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, Map<String, MethodElement> converted) {
        builder.addSuperinterface(JS_PROVIDED_CALLS);
        ClassTypeDef thisType = JavaTypeNames.of(element.getName());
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
                builder.addField(FieldDef.builder(field, TypeScriptStubGenerator.CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .initializer(conversions.converter(type, 0)).build());
                ofMethod.add(thisType.getStaticField(field, TypeScriptStubGenerator.CONVERTER));
            }
            converters.add(ofMethod);
        }
        builder.addMethod(MethodDef.builder("providedCall").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
            .addParameter("method", TypeDef.primitive("int"))
            .addParameter("arguments", TypeScriptStubGenerator.VALUE.array())
            .addThrows(ClassTypeDef.of(Exception.class))
            .build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                for (int number = 0; number < convertedMethods.size(); number++) {
                    MethodElement method = convertedMethods.get(number);
                    List<ExpressionDef> ofMethod = converters.get(number);
                    ParameterElement[] methodParameters = method.getParameters();
                    boolean rest = TypeScriptMethodElement.hasRest(method);
                    List<ExpressionDef> arguments = new ArrayList<>();
                    for (int i = 0; i < methodParameters.length; i++) {
                        ClassElement type = methodParameters[i].getGenericType();
                        ExpressionDef given = TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic(rest && i == methodParameters.length - 1 ? "rest" : "at",
                            TypeScriptStubGenerator.VALUE, parameters.get(1), ExpressionDef.constant(i));
                        if (type.isPrimitive() && !type.isArray()) {
                            arguments.add(TypeScriptStubConversions.primitive(given, type));
                        } else {
                            arguments.add(ofMethod.get(i).invoke("convert", TypeDef.OBJECT, given).cast(argumentType(element, method, type)));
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

    // What an argument is cast to: a type variable of the class is written by its name, as in the method that is called
    private static TypeDef argumentType(TypeScriptClassElement element, MethodElement method, ClassElement type) {
        if (type instanceof GenericPlaceholderElement variable) {
            String name = variable.getVariableName();
            boolean ofClass = element.getDeclaredGenericPlaceholders().stream().anyMatch(declared -> declared.getVariableName().equals(name))
                && method.getDeclaredTypeVariables().stream().noneMatch(own -> own.getVariableName().equals(name));
            if (ofClass) {
                TypeDef named = ClassTypeDef.of(name);
                return type.isArray() ? named.array(type.getArrayDimensions()) : named;
            }
        }
        return TypeScriptStubConversions.literalType(type);
    }

    private void addBlockingViewMethod(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, List<TypeScriptResultViews.ResultView> resultViews) {
        // What a method returned, with the methods of the type the method declares: TypeScript is given a view
        // of the object, so that the data it hands out is converted as the data the bean itself hands out is
        builder.addMethod(MethodDef.builder("blockingView").addModifiers(Modifier.PUBLIC).returns(TypeScriptResultViews.JS_BLOCKING_METHODS)
            .addParameter("view", TypeDef.primitive("int"))
            .addParameter("target", TypeDef.OBJECT)
            .build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                for (int i = 0; i < resultViews.size(); i++) {
                    statements.add(parameters.get(0).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, ExpressionDef.constant(i))
                        .doIf(TypeScriptResultViews.view(parameters.get(1), aThis, resultViews.get(i).calls(), conversions).returning()));
                }
                statements.add(ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant("Not a view of " + element.getName())).doThrow());
                return StatementDef.multi(statements);
            }));
    }

    private Map<MethodElement, Map<Integer, Integer>> parameterViews(List<MethodElement> methods, List<TypeScriptResultViews.BlockingCall> blockingCalls,
                                                                     List<TypeScriptResultViews.ResultView> resultViews) {
        Map<MethodElement, Map<Integer, Integer>> views = new IdentityHashMap<>();
        for (MethodElement method : methods) {
            if (method.isStatic() || method.isAbstract()) {
                // a static method is called without an object, which is what calls the methods of a view
                continue;
            }
            ParameterElement[] parameters = method.getParameters();
            for (int i = 0; i < parameters.length; i++) {
                ClassElement type = parameters[i].getGenericType();
                int view = TypeScriptStubGenerator.isContainer(type) || TypeScriptStubCalls.isChecked(parameters[i]) || TypeScriptStubCalls.copyPlan(parameters[i]) != null
                    || i == parameters.length - 1 && TypeScriptMethodElement.hasRest(method) ? -1 : TypeScriptResultViews.parameterView(type, blockingCalls, resultViews);
                if (view >= 0) {
                    views.computeIfAbsent(method, ignored -> new LinkedHashMap<>()).put(i, view);
                    if (!(type instanceof TypeScriptClassElement)) {
                        viewed.accept(JavaObjectMethods.withSupertypes(type));
                    }
                }
            }
        }
        return views;
    }

    // The parameters of a method, with the view of each Java object that has one in its place
    private static List<ExpressionDef> viewed(ExpressionDef calls, List<? extends ExpressionDef> parameters, Map<Integer, Integer> views) {
        List<ExpressionDef> given = new ArrayList<>(parameters);
        views.forEach((position, view) -> given.set(position,
            TypeScriptResultViews.JS_BLOCKING_METHODS.invokeStatic("parameter", TypeDef.OBJECT, calls, ExpressionDef.constant(view), parameters.get(position))));
        return given;
    }

    private void addClassMethods(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, @Nullable Type declared, boolean test, boolean reflected,
                                 String modulePath, String exportName, List<MethodElement> methods, Map<MethodElement, Map<Integer, Integer>> parameterViews) {
        int converterFields = 0;
        for (MethodElement method : methods) {
            if (method.getNativeType() instanceof Method hook && TypeScriptProcessingEnvironment.isInjectionHook(hook)) {
                // Micronaut calls it when it has injected the fields, the first time and every time after: the
                // objects the event loops have by then are given what the fields hold now
                builder.addMethod(TypeScriptStubCalls.signature(method, annotations, Modifier.PUBLIC)
                    .build((aThis, parameters) -> aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).invoke("fieldsInjected", TypeDef.VOID)));
            } else if (method.isAbstract()) {
                MethodDef.MethodDefBuilder definition = TypeScriptStubCalls.signature(method, reflected, annotations, Modifier.PUBLIC, Modifier.ABSTRACT);
                if (reflected && method.getNativeType() instanceof Method written) {
                    annotations.reflected(written.annotations(), ElementType.METHOD).forEach(definition::addAnnotation);
                }
                builder.addMethod(definition.build());
            } else {
                // A static method is called on the class each loop has, as a method is on the object each loop has
                boolean isStatic = method.isStatic();
                boolean everyLoop = isEveryLoop(method);
                boolean everyObject = !isStatic && !everyLoop && isBeforeDestruction(method);
                // What is returned is copied to Java on the event loop, with everything it holds, so that the caller is
                // never left with a view of a JavaScript object. How is decided here, from the declared type, and
                // kept once for the class.
                ClassElement returned = TypeScriptStubCalls.resultType(method.getReturnType());
                ExpressionDef described;
                if (!everyLoop && !everyObject && TypeScriptStubConversions.isCopied(returned)) {
                    String field = CONVERTER_FIELD + converterFields++;
                    builder.addField(FieldDef.builder(field, TypeScriptStubGenerator.CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                        .initializer(conversions.converter(returned, 0)).build());
                    described = JavaTypeNames.of(element.getName()).getStaticField(field, TypeScriptStubGenerator.CONVERTER);
                } else {
                    described = null;
                }
                MethodDef.MethodDefBuilder definition = isStatic ? TypeScriptStubCalls.signature(method, reflected, annotations, Modifier.PUBLIC, Modifier.STATIC)
                    : TypeScriptStubCalls.signature(method, reflected, annotations, Modifier.PUBLIC);
                if (reflected && method.getNativeType() instanceof Method written) {
                    annotations.reflected(written.annotations(), ElementType.METHOD).forEach(definition::addAnnotation);
                } else if (test && method.getNativeType() instanceof Method written) {
                    for (Annotation annotation : written.annotations()) {
                        if (environment.isReadFromTestClass(annotation.name())) {
                            definition.addAnnotation(annotations.annotation(annotation));
                        }
                    }
                }
                // JUnit calls a static method of a test, such as one that runs before all tests, when there is no
                // object of the test. It is handed the run time of the application the tests run in, as the
                // constructor of the test is, which Micronaut Test resolves as it resolves any bean.
                boolean testStatic = isStatic && test && method.getNativeType() instanceof Method written && environment.isTestMethod(written);
                if (testStatic) {
                    definition.addParameter(TypeScriptProcessingEnvironment.TEST_RUNTIME.name(), TypeScriptStubGenerator.JS_RUNTIME);
                }
                int declaredParameters = method.getParameters().length;
                // a test that returns a promise ends when the promise settles: JUnit takes nothing back
                boolean awaited = method instanceof TypeScriptMethodElement declaredMethod && declaredMethod.isAwaited();
                // A method Micronaut calls while it creates the bean, when the bean has no event loops yet: the run
                // time keeps the call for the object of every loop
                // So is the method a scope calls once it has created the bean, which hands a bean of a request the request
                boolean atCreation = !isStatic && method.getReturnType().isVoid() && method.getNativeType() instanceof Method written
                    && (environment.isCalledAtCreation(written) || written.name().equals("setRequest") && written.parameters().size() == 1
                        && element.getNativeType().interfaces().stream().anyMatch(implemented -> implemented.name().equals(REQUEST_AWARE)));
                BiFunction<ExpressionDef, List<? extends ExpressionDef>, StatementDef> body = (bean, parameters) -> {
                    if (atCreation) {
                        return bean.invoke("callDuringCreation", TypeDef.VOID,
                            ExpressionDef.constant(method.getName()), TypeScriptStubCalls.arguments(method, TypeScriptStubCalls.given(method, parameters)));
                    }
                    if (awaited) {
                        return bean.invoke("callAwaited", TypeDef.VOID,
                            ExpressionDef.constant(method.getName()), TypeScriptStubCalls.arguments(method, TypeScriptStubCalls.given(method, parameters)));
                    }
                    if (everyLoop || everyObject) {
                        return TypeScriptStubCalls.callOnEveryLoop(method, bean, parameters, everyLoop ? "Loop" : "Object");
                    }
                    return TypeScriptStubCalls.call(method, bean, parameters, described, isStatic ? TypeScriptExecutors.isCreator(method) : environment.isFactory(declared));
                };
                if (testStatic) {
                    // where the objects of the test are, so that both see the static fields of the class
                    builder.addMethod(definition.buildStatic(parameters -> body.apply(
                        TypeScriptExecutors.test(parameters.get(declaredParameters).invoke("group", JS_EVENT_LOOP_GROUP)
                            .invoke("statics", TypeScriptStubGenerator.JS_BEAN, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName)),
                            TypeScriptStubGenerator.JS_BEAN, declared, environment.types(), environment.java().getElements(), environment::isTestMethod),
                        parameters.subList(0, declaredParameters))));
                } else if (isStatic) {
                    builder.addMethod(definition.buildStatic(parameters -> body.apply(
                        TypeScriptStubGenerator.JS_RUNTIME.invokeStatic("statics", TypeScriptStubGenerator.JS_BEAN, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName)), parameters)));
                } else {
                    builder.addMethod(definition.build((aThis, parameters) -> body.apply(aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN),
                        viewed(aThis, parameters, parameterViews.getOrDefault(method, Map.of())))));
                }
                if (!isStatic && method instanceof TypeScriptMethodElement written) {
                    converterFields = addJavaOverloads(builder, element, method, written, converterFields);
                }
            }
        }
    }

    /**
     * Writes a static method of an abstract class that is an interface to Java. It is called on the class each event
     * loop has, as that of any other class is, but an interface has no private field to keep a converter in.
     *
     * @param element    The class
     * @param method     The method
     * @param definition Its declaration
     * @return The method
     */
    MethodDef staticMethod(TypeScriptClassElement element, MethodElement method, MethodDef.MethodDefBuilder definition) {
        Type declared = element.getNativeType();
        ExpressionDef statics = TypeScriptStubGenerator.JS_RUNTIME.invokeStatic("statics", TypeScriptStubGenerator.JS_BEAN,
            ExpressionDef.constant(environment.modulePath(element.getName())),
            ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName()));
        if (isEveryLoop(method)) {
            return definition.buildStatic(parameters -> TypeScriptStubCalls.callOnEveryLoop(method, statics, parameters, "Loop"));
        }
        ClassElement returned = TypeScriptStubCalls.resultType(method.getReturnType());
        ExpressionDef described = TypeScriptStubConversions.isCopied(returned) ? conversions.converter(returned, 0) : null;
        return definition.buildStatic(parameters -> TypeScriptStubCalls.call(method, statics, parameters, described));
    }

    private int addJavaOverloads(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, MethodElement method, TypeScriptMethodElement written, int converterFields) {
        // A TypeScript class has one implementation of a name, where Java may have several methods of
        // it. The one stands for each of them that the class has to implement: the Java type implements
        // every one, and each calls the method of the class with the arguments it was given.
        MethodElement implemented = written.javaMethod();
        // what is written already: a generic interface and a plain one may come to the same method
        Set<List<String>> writtenSignatures = new HashSet<>();
        writtenSignatures.add(erased(Arrays.stream(method.getParameters()).map(ParameterElement::getType).toList()));
        int nextField = converterFields;
        for (JavaMethod overload : element.javaMethods(method.getName())) {
            MethodElement javaMethod = overload.method();
            if (!javaMethod.isAbstract() || implemented != null && TypeScriptJavaBaseStubs.erasedSignature(javaMethod).equals(TypeScriptJavaBaseStubs.erasedSignature(implemented))) {
                continue;
            }
            ClassElement returnType = overload.returned();
            List<ClassElement> parameterTypes = new ArrayList<>();
            for (int i = 0; i < javaMethod.getParameters().length; i++) {
                parameterTypes.add(overload.parameter(i));
            }
            if (!writtenSignatures.add(erased(parameterTypes))) {
                continue;
            }
            ExpressionDef converts;
            if (TypeScriptStubConversions.isCopied(TypeScriptStubCalls.resultType(returnType))) {
                String field = CONVERTER_FIELD + nextField++;
                builder.addField(FieldDef.builder(field, TypeScriptStubGenerator.CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .initializer(conversions.converter(TypeScriptStubCalls.resultType(returnType), 0)).build());
                converts = JavaTypeNames.of(element.getName()).getStaticField(field, TypeScriptStubGenerator.CONVERTER);
            } else {
                converts = null;
            }
            builder.addMethod(TypeScriptStubCalls.javaSignature(overload).build((aThis, parameters) -> TypeScriptStubCalls.call(TypeScriptStubCalls.jsName(method), returnType,
                !javaMethod.getDeclaredTypeVariables().isEmpty(), TypeScriptStubCalls.arguments(method, TypeScriptStubCalls.given(parameterTypes, parameters)),
                aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN), converts)));
        }
        return nextField;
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

    // The types of parameters as Java tells one method from another by them
    private static List<String> erased(List<ClassElement> types) {
        return types.stream().map(type -> type.getName() + type.getArrayDimensions()).toList();
    }

    private static boolean holdsObjects(ClassElement type) {
        return TypeScriptStubGenerator.isContainer(type) && TypeScriptStubGenerator.mentionsData(type, 0);
    }

    // Whether a method the framework implements is given what the engine would hand over as a view of a JavaScript
    // object: data, a list, a map, or an optional
    private static boolean takesCopies(MethodElement method) {
        for (ParameterElement parameter : method.getParameters()) {
            ClassElement type = parameter.getGenericType();
            if (TypeScriptStubGenerator.isContainer(type) || TypeScriptStubGenerator.mentionsData(type, 0)) {
                return true;
            }
        }
        return TypeScriptMethodElement.hasRest(method);
    }

    // The constructor of a test passes the run time to the constructor of the test it extends, and nothing else:
    // the JavaScript object is created by the class of the test that runs, with the dependencies it was given
    private static StatementDef testSuperCall(VariableDef.Super superRef, MethodElement constructor, ExpressionDef runtime) {
        List<TypeDef> types = new ArrayList<>();
        List<ExpressionDef> values = new ArrayList<>();
        ParameterElement[] parameters = constructor.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            ClassElement type = parameters[i].getType();
            types.add(JavaSignatures.sourceSignatureType(type));
            if (i == parameters.length - 1) {
                values.add(runtime);
            } else if (!type.isPrimitive() || type.isArray()) {
                values.add(ExpressionDef.nullValue());
            } else {
                values.add(switch (type.getName()) {
                    case "boolean" -> ExpressionDef.constant(false);
                    case "long" -> ExpressionDef.constant(0L);
                    case "float" -> ExpressionDef.constant(0f);
                    case "double" -> ExpressionDef.constant(0d);
                    case "int" -> ExpressionDef.constant(0);
                    // an int is no byte, short or char where it is an argument: it is narrowed
                    default -> ExpressionDef.constant(0).cast(TypeDef.primitive(type.getName()));
                });
            }
        }
        return superRef.invokeSuperConstructor(types, values);
    }

    // Whether a method is marked to run on every event loop. It has nothing to return then: each loop would give its
    // own answer. The decorator is read from the model, since the annotations of an element cannot be read yet.
    private boolean isEveryLoop(MethodElement method) {
        if (!(method.getNativeType() instanceof Method declared)
            || declared.annotations().stream().noneMatch(annotation -> annotation.name().equals(EVERY_LOOP))) {
            return false;
        }
        ClassElement returnType = method.getReturnType();
        String returnName = returnType.getName();
        boolean stage = returnName.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || returnName.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE);
        if (returnType.isVoid() || stage && TypeScriptStubCalls.itemType(returnType).getName().equals(Void.class.getName())) {
            return true;
        }
        environment.visitorContext().fail("The method [" + method.getName() + "] of [" + method.getDeclaringType().getName()
            + "] runs on every event loop, so it has no one value to return: declare it to return void or Promise<void>", method);
        return false;
    }

    /**
     * Whether Micronaut calls the method before it destroys the bean, and the method returns nothing or a promise of
     * nothing. A bean has an object on every event loop, so each of them is told, and not the one a single call
     * would reach.
     */
    private boolean isBeforeDestruction(MethodElement method) {
        if (!(method.getNativeType() instanceof Method declared)
            || !environment.isBeforeDestruction(method.getDeclaringType().getName(), declared)) {
            return false;
        }
        ClassElement returnType = method.getReturnType();
        String returnName = returnType.getName();
        boolean stage = returnName.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || returnName.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE);
        return returnType.isVoid() || stage && TypeScriptStubCalls.itemType(returnType).getName().equals(Void.class.getName());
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
}
