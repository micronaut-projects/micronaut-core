/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.inject.processing;

import io.micronaut.aop.Adapter;
import io.micronaut.aop.Around;
import io.micronaut.aop.Introduction;
import io.micronaut.aop.internal.intercepted.InterceptedMethodUtil;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Executable;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.type.Buildable;
import io.micronaut.context.processor.ExecutableMethodProcessor;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationMetadataProvider;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Indexed;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NextMajorVersion;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.processing.definition.ElementBeanDefinitionBuilder;
import io.micronaut.inject.processing.definition.ElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.ElementProxyBuilder;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.validation.RequiresValidation;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ordinary declared bean.
 *
 * @param <R> The builder result type
 * @author Denis Stepanov
 * @since 4.0.0
 */
@Internal
sealed class DeclaredBeanElementCreator<R> extends AbstractBeanElementCreator<R> permits AopIntroductionProxySupportedBeanElementCreator, ConfigurationReaderBeanElementCreator, FactoryBeanElementCreator {

    private static final String ANN_VALIDATED = "io.micronaut.validation.Validated";
    private static final String ANN_REQUIRES_VALIDATION = RequiresValidation.class.getName();
    private static final String ANN_LOMBOK_GENERATED = "lombok.Generated";

    private static final String MSG_ADAPTER_METHOD_PREFIX = "Cannot adapt method [";
    private static final String MSG_TARGET_METHOD_PREFIX = "] to target method [";

    private static final String MEMBER_PRE_DESTROY = "preDestroy";

    /**
     * The stereotypes that mark an annotation as interceptor advice. An annotation declared with more than one
     * {@code @InterceptorBinding} carries them under their repeatable container rather than as the binding itself.
     */
    private static final List<String> ADVICE_STEREOTYPES = List.of(
        Around.class.getName(),
        Introduction.class.getName(),
        AnnotationUtil.ANN_INTERCEPTOR_BINDING,
        AnnotationUtil.ANN_INTERCEPTOR_BINDINGS
    );

    protected final boolean isAopProxy;
    protected final List<Buildable<List<R>>> additionalBuilders = new ArrayList<>();
    private final AtomicInteger adaptedMethodIndex = new AtomicInteger(0);
    @Nullable
    private ElementProxyBuilder<R> aopProxyBuilder;
    /**
     * The method named by {@link Bean#preDestroy()} on the bean class, resolved before the members are visited so
     * that it can be claimed as a lifecycle callback instead of being advised or made executable.
     */
    @Nullable
    private MethodElement declaredPreDestroyMethod;

    protected DeclaredBeanElementCreator(ClassElement classElement, VisitorContext visitorContext, boolean isAopProxy, ElementBeanDefinitionBuilderFactory<R> beanDefinitionBuilderFactory) {
        super(classElement, visitorContext, beanDefinitionBuilderFactory);
        this.isAopProxy = isAopProxy;

        wantOfIncorrectUseOfExecutableMethodProcessor(classElement, visitorContext);
    }

    private void wantOfIncorrectUseOfExecutableMethodProcessor(ClassElement classElement, VisitorContext visitorContext) {
        Map<String, ClassElement> processor = classElement.getTypeArguments(ExecutableMethodProcessor.class);
        if (processor == null || processor.isEmpty()) {
            return;
        }
        ClassElement annotation = processor.get("A");
        if (annotation != null) {
            AnnotationValue<Executable> executable = annotation.getAnnotation(Executable.class);
            if (executable != null && executable.booleanValue(Executable.MEMBER_PROCESS_ON_STARTUP).orElse(false)) {
                return; // Correct ExecutableMethodProcessor should have @Executable(processOnStartup=true)
            }
        }
        String message = "ExecutableMethodProcessor is supposed to be used with an annotation that has @Executable(processOnStartup = true). In the future version this will be an error.";
        visitorContext.warn(
            message,
            classElement
        );
        classElement.annotate(Deprecated.class, builder -> builder.value(message));
    }

    @Override
    public final List<R> buildInternal() {
        ElementBeanDefinitionBuilder<R> beanDefinitionBuilder = createBeanDefinitionBuilder();
        if (isAopProxy) {
            // Always create AOP proxy
            getAopProxyBuilder(beanDefinitionBuilder, null);
        }
        build(beanDefinitionBuilder);
        List<R> result = new ArrayList<>(beanDefinitionBuilder.build());
        if (aopProxyBuilder != null) {
            result.addAll(aopProxyBuilder.build());
        }
        for (Buildable<List<R>> additionalBuilder : additionalBuilders) {
            result.addAll(additionalBuilder.build());
        }
        return result;
    }

    /**
     * Create a bean definition visitor.
     *
     * @return the visitor
     */
    protected ElementBeanDefinitionBuilder<R> createBeanDefinitionBuilder() {
        return beanDefinitionBuilderFactory.ofType(classElement);
    }

    /**
     * Create an AOP proxy bean definition builder.
     *
     * @param targetBeanDefinitionBuilder the builder of the current bean definition
     * @param methodElement               the method that is originating the AOP proxy
     * @return The AOP proxy bean definition builder
     */
    protected ElementProxyBuilder<R> getAopProxyBuilder(ElementBeanDefinitionBuilder<R> targetBeanDefinitionBuilder, @Nullable MethodElement methodElement) {
        if (aopProxyBuilder == null) {
            AnnotationMetadata annotationMetadata = isAopProxy || methodElement == null ? classElement.getAnnotationMetadata() : methodElement.getAnnotationMetadata();
            aopProxyBuilder = beanDefinitionBuilderFactory.aroundProxy(classElement, annotationMetadata, targetBeanDefinitionBuilder);
        }
        return aopProxyBuilder;
    }

    /**
     * @return true if the class should be processed as a properties bean
     */
    protected boolean processAsProperties() {
        return false;
    }

    protected void build(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder) {
        declaredPreDestroyMethod = resolveDeclaredPreDestroyMethod();
        Set<FieldElement> processedFields = new HashSet<>();
        ElementQuery<MemberElement> memberQuery = ElementQuery.ALL_FIELD_AND_METHODS.includeHiddenElements();
        if (processAsProperties()) {
            memberQuery = memberQuery.excludePropertyElements();
            for (PropertyElement propertyElement : classElement.getBeanProperties()) {
                if (visitPropertyInternal(beanDefinitionBuilder, propertyElement)) {
                    propertyElement.getField().ifPresent(processedFields::add);
                }
            }
        } else {
            for (PropertyElement propertyElement : classElement.getSyntheticBeanProperties()) {
                if (visitPropertyInternal(beanDefinitionBuilder, propertyElement)) {
                    propertyElement.getField().ifPresent(processedFields::add);
                }
            }
        }
        List<MemberElement> memberElements = new ArrayList<>(classElement.getEnclosedElements(memberQuery));
        memberElements.removeAll(processedFields);
        for (MemberElement memberElement : memberElements) {
            if (memberElement instanceof FieldElement fieldElement) {
                visitFieldInternal(beanDefinitionBuilder, fieldElement);
            } else if (memberElement instanceof MethodElement methodElement) {
                visitMethodInternal(beanDefinitionBuilder, methodElement);
            } else if (!(memberElement instanceof PropertyElement)) {
                throw new IllegalStateException("Unknown element");
            }
        }
        if (declaredPreDestroyMethod != null) {
            beanDefinitionBuilder.addPreDestroy(
                declaredPreDestroyMethod,
                declaredPreDestroyMethod.isReflectionRequired(classElement),
                visitorContext
            );
        }
    }

    /**
     * Resolves the pre-destroy callback the bean class names with {@link Bean#preDestroy()}. This mirrors what
     * {@link FactoryBeanElementCreator} does for a produced bean: the member names a no-argument, accessible instance
     * method of the bean type, and a name that resolves to nothing is a compilation error rather than silence.
     *
     * @return The method, {@code null} when the member is not declared or the method it names is already registered
     * as a callback because it declares {@code @PreDestroy} itself
     */
    @Nullable
    private MethodElement resolveDeclaredPreDestroyMethod() {
        AnnotationMetadata annotationMetadata = classElement.getAnnotationMetadata();
        if (!annotationMetadata.isPresent(Bean.class, MEMBER_PRE_DESTROY)) {
            return null;
        }
        String destroyMethodName = annotationMetadata.stringValue(Bean.class, MEMBER_PRE_DESTROY).orElse(null);
        if (StringUtils.isEmpty(destroyMethodName)) {
            return null;
        }
        MethodElement destroyMethod = classElement.getEnclosedElement(
            // Named filtering should avoid processing all methods and fail on possible missing classes and compilation errors
            ElementQuery.ALL_METHODS.onlyAccessible(classElement)
                .onlyInstance()
                .named(destroyMethodName)
                .filter(e -> !e.hasParameters())
        ).orElseThrow(() -> new ProcessingException(classElement, "@Bean defines a preDestroy method that does not exist or is not public: " + destroyMethodName));
        if (destroyMethod.hasDeclaredAnnotation(AnnotationUtil.PRE_DESTROY)) {
            // Already registered as a callback by the member visitor
            return null;
        }
        return destroyMethod;
    }

    /**
     * @param methodElement The method
     * @return true if the method is the pre-destroy callback named by {@link Bean#preDestroy()} on the bean class
     */
    private boolean isDeclaredPreDestroyCallback(MethodElement methodElement) {
        return declaredPreDestroyMethod != null
            && !methodElement.hasParameters()
            && !methodElement.isStatic()
            && methodElement.getName().equals(declaredPreDestroyMethod.getName());
    }

    private void visitFieldInternal(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, FieldElement fieldElement) {
        boolean claimed = visitField(beanDefinitionBuilder, fieldElement);
        if (claimed) {
            addOriginatingElementIfNecessary(beanDefinitionBuilder, fieldElement);
        }
    }

    private void visitMethodInternal(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        makeInterceptedForValidationIfNeeded(methodElement);
        boolean claimed = visitMethod(beanDefinitionBuilder, methodElement);
        if (claimed) {
            addOriginatingElementIfNecessary(beanDefinitionBuilder, methodElement);
        }
    }

    private boolean visitPropertyInternal(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, PropertyElement propertyElement) {
        boolean claimed = visitProperty(beanDefinitionBuilder, propertyElement);
        if (claimed) {
            propertyElement.getReadMethod().ifPresent(element -> addOriginatingElementIfNecessary(beanDefinitionBuilder, element));
            propertyElement.getWriteMethod().ifPresent(element -> addOriginatingElementIfNecessary(beanDefinitionBuilder, element));
            propertyElement.getField().ifPresent(element -> addOriginatingElementIfNecessary(beanDefinitionBuilder, element));
        }
        return claimed;
    }

    /**
     * Visit a property.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param propertyElement       The property
     * @return true if processed
     */
    protected boolean visitProperty(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, PropertyElement propertyElement) {
        boolean claimed = false;
        // An accessor that is only executable doesn't replace the injection of the field
        boolean visitField = true;
        Optional<? extends MemberElement> writeMember = propertyElement.getWriteMember();
        if (writeMember.isPresent()) {
            claimed |= visitPropertyWriteElement(beanDefinitionBuilder, propertyElement, writeMember.get());
            visitField = !claimed || isExecutableAccessor(writeMember.get()) && !isInjectedSetter(writeMember.get());
        }
        Optional<? extends MemberElement> readMember = propertyElement.getReadMember();
        if (readMember.isPresent()) {
            boolean readElementClaimed = visitPropertyReadElement(beanDefinitionBuilder, propertyElement, readMember.get());
            claimed |= readElementClaimed;
            visitField &= !readElementClaimed || isExecutableAccessor(readMember.get());
        }
        // Process property's field if no methods were processed
        Optional<FieldElement> field = propertyElement.getField();
        // The accessor of a bean producing field has already produced the bean
        if (visitField && field.isPresent() && !(claimed && field.get().hasDeclaredStereotype(Bean.class))) {
            FieldElement writeElement = field.get();
            claimed |= visitField(beanDefinitionBuilder, writeElement);
        }
        return claimed;
    }

    /**
     * Whether the accessor is synthetic, for example of a Kotlin property, and is itself annotated with
     * {@link Executable}. The annotations of the property's field are merged into its accessors, so an annotation
     * that has {@link Executable} as a stereotype doesn't count, as it can come from the field. The accessor of a
     * Kotlin property declares {@link Executable} if such an annotation is on the accessor itself.
     *
     * @param accessor The getter or setter
     * @return true if it is
     */
    protected static boolean isExecutableAccessor(MemberElement accessor) {
        return accessor instanceof MethodElement methodElement
            && methodElement.isSynthetic()
            && methodElement.getMethodAnnotationMetadata().hasDeclaredAnnotation(Executable.class);
    }

    private boolean isInjectedSetter(MemberElement setter) {
        return isInjectPointMethod(setter)
            || setter instanceof MethodElement methodElement
            && methodElement.getMethodAnnotationMetadata().hasStereotype(AnnotationUtil.QUALIFIER);
    }

    /**
     * Visit a property read element.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param propertyElement       The property
     * @param readElement           The read element
     * @return true if processed
     */
    protected boolean visitPropertyReadElement(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder,
                                               PropertyElement propertyElement,
                                               MemberElement readElement) {
        if (readElement instanceof MethodElement methodReadElement) {
            return visitPropertyReadElement(beanDefinitionBuilder, propertyElement, methodReadElement);
        }
        return false;
    }

    /**
     * Makes the method intercepted by the validation advice.
     * @param element The method element
     */
    protected void makeInterceptedForValidationIfNeeded(MethodElement element) {
        // The method with constrains should be intercepted with the validation interceptor
        if (element.hasDeclaredAnnotation(ANN_REQUIRES_VALIDATION)) {
            element.annotate(ANN_VALIDATED);
        }
    }

    /**
     * Visit a property method read element.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param propertyElement       The property
     * @param readElement           The read element
     * @return true if processed
     */
    protected boolean visitPropertyReadElement(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder,
                                               PropertyElement propertyElement,
                                               MethodElement readElement) {
        return visitAopAndExecutableMethod(beanDefinitionBuilder, readElement);
    }

    /**
     * Visit a property write element.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param propertyElement       The property
     * @param writeElement          The write element
     * @return true if processed
     */
    protected boolean visitPropertyWriteElement(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder,
                                                PropertyElement propertyElement,
                                                MemberElement writeElement) {
        if (writeElement instanceof MethodElement methodWriteElement) {
            return visitPropertyWriteElement(beanDefinitionBuilder, propertyElement, methodWriteElement);
        }
        return false;
    }

    /**
     * Visit a property write element.
     *
     * @param beanDefinitionBuilder The beanDefinitionBuilder
     * @param propertyElement       The property
     * @param writeElement          The write element
     * @return true if processed
     */
    @NextMajorVersion("Require @ReflectiveAccess for private methods in Micronaut 4")
    protected boolean visitPropertyWriteElement(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder,
                                                PropertyElement propertyElement,
                                                MethodElement writeElement) {
        MethodElement setter = withOwnValidationAdvice(writeElement);
        makeInterceptedForValidationIfNeeded(setter);
        if (visitInjectAndLifecycleMethod(beanDefinitionBuilder, setter)) {
            makeInterceptedForValidationIfNeeded(setter);
            if (isExecutableAccessor(setter)) {
                visitExecutableMethod(beanDefinitionBuilder, setter);
            }
            return true;
        } else if (!setter.isStatic() && setter.getMethodAnnotationMetadata().hasStereotype(AnnotationUtil.QUALIFIER)) {
            staticMethodCheck(setter);
            // TODO: Require @ReflectiveAccess for private methods in Micronaut 4
            visitMethodInjectionPoint(beanDefinitionBuilder, setter);
            if (isExecutableAccessor(setter)) {
                visitExecutableMethod(beanDefinitionBuilder, setter);
            }
            return true;
        }
        return visitAopAndExecutableMethod(beanDefinitionBuilder, setter);
    }

    /**
     * The validation advice of a property is its setter's alone. A synthetic setter is annotated through its property,
     * which would advise the getter too, so one that requires validation continues on its own copy of the annotations.
     *
     * @param setter The setter
     * @return The setter to mark for validation
     */
    private MethodElement withOwnValidationAdvice(MethodElement setter) {
        AnnotationMetadata methodMetadata = setter.getMethodAnnotationMetadata().getAnnotationMetadata();
        if (!setter.isSynthetic() || !(methodMetadata instanceof ElementAnnotationMetadata) || !setter.hasDeclaredAnnotation(ANN_REQUIRES_VALIDATION)) {
            return setter;
        }
        return MethodElement.of(
            setter.getOwningType(),
            setter.getDeclaringType(),
            copyOf(methodMetadata),
            copyOf(setter.getAnnotationMetadata()),
            visitorContext.getAnnotationMetadataBuilder(),
            setter.getReturnType(),
            setter.getGenericReturnType(),
            setter.getName(),
            setter.isStatic(),
            setter.isFinal(),
            setter.getParameters()
        );
    }

    private static AnnotationMetadataProvider copyOf(AnnotationMetadata annotationMetadata) {
        AnnotationMetadata copy = annotationMetadata.copyAnnotationMetadata();
        return new AnnotationMetadataProvider() {
            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                return copy;
            }
        };
    }

    /**
     * Visit a method.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param methodElement         The method
     * @return true if processed
     */
    protected boolean visitMethod(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        if (visitInjectAndLifecycleMethod(beanDefinitionBuilder, methodElement)) {
            return true;
        }
        return visitAopAndExecutableMethod(beanDefinitionBuilder, methodElement);
    }

    @NextMajorVersion("Require @ReflectiveAccess for private methods in Micronaut 4")
    protected boolean visitInjectAndLifecycleMethod(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        // All the cases above are using executable methods
        boolean claimed = false;
        if (methodElement.hasDeclaredAnnotation(AnnotationUtil.POST_CONSTRUCT)) {
            staticMethodCheck(methodElement);
            // TODO: Require @ReflectiveAccess for private methods in Micronaut 4
            beanDefinitionBuilder.addPostConstruct(methodElement, methodElement.isReflectionRequired(classElement), visitorContext);
            claimed = true;
        }
        if (methodElement.hasDeclaredAnnotation(AnnotationUtil.PRE_DESTROY)) {
            staticMethodCheck(methodElement);
            // TODO: Require @ReflectiveAccess for private methods in Micronaut 4
            beanDefinitionBuilder.addPreDestroy(methodElement, methodElement.isReflectionRequired(classElement), visitorContext);
            claimed = true;
        }
        if (claimed) {
            return true;
        }
        if (!methodElement.isStatic() && isInjectPointMethod(methodElement)) {
            staticMethodCheck(methodElement);
            // TODO: Require @ReflectiveAccess for private methods in Micronaut 4
            visitMethodInjectionPoint(beanDefinitionBuilder, methodElement);
            return true;
        }
        return false;
    }

    /**
     * Visit a method injection point.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param methodElement         The method element
     */
    protected void visitMethodInjectionPoint(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        beanDefinitionBuilder.addMethodInjection(
            methodElement,
            methodElement.isReflectionRequired(classElement),
            visitorContext
        );
    }

    private boolean visitAopAndExecutableMethod(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        if (isDeclaredPreDestroyCallback(methodElement)) {
            // The callback is a lifecycle method of the bean, not an executable method of it, so it must not be
            // advised. This is the same rule a method annotated with @PreDestroy gets from visitInjectAndLifecycleMethod.
            return true;
        }
        if (methodElement.isStatic() && !isStaticExecutableMethod(methodElement)) {
            // Only allow static executable methods when the method itself is annotated with @Executable
            // (directly or via an annotation meta-annotated with @Executable)
            return false;
        }
        if (methodElement.hasStereotype(Adapter.class)) {
            staticMethodCheck(methodElement);
            visitAdaptedMethod(methodElement);
            // Adapter is always an executable method but can also be intercepted so continue with visitors below
        }
        if (visitAopMethod(beanDefinitionBuilder, methodElement)) {
            return true;
        }
        return visitExecutableMethod(beanDefinitionBuilder, methodElement);
    }

    /**
     * Visit an AOP method.
     *
     * @param beanDefinitionBuilder The visitor
     * @param methodElement         The method
     * @return true if processed
     */
    protected boolean visitAopMethod(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        boolean aopDefinedOnClassAndPublicMethod = isAopProxy
            && !methodElement.isStatic()
            && (methodElement.isPublic() || methodElement.isPackagePrivate());
        AnnotationMetadata methodAnnotationMetadata = methodElement.getMethodAnnotationMetadata();
        if (aopDefinedOnClassAndPublicMethod ||
            !isAopProxy && InterceptedMethodUtil.hasAroundStereotype(methodAnnotationMetadata) ||
            InterceptedMethodUtil.hasDeclaredAroundAdvice(methodAnnotationMetadata) && !classElement.isAbstract()) {
            if (methodElement.isFinal()) {
                if (InterceptedMethodUtil.hasDeclaredAroundAdvice(methodAnnotationMetadata)) {
                    throw new ProcessingException(methodElement, "Method defines AOP advice but is declared final. Change the method to be non-final in order for AOP advice to be applied.");
                } else if (!methodElement.isSynthetic() && aopDefinedOnClassAndPublicMethod && isDeclaredInThisClass(methodElement)) {
                    throw new ProcessingException(methodElement, "Public method inherits AOP advice but is declared final. Either make the method non-public or apply AOP advice only to public methods declared on the class.");
                }
                return false;
            } else if (methodElement.isPrivate()) {
                throw new ProcessingException(methodElement, "Method annotated as executable but is declared private. Change the method to be non-private in order for AOP advice to be applied.");
            } else if (methodElement.isStatic()) {
                throw new ProcessingException(methodElement, "Method defines AOP advice but is declared static");
            }
            ElementProxyBuilder<R> proxyBuilder = getAopProxyBuilder(beanDefinitionBuilder, methodElement);
            visitAroundMethod(proxyBuilder, classElement, methodElement);
            return true;
        }
        return false;
    }

    protected void visitAroundMethod(ElementProxyBuilder<R> proxyBuilder, TypedElement beanType, MethodElement methodElement) {
        proxyBuilder.addAroundMethod(methodElement);
    }

    /**
     * Is inject point method?
     *
     * @param memberElement The method
     * @return true if it is
     */
    protected boolean isInjectPointMethod(MemberElement memberElement) {
        return memberElement.hasDeclaredStereotype(AnnotationUtil.INJECT);
    }

    private void staticMethodCheck(MethodElement methodElement) {
        if (methodElement.isStatic()) {
            if (!isExplicitlyAnnotatedAsExecutable(methodElement)) {
                throw new ProcessingException(methodElement, "Static methods only allowed when annotated with @Executable");
            }
            failIfMethodNotAccessible(methodElement);
        }
    }

    private void failIfMethodNotAccessible(MethodElement methodElement) {
        if (!methodElement.isAccessible(classElement)) {
            throw new ProcessingException(methodElement, "Method is not accessible for the invocation. To invoke the method using reflection annotate it with @ReflectiveAccess");
        }
    }

    private static boolean isExplicitlyAnnotatedAsExecutable(MethodElement methodElement) {
        return methodElement.getMethodAnnotationMetadata().hasDeclaredAnnotation(Executable.class);
    }

    /**
     * Should a static method be turned into an executable method? That is the case when the method itself
     * is annotated with {@link Executable}, either directly or via an annotation meta-annotated with
     * {@link Executable}. Executable advice inherited from the declaring class doesn't count, since that
     * would silently turn every static utility method of the class into an executable method.
     *
     * @param methodElement The method element
     * @return true if it should
     */
    private static boolean isStaticExecutableMethod(MethodElement methodElement) {
        AnnotationMetadata methodAnnotationMetadata = methodElement.getMethodAnnotationMetadata();
        if (methodAnnotationMetadata.hasDeclaredAnnotation(Executable.class)) {
            return true;
        }
        // Adapter advice, for example @EventListener, adapts a method of a bean instance and cannot be
        // applied to a static method, so those methods keep being ignored
        return methodAnnotationMetadata.hasDeclaredStereotype(Executable.class)
            && !methodAnnotationMetadata.hasDeclaredStereotype(Adapter.class);
    }

    /**
     * Whether a final field's {@link Value} or {@link Property} is also on the parameter of the same name of a
     * constructor of its class, which is where the value is bound: Lombok's generated constructors copy an annotation
     * listed in {@code lombok.copyableAnnotations} from the field to the parameter and leave it on the field too.
     */
    private static boolean boundThroughConstructor(FieldElement fieldElement, AnnotationMetadata fieldAnnotationMetadata) {
        boolean value = fieldAnnotationMetadata.hasStereotype(Value.class);
        boolean property = fieldAnnotationMetadata.hasStereotype(Property.class);
        if (!value && !property) {
            return false;
        }
        for (ConstructorElement constructor : fieldElement.getDeclaringType().getEnclosedElements(ElementQuery.CONSTRUCTORS)) {
            for (ParameterElement parameter : constructor.getParameters()) {
                if (parameter.getName().equals(fieldElement.getName())
                    && (value && parameter.hasStereotype(Value.class) || property && parameter.hasStereotype(Property.class))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a constructor generated by Lombok already assigns the value to inject to the field: its parameter of the
     * same name has the same annotations, copied because of {@code lombok.copyableAnnotations}. This matters when
     * {@code @FieldDefaults} makes the field private and final, because the processor still sees the modifiers from
     * the source and can't recognize the field as final.
     */
    private boolean assignedByLombokConstructor(FieldElement fieldElement, AnnotationMetadata fieldAnnotationMetadata) {
        Set<AnnotationValue<?>> fieldInjection = injectionAnnotations(fieldAnnotationMetadata);
        if (fieldInjection.isEmpty()) {
            return false;
        }
        // It is unknown which constructor of a superclass is called, so all of them have to assign the field
        List<? extends MethodElement> constructors = isDeclaredInThisClass(fieldElement)
            ? classElement.getPrimaryConstructor().stream().toList()
            : fieldElement.getDeclaringType().getEnclosedElements(ElementQuery.CONSTRUCTORS);
        return !constructors.isEmpty() && constructors.stream().allMatch(constructor ->
            constructor.hasDeclaredAnnotation(ANN_LOMBOK_GENERATED)
                && Arrays.stream(constructor.getParameters()).anyMatch(parameter ->
                    parameter.getName().equals(fieldElement.getName())
                        && fieldInjection.equals(injectionAnnotations(parameter.getAnnotationMetadata()))));
    }

    private static Set<AnnotationValue<?>> injectionAnnotations(AnnotationMetadata annotationMetadata) {
        Set<AnnotationValue<?>> annotations = new HashSet<>(AnnotationUtil.findQualifierAnnotations(annotationMetadata));
        annotationMetadata.findAnnotation(Value.class).ifPresent(annotations::add);
        annotationMetadata.findAnnotation(Property.class).ifPresent(annotations::add);
        return annotations;
    }

    /**
     * Visit a field.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param fieldElement          The field
     * @return true if processed
     */
    protected boolean visitField(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, FieldElement fieldElement) {
        if (fieldElement.isStatic()) {
            return false;
        }
        AnnotationMetadata fieldAnnotationMetadata = fieldElement.getAnnotationMetadata();
        if (fieldElement.isFinal()) {
            // Records and Kotlin constructor properties copy the parameter annotations to the final backing field
            if (!classElement.isRecord()
                && visitorContext.getLanguage() != VisitorContext.Language.KOTLIN
                && (fieldAnnotationMetadata.hasStereotype(Value.class)
                || fieldAnnotationMetadata.hasStereotype(Property.class)
                || fieldAnnotationMetadata.hasStereotype(AnnotationUtil.INJECT))
                && !boundThroughConstructor(fieldElement, fieldAnnotationMetadata)) {
                throw new ProcessingException(fieldElement, "Cannot inject into final field [" + fieldElement.getName() + "] of ["
                    + fieldElement.getDeclaringType().getName() + "]: use constructor injection or remove the final modifier");
            }
            return false;
        }
        if (assignedByLombokConstructor(fieldElement, fieldAnnotationMetadata)) {
            return false;
        }
        if (fieldAnnotationMetadata.hasStereotype(Value.class) || fieldAnnotationMetadata.hasStereotype(Property.class)) {
            beanDefinitionBuilder.addFieldPropertyInjection(fieldElement, fieldElement, fieldElement.isReflectionRequired(classElement), visitorContext);
            return true;
        }
        if (fieldAnnotationMetadata.hasStereotype(AnnotationUtil.INJECT)
            || fieldAnnotationMetadata.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)) {
            beanDefinitionBuilder.addFieldInjection(fieldElement, fieldElement.isReflectionRequired(classElement), visitorContext);
            return true;
        }
        return false;
    }

    private void addOriginatingElementIfNecessary(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MemberElement memberElement) {
        if (!memberElement.isSynthetic() && !isDeclaredInThisClass(memberElement)) {
            beanDefinitionBuilder.addOriginatingElement(memberElement.getDeclaringType());
        }
    }

    /**
     * Visit an executable method.
     *
     * @param beanDefinitionBuilder The bean definition builder
     * @param methodElement         The method
     * @return true if processed
     */
    protected boolean visitExecutableMethod(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        if (!methodElement.hasStereotype(Executable.class)) {
            return false;
        }
        if (methodElement.isSynthetic() && !isExecutableAccessor(methodElement)) {
            return false;
        }
        if (methodElement.isSynthetic() && methodElement.isNullable()) {
            // Unlike a method, the accessor of a property isn't annotated as nullable itself
            methodElement.annotate(AnnotationUtil.NULLABLE);
        }
        if (methodElement.getMethodAnnotationMetadata().hasStereotype(Executable.class)) {
            // @Executable annotated on the method
            // Throw error if it cannot be accessed without the reflection
            if (!methodElement.isAccessible()) {
                throw new ProcessingException(methodElement, "Method annotated as executable but is declared private. To invoke the method using reflection annotate it with @ReflectiveAccess");
            }
        } else if (!isDeclaredInThisClass(methodElement) && !methodElement.getDeclaringType().hasStereotype(Executable.class)) {
            // @Executable not annotated on the declared class or method
            // Only include public methods
            if (!methodElement.isPublic()) {
                return false;
            }
        }
        // else
        // @Executable annotated on the class
        // only include own accessible methods or the ones annotated with @ReflectiveAccess
        if (methodElement.isAccessible()
            || !methodElement.isPrivate() && methodElement.getClass().getSimpleName().contains("Groovy")) {
            beanDefinitionBuilder.addExecutableMethod(methodElement, methodElement.isReflectionRequired(classElement));
        }
        return true;
    }

    private boolean isDeclaredInThisClass(MemberElement memberElement) {
        return classElement.equals(memberElement.getDeclaringType());
    }

    private void visitAdaptedMethod(MethodElement sourceMethod) {
        AnnotationMetadata methodAnnotationMetadata = sourceMethod.getDeclaredMetadata();

        Optional<ClassElement> interfaceToAdaptValue = methodAnnotationMetadata.getValue(Adapter.class, String.class)
            .flatMap(clazz -> visitorContext.getClassElement(clazz, visitorContext.getElementAnnotationMetadataFactory().readOnly()));

        if (interfaceToAdaptValue.isEmpty()) {
            return;
        }
        ClassElement interfaceToAdapt = interfaceToAdaptValue.get();
        if (!interfaceToAdapt.isInterface()) {
            throw new ProcessingException(sourceMethod, "Class to adapt [" + interfaceToAdapt.getName() + "] is not an interface");
        }

        List<MethodElement> methods = interfaceToAdapt.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract());
        if (methods.isEmpty()) {
            throw new ProcessingException(sourceMethod, "Interface to adapt [" + interfaceToAdapt.getName() + "] is not a SAM type. No methods found.");
        }
        if (methods.size() > 1) {
            throw new ProcessingException(sourceMethod, "Interface to adapt [" + interfaceToAdapt.getName() + "] is not a SAM type. More than one abstract method declared.");
        }

        MethodElement targetMethod = methods.getFirst();

        ParameterElement[] sourceParams = sourceMethod.getParameters();
        ParameterElement[] targetParams = targetMethod.getParameters();

        int paramLen = targetParams.length;
        if (paramLen != sourceParams.length) {
            throw new ProcessingException(sourceMethod, MSG_ADAPTER_METHOD_PREFIX + sourceMethod + MSG_TARGET_METHOD_PREFIX + targetMethod + "]. Argument lengths don't match.");
        }
        if (sourceMethod.isSuspend()) {
            throw new ProcessingException(sourceMethod, MSG_ADAPTER_METHOD_PREFIX + sourceMethod + MSG_TARGET_METHOD_PREFIX + targetMethod + "]. Kotlin suspend method not supported here.");
        }

        Map<String, ClassElement> typeVariables = interfaceToAdapt.getTypeArguments();
        Map<String, ClassElement> genericTypes = CollectionUtils.newLinkedHashMap(paramLen);
        for (int i = 0; i < paramLen; i++) {
            ParameterElement targetParam = targetParams[i];
            ParameterElement sourceParam = sourceParams[i];

            ClassElement targetType = targetParam.getType();
            ClassElement targetGenericType = targetParam.getGenericType();
            ClassElement sourceType = sourceParam.getGenericType();

            // ??? Java returns generic placeholder for the generic type and Groovy from the ordinary type
            if (targetGenericType instanceof GenericPlaceholderElement genericPlaceholderElement) {
                String variableName = genericPlaceholderElement.getVariableName();
                if (typeVariables.containsKey(variableName)) {
                    genericTypes.put(variableName, sourceType);
                }
            } else if (targetType instanceof GenericPlaceholderElement genericPlaceholderElement) {
                String variableName = genericPlaceholderElement.getVariableName();
                if (typeVariables.containsKey(variableName)) {
                    genericTypes.put(variableName, sourceType);
                }
            }

            if (!sourceType.isAssignable(targetGenericType.getName())) {
                throw new ProcessingException(sourceMethod, MSG_ADAPTER_METHOD_PREFIX + sourceMethod + MSG_TARGET_METHOD_PREFIX + targetMethod + "]. Type [" + sourceType.getName() + "] is not a subtype of type [" + targetGenericType.getName() + "] for argument at position " + i);
            }
        }

        String suffix = '$' + interfaceToAdapt.getSimpleName() + '$' + sourceMethod.getSimpleName() + adaptedMethodIndex.incrementAndGet();
        String adapterProxyClassName = classElement.getName() + suffix;

        interfaceToAdapt = interfaceToAdapt.withTypeArguments(genericTypes);

        AnnotationClassValue<?>[] adaptedArgumentTypes = Arrays.stream(sourceParams)
            .map(p -> new AnnotationClassValue<>(getClassName(p.getGenericType())))
            .toArray(AnnotationClassValue[]::new);

        interfaceToAdapt.annotate(Adapter.class, builder -> {
            builder.member(Adapter.InternalAttributes.ADAPTED_BEAN, new AnnotationClassValue<>(getClassName(classElement)));
            builder.member(Adapter.InternalAttributes.ADAPTED_METHOD, sourceMethod.getName());
            builder.member(Adapter.InternalAttributes.ADAPTED_ARGUMENT_TYPES, adaptedArgumentTypes);
            String qualifier = classElement.stringValue(AnnotationUtil.NAMED).orElse(null);
            if (StringUtils.isNotEmpty(qualifier)) {
                builder.member(Adapter.InternalAttributes.ADAPTED_QUALIFIER, qualifier);
            }
        });

        ClassElement finalInterfaceToAdapt1 = interfaceToAdapt;
        interfaceToAdapt.annotate(Indexed.class, builder -> builder.member(AnnotationMetadata.VALUE_MEMBER, new AnnotationClassValue<>(finalInterfaceToAdapt1.getName())));

        // The adapter is a bean of its own, so an @Order declared on the adapted method (which wins over one declared
        // on the class) has to be carried over for the adapter to be ordered, e.g. among event listeners
        methodAnnotationMetadata.intValue(Order.class)
            .ifPresent(order -> finalInterfaceToAdapt1.annotate(Order.class, builder -> builder.value(order)));

        MutableAnnotationMetadata proxyAnnotationMetadata = MutableAnnotationMetadata.of(
            new AnnotationMetadataHierarchy(classElement, interfaceToAdapt)
        );

        removeInheritedInterceptorAdvice(proxyAnnotationMetadata, interfaceToAdapt);

        // TODO: The best would be to add a requires for the adapted bean instead of copying all the annotations
        ElementProxyBuilder<R> aopProxyWriter = beanDefinitionBuilderFactory.introductionProxy(
            adapterProxyClassName,
            proxyAnnotationMetadata,
            interfaceToAdapt
        );
        // The proxy name is synthetic and the adapted interface usually comes from a library, so neither ties the
        // adapter to a source file. Incremental processors drop outputs that originate from no source file.
        aopProxyWriter.addOriginatingElement(classElement);
        aopProxyWriter.addOriginatingElement(sourceMethod.getDeclaringType());
        additionalBuilders.add(aopProxyWriter);

        aopProxyWriter.implementInterface(interfaceToAdapt);
    }

    /**
     * Removes the interceptor advice that the generated adapter inherited from the class declaring the adapted
     * method.
     *
     * <p>The adapter is a separate bean that does nothing but delegate to a method of the declaring bean, which
     * is itself a bean and keeps its own advice. Class level advice therefore describes the declaring bean, not
     * the adapter, and copying it over applies the same advice twice to what is logically one target: once when
     * the adapter's SAM method is called and once again when the adapter delegates. Modules that keep per-target
     * state, such as a lifecycle interceptor instance per object, see two targets where there is one.</p>
     *
     * <p>Advice declared on the adapted method itself is unaffected: it was never copied here, it stays on the
     * declaring bean, and it still runs when the adapter delegates. Advice declared on the adapted interface is
     * kept, since it describes the adapter.</p>
     *
     * @param proxyAnnotationMetadata The metadata of the generated adapter
     * @param interfaceToAdapt        The adapted interface
     */
    private static void removeInheritedInterceptorAdvice(MutableAnnotationMetadata proxyAnnotationMetadata,
                                                         ClassElement interfaceToAdapt) {
        Set<String> adviceFromDeclaringClass = new LinkedHashSet<>();
        for (String stereotype : ADVICE_STEREOTYPES) {
            adviceFromDeclaringClass.addAll(proxyAnnotationMetadata.getAnnotationNamesByStereotype(stereotype));
        }
        // Anything the adapted interface contributes describes the adapter and is kept, including the advice that
        // a composed annotation on the interface is meta-annotated with, which the declaring class may share
        AnnotationMetadata interfaceMetadata = interfaceToAdapt.getAnnotationMetadata();
        adviceFromDeclaringClass.removeAll(interfaceMetadata.getAnnotationNames());
        adviceFromDeclaringClass.removeAll(interfaceMetadata.getStereotypeAnnotationNames());
        if (adviceFromDeclaringClass.isEmpty()) {
            return;
        }
        for (String annotationName : adviceFromDeclaringClass) {
            proxyAnnotationMetadata.removeAnnotation(annotationName);
            proxyAnnotationMetadata.removeStereotype(annotationName);
        }
        // The bindings are resolved from the repeatable container rather than from the advice annotations, so
        // the entries of the removed advice have to go too
        List<AnnotationValue<Annotation>> remainingBindings = proxyAnnotationMetadata
            .getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING)
            .stream()
            .filter(av -> av.stringValue().filter(adviceFromDeclaringClass::contains).isEmpty())
            .map(av -> (AnnotationValue<Annotation>) av)
            .toList();
        proxyAnnotationMetadata.removeAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS);
        proxyAnnotationMetadata.removeAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
        proxyAnnotationMetadata.removeStereotype(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS);
        proxyAnnotationMetadata.removeStereotype(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
        for (AnnotationValue<Annotation> binding : remainingBindings) {
            proxyAnnotationMetadata.addDeclaredRepeatable(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS, binding);
        }
    }

    private static String getClassName(ClassElement element) {
        if (element.isArray()) {
            return getClassName(element.fromArray()) + "[]";
        }
        return element.getName();
    }

}
