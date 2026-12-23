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
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptModel {

    /** The annotation a parameter has to Java where a schema of TypeScript checks it. */
    public static final String CHECKED = "io.micronaut.context.typescript.Checked";

    private TypeScriptModel() {
    }

    /**
     * How a TypeScript type is declared.
     */
    public enum TypeKind {
        CLASS, ABSTRACT_CLASS, INTERFACE, ENUM, ANNOTATION,
        /** An alias of a union of string literals, which is an enum to Java: nothing of it exists in JavaScript. */
        UNION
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
        return constructorOwner(type, types).constructor();
    }

    /**
     * The class that writes the constructor an object of a class is created by.
     *
     * @param type A class
     * @param types The types of the application by their qualified name
     * @return The class itself, or the nearest class it extends that writes one. The class itself if none does.
     */
    public static Type constructorOwner(Type type, Map<String, Type> types) {
        Type current = type;
        for (int depth = 0; current != null && depth < 64; depth++) {
            if (current.constructor() != null) {
                return current;
            }
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : types.get(superclass.name());
        }
        return type;
    }

    /**
     * One source file.
     *
     * @param fileName The file
     * @param packageName The Java package of the types it declares
     * @param types The classes, interfaces and enums it declares
     * @param reassignedVariables The names of the variables of the module that a function assigns again. Every
     *     event loop has its own copy of them.
     * @param javaImports What the module imports from Java, other than what it imports as a type only
     * @param lines The line of the source a declaration is written on, counted from one: by the name of a type, or by
     *     the name of a type and of its member with a dot between them, {@code constructor} for the constructor.
     *     The line of a variable among {@code reassignedVariables} is there by {@link #VARIABLE} and its name.
     * @param superArguments What the constructor of a class passes to {@code super()}, by the name of the class. A
     *     class whose constructor does not call it is not among them.
     * @param documentation The documentation comment of a declaration, as {@link TypeScriptDocumentation#clean} gives
     *     it: by the keys of {@code lines}, and for a parameter that has a comment of its own by the key of its
     *     method or constructor followed by its name in parentheses
     */
    public record Module(String fileName, String packageName, List<Type> types, List<String> reassignedVariables, List<JavaImport> javaImports,
                         Map<String, Integer> lines, Map<String, List<SuperArgument>> superArguments, Map<String, String> documentation) {

        /** What comes before the name of a variable in the key of its line: no name of a type has a space. */
        public static final String VARIABLE = "variable ";
    }

    /**
     * An argument of a call of {@code super()}. Where a class extends a Java class, the Java object is created
     * before the constructor of the TypeScript class runs, so the build has to know the arguments without running
     * it: a parameter of the constructor handed on, or a literal.
     *
     * @param kind What it is
     * @param text The name of the parameter, the value of the literal, or the source of any other expression
     */
    public record SuperArgument(Kind kind, String text) {

        /**
         * What an argument of {@code super()} is.
         */
        public enum Kind {
            /** A parameter of the constructor. */
            PARAMETER,
            /** A string literal. */
            STRING,
            /** A number literal. */
            NUMBER,
            /** {@code true} or {@code false}. */
            BOOLEAN,
            /** {@code null} or {@code undefined}. */
            NULL,
            /** Anything else, which only running the constructor would tell. */
            OTHER
        }
    }

    /**
     * A name a module imports from a {@code java:} module.
     *
     * @param packageName The Java package the module stands for
     * @param name The simple name of the Java type
     */
    public record JavaImport(String packageName, String name) {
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
     * @param enumConstants The names of the constants of the Java enum that stands for an enum, one for each member
     *     and in their order: a member {@code ExtraLarge} is the constant {@code EXTRA_LARGE}
     * @param memberDefaults The default values of the members of an annotation, by the name of the member. For an
     *     enum, the value each member has in JavaScript, a string or a number, where the compiler knows it. For a
     *     class, what a field starts as where that is written as a literal, by the name of the field.
     * @param exportName The name the module exports the type with, {@code default} for the default export, or null
     *     if the module keeps it to itself
     * @param fields The fields of a class, private ones included, and the properties its constructor declares
     * @param otherConstructors The other constructors Java has, one for each overload signature of the constructor that
     *     leaves out parameters at the end of those of its body. Each has the parameters of the body it keeps. The
     *     constructor that has them all is {@code constructor}, the one Micronaut creates an object with.
     */
    public record Type(String packageName, String name, TypeKind kind, List<TypeParameter> typeParameters,
                       @Nullable TypeReference superclass, List<TypeReference> interfaces, List<Annotation> annotations,
                       @Nullable Method constructor, List<Method> methods, List<String> enumConstants,
                       Map<String, Object> memberDefaults, @Nullable String exportName, List<Field> fields, List<Method> otherConstructors) {

        /**
         * A type with no constructor but the one its body declares.
         *
         * @param packageName The Java package
         * @param name The name
         * @param kind How it is declared
         * @param typeParameters The type parameters
         * @param superclass The class it extends
         * @param interfaces The interfaces it implements, or extends if it is an interface
         * @param annotations The decorators that are Java annotations
         * @param constructor The constructor, if one is declared
         * @param methods The methods that are not private
         * @param enumConstants The names of the constants of the Java enum that stands for an enum
         * @param memberDefaults The default values of the members of an annotation, of an enum or of a class
         * @param exportName The name the module exports the type with
         * @param fields The fields of a class
         */
        @SuppressWarnings("checkstyle:ParameterNumber")
        public Type(String packageName, String name, TypeKind kind, List<TypeParameter> typeParameters,
                    @Nullable TypeReference superclass, List<TypeReference> interfaces, List<Annotation> annotations,
                    @Nullable Method constructor, List<Method> methods, List<String> enumConstants,
                    Map<String, Object> memberDefaults, @Nullable String exportName, List<Field> fields) {
            this(packageName, name, kind, typeParameters, superclass, interfaces, annotations, constructor, methods, enumConstants, memberDefaults,
                exportName, fields, List.of());
        }

        /**
         * @return Whether this is a class, abstract or not
         */
        public boolean isClass() {
            return kind == TypeKind.CLASS || kind == TypeKind.ABSTRACT_CLASS;
        }

        /**
         * @return Whether it is an enum to Java: an enum, or an alias of a union of string literals
         */
        public boolean isEnum() {
            return kind == TypeKind.ENUM || kind == TypeKind.UNION;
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
     * A field of a class.
     *
     * @param name The name, with its {@code #} if it is a private name
     * @param type The type it is declared with, or the one of the literal it starts as
     * @param isStatic Whether it is static
     * @param readonly Whether it is declared {@code readonly}
     * @param isPublic Whether it is neither private nor protected, which makes it a property of the object
     * @param reassigned Whether a method assigns it, which makes it state that changes after the object is created
     * @param parameter Whether it is declared by a parameter of the constructor, which is where its value comes from
     * @param annotations The decorators that are Java annotations
     */
    public record Field(String name, TypeReference type, boolean isStatic, boolean readonly, boolean isPublic, boolean reassigned, boolean parameter,
                        List<Annotation> annotations) {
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
     * @param isProtected Whether it is declared {@code protected}, or {@code private} with annotations. Such a method is
     *     one Java knows of only where it overrides a method of a Java class.
     * @param property The name of the property it reads or writes, where TypeScript writes it as an accessor:
     *     {@code get title()} is the method {@code getTitle} to Java, and reads the property {@code title}. Null
     *     for a method.
     * @param thrown The Java exceptions its documentation comment says it throws, with {@code @throws}, by their
     *     qualified names: what the method of its Java type declares
     */
    public record Method(String name, boolean isStatic, boolean isAbstract, List<TypeParameter> typeParameters,
                         List<Parameter> parameters, TypeReference returnType, List<Annotation> annotations, boolean isProtected,
                         @Nullable String property, List<String> thrown) {

        /**
         * A method that declares no exception.
         *
         * @param name The name, {@code constructor} for a constructor
         * @param isStatic Whether it is static
         * @param isAbstract Whether it has no body
         * @param typeParameters The type parameters
         * @param parameters The parameters
         * @param returnType The return type
         * @param annotations The decorators that are Java annotations
         * @param isProtected Whether it is declared {@code protected}
         * @param property The name of the property of an accessor, or null
         */
        public Method(String name, boolean isStatic, boolean isAbstract, List<TypeParameter> typeParameters,
                      List<Parameter> parameters, TypeReference returnType, List<Annotation> annotations, boolean isProtected,
                      @Nullable String property) {
            this(name, isStatic, isAbstract, typeParameters, parameters, returnType, annotations, isProtected, property, List.of());
        }

        /**
         * A method that is no accessor.
         *
         * @param name The name, {@code constructor} for a constructor
         * @param isStatic Whether it is static
         * @param isAbstract Whether it has no body
         * @param typeParameters The type parameters
         * @param parameters The parameters
         * @param returnType The return type
         * @param annotations The decorators that are Java annotations
         * @param isProtected Whether it is declared {@code protected}
         */
        public Method(String name, boolean isStatic, boolean isAbstract, List<TypeParameter> typeParameters,
                      List<Parameter> parameters, TypeReference returnType, List<Annotation> annotations, boolean isProtected) {
            this(name, isStatic, isAbstract, typeParameters, parameters, returnType, annotations, isProtected, null);
        }

        /**
         * A method that is not protected.
         *
         * @param name The name, {@code constructor} for a constructor
         * @param isStatic Whether it is static
         * @param isAbstract Whether it has no body
         * @param typeParameters The type parameters
         * @param parameters The parameters
         * @param returnType The return type
         * @param annotations The decorators that are Java annotations
         */
        public Method(String name, boolean isStatic, boolean isAbstract, List<TypeParameter> typeParameters,
                      List<Parameter> parameters, TypeReference returnType, List<Annotation> annotations) {
            this(name, isStatic, isAbstract, typeParameters, parameters, returnType, annotations, false);
        }

        /**
         * @param thrown The Java exceptions it declares, by their qualified names
         * @return The method, declaring them
         */
        public Method withThrown(List<String> thrown) {
            return new Method(name, isStatic, isAbstract, typeParameters, parameters, returnType, annotations, isProtected, property, List.copyOf(thrown));
        }
    }

    /**
     * A parameter.
     *
     * @param name The name
     * @param type The type
     * @param annotations The decorators that are Java annotations
     * @param rest Whether the parameter takes the rest of the arguments of a call, as {@code ...names}
     * @param defaulted Whether it has a default value, which JavaScript uses where it is given {@code undefined}
     */
    public record Parameter(String name, TypeReference type, List<Annotation> annotations, boolean rest, boolean defaulted) {

        /**
         * @param name The name
         * @param type The type
         * @param annotations The decorators that are Java annotations
         */
        public Parameter(String name, TypeReference type, List<Annotation> annotations) {
            this(name, type, annotations, false, false);
        }

        /**
         * @param type Another type
         * @param annotations Other annotations
         * @return The parameter with them
         */
        public Parameter with(TypeReference type, List<Annotation> annotations) {
            return new Parameter(name, type, annotations, rest, defaulted);
        }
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

        /**
         * @return The name the constant has in the Java enum of an enum of TypeScript, where two members are not the
         *     same constant: the member {@code ExtraLarge} is {@code EXTRA_LARGE}. Null if it has none.
         */
        public @Nullable String javaConstant() {
            return TypeScriptModelExtractor.constantName(constant);
        }
    }

    /**
     * A call of a static method of a Java type, without arguments, as what a field starts as.
     *
     * @param type The name of the Java type
     * @param method The method
     */
    public record StaticCall(String type, String method) {
    }

    /**
     * A type as Java sees it.
     *
     * @param name The name of the Java type, of a primitive, or of a type variable
     * @param arguments The type arguments
     * @param typeVariable Whether the name is that of a type variable
     * @param nullable Whether the type includes null or undefined
     * @param keyed Whether it is the {@code Map}, the {@code Set} or the array of JavaScript. Java has one type for a map
     *     and for an object that is used as one, which TypeScript writes as a {@code Record}, and one for a set or a list
     *     of either language: what is handed to TypeScript has to be the one the source declares. In the same way a
     *     {@code bigint} is told from a {@code BigInteger} imported from Java.
     * @param dictionary Whether it is an object that is used as a map, as a {@code Record} is, and not the map of Java
     */
    public record TypeReference(String name, List<TypeReference> arguments, boolean typeVariable, boolean nullable, boolean keyed, boolean dictionary) {

        /**
         * What a type the build cannot map stands for.
         */
        public static final TypeReference OBJECT = of("java.lang.Object");

        /**
         * No value.
         */
        public static final TypeReference VOID = of("void");

        /**
         * A {@code bigint} of JavaScript.
         */
        public static final TypeReference BIGINT = new TypeReference("java.math.BigInteger", List.of(), false, false, true, false);

        /**
         * A type that is not the {@code Map}, the {@code Set} or the array of JavaScript.
         *
         * @param name The name of the Java type, of a primitive, or of a type variable
         * @param arguments The type arguments
         * @param typeVariable Whether the name is that of a type variable
         * @param nullable Whether the type includes null or undefined
         */
        public TypeReference(String name, List<TypeReference> arguments, boolean typeVariable, boolean nullable) {
            this(name, arguments, typeVariable, nullable, false, false);
        }

        /**
         * @return How a value of the type is copied for JavaScript where the type is an array or a {@code Record}, or holds a {@code Map} or a
         *     {@code Set} of JavaScript somewhere, or null where it holds none and the value says all there is to know: {@code M}
         *     for such a map, {@code R} for an object used as one, {@code S} for such a set, {@code L} for a list,
         *     {@code O} for a value that may be absent, each followed by what it holds in parentheses,
         *     and a dot for anything else
         */
        public @Nullable String copyPlan() {
            String plan = plan();
            return plan.contains("M") || plan.contains("S") || plan.contains("B") || isCollection() ? plan : null;
        }

        /**
         * @return How the result of a method that Java runs for the class that declares it is copied for JavaScript, where
         *     the class declares a collection of JavaScript: as {@link #copyPlan()} says, in {@code P} and parentheses where
         *     the method returns a promise of it. Null where the result is handed over as it is, as a list of Java is.
         */
        public @Nullable String resultPlan() {
            if (name.equals("java.util.concurrent.CompletionStage")) {
                String settled = arguments.isEmpty() ? null : arguments.get(0).resultPlan();
                return settled == null ? null : "P(" + settled + ")";
            }
            return isCollection() ? plan() : null;
        }

        // Whether it is a collection or a number of JavaScript that Java has a type of its own for, or an optional of one
        private boolean isCollection() {
            return keyed || dictionary || name.equals("java.util.Optional") && !arguments.isEmpty() && arguments.get(0).isCollection();
        }

        /**
         * @return How a value of the type is copied for JavaScript where it is always copied, as a property of data
         *     is, and the type holds a map of either kind, or a {@code Set} of JavaScript: the copy of a {@code Map}
         *     remembers what it was, and the declared type decides all the same. Null where the type holds no map.
         */
        public @Nullable String propertyPlan() {
            String plan = plan();
            return plan.contains("M") || plan.contains("R") || plan.contains("S") || plan.contains("B") ? plan : null;
        }

        private String plan() {
            return switch (name) {
                case "java.util.Map" -> (keyed ? "M(" : "R(") + (arguments.size() > 1 ? arguments.get(1).plan() : ".") + ")";
                case "java.util.Set" -> (keyed ? "S(" : "L(") + (arguments.isEmpty() ? "." : arguments.get(0).plan()) + ")";
                case "java.util.List", "java.util.Collection", "java.lang.Iterable" -> "L(" + (arguments.isEmpty() ? "." : arguments.get(0).plan()) + ")";
                case "java.math.BigInteger" -> keyed ? "B" : ".";
                case "java.util.Optional" -> "O(" + (arguments.isEmpty() ? "." : arguments.get(0).plan()) + ")";
                default -> ".";
            };
        }

        /**
         * @param name The name of a Java type or of a primitive
         * @param arguments The type arguments
         * @return The type
         */
        public static TypeReference of(String name, TypeReference... arguments) {
            return new TypeReference(name, List.of(arguments), false, false);
        }

        /**
         * @param value The type of a value
         * @return The object that is used as a map from strings to such values
         */
        public static TypeReference dictionaryOf(TypeReference value) {
            return new TypeReference("java.util.Map", List.of(of("java.lang.String"), value), false, false, false, true);
        }

        /**
         * @param replaced The type arguments
         * @return This type with other type arguments
         */
        public TypeReference withArguments(List<TypeReference> replaced) {
            return new TypeReference(name, replaced, false, nullable, keyed, dictionary);
        }

        /**
         * @return This type, including null
         */
        public TypeReference asNullable() {
            return nullable ? this : new TypeReference(name, arguments, typeVariable, true, keyed, dictionary);
        }
    }
}
