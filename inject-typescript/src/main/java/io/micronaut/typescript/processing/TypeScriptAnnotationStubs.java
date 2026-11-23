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
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes annotations in Java: the annotation type that stands for an annotation declared in TypeScript, and a
 * decorator as the annotation it is on a Java declaration.
 */
@Internal
final class TypeScriptAnnotationStubs {

    private static final String LIST = "java.util.List";

    private final TypeScriptProcessingEnvironment environment;

    TypeScriptAnnotationStubs(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
    }

    /**
     * Adds the imports a source lacks. Micronaut Sourcegen writes a class that is the value of a member of an
     * annotation by its simple name, and imports it for a class and not for an annotation type:
     * {@code @Requires(beans = DataSource.class)} on an annotation declared in TypeScript did not compile. A class
     * that another declares it imports for neither: {@code @TestMethodOrder(MethodOrderer.OrderAnnotation.class)}.
     *
     * @param source The Java source Sourcegen wrote
     * @param type The type the source declares, or null for one that stands for no type of the sources
     * @return The source with an import for each class its annotations name
     */
    static String withImports(String source, @Nullable Type type) {
        if (type == null) {
            return source;
        }
        List<String> named = new ArrayList<>();
        type.annotations().forEach(annotation -> classes(annotation, named));
        type.methods().forEach(member -> member.annotations().forEach(annotation -> classes(annotation, named)));
        type.memberDefaults().values().forEach(value -> classes(value, named));
        StringBuilder imports = new StringBuilder();
        for (String name : named) {
            int dot = name.lastIndexOf('.');
            String packageName = dot < 0 ? "" : name.substring(0, dot);
            if (!type.isAnnotation() && (packageName.isEmpty() || !Character.isUpperCase(packageName.charAt(packageName.lastIndexOf('.') + 1)))) {
                // a class of a package, which Sourcegen imports
                continue;
            }
            String statement = "import " + name + ";\n";
            if (dot > 0 && !packageName.equals("java.lang") && !packageName.equals(type.packageName()) && !source.contains(statement) && imports.indexOf(statement) < 0) {
                imports.append(statement);
            }
        }
        int packageEnd = source.startsWith("package ") ? source.indexOf('\n') + 1 : 0;
        return imports.isEmpty() ? source : source.substring(0, packageEnd) + "\n" + imports + source.substring(packageEnd);
    }

    private static void classes(Object value, List<String> named) {
        if (value instanceof ClassValue type) {
            named.add(type.name());
        } else if (value instanceof Annotation annotation) {
            annotation.members().values().forEach(member -> classes(member, named));
        } else if (value instanceof List<?> list) {
            list.forEach(item -> classes(item, named));
        }
    }

    /**
     * @param type An annotation declared in TypeScript
     * @return The Java annotation type that stands for it
     */
    AnnotationObjectDef annotationType(Type type) {
        AnnotationObjectDef.AnnotationObjectDefBuilder builder = AnnotationObjectDef.builder(type.qualifiedName())
            .addModifiers(Modifier.PUBLIC)
            .addAnnotation(AnnotationDef.builder(Retention.class).addMember("value", RetentionPolicy.RUNTIME).build());
        for (Annotation stereotype : type.annotations()) {
            // an annotation of TypeScript is always kept for the run time, which is written above
            if (!stereotype.name().equals(Retention.class.getName())) {
                builder.addAnnotation(annotation(stereotype));
            }
        }
        for (Method member : type.methods()) {
            TypeDef memberType = memberType(member.returnType());
            AnnotationObjectDef.AnnotationMemberDefBuilder definition = AnnotationObjectDef.AnnotationMemberDef.builder(member.name(), memberType);
            for (Annotation annotation : member.annotations()) {
                definition.addAnnotation(annotation(annotation));
            }
            Object defaultValue = type.memberDefaults().get(member.name());
            if (defaultValue != null) {
                definition.withDefault(defaultValue(defaultValue, member.returnType(), memberType));
            }
            builder.addMember(definition.build());
        }
        return builder.build();
    }

    private static TypeDef memberType(TypeReference reference) {
        // a list is how TypeScript writes the array a member of a Java annotation is
        if (reference.name().equals(LIST) && reference.arguments().size() == 1) {
            return memberType(reference.arguments().get(0)).array();
        }
        return switch (reference.name()) {
            case "int", "long", "double", "boolean" -> TypeDef.primitive(reference.name());
            case "java.lang.String" -> TypeDef.STRING;
            default -> ClassTypeDef.of(reference.name());
        };
    }

    private ExpressionDef defaultValue(Object value, TypeReference reference, TypeDef memberType) {
        if (memberType instanceof TypeDef.Array arrayType) {
            TypeReference component = reference.arguments().get(0);
            List<?> items = value instanceof List<?> list ? list : List.of(value);
            Object[] converted = new Object[items.size()];
            for (int i = 0; i < converted.length; i++) {
                converted[i] = memberValue(items.get(i), component.name());
            }
            // an annotation default is written as an array initializer, which is how an array constant is rendered
            return new ExpressionDef.Constant(arrayType, converted);
        }
        Object converted = memberValue(value, reference.name());
        if (converted instanceof ExpressionDef expression) {
            return expression;
        }
        return memberType instanceof TypeDef.Primitive ? ExpressionDef.primitiveConstant(converted) : ExpressionDef.constant(converted);
    }

    /**
     * @param annotation A decorator that is a Java annotation
     * @return The annotation as it is written on a Java declaration
     */
    AnnotationDef annotation(Annotation annotation) {
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(ClassTypeDef.of(annotation.name()));
        annotation.members().forEach((member, value) -> {
            String memberTypeName = memberTypeName(annotation.name(), member);
            if (value instanceof List<?> list) {
                List<Object> values = new ArrayList<>();
                for (Object item : list) {
                    values.add(memberValue(item, memberTypeName));
                }
                // Sourcegen leaves out a member whose list has no elements, and writes what it does not know as it is
                builder.addMember(member, values.isEmpty() ? new SourceText("{}") : values);
            } else {
                builder.addMember(member, memberValue(value, memberTypeName));
            }
        });
        return builder.build();
    }

    /** The value of an annotation member as sourcegen writes it, converted to the type the member declares. */
    private Object memberValue(Object value, @Nullable String memberTypeName) {
        return switch (value) {
            case Number number -> switch (String.valueOf(memberTypeName)) {
                case "long" -> (Object) number.longValue();
                case "double" -> (Object) number.doubleValue();
                case "float" -> (Object) number.floatValue();
                case "short" -> (Object) number.shortValue();
                case "byte" -> (Object) number.byteValue();
                default -> number instanceof Double && memberTypeName == null ? (Object) number : (Object) number.intValue();
            };
            case ClassValue type -> ClassTypeDef.of(type.name());
            case String text -> unionConstant(text, memberTypeName);
            case EnumValue constant -> ClassTypeDef.of(constant.type()).getStaticField(constant.constant(), ClassTypeDef.of(constant.type()));
            case Annotation nested -> annotation(nested);
            default -> value;
        };
    }

    // A string, or the constant of Java where the member is of a union of string literals that has a name
    private Object unionConstant(String text, @Nullable String memberTypeName) {
        Type union = memberTypeName == null ? null : environment.types().get(memberTypeName);
        if (union != null && union.isEnum()) {
            for (String constant : union.enumConstants()) {
                if (text.equals(TypeScriptEnumStubs.value(union, constant))) {
                    return ClassTypeDef.of(union.qualifiedName()).getStaticField(constant, ClassTypeDef.of(union.qualifiedName()));
                }
            }
        }
        return text;
    }

    /** The name of the type of a member of an annotation, or of its component if it is an array. */
    private @Nullable String memberTypeName(String annotationName, String member) {
        Type declared = environment.types().get(annotationName);
        if (declared != null) {
            for (Method candidate : declared.methods()) {
                if (candidate.name().equals(member)) {
                    TypeReference type = candidate.returnType();
                    return type.name().equals(LIST) && type.arguments().size() == 1 ? type.arguments().get(0).name() : type.name();
                }
            }
            return null;
        }
        return environment.java().getClassElement(annotationName)
            .flatMap(annotationType -> annotationType.getEnclosedElements(ElementQuery.ALL_METHODS.named(member)).stream().findFirst())
            .map(method -> {
                ClassElement type = method.getReturnType();
                return type.isArray() ? type.fromArray().getName() : type.getName();
            })
            .orElse(null);
    }

    private record SourceText(String text) {
        @Override
        public String toString() {
            return text;
        }
    }
}
