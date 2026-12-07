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
package io.micronaut.python.processing.element;

import io.micronaut.core.annotation.Experimental;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import io.micronaut.python.processing.model.TypeRef;
import java.util.concurrent.CompletionStage;

import io.micronaut.aop.Interceptor;
import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.Introduction;
import io.micronaut.annotation.processing.visitor.ElementProvider;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.python.processing.model.ArgumentDef;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.FunctionDef;
import io.micronaut.python.processing.model.ReturnDef;
import io.micronaut.python.processing.model.TypeVar;
import io.micronaut.python.processing.util.PythonDocstrings;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.MethodElementAnnotationsHelper;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.validation.RequiresValidation;
import io.micronaut.python.processing.PythonProcessingEnvironment;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jspecify.annotations.NonNull;

import javax.lang.model.element.Element;

/**
 * Represents a Python method/function as a Micronaut {@link MethodElement}.
 * <p>
 * This class wraps a {@link FunctionDef} node of the Python AST, providing full
 * MethodElement interface implementation including parameters, return types, and visibility.
 * </p>
 *
 * @author Micronaut Team
 * @see FunctionDef
 * @see <a href="https://docs.python.org/3/library/ast.html#ast.FunctionDef">Python AST FunctionDef</a>
 * @since 5.2.0
 */
@SuppressWarnings("checkstyle:InnerTypeLast")
@Experimental
public non-sealed class PythonMethodElement extends AbstractPythonElement implements MethodElement, ElementProvider {
    private static final String PUBLISHER_NAME = "org.reactivestreams.Publisher";
    private static final Set<String> ASYNC_ITERATOR_NAMES = Set.of(
        "AsyncIterator", "typing.AsyncIterator", "collections.abc.AsyncIterator",
        "AsyncIterable", "typing.AsyncIterable", "collections.abc.AsyncIterable",
        "AsyncGenerator", "typing.AsyncGenerator", "collections.abc.AsyncGenerator");
    private static final String ANN_CONSTRAINT = "jakarta.validation.Constraint";
    private static final String ANN_VALID = "jakarta.validation.Valid";

    private final PythonProcessingEnvironment environment;
    private final ClassElement declaringType;
    private final ClassElement owningType;
    private final ClassElement returnType;
    private final PythonParameterElement[] parameters;
    /** The parameters injected with a bean ({@code ctx: ApplicationContext = Inject()}), hidden from the method. */
    private final List<InjectedArgument> injectedArguments = new ArrayList<>();
    private final MethodElementAnnotationsHelper helper;

    private ClassElement resolvedGenericReturnType;
    // The signature this method adopts from the Java method it overrides (see withInheritedSignature). Held in
    // fields rather than in a subclass so that copies made by withAnnotationMetadata keep it and so that a
    // copy still equals the method it was made from.
    private ParameterElement @Nullable [] signatureParameters;
    private @Nullable ClassElement signatureReturnType;
    private ElementAnnotationMetadata resolvedMergedMethodAnnotationMetadata;
    private AnnotationMetadata resolvedInheritedMethodAnnotationMetadata;
    private Collection<MethodElement> resolvedOverriddenMethods;
    private Collection<MethodElement> resolvedDeclaringTypeOverriddenMethods;
    private Boolean resolvedParameterTypeRequired;
    private ParameterElement[] resolvedParameters;

    /**
     * Constructs a new {@code PythonMethodElement} from the given {@code FunctionDef}.
     *
     * @param functionDef     the function definition node; must not be {@code null}
     * @param environment     the Python processing environment; must not be {@code null}
     * @param declaringType   the class that declares this method; must not be {@code null}
     * @param owningType      the class that owns this method (may be a subclass); must not be {@code null}
     * @param metadataFactory the annotation metadata factory; must not be {@code null}
     * @throws NullPointerException if any parameter is {@code null}
     */
    public PythonMethodElement(FunctionDef functionDef,
                               PythonProcessingEnvironment environment,
                               ClassElement declaringType,
                               ClassElement owningType,
                               ElementAnnotationMetadataFactory metadataFactory) {
        this(functionDef, environment, declaringType, owningType, metadataFactory, null);
    }

    protected PythonMethodElement(FunctionDef functionDef,
                                  PythonProcessingEnvironment environment,
                                  ClassElement declaringType,
                                  ClassElement owningType,
                                  ElementAnnotationMetadataFactory metadataFactory,
                                  @Nullable AnnotationMetadata presetAnnotationMetadata) {
        super(Objects.requireNonNull(functionDef, "FunctionDef cannot be null").name(), functionDef, metadataFactory);
        this.environment = Objects.requireNonNull(environment, "PythonProcessingEnvironment cannot be null");
        this.declaringType = Objects.requireNonNull(declaringType, "Declaring type cannot be null");
        this.owningType = Objects.requireNonNull(owningType, "Owning type cannot be null");
        // the metadata a copy was given replaces the method's own, and has to be in place before the
        // validation check below reads and caches the metadata
        this.presetAnnotationMetadata = presetAnnotationMetadata;

        // Resolve return type
        this.returnType = resolveReturnType(functionDef);

        // Create parameter elements
        this.parameters = createParameters(functionDef);
        this.helper = new MethodElementAnnotationsHelper(this, metadataFactory);
        if (requiresValidation()) {
            annotate(RequiresValidation.class);
        }
    }

    @Override
    public String getDescription(boolean simple) {
        ClassElement owner = getOwningType();
        StringBuilder description = new StringBuilder();
        String indent = "";
        if (owner != null) {
            description.append("class ");
            description.append(owner.getDescription(simple)).append(":").append(System.lineSeparator());
            indent = "      ";
        }
        ClassElement genericReturnType = getDescriptionReturnType();
        description
            .append(indent)
            .append(isAsync() ? "async def " : "def ").append(getName())
            .append("(")
            .append(isStatic() ? "cls" : "self")
            .append(")")
            .append(genericReturnType.isVoid() ? "" : " -> " + genericReturnType.getDescription(simple));
        return description.toString();
    }

    @Override
    public @NonNull MethodElement withNewParameters(@NotNull @NonNull ParameterElement... newParameters) {
        return MethodElement.super.withNewParameters(newParameters);
    }

    @Override
    public @NonNull MethodElement withNewOwningType(@NonNull ClassElement owningType) {
        PythonMethodElement methodElement = new PythonMethodElement(
            getNativeType(),
            environment,
            declaringType,
            owningType,
            elementAnnotationMetadataFactory
        );
        copyValues(methodElement);
        return methodElement;
    }

    @Override
    protected void copyValues(AbstractPythonElement element) {
        super.copyValues(element);
        if (element instanceof PythonMethodElement methodElement) {
            methodElement.signatureParameters = signatureParameters;
            methodElement.signatureReturnType = signatureReturnType;
        }
    }

    /**
     * Whether the method is abstract. A function decorated with {@code @abstractmethod}, declared by a
     * {@code Protocol}, or declared by an {@code ABC} with the {@code ...} placeholder body is abstract. A
     * placeholder body is also abstract in an {@link Introduction introduction} type ({@code @Client}, a
     * repository, an AI service), whose methods are implemented by the introduction advice; in a concrete
     * class it is a method returning {@code None}.
     *
     * @return True if the method is abstract
     */
    @Override
    public boolean isAbstract() {
        FunctionDef functionDef = getNativeType();
        return functionDef.isAbstract()
            || (functionDef.hasPlaceholderBody() && isIntroductionType(owningType));
    }

    static boolean isIntroductionType(ClassElement classElement) {
        return classElement.hasStereotype(Introduction.class) && !classElement.isAssignable(Interceptor.class);
    }

    /**
     * Returns whether this method was declared with {@code async def}.
     *
     * @return Whether this method was declared with {@code async def}.
     */
    public boolean isAsync() {
        return getNativeType().isAsync();
    }

    /**
     * Returns whether this method is an async generator ({@code async def} with a {@code yield}),
     * bridged as a {@code Publisher} of its elements.
     *
     * @return Whether this method is an async generator
     */
    public boolean isAsyncGenerator() {
        return getNativeType().isAsync() && getNativeType().isGenerator();
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return getOwnMethodAnnotationMetadata();
    }

    @Override
    public ElementAnnotationMetadata getMethodAnnotationMetadata() {
        if (resolvedMergedMethodAnnotationMetadata == null) {
            ElementAnnotationMetadata declaredMethodAnnotationMetadata = getOwnMethodAnnotationMetadata();
            AnnotationMetadata inheritedAnnotationMetadata = getInheritedMethodAnnotationMetadata();
            if (inheritedAnnotationMetadata.isEmpty()) {
                resolvedMergedMethodAnnotationMetadata = declaredMethodAnnotationMetadata;
            } else {
                resolvedMergedMethodAnnotationMetadata = elementAnnotationMetadataFactory.buildMutable(
                    new AnnotationMetadataHierarchy(inheritedAnnotationMetadata, declaredMethodAnnotationMetadata)
                );
            }
        }
        return resolvedMergedMethodAnnotationMetadata;
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return helper.getAnnotationMetadata(presetAnnotationMetadata);
    }

    @Override
    public boolean hasStereotype(@Nullable Class<? extends Annotation> annotation) {
        return helper.getAnnotationMetadata(presetAnnotationMetadata).hasStereotype(annotation)
            || (!declaringType.equals(owningType) && declaringType.hasStereotype(annotation));
    }

    @Override
    public boolean hasStereotype(@Nullable String annotation) {
        return helper.getAnnotationMetadata(presetAnnotationMetadata).hasStereotype(annotation)
            || (!declaringType.equals(owningType) && declaringType.hasStereotype(annotation));
    }

    @Override
    public AnnotationMetadata getTargetAnnotationMetadata() {
        AnnotationMetadata targetAnnotationMetadata = getMethodAnnotationMetadata().getTargetAnnotationMetadata();
        AnnotationMetadata overriddenMethodAnnotationMetadata = getOverriddenMethodAnnotationMetadata();
        if (!overriddenMethodAnnotationMetadata.isEmpty()) {
            // Match Java/Groovy/Kotlin semantics for overridden methods: annotations inherited from
            // the overridden method must be visible to hasAnnotation, but not to hasDeclaredAnnotation.
            // This keeps the source-level declaration boundary intact while still letting downstream
            // method metadata consumers see inherited AOP and executable metadata.
            targetAnnotationMetadata = new AnnotationMetadataHierarchy(
                toNonDeclaredAnnotationMetadata(overriddenMethodAnnotationMetadata),
                targetAnnotationMetadata
            );
        }
        if (!declaringType.equals(owningType) && !declaringType.getAnnotationMetadata().isEmpty()) {
            // Inherited methods must retain class-level metadata from the type that declared them.
            // The bean definition writer first checks method.hasStereotype(Executable) before it
            // checks method.getDeclaringType().hasStereotype(Executable), so class-level @Executable
            // on a Python superclass has to be visible as inherited method metadata.
            targetAnnotationMetadata = new AnnotationMetadataHierarchy(declaringType, targetAnnotationMetadata);
        }
        if (!owningType.getAnnotationMetadata().isEmpty()) {
            // Keep inherited/owning type metadata in the annotation metadata model instead of copying
            // annotations onto generated Java stubs. The stubs are only a Java shape for processing;
            // copying annotations there would make declared/inherited metadata checks diverge from the
            // other language implementations.
            targetAnnotationMetadata = new AnnotationMetadataHierarchy(owningType, targetAnnotationMetadata);
        }
        return targetAnnotationMetadata;
    }

    private AnnotationMetadata toNonDeclaredAnnotationMetadata(AnnotationMetadata source) {
        MutableAnnotationMetadata metadata = new MutableAnnotationMetadata();
        for (String annotationName : source.getAnnotationNames()) {
            source.findAnnotation(annotationName)
                .ifPresent(annotationValue -> metadata.addAnnotation(annotationValue.getAnnotationName(), annotationValue.getValues()));
        }
        return metadata;
    }

    private ElementAnnotationMetadata getOwnMethodAnnotationMetadata() {
        return helper.getMethodAnnotationMetadata(presetAnnotationMetadata);
    }

    private AnnotationMetadata getInheritedMethodAnnotationMetadata() {
        if (resolvedInheritedMethodAnnotationMetadata == null) {
            resolvedInheritedMethodAnnotationMetadata = findInheritedMethod()
                .map(method -> (AnnotationMetadata) method.getMethodAnnotationMetadata())
                .orElse(AnnotationMetadata.EMPTY_METADATA);
        }
        return resolvedInheritedMethodAnnotationMetadata;
    }

    private AnnotationMetadata getOverriddenMethodAnnotationMetadata() {
        AnnotationMetadata inheritedMetadata = AnnotationMetadata.EMPTY_METADATA;
        for (MethodElement overriddenMethod : getDeclaringTypeOverriddenMethods()) {
            AnnotationMetadata methodMetadata = overriddenMethod.getMethodAnnotationMetadata();
            if (methodMetadata.isEmpty()) {
                continue;
            }
            inheritedMetadata = inheritedMetadata.isEmpty()
                ? methodMetadata
                : new AnnotationMetadataHierarchy(methodMetadata, inheritedMetadata);
        }
        return inheritedMetadata;
    }

    private Optional<MethodElement> findInheritedMethod() {
        if (!isAbstract() || !declaringType.equals(owningType)) {
            return Optional.empty();
        }
        List<MethodElement> candidates = new ArrayList<>();
        owningType.getSuperType()
            .ifPresent(superType -> candidates.addAll(superType.getEnclosedElements(ElementQuery.ALL_METHODS)));
        for (ClassElement anInterface : owningType.getInterfaces()) {
            candidates.addAll(anInterface.getEnclosedElements(ElementQuery.ALL_METHODS));
        }
        for (MethodElement candidate : candidates) {
            if (candidate == this || !getName().equals(candidate.getName())) {
                continue;
            }
            if (overrides(candidate) || isSubSignature(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private boolean requiresValidation() {
        if (hasValidationAnnotation(getAnnotationMetadata()) || hasValidationAnnotation(getGenericReturnType())) {
            return true;
        }
        for (ParameterElement parameter : parameters) {
            if (hasValidationAnnotation(parameter.getAnnotationMetadata())
                || hasValidationAnnotation(parameter.getGenericType())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasValidationAnnotation(AnnotationMetadata metadata) {
        return metadata.hasStereotype(ANN_CONSTRAINT) || metadata.hasAnnotation(ANN_VALID);
    }

    private static boolean hasValidationAnnotation(ClassElement classElement) {
        if (hasValidationAnnotation(classElement.getAnnotationMetadata())) {
            return true;
        }
        for (ClassElement typeArgument : classElement.getTypeArguments().values()) {
            if (hasValidationAnnotation(typeArgument)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isReflectionRequired() {
        // since we are in charge of Python stub generation, this doesn't make sense
        return false;
    }

    @Override
    public boolean isReflectionRequired(ClassElement callingType) {
        // since we are in charge of Python stub generation, this doesn't make sense
        return false;
    }

    @Override
    public boolean isStatic() {
        // Use the isStatic field from FunctionDef which is set during parsing
        return getNativeType().isStatic();
    }

    /**
     * Returns the native {@link FunctionDef} object that backs this element.
     *
     * @return the underlying {@code FunctionDef} node
     */
    @Override
    public FunctionDef getNativeType() {
        return (FunctionDef) super.getNativeType();
    }

    @Override
    public ClassElement getReturnType() {
        return signatureReturnType != null ? signatureReturnType : returnType;
    }

    @Override
    public boolean isDeclaredNullable() {
        return getAnnotationMetadata().hasDeclaredStereotype(AnnotationUtil.NULLABLE)
            || getReturnType().isDeclaredNullable();
    }

    @Override
    public boolean isNullable() {
        return getAnnotationMetadata().hasStereotype(AnnotationUtil.NULLABLE)
            || getReturnType().isNullable();
    }

    @Override
    public boolean isNonNull() {
        return getAnnotationMetadata().hasStereotype(AnnotationUtil.NON_NULL)
            || getReturnType().isNonNull();
    }

    @Override
    public boolean isDeclaredNonNull() {
        return getAnnotationMetadata().hasDeclaredStereotype(AnnotationUtil.NON_NULL)
            || getReturnType().isDeclaredNonNull();
    }

    @Override
    public ParameterElement[] getParameters() {
        if (signatureParameters != null) {
            return signatureParameters.clone();
        }
        if (resolvedParameters == null) {
            resolvedParameters = resolveParameters();
        }
        return resolvedParameters.clone();
    }

    @Override
    public MethodElement withParameters(ParameterElement... newParameters) {
        return withInheritedSignature(newParameters, null);
    }

    /**
     * Returns a copy of this method that reports the given signature instead of the one derived from the
     * Python type hints. A Python method that overrides a Java method adopts the Java signature this way: the
     * hints are lossy ({@code int} for a boxed {@code Integer} id, {@code list[T]} for {@code Iterable<T>}) while
     * the generated stub implements the Java signature, and the bean definition has to dispatch to that one.
     *
     * <p>A class may reach the same inherited method through more than one interface -- a repository
     * implementing both {@code CrudRepository} and {@code PageableRepository} adopts {@code findById} twice.
     * The second pass compares the inherited return type against the one already adopted, finds them equal
     * and asks for no change, so {@code null} must leave the adopted type alone rather than reset the method
     * to its Python return type.
     *
     * @param newParameters The parameters
     * @param newReturnType The return type, or {@code null} to keep the one already in effect
     * @return The copy
     */
    public MethodElement withInheritedSignature(ParameterElement[] newParameters, @Nullable ClassElement newReturnType) {
        PythonMethodElement methodElement = (PythonMethodElement) makeCopy();
        methodElement.signatureParameters = newParameters.clone();
        if (newReturnType != null) {
            methodElement.signatureReturnType = newReturnType;
        }
        return methodElement;
    }

    @Override
    public boolean isPublic() {
        // Python considers methods/attributes starting with '_' as private
        return !getName().startsWith("_");
    }

    @Override
    public boolean isPrivate() {
        return getName().startsWith("_");
    }

    @Override
    public ClassElement getDeclaringType() {
        return declaringType;
    }

    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    final boolean requiresResolvedParameterType() {
        // Keep ordinary getType() erased like Java/Groovy, but inherited generic AOP methods of a class need
        // resolved parameter signatures so proxy override detection does not drop the introduced method. The
        // proxy of an interface is generated from the erased signatures, as for a Java interface. The answer
        // is cached: every parameter of such a method asks, and isInterface() of a Python owning type
        // enumerates its declared methods each time.
        if (resolvedParameterTypeRequired == null) {
            resolvedParameterTypeRequired = !declaringType.equals(owningType)
                && owningType.hasStereotype(InterceptorBinding.class)
                && !owningType.isInterface();
        }
        return resolvedParameterTypeRequired;
    }

    /**
     * The methods this method overrides as a member of its owning type, as javac reports them for the Java stub:
     * the methods it overrides in the hierarchy of its declaring type and, for an inherited method, the methods
     * it implements of the interfaces the owning type introduces.
     *
     * @return The overridden methods
     */
    @Override
    public Collection<MethodElement> getOverriddenMethods() {
        if (resolvedOverriddenMethods == null) {
            Collection<MethodElement> overriddenMethods = getDeclaringTypeOverriddenMethods();
            List<MethodElement> implementedMethods = resolveImplementedMethods();
            if (implementedMethods.isEmpty()) {
                resolvedOverriddenMethods = overriddenMethods;
            } else {
                List<MethodElement> allOverriddenMethods = new ArrayList<>(overriddenMethods);
                allOverriddenMethods.addAll(implementedMethods);
                resolvedOverriddenMethods = List.copyOf(allOverriddenMethods);
            }
        }
        return resolvedOverriddenMethods;
    }

    /**
     * The methods this method overrides in the hierarchy of its declaring type. The method and its parameters
     * inherit the annotations of these, as a Java method inherits those of the methods it overrides in the type
     * declaring it.
     *
     * @return The overridden methods
     */
    Collection<MethodElement> getDeclaringTypeOverriddenMethods() {
        if (resolvedDeclaringTypeOverriddenMethods == null) {
            resolvedDeclaringTypeOverriddenMethods = resolveOverriddenMethods();
        }
        return resolvedDeclaringTypeOverriddenMethods;
    }

    @Override
    public ClassElement getGenericReturnType() {
        if (signatureReturnType != null) {
            return signatureReturnType;
        }
        return resolveGenericReturnType(getNativeType());
    }

    private ParameterElement[] resolveParameters() {
        PythonParameterElement[] resolved = parameters;
        for (MethodElement overriddenMethod : getDeclaringTypeOverriddenMethods()) {
            ParameterElement[] overriddenParameters = overriddenMethod.getParameters();
            if (overriddenParameters.length != resolved.length) {
                continue;
            }
            PythonParameterElement[] merged = null;
            for (int i = 0; i < resolved.length; i++) {
                AnnotationMetadata inheritedMetadata = overriddenParameters[i].getAnnotationMetadata();
                if (inheritedMetadata.isEmpty()) {
                    continue;
                }
                if (merged == null) {
                    merged = resolved.clone();
                }
                // The overridden parameter's annotations are read through the Python parameter as inherited ones;
                // annotations a visitor adds (the validation visitor, while inheriting constraints itself) go to the
                // parameter's own metadata, which is cached for it.
                merged[i] = resolved[i].withInheritedAnnotationMetadata(inheritedMetadata);
            }
            if (merged != null) {
                resolved = merged;
            }
        }
        return resolved;
    }

    private Collection<MethodElement> resolveOverriddenMethods() {
        List<MethodElement> candidates = new ArrayList<>();
        declaringType.getSuperType()
            .ifPresent(superType -> candidates.addAll(superType.getEnclosedElements(ElementQuery.ALL_METHODS)));
        for (ClassElement anInterface : declaringType.getInterfaces()) {
            candidates.addAll(anInterface.getEnclosedElements(ElementQuery.ALL_METHODS));
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<MethodElement> overriddenMethods = new ArrayList<>();
        for (MethodElement candidate : candidates) {
            if (candidate != this && isSubSignature(candidate, parameters)) {
                overriddenMethods.add(candidate);
            }
        }
        return overriddenMethods.isEmpty() ? List.of() : List.copyOf(overriddenMethods);
    }

    /**
     * The methods an inherited method implements of the interfaces the owning type, or a class between it and the
     * declaring type, introduces: the Java stub of the owning type implements them with the inherited method. The
     * interfaces the declaring type implements itself are covered by its overridden methods.
     */
    private List<MethodElement> resolveImplementedMethods() {
        if (isAbstract() || isStatic() || declaringType.getName().equals(owningType.getName())) {
            return List.of();
        }
        List<MethodElement> implementedMethods = new ArrayList<>();
        ClassElement type = owningType;
        while (type != null && !type.getName().equals(declaringType.getName())) {
            for (ClassElement anInterface : type.getInterfaces()) {
                if (declaringType.isAssignable(anInterface)) {
                    continue;
                }
                for (MethodElement candidate : anInterface.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
                    if (!candidate.isPrivate() && isSubSignature(candidate, parameters) && !implementedMethods.contains(candidate)) {
                        implementedMethods.add(candidate);
                    }
                }
            }
            type = type.getSuperType().orElse(null);
        }
        return implementedMethods;
    }

    private boolean isSubSignature(MethodElement overridden, ParameterElement[] currentParameters) {
        if (!getName().equals(overridden.getName()) || overridden.getParameters().length != currentParameters.length) {
            return false;
        }
        ParameterElement[] overriddenParameters = overridden.getParameters();
        for (int i = 0; i < overriddenParameters.length; i++) {
            if (!currentParameters[i].getGenericType().isAssignable(overriddenParameters[i].getGenericType())) {
                return false;
            }
        }
        return getReturnType().getGenericType().isAssignable(overridden.getReturnType().getGenericType());
    }

    private ClassElement resolveGenericReturnType(FunctionDef functionDef) {
        if (resolvedGenericReturnType == null) {

            ReturnDef returnDef = functionDef.returnType();
            if (returnDef != null && returnDef.typeAnnotation() != null) {
                ClassElement baseType = environment.visitorContext().getTypeResolver().resolve(bridgeReturnTypeRef(functionDef, returnDef), getBoundGenericTypes()
                );

                baseType = withDeclaredReturnAnnotationMetadata(returnDef, baseType);
                if (baseType instanceof AbstractPythonClassElement pythonClassElement) {
                    baseType = pythonClassElement.withTypeAnnotationsKey(functionDef);
                }
                resolvedGenericReturnType = asyncBridgeReturnType(functionDef, baseType);
            } else {
                resolvedGenericReturnType = asyncBridgeReturnType(functionDef, unannotatedReturnType(functionDef));
            }
        }
        return resolvedGenericReturnType;
    }

    private ClassElement resolveReturnType(FunctionDef functionDef) {
        ReturnDef returnDef = functionDef.returnType();
        if (returnDef != null && returnDef.typeAnnotation() != null) {
            ClassElement baseType = environment.visitorContext().getTypeResolver().resolve(bridgeReturnTypeRef(functionDef, returnDef), getRawBoundGenericTypes()
            );

            baseType = withDeclaredReturnAnnotationMetadata(returnDef, baseType);
            if (baseType instanceof AbstractPythonClassElement pythonClassElement) {
                baseType = pythonClassElement.withTypeAnnotationsKey(functionDef);
            }
            // An async function returning a Python class is bridged as CompletionStage<Class> like any
            // other awaited type; returning the class itself here made the bean definition dispatch to
            // a method the generated stub does not have.
            return asyncBridgeReturnType(functionDef, baseType);
        }
        return asyncBridgeReturnType(functionDef, unannotatedReturnType(functionDef));
    }

    private ClassElement getDescriptionReturnType() {
        if (!isAsync()) {
            return getGenericReturnType();
        }
        ReturnDef returnDef = getNativeType().returnType();
        if (returnDef != null && returnDef.typeAnnotation() != null) {
            return withDeclaredReturnAnnotationMetadata(
                returnDef,
                environment.visitorContext().getTypeResolver().resolve(returnDef.typeAnnotation(), getBoundGenericTypes()
                )
            );
        }
        return unannotatedReturnType(getNativeType());
    }

    private ClassElement unannotatedReturnType(FunctionDef functionDef) {
        if (functionDef.hasReturnValue()) {
            return environment.visitorContext().getClassElement(Object.class).orElse(ClassElement.of(Object.class));
        }
        return PrimitiveElement.VOID;
    }

    private ClassElement asyncBridgeReturnType(FunctionDef functionDef, ClassElement awaitedType) {
        if (!functionDef.isAsync()) {
            return awaitedType;
        }
        if (functionDef.isGenerator()) {
            return asyncGeneratorReturnType(awaitedType);
        }
        ClassElement completionStage = environment.visitorContext()
            .getClassElement(CompletionStage.class.getName())
            .orElseGet(() -> ClassElement.of(CompletionStage.class));
        ClassElement stageValueType = asyncStageValueType(awaitedType);
        try {
            return completionStage.withTypeArguments(Map.of("T", stageValueType));
        } catch (UnsupportedOperationException e) {
            return ClassElement.of(CompletionStage.class, AnnotationMetadata.EMPTY_METADATA, Map.of("T", stageValueType));
        }
    }

    /**
     * The return annotation an async generator is resolved with: {@code AsyncIterator[T]},
     * {@code AsyncIterable[T]} and {@code AsyncGenerator[T, S]} name the elements of the generator
     * and become {@code Publisher[T]}. Only the async-generator return position is mapped this way:
     * elsewhere (parameters, properties, a coroutine returning an iterator) the names keep their
     * ordinary resolution, since nothing converts such a value.
     */
    private static TypeRef bridgeReturnTypeRef(FunctionDef functionDef, ReturnDef returnDef) {
        TypeRef annotation = returnDef.typeAnnotation();
        if (!functionDef.isAsync() || !functionDef.isGenerator() || !ASYNC_ITERATOR_NAMES.contains(annotation.name())) {
            return annotation;
        }
        List<TypeRef> typeArguments = annotation.typeArguments();
        return typeArguments.isEmpty()
            ? new TypeRef(PUBLISHER_NAME)
            : new TypeRef(PUBLISHER_NAME, List.of(typeArguments.getFirst()));
    }

    /**
     * The bridge return type of an async generator: {@code Publisher<T>}. An {@code AsyncIterator[T]},
     * {@code AsyncGenerator[T, S]} or {@code Publisher[T]} annotation already resolves to a publisher
     * and is kept; any other annotation names the element type, and no annotation means {@code Object}.
     */
    private ClassElement asyncGeneratorReturnType(ClassElement annotatedType) {
        if (PUBLISHER_NAME.equals(annotatedType.getName())) {
            return annotatedType;
        }
        ClassElement publisher = environment.visitorContext()
            .getClassElement(PUBLISHER_NAME)
            .orElseGet(() -> ClassElement.of(PUBLISHER_NAME, true, AnnotationMetadata.EMPTY_METADATA));
        ClassElement elementType = annotatedType.isVoid()
            ? environment.visitorContext().getClassElement(Object.class).orElse(ClassElement.of(Object.class))
            : asyncStageValueType(annotatedType);
        try {
            return publisher.withTypeArguments(Map.of("T", elementType));
        } catch (UnsupportedOperationException e) {
            return ClassElement.of(PUBLISHER_NAME, true, AnnotationMetadata.EMPTY_METADATA, Map.of("T", elementType));
        }
    }

    private ClassElement asyncStageValueType(ClassElement awaitedType) {
        if (awaitedType.isVoid()) {
            return ClassElement.of(Void.class);
        }
        if (!awaitedType.isPrimitive() || awaitedType.isArray()) {
            return awaitedType;
        }
        return switch (awaitedType.getName()) {
            case "boolean" -> ClassElement.of(Boolean.class);
            case "byte" -> ClassElement.of(Byte.class);
            case "char" -> ClassElement.of(Character.class);
            case "double" -> ClassElement.of(Double.class);
            case "float" -> ClassElement.of(Float.class);
            case "int" -> ClassElement.of(Integer.class);
            case "long" -> ClassElement.of(Long.class);
            case "short" -> ClassElement.of(Short.class);
            default -> awaitedType;
        };
    }

    private ClassElement withDeclaredReturnAnnotationMetadata(ReturnDef returnDef, ClassElement baseType) {
        AnnotationMetadata annotationMetadata = environment.visitorContext()
            .getAnnotationMetadataBuilder()
            .buildDeclared(returnDef);
        if (annotationMetadata.isEmpty()) {
            return baseType;
        }
        return withReturnAnnotationMetadata(baseType, annotationMetadata);
    }

    private ClassElement withReturnAnnotationMetadata(ClassElement baseType, AnnotationMetadata annotationMetadata) {
        AnnotationMetadata typeAnnotationMetadata = baseType.getTypeAnnotationMetadata();
        AnnotationMetadata returnAnnotationMetadata = typeAnnotationMetadata.isEmpty()
            ? annotationMetadata
            : new AnnotationMetadataHierarchy(true, typeAnnotationMetadata, annotationMetadata);
        return TypeAnnotatedClassElement.of(
            baseType,
            elementAnnotationMetadataFactory.buildMutable(returnAnnotationMetadata)
        );
    }

    private PythonParameterElement[] createParameters(FunctionDef functionDef) {
        List<ArgumentDef> arguments = functionDef.arguments().arguments();
        int size = arguments.size();
        if (size == 0) {
            return new PythonParameterElement[0];
        }
        // A `@classmethod` receives the class as its first argument, a `@staticmethod` doesn't,
        // and `self` is already stripped when the function is parsed.
        int offset = functionDef.isStatic() && isReceiverArgument(arguments.get(0)) ? 1 : 0;
        List<PythonParameterElement> created = new ArrayList<>(size - offset);

        for (int i = offset; i < size; i++) {
            ArgumentDef argDef = arguments.get(i);
            if (isInjectedArgument(argDef)) {
                // a bean, not an argument of the method: the bridge passes the bean the module or object holds
                injectedArguments.add(new InjectedArgument(i - offset, argDef.name(), injectedAttributeName(functionDef.name(), argDef.name())));
                continue;
            }
            created.add(new PythonParameterElement(argDef, environment, this, getElementAnnotationMetadataFactory()));
        }

        return created.toArray(new PythonParameterElement[0]);
    }

    /**
     * The parameters injected with a bean, by their position among the Python parameters (the receiver excluded):
     * left out of the method Micronaut sees, they are passed by the generated bridge from the attribute the bean is
     * injected into.
     *
     * @return The injected parameters, in declaration order
     */
    public List<InjectedArgument> injectedArguments() {
        return List.copyOf(injectedArguments);
    }

    /**
     * The name of the attribute holding the bean of an injected parameter; the processor declares it.
     *
     * @param functionName  The function name
     * @param parameterName The parameter name
     * @return The attribute name
     */
    public static String injectedAttributeName(String functionName, String parameterName) {
        return "micronaut_inject_" + functionName + "_" + parameterName;
    }

    private static boolean isInjectedArgument(ArgumentDef argument) {
        return argument.injected();
    }

    /**
     * A parameter injected with a bean.
     *
     * @param position  The position among the Python parameters, the receiver excluded
     * @param name      The parameter name
     * @param attribute The attribute holding the bean
     */
    public record InjectedArgument(int position, String name, String attribute) {
    }

    @Override
    public boolean isVarArgs() {
        List<ArgumentDef> arguments = getNativeType().arguments().arguments();
        return !arguments.isEmpty() && arguments.getLast().variadic();
    }

    private static boolean isReceiverArgument(ArgumentDef argument) {
        String name = argument.name();
        return "cls".equals(name) || "self".equals(name);
    }

    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        String doc = getNativeType().documentation();
        if (doc == null) {
            return Optional.empty();
        }
        if (parseContent) {
            // Parse Python docstring to extract main description
            return Optional.of(PythonDocstrings.parse(doc));
        }
        return Optional.of(doc);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        // As for Java elements, two views of one declared function are the same method: the anonymous
        // subclass withParameters answers and the copies owned by a subtype must stay equal to the element
        // they were made from, or MethodElement.overrides takes the method for an override of itself.
        if (!(o instanceof PythonMethodElement that)) {
            return false;
        }
        return getNativeType().equals(that.getNativeType()) && declaringType.equals(that.declaringType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getNativeType().name(), declaringType);
    }

    @Override
    protected AbstractPythonElement copyThis() {
        return new PythonMethodElement(
            getNativeType(),
            environment,
            declaringType,
            owningType,
            getElementAnnotationMetadataFactory()
        );
    }

    @Override
    public MethodElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        PythonMethodElement methodElement = new PythonMethodElement(
            getNativeType(),
            environment,
            declaringType,
            owningType,
            getElementAnnotationMetadataFactory(),
            annotationMetadata
        );
        copyValues(methodElement);
        methodElement.presetAnnotationMetadata = annotationMetadata;
        return methodElement;
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredTypeVariables() {
        List<TypeVar> typeVars = getNativeType().typeParams();
        if (typeVars.isEmpty()) {
            return Collections.emptyList();
        }

        List<GenericPlaceholderElement> placeholders = new ArrayList<>(typeVars.size());
        for (TypeVar typeVar : typeVars) {
            placeholders.add(new PythonGenericPlaceholderElement(
                typeVar,
                environment,
                PythonGenericPlaceholderElement.resolveBounds(typeVar, environment, typeRef -> false),
                this));
        }
        return placeholders;
    }

    final Map<String, ClassElement> getBoundGenericTypes() {
        Map<String, Map<String, ClassElement>> allGenerics = getOwningType().getAllTypeArguments();
        ClassDef declaringClass = getNativeType().declaringClass();
        Map<String, ClassElement> declaringGenerics = declaringClass != null
            ? allGenerics.getOrDefault(declaringClass.qualifiedName(), Map.of())
            : Map.of();
        boolean declaredOnOwningType = getDeclaringType().getName().equals(getOwningType().getName());
        if (declaredOnOwningType
            && getOwningType() instanceof PythonClassElement pythonClassElement
            && !pythonClassElement.hasExplicitTypeArguments()) {
            declaringGenerics = GenericBindings.declared(getDeclaringType(), true);
        }
        if (declaringGenerics.isEmpty()) {
            declaringGenerics = GenericBindings.declared(getDeclaringType(), declaredOnOwningType);
        }
        List<? extends GenericPlaceholderElement> methodTypeVariables = getDeclaredTypeVariables();
        if (declaringGenerics.isEmpty() && methodTypeVariables.isEmpty()) {
            return Map.of();
        }
        Map<String, ClassElement> boundGenerics = new LinkedHashMap<>(declaringGenerics);
        for (GenericPlaceholderElement methodTypeVariable : methodTypeVariables) {
            boundGenerics.put(methodTypeVariable.getVariableName(), methodTypeVariable);
        }
        return boundGenerics;
    }

    private Map<String, ClassElement> getRawBoundGenericTypes() {
        boolean declaredOnOwningType = getDeclaringType().getName().equals(getOwningType().getName());
        boolean preservePlaceholders = declaredOnOwningType
            && getOwningType() instanceof PythonClassElement pythonClassElement
            && !pythonClassElement.hasExplicitTypeArguments();
        Map<String, ClassElement> declaringGenerics = GenericBindings.declared(getDeclaringType(), preservePlaceholders);
        List<? extends GenericPlaceholderElement> methodTypeVariables = getDeclaredTypeVariables();
        if (declaringGenerics.isEmpty() && methodTypeVariables.isEmpty()) {
            return Map.of();
        }
        Map<String, ClassElement> boundGenerics = new LinkedHashMap<>(declaringGenerics);
        for (GenericPlaceholderElement methodTypeVariable : methodTypeVariables) {
            boundGenerics.put(methodTypeVariable.getVariableName(), methodTypeVariable);
        }
        return boundGenerics;
    }

    @Override
    public @Nullable Element element() {
        return environment.originatingElement();
    }
}
