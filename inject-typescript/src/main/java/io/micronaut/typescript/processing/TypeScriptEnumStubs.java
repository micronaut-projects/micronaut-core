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
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.JavaNames;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.util.Locale;

/**
 * Writes the Java enum of an {@code enum} of TypeScript. A member is a string or a number in JavaScript, which the
 * constant keeps: it is what JavaScript is handed for the constant, and what the constant is found by where
 * JavaScript hands the member to Java.
 */
@Internal
final class TypeScriptEnumStubs {

    /** What the bean that finds a constant for a piece of text is named, after the name of the enum. */
    static final String CONVERTER_SUFFIX = "TypeConverter";

    private static final String RUNTIME_PACKAGE = "io.micronaut.context.typescript.";
    private static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    private static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConversions");
    private static final ClassTypeDef JS_ENUM = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEnum");
    private static final ClassTypeDef JS_ENUM_MAPPING = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEnumMapping");
    private static final String JS_VALUE = "jsValue";
    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    private static final String JSON_VALUE = "com.fasterxml.jackson.annotation.JsonValue";
    private static final String SERDE_VALUE = "io.micronaut.serde.config.annotation.SerdeConfig$SerValue";
    private static final String EXECUTABLE = "io.micronaut.context.annotation.Executable";
    private static final ClassTypeDef TYPE_CONVERTER = ClassTypeDef.of("io.micronaut.core.convert.TypeConverter");
    private static final ClassTypeDef CONVERSION_CONTEXT = ClassTypeDef.of("io.micronaut.core.convert.ConversionContext");
    private static final ClassTypeDef CHAR_SEQUENCE = ClassTypeDef.of(CharSequence.class);
    private static final ClassTypeDef OPTIONAL = ClassTypeDef.of(java.util.Optional.class);

    private TypeScriptEnumStubs() {
    }

    /**
     * Writes the Java enum. The value of a member is also what stands for the constant outside the application: it
     * is what JSON says, where the application writes JSON with Micronaut Serialization or with Jackson, and what
     * the constant is as a string, which is how it is written into a URL.
     *
     * @param type An enum of the sources
     * @param environment The types of the compilation
     * @return The Java enum, whose constants keep the values of the members
     */
    static EnumDef enumType(Type type, TypeScriptProcessingEnvironment environment) {
        ClassTypeDef thisType = JavaTypeNames.of(type.qualifiedName());
        TypeDef valueType = valueType(type);
        FieldDef value = FieldDef.builder(JS_VALUE, valueType).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();
        EnumDef.EnumDefBuilder builder = EnumDef.builder(type.qualifiedName()).addModifiers(Modifier.PUBLIC).addSuperinterface(JS_ENUM)
            .addField(value).addAllFieldsConstructor(Modifier.PRIVATE);
        for (String constant : type.enumConstants()) {
            if (!constant.equals(constant.toUpperCase(Locale.ROOT))) {
                // the members kept the names they are written with, since two of them are one name in upper case
                environment.visitorContext().fail("The enum [" + type.qualifiedName() + "] has members that Java cannot tell apart: a constant of Java is written in upper "
                    + "case, and so is [" + constant + "] the same constant as another member. Rename one of the two", environment.classElement(type));
                continue;
            }
            if (!JavaNames.isIdentifier(constant) || SourceVersion.isKeyword(constant)) {
                environment.visitorContext().fail("The member [" + constant + "] of the enum [" + type.qualifiedName() + "] has a name that no constant of Java can have. "
                    + "Give it one of letters, digits and underscores", environment.classElement(type));
                continue;
            }
            if (!type.memberDefaults().containsKey(constant)) {
                environment.visitorContext().warn("The member [" + constant + "] of the enum [" + type.qualifiedName() + "] has a value the compiler works out only when the "
                    + "application runs. Java takes the value to be the name of the constant, which is wrong unless it is. Give the member a value the compiler knows",
                    environment.classElement(type));
            }
            builder.addEnumConstant(constant, ExpressionDef.constant(value(type, constant)));
        }
        MethodDef.MethodDefBuilder read = MethodDef.builder(JS_VALUE).addModifiers(Modifier.PUBLIC).overrides().returns(valueType);
        // The annotations are those of the generated type itself, which the Java compiler reads as it does those of
        // a Java source: an enum of TypeScript has no place for a decorator, so there is nothing to carry over
        if (environment.java().getClassElement(JSON_VALUE).isPresent()) {
            read.addAnnotation(JSON_VALUE);
        }
        if (environment.java().getClassElement(SERDEABLE).isPresent() && environment.java().getClassElement(SERDE_VALUE).isPresent()) {
            // What the processor of Micronaut Serialization makes of the annotation of Jackson, said here as well:
            // the build of a TypeScript source set need not run that processor
            builder.addAnnotation(SERDEABLE);
            read.addAnnotation(EXECUTABLE);
            read.addAnnotation(ClassTypeDef.of(SERDE_VALUE.replace('$', '.')));
        }
        builder.addMethod(read.build((aThis, parameters) -> aThis.field(value).returning()));
        builder.addMethod(MethodDef.builder("toString").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.STRING)
            .build((aThis, parameters) -> ClassTypeDef.of(String.class).invokeStatic("valueOf", TypeDef.STRING, aThis.field(value).cast(TypeDef.OBJECT)).returning()));
        builder.addMethod(MethodDef.builder(GuestConversions.FROM_POLYGLOT_VALUE).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter(ParameterDef.of("value", VALUE)).returns(thisType)
            .build((aThis, parameters) -> JS_CONVERSIONS.invokeStatic("enumOf", TypeDef.OBJECT, parameters.get(0), thisType.invokeStatic("values", thisType.array()))
                .cast(thisType).returning()));
        return builder.build();
    }

    /**
     * @param type An enum of the sources
     * @return The bean that tells the run time how a Java method that declares the enum is handed a member
     */
    static ClassDef mappingType(Type type) {
        return GuestConversions.targetTypeMapping(type.qualifiedName() + TypeScriptMappingStubs.MAPPING_SUFFIX, JS_ENUM_MAPPING, JavaTypeNames.of(type.qualifiedName())).build();
    }

    /**
     * @param type An enum of the sources
     * @return The bean that finds the constant for a piece of text, such as a variable of a URL or a value of the
     *     configuration: by the value of the member, and otherwise by the name of the constant
     */
    static ClassDef converterType(Type type) {
        ClassTypeDef thisType = JavaTypeNames.of(type.qualifiedName());
        TypeDef found = TypeDef.parameterized(OPTIONAL, thisType);
        return ClassDef.builder(type.qualifiedName() + CONVERTER_SUFFIX).addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(ClassTypeDef.of("jakarta.inject.Singleton"))
            .addSuperinterface(TypeDef.parameterized(TYPE_CONVERTER, CHAR_SEQUENCE, thisType))
            .addMethod(MethodDef.builder("convert").addModifiers(Modifier.PUBLIC).overrides()
                .addParameter(ParameterDef.of("text", CHAR_SEQUENCE))
                .addParameter(ParameterDef.of("targetType", TypeDef.parameterized(ClassTypeDef.of(Class.class), thisType)))
                .addParameter(ParameterDef.of("context", CONVERSION_CONTEXT))
                .returns(found)
                .build((aThis, parameters) -> OPTIONAL.invokeStatic("ofNullable", found,
                    JS_CONVERSIONS.invokeStatic("enumOfText", TypeDef.OBJECT, parameters.get(0), thisType.invokeStatic("values", thisType.array())).cast(thisType)).returning()))
            .build();
    }

    // The Java type of the values: a string or a whole number where every member is one, and otherwise any number
    // or any value
    private static TypeDef valueType(Type type) {
        boolean strings = true;
        boolean ints = true;
        boolean numbers = true;
        for (String constant : type.enumConstants()) {
            Object value = value(type, constant);
            strings &= value instanceof String;
            ints &= value instanceof Integer;
            numbers &= value instanceof Number;
        }
        if (strings) {
            return TypeDef.STRING;
        }
        if (ints && !type.enumConstants().isEmpty()) {
            return ClassTypeDef.of(Integer.class);
        }
        return numbers && !type.enumConstants().isEmpty() ? ClassTypeDef.of(Number.class) : TypeDef.OBJECT;
    }

    // What a member is in JavaScript: a string, or a number, which is an int where it is a whole one. A member whose
    // value the compiler does not know at build time is taken to be its name.
    static Object value(Type type, String constant) {
        Object value = type.memberDefaults().get(constant);
        if (value instanceof Number number) {
            double asDouble = number.doubleValue();
            // Integer.MIN_VALUE is an int, whose magnitude is one more than the largest
            if (asDouble == Math.rint(asDouble) && asDouble >= Integer.MIN_VALUE && asDouble <= Integer.MAX_VALUE) {
                return (int) asDouble;
            }
            return asDouble;
        }
        return value instanceof String ? value : constant;
    }
}
