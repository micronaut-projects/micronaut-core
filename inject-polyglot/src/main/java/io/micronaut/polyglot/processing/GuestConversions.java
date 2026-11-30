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
package io.micronaut.polyglot.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What the generators of the guest languages share about converting a value of the language to Java: how the
 * declared Java type decides the conversion, which method of a polyglot value reads a number or a boolean, and the
 * pieces of generated code that have the same shape in every language.
 *
 * <p>The build knows the type of every property, parameter and result, so it writes the conversion into the
 * generated Java type and nothing is looked up when a value crosses. Each language still writes the conversion
 * itself: Python wraps the live object and JavaScript copies it, and each has its own run-time helpers.</p>
 */
@Internal
@Experimental
public final class GuestConversions {

    /**
     * The name of the static method of a generated type that makes an object of the type from a value of the
     * guest language.
     */
    public static final String FROM_POLYGLOT_VALUE = "fromPolyglotValue";

    private static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    private static final String CONVERT = "convert";

    private GuestConversions() {
    }

    /**
     * How a value of a guest language becomes a Java type.
     */
    public enum Kind {
        /** A primitive: read from the value by its accessor. */
        PRIMITIVE,
        /** The box of a primitive: the same, or null for no value. */
        BOXED,
        /** A string, or null for no value. */
        STRING,
        /** {@code List}: its elements are converted by the type argument. */
        LIST,
        /** {@code Map}: its keys and values are converted by the type arguments. */
        MAP,
        /** {@code Set}: its elements are converted by the type argument. */
        SET,
        /** An optional: empty for no value, otherwise converted by the type argument. */
        OPTIONAL,
        /** A type generated for a type of the guest language: by its {@code fromPolyglotValue}. */
        GUEST,
        /**
         * Anything else, a type variable, an array and a class or another interface of a collection included: left
         * to the run time of the language.
         */
        OTHER
    }

    /**
     * Decides how a value becomes a declared type. A collection is one of the interfaces {@code List}, {@code Map}
     * and {@code Set} itself: what the run time of a language converts it into is an object of the interface, and
     * not of a class of it such as {@code ArrayList} or {@code TreeMap}, nor of an interface that extends it such as
     * {@code SortedMap}. A language that has an object of such a class decides about it, as it decides about any
     * other type.
     *
     * @param type The declared type
     * @param isGuestType Whether a type is generated for a type of the guest language and has a
     *     {@code fromPolyglotValue}
     * @return The kind of conversion
     */
    public static Kind kindOf(ClassElement type, Predicate<ClassElement> isGuestType) {
        if (type instanceof GenericPlaceholderElement || type.isArray()) {
            return Kind.OTHER;
        }
        if (type.isPrimitive()) {
            return Kind.PRIMITIVE;
        }
        switch (type.getName()) {
            case "java.lang.Integer", "java.lang.Boolean", "java.lang.Double", "java.lang.Float", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
                 "java.lang.Character" -> {
                return Kind.BOXED;
            }
            case "java.lang.String" -> {
                return Kind.STRING;
            }
            default -> {
                // decided below
            }
        }
        if (type.getName().equals(List.class.getName())) {
            return Kind.LIST;
        }
        if (type.getName().equals(Map.class.getName())) {
            return Kind.MAP;
        }
        if (type.getName().equals(Set.class.getName())) {
            return Kind.SET;
        }
        if (type.getName().equals(Optional.class.getName())) {
            return Kind.OPTIONAL;
        }
        return isGuestType.test(type) ? Kind.GUEST : Kind.OTHER;
    }

    /**
     * @param typeName The name of a primitive type or of its box
     * @return The method of a polyglot value that reads it, such as {@code asInt}, or null for a character, which
     *     no method reads, and for any other type
     */
    public static @Nullable String valueAccessor(String typeName) {
        return switch (typeName) {
            case "int", "java.lang.Integer" -> "asInt";
            case "boolean", "java.lang.Boolean" -> "asBoolean";
            case "double", "java.lang.Double" -> "asDouble";
            case "float", "java.lang.Float" -> "asFloat";
            case "long", "java.lang.Long" -> "asLong";
            case "short", "java.lang.Short" -> "asShort";
            case "byte", "java.lang.Byte" -> "asByte";
            default -> null;
        };
    }

    /**
     * @param typeName The name of a primitive type or of its box, one {@link #valueAccessor} reads
     * @return The primitive type the accessor returns
     */
    public static TypeDef primitiveOf(String typeName) {
        return switch (typeName) {
            case "int", "java.lang.Integer" -> TypeDef.Primitive.INT;
            case "boolean", "java.lang.Boolean" -> TypeDef.Primitive.BOOLEAN;
            case "double", "java.lang.Double" -> TypeDef.Primitive.DOUBLE;
            case "float", "java.lang.Float" -> TypeDef.Primitive.FLOAT;
            case "long", "java.lang.Long" -> TypeDef.Primitive.LONG;
            case "short", "java.lang.Short" -> TypeDef.Primitive.SHORT;
            case "byte", "java.lang.Byte" -> TypeDef.Primitive.BYTE;
            default -> throw new IllegalArgumentException("No accessor of a polyglot value reads " + typeName);
        };
    }

    /**
     * A converter that calls the {@code fromPolyglotValue} of a generated type, as a lambda the generated code
     * hands to whatever converts the elements of a collection.
     *
     * @param converterInterface The converter interface of the language, whose one method takes a polyglot value
     * @param generatedType The generated type
     * @return The lambda
     */
    public static ExpressionDef fromPolyglotValueConverter(ClassTypeDef converterInterface, ClassTypeDef generatedType) {
        MethodDef convertMethod = MethodDef.builder(CONVERT)
            .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
            .addParameter(ParameterDef.of("element", VALUE))
            .returns(TypeDef.OBJECT)
            .build();
        MethodDef implementation = MethodDef.override(convertMethod)
            .build((aThis, methodParameters) -> generatedType
                .invokeStatic(FROM_POLYGLOT_VALUE, generatedType, methodParameters.get(0))
                .returning());
        return new ExpressionDef.Lambda(converterInterface, convertMethod, implementation);
    }

    /**
     * Starts the bean that tells the run time of a language how a value handed to a Java method becomes a generated
     * type: a singleton that names the type and converts by its {@code fromPolyglotValue}. A language adds what
     * else its mapping says.
     *
     * @param name The name of the bean class
     * @param mappingInterface The mapping interface of the language, with one type parameter
     * @param generatedType The generated type
     * @return The builder of the class
     */
    public static ClassDef.ClassDefBuilder targetTypeMapping(String name, ClassTypeDef mappingInterface, ClassTypeDef generatedType) {
        ClassDef.ClassDefBuilder builder = ClassDef.builder(name)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(ClassTypeDef.of("jakarta.inject.Singleton"))
            .addSuperinterface(TypeDef.parameterized(mappingInterface, generatedType));
        builder.addMethod(MethodDef.builder("targetType")
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.parameterized(Class.class, generatedType))
            .build((aThis, params) -> generatedType.getStaticField("class", TypeDef.CLASS).returning()));
        builder.addMethod(MethodDef.builder(CONVERT)
            .addModifiers(Modifier.PUBLIC)
            .addParameter(ParameterDef.of("value", VALUE))
            .returns(generatedType)
            .build((aThis, params) -> generatedType.invokeStatic(FROM_POLYGLOT_VALUE, generatedType, params.get(0)).returning()));
        return builder;
    }
}
