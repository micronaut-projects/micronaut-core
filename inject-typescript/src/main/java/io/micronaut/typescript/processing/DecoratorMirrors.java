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
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.AnnotationValueVisitor;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Presents a decorator as the annotation it names. The annotation type is the Java one, so its members, defaults,
 * stereotypes and aliases are read from it exactly as for an annotation written in Java; only the values come from
 * the TypeScript source, converted to the type the member declares.
 */
@Internal
final class DecoratorMirrors {

    private final Elements elements;
    private final Types types;

    DecoratorMirrors(Elements elements, Types types) {
        this.elements = elements;
        this.types = types;
    }

    List<AnnotationMirror> mirrors(List<Annotation> decorators) {
        List<AnnotationMirror> mirrors = new ArrayList<>(decorators.size());
        for (Annotation decorator : decorators) {
            mirrors.add(mirror(decorator));
        }
        return mirrors;
    }

    private AnnotationMirror mirror(Annotation decorator) {
        TypeElement type = elements.getTypeElement(decorator.name());
        if (type == null || type.getKind() != ElementKind.ANNOTATION_TYPE) {
            throw new IllegalStateException("The decorator @" + decorator.name() + " names no annotation type of the compilation");
        }
        Map<ExecutableElement, AnnotationValue> values = new LinkedHashMap<>();
        for (ExecutableElement member : ElementFilter.methodsIn(type.getEnclosedElements())) {
            Object value = decorator.members().get(member.getSimpleName().toString());
            if (value != null) {
                values.put(member, value(decorator, member, value, member.getReturnType()));
            }
        }
        return new Mirror((DeclaredType) type.asType(), values);
    }

    private AnnotationValue value(Annotation decorator, ExecutableElement member, Object written, TypeMirror type) {
        if (type.getKind() == TypeKind.ARRAY) {
            TypeMirror component = ((ArrayType) type).getComponentType();
            List<AnnotationValue> items = new ArrayList<>();
            for (Object item : written instanceof List<?> list ? list : List.of(written)) {
                items.add(value(decorator, member, item, component));
            }
            return new Value(items);
        }
        // a name of a Java type is a constant of an enum, or a constant the type declares, as MediaType.TEXT_PLAIN
        Object declared = written instanceof EnumValue named ? constant(named) : null;
        Object value = declared == null ? written : declared;
        Object converted = switch (type.getKind()) {
            case BOOLEAN -> value instanceof Boolean ? value : null;
            case BYTE -> value instanceof Number number && isWhole(number, Byte.MIN_VALUE, Byte.MAX_VALUE) ? (Object) number.byteValue() : null;
            case SHORT -> value instanceof Number number && isWhole(number, Short.MIN_VALUE, Short.MAX_VALUE) ? (Object) number.shortValue() : null;
            case INT -> value instanceof Number number && isWhole(number, Integer.MIN_VALUE, Integer.MAX_VALUE) ? (Object) number.intValue() : null;
            case LONG -> value instanceof Number number && isWhole(number, Long.MIN_VALUE, Long.MAX_VALUE) ? (Object) number.longValue() : null;
            case FLOAT -> value instanceof Number number && !Float.isInfinite(number.floatValue()) ? (Object) number.floatValue() : null;
            case DOUBLE -> value instanceof Number number ? (Object) number.doubleValue() : null;
            case CHAR -> value instanceof Character ? value : value instanceof String text && text.length() == 1 ? (Object) text.charAt(0) : null;
            case DECLARED -> declared(value, (DeclaredType) type);
            default -> null;
        };
        if (converted == null) {
            throw new IllegalStateException("The value " + (written instanceof EnumValue named ? named.type() + "." + named.constant() : String.valueOf(value))
                + " of the member " + member.getSimpleName() + " of @" + decorator.name() + " is not a " + type);
        }
        return new Value(converted);
    }

    // Whether an integer type that holds the numbers between two has this one, which Java would not narrow either
    static boolean isWhole(Number number, long smallest, long largest) {
        if (number instanceof Long || number instanceof Integer || number instanceof Short || number instanceof Byte) {
            // compared as it is: a long that a double has no room for is not rounded
            long whole = number.longValue();
            return whole >= smallest && whole <= largest;
        }
        if (number instanceof java.math.BigInteger big) {
            return big.bitLength() < Long.SIZE && big.longValue() >= smallest && big.longValue() <= largest;
        }
        double value = number.doubleValue();
        // the largest of a long is no double: a double below the next one, 2^63, is a long
        return value == Math.rint(value) && value >= smallest && value < (double) largest + 1.0;
    }

    // The value of a constant a Java type declares: a static final field the compiler knows the value of. Null for
    // a constant of an enum, and for a field whose value is worked out when the class is loaded.
    private @Nullable Object constant(EnumValue named) {
        TypeElement type = elements.getTypeElement(named.type());
        if (type == null || type.getKind() == ElementKind.ENUM) {
            return null;
        }
        for (VariableElement field : ElementFilter.fieldsIn(elements.getAllMembers(type))) {
            if (field.getSimpleName().contentEquals(named.constant())) {
                return field.getConstantValue();
            }
        }
        return null;
    }

    private @Nullable Object declared(Object value, DeclaredType type) {
        Element element = type.asElement();
        if (element.getKind() == ElementKind.ENUM) {
            String constant = value instanceof EnumValue enumValue ? enumValue.constant() : value instanceof String text ? text : null;
            Element named = constant == null ? null : enumConstant(element, constant);
            // a member of an enum of TypeScript, ExtraLarge, is the constant EXTRA_LARGE
            String renamed = named == null && value instanceof EnumValue member ? member.javaConstant() : null;
            if (renamed != null) {
                return enumConstant(element, renamed);
            }
            // a member of a union of string literals, fast or very-slow, is a constant of Java, FAST or VERY_SLOW
            if (named == null && value instanceof String text) {
                for (Element enclosed : element.getEnclosedElements()) {
                    if (enclosed.getKind() == ElementKind.ENUM_CONSTANT && lettersOf(enclosed.getSimpleName().toString()).equals(lettersOf(text))) {
                        return enclosed;
                    }
                }
            }
            return named;
        }
        if (element.getKind() == ElementKind.ANNOTATION_TYPE) {
            if (value instanceof ClassValue named && named.name().equals(((TypeElement) element).getQualifiedName().toString())) {
                // an annotation without members, written by its name alone as it is on a declaration
                return mirror(new Annotation(named.name(), Map.of()));
            }
            return value instanceof Annotation nested ? mirror(nested) : null;
        }
        String name = ((TypeElement) element).getQualifiedName().toString();
        if (name.equals(Class.class.getName())) {
            return value instanceof ClassValue classValue ? classType(classValue.name()) : null;
        }
        return name.equals(String.class.getName()) && value instanceof String ? value : null;
    }

    // The type a class literal of Java names: a primitive, void, an array, or a class, a nested one by its binary
    // name or by the name Java writes it with
    private @Nullable TypeMirror classType(String name) {
        int dimensions = 0;
        String component = name;
        while (component.endsWith("[]")) {
            component = component.substring(0, component.length() - 2);
            dimensions++;
        }
        TypeMirror type = switch (component) {
            case "boolean" -> types.getPrimitiveType(TypeKind.BOOLEAN);
            case "byte" -> types.getPrimitiveType(TypeKind.BYTE);
            case "short" -> types.getPrimitiveType(TypeKind.SHORT);
            case "int" -> types.getPrimitiveType(TypeKind.INT);
            case "long" -> types.getPrimitiveType(TypeKind.LONG);
            case "char" -> types.getPrimitiveType(TypeKind.CHAR);
            case "float" -> types.getPrimitiveType(TypeKind.FLOAT);
            case "double" -> types.getPrimitiveType(TypeKind.DOUBLE);
            case "void" -> dimensions == 0 ? types.getNoType(TypeKind.VOID) : null;
            default -> {
                TypeElement named = elements.getTypeElement(component);
                // a $ after the first character separates a nested class from the class it is declared in
                if (named == null && component.indexOf('$', 1) >= 0) {
                    named = elements.getTypeElement(component.replace('$', '.'));
                }
                yield named == null ? null : types.erasure(named.asType());
            }
        };
        for (int i = 0; type != null && i < dimensions; i++) {
            type = types.getArrayType(type);
        }
        return type;
    }

    private static @Nullable Element enumConstant(Element type, String name) {
        for (Element enclosed : type.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.ENUM_CONSTANT && enclosed.getSimpleName().contentEquals(name)) {
                return enclosed;
            }
        }
        return null;
    }

    private static String lettersOf(String name) {
        return name.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
    }

    private record Mirror(DeclaredType type, Map<ExecutableElement, AnnotationValue> values) implements AnnotationMirror {
        @Override
        public DeclaredType getAnnotationType() {
            return type;
        }

        @Override
        public Map<? extends ExecutableElement, ? extends AnnotationValue> getElementValues() {
            return values;
        }

        @Override
        public String toString() {
            return "@" + type;
        }
    }

    private record Value(Object value) implements AnnotationValue {
        @Override
        public Object getValue() {
            return value;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <R, P> R accept(AnnotationValueVisitor<R, P> visitor, P parameter) {
            return switch (value) {
                case Boolean flag -> visitor.visitBoolean(flag, parameter);
                case Byte number -> visitor.visitByte(number, parameter);
                case Short number -> visitor.visitShort(number, parameter);
                case Integer number -> visitor.visitInt(number, parameter);
                case Long number -> visitor.visitLong(number, parameter);
                case Float number -> visitor.visitFloat(number, parameter);
                case Double number -> visitor.visitDouble(number, parameter);
                case Character character -> visitor.visitChar(character, parameter);
                case String text -> visitor.visitString(text, parameter);
                case TypeMirror type -> visitor.visitType(type, parameter);
                case VariableElement constant -> visitor.visitEnumConstant(constant, parameter);
                case AnnotationMirror annotation -> visitor.visitAnnotation(annotation, parameter);
                case List<?> items -> visitor.visitArray((List<? extends AnnotationValue>) items, parameter);
                default -> visitor.visitUnknown(this, parameter);
            };
        }

        @Override
        public String toString() {
            return String.valueOf(value);
        }
    }
}
