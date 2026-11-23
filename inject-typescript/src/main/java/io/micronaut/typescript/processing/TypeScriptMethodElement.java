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

import io.micronaut.annotation.processing.visitor.ElementProvider;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.MethodElementAnnotationsHelper;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A method of a TypeScript class or interface.
 */
@Internal
class TypeScriptMethodElement extends AbstractTypeScriptElement implements MethodElement {

    protected final Member member;
    protected final TypeScriptClassElement declaringType;
    protected final ClassElement owningType;
    private final MethodElementAnnotationsHelper helper;
    private ParameterElement @Nullable [] parameters;
    private @Nullable Map<String, ClassElement> variables;
    private @Nullable Map<String, ClassElement> declaredVariables;
    private @Nullable List<TypeScriptGenericPlaceholderElement> typeVariables;
    private @Nullable Optional<JavaMethod> javaMethod;
    private @Nullable Optional<Member> overridden;

    TypeScriptMethodElement(TypeScriptProcessingEnvironment environment, Member member, TypeScriptClassElement declaringType, ClassElement owningType) {
        super(environment);
        this.member = member;
        this.declaringType = declaringType;
        this.owningType = owningType;
        this.helper = new MethodElementAnnotationsHelper(this, environment.metadataFactory());
    }

    final Member member() {
        return member;
    }

    /**
     * @return What the type variables in scope of the signature stand for: those of the declaring type as the owning
     *     type binds them, and the method's own
     */
    final Map<String, ClassElement> variables() {
        Map<String, ClassElement> scope = variables;
        if (scope == null) {
            scope = new LinkedHashMap<>(declaringType.getTypeArguments());
            if (!owningType.getName().equals(declaringType.getName())) {
                scope.putAll(owningType.getTypeArguments(declaringType.getName()));
            } else {
                scope.putAll(owningType.getTypeArguments());
            }
            for (TypeScriptGenericPlaceholderElement variable : getDeclaredTypeVariables()) {
                scope.put(variable.getVariableName(), variable);
            }
            variables = scope;
        }
        return scope;
    }

    /**
     * @return What the type variables in scope of the signature stand for where the method is declared: those of the
     *     declaring type stay variables. The erasure of the types is what Java calls the method by.
     */
    final Map<String, ClassElement> declaredVariables() {
        Map<String, ClassElement> scope = declaredVariables;
        if (scope == null) {
            TypeScriptClassElement declaration = environment.classElement(member.owner());
            if (owningType.getName().equals(declaration.getName()) && owningType.getTypeArguments().equals(declaration.getTypeArguments())) {
                scope = variables();
            } else {
                scope = new LinkedHashMap<>(declaration.getTypeArguments());
                for (TypeParameter parameter : member.method().typeParameters()) {
                    scope.put(parameter.name(), new TypeScriptGenericPlaceholderElement(environment, parameter, this, this::declaredVariables, 0));
                }
            }
            declaredVariables = scope;
        }
        return scope;
    }

    @Override
    public List<TypeScriptGenericPlaceholderElement> getDeclaredTypeVariables() {
        List<TypeScriptGenericPlaceholderElement> declared = typeVariables;
        if (declared == null) {
            declared = new ArrayList<>();
            for (TypeParameter parameter : member.method().typeParameters()) {
                declared.add(new TypeScriptGenericPlaceholderElement(environment, parameter, this, this::variables, 0));
            }
            typeVariables = declared;
        }
        return declared;
    }

    @Override
    public String getName() {
        return member.method().name();
    }

    @Override
    public Method getNativeType() {
        return member.method();
    }

    @Override
    public boolean isStatic() {
        return member.method().isStatic();
    }

    @Override
    public boolean isAbstract() {
        return member.method().isAbstract() || declaringType.isInterface();
    }

    @Override
    public ClassElement getDeclaringType() {
        return declaringType;
    }

    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    @Override
    public ClassElement getReturnType() {
        return returnType(declaredVariables(), declaredBinding());
    }

    private ClassElement returnType(Map<String, ClassElement> scope, @Nullable JavaMethod implemented) {
        if (isAwaited()) {
            return PrimitiveElement.VOID;
        }
        ClassElement written = environment.resolve(member.method().returnType(), scope, false);
        if (implemented == null) {
            return written;
        }
        // The Java type of the class has to declare what Java takes for an override: the return type of the Java
        // method, or a class that is narrower. TypeScript has one type for the numbers Java tells apart, and the
        // compiler has already checked the method against the declarations of the Java type.
        ClassElement declared = implemented.bound(implemented.method().getGenericReturnType());
        boolean narrower = !written.isPrimitive() && !declared.isPrimitive() && written.getArrayDimensions() == declared.getArrayDimensions()
            && !written.getName().equals(declared.getName()) && written.isAssignable(declared.getName());
        return narrower ? written : declared;
    }

    /**
     * @return The method of a Java type that this method implements or overrides, or null if there is none: the
     *     method of its name with as many parameters, of a Java class or interface the declaring type extends or
     *     implements. This method then has the types of that one, with its own names and annotations.
     */
    final @Nullable MethodElement javaMethod() {
        JavaMethod implemented = javaBinding();
        return implemented == null ? null : implemented.method();
    }

    /**
     * @return The method {@link #javaMethod()} gives, with what the class says its type variables stand for
     */
    final @Nullable JavaMethod javaBinding() {
        Optional<JavaMethod> found = javaMethod;
        if (found == null) {
            JavaMethod implemented = null;
            if (!member.constructor() && !isStatic()) {
                // Where Java has several methods of the name with as many parameters, the method is the one whose
                // parameters are closest to what the class wrote. Of two that are as close, an abstract method is
                // the one the class has to implement, and otherwise it is the one declared first.
                List<Parameter> written = member.method().parameters();
                int closest = Integer.MIN_VALUE;
                for (JavaMethod candidate : declaringType.javaMethods(getName())) {
                    if (candidate.method().getParameters().length != written.size()) {
                        continue;
                    }
                    int fit = fit(candidate, written);
                    if (implemented == null || fit > closest || fit == closest && candidate.method().isAbstract() && !implemented.method().isAbstract()) {
                        implemented = candidate;
                        closest = fit;
                    }
                }
            }
            found = Optional.ofNullable(implemented);
            javaMethod = found;
        }
        return found.orElse(null);
    }

    // The method whose types this one has to have in Java: the Java method it implements, or else the TypeScript method
    // it overrides, where the type that declares this one has said what its type variables stand for. A number is a
    // double to a class that binds one to number, and a Double to the class it extends.
    private @Nullable JavaMethod declaredBinding() {
        JavaMethod implemented = javaBinding();
        return implemented != null ? implemented : overriddenBinding(environment.classElement(member.owner()));
    }

    private @Nullable JavaMethod overriddenBinding(ClassElement as) {
        Optional<Member> found = overridden;
        if (found == null) {
            found = member.constructor() || isStatic() || !member.method().typeParameters().isEmpty() ? Optional.empty()
                : Optional.ofNullable(overridden(member.owner(), new HashSet<>()));
            overridden = found;
        }
        if (found.isEmpty()) {
            return null;
        }
        TypeScriptClassElement declaring = environment.classElement(found.get().owner());
        return new JavaMethod(new TypeScriptMethodElement(environment, found.get(), declaring, declaring), as.getTypeArguments(declaring.getName()));
    }

    // The method of a TypeScript class or interface that Java takes a method of this name and number of parameters to
    // override: that of the class it extends first
    private @Nullable Member overridden(Type type, Set<String> visited) {
        List<TypeReference> supertypes = new ArrayList<>();
        if (type.superclass() != null) {
            supertypes.add(type.superclass());
        }
        supertypes.addAll(type.interfaces());
        for (TypeReference reference : supertypes) {
            Type supertype = environment.types().get(reference.name());
            if (supertype == null || !visited.add(reference.name())
                || supertype.kind() == TypeKind.INTERFACE && (environment.isData(supertype) || !environment.hasJavaType(supertype))) {
                continue;
            }
            for (Method candidate : supertype.methods()) {
                if (candidate.name().equals(getName()) && !candidate.isStatic() && !candidate.isProtected() && candidate.typeParameters().isEmpty()
                    && candidate.parameters().size() == member.method().parameters().size()) {
                    return new Member(supertype, candidate, false);
                }
            }
            Member inherited = overridden(supertype, visited);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    // The Java method with what the owning type says its type variables stand for: the type that declares this method
    // may hand a variable of its own on to the Java type, which a type that extends it binds
    private @Nullable JavaMethod ownedBinding() {
        JavaMethod declared = javaBinding();
        if (declared == null) {
            return overriddenBinding(owningType);
        }
        if (owningType instanceof TypeScriptClassElement owner && !owner.getName().equals(declaringType.getName())) {
            for (JavaMethod candidate : owner.javaMethods(getName())) {
                if (candidate.method().getDeclaringType().getName().equals(declared.method().getDeclaringType().getName())
                    && candidate.method().getDescription(false).equals(declared.method().getDescription(false))) {
                    return candidate;
                }
            }
        }
        return declared;
    }

    // How close the parameters of a Java method are to the ones the class wrote: the same type, a number where both
    // are numbers, a type the written one can be assigned to, or one of the two says nothing
    private int fit(JavaMethod candidate, List<Parameter> written) {
        ParameterElement[] declared = candidate.method().getParameters();
        int fit = 0;
        for (int i = 0; i < declared.length; i++) {
            ClassElement java = candidate.bound(declared[i].getGenericType());
            ClassElement own = environment.resolve(written.get(i).type(), variables(), false);
            boolean anything = java.getName().equals(Object.class.getName()) || own.getName().equals(Object.class.getName());
            if (java.getArrayDimensions() != own.getArrayDimensions()) {
                fit += anything ? 1 : -4;
            } else if (java.getName().equals(own.getName())) {
                fit += 4;
            } else if (JavaSuperConstructor.isNumber(java) && JavaSuperConstructor.isNumber(own)) {
                fit += 3;
            } else if (anything) {
                fit += 1;
            } else if (own.isAssignable(java.getName())) {
                fit += 2;
            } else {
                fit -= 4;
            }
        }
        return fit;
    }

    /**
     * @return Whether the Java method waits for the promise the method returns. JUnit calls the methods of a test on
     *     a thread of its own and takes nothing back from them, so a test that is {@code async} ends when its
     *     promise settles and fails with what the promise was rejected with. Micronaut takes nothing back from a
     *     method that runs after injection either, which is waited for where a thread can wait.
     */
    final boolean isAwaited() {
        if (member.constructor() || !TypeScriptProcessingEnvironment.isTestMethod(member.method()) && !TypeScriptProcessingEnvironment.isAfterInjection(member.method())) {
            return false;
        }
        String returned = member.method().returnType().name();
        return returned.equals("java.util.concurrent.CompletionStage") || returned.equals("java.util.concurrent.CompletableFuture");
    }

    @Override
    public ClassElement getGenericReturnType() {
        return returnType(variables(), ownedBinding());
    }

    /**
     * The checked Java exceptions the documentation comment of the method says it throws, with {@code @throws}:
     * what the method of the Java type declares, so that a Java caller can catch them. A name of no Java exception
     * on the class path, such as an error class of TypeScript, and an unchecked exception declare nothing.
     */
    @Override
    public ClassElement[] getThrownTypes() {
        List<ClassElement> thrown = new ArrayList<>();
        for (String name : member.method().thrown()) {
            environment.findJavaType(name)
                .filter(type -> type.isAssignable(Throwable.class) && !type.isAssignable(RuntimeException.class) && !type.isAssignable(Error.class))
                .ifPresent(thrown::add);
        }
        return thrown.toArray(ClassElement[]::new);
    }

    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        return documented(environment.documentation(member.owner().qualifiedName(), member.constructor() ? "constructor" : member.method().name()), parseContent);
    }

    @Override
    public ParameterElement[] getParameters() {
        ParameterElement[] resolved = parameters;
        if (resolved == null) {
            List<Parameter> declared = member.method().parameters();
            if (member.constructor() && environment.isTest(member.owner())) {
                // the Java type of a test is constructed by JUnit, and is given the run time after its dependencies
                declared = new ArrayList<>(declared);
                declared.add(TypeScriptProcessingEnvironment.TEST_RUNTIME);
            }
            JavaMethod implemented = declaredBinding();
            JavaMethod owned = ownedBinding();
            ParameterElement[] javaParameters = implemented == null ? null : implemented.method().getParameters();
            resolved = new ParameterElement[declared.size()];
            for (int i = 0; i < resolved.length; i++) {
                resolved[i] = new TypeScriptParameterElement(environment, this, declared.get(i), i,
                    implemented == null || javaParameters == null ? null : implemented.bound(javaParameters[i].getGenericType()),
                    owned == null || javaParameters == null ? null : owned.bound(javaParameters[i].getGenericType()));
            }
            parameters = resolved;
        }
        return resolved;
    }

    /**
     * The methods this one overrides as a member of its owning type, as the Java compiler finds them for the Java type
     * of the class. One that a TypeScript type declares is the method of that type.
     */
    @Override
    public Collection<MethodElement> getOverriddenMethods() {
        if (member.constructor() || isStatic() || !(owningType instanceof TypeScriptClassElement owner)) {
            return List.of();
        }
        ExecutableElement javaMethod = environment.stubs().method(member.owner(), member.method());
        if (javaMethod == null) {
            return List.of();
        }
        List<MethodElement> overridden = new ArrayList<>();
        for (ExecutableElement candidate : environment.java().getNativeElementsHelper().findOverriddenMethods(owner.element(), javaMethod)) {
            TypeElement javaType = (TypeElement) Objects.requireNonNull(candidate.getEnclosingElement());
            Type declaring = environment.types().get(javaType.getQualifiedName().toString());
            if (declaring != null) {
                declaring.methods().stream()
                    .filter(method -> candidate.equals(environment.stubs().method(declaring, method)))
                    .findFirst()
                    .ifPresent(method -> overridden.add(new TypeScriptMethodElement(environment, new Member(declaring, method, false),
                        environment.classElement(declaring), owningType)));
            } else {
                environment.java().getClassElement(environment.java().getElements().getBinaryName(javaType).toString())
                    .flatMap(type -> type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named(getName())).stream()
                        .filter(method -> method.getNativeType() instanceof ElementProvider provider && candidate.equals(provider.element()))
                        .findFirst())
                    .ifPresent(overridden::add);
            }
        }
        return overridden;
    }

    @Override
    public MethodElement withParameters(ParameterElement... newParameters) {
        TypeScriptMethodElement copy = copyThis();
        copy.parameters = newParameters;
        return copy;
    }

    @Override
    public ExecutableElement element() {
        ExecutableElement method = environment.stubs().method(member.owner(), member.method());
        if (method == null) {
            throw new IllegalStateException("No Java method stands for " + member.owner().qualifiedName() + "." + getName());
        }
        return method;
    }

    @Override
    protected TypeScriptMethodElement copyThis() {
        return new TypeScriptMethodElement(environment, member, declaringType, owningType);
    }

    // The annotations of the method are the decorators of its declaration, which is where a visitor adds to them
    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getMethodAnnotationMetadata() {
        return helper.getMethodAnnotationMetadata(presetAnnotationMetadata);
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return helper.getMethodAnnotationMetadata(presetAnnotationMetadata);
    }

    // Read as a member of its class, a method also has what the class is annotated with, as a Java method has: the
    // advice a class asks for applies to its methods
    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return helper.getAnnotationMetadata(presetAnnotationMetadata);
    }

    @Override
    public MethodElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (MethodElement) copyWith(annotationMetadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptMethodElement method && method.member.equals(member) && method.owningType.getName().equals(owningType.getName());
    }

    @Override
    public int hashCode() {
        return member.hashCode();
    }

    /**
     * A method or constructor as a member of the type that declares it. Two classes may declare methods that read the
     * same, so the declaring type is part of what identifies one.
     *
     * @param owner The type that declares it
     * @param method The method, or the constructor
     * @param constructor Whether it is the constructor
     */
    record Member(Type owner, Method method, boolean constructor) {
    }
}
