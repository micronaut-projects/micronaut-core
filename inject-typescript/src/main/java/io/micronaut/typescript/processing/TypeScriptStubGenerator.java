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
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.InterfaceDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Builds the Java type that stands for each TypeScript type: the same name, type parameters, supertypes, constructor
 * and methods, read from the elements of the TypeScript source. The types carry none of the annotations the
 * decorators name, so the Java annotation processors pass them by: they are what the Java compiler and the generated
 * classes refer to, while the bean definitions are built from the TypeScript elements. An annotation declared in
 * TypeScript becomes a Java annotation type, with the annotations that make it a stereotype.
 *
 * <p>The bodies only throw for now: the TypeScript runtime is not wired to the types yet.</p>
 */
@Internal
final class TypeScriptStubGenerator {

    private static final String NOT_RUNNING = "The TypeScript runtime is not part of this build";
    private static final ClassTypeDef MARKER = ClassTypeDef.of(Void.class);
    private static final String LIST = "java.util.List";

    private final TypeScriptProcessingEnvironment environment;

    TypeScriptStubGenerator(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
    }

    /**
     * @return The definition of the Java type of every TypeScript type and annotation
     */
    List<ObjectDef> generate() {
        List<ObjectDef> definitions = new ArrayList<>();
        for (Type type : environment.types().values()) {
            if (type.isAnnotation()) {
                definitions.add(annotationType(type));
                continue;
            }
            TypeScriptClassElement element = environment.classElement(type);
            definitions.add(switch (type.kind()) {
                case ENUM -> enumType(type);
                case INTERFACE -> interfaceType(element);
                default -> classType(element);
            });
        }
        return definitions;
    }

    private EnumDef enumType(Type type) {
        EnumDef.EnumDefBuilder builder = EnumDef.builder(type.qualifiedName()).addModifiers(Modifier.PUBLIC);
        type.enumConstants().forEach(builder::addEnumConstant);
        return builder.build();
    }

    private InterfaceDef interfaceType(TypeScriptClassElement element) {
        InterfaceDef.InterfaceDefBuilder builder = InterfaceDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(typeVariable(placeholder));
        }
        for (ClassElement extended : element.getInterfaces()) {
            builder.addSuperinterface(type(extended));
        }
        for (MethodElement method : declaredMethods(element)) {
            if (!method.isStatic()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
            }
        }
        return builder.build();
    }

    private ClassDef classType(TypeScriptClassElement element) {
        ClassDef.ClassDefBuilder builder = ClassDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        if (element.isAbstract()) {
            builder.addModifiers(Modifier.ABSTRACT);
        }
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(typeVariable(placeholder));
        }
        Optional<ClassElement> superType = element.getSuperType();
        if (superType.isPresent() && type(superType.get()) instanceof ClassTypeDef superclass) {
            builder.superclass(superclass);
        }
        for (ClassElement implemented : element.getInterfaces()) {
            builder.addSuperinterface(type(implemented));
        }
        // A subclass passes the marker constructor on, so that only the constructor Micronaut calls creates the object
        boolean stubSuperclass = superType.isPresent() && superType.get() instanceof TypeScriptClassElement;
        builder.addMethod(MethodDef.constructor()
            .addModifiers(Modifier.PROTECTED)
            .addParameter("internal", MARKER)
            .build((aThis, parameters) -> superCall(aThis.superRef(), stubSuperclass)));
        for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            MethodDef.MethodDefBuilder definition = MethodDef.constructor().addModifiers(Modifier.PUBLIC);
            addParameters(definition, constructor);
            builder.addMethod(definition.build((aThis, parameters) -> superCall(aThis.superRef(), stubSuperclass)));
        }
        for (MethodElement method : declaredMethods(element)) {
            if (method.isStatic()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.STATIC).buildStatic(parameters -> notRunning()));
            } else if (method.isAbstract()) {
                builder.addMethod(signature(method, Modifier.PUBLIC, Modifier.ABSTRACT).build());
            } else {
                builder.addMethod(signature(method, Modifier.PUBLIC).build((aThis, parameters) -> notRunning()));
            }
        }
        return builder.build();
    }

    private static StatementDef superCall(io.micronaut.sourcegen.model.VariableDef.Super superRef, boolean stubSuperclass) {
        if (!stubSuperclass) {
            return StatementDef.multi(List.of());
        }
        return superRef.invokeSuperConstructor(List.of(MARKER), ExpressionDef.nullValue().cast(MARKER));
    }

    private static StatementDef notRunning() {
        return ClassTypeDef.of(UnsupportedOperationException.class).instantiate(ExpressionDef.constant(NOT_RUNNING)).doThrow();
    }

    private static List<MethodElement> declaredMethods(TypeScriptClassElement element) {
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            // a name Java reserves cannot be declared; such a method is reached through the TypeScript object only
            if (!SourceVersion.isKeyword(method.getName())) {
                methods.add(method);
            }
        }
        return methods;
    }

    private MethodDef.MethodDefBuilder signature(MethodElement method, Modifier... modifiers) {
        MethodDef.MethodDefBuilder definition = MethodDef.builder(method.getName()).addModifiers(modifiers).returns(type(method.getReturnType()));
        for (GenericPlaceholderElement placeholder : method.getDeclaredTypeVariables()) {
            definition.addTypeVariable(typeVariable(placeholder));
        }
        addParameters(definition, method);
        return definition;
    }

    private void addParameters(MethodDef.MethodDefBuilder definition, MethodElement method) {
        for (ParameterElement parameter : method.getParameters()) {
            String name = parameter.getName();
            definition.addParameter(SourceVersion.isKeyword(name) ? name + "_" : name, type(parameter.getType()));
        }
    }

    private TypeDef.TypeVariable typeVariable(GenericPlaceholderElement placeholder) {
        List<TypeDef> bounds = new ArrayList<>();
        for (ClassElement bound : placeholder.getBounds()) {
            if (!bound.getName().equals(Object.class.getName())) {
                bounds.add(type(bound));
            }
        }
        return TypeDef.variable(placeholder.getVariableName(), bounds);
    }

    /** The Java type of an element, with the type arguments the source gave it. */
    private TypeDef type(ClassElement element) {
        if (element instanceof GenericPlaceholderElement placeholder) {
            // a plain class type named like the variable is written as the variable, wherever it is in scope
            return ClassTypeDef.of(placeholder.getVariableName());
        }
        if (element.isPrimitive()) {
            return element.getName().equals("void") ? TypeDef.VOID : TypeDef.primitive(element.getName());
        }
        ClassTypeDef raw = ClassTypeDef.of(element.getName());
        if (!hasTypeArguments(element)) {
            return raw;
        }
        List<TypeDef> arguments = new ArrayList<>();
        for (ClassElement argument : element.getTypeArguments().values()) {
            arguments.add(type(argument));
        }
        return TypeDef.parameterized(raw, arguments);
    }

    /** Whether the source gave a type its arguments. A type used without them reports its own parameters instead. */
    private static boolean hasTypeArguments(ClassElement element) {
        if (element instanceof TypeScriptClassElement declared) {
            return declared.hasExplicitTypeArguments();
        }
        Map<String, ClassElement> arguments = element.getTypeArguments();
        if (arguments.isEmpty()) {
            return false;
        }
        for (ClassElement argument : arguments.values()) {
            boolean ownParameter = argument instanceof GenericPlaceholderElement placeholder
                && placeholder.getDeclaringElement().filter(declaring -> declaring.getName().equals(element.getName())).isPresent();
            if (!ownParameter) {
                return true;
            }
        }
        return false;
    }

    private AnnotationObjectDef annotationType(Type type) {
        AnnotationObjectDef.AnnotationObjectDefBuilder builder = AnnotationObjectDef.builder(type.qualifiedName())
            .addModifiers(Modifier.PUBLIC)
            .addAnnotation(AnnotationDef.builder(Retention.class).addMember("value", RetentionPolicy.RUNTIME).build());
        for (Annotation stereotype : type.annotations()) {
            builder.addAnnotation(annotation(stereotype));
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

    /** An annotation as it is written on a Java declaration. */
    private AnnotationDef annotation(Annotation annotation) {
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(ClassTypeDef.of(annotation.name()));
        annotation.members().forEach((member, value) -> {
            String memberTypeName = memberTypeName(annotation.name(), member);
            if (value instanceof List<?> list) {
                List<Object> values = new ArrayList<>();
                for (Object item : list) {
                    values.add(memberValue(item, memberTypeName));
                }
                builder.addMember(member, values);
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
            case EnumValue constant -> ClassTypeDef.of(constant.type()).getStaticField(constant.constant(), ClassTypeDef.of(constant.type()));
            case Annotation nested -> annotation(nested);
            default -> value;
        };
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
}
