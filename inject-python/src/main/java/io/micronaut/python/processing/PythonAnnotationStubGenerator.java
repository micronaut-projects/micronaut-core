/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.python.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.python.processing.util.AnnotationNames;
import io.micronaut.python.processing.util.AnnotationScalars;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.visitor.PythonVisitorContext;
import io.micronaut.python.processing.model.TypeRef;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import javax.lang.model.element.Modifier;
import org.jspecify.annotations.Nullable;

/**
 * Generates the Java annotation type ({@code @interface}) that stands for a Python-defined decorator, and
 * converts decorator applications into sourcegen annotation definitions for generated stubs.
 *
 * @since 5.2.0
 */
@Internal
final class PythonAnnotationStubGenerator {

    private PythonAnnotationStubGenerator() {
    }

    static boolean shouldGenerateAnnotationStub(DecoratorDef decoratorDef, PythonVisitorContext context) {
        var javaVisitorContext = context.getJavaVisitorContext();
        return javaVisitorContext == null || javaVisitorContext.getClassElement(decoratorDef.annotationName()).isEmpty();
    }

    static AnnotationObjectDef generateAnnotationStub(DecoratorDef decoratorDef, PythonVisitorContext visitorContext) {
        AnnotationObjectDef.AnnotationObjectDefBuilder builder = AnnotationObjectDef.builder(decoratorDef.annotationName())
            .addModifiers(Modifier.PUBLIC)
            .addAnnotation(AnnotationDef.builder(Retention.class)
                .addMember(AnnotationMetadata.VALUE_MEMBER, RetentionPolicy.RUNTIME)
                .build());

        for (DecoratorDef stereotype : decoratorDef.stereotypes()) {
            if (shouldEmitAnnotationReference(stereotype, visitorContext)) {
                builder.addAnnotation(toAnnotationDef(stereotype, visitorContext));
            }
        }

        Set<String> memberNames = new LinkedHashSet<>();
        memberNames.addAll(decoratorDef.memberTypes().keySet());
        memberNames.addAll(decoratorDef.members().keySet());
        for (String memberName : memberNames) {
            if (decoratorDef.isTargetMember(memberName)) {
                continue;
            }
            TypeDef memberType = annotationMemberType(memberName, decoratorDef, visitorContext);
            AnnotationObjectDef.AnnotationMemberDefBuilder memberBuilder =
                AnnotationObjectDef.AnnotationMemberDef.builder(memberName, memberType);
            for (DecoratorDef memberDecorator : decoratorDef.memberDecorators().getOrDefault(memberName, List.of())) {
                if (shouldEmitAnnotationReference(memberDecorator, visitorContext)) {
                    memberBuilder.addAnnotation(toAnnotationDef(memberDecorator, visitorContext));
                }
            }
            ExpressionDef defaultValue = annotationDefaultValue(
                decoratorDef.members().get(memberName),
                memberType,
                annotationMemberElement(memberName, decoratorDef, visitorContext),
                visitorContext
            );
            if (defaultValue != null) {
                memberBuilder.withDefault(defaultValue);
            }
            builder.addMember(memberBuilder.build());
        }

        return builder.build();
    }

    private static boolean shouldEmitAnnotationReference(DecoratorDef decoratorDef, PythonVisitorContext visitorContext) {
        String annotationName = decoratorDef.annotationName();
        var javaVisitorContext = visitorContext.getJavaVisitorContext();
        if (javaVisitorContext != null && javaVisitorContext.getClassElement(annotationName).isPresent()) {
            return true;
        }
        return visitorContext.getProcessingEnvironment().environment().decorators().containsKey(annotationName);
    }

    private static TypeDef annotationMemberType(String memberName, DecoratorDef decoratorDef, PythonVisitorContext visitorContext) {
        TypeRef typeRef = decoratorDef.memberTypes().get(memberName);
        if (typeRef == null) {
            // No type annotation on the decorator parameter: infer the member type from the default
            // value, which arrives as a polyglot value from the processor.
            Object defaultValue = decoratorDef.members().get(memberName);
            if (defaultValue instanceof Boolean) {
                return TypeDef.Primitive.BOOLEAN;
            }
            if (defaultValue instanceof Integer) {
                return TypeDef.Primitive.INT;
            }
            if (defaultValue instanceof Long) {
                return TypeDef.Primitive.LONG;
            }
            if (defaultValue instanceof Double || defaultValue instanceof Float) {
                return TypeDef.Primitive.DOUBLE;
            }
            return TypeDef.STRING;
        }
        TypeDef annotationArrayType = annotationArrayMemberType(typeRef, visitorContext);
        if (annotationArrayType != null) {
            return annotationArrayType;
        }
        if (isClassLiteralType(typeRef)) {
            return ClassTypeDef.of(Class.class);
        }
        ClassElement classElement = visitorContext.getTypeResolver().resolve(typeRef, Map.of());
        if (classElement.getName().equals(Object.class.getName()) && decoratorDef.members().get(memberName) instanceof String) {
            return TypeDef.STRING;
        }
        return TypeDef.of(classElement);
    }

    private static @Nullable TypeDef annotationArrayMemberType(TypeRef typeRef, PythonVisitorContext visitorContext) {
        if (!isPythonListType(typeRef.name()) || typeRef.typeArguments().size() != 1) {
            return null;
        }
        TypeRef componentType = typeRef.typeArguments().getFirst();
        if (isClassLiteralType(componentType)) {
            return ClassTypeDef.of(Class.class).array();
        }
        ClassElement componentElement = visitorContext.getTypeResolver().resolve(componentType, Map.of());
        return TypeDef.of(componentElement).array();
    }

    /**
     * Resolves the element a member's default value has to satisfy: the member type itself, or, for an array
     * member, its component type. Returns {@code null} when the member has no declared type, or when it is a
     * {@code Class} member, which the default conversion handles from the {@link TypeDef} alone.
     */
    private static @Nullable ClassElement annotationMemberElement(String memberName, DecoratorDef decoratorDef, PythonVisitorContext visitorContext) {
        TypeRef typeRef = decoratorDef.memberTypes().get(memberName);
        if (typeRef == null) {
            return null;
        }
        if (isPythonListType(typeRef.name()) && typeRef.typeArguments().size() == 1) {
            typeRef = typeRef.typeArguments().getFirst();
        }
        if (isClassLiteralType(typeRef)) {
            return null;
        }
        return visitorContext.getTypeResolver().resolve(typeRef, Map.of());
    }

    private static boolean isPythonListType(String typeName) {
        return "list".equals(typeName) || "List".equals(typeName) || "typing.List".equals(typeName);
    }

    private static boolean isClassLiteralType(TypeRef typeRef) {
        return "type".equals(typeRef.name())
            || "typing.Type".equals(typeRef.name())
            || "Class".equals(typeRef.name())
            || Class.class.getName().equals(typeRef.name());
    }

    private static @Nullable ExpressionDef annotationDefaultValue(
        Object defaultValue,
        TypeDef memberType,
        @Nullable ClassElement memberElement,
        PythonVisitorContext visitorContext
    ) {
        if (defaultValue == null) {
            // includes a default expression the Python processor could not convert, which it reports as absent
            return null;
        }
        if (memberType instanceof TypeDef.Array arrayType) {
            Object[] elements = arrayElements(defaultValue);
            if (elements.length == 0) {
                return new ExpressionDef.Constant(arrayType, new Object[0]);
            }
            // An annotation default array has to be written as an array initializer, {A, B}: `new T[]{...}` does not
            // compile there, so the elements go into an array constant, whose default rendering writes them bare.
            if (isEnumMemberType(memberElement)) {
                // Each constant is written as its qualified reference. The enum is named through a plain class name,
                // which sourcegen renders verbatim, so the output does not depend on whether the Python enum element
                // reports itself as an enum.
                String enumType = memberElement.getCanonicalName();
                Object[] constants = Arrays.stream(elements)
                    .map(element -> enumType + '.' + enumConstantName(element))
                    .toArray();
                return new ExpressionDef.Constant(ClassTypeDef.of(enumType).array(), constants);
            }
            if (isClassMemberType(arrayType.componentType())) {
                // a class type value in an array constant is rendered as a class literal, Type.class
                Object[] classes = Arrays.stream(elements)
                    .map(element -> ClassTypeDef.of(javaClassName(AnnotationNames.rawTypeName(String.valueOf(element)), visitorContext)))
                    .toArray();
                return new ExpressionDef.Constant(arrayType, classes);
            }
            if (arrayType.componentType().equals(TypeDef.STRING)) {
                return ExpressionDef.constant(Arrays.stream(elements).map(String::valueOf).toArray(String[]::new));
            }
            // each element follows the component type's rules, as the scalar defaults do
            Object[] converted = new Object[elements.length];
            for (int i = 0; i < elements.length; i++) {
                converted[i] = convertDefaultValue(elements[i], arrayType.componentType());
            }
            return ExpressionDef.constant(converted);
        }
        if (isEnumMemberType(memberElement) || isClassMemberType(memberType)) {
            return referenceDefaultValue(defaultValue, memberType, memberElement, visitorContext);
        }
        Object converted = convertDefaultValue(defaultValue, memberType);
        if (memberType instanceof TypeDef.Primitive) {
            return ExpressionDef.primitiveConstant(converted);
        }
        return ExpressionDef.constant(converted);
    }

    private static boolean isEnumMemberType(@Nullable ClassElement memberElement) {
        return memberElement != null && AnnotationNames.isEnumMember(memberElement);
    }

    private static boolean isClassMemberType(TypeDef typeDef) {
        return typeDef instanceof ClassTypeDef classTypeDef && Class.class.getName().equals(classTypeDef.getName());
    }

    /**
     * Renders a default that has to be written as a reference rather than a literal: an enum constant as
     * {@code Type.CONSTANT} and a {@code Class} member as {@code Type.class}, matching what a member value given
     * at a usage site produces.
     */
    private static ExpressionDef referenceDefaultValue(
        Object defaultValue,
        TypeDef componentType,
        @Nullable ClassElement memberElement,
        PythonVisitorContext visitorContext
    ) {
        if (isEnumMemberType(memberElement) && componentType instanceof ClassTypeDef enumType) {
            return enumType.getStaticField(enumConstantName(defaultValue), enumType);
        }
        return classLiteralDefaultValue(defaultValue, componentType, visitorContext);
    }

    private static ExpressionDef classLiteralDefaultValue(Object defaultValue,
                                                          TypeDef componentType,
                                                          PythonVisitorContext visitorContext) {
        String typeName = AnnotationNames.rawTypeName(String.valueOf(defaultValue));
        return ClassTypeDef.of(javaClassName(typeName, visitorContext)).getStaticField("class", componentType);
    }

    /**
     * The Java class a Python class reference default names. The processor reports a class it resolved as a qualified
     * name, but a Python builtin such as {@code str} as its bare Python name, which is not a Java type: it is mapped to
     * the Java type the type resolver uses for it, or the generated annotation type would not compile.
     *
     * @param typeName       The class reference as reported by the Python processor
     * @param visitorContext The visitor context
     * @return The Java class name
     */
    private static String javaClassName(String typeName, PythonVisitorContext visitorContext) {
        if (typeName.indexOf('.') > -1) {
            return typeName;
        }
        ClassElement resolved = visitorContext.getTypeResolver().resolve(typeName, Map.of());
        if (Object.class.getName().equals(resolved.getName()) && !"object".equals(typeName)) {
            // the resolver answers Object for a name it does not know; keep the name rather than widen it
            return typeName;
        }
        return resolved.getName();
    }

    static Object[] arrayElements(Object defaultValue) {
        return switch (defaultValue) {
            case Collection<?> collection -> collection.toArray();
            case Object[] objects -> objects;
            case int[] ints -> boxArray(ints.length, i -> ints[i]);
            case long[] longs -> boxArray(longs.length, i -> longs[i]);
            case double[] doubles -> boxArray(doubles.length, i -> doubles[i]);
            case float[] floats -> boxArray(floats.length, i -> floats[i]);
            case boolean[] booleans -> boxArray(booleans.length, i -> booleans[i]);
            case byte[] bytes -> boxArray(bytes.length, i -> bytes[i]);
            case short[] shorts -> boxArray(shorts.length, i -> shorts[i]);
            case char[] chars -> boxArray(chars.length, i -> chars[i]);
            default -> new Object[] {defaultValue};
        };
    }

    private static Object[] boxArray(int length, IntFunction<Object> getter) {
        Object[] elements = new Object[length];
        for (int i = 0; i < length; i++) {
            elements[i] = getter.apply(i);
        }
        return elements;
    }

    /**
     * Narrows a literal default from the Python processor to the annotation member's declared type.
     */
    private static Object convertDefaultValue(Object value, TypeDef memberType) {
        if (memberType.equals(TypeDef.STRING)) {
            return String.valueOf(value);
        }
        if (value instanceof Number number) {
            // the same rules as annotation values: integral and in range, no silent narrowing
            if (memberType.equals(TypeDef.Primitive.INT)) {
                return (int) AnnotationScalars.integral(number, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
            }
            if (memberType.equals(TypeDef.Primitive.LONG)) {
                return AnnotationScalars.integral(number, Long.MIN_VALUE, Long.MAX_VALUE, "long");
            }
            if (memberType.equals(TypeDef.Primitive.SHORT)) {
                return (short) AnnotationScalars.integral(number, Short.MIN_VALUE, Short.MAX_VALUE, "short");
            }
            if (memberType.equals(TypeDef.Primitive.BYTE)) {
                return (byte) AnnotationScalars.integral(number, Byte.MIN_VALUE, Byte.MAX_VALUE, "byte");
            }
            if (memberType.equals(TypeDef.Primitive.FLOAT)) {
                return AnnotationScalars.floating(number);
            }
            if (memberType.equals(TypeDef.Primitive.DOUBLE)) {
                return number.doubleValue();
            }
        }
        return value;
    }

    private static AnnotationDef toAnnotationDef(DecoratorDef decoratorDef, PythonVisitorContext visitorContext) {
        Map<CharSequence, Object> members = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : decoratorDef.members().entrySet()) {
            String memberName = AnnotationNames.memberName(entry.getKey());
            Object value = convertAnnotationMemberValue(decoratorDef.annotationName(), memberName, entry.getValue(), visitorContext);
            if (value != null) {
                members.put(memberName, value);
            }
        }
        if (members.values().stream().anyMatch(PythonAnnotationStubGenerator::requiresLiteralAnnotationValue)) {
            return buildAnnotationDef(decoratorDef.annotationName(), members);
        }
        AnnotationValue<?> annotationValue = new AnnotationValue<>(decoratorDef.annotationName(), members);
        try {
            return AnnotationDef.of(annotationValue, visitorContext);
        } catch (RuntimeException e) {
            return buildAnnotationDef(decoratorDef.annotationName(), members);
        }
    }

    static AnnotationDef buildAnnotationDef(String annotationName, Map<CharSequence, Object> members) {
        // a repeatable container such as Size$List is a nested annotation type: it is written with its canonical name
        boolean inner = annotationName.lastIndexOf('$') > annotationName.lastIndexOf('.');
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(ClassTypeDef.of(annotationName, inner));
        members.forEach((memberName, value) -> addAnnotationDefMember(builder, memberName.toString(), value));
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private static void addAnnotationDefMember(AnnotationDef.AnnotationDefBuilder builder, String memberName, Object value) {
        Object normalized = normalizeAnnotationDefMember(value);
        if (normalized instanceof Collection<?> collection) {
            builder.addMember(memberName, (Collection<Object>) collection);
        } else {
            builder.addMember(memberName, normalized);
        }
    }

    private static Object normalizeAnnotationDefMember(Object value) {
        if (value instanceof AnnotationValue<?> annotationValue) {
            // the members of a repeatable container are annotations themselves
            return buildAnnotationDef(annotationValue.getAnnotationName(), annotationValue.getValues());
        }
        if (value instanceof Object[] array) {
            if (array.length == 0) {
                return EmptyAnnotationArray.INSTANCE;
            }
            List<Object> values = new ArrayList<>(array.length);
            for (Object element : array) {
                values.add(normalizeAnnotationDefMember(element));
            }
            return values;
        }
        if (value instanceof Collection<?> collection) {
            if (collection.isEmpty()) {
                return EmptyAnnotationArray.INSTANCE;
            }
            List<Object> values = new ArrayList<>(collection.size());
            for (Object element : collection) {
                values.add(normalizeAnnotationDefMember(element));
            }
            return values;
        }
        return value;
    }

    private static boolean containsSourcegenAnnotationValue(Object value) {
        if (value instanceof VariableDef || value instanceof ClassTypeDef) {
            return true;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (containsSourcegenAnnotationValue(element)) {
                    return true;
                }
            }
            return false;
        }
        if (value instanceof Collection<?> collection) {
            for (Object element : collection) {
                if (containsSourcegenAnnotationValue(element)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean requiresLiteralAnnotationValue(Object value) {
        return containsSourcegenAnnotationValue(value) || isEmptyArrayOrCollection(value);
    }

    private static boolean isEmptyArrayOrCollection(Object value) {
        if (value instanceof Object[] array) {
            return array.length == 0;
        }
        if (value instanceof Collection<?> collection) {
            return collection.isEmpty();
        }
        return false;
    }

    private static @Nullable Object convertAnnotationMemberValue(
        String annotationName,
        String memberName,
        Object value,
        PythonVisitorContext visitorContext
    ) {
        ClassElement memberType = resolveAnnotationMemberType(annotationName, memberName, visitorContext);
        if (memberType != null) {
            return convertAnnotationMemberValue(value, memberType, visitorContext);
        }
        if (value instanceof DecoratorDef nestedDecorator) {
            return toAnnotationDef(nestedDecorator, visitorContext);
        }
        return value;
    }

    private static Object convertAnnotationMemberValue(
        Object value,
        ClassElement memberType,
        PythonVisitorContext visitorContext
    ) {
        if (memberType.isArray()) {
            return convertAnnotationArrayMemberValue(value, memberType.fromArray(), visitorContext);
        }
        if (AnnotationNames.isEnumMember(memberType)) {
            return enumConstantValue(value, memberType);
        }
        if (Class.class.getName().equals(memberType.getName())) {
            return annotationClassLiteralValue(value, visitorContext);
        }
        if (value instanceof DecoratorDef nestedDecorator) {
            return toAnnotationDef(nestedDecorator, visitorContext);
        }
        return AnnotationScalars.coerce(value, memberType);
    }

    private static Object[] convertAnnotationArrayMemberValue(
        Object value,
        ClassElement componentType,
        PythonVisitorContext visitorContext
    ) {
        if (Class.class.getName().equals(componentType.getName())) {
            return convertAnnotationClassArrayMemberValue(value, visitorContext);
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream()
                .map(element -> convertAnnotationMemberValue(element, componentType, visitorContext))
                .toArray();
        }
        if (value instanceof Object[] array) {
            Object[] converted = new Object[array.length];
            for (int i = 0; i < array.length; i++) {
                converted[i] = convertAnnotationMemberValue(array[i], componentType, visitorContext);
            }
            return converted;
        }
        return new Object[] { convertAnnotationMemberValue(value, componentType, visitorContext) };
    }

    private static Object[] convertAnnotationClassArrayMemberValue(
        Object value,
        PythonVisitorContext visitorContext
    ) {
        List<Object> converted = new ArrayList<>();
        collectAnnotationClassValues(value, visitorContext, converted);
        if (converted.stream().allMatch(Class.class::isInstance)) {
            return converted.toArray(Class[]::new);
        }
        if (converted.stream().allMatch(String.class::isInstance)) {
            return convertedAnnotationClassStrings(converted, visitorContext);
        }
        return converted.toArray();
    }

    private static Object[] convertedAnnotationClassStrings(
        List<Object> converted,
        PythonVisitorContext visitorContext
    ) {
        List<String> classNames = new ArrayList<>(converted.size());
        for (Object value : converted) {
            classNames.add(rawClassName((String) value, visitorContext));
        }
        List<VariableDef.StaticField> classLiterals = new ArrayList<>(converted.size());
        for (String className : classNames) {
            ClassElement classElement = visitorContext.getClassElement(className).orElse(null);
            if (classElement == null) {
                return classNames.toArray(String[]::new);
            }
            classLiterals.add(rawClassLiteral(classElement));
        }
        return classLiterals.toArray();
    }

    private static void collectAnnotationClassValues(
        Object value,
        PythonVisitorContext visitorContext,
        List<Object> converted
    ) {
        if (value instanceof Collection<?> collection) {
            for (Object element : collection) {
                collectAnnotationClassValues(element, visitorContext, converted);
            }
            return;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                collectAnnotationClassValues(element, visitorContext, converted);
            }
            return;
        }
        Object classValue = annotationClassLiteralValue(value, visitorContext);
        if (classValue != null) {
            converted.add(classValue);
        }
    }

    private static VariableDef.StaticField enumConstantValue(Object value, ClassElement memberType) {
        ClassTypeDef enumType = rawClassType(memberType);
        return enumType.getStaticField(enumConstantName(value), enumType);
    }

    private static String enumConstantName(Object value) {
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        String stringValue = value.toString();
        int lastDot = stringValue.lastIndexOf('.');
        return lastDot > -1 ? stringValue.substring(lastDot + 1) : stringValue;
    }

    private static @Nullable Object annotationClassLiteralValue(Object value, PythonVisitorContext visitorContext) {
        if (value instanceof String stringValue) {
            return AnnotationNames.rawTypeName(stringValue);
        }
        String className = annotationClassName(value, visitorContext);
        if (className == null) {
            return null;
        }
        String resolvedClassName = rawClassName(className, visitorContext);
        return switch (resolvedClassName) {
            case "boolean" -> boolean.class;
            case "byte" -> byte.class;
            case "char" -> char.class;
            case "double" -> double.class;
            case "float" -> float.class;
            case "int" -> int.class;
            case "long" -> long.class;
            case "short" -> short.class;
            case "void" -> void.class;
            default -> {
                ClassElement classElement = visitorContext.getClassElement(resolvedClassName).orElse(null);
                yield classElement == null ? resolvedClassName : rawClassLiteral(classElement);
            }
        };
    }

    private static VariableDef.StaticField rawClassLiteral(ClassElement classElement) {
        return rawClassType(classElement).getStaticField("class", TypeDef.of(Class.class));
    }

    private static ClassTypeDef rawClassType(ClassElement classElement) {
        ClassElement rawClassElement = classElement.getRawClassElement();
        return ClassTypeDef.of(AnnotationNames.rawTypeName(JavaSignatures.javaTypeName(rawClassElement)), rawClassElement.isInner());
    }

    private static @Nullable String annotationClassName(Object value, PythonVisitorContext visitorContext) {
        if (value == null) {
            return null;
        }
        if (value instanceof AnnotationClassValue<?> annotationClassValue) {
            return rawClassName(annotationClassValue.getName(), visitorContext);
        }
        if (value instanceof Class<?> classValue) {
            return classValue.getName();
        }
        if (value instanceof ClassElement classElement) {
            return rawClassName(classElement.getRawClassElement().getName(), visitorContext);
        }
        return rawClassName(value.toString(), visitorContext);
    }

    private static String rawClassName(String typeName, PythonVisitorContext visitorContext) {
        String rawTypeName = AnnotationNames.rawTypeName(typeName);
        return visitorContext.getClassElement(rawTypeName)
            .map(classElement -> AnnotationNames.rawTypeName(classElement.getRawClassElement().getName()))
            .orElse(rawTypeName);
    }

    private static @Nullable ClassElement resolveAnnotationMemberType(
        String annotationName,
        String memberName,
        PythonVisitorContext visitorContext
    ) {
        ClassElement annotationType = visitorContext.getClassElement(annotationName).orElse(null);
        if (annotationType == null) {
            return null;
        }
        MethodElement annotationMember = annotationType
            .getEnclosedElement(ElementQuery.ALL_METHODS.onlyInstance().named(memberName))
            .orElse(null);
        return annotationMember == null ? null : annotationMember.getReturnType();
    }

    private static final class EmptyAnnotationArray {
        private static final EmptyAnnotationArray INSTANCE = new EmptyAnnotationArray();

        private EmptyAnnotationArray() {
        }

        @Override
        public String toString() {
            return "{}";
        }
    }
}
