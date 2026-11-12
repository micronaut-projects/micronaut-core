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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.utils.EnclosedElementsQuery;
import io.micronaut.polyglot.processing.GuestClassElement;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.TypeElement;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A class, interface or enum of a TypeScript source.
 */
@Internal
final class TypeScriptClassElement extends AbstractTypeScriptElement implements ArrayableClassElement, GuestClassElement {

    static final String JS_BEAN_HOLDER = "io.micronaut.context.typescript.JsBeanHolder";

    private static final Method IMPLICIT_CONSTRUCTOR = new Method("constructor", false, false, List.of(), List.of(), TypeReference.VOID, List.of());

    private final Type type;
    private final @Nullable Map<String, ClassElement> boundTypeArguments;
    private final int arrayDimensions;
    private final Members members = new Members();
    private @Nullable List<TypeScriptGenericPlaceholderElement> placeholders;
    private @Nullable Map<String, ClassElement> typeArguments;

    TypeScriptClassElement(TypeScriptProcessingEnvironment environment, Type type, @Nullable Map<String, ClassElement> boundTypeArguments, int arrayDimensions) {
        super(environment);
        this.type = type;
        this.boundTypeArguments = boundTypeArguments;
        this.arrayDimensions = arrayDimensions;
    }

    @Override
    public String getName() {
        return type.qualifiedName();
    }

    @Override
    public String getPackageName() {
        return type.packageName();
    }

    @Override
    public Type getNativeType() {
        return type;
    }

    @Override
    public TypeElement element() {
        return environment.stubs().type(type);
    }

    @Override
    public boolean isAbstract() {
        return type.kind() == TypeKind.ABSTRACT_CLASS || type.kind() == TypeKind.INTERFACE;
    }

    @Override
    public boolean isInterface() {
        return type.kind() == TypeKind.INTERFACE;
    }

    @Override
    public boolean isEnum() {
        return type.kind() == TypeKind.ENUM;
    }

    @Override
    public boolean isArray() {
        return arrayDimensions > 0;
    }

    @Override
    public int getArrayDimensions() {
        return arrayDimensions;
    }

    @Override
    public ClassElement withArrayDimensions(int dimensions) {
        return new TypeScriptClassElement(environment, type, boundTypeArguments, dimensions);
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredGenericPlaceholders() {
        List<TypeScriptGenericPlaceholderElement> declared = placeholders;
        if (declared == null) {
            declared = new ArrayList<>();
            for (TypeParameter parameter : type.typeParameters()) {
                declared.add(new TypeScriptGenericPlaceholderElement(environment, parameter, this, this::declaredVariables, 0));
            }
            placeholders = declared;
        }
        return declared;
    }

    private Map<String, ClassElement> declaredVariables() {
        Map<String, ClassElement> variables = new LinkedHashMap<>();
        for (GenericPlaceholderElement placeholder : getDeclaredGenericPlaceholders()) {
            variables.put(placeholder.getVariableName(), placeholder);
        }
        return variables;
    }

    @Override
    public Map<String, ClassElement> getTypeArguments() {
        Map<String, ClassElement> arguments = typeArguments;
        if (arguments == null) {
            arguments = declaredVariables();
            if (boundTypeArguments != null) {
                for (Map.Entry<String, ClassElement> argument : arguments.entrySet()) {
                    ClassElement bound = boundTypeArguments.get(argument.getKey());
                    if (bound != null) {
                        argument.setValue(bound);
                    }
                }
            }
            typeArguments = arguments;
        }
        return arguments;
    }

    @Override
    public boolean isRawType() {
        // named without type arguments, which the declaration itself is not: it has its own type parameters
        return boundTypeArguments != null && boundTypeArguments.isEmpty() && !type.typeParameters().isEmpty();
    }

    @Override
    public ClassElement withTypeArguments(Map<String, ClassElement> newTypeArguments) {
        return new TypeScriptClassElement(environment, type, newTypeArguments, arrayDimensions);
    }

    @Override
    public Optional<ClassElement> getSuperType() {
        TypeReference superclass = type.superclass();
        return superclass == null ? Optional.empty() : Optional.of(environment.resolve(superclass, getTypeArguments(), true));
    }

    @Override
    public Collection<ClassElement> getInterfaces() {
        List<ClassElement> interfaces = new ArrayList<>();
        if (holdsJavaScriptObject()) {
            // what the Java type of the class adds, so that the beans written in TypeScript can be asked for as such
            environment.java().getClassElement(JS_BEAN_HOLDER).ifPresent(interfaces::add);
        }
        for (TypeReference reference : type.interfaces()) {
            // a class of the application can be named in an implements clause, where it only contributes its shape
            Type declared = environment.types().get(reference.name());
            if (declared == null || declared.kind() == TypeKind.INTERFACE) {
                interfaces.add(environment.resolve(reference, getTypeArguments(), true));
            }
        }
        return interfaces;
    }

    /**
     * @return Whether the Java type of this class is the one of its chain that holds the JavaScript objects: a class
     *     that extends no other class of the application
     */
    boolean holdsJavaScriptObject() {
        TypeReference superclass = type.superclass();
        return type.isClass() && arrayDimensions == 0 && (superclass == null || !environment.types().containsKey(superclass.name()));
    }

    @Override
    public boolean isAssignable(String name) {
        if (name.equals(Object.class.getName())) {
            return true;
        }
        if (isArray()) {
            return false;
        }
        if (name.equals(getName())) {
            return true;
        }
        Optional<ClassElement> superType = getSuperType();
        if (superType.isPresent() && superType.get().isAssignable(name)) {
            return true;
        }
        for (ClassElement implemented : getInterfaces()) {
            if (implemented.isAssignable(name)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isAssignable(ClassElement other) {
        return isAssignable(other.getName());
    }

    @Override
    public <T extends Element> List<T> getEnclosedElements(ElementQuery<T> query) {
        return members.getEnclosedElements(this, query);
    }

    @Override
    protected TypeScriptClassElement copyThis() {
        return new TypeScriptClassElement(environment, type, boundTypeArguments, arrayDimensions);
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (ClassElement) copyWith(annotationMetadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptClassElement element && element.getName().equals(getName()) && element.arrayDimensions == arrayDimensions;
    }

    @Override
    public int hashCode() {
        return getName().hashCode();
    }

    /**
     * The members of the class and of the TypeScript types it extends. What a Java supertype declares is not among
     * them yet.
     */
    private final class Members extends EnclosedElementsQuery<Type, Member> {

        @Override
        protected Member getNativeType(Element element) {
            return ((TypeScriptMethodElement) element).member();
        }

        @Override
        protected boolean hasAnnotation(Member element, Class<? extends Annotation> annotation) {
            return element.method().annotations().stream().anyMatch(decorator -> decorator.name().equals(annotation.getName()));
        }

        @Override
        protected String getElementName(Member element) {
            return element.method().name();
        }

        @Override
        protected @Nullable Type getSuperClass(Type classNode) {
            TypeReference superclass = classNode.superclass();
            return superclass == null ? null : environment.types().get(superclass.name());
        }

        @Override
        protected Collection<Type> getInterfaces(Type classNode) {
            List<Type> interfaces = new ArrayList<>();
            for (TypeReference reference : classNode.interfaces()) {
                Type declared = environment.types().get(reference.name());
                if (declared != null && declared.kind() == TypeKind.INTERFACE) {
                    interfaces.add(declared);
                }
            }
            return interfaces;
        }

        @Override
        protected List<Member> getEnclosedElements(Type classNode, ElementQuery.Result<?> result, boolean includeAbstract) {
            List<Member> enclosed = new ArrayList<>();
            Class<?> elementType = result.getElementType();
            // a constructor belongs to the class it creates: a superclass contributes none
            if (elementType == ConstructorElement.class && classNode.isClass() && classNode.equals(type)) {
                Method constructor = TypeScriptModel.constructor(classNode, environment.types());
                enclosed.add(new Member(classNode, constructor == null ? IMPLICIT_CONSTRUCTOR : constructor, true));
            }
            if (elementType == MethodElement.class || elementType == MemberElement.class) {
                boolean isInterface = classNode.kind() == TypeKind.INTERFACE;
                for (Method method : classNode.methods()) {
                    if (includeAbstract || !(method.isAbstract() || isInterface)) {
                        enclosed.add(new Member(classNode, method, false));
                    }
                }
            }
            return enclosed;
        }

        @Override
        protected boolean excludeClass(Type classNode) {
            return false;
        }

        @Override
        protected boolean isAbstractClass(Type classNode) {
            return classNode.kind() == TypeKind.ABSTRACT_CLASS;
        }

        @Override
        protected boolean isInterface(Type classNode) {
            return classNode.kind() == TypeKind.INTERFACE;
        }

        @Override
        protected Element toAstElement(Member nativeType, Class<?> elementType) {
            TypeScriptClassElement owner = TypeScriptClassElement.this;
            TypeScriptClassElement declaring = nativeType.owner().equals(type) ? owner : environment.classElement(nativeType.owner());
            if (nativeType.constructor()) {
                return new TypeScriptConstructorElement(environment, nativeType, declaring);
            }
            return new TypeScriptMethodElement(environment, nativeType, declaring, owner);
        }
    }
}
