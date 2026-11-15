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
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;

import javax.lang.model.element.Modifier;

/**
 * Writes the Java enum of an {@code enum} of TypeScript. A member is a string or a number in JavaScript, which the
 * constant keeps: it is what JavaScript is handed for the constant, and what the constant is found by where
 * JavaScript hands the member to Java.
 */
@Internal
final class TypeScriptEnumStubs {

    private static final String RUNTIME_PACKAGE = "io.micronaut.context.typescript.";
    private static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    private static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConversions");
    private static final ClassTypeDef JS_ENUM = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEnum");
    private static final ClassTypeDef JS_ENUM_MAPPING = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEnumMapping");
    private static final String JS_VALUE = "jsValue";

    private TypeScriptEnumStubs() {
    }

    /**
     * @param type An enum of the sources
     * @return The Java enum, whose constants keep the values of the members
     */
    static EnumDef enumType(Type type) {
        ClassTypeDef thisType = ClassTypeDef.of(type.qualifiedName());
        FieldDef value = FieldDef.builder(JS_VALUE, TypeDef.OBJECT).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();
        EnumDef.EnumDefBuilder builder = EnumDef.builder(type.qualifiedName()).addModifiers(Modifier.PUBLIC).addSuperinterface(JS_ENUM)
            .addField(value).addAllFieldsConstructor(Modifier.PRIVATE);
        for (String constant : type.enumConstants()) {
            builder.addEnumConstant(constant, ExpressionDef.constant(value(type, constant)));
        }
        builder.addMethod(MethodDef.builder(JS_VALUE).addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.OBJECT)
            .build((aThis, parameters) -> aThis.field(value).returning()));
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
        return GuestConversions.targetTypeMapping(type.qualifiedName() + "TargetTypeMapping", JS_ENUM_MAPPING, ClassTypeDef.of(type.qualifiedName())).build();
    }

    // What a member is in JavaScript: a string, or a number, which is an int where it is a whole one. A member whose
    // value the compiler does not know at build time is taken to be its name.
    private static Object value(Type type, String constant) {
        Object value = type.memberDefaults().get(constant);
        if (value instanceof Number number) {
            double asDouble = number.doubleValue();
            if (asDouble == Math.rint(asDouble) && Math.abs(asDouble) <= Integer.MAX_VALUE) {
                return (int) asDouble;
            }
            return asDouble;
        }
        return value instanceof String ? value : constant;
    }
}
