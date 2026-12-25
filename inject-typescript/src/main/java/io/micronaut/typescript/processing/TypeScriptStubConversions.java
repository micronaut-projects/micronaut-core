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
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * How the Java types written for TypeScript convert a value between JavaScript and the Java type declared for it:
 * the converter of a declared type, which a generated type keeps in a static field, how the member of a JavaScript
 * object is read as the Java value of its declared type, and how the value of a Java field is written for JavaScript.
 */
@Internal
final class TypeScriptStubConversions {

    private static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsConversions");
    private static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    private static final ClassTypeDef CONVERTER = ClassTypeDef.of("io.micronaut.context.polyglot.PolyglotValueConverter");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    private static final String CONVERTER_FIELD = "micronautConverter";
    // the accessors of a polyglot value the run time has under the same name, answering for no value too
    private static final Set<String> NULL_SAFE_ACCESSORS = Set.of("asInt", "asLong", "asFloat", "asBoolean", "asDouble");
    // The Java types declared that the copy the run time makes of a list, a set and a map of JavaScript is an object
    // of: an ArrayList, a LinkedHashSet and a LinkedHashMap. Any other class or interface of a collection, as a
    // TreeMap or a SortedSet, is left to the run time, which hands over a Java object of the class and fails for
    // anything else.
    private static final Set<String> LISTS = Set.of("java.util.List", "java.util.ArrayList", "java.util.AbstractList", "java.util.AbstractCollection",
        "java.util.SequencedCollection", "java.util.Collection", "java.lang.Iterable");
    private static final Set<String> SETS = Set.of("java.util.Set", "java.util.LinkedHashSet", "java.util.HashSet", "java.util.AbstractSet",
        "java.util.SequencedSet");
    private static final Set<String> MAPS = Set.of("java.util.Map", "java.util.LinkedHashMap", "java.util.HashMap", "java.util.AbstractMap",
        "java.util.SequencedMap");

    private static final Set<String> NUMBERS = Set.of("java.lang.Double", "java.lang.Float", "java.lang.Long", "java.lang.Short", "java.lang.Byte");

    private final Predicate<ClassElement> handedOver;

    /**
     * @param handedOver Whether an object of a class that JavaScript created reaches Java as the object of the
     *     generated type that stands for it
     */
    TypeScriptStubConversions(Predicate<ClassElement> handedOver) {
        this.handedOver = handedOver;
    }

    // Keeps the converter of a property or a constructor parameter in a static field of the generated type
    void addConverter(ClassDef.ClassDefBuilder builder, ClassTypeDef owner, Map<String, ExpressionDef> converters, String name, ClassElement type) {
        if (type.isPrimitive() && !type.isArray() || converters.containsKey(name)) {
            return;
        }
        String field = CONVERTER_FIELD + converters.size();
        builder.addField(FieldDef.builder(field, CONVERTER).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(converter(type, 0)).build());
        converters.put(name, owner.getStaticField(field, CONVERTER));
    }

    // The member of a JavaScript object, as the Java value of the declared type
    static ExpressionDef read(ExpressionDef object, String name, ClassElement type, Map<String, ExpressionDef> converters) {
        ExpressionDef member = object.invoke("getMember", VALUE, ExpressionDef.constant(name));
        if (type.isPrimitive() && !type.isArray()) {
            return primitive(member, type);
        }
        ExpressionDef converter = converters.get(name);
        if (converter == null) {
            throw new IllegalStateException("No converter was written for " + name);
        }
        // the cast names the class alone: a type variable of the class is out of scope where an object is created
        return converter.invoke("convert", TypeDef.OBJECT, member).cast(literalType(type));
    }

    /**
     * @param value A polyglot value, or null for none
     * @param type A primitive type that is no array
     * @return The value as the primitive, read by the accessor the guest languages share where the run time has one
     *     that also answers for no value
     */
    static ExpressionDef primitive(ExpressionDef value, ClassElement type) {
        TypeDef primitive = TypeDef.primitive(type.getName());
        String accessor = GuestConversions.valueAccessor(type.getName());
        if (accessor != null && NULL_SAFE_ACCESSORS.contains(accessor)) {
            return JS_CONVERSIONS.invokeStatic(accessor, primitive, value);
        }
        if (accessor != null) {
            // a byte or a short: read as an int, which answers for no value too, and narrowed
            return JS_CONVERSIONS.invokeStatic("asInt", TypeDef.Primitive.INT, value).cast(primitive);
        }
        // a char, which no accessor reads: the run time converts a string of one character
        return JS_CONVERSIONS.invokeStatic("of", CONVERTER, classLiteral(type)).invoke("convert", TypeDef.OBJECT, value).cast(primitive);
    }

    // The value of a Java field, as JavaScript is given it: a value as it is, anything else copied with what it holds.
    // An array of them is no value: Micronaut has the element type of an array as its name and as whether it is
    // primitive.
    static ExpressionDef written(ExpressionDef loop, ExpressionDef field, ClassElement type, @Nullable String plan) {
        if (plan == null && !type.isArray() && (type.isPrimitive() || TypeScriptStubGenerator.SCALARS.contains(type.getName()))) {
            return field;
        }
        // Java has one map where TypeScript tells a Map from an object used as one: the declared type says which
        return plan == null ? JS_CONVERSIONS.invokeStatic("copyToJs", TypeDef.OBJECT, loop, field)
            : JS_CONVERSIONS.invokeStatic("copyToJs", TypeDef.OBJECT, loop, field, ExpressionDef.constant(plan));
    }

    // Whether a value of the type is copied as it leaves the loop: anything but a value Java has a type of its own
    // for, which an array of them is not
    static boolean isCopied(ClassElement type) {
        if (type instanceof GenericPlaceholderElement) {
            return false;
        }
        return type.isArray() || !(type.isPrimitive() || TypeScriptStubGenerator.SCALARS.contains(type.getName()));
    }

    /**
     * How a value of JavaScript becomes a Java value of a type, as an expression the generated type evaluates once: a
     * data class by its {@code fromPolyglotValue}, a list, a set, a map or an optional by the converter of what it
     * holds, and a type the build knows nothing more of by the run time.
     */
    ExpressionDef converter(ClassElement type, int depth) {
        if (depth > 8) {
            return runtimeConverter(type);
        }
        // which conversion a declared type gets is decided as for every guest language
        return switch (GuestConversions.kindOf(type, declared -> isDataType(declared) || handedOver.test(declared) || isEnumType(declared))) {
            case GUEST -> GuestConversions.fromPolyglotValueConverter(CONVERTER, JavaTypeNames.of(type.getName()));
            case STRING -> JS_CONVERSIONS.getStaticField("STRING", CONVERTER);
            case BOXED -> switch (type.getName()) {
                case "java.lang.Integer" -> JS_CONVERSIONS.getStaticField("INTEGER", CONVERTER);
                case "java.lang.Long" -> JS_CONVERSIONS.getStaticField("LONG", CONVERTER);
                case "java.lang.Double" -> JS_CONVERSIONS.getStaticField("DOUBLE", CONVERTER);
                case "java.lang.Boolean" -> JS_CONVERSIONS.getStaticField("BOOLEAN", CONVERTER);
                default -> runtimeConverter(type);
            };
            case LIST -> LISTS.contains(type.getName()) ? JS_CONVERSIONS.invokeStatic("listOf", CONVERTER, argumentConverter(type, 0, depth)) : runtimeConverter(type);
            case SET -> SETS.contains(type.getName()) ? JS_CONVERSIONS.invokeStatic("setOf", CONVERTER, argumentConverter(type, 0, depth)) : runtimeConverter(type);
            case OPTIONAL -> JS_CONVERSIONS.invokeStatic("optionalOf", CONVERTER, argumentConverter(type, 0, depth));
            case MAP -> MAPS.contains(type.getName())
                ? JS_CONVERSIONS.invokeStatic("mapOf", CONVERTER, argumentConverter(type, 0, depth), argumentConverter(type, 1, depth)) : runtimeConverter(type);
            // a Java collection that is no list is copied as one
            default -> isJavaType(type) && LISTS.contains(type.getName())
                ? JS_CONVERSIONS.invokeStatic("listOf", CONVERTER, argumentConverter(type, 0, depth))
                : runtimeConverter(type);
        };
    }

    /**
     * @param type A declared type
     * @return Whether it is the interface List itself, which what the run time copies a list of strings and a list
     *     of data into is given as
     */
    static boolean isList(ClassElement type) {
        return !type.isArray() && !(type instanceof GenericPlaceholderElement) && type.getName().equals("java.util.List");
    }

    static boolean isDataType(ClassElement type) {
        return type instanceof TypeScriptClassElement declared && declared.isData();
    }

    // an enum of TypeScript, whose constant is found by the value JavaScript has for the member
    static boolean isEnumType(ClassElement type) {
        return type instanceof TypeScriptClassElement declared && type.getArrayDimensions() == 0
            && declared.getNativeType().isEnum();
    }

    // Whether a Java collection or a map that one of JavaScript is copied into holds what a value is not made by itself,
    // as the class of the collection does not say so: a constant of an enum of TypeScript, for which the value of the member
    // would be left in it, or a number that is no Integer, which a whole number of JavaScript becomes
    static boolean holdsDeclared(ClassElement type, int depth) {
        if (depth > 8 || !isJavaType(type) || !(LISTS.contains(type.getName()) || SETS.contains(type.getName()) || MAPS.contains(type.getName()))) {
            return false;
        }
        return type.getTypeArguments().values().stream().anyMatch(argument -> isEnumType(argument)
            || isJavaType(argument) && NUMBERS.contains(argument.getName()) || holdsDeclared(argument, depth + 1));
    }

    static boolean isJavaType(ClassElement type) {
        return !(type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray());
    }

    // The converter of a type argument by its position, or of any value where the type is named without it
    private ExpressionDef argumentConverter(ClassElement type, int index, int depth) {
        List<ClassElement> arguments = new ArrayList<>(type.getTypeArguments().values());
        return index < arguments.size() ? converter(arguments.get(index), depth + 1) : JS_CONVERSIONS.getStaticField("ANY", CONVERTER);
    }

    // A type the build has no conversion of its own for is left to the run time: any value for Object, and
    // otherwise the type by its class
    static ExpressionDef runtimeConverter(ClassElement type) {
        return literalType(type) instanceof ClassTypeDef literal && literal.getName().equals(Object.class.getName())
            ? JS_CONVERSIONS.getStaticField("ANY", CONVERTER)
            : JS_CONVERSIONS.invokeStatic("of", CONVERTER, classLiteral(type));
    }

    static ExpressionDef classLiteral(ClassElement type) {
        return new ExpressionDef.Constant(CLASS, literalType(type));
    }

    // The raw type a class literal names. It is taken from the name alone: the annotations of a TypeScript type cannot
    // be read while the Java types are still being written.
    static TypeDef literalType(ClassElement type) {
        if (type.isArray()) {
            return literalType(type.fromArray()).array();
        }
        if (type.isPrimitive()) {
            return TypeDef.primitive(type.getName());
        }
        if (type instanceof GenericPlaceholderElement placeholder) {
            return literalType(JavaSignatures.resolvedOrFirstBound(placeholder));
        }
        return JavaTypeNames.ofSource(JavaSignatures.javaTypeName(type));
    }
}
