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
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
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
import javax.lang.model.element.TypeElement;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Writes annotations in Java: the annotation type that stands for an annotation declared in TypeScript, and a
 * decorator as the annotation it is on a Java declaration.
 */
@Internal
final class TypeScriptAnnotationStubs {

    static final String VETOED = "io.micronaut.core.annotation.Vetoed";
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
        // the members of an annotation, the methods of an interface and the constructors of a class, with their parameters
        List<Method> declared = new ArrayList<>(type.methods());
        if (type.constructor() != null) {
            declared.add(type.constructor());
        }
        declared.addAll(type.otherConstructors());
        for (Method member : declared) {
            member.annotations().forEach(annotation -> classes(annotation, named));
            member.parameters().forEach(parameter -> parameter.annotations().forEach(annotation -> classes(annotation, named)));
        }
        type.fields().forEach(field -> field.annotations().forEach(annotation -> classes(annotation, named)));
        type.memberDefaults().values().forEach(value -> classes(value, named));
        StringBuilder imports = new StringBuilder();
        // A simple name is imported once: a second class of that name would make the source fail to compile, and
        // stays as Sourcegen wrote it. So is one the source declares or imports already.
        Set<String> simpleNames = new HashSet<>();
        simpleNames.add(type.name());
        source.lines().filter(line -> line.startsWith("import ") && !line.startsWith("import static ") && line.endsWith(";"))
            .forEach(line -> simpleNames.add(line.substring(line.lastIndexOf('.') + 1, line.length() - 1)));
        for (String name : named) {
            int dot = name.lastIndexOf('.');
            String packageName = dot < 0 ? "" : name.substring(0, dot);
            if (!type.isAnnotation() && (packageName.isEmpty() || !Character.isUpperCase(packageName.charAt(packageName.lastIndexOf('.') + 1)))) {
                // a class of a package, which Sourcegen imports
                continue;
            }
            String statement = "import " + name + ";\n";
            if (dot > 0 && !packageName.equals("java.lang") && !packageName.equals(type.packageName()) && !source.contains(statement) && imports.indexOf(statement) < 0
                && simpleNames.add(name.substring(dot + 1))) {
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
            case "int", "long", "double", "boolean", "float", "short", "byte", "char" -> TypeDef.primitive(reference.name());
            case "java.lang.String" -> TypeDef.STRING;
            default -> JavaTypeNames.of(reference.name());
        };
    }

    private ExpressionDef defaultValue(Object value, TypeReference reference, TypeDef memberType) {
        if (memberType instanceof TypeDef.Array) {
            TypeReference component = reference.arguments().get(0);
            List<?> items = value instanceof List<?> list ? list : List.of(value);
            Object[] converted = new Object[items.size()];
            for (int i = 0; i < converted.length; i++) {
                converted[i] = new SourceText(sourceText(items.get(i), component.name()));
            }
            // An annotation default is written as an array initializer, which is how an array constant is rendered. The
            // items are written by their own type, which Sourcegen knows for strings and numbers only.
            return new ExpressionDef.Constant(TypeDef.OBJECT.array(), converted);
        }
        Object converted = memberValue(value, reference.name());
        if (converted instanceof AnnotationDef || converted instanceof SourceText) {
            return new ExpressionDef.Constant(memberType, new SourceText(sourceText(value, reference.name())));
        }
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
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(JavaTypeNames.of(annotation.name()));
        annotation.members().forEach((member, value) -> {
            String memberTypeName = memberTypeName(annotation.name(), member);
            if (value instanceof List<?> list && list.isEmpty()) {
                // Sourcegen writes a member for each item of a list, and none for no item
                builder.addMember(member, new SourceText("{}"));
            } else if (value instanceof List<?> list) {
                List<Object> values = new ArrayList<>();
                for (Object item : list) {
                    values.add(written(memberValue(item, memberTypeName)));
                }
                builder.addMember(member, values);
            } else {
                builder.addMember(member, written(memberValue(value, memberTypeName)));
            }
        });
        return builder.build();
    }

    /**
     * @param declared The annotations of a declaration of the sources
     * @param target   What the Java declaration is that stands for it
     * @return Those that a framework finds by reflection, as they are written on the Java declaration: the ones Java
     *     keeps for the run time, as it does every annotation that is declared in TypeScript, and allows there. A
     *     parameter of a constructor that declares a property may have an annotation of a field, which it does not.
     */
    List<AnnotationDef> reflected(List<Annotation> declared, ElementType target) {
        return declared.stream().filter(annotation -> isReflected(annotation.name(), target)).map(this::annotation).toList();
    }

    private boolean isReflected(String annotationName, ElementType target) {
        if (annotationName.equals(VETOED)) {
            // the generated class has it already
            return false;
        }
        Type declared = environment.types().get(annotationName);
        if (declared != null) {
            return declared.annotations().stream().filter(annotation -> annotation.name().equals(Target.class.getName()))
                .allMatch(annotation -> isTarget(annotation.members().get("value"), target));
        }
        TypeElement type = environment.java().getElements().getTypeElement(annotationName.replace('$', '.'));
        Retention retention = type == null ? null : type.getAnnotation(Retention.class);
        if (retention == null || retention.value() != RetentionPolicy.RUNTIME) {
            return false;
        }
        Target targets = type.getAnnotation(Target.class);
        return targets == null || Arrays.asList(targets.value()).contains(target);
    }

    private static boolean isTarget(@Nullable Object value, ElementType target) {
        return value instanceof List<?> list ? list.stream().anyMatch(item -> isTarget(item, target))
            : value instanceof EnumValue constant && constant.constant().equals(target.name());
    }

    // Sourcegen writes a long in an annotation as an int, which a large one is not
    private static Object written(Object value) {
        return value instanceof Long number ? new SourceText(number + "L") : value;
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
                default -> number instanceof Double && memberTypeName == null ? number : (Object) number.intValue();
            };
            case ClassValue type when isAnnotation(type, memberTypeName) -> annotation(new Annotation(type.name(), Map.of()));
            // by its full name: Sourcegen imports no class that only an annotation names
            case ClassValue type -> new SourceText(type.name() + ".class");
            case String text -> unionConstant(text, memberTypeName);
            case EnumValue constant -> JavaTypeNames.of(constant.type()).getStaticField(enumConstant(constant), JavaTypeNames.of(constant.type()));
            case Annotation nested -> annotation(nested);
            default -> value;
        };
    }

    // an annotation without members, written by its name alone as it is on a declaration
    private static boolean isAnnotation(ClassValue type, @Nullable String memberTypeName) {
        return memberTypeName != null && type.name().equals(memberTypeName.replace('$', '.'));
    }

    /** The value of an annotation member as it is written in Java. */
    private String sourceText(Object value, @Nullable String memberTypeName) {
        return switch (value) {
            case List<?> list -> list.stream().map(item -> sourceText(item, memberTypeName)).collect(Collectors.joining(", ", "{", "}"));
            case ClassValue type -> isAnnotation(type, memberTypeName) ? "@" + type.name() : type.name() + ".class";
            case EnumValue constant -> constant.type() + "." + enumConstant(constant);
            case Annotation nested -> "@" + nested.name() + nested.members().entrySet().stream()
                .map(member -> member.getKey() + " = " + sourceText(member.getValue(), memberTypeName(nested.name(), member.getKey())))
                .collect(Collectors.joining(", ", "(", ")"));
            default -> environment.java().getElements().getConstantExpression(memberValue(value, memberTypeName));
        };
    }

    // a member of an enum of TypeScript, ExtraLarge, is the constant EXTRA_LARGE
    private String enumConstant(EnumValue named) {
        Type declared = environment.types().get(named.type());
        String renamed = declared == null || declared.enumConstants().contains(named.constant()) ? null : named.javaConstant();
        return renamed == null ? named.constant() : renamed;
    }

    // A string, or the constant of Java where the member is of a union of string literals that has a name
    private Object unionConstant(String text, @Nullable String memberTypeName) {
        Type union = memberTypeName == null ? null : environment.types().get(memberTypeName);
        if (union != null && union.isEnum()) {
            for (String constant : union.enumConstants()) {
                if (text.equals(TypeScriptEnumStubs.value(union, constant))) {
                    return JavaTypeNames.of(union.qualifiedName()).getStaticField(constant, JavaTypeNames.of(union.qualifiedName()));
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

    /**
     * What Sourcegen writes as it is.
     *
     * @param text The text
     */
    private record SourceText(String text) {
        @Override
        public String toString() {
            return text;
        }
    }
}
