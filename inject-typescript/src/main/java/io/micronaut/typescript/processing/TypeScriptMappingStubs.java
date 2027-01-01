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
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Generates target-type mapping beans ({@code JsClassMapping}, {@code JsEnumMapping}, {@code JsExceptionMapping},
 * {@code JsJavaBaseMapping}) and the {@code fromPolyglotValue} handover factory for TypeScript classes.
 */
@Internal
final class TypeScriptMappingStubs {

    /** What the bean that converts to a type is named, after the name of the type. */
    static final String MAPPING_SUFFIX = "TargetTypeMapping";

    /** Has a bean of the run time in the bootstrap context too, which reads the configuration of an application. */
    static final ClassTypeDef BOOTSTRAP_CONTEXT_COMPATIBLE = ClassTypeDef.of("io.micronaut.context.annotation.BootstrapContextCompatible");

    private static final String IS_INSTANCE = "isInstance";
    private static final String VALUE_PARAMETER = "value";
    private static final ClassTypeDef TARGET_TYPE_MAPPING = ClassTypeDef.of("io.micronaut.context.polyglot.TargetTypeMapping");
    private static final ClassTypeDef JS_EXCEPTION_MAPPING = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsExceptionMapping");
    private static final ClassTypeDef JS_JAVA_BASE_MAPPING = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsJavaBaseMapping");
    private static final ClassTypeDef JS_CLASS_MAPPING = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsClassMapping");

    private final TypeScriptProcessingEnvironment environment;
    private final Predicate<ClassElement> handedOver;

    TypeScriptMappingStubs(TypeScriptProcessingEnvironment environment, Predicate<ClassElement> handedOver) {
        this.environment = environment;
        this.handedOver = handedOver;
    }

    /**
     * The bean that converts to a type, in every context that may run TypeScript.
     *
     * @param typeName The name of the generated type
     * @param mappingInterface What the bean implements
     * @param generatedType The generated type
     * @return The builder of the bean
     */
    static ClassDef.ClassDefBuilder mapping(String typeName, ClassTypeDef mappingInterface, ClassTypeDef generatedType) {
        return GuestConversions.targetTypeMapping(typeName + MAPPING_SUFFIX, mappingInterface, generatedType)
            .addAnnotation(BOOTSTRAP_CONTEXT_COMPATIBLE);
    }

    /**
     * The bean that tells the run time how an enum value of JavaScript becomes the Java enum constant.
     *
     * @param type An enum of the sources
     * @return The mapping bean definition
     */
    static ClassDef enumMappingType(Type type) {
        return TypeScriptEnumStubs.mappingType(type);
    }

    /**
     * The bean that tells the run time how an object of JavaScript handed to a Java method becomes the Java type of
     * a data class: by the {@code fromPolyglotValue} of that type. The Java processor of the compilation writes its
     * bean definition, so the run time finds every data class of an application by asking the context.
     *
     * @param element A data class or exception element
     * @return The mapping bean definition
     */
    ClassDef mappingType(TypeScriptClassElement element) {
        ClassTypeDef dataType = JavaTypeNames.of(element.getName());
        Type declared = element.getNativeType();
        boolean exception = environment.isException(declared);
        // an exported class can be asked whether an object is one of its own; an interface or a type alias cannot
        boolean known = exception || declared.isClass() && declared.exportName() != null;
        ClassDef.ClassDefBuilder mapping = mapping(element.getName(),
            exception ? JS_EXCEPTION_MAPPING : known ? JS_CLASS_MAPPING : TARGET_TYPE_MAPPING, dataType);
        if (known) {
            // how the run time knows an object of the class: an error when one is thrown, and data that is handed to
            // a Java method which declares no type for it
            mapping.addMethod(MethodDef.builder(IS_INSTANCE).addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of(VALUE_PARAMETER, TypeScriptStubGenerator.VALUE)).returns(TypeDef.Primitive.BOOLEAN)
                .build((aThis, parameters) -> TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic(IS_INSTANCE, TypeDef.Primitive.BOOLEAN, parameters.get(0),
                    ExpressionDef.constant(environment.modulePath(element.getName())),
                    ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName())).returning()));
            TypeScriptLaterSubclasses.declare(mapping, declared, environment);
        }
        return mapping.build();
    }

    /**
     * The bean that tells the run time how an object of a class that is not data becomes the Java type of the class
     * where TypeScript hands it to a Java method: by the {@code fromPolyglotValue} of that type, which gives the
     * Java object that stands for that one JavaScript object. It serves a Java method that declares the type, one of
     * the interfaces the class implements, a Java class it extends, or no more than {@code Object}.
     *
     * @param element A non-data class element
     * @return The mapping bean definition
     */
    ClassDef objectMappingType(TypeScriptClassElement element) {
        ClassTypeDef type = JavaTypeNames.of(element.getName());
        Type declared = element.getNativeType();
        boolean adopts = element.javaBase() != null && !element.isAbstract();
        ClassDef.ClassDefBuilder mapping = mapping(element.getName(), adopts ? JS_JAVA_BASE_MAPPING : JS_CLASS_MAPPING, type);
        if (adopts) {
            // how TypeScript creates an object of the class with new: the Java object is created for it
            mapping.addMethod(MethodDef.builder("isClass").addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of("type", TypeScriptStubGenerator.VALUE)).returns(TypeDef.Primitive.BOOLEAN)
                .build((aThis, parameters) -> TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("isClass", TypeDef.Primitive.BOOLEAN, parameters.get(0),
                    ExpressionDef.constant(environment.modulePath(element.getName())), ExpressionDef.constant(declared.exportName())).returning()));
            mapping.addMethod(MethodDef.builder("adopt").addModifiers(Modifier.PUBLIC)
                .addParameter(ParameterDef.of("object", TypeScriptStubGenerator.VALUE)).addParameter(ParameterDef.of("arguments", TypeScriptStubGenerator.VALUE)).returns(type)
                .build((aThis, parameters) -> type.invokeStatic(TypeScriptStubGenerator.ADOPT, type, parameters.get(0), parameters.get(1)).returning()));
        }
        mapping.addMethod(MethodDef.builder(IS_INSTANCE).addModifiers(Modifier.PUBLIC).addParameter(ParameterDef.of(VALUE_PARAMETER, TypeScriptStubGenerator.VALUE)).returns(TypeDef.Primitive.BOOLEAN)
            .build((aThis, parameters) -> TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic(IS_INSTANCE, TypeDef.Primitive.BOOLEAN, parameters.get(0),
                ExpressionDef.constant(environment.modulePath(element.getName())),
                ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName())).returning()));
        Map<String, ClassElement> assignable = new LinkedHashMap<>();
        for (ClassElement current = element; current != null; current = current.getSuperType().orElse(null)) {
            collectInterfaces(current, assignable);
            if (!(current instanceof TypeScriptClassElement) && !current.getName().equals(Object.class.getName())) {
                // a Java class it extends: the object is handed over as its Java object where Java takes that class,
                // as when a method returns this as the Java class
                assignable.putIfAbsent(current.getName(), current);
            }
        }
        if (!assignable.isEmpty()) {
            List<ExpressionDef> literals = new ArrayList<>();
            assignable.values().forEach(target -> literals.add(TypeScriptStubConversions.classLiteral(target)));
            mapping.addMethod(MethodDef.builder("assignableTargetTypes").addModifiers(Modifier.PUBLIC).returns(TypeScriptStubGenerator.CLASS.array())
                .build((aThis, parameters) -> TypeScriptStubGenerator.CLASS.array().instantiate(literals).returning()));
        }
        TypeScriptLaterSubclasses.declare(mapping, declared, environment);
        return mapping.build();
    }

    // Gives the Java object that stands for a JavaScript object of the class: the bean whose object it is, what Java
    // was handed for it before, or a new object of the generated type that calls this one JavaScript object
    MethodDef fromJavaScriptObject(TypeScriptClassElement element) {
        ClassTypeDef thisType = JavaTypeNames.of(element.getName());
        Type declared = element.getNativeType();
        // A class its module keeps to itself cannot be asked whether an object is one of its own. An object a method
        // declares to be of the class is taken to be one, which the compiler has checked.
        // An object of a class that extends a Java class is never without its Java object, so none is created here.
        boolean created = declared.kind() != TypeKind.ABSTRACT_CLASS && element.javaBase() == null;
        return MethodDef.builder(TypeScriptStubGenerator.FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter(ParameterDef.of(VALUE_PARAMETER, TypeScriptStubGenerator.VALUE)).returns(thisType)
            .buildStatic(parameters -> {
                ExpressionDef value = parameters.get(0);
                List<StatementDef> statements = new ArrayList<>();
                statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("isNull", TypeDef.Primitive.BOOLEAN, value).isTrue().doIf(ExpressionDef.nullValue().returning()));
                statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("javaObject", TypeDef.OBJECT, value, new ExpressionDef.Constant(TypeScriptStubGenerator.CLASS, thisType))
                    .newLocal("known", known -> known.isNonNull().doIf(known.cast(thisType).returning())));
                for (TypeScriptClassElement subclass : TypeScriptDataStubs.dataSubclasses(environment, declared)) {
                    Type extending = subclass.getNativeType();
                    if (!handedOver.test(subclass) || extending.exportName() == null) {
                        continue;
                    }
                    ClassTypeDef subclassType = JavaTypeNames.of(subclass.getName());
                    statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic(IS_INSTANCE, TypeDef.Primitive.BOOLEAN, value,
                            ExpressionDef.constant(environment.modulePath(subclass.getName())), ExpressionDef.constant(extending.exportName()))
                        .isTrue().doIf(subclassType.invokeStatic(TypeScriptStubGenerator.FROM_POLYGLOT_VALUE, subclassType, value).returning()));
                }
                statements.add(TypeScriptLaterSubclasses.asked(value, thisType));
                if (created) {
                    statements.add(thisType.instantiate(TypeScriptStubGenerator.MARKER.getStaticField("BY_SUBCLASS", TypeScriptStubGenerator.MARKER))
                        .newLocal("standsFor", standsFor -> StatementDef.multi(
                            standsFor.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).assign(TypeScriptStubGenerator.JS_BEAN.invokeStatic("ofObject", TypeScriptStubGenerator.JS_BEAN, value,
                                ExpressionDef.constant(environment.modulePath(element.getName())),
                                ExpressionDef.constant(declared.exportName() != null ? declared.exportName() : element.getSimpleName()), standsFor)),
                            standsFor.returning())));
                } else {
                    // a class that cannot be created, or that its module keeps to itself: as the engine converts it
                    statements.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("asType", TypeDef.OBJECT, value, new ExpressionDef.Constant(TypeScriptStubGenerator.CLASS, thisType)).cast(thisType).returning());
                }
                return StatementDef.multi(statements);
            });
    }

    private static void collectInterfaces(ClassElement type, Map<String, ClassElement> interfaces) {
        for (ClassElement implemented : type.getInterfaces()) {
            if (!implemented.getName().equals(TypeScriptClassElement.JS_BEAN_HOLDER) && interfaces.putIfAbsent(implemented.getName(), implemented) == null) {
                collectInterfaces(implemented, interfaces);
            }
        }
    }
}
