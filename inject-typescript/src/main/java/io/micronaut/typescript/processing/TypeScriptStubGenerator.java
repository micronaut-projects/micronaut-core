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
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.InterfaceDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    private static final String NOT_RUNNING = "A static method of a TypeScript class cannot be called from Java yet";
    private static final String RUNTIME_PACKAGE = "io.micronaut.context.typescript.";
    private static final ClassTypeDef JS_BEAN = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBean");
    private static final ClassTypeDef JS_BEAN_HOLDER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBeanHolder");
    private static final String BEAN = "micronautJsBean";
    private static final TypeDef.Array OBJECT_ARRAY = TypeDef.OBJECT.array();
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    private static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";
    private static final String COMPLETABLE_FUTURE = "java.util.concurrent.CompletableFuture";
    private static final String PUBLISHER = "org.reactivestreams.Publisher";
    private static final String BLOCKING = "io.micronaut.core.annotation.Blocking";
    private static final String EVERY_LOOP = RUNTIME_PACKAGE + "EveryLoop";
    private static final ClassTypeDef JS_BLOCKING_CALLS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingCalls");
    private static final ClassTypeDef JS_BLOCKING_METHODS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingMethods");
    private static final ClassTypeDef JS_BLOCKING_BUILDER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBlockingMethods.Builder");
    private static final String BLOCKING_FIELD = "micronautBlocking";
    private static final TypeDef ARGUMENT_LIST = TypeDef.parameterized(java.util.List.class, TypeDef.wildcard());
    private static final ClassTypeDef MARKER = ClassTypeDef.of(Void.class);
    private static final String LIST = "java.util.List";

    private final TypeScriptProcessingEnvironment environment;

    TypeScriptStubGenerator(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
    }

    /**
     * @return The definition of the Java type of every TypeScript type and annotation
     */
    List<ObjectDef> generate() {
        List<ObjectDef> definitions = new ArrayList<>();
        for (Type type : environment.types().values()) {
            if (type.isAnnotation()) {
                definitions.add(annotationType(type));
                continue;
            }
            TypeScriptClassElement element = environment.classElement(type);
            definitions.add(switch (type.kind()) {
                case ENUM -> enumType(type);
                case INTERFACE -> interfaceType(element);
                default -> classType(element);
            });
        }
        return definitions;
    }

    private EnumDef enumType(Type type) {
        EnumDef.EnumDefBuilder builder = EnumDef.builder(type.qualifiedName()).addModifiers(Modifier.PUBLIC);
        type.enumConstants().forEach(builder::addEnumConstant);
        return builder.build();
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
        Type declared = environment.types().get(element.getName());
        String exportName = declared != null && declared.exportName() != null ? declared.exportName() : element.getSimpleName();
        builder.addMethod(MethodDef.constructor()
            .addModifiers(Modifier.PROTECTED)
            .addParameter("internal", MARKER)
            .build((aThis, parameters) -> superCall(aThis.superRef(), stubSuperclass)));
        // The blocking methods of the Java objects a constructor is given, numbered across the class
        List<BlockingCall> blockingCalls = new ArrayList<>();
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            addParameters(definition, constructor);
            ParameterElement[] constructorParameters = constructor.getParameters();
            // by the position of the parameter: the field that keeps the Java object, and its blocking methods
            Map<Integer, List<BlockingCall>> blocking = new LinkedHashMap<>();
            for (int i = 0; i < constructorParameters.length; i++) {
                ClassElement dependency = constructorParameters[i].getType();
                String field = BLOCKING_FIELD + blockingCalls.size();
                for (MethodElement method : blockingMethods(dependency)) {
                    BlockingCall call = new BlockingCall(blockingCalls.size(), field, JavaSignatures.sourceSignatureType(dependency), method);
                    blockingCalls.add(call);
                    blocking.computeIfAbsent(i, ignored -> new ArrayList<>()).add(call);
                }
            }
            blocking.values().forEach(calls -> builder.addField(FieldDef.builder(calls.get(0).field(), calls.get(0).fieldType()).addModifiers(Modifier.PRIVATE).build()));
            builder.addMethod(definition.build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                statements.add(superCall(aThis.superRef(), stubSuperclass));
                List<ExpressionDef> dependencies = new ArrayList<>(parameters);
                blocking.forEach((position, calls) -> {
                    ExpressionDef dependency = parameters.get(position);
                    statements.add(aThis.field(calls.get(0).field(), calls.get(0).fieldType()).assign(dependency));
                    // JavaScript is given a view of the object whose blocking methods return promises
                    ExpressionDef view = JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency, aThis);
                    for (BlockingCall call : calls) {
                        List<ExpressionDef> description = new ArrayList<>();
                        description.add(ExpressionDef.constant(call.method().getName()));
                        description.add(ExpressionDef.constant(call.number()));
                        for (ParameterElement parameter : call.method().getParameters()) {
                            description.add(classLiteral(parameter.getType()));
                        }
                        view = view.invoke("method", JS_BLOCKING_BUILDER, description);
                    }
                    dependencies.set(position, view.invoke("build", JS_BLOCKING_METHODS));
                });
                statements.add(aThis.field(BEAN, JS_BEAN).assign(JS_BEAN.instantiate(
                    ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), OBJECT_ARRAY.instantiate(dependencies))));
                return StatementDef.multi(statements);
            }));
        }
        if (!blockingCalls.isEmpty()) {
            builder.addSuperinterface(JS_BLOCKING_CALLS);
            builder.addMethod(MethodDef.builder("blockingCall").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                .addParameter("method", TypeDef.primitive("int"))
                .addParameter("arguments", ARGUMENT_LIST)
                .addThrows(ClassTypeDef.of(Exception.class))
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (BlockingCall call : blockingCalls) {
                        List<ExpressionDef> arguments = new ArrayList<>();
                        ParameterElement[] methodParameters = call.method().getParameters();
                        for (int i = 0; i < methodParameters.length; i++) {
                            arguments.add(parameters.get(1).invoke("get", TypeDef.OBJECT, ExpressionDef.constant(i)).cast(literalType(methodParameters[i].getType())));
                        }
                        ExpressionDef.InvokeInstanceMethod invocation = aThis.field(call.field(), call.fieldType())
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
        for (MethodElement method : declaredMethods(element)) {
            if (method.isStatic()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.STATIC).buildStatic(parameters -> notRunning()));
            } else if (method.isAbstract()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
            } else {
                boolean everyLoop = isEveryLoop(method);
                builder.addMethod(signature(method, Modifier.PUBLIC).build((aThis, parameters) -> everyLoop
                    ? callOnEveryLoop(method, aThis.field(BEAN, JS_BEAN), parameters)
                    : call(method, aThis.field(BEAN, JS_BEAN), parameters)));
            }
        }
        return builder.build();
    }

    private static StatementDef superCall(io.micronaut.sourcegen.model.VariableDef.Super superRef, boolean stubSuperclass) {
        if (!stubSuperclass) {
            return StatementDef.multi(List.of());
        }
        return superRef.invokeSuperConstructor(List.of(MARKER), ExpressionDef.nullValue().cast(MARKER));
    }

    /** The body of a method: the call of the method of the same name on the JavaScript object of the loop. */
    private static StatementDef call(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters) {
        ExpressionDef name = ExpressionDef.constant(method.getName());
        ExpressionDef arguments = OBJECT_ARRAY.instantiate(parameters);
        ClassElement returnType = method.getReturnType();
        TypeDef declared = JavaSignatures.sourceSignatureType(returnType);
        if (returnType.isVoid()) {
            return bean.invoke("callVoid", TypeDef.VOID, name, arguments);
        }
        String returnName = returnType.getName();
        if (returnName.equals(COMPLETION_STAGE) || returnName.equals(COMPLETABLE_FUTURE)) {
            // a promise: the caller is handed a stage and never waits
            return bean.invoke("callAsync", declared, name, classLiteral(itemType(returnType)), arguments).cast(declared).returning();
        }
        if (returnName.equals(PUBLISHER)) {
            // an async generator: it starts when Java subscribes
            return bean.invoke("callPublisher", declared, name, classLiteral(itemType(returnType)), arguments).cast(declared).returning();
        }
        return bean.invoke("call", declared, name, classLiteral(returnType), arguments).cast(declared).returning();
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

    /** The body of a method that runs on every event loop. */
    private static StatementDef callOnEveryLoop(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters) {
        ExpressionDef name = ExpressionDef.constant(method.getName());
        ExpressionDef arguments = OBJECT_ARRAY.instantiate(parameters);
        if (method.getReturnType().isVoid()) {
            return bean.invoke("callOnEveryLoop", TypeDef.VOID, name, arguments);
        }
        TypeDef declared = JavaSignatures.sourceSignatureType(method.getReturnType());
        return bean.invoke("callOnEveryLoopAsync", declared, name, arguments).cast(declared).returning();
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
     * The methods of a Java type that block: annotated so, or declared by a type that is. A TypeScript class awaits
     * them, and the runtime calls them off the event loop.
     */
    private static List<MethodElement> blockingMethods(ClassElement type) {
        if (type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray()) {
            return List.of();
        }
        boolean blockingType = type.hasStereotype(BLOCKING);
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && (blockingType || method.hasStereotype(BLOCKING) || method.getDeclaringType().hasStereotype(BLOCKING))
                && !overridesPlainMethod(method)) {
                methods.add(method);
            }
        }
        return methods;
    }

    // A method that overrides one that does not block is declared to TypeScript with the return type it overrides, so
    // it is called as it is
    private static boolean overridesPlainMethod(MethodElement method) {
        for (MethodElement overridden : method.getOverriddenMethods()) {
            if (!overridden.hasStereotype(BLOCKING) && !overridden.getDeclaringType().hasStereotype(BLOCKING)) {
                return true;
            }
        }
        return false;
    }

    private static StatementDef notRunning() {
        return ClassTypeDef.of(UnsupportedOperationException.class).instantiate(ExpressionDef.constant(NOT_RUNNING)).doThrow();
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
            .returns(JavaSignatures.sourceSignatureType(method.getReturnType()));
        JavaSignatures.addMethodTypeVariables(method, definition);
        addParameters(definition, method);
        return definition;
    }

    private void addParameters(MethodDef.MethodDefBuilder definition, MethodElement method) {
        for (ParameterElement parameter : method.getParameters()) {
            String name = parameter.getName();
            definition.addParameter(SourceVersion.isKeyword(name) ? name + "_" : name, JavaSignatures.sourceSignatureType(parameter.getType()));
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

    private AnnotationObjectDef annotationType(Type type) {
        AnnotationObjectDef.AnnotationObjectDefBuilder builder = AnnotationObjectDef.builder(type.qualifiedName())
            .addModifiers(Modifier.PUBLIC)
            .addAnnotation(AnnotationDef.builder(Retention.class).addMember("value", RetentionPolicy.RUNTIME).build());
        for (Annotation stereotype : type.annotations()) {
            builder.addAnnotation(annotation(stereotype));
        }
        for (Method member : type.methods()) {
            TypeDef memberType = memberType(member.returnType());
            AnnotationObjectDef.AnnotationMemberDefBuilder definition = AnnotationObjectDef.AnnotationMemberDef.builder(member.name(), memberType);
            for (Annotation annotation : member.annotations()) {
                definition.addAnnotation(annotation(annotation));
            }
            Object defaultValue = type.memberDefaults().get(member.name());
            if (defaultValue != null) {
                definition.withDefault(defaultValue(defaultValue, member.returnType(), memberType));
            }
            builder.addMember(definition.build());
        }
        return builder.build();
    }

    private static TypeDef memberType(TypeReference reference) {
        // a list is how TypeScript writes the array a member of a Java annotation is
        if (reference.name().equals(LIST) && reference.arguments().size() == 1) {
            return memberType(reference.arguments().get(0)).array();
        }
        return switch (reference.name()) {
            case "int", "long", "double", "boolean" -> TypeDef.primitive(reference.name());
            case "java.lang.String" -> TypeDef.STRING;
            default -> ClassTypeDef.of(reference.name());
        };
    }

    private ExpressionDef defaultValue(Object value, TypeReference reference, TypeDef memberType) {
        if (memberType instanceof TypeDef.Array arrayType) {
            TypeReference component = reference.arguments().get(0);
            List<?> items = value instanceof List<?> list ? list : List.of(value);
            Object[] converted = new Object[items.size()];
            for (int i = 0; i < converted.length; i++) {
                converted[i] = memberValue(items.get(i), component.name());
            }
            // an annotation default is written as an array initializer, which is how an array constant is rendered
            return new ExpressionDef.Constant(arrayType, converted);
        }
        Object converted = memberValue(value, reference.name());
        if (converted instanceof ExpressionDef expression) {
            return expression;
        }
        return memberType instanceof TypeDef.Primitive ? ExpressionDef.primitiveConstant(converted) : ExpressionDef.constant(converted);
    }

    /** An annotation as it is written on a Java declaration. */
    private AnnotationDef annotation(Annotation annotation) {
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(ClassTypeDef.of(annotation.name()));
        annotation.members().forEach((member, value) -> {
            String memberTypeName = memberTypeName(annotation.name(), member);
            if (value instanceof List<?> list) {
                List<Object> values = new ArrayList<>();
                for (Object item : list) {
                    values.add(memberValue(item, memberTypeName));
                }
                builder.addMember(member, values);
            } else {
                builder.addMember(member, memberValue(value, memberTypeName));
            }
        });
        return builder.build();
    }

    /** The value of an annotation member as sourcegen writes it, converted to the type the member declares. */
    private Object memberValue(Object value, @Nullable String memberTypeName) {
        return switch (value) {
            case Number number -> switch (String.valueOf(memberTypeName)) {
                case "long" -> (Object) number.longValue();
                case "double" -> (Object) number.doubleValue();
                case "float" -> (Object) number.floatValue();
                case "short" -> (Object) number.shortValue();
                case "byte" -> (Object) number.byteValue();
                default -> number instanceof Double && memberTypeName == null ? (Object) number : (Object) number.intValue();
            };
            case ClassValue type -> ClassTypeDef.of(type.name());
            case EnumValue constant -> ClassTypeDef.of(constant.type()).getStaticField(constant.constant(), ClassTypeDef.of(constant.type()));
            case Annotation nested -> annotation(nested);
            default -> value;
        };
    }

    /** The name of the type of a member of an annotation, or of its component if it is an array. */
    private @Nullable String memberTypeName(String annotationName, String member) {
        Type declared = environment.types().get(annotationName);
        if (declared != null) {
            for (Method candidate : declared.methods()) {
                if (candidate.name().equals(member)) {
                    TypeReference type = candidate.returnType();
                    return type.name().equals(LIST) && type.arguments().size() == 1 ? type.arguments().get(0).name() : type.name();
                }
            }
            return null;
        }
        return environment.java().getClassElement(annotationName)
            .flatMap(annotationType -> annotationType.getEnclosedElements(ElementQuery.ALL_METHODS.named(member)).stream().findFirst())
            .map(method -> {
                ClassElement type = method.getReturnType();
                return type.isArray() ? type.fromArray().getName() : type.getName();
            })
            .orElse(null);
    }

    /**
     * One blocking method of a Java object a constructor is given.
     *
     * @param number The number the generated type knows the method by
     * @param field The field of the generated type that keeps the Java object
     * @param fieldType The type of the field
     * @param method The method
     */
    private record BlockingCall(int number, String field, TypeDef fieldType, MethodElement method) {
    }
}
