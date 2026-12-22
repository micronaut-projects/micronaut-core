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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.MethodElementAnnotationsHelper;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.ExecutableElement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A method of a TypeScript class or interface.
 */
@Internal
class TypeScriptMethodElement extends AbstractTypeScriptElement implements MethodElement {

    // the place of the return type in a signature, where a parameter has its index
    static final int RETURN_TYPE = -1;

    protected final Member member;
    protected final TypeScriptClassElement declaringType;
    protected final ClassElement owningType;
    private final MethodElementAnnotationsHelper helper;
    private ParameterElement @Nullable [] parameters;
    private @Nullable Map<String, ClassElement> variables;
    private @Nullable List<TypeScriptGenericPlaceholderElement> typeVariables;
    private @Nullable JavaMethod javaMethod;
    // whether javaMethod was looked for, which it is once
    private boolean javaMethodFound;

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
            // a constructor the class has from one it extends names the type variables of that one
            Type declaring = member.constructor() ? TypeScriptModel.constructorOwner(member.owner(), environment.types()) : member.owner();
            if (!declaring.equals(member.owner())) {
                scope = new LinkedHashMap<>(owningType.getTypeArguments(declaring.qualifiedName()));
                variables = scope;
                return scope;
            }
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
     * @return The type variables in scope of the signature as they are declared: those of the declaring type, which
     *     are in its Java type, whatever the owning type binds them to, and the method's own
     */
    final Map<String, ClassElement> declaredVariables() {
        if (member.constructor()) {
            // a class that writes none has a Java constructor of its own, with the types it binds
            return variables();
        }
        Map<String, ClassElement> scope = declaringType.declaredVariables();
        for (TypeParameter parameter : member.method().typeParameters()) {
            // The bound names the variables of the declaring type, S extends E, which is what the method takes in its Java
            // type: the variables of the element have the bound that the owning type makes of it
            scope.put(parameter.name(), new TypeScriptGenericPlaceholderElement(environment, parameter, this, this::declaredVariables, 0));
        }
        return scope;
    }

    @Override
    public Map<String, ClassElement> getDeclaredTypeArguments() {
        Map<String, ClassElement> arguments = new LinkedHashMap<>();
        for (TypeScriptGenericPlaceholderElement variable : getDeclaredTypeVariables()) {
            arguments.put(variable.getVariableName(), variable);
        }
        return arguments;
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

    // What Java calls: the type as it is declared, with the type variables of the declaring type as they are
    @Override
    public ClassElement getReturnType() {
        return environment.typeOf(returnType(declaredVariables(), javaBinding()), typeUseName());
    }

    /**
     * @return What the type the method returns is known by, among the types visitors annotate
     */
    final String typeUseName() {
        return owningType.getName() + ' ' + declaringType.getName() + '#' + getName() + '/' + member.method().parameters().size();
    }

    private ClassElement returnType(Map<String, ClassElement> scope, @Nullable JavaMethod implemented) {
        if (isAwaited()) {
            return PrimitiveElement.VOID;
        }
        ClassElement written = environment.resolveDeclared(member.method().returnType(), scope, implementsTypeVariable(RETURN_TYPE) && !member.method().returnType().name().equals("void"));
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
        if (!javaMethodFound) {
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
            javaMethod = implemented;
            javaMethodFound = true;
        }
        return javaMethod;
    }

    // The same method of a Java type, with what the owning type says the type variables of the declaring type stand for
    private @Nullable JavaMethod ownedJavaBinding() {
        JavaMethod implemented = javaBinding();
        if (implemented == null || declaringType.getNativeType().typeParameters().isEmpty() || owningType.getName().equals(declaringType.getName())) {
            return implemented;
        }
        if (declaringType.withTypeArguments(owningType.getTypeArguments(declaringType.getName())) instanceof TypeScriptClassElement owned) {
            for (JavaMethod candidate : owned.javaMethods(getName())) {
                if (candidate.method().equals(implemented.method())) {
                    return candidate;
                }
            }
        }
        return implemented;
    }

    /**
     * Whether a TypeScript type this method is inherited from declares a type variable in a place of the signature: a
     * primitive there has to be an object, since that is what Java has for a type argument. An {@code int} that a class
     * writes for the {@code T} of the interface it implements is an {@code Integer}.
     *
     * @param position The index of a parameter, or {@link #RETURN_TYPE}
     * @return Whether a type variable is declared there
     */
    final boolean implementsTypeVariable(int position) {
        return !member.constructor() && !isStatic() && implementsTypeVariable(member.owner(), position, new HashSet<>());
    }

    private boolean implementsTypeVariable(Type type, int position, Set<String> visited) {
        List<TypeReference> supertypes = new ArrayList<>(type.interfaces());
        if (type.superclass() != null) {
            supertypes.add(type.superclass());
        }
        for (TypeReference supertype : supertypes) {
            Type declared = environment.types().get(supertype.name());
            if (declared == null || !visited.add(declared.qualifiedName())) {
                continue;
            }
            for (Method method : declared.methods()) {
                if (method.name().equals(getName()) && !method.isStatic() && method.parameters().size() == member.method().parameters().size()
                    && (position == RETURN_TYPE ? method.returnType() : method.parameters().get(position).type()).typeVariable()) {
                    return true;
                }
            }
            // any is an Object, and a result that overrides one has to be an object too
            if (position == RETURN_TYPE && declared.methods().stream().anyMatch(method -> method.name().equals(getName()) && !method.isStatic()
                && method.parameters().size() == member.method().parameters().size() && method.returnType().name().equals(Object.class.getName()))) {
                return true;
            }
            // an accessor of a property that a subclass declares again: a getter takes nothing, and a setter one value
            boolean accessor = member.method().parameters().size() == (position == RETURN_TYPE ? 0 : 1);
            for (Field field : declared.fields()) {
                if (accessor && field.type().typeVariable() && getName().equals((position == RETURN_TYPE ? TypeScriptPropertyElement.getter(field) : TypeScriptPropertyElement.setter(field)).name())) {
                    return true;
                }
            }
            if (implementsTypeVariable(declared, position, visited)) {
                return true;
            }
        }
        return false;
    }

    // How close the parameters of a Java method are to the ones the class wrote: the same type, a number where both
    // are numbers, a type the written one can be assigned to, or one of the two says nothing
    private int fit(JavaMethod candidate, List<Parameter> written) {
        ParameterElement[] declared = candidate.method().getParameters();
        int fit = 0;
        for (int i = 0; i < declared.length; i++) {
            ClassElement java = candidate.bound(declared[i].getGenericType());
            ClassElement own = environment.resolve(written.get(i).type(), variables(), false);
            // Object itself takes anything, and an array of it no more than arrays
            boolean anything = JavaSignatures.isObjectType(java) || JavaSignatures.isObjectType(own);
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
        return returned.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || returned.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE);
    }

    /**
     * @return Whether the method is written to return a promise and implements a Java method that returns the value
     *     itself. The declarations give a Java method that may block as one that returns a promise, so a class that
     *     implements it writes an {@code async} method; Java, which calls it for the value, waits for the promise.
     */
    final boolean isPromiseOfJavaValue() {
        if (member.constructor() || isStatic()) {
            return false;
        }
        String written = member.method().returnType().name();
        if (!written.equals(TypeScriptStubGenerator.COMPLETION_STAGE) && !written.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE)) {
            return false;
        }
        MethodElement implemented = javaMethod();
        if (implemented == null || implemented.getReturnType().isVoid()) {
            return false;
        }
        // what Java takes a promise as: a stage, a future, a publisher, or anything at all
        ClassElement returned = implemented.getReturnType();
        return !returned.getName().equals(Object.class.getName()) && !returned.isAssignable(TypeScriptStubGenerator.COMPLETION_STAGE)
            && !returned.isAssignable("java.util.concurrent.Future") && !returned.isAssignable("org.reactivestreams.Publisher");
    }

    @Override
    public ClassElement getGenericReturnType() {
        return environment.typeOf(returnType(variables(), ownedJavaBinding()), typeUseName());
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
            JavaMethod implemented = javaBinding();
            JavaMethod owned = ownedJavaBinding();
            ParameterElement[] javaParameters = implemented == null ? ParameterElement.ZERO_PARAMETER_ELEMENTS : implemented.method().getParameters();
            resolved = new ParameterElement[declared.size()];
            for (int i = 0; i < resolved.length; i++) {
                ClassElement javaType = implemented == null ? null : implemented.bound(javaParameters[i].getGenericType());
                ClassElement ownedType = owned == null || implemented == null ? null : owned.bound(javaParameters[i].getGenericType());
                resolved[i] = new TypeScriptParameterElement(environment, this, declared.get(i), i, javaType, ownedType);
            }
            parameters = resolved;
        }
        return resolved;
    }

    // A method of the class, or one it inherits from a class, over one of a class or an interface of its owner
    @Override
    public boolean overrides(MethodElement overridden) {
        if (equals(overridden) || isStatic() || overridden.isStatic() || !isSubSignature(overridden)) {
            return false;
        }
        ClassElement overriddenType = overridden.getDeclaringType();
        return declaringType.isAssignable(overriddenType)
            || !declaringType.isInterface() && overriddenType.isInterface() && owningType.isAssignable(overriddenType);
    }

    // As in Java a static method hides another, and an instance method overrides
    @Override
    public boolean hides(MethodElement hidden) {
        return isStatic() && hidden.isStatic() && !equals(hidden) && !declaringType.isInterface() && isSubSignature(hidden)
            && declaringType.isAssignable(hidden.getDeclaringType());
    }

    @Override
    public Collection<MethodElement> getOverriddenMethods() {
        if (member.constructor() || isStatic()) {
            return List.of();
        }
        List<MethodElement> overridden = new ArrayList<>();
        for (MethodElement method : owningType.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().includeOverriddenMethods().includeHiddenElements().named(getName()))) {
            // one of a type this one's extends, or of an interface the owner implements: not one of an interface beside it
            if (method instanceof TypeScriptMethodElement && method.getParameters().length == member.method().parameters().size()
                && !method.getDeclaringType().isAssignable(declaringType.getName()) && (declaringType.isAssignable(method.getDeclaringType())
                || !declaringType.isInterface() && method.getDeclaringType().isInterface())) {
                overridden.add(method);
            }
        }
        MethodElement implemented = javaMethod();
        if (implemented != null) {
            overridden.add(implemented);
            overridden.addAll(implemented.getOverriddenMethods());
        }
        if (owningType instanceof TypeScriptClassElement owner && !owner.getName().equals(declaringType.getName())) {
            // and what an interface of the owning type declares that the declaring type does not implement
            for (JavaMethod inherited : owner.javaMethods(getName())) {
                if (inherited.method().getParameters().length == member.method().parameters().size() && !overridden.contains(inherited.method())) {
                    overridden.add(inherited.method());
                }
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
    public BeanElementBuilder addAssociatedBean(ClassElement type) {
        return environment.java().addAssociatedBean(this, type);
    }

    /**
     * @param method A method
     * @return Whether its last parameter takes the rest of the arguments of a call. Java has a list of them, or the array
     *     of a Java method that the method implements.
     */
    static boolean hasRest(MethodElement method) {
        return method.getNativeType() instanceof Method declared && !declared.parameters().isEmpty()
            && declared.parameters().get(declared.parameters().size() - 1).rest();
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
