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
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptFieldElement.FieldMember;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Generates Java stub classes for TypeScript data classes, shapes, and exported error subclasses, including their
 * properties, methods, and polyglot copy conversions.
 */
@Internal
final class TypeScriptDataStubs {

    private static final String CONFIGURATION_BUILDER = "io.micronaut.context.annotation.ConfigurationBuilder";
    private static final ClassTypeDef JS_ASSIGNED = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsAssignedProperties");
    private static final ClassTypeDef JS_SHARED_DATA = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsSharedData");
    private static final ClassTypeDef JS_DATA_OBJECT = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsDataObject");
    private static final ClassTypeDef JS_ERROR = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsError");
    private static final String JSON_CREATOR = "com.fasterxml.jackson.annotation.JsonCreator";
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String AS_POLYGLOT_VALUE = "asPolyglotValue";
    private static final String READ_POLYGLOT_VALUE = "readPolyglotValue";
    private static final String RESULT_FIELD = "micronautResult";
    private static final String COPYING_FIELD = "micronautCopying";
    private static final ClassTypeDef THREAD_LOCAL = ClassTypeDef.of(ThreadLocal.class);
    private static final ClassTypeDef IDENTITY_MAP = ClassTypeDef.of(IdentityHashMap.class);

    private final TypeScriptProcessingEnvironment environment;
    private final TypeScriptAnnotationStubs annotations;
    private final TypeScriptStubConversions conversions;

    TypeScriptDataStubs(TypeScriptProcessingEnvironment environment, TypeScriptAnnotationStubs annotations, TypeScriptStubConversions conversions) {
        this.environment = environment;
        this.annotations = annotations;
        this.conversions = conversions;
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
     *
     * @param element The data class or shape element
     * @return The generated Java class definition
     */
    ClassDef dataType(TypeScriptClassElement element) {
        Type type = element.getNativeType();
        ClassTypeDef thisType = JavaTypeNames.of(element.getName());
        ClassDef.ClassDefBuilder builder = ClassDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        if (element.isAbstract()) {
            builder.addModifiers(Modifier.ABSTRACT);
        }
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(TypeScriptStubCalls.typeVariable(placeholder));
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
                .build((aThis, parameters) -> TypeScriptStubGenerator.JS_RUNTIME.invokeStatic("dataInjected", TypeDef.VOID, aThis)));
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
                ? JavaTypeNames.of(created.name()).instantiate()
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
        addEquality(builder, thisType, type, properties);
        Map<String, DataProperty> byName = new LinkedHashMap<>();
        properties.forEach(property -> byName.put(property.field().name(), property));
        builder.addMethod(MethodDef.constructor()
            .addModifiers(Modifier.PROTECTED)
            .addParameter("internal", TypeScriptStubGenerator.MARKER)
            .build((aThis, parameters) -> TypeScriptStubCalls.superCall(aThis.superRef(), dataSuperclass)));
        ParameterElement[] created = ParameterElement.ZERO_PARAMETER_ELEMENTS;
        List<ConstructorElement> constructors = element.getEnclosedElements(ElementQuery.of(ConstructorElement.class));
        ConstructorElement creator = jsonCreator(constructors);
        for (ConstructorElement constructor : constructors) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            if (constructor == creator) {
                definition.addAnnotation(JSON_CREATOR);
                TypeScriptStubCalls.addParameters(definition, constructor, false, annotations, (parameter, written) -> written.addAnnotation(
                    AnnotationDef.builder(ClassTypeDef.of(JSON_PROPERTY)).addMember("value", jsonName(parameter, byName.get(parameter.getName()))).build()));
            } else {
                TypeScriptStubCalls.addParameters(definition, constructor, false, annotations);
            }
            ParameterElement[] constructorParameters = constructor.getParameters();
            if (constructorParameters.length >= created.length) {
                // the constructor of the body, which has every parameter: the one an object of JavaScript is copied with
                created = constructorParameters;
            }
            builder.addMethod(definition.build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                statements.add(TypeScriptStubCalls.superCall(aThis.superRef(), dataSuperclass));
                for (int i = 0; i < constructorParameters.length; i++) {
                    DataProperty property = byName.get(constructorParameters[i].getName());
                    if (property != null) {
                        StatementDef assign = aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(constructorParameters[i].getType())).assign(parameters.get(i));
                        // Java has nothing for a property that a request leaves out, and the property stays as the
                        // class starts it. Where the property may be null, null is a value as any other.
                        statements.add(keepsDefault(constructorParameters[i], property) ? parameters.get(i).isNonNull().doIf(assign) : assign);
                    } else if (exception && isMessage(constructorParameters[i])) {
                        // what the constructor of an error passes on to Error
                        statements.add(aThis.invoke("micronautMessage", TypeDef.VOID, parameters.get(i)));
                    }
                }
                return StatementDef.multi(statements);
            }));
        }
        List<TypeScriptClassElement> subclasses = dataSubclasses(environment, type);
        if (element.isAbstract()) {
            // nothing creates an object of it: an object of a class that extends it is what is copied
            builder.addMethod(MethodDef.builder(TypeScriptStubGenerator.FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter("value", TypeScriptStubGenerator.VALUE).returns(thisType)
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
            conversions.addConverter(builder, thisType, converters, parameter.getName(), parameter.getType());
        }
        for (DataProperty property : properties) {
            conversions.addConverter(builder, thisType, converters, property.field().name(), property.type());
        }
        ParameterElement[] constructorParameters = created;
        String modulePath = environment.modulePath(element.getName());
        // a class the module keeps to itself fails the build once the elements are checked
        String exportName = type.exportName() != null ? type.exportName() : element.getSimpleName();
        // JavaScript makes the copy of an object whose properties the constructor is all given (D39)
        var jsCopy = copiedByJs(element)
            ? TypeScriptDataCopies.add(builder, thisType, modulePath, exportName, constructorParameters, declared -> conversions.converter(declared, 0), this::copiedByJs) : null;
        builder.addMethod(MethodDef.builder(TypeScriptStubGenerator.FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter("value", TypeScriptStubGenerator.VALUE).returns(thisType)
            .buildStatic(parameters -> {
                ExpressionDef value = parameters.get(0);
                List<ExpressionDef> arguments = new ArrayList<>();
                for (ParameterElement parameter : constructorParameters) {
                    arguments.add(TypeScriptStubConversions.read(value, parameter.getName(), parameter.getType(), converters));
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
                                    .assign(TypeScriptStubConversions.read(value, property.field().name(), property.type(), converters)));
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
            builder.addMethod(MethodDef.builder(READ_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC)
                .addParameter("object", TypeScriptStubGenerator.VALUE).addParameter("assigned", JS_ASSIGNED).returns(TypeDef.VOID)
                .build((aThis, parameters) -> {
                    List<StatementDef> statements = new ArrayList<>();
                    for (DataProperty property : properties) {
                        if (!property.field().readonly()) {
                            ExpressionDef value = TypeScriptStubConversions.read(parameters.get(0), property.field().name(), property.type(), converters);
                            TypeDef fieldType = JavaSignatures.sourceSignatureType(property.type());
                            // the type variables of the class are in scope here, where the cast to a bound is not enough
                            statements.add(parameters.get(1).invoke("contains", TypeDef.Primitive.BOOLEAN, ExpressionDef.constant(property.field().name())).isTrue()
                                .doIf(aThis.field(property.javaName(), fieldType)
                                    .assign(property.type() instanceof GenericPlaceholderElement ? value.cast(fieldType) : value)));
                        }
                    }
                    return StatementDef.multi(statements);
                }));
        }
        // The objects being copied for JavaScript, while they are: an object that holds itself, through the
        // objects it holds, would be copied without end, and the copy says so instead. The objects of the class that a
        // thread copies are kept by the thread: two event loops may copy one object at the same time.
        ClassTypeDef owner = JavaTypeNames.of(element.getName());
        builder.addField(FieldDef.builder(COPYING_FIELD, THREAD_LOCAL).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
            .initializer(THREAD_LOCAL.instantiate()).build());
        builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC).addParameter("loop", TypeScriptStubGenerator.JS_EVENT_LOOP).returns(TypeScriptStubGenerator.VALUE)
            .build((aThis, parameters) -> owner.getStaticField(COPYING_FIELD, THREAD_LOCAL).invoke("get", TypeDef.OBJECT).cast(IDENTITY_MAP)
                .newLocal("copying", copying -> StatementDef.multi(
                    // the first copy on the thread makes the map, and is made then
                    copying.isNull().doIf(StatementDef.multi(
                        owner.getStaticField(COPYING_FIELD, THREAD_LOCAL).invoke("set", TypeDef.VOID, IDENTITY_MAP.instantiate()),
                        aThis.invoke(AS_POLYGLOT_VALUE, TypeScriptStubGenerator.VALUE, parameters.get(0)).returning())),
                    copying.invoke("put", TypeDef.OBJECT, aThis, aThis).isNonNull().doIf(
                        ClassTypeDef.of(IllegalStateException.class).instantiate(ExpressionDef.constant("An object of [" + element.getName() + "] holds itself, through the "
                            + "objects it holds, and is copied for JavaScript without end. Data is copied as it passes between Java and TypeScript: "
                            + "keep the reference back out of the data")).doThrow()),
                    StatementDef.doTry(copyForJs(aThis, parameters.get(0), constructorParameters, byName, properties, given, type, modulePath, exportName, exception))
                        .doFinally(copying.invoke("remove", TypeDef.OBJECT, aThis))))));
        return builder.build();
    }

    // The constructor that Jackson Databind creates an object with, which reads the Java type by reflection and knows no
    // name of a parameter: the one with every parameter. Null where Jackson is not there, or needs none.
    private @Nullable ConstructorElement jsonCreator(List<ConstructorElement> constructors) {
        if (environment.java().getClassElement(JSON_CREATOR).isEmpty()) {
            return null;
        }
        ConstructorElement creator = null;
        for (ConstructorElement constructor : constructors) {
            int parameters = constructor.getParameters().length;
            if (parameters > 0 && (creator == null || parameters >= creator.getParameters().length)) {
                creator = constructor;
            }
        }
        return creator;
    }

    // The name that the sources give the property in JSON, on the parameter or on the field, or its own. It is read from the
    // declaration, since the annotation metadata of a parameter is that of a Java type that is only being written here.
    private static String jsonName(ParameterElement parameter, @Nullable DataProperty property) {
        List<Annotation> declared = new ArrayList<>();
        if (parameter.getNativeType() instanceof Parameter written) {
            declared.addAll(written.annotations());
        }
        if (property != null) {
            declared.addAll(property.field().annotations());
        }
        for (Annotation annotation : declared) {
            if (annotation.name().equals(JSON_PROPERTY) && annotation.members().get("value") instanceof String name && !name.isEmpty()) {
                return name;
            }
        }
        return parameter.getName();
    }

    // The data classes that extend a class and can be created, the most derived first and those as far from the class
    // by their names: the order the types are in is another where some of the sources are compiled
    static List<TypeScriptClassElement> dataSubclasses(TypeScriptProcessingEnvironment environment, Type type) {
        Map<TypeScriptClassElement, Integer> depths = new LinkedHashMap<>();
        for (Type candidate : environment.types().values()) {
            if (!candidate.isClass() || candidate.kind() == TypeKind.ABSTRACT_CLASS || candidate.equals(type)) {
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
        subclasses.sort(Comparator.comparing((TypeScriptClassElement subclass) -> -depths.getOrDefault(subclass, 0)).thenComparing(TypeScriptClassElement::getName));
        return subclasses;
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

    // The JavaScript object of the class, with what the Java object holds
    private static StatementDef copyForJs(VariableDef.This aThis, ExpressionDef loop, ParameterElement[] constructorParameters,
                                          Map<String, DataProperty> byName, List<DataProperty> properties, Set<String> given, Type type, String modulePath,
                                          String exportName, boolean exception) {
        List<ExpressionDef> arguments = new ArrayList<>();
        for (ParameterElement parameter : constructorParameters) {
            DataProperty property = byName.get(parameter.getName());
            if (property != null) {
                ExpressionDef argument = TypeScriptStubConversions.written(loop, aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type())), property.type(),
                    property.field().type().propertyPlan());
                // what Java could not start the property as is what the default of the parameter computes
                arguments.add(keepsDefault(parameter, property) && !(property.type().isPrimitive() && !property.type().isArray())
                    ? TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("orDefault", TypeDef.OBJECT, loop, argument) : argument);
            } else {
                arguments.add(exception && isMessage(parameter) ? aThis.invoke("getMessage", TypeDef.STRING) : ExpressionDef.nullValue());
            }
        }
        // A shape has no class in JavaScript: an object of it is a plain object with the properties
        boolean shape = !type.isClass();
        ExpressionDef creation = shape ? loop.invoke("newObject", TypeScriptStubGenerator.VALUE)
            : loop.invoke("exported", TypeScriptStubGenerator.VALUE, ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName))
                .invoke("newInstance", TypeScriptStubGenerator.VALUE, TypeScriptStubGenerator.OBJECT_ARRAY.instantiate(arguments));
        StatementDef newObject = creation
            .newLocal("object", object -> {
                List<StatementDef> statements = new ArrayList<>();
                for (DataProperty property : properties) {
                    // the constructor has what it was given, and sets what the class declares readonly itself
                    if (!shape && (given.contains(property.field().name()) || property.field().readonly())) {
                        continue;
                    }
                    ExpressionDef field = aThis.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type()));
                    StatementDef assign = object.invoke("putMember", TypeDef.VOID, ExpressionDef.constant(property.field().name()),
                        TypeScriptStubConversions.written(loop, field, property.type(), property.field().type().propertyPlan()));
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
            aThis.invoke("micronautThrown", TypeScriptStubGenerator.VALUE, loop).newLocal("thrown", thrown -> thrown.isNonNull().doIf(thrown.returning())),
            newObject);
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
                environment.visitorContext().warn("The method [" + declared.name() + "] of the TypeScript class [" + element.getName()
                    + "] is not one Java can call: the Java type of the class has a method of that name already", method);
                continue;
            }
            if (declared.isAbstract()) {
                builder.addMethod(TypeScriptStubCalls.signature(method, annotations, Modifier.PUBLIC, Modifier.ABSTRACT).build());
                continue;
            }
            // what is returned is copied to Java on the event loop, as what a method of a bean returns is
            ClassElement returned = TypeScriptStubCalls.resultType(method.getReturnType());
            ExpressionDef described;
            if (TypeScriptStubConversions.isCopied(returned)) {
                String field = RESULT_FIELD + results++;
                builder.addField(FieldDef.builder(field, TypeScriptStubGenerator.CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .initializer(conversions.converter(returned, 0)).build());
                described = JavaTypeNames.of(element.getName()).getStaticField(field, TypeScriptStubGenerator.CONVERTER);
            } else {
                described = null;
            }
            if (declared.isStatic()) {
                builder.addMethod(TypeScriptStubCalls.signature(method, annotations, Modifier.PUBLIC, Modifier.STATIC).buildStatic(parameters -> TypeScriptStubCalls.call(method,
                    TypeScriptStubGenerator.JS_RUNTIME.invokeStatic("statics", TypeScriptStubGenerator.JS_BEAN, modulePath, exportName), parameters, described)));
            } else {
                builder.addMethod(TypeScriptStubCalls.signature(method, annotations, Modifier.PUBLIC).build((aThis, parameters) -> TypeScriptStubCalls.call(method,
                    TypeScriptStubGenerator.JS_RUNTIME.invokeStatic("data", TypeScriptStubGenerator.JS_BEAN, aThis, modulePath, exportName), parameters, described)));
            }
        }
    }

    // Every copy of an object is another object to Java, so an object that never changes is equal to one of its class that
    // holds the same, as a record is: a cache or a map finds what it keeps for it. An object that changes is only equal to
    // itself, since what holds it by its hash would lose it.
    private void addEquality(ClassDef.ClassDefBuilder builder, ClassTypeDef thisType, Type type, List<DataProperty> properties) {
        List<Type> chain = dataChain(environment, type);
        for (Type declaring : chain) {
            for (Method method : declaring.methods()) {
                String declared = method.name() + "/" + method.parameters().size();
                if (!method.isStatic() && (declared.equals("equals/1") || declared.equals("hashCode/0")) && environment.isDataMethod(declaring, method)) {
                    // the class says itself what it is equal to
                    return;
                }
            }
        }
        boolean unchanging = !properties.isEmpty() && isUnchanging(chain);
        if (!unchanging && chain.stream().noneMatch(declaring -> isUnchanging(dataChain(environment, declaring)))) {
            return;
        }
        ClassTypeDef arrays = ClassTypeDef.of(Arrays.class);
        ClassTypeDef anyClass = ClassTypeDef.of(Class.class);
        builder.addMethod(MethodDef.builder("equals").addModifiers(Modifier.PUBLIC).addAnnotation(Override.class).addParameter("other", TypeDef.OBJECT.makeNullable()).returns(TypeDef.Primitive.BOOLEAN)
            .build((aThis, parameters) -> {
                ExpressionDef other = parameters.get(0);
                if (!unchanging) {
                    // the class extends one whose objects never change, and its own do
                    return aThis.equalsReferentially(other).returning();
                }
                return StatementDef.multi(
                    other.isNull().doIf(ExpressionDef.falseValue().returning()),
                    aThis.invoke("getClass", anyClass).notEqualsReferentially(other.invoke("getClass", anyClass)).doIf(ExpressionDef.falseValue().returning()),
                    other.cast(thisType).newLocal("compared", compared ->
                        arrays.invokeStatic("deepEquals", TypeDef.Primitive.BOOLEAN, held(aThis, properties), held(compared, properties)).returning()));
            }));
        builder.addMethod(MethodDef.builder("hashCode").addModifiers(Modifier.PUBLIC).addAnnotation(Override.class).returns(TypeDef.Primitive.INT)
            .build((aThis, parameters) -> (unchanging ? arrays.invokeStatic("deepHashCode", TypeDef.Primitive.INT, held(aThis, properties))
                : ClassTypeDef.of(System.class).invokeStatic("identityHashCode", TypeDef.Primitive.INT, aThis)).returning()));
    }

    private static ExpressionDef held(ExpressionDef object, List<DataProperty> properties) {
        return TypeDef.array(TypeDef.OBJECT).instantiate(properties.stream()
            .map(property -> object.field(property.javaName(), JavaSignatures.sourceSignatureType(property.type())).cast(TypeDef.OBJECT)).toList());
    }

    // Whether nothing assigns a field of an object once it is created. An error is what was thrown, and no value.
    private boolean isUnchanging(List<Type> chain) {
        return chain.stream().allMatch(declaring -> !environment.isException(declaring)
            && declaring.methods().stream().noneMatch(TypeScriptProcessingEnvironment::isInjectionHook)
            && declaring.fields().stream().allMatch(field -> field.isStatic() || field.readonly()))
            && chain.stream().anyMatch(declaring -> declaring.fields().stream().anyMatch(field -> !field.isStatic()));
    }

    // How a conversion starts, whatever the class: nothing is nothing, a Java object of the class that went to
    // JavaScript and comes back is the object it was, and an object of a class that extends this one is copied as
    // that class, the most derived first
    private List<StatementDef> received(ExpressionDef value, ClassTypeDef thisType, List<TypeScriptClassElement> subclasses) {
        List<StatementDef> statements = new ArrayList<>();
        statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("isNull", TypeDef.Primitive.BOOLEAN, value).isTrue().doIf(ExpressionDef.nullValue().returning()));
        statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("hostObject", TypeDef.OBJECT, value, new ExpressionDef.Constant(TypeScriptStubGenerator.CLASS, thisType))
            .newLocal("host", host -> host.isNonNull().doIf(host.cast(thisType).returning())));
        for (TypeScriptClassElement subclass : subclasses) {
            Type declared = subclass.getNativeType();
            ClassTypeDef subclassType = JavaTypeNames.of(subclass.getName());
            statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("isInstance", TypeDef.Primitive.BOOLEAN, value,
                    ExpressionDef.constant(environment.modulePath(subclass.getName())),
                    ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : subclass.getSimpleName()))
                .isTrue().doIf(subclassType.invokeStatic(TypeScriptStubGenerator.FROM_POLYGLOT_VALUE, subclassType, value).returning()));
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
        ParameterElement[] widest = ParameterElement.ZERO_PARAMETER_ELEMENTS;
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

    // The properties of a data class, those of the first class of its chain first. They are read from the fields as
    // declared: the property elements cannot be asked while the Java types are still being written.
    private static List<DataProperty> dataProperties(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        Map<String, DataProperty> properties = new LinkedHashMap<>();
        for (Type declaring : dataChain(environment, element.getNativeType())) {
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

    // The data classes that a class is made of, itself the last
    private static List<Type> dataChain(TypeScriptProcessingEnvironment environment, Type type) {
        List<Type> chain = new ArrayList<>();
        Type current = type;
        for (int depth = 0; current != null && environment.isData(current) && depth < 64; depth++) {
            chain.add(0, current);
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
        }
        return chain;
    }

    // Whether the Java copy of an object keeps a field the class keeps to itself: one of a type a copy can hold,
    // which is a value, an enum, data, or a list, a map or an optional of those
    private static boolean isKept(ClassElement type, int depth) {
        if (type.getArrayDimensions() > 0 || type instanceof GenericPlaceholderElement || depth > 8) {
            return false;
        }
        if (type.isPrimitive() || TypeScriptStubGenerator.SCALARS.contains(type.getName())) {
            return true;
        }
        if (type instanceof TypeScriptClassElement declared) {
            return declared.isData() || declared.getNativeType().isEnum();
        }
        if (!TypeScriptStubGenerator.CONTAINERS.contains(type.getName()) || type.getTypeArguments().isEmpty()) {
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

    // Whether a property keeps what the class starts it as where its constructor parameter is given nothing
    private static boolean keepsDefault(ParameterElement parameter, DataProperty property) {
        return TypeScriptStubCalls.isDefaulted(parameter) && !property.field().type().nullable();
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
