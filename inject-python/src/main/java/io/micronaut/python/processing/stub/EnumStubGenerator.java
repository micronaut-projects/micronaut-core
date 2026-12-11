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
package io.micronaut.python.processing.stub;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.python.processing.PythonStubGenerator;
import io.micronaut.python.processing.element.AbstractPythonClassElement;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Generates enum stubs and Micronaut {@code TypeConverter} implementations for Python enums.
 *
 * @since 5.3.1
 */
@Internal
public final class EnumStubGenerator {

    private static final String BY_NAME_FIELD = "BY_NAME";

    private EnumStubGenerator() {
    }

    /**
     * Build the Java {@link EnumDef} stub for a Python enum class.
     *
     * @param stubGenerator The owning stub generator
     * @param classElement The Python enum element
     * @param context The visitor context
     * @return The generated enum definition
     */
    public static EnumDef buildEnumDef(PythonStubGenerator stubGenerator,
                                       AbstractPythonClassElement classElement,
                                       VisitorContext context) {
        ClassTypeDef thisType = JavaSignatures.javaClassType(classElement);
        FieldDef pythonClassReference = PythonStubGenerator.pythonClassReferenceField("__PYTHON_CLASS_REFERENCE", classElement);
        EnumDef.EnumDefBuilder enumBuilder = EnumDef.builder(PythonStubGenerator.stubBuilderName(classElement))
            .addModifiers(Modifier.PUBLIC)
            .addAnnotation(io.micronaut.core.annotation.Vetoed.class)
            .addAnnotation(PythonStubGenerator.pythonClassAnnotation(classElement))
            .addSuperinterface(ClassTypeDef.of("io.micronaut.context.python.PooledValueCoercible"));
        enumBuilder.addField(pythonClassReference);
        stubGenerator.copyRuntimeAnnotations(classElement, enumBuilder, ElementType.TYPE, classElement.getName(), context);
        List<String> enumConstants = classElement instanceof EnumElement enumElement ? enumElement.values() : List.of();
        for (String enumConstant : enumConstants) {
            enumBuilder.addEnumConstant(enumConstant);
        }
        enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.AS_POLYGLOT_VALUE)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .returns(PythonStubGenerator.POLYGLOT_VALUE)
            .build((aThis, parameters) -> PythonStubGenerator.PYTHON_CONTEXT_RUNTIME.invokeStatic(
                PythonStubGenerator.ENUM_VALUE,
                PythonStubGenerator.POLYGLOT_VALUE,
                PythonStubGenerator.pythonClassReference(classElement, pythonClassReference),
                aThis.invoke("name", TypeDef.STRING)
            ).returning()));
        enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.AS_POLYGLOT_VALUE)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .addParameter(PythonStubGenerator.POLYGLOT_CONTEXT)
            .returns(PythonStubGenerator.POLYGLOT_VALUE)
            .build((aThis, parameters) -> PythonStubGenerator.PYTHON_COERCION.invokeStatic(
                "coercePooledValue",
                PythonStubGenerator.POLYGLOT_VALUE,
                aThis,
                parameters.getFirst()
            ).returning()));
        enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.RECONSTRUCT_POLYGLOT_VALUE)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .addParameter(PythonStubGenerator.POLYGLOT_CONTEXT)
            .returns(PythonStubGenerator.POLYGLOT_VALUE)
            .build((aThis, parameters) -> PythonStubGenerator.PYTHON_CONTEXT_RUNTIME.invokeStatic(
                PythonStubGenerator.ENUM_VALUE,
                PythonStubGenerator.POLYGLOT_VALUE,
                parameters.getFirst(),
                PythonStubGenerator.pythonClassReference(classElement, pythonClassReference),
                aThis.invoke("name", TypeDef.STRING)
            ).returning()));
        enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.FROM_POLYGLOT_VALUE)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter(PythonStubGenerator.POLYGLOT_VALUE)
            .returns(thisType)
            .build((aThis, methodParameters) -> PythonStubGenerator.PYTHON_CONVERSION.invokeStatic(
                PythonStubGenerator.CONVERT_VALUE,
                thisType,
                methodParameters.get(0),
                thisType.getStaticField(PythonStubGenerator.CLASS_FIELD, TypeDef.CLASS)
            ).returning()));
        Set<String> addedMethodNames = new LinkedHashSet<>();
        MethodElement jsonValueMethod = enumJsonValueMethod(classElement);
        List<MethodElement> enumMethods = classElement.getEnclosedElements(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.onlyInstance().onlyDeclared());
        PythonStubGenerator.addReferencedPythonClassReferenceFields(enumBuilder, classElement, enumMethods);
        for (MethodElement methodElement : enumMethods) {
            stubGenerator.addEnumBridgeMethod(methodElement, classElement, enumBuilder, context, addedMethodNames);
        }
        if (jsonValueMethod != null && !PythonStubGenerator.TO_STRING_METHOD.equals(jsonValueMethod.getName()) && addedMethodNames.add(PythonStubGenerator.TO_STRING_METHOD_KEY)) {
            enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.TO_STRING_METHOD)
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.STRING)
                .build((aThis, parameters) -> aThis.invoke(jsonValueMethod.getName(), TypeDef.STRING).returning()));
        } else if (jsonValueMethod == null && addedMethodNames.add(PythonStubGenerator.TO_STRING_METHOD_KEY)) {
            enumBuilder.addMethod(MethodDef.builder("jsonValue")
                .addAnnotation("com.fasterxml.jackson.annotation.JsonValue")
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.STRING)
                .build((aThis, parameters) -> aThis.invoke("name", TypeDef.STRING).returning()));
            enumBuilder.addMethod(MethodDef.builder(PythonStubGenerator.TO_STRING_METHOD)
                .addAnnotation(Override.class)
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.STRING)
                // the value of a member need not be a string (class Priority(Enum): LOW = 1, an IntEnum):
                // rendered as the type converter renders it, not read as a string
                .build((aThis, parameters) -> PythonStubGenerator.PYTHON_CONVERSION.invokeStatic(
                    "enumStringValue", TypeDef.STRING, aThis.invoke(PythonStubGenerator.AS_POLYGLOT_VALUE, PythonStubGenerator.POLYGLOT_VALUE)).returning()));
        }
        return enumBuilder.build();
    }

    /**
     * Build a Micronaut {@code TypeConverter<CharSequence, E>} singleton matching a constant by its name, looked up
     * in Java, or its value, read through GraalPy, the first constant in declaration order winning.
     *
     * @param classElement The Python enum element
     * @return The generated converter class definition
     */
    public static ClassDef buildEnumConverterDef(AbstractPythonClassElement classElement) {
        ClassTypeDef thisType = JavaSignatures.javaClassType(classElement);
        String converterName = classElement.getName() + "TypeConverter";
        ClassTypeDef converterType = ClassTypeDef.of(converterName);
        TypeDef typeConverterType = TypeDef.parameterized(
            ClassTypeDef.of("io.micronaut.core.convert.TypeConverter"),
            ClassTypeDef.of(CharSequence.class),
            thisType
        );
        ClassTypeDef mapType = ClassTypeDef.of(Map.class);
        TypeDef byNameMapType = TypeDef.parameterized(mapType, TypeDef.STRING, thisType);
        List<String> enumConstants = classElement instanceof EnumElement enumElement ? enumElement.values() : List.of();
        ExpressionDef initializer;
        if (enumConstants.isEmpty()) {
            initializer = mapType.invokeStatic("of", byNameMapType);
        } else {
            ClassTypeDef entryType = ClassTypeDef.of("java.util.Map.Entry");
            List<ExpressionDef> entries = new ArrayList<>(enumConstants.size());
            for (String enumConstant : enumConstants) {
                entries.add(mapType.invokeStatic(
                    "entry",
                    TypeDef.parameterized(entryType, TypeDef.STRING, thisType),
                    ExpressionDef.constant(enumConstant),
                    thisType.getStaticField(enumConstant, thisType)
                ));
            }
            initializer = mapType.invokeStatic("ofEntries", byNameMapType, entries);
        }
        ClassDef.ClassDefBuilder builder = ClassDef.builder(converterName)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(ClassTypeDef.of("jakarta.inject.Singleton"))
            .addSuperinterface(typeConverterType);
        builder.addField(FieldDef.builder(BY_NAME_FIELD)
            .ofType(byNameMapType)
            .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
            .initializer(initializer)
            .build());
        builder.addMethod(MethodDef.builder(PythonStubGenerator.CONVERT_METHOD)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC)
            .addParameter("object", ClassTypeDef.of(CharSequence.class))
            .addParameter("targetType", TypeDef.parameterized(Class.class, thisType))
            .addParameter("context", ClassTypeDef.of("io.micronaut.core.convert.ConversionContext"))
            .returns(TypeDef.parameterized(Optional.class, thisType))
            .build((aThis, methodParameters) -> enumConverterBody(
                classElement, thisType, converterType, byNameMapType, enumConstants, methodParameters.getFirst())));
        return builder.build();
    }

    private static StatementDef enumConverterBody(AbstractPythonClassElement classElement,
                                                  ClassTypeDef thisType,
                                                  ClassTypeDef converterType,
                                                  TypeDef byNameMapType,
                                                  List<String> enumConstants,
                                                  VariableDef.MethodParameter object) {
        ClassTypeDef optionalClass = ClassTypeDef.of(Optional.class);
        TypeDef optionalReturn = TypeDef.parameterized(Optional.class, thisType);
        StatementDef emptyReturn = optionalClass.invokeStatic("empty", optionalReturn).returning();
        StatementDef nullReturn = object.isNull().doIf(emptyReturn);
        // a constant matches by its name or its value, the first in declaration order winning: the constant
        // the name looks up is returned only once the values of the constants declared before it did not match
        // (FIRST = "SECOND" then SECOND = "other" converts "SECOND" to FIRST), so a name declared first takes
        // no call into Python
        StatementDef lookup = converterType.getStaticField(BY_NAME_FIELD, byNameMapType)
            .invoke("get", thisType, object.invoke("toString", TypeDef.STRING))
            .newLocal("byName", byName -> StatementDef.multi(
                declarationOrderMatches(classElement, thisType, enumConstants, object, byName, optionalReturn, emptyReturn)));
        return StatementDef.multi(nullReturn, lookup);
    }

    private static List<StatementDef> declarationOrderMatches(AbstractPythonClassElement classElement,
                                                              ClassTypeDef thisType,
                                                              List<String> enumConstants,
                                                              VariableDef.MethodParameter object,
                                                              VariableDef byName,
                                                              TypeDef optionalReturn,
                                                              StatementDef emptyReturn) {
        ClassTypeDef optionalClass = ClassTypeDef.of(Optional.class);
        List<StatementDef> statements = new ArrayList<>(enumConstants.size() * 2 + 1);
        for (String enumConstant : enumConstants) {
            ExpressionDef enumName = ExpressionDef.constant(enumConstant);
            ExpressionDef enumValue = PythonStubGenerator.PYTHON_CONVERSION.invokeStatic(
                "enumStringValue",
                TypeDef.STRING,
                PythonStubGenerator.PYTHON_CONTEXT_RUNTIME.invokeStatic(
                    PythonStubGenerator.ENUM_VALUE,
                    PythonStubGenerator.POLYGLOT_VALUE,
                    PythonStubGenerator.pythonClassReference(classElement, classElement),
                    enumName
                )
            );
            ExpressionDef enumField = thisType.getStaticField(enumConstant, thisType);
            StatementDef returnMatch = optionalClass.invokeStatic("of", optionalReturn, enumField).returning();
            statements.add(byName.equalsReferentially(enumField).doIf(returnMatch));
            statements.add(enumValue.invoke("contentEquals", TypeDef.Primitive.BOOLEAN, object).isTrue().doIf(returnMatch));
        }
        statements.add(emptyReturn);
        return statements;
    }

    private static @Nullable MethodElement enumJsonValueMethod(ClassElement classElement) {
        for (MethodElement methodElement : classElement.getEnclosedElements(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.onlyInstance().onlyDeclared())) {
            if (methodElement.hasAnnotation("com.fasterxml.jackson.annotation.JsonValue")
                && methodElement.getParameters().length == 0
                && String.class.getName().equals(methodElement.getReturnType().getName())) {
                return methodElement;
            }
        }
        return null;
    }
}
