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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * What the build needs to know about the TypeScript sources of an application, read from the compiler: the types,
 * their decorators, constructors and methods, with every type already resolved to the Java type that stands for it.
 */
@Experimental
public final class TypeScriptModel {

    private TypeScriptModel() {
    }

    /**
     * How a TypeScript type is declared.
     */
    public enum TypeKind {
        CLASS, ABSTRACT_CLASS, INTERFACE, ENUM, ANNOTATION
    }

    /**
     * The constructor that creates an object of a class: its own, or the one of the nearest class of the application it
     * extends, which a class without a constructor has in TypeScript.
     *
     * @param type A class
     * @param types The types of the application by their qualified name
     * @return The constructor, or null if no class of the chain declares one
     */
    public static @Nullable Method constructor(Type type, Map<String, Type> types) {
        Type current = type;
        for (int depth = 0; current != null && depth < 64; depth++) {
            if (current.constructor() != null) {
                return current.constructor();
            }
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : types.get(superclass.name());
        }
        return null;
    }

    /**
     * One source file.
     *
     * @param fileName The file
     * @param packageName The Java package of the types it declares
     * @param types The classes, interfaces and enums it declares
     */
    public record Module(String fileName, String packageName, List<Type> types) {
    }

    /**
     * A class, an interface, an enum or an annotation.
     *
     * @param packageName The Java package
     * @param name The name
     * @param kind How it is declared
     * @param typeParameters The type parameters
     * @param superclass The class it extends
     * @param interfaces The interfaces it implements, or extends if it is an interface
     * @param annotations The decorators that are Java annotations
     * @param constructor The constructor, if one is declared
     * @param methods The methods that are not private. The members of an annotation are methods without parameters.
     * @param enumConstants The names of the members of an enum
     * @param memberDefaults The default values of the members of an annotation, by the name of the member
     */
    public record Type(String packageName, String name, TypeKind kind, List<TypeParameter> typeParameters,
                       @Nullable TypeReference superclass, List<TypeReference> interfaces, List<Annotation> annotations,
                       @Nullable Method constructor, List<Method> methods, List<String> enumConstants,
                       Map<String, Object> memberDefaults) {

        /**
         * @return Whether this is a class, abstract or not
         */
        public boolean isClass() {
            return kind == TypeKind.CLASS || kind == TypeKind.ABSTRACT_CLASS;
        }

        /**
         * @return Whether this declares an annotation
         */
        public boolean isAnnotation() {
            return kind == TypeKind.ANNOTATION;
        }

        /**
         * @return The name of the Java type that stands for this type
         */
        public String qualifiedName() {
            return packageName.isEmpty() ? name : packageName + "." + name;
        }
    }

    /**
     * A type parameter.
     *
     * @param name The name
     * @param bound What it extends
     */
    public record TypeParameter(String name, @Nullable TypeReference bound) {
    }

    /**
     * A method or a constructor.
     *
     * @param name The name, {@code constructor} for a constructor
     * @param isStatic Whether it is static
     * @param isAbstract Whether it has no body
     * @param typeParameters The type parameters
     * @param parameters The parameters
     * @param returnType The return type
     * @param annotations The decorators that are Java annotations
     */
    public record Method(String name, boolean isStatic, boolean isAbstract, List<TypeParameter> typeParameters,
                         List<Parameter> parameters, TypeReference returnType, List<Annotation> annotations) {
    }

    /**
     * A parameter.
     *
     * @param name The name
     * @param type The type
     * @param annotations The decorators that are Java annotations
     */
    public record Parameter(String name, TypeReference type, List<Annotation> annotations) {
    }

    /**
     * A decorator that is a Java annotation.
     *
     * @param name The name of the annotation type
     * @param members The members: a string, a number, a boolean, a {@link ClassValue}, an {@link EnumValue}, or a
     *     list of those
     */
    public record Annotation(String name, Map<String, Object> members) {
    }

    /**
     * A class as the value of an annotation member.
     *
     * @param name The name of the Java type
     */
    public record ClassValue(String name) {
    }

    /**
     * An enum constant as the value of an annotation member.
     *
     * @param type The name of the Java enum
     * @param constant The constant
     */
    public record EnumValue(String type, String constant) {
    }

    /**
     * A type as Java sees it.
     *
     * @param name The name of the Java type, of a primitive, or of a type variable
     * @param arguments The type arguments
     * @param typeVariable Whether the name is that of a type variable
     * @param nullable Whether the type includes null or undefined
     */
    public record TypeReference(String name, List<TypeReference> arguments, boolean typeVariable, boolean nullable) {

        /**
         * What a type the build cannot map stands for.
         */
        public static final TypeReference OBJECT = of("java.lang.Object");

        /**
         * No value.
         */
        public static final TypeReference VOID = of("void");

        /**
         * @param name The name of a Java type or of a primitive
         * @param arguments The type arguments
         * @return The type
         */
        public static TypeReference of(String name, TypeReference... arguments) {
            return new TypeReference(name, List.of(arguments), false, false);
        }

        /**
         * @return This type, including null
         */
        public TypeReference asNullable() {
            return nullable ? this : new TypeReference(name, arguments, typeVariable, true);
        }
    }
}
