/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.context;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.env.CachedEnvironment;
import io.micronaut.context.env.ConfigurationPath;
import io.micronaut.context.exceptions.CircularDependencyException;
import io.micronaut.context.exceptions.DependencyInjectionException;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.naming.Named;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.TypeInformation;
import io.micronaut.core.type.TypeInformation.TypeFormat;
import io.micronaut.core.util.AnsiColour;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.ObjectUtils;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.inject.*;

import io.micronaut.inject.proxy.InterceptedBean;
import io.micronaut.inject.qualifiers.Qualifiers;
import java.lang.reflect.Field;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Default implementation of the {@link BeanResolutionContext} interface.
 *
 * @author Graeme Rocher
 * @since 1.2.3
 */
@Internal
public abstract class AbstractBeanResolutionContext implements BeanResolutionContext {

    private static final String CONSTRUCTOR_METHOD_NAME = "<init>";
    protected final DefaultBeanContext context;
    @Nullable
    protected final BeanDefinition<?> rootDefinition;
    protected final Path path;
    /** The tracer of this context, which a copy keeps, so that a resolution is traced by the same tracers throughout. */
    @Nullable
    private BeanResolutionTracer tracer;
    /** What the tracer sees of this context, or null when it is not traced. */
    @Nullable
    private TracedResolution tracedResolution;
    /** The segment pushed for the bean this context was started for, which is not traced as an injection point. */
    @Nullable
    private Segment<?, ?> rootBeanSegment;
    /** The definitions of the beans whose traced creation is in progress, the innermost first. */
    @Nullable
    private Deque<BeanDefinition<?>> tracedCreations;
    @Nullable
    private Map<CharSequence, Object> attributes;
    @Nullable
    private Qualifier<?> qualifier;
    @Nullable
    private List<BeanRegistration<?>> dependentBeans;
    private boolean lazyProxyTarget;
    /** What creates the runtime proxy this context is retained by, until a call finds that over; see {@link #copyForRuntimeProxyTarget}. */
    @Nullable
    private RuntimeProxyCreator runtimeProxyCreator;
    /** The ownership of the bean this context is creating at the moment, or null outside a creation. */
    @Nullable
    BeanCreationState creationState;
    /** The owner of the proxy whose lazy target this context creates, so that the target is released with the proxy. */
    @Nullable
    DefaultBeanDependencies lazyProxyDependencies;
    /** The interceptor being created for an intercepted bean at the moment, or null; see {@link InterceptionTarget}. */
    @Nullable
    InterceptorCreation interceptorCreation;
    /** The attribute a {@link ProxyInterceptors} waits under between {@link #prepareProxyTarget} and the creation of the target. */
    private static final String PROXY_INTERCEPTORS = "io.micronaut.proxyInterceptors";

    /**
     * The interceptors a proxy selected, handed to the creation of its unscoped target so that the target is
     * destroyed with the advice of the proxy.
     *
     * @param definition The target definition the registrations are meant for
     * @param registrations The interceptor registrations of the proxy
     */
    record ProxyInterceptors(BeanDefinition<?> definition, List<BeanRegistration<?>> registrations) {
    }

    /**
     * An interceptor the container is creating for an intercepted bean.
     *
     * @param interceptor The definition of the interceptor; only its own injection points receive the bean
     * @param target The definition of the bean it is created for
     */
    record InterceptorCreation(BeanDefinition<?> interceptor, BeanDefinition<?> target) {

        /**
         * Whether an injection point is one of the interceptor's own. A qualified interceptor, one of an
         * {@code @EachBean} for example, is a delegate, and its injection points are declared by the definition it
         * delegates to.
         *
         * @param declaringType The definition that declares the injection point
         * @return True if it is the definition of the interceptor
         */
        boolean isInterceptorDefinition(BeanDefinition<?> declaringType) {
            return declaringType.equals(interceptor)
                || interceptor instanceof BeanDefinitionDelegate<?> delegate && declaringType.equals(delegate.getDelegate());
        }
    }

    /**
     * @return The bean the interceptors resolved through this context are created for: the bean being created, or
     * the bean a resolution on behalf of an existing bean is rooted at; null when there is none
     */
    @Nullable
    BeanDefinition<?> interceptedDefinition() {
        if (creationState != null) {
            return creationState.definition;
        }
        return path.isEmpty() ? rootDefinition : null;
    }

    /**
     * Finds the intercepted bean for an injection point of the bean being created now.
     *
     * @return The definition of the bean, or null when the bean being created is not an interceptor created for an
     * intercepted bean
     */
    @Nullable
    BeanDefinition<?> findInterceptionTarget() {
        InterceptorCreation creation = interceptorCreation;
        if (creation == null) {
            return null;
        }
        Segment<?, ?> segment = path.peek();
        return segment != null && creation.isInterceptorDefinition(segment.getDeclaringType()) ? creation.target() : null;
    }

    /**
     * Starts the creation of a bean. The state it returns owns what is resolved for the bean before its instance
     * exists and becomes the owner held by the registration. Interceptors a proxy prepared for this definition
     * are taken over. The caller restores the previous state when the creation ends.
     *
     * @param definition The definition being created
     * @return The creation state, which is also current on this context
     */
    BeanCreationState beginCreation(BeanDefinition<?> definition) {
        List<BeanRegistration<?>> borrowed = getAttribute(PROXY_INTERCEPTORS) instanceof ProxyInterceptors shared
            && shared.definition().equals(definition) ? shared.registrations() : List.of();
        if (!borrowed.isEmpty()) {
            removeAttribute(PROXY_INTERCEPTORS);
        }
        BeanCreationState state = new BeanCreationState(definition, borrowed, creationState);
        creationState = state;
        return state;
    }

    /**
     * @return The tracer of this context, or null when it is not traced
     */
    @Nullable BeanResolutionTracer getTracer() {
        return tracer;
    }

    /**
     * @return What the tracer sees of this context, or null when it is not traced
     */
    @Nullable TracedResolution getTracedResolution() {
        return tracedResolution;
    }

    private TracedResolution traced() {
        // only called while tracing, when there is a traced resolution
        return Objects.requireNonNull(tracedResolution);
    }

    /**
     * @return Whether this context is traced
     */
    boolean isTraced() {
        return tracer != null;
    }

    /**
     * Traces the start of the creation of a bean, if this context is traced.
     *
     * @param definition The definition of the bean
     * @param beanType The type the bean is created for
     */
    @SuppressWarnings("java:S1181") // the tracers that saw the creation start must see it end, whatever failed
    void traceCreationStart(BeanDefinition<?> definition, Argument<?> beanType) {
        if (tracer != null) {
            try {
                tracer.traceBeanCreation(traced(), definition, beanType);
            } catch (RuntimeException | Error tracerFailure) {
                // the creation does not happen: the tracers that saw it start see it fail
                notifyCreationFailed(definition, tracerFailure);
                throw tracerFailure;
            }
            if (tracedCreations == null) {
                tracedCreations = new ArrayDeque<>();
            }
            // after the callback, which sees the beans the bean is created for
            tracedCreations.push(definition);
        }
    }

    /**
     * Traces the end of the creation of a bean, if this context is traced.
     *
     * @param definition The definition of the bean
     */
    void traceCreationEnd(BeanDefinition<?> definition) {
        if (tracer != null) {
            endTracedCreation();
            tracer.traceBeanCreated(traced(), definition);
        }
    }

    /**
     * Traces the failure of the creation of a bean, if this context is traced. A failure of the tracer is added to the
     * failure of the creation, which is the one the caller sees.
     *
     * @param definition The definition of the bean
     * @param failure The failure of the creation
     */
    void traceCreationFailed(BeanDefinition<?> definition, Throwable failure) {
        if (tracer != null) {
            endTracedCreation();
            notifyCreationFailed(definition, failure);
        }
    }

    /**
     * Tells the tracer a creation failed. A failure of the tracer is added to the failure of the creation.
     */
    @SuppressWarnings("java:S1181") // a failing tracer must not hide the failure of the creation, whatever it is
    private void notifyCreationFailed(BeanDefinition<?> definition, Throwable failure) {
        if (tracer != null) {
            try {
                tracer.traceBeanCreationFailed(traced(), definition, failure);
            } catch (RuntimeException | Error tracerFailure) {
                if (tracerFailure != failure) {
                    failure.addSuppressed(tracerFailure);
                }
            }
        }
    }

    private void endTracedCreation() {
        if (tracedCreations != null) {
            tracedCreations.poll();
        }
    }

    /**
     * @return The injection points being resolved to trace, from the outermost to the innermost
     */
    List<BeanResolutionTracer.Injection> getTracedInjections() {
        return path instanceof DefaultPath defaultPath ? defaultPath.tracedInjections() : List.of();
    }

    /**
     * @return The definitions of the beans whose traced creation is in progress in this context, from the outermost
     * to the innermost
     */
    List<BeanDefinition<?>> getBeansInCreation() {
        if (tracedCreations == null || tracedCreations.isEmpty()) {
            return List.of();
        }
        List<BeanDefinition<?>> beans = new ArrayList<>(tracedCreations.size());
        tracedCreations.descendingIterator().forEachRemaining(beans::add);
        return Collections.unmodifiableList(beans);
    }

    @Override
    public @Nullable BeanDependencyGroup getBeanDependencyGroup() {
        return creationState == null ? null : new DefaultBeanDependencyResolver(context, creationState.dependencies);
    }

    @Override
    public @Nullable BeanDependencyResolver getDependencyResolver() {
        Segment<?, ?> segment = path.peek();
        if (segment == null) {
            return null;
        }
        BeanDefinition<?> owner = segment.getDeclaringType();
        // The bean the segment injects into is still being created, with the creation of the bean being injected
        // nested in it. The segment names the definition that declares the injection point, which the qualified
        // delegate being created wraps.
        for (BeanCreationState state = creationState; state != null; state = state.parent) {
            if (state.isCreating(owner)) {
                return new DefaultBeanDependencyResolver(context, state.dependencies);
            }
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked") // Adapt the existing resolution-context contract at its boundary.
    public void setBeanInterceptors(BeanDefinition<?> definition, List<?> registrations) {
        if (creationState != null && creationState.definition.equals(definition)) {
            creationState.dependencies.retainInterceptorCandidates((List<BeanRegistration<?>>) registrations);
        } else {
            BeanResolutionContext.super.setBeanInterceptors(definition, registrations);
        }
    }

    @Override
    public @Nullable List<?> getBeanInterceptors(BeanDefinition<?> definition) {
        // Older AOP callers store candidates in the attributes, even while a creation frame is active.
        List<?> legacy = BeanResolutionContext.super.getBeanInterceptors(definition);
        if (legacy != null) {
            return legacy;
        }
        return creationState != null && creationState.definition.equals(definition) ? creationState.dependencies.interceptorRegistrations() : null;
    }

    @Override
    public @Nullable List<?> getBeanDestructionInterceptors(BeanDefinition<?> definition) {
        return creationState != null && creationState.definition.equals(definition)
            ? creationState.lifecycleInterceptorCandidates().legacyRegistrations() : BeanResolutionContext.super.getBeanDestructionInterceptors(definition);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void prepareProxyTarget(BeanDefinition<?> definition, List<?> registrations) {
        if (context.isUnscoped(definition)) {
            setAttribute(PROXY_INTERCEPTORS,
                new ProxyInterceptors(definition, (List<BeanRegistration<?>>) List.copyOf(registrations)));
        }
    }
    @Nullable
    @SuppressWarnings("java:S3077") // the list is only ever replaced, never mutated after it is published
    private volatile List<BeanRegistration<?>> cachedProxyTargetDependents;
    @Nullable
    private Map<Class<?>, AbstractBeanResolutionContext> lazyProxyTargetCopies;
    @Nullable
    private List<BeanRegistration<?>> dependentBeansToDestroyAfterResolution;
    @Nullable
    private Deque<ParentDependents> parentDependentsStack;
    /**
     * How many frames above the top of {@link #parentDependentsStack} kept aside nothing, as for nearly every
     * creation: they are counted rather than pushed.
     */
    private int emptyParentDependents;
    @Nullable
    private List<CreatedBean<?>> injectScopedBeans;
    @Nullable
    private BeanRegistration<?> dependentFactory;
    @Nullable
    private final PropertyResolver propertyResolver;

    @Nullable
    private ConfigurationPath configurationPath;

    /**
     * @param context        The bean context
     * @param rootDefinition The bean root definition
     */
    @Internal
    protected AbstractBeanResolutionContext(DefaultBeanContext context, @Nullable BeanDefinition<?> rootDefinition) {
        this.context = context;
        this.rootDefinition = rootDefinition;
        this.path = new DefaultPath();
        BeanResolutionTracer combinedTracer = context.combinedTracer;
        if (combinedTracer != null && rootDefinition != null && isTraceEnabled(rootDefinition.getBeanType().getTypeName(), context.tracePatterns)) {
            this.tracer = combinedTracer;
        } else {
            // the trace patterns only restrict the tracer of the trace mode
            this.tracer = context.customTracer;
        }
        this.tracedResolution = tracer == null ? null : new TracedResolution(this);
        this.propertyResolver = context instanceof DefaultApplicationContext applicationContext ? applicationContext.unwrappedPropertyResolver() : null;
    }

    @Override
    public ConversionService getConversionService() {
        return context.getConversionService();
    }

    @Override
    @Nullable
    public PropertyResolver getPropertyResolver() {
        return propertyResolver;
    }

    @Override
    public ConfigurationPath getConfigurationPath() {
        if (configurationPath != null) {
            return configurationPath;
        } else {
            this.configurationPath = ConfigurationPath.newPath();
            return configurationPath;
        }
    }

    @Override
    @Nullable
    public ConfigurationPath setConfigurationPath(@Nullable ConfigurationPath configurationPath) {
        ConfigurationPath old = this.configurationPath;
        this.configurationPath = configurationPath;
        return old;
    }

    @Override
    public void valueResolved(Argument<?> argument, @Nullable Qualifier<?> qualifier, String property, @Nullable Object value) {
        if (tracer != null) {
            tracer.traceValueResolved(
                traced(),
                (Argument<Object>) argument,
                property,
                value
            );
        }
    }

    private boolean isTraceEnabled(String typeName, Set<String> tracePatterns) {
        return (tracePatterns.isEmpty() || tracePatterns.stream().anyMatch(typeName::matches));
    }

    @Override
    @Nullable
    public Object resolvePropertyValue(Argument<?> argument, String stringValue, @Nullable String cliProperty, boolean isPlaceholder) {
        ApplicationContext applicationContext = (ApplicationContext) context;

        Argument<?> argumentType = argument;
        Class<?> wrapperType = null;
        Class<?> type = argument.getType();
        if (type == Optional.class) {
            wrapperType = Optional.class;
            argumentType = argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
        } else if (type == OptionalInt.class) {
            wrapperType = OptionalInt.class;
            argumentType = Argument.INT;
        } else if (type == OptionalLong.class) {
            wrapperType = OptionalLong.class;
            argumentType = Argument.LONG;
        } else if (type == OptionalDouble.class) {
            wrapperType = OptionalDouble.class;
            argumentType = Argument.DOUBLE;
        }

        ArgumentConversionContext<?> conversionContext = wrapperType != null ? ConversionContext.of(argumentType) : ConversionContext.of(argument);

        Optional<?> value;
        if (isPlaceholder) {
            value = applicationContext.resolvePlaceholders(stringValue).flatMap(v -> applicationContext.getConversionService().convert(v, conversionContext));
        } else {
            stringValue = substituteWildCards(stringValue);
            value = applicationContext.getProperty(stringValue, conversionContext);
            if (value.isEmpty() && cliProperty != null) {
                value = applicationContext.getProperty(cliProperty, conversionContext);
            }
        }

        if (tracer != null) {
            tracer.traceValueResolved(
                traced(),
                (Argument<? super Object>) argument,
                stringValue,
                value.orElse(null)
            );
        }

        if (argument.isOptional()) {
            if (value.isEmpty()) {
                return value;
            } else {
                Object convertedOptional = value.get();
                if (convertedOptional instanceof Optional) {
                    return convertedOptional;
                } else {
                    return value;
                }
            }
        } else {
            if (wrapperType != null) {
                final Object v = value.orElse(null);
                if (OptionalInt.class == wrapperType) {
                    return v instanceof Integer i ? OptionalInt.of(i) : OptionalInt.empty();
                } else if (OptionalLong.class == wrapperType) {
                    return v instanceof Long l ? OptionalLong.of(l) : OptionalLong.empty();
                } else if (OptionalDouble.class == wrapperType) {
                    return v instanceof Double d ? OptionalDouble.of(d) : OptionalDouble.empty();
                }
            }
            if (value.isPresent()) {
                return value.get();
            } else {
                Optional<?> defaultValue = argument.getAnnotationMetadata().getValue(Bindable.class, "defaultValue", argument);
                if (defaultValue.isPresent()) {
                    return defaultValue.get();
                }
                if (argument.isDeclaredNullable()) {
                    return null;
                }
                throw DependencyInjectionException.missingProperty(this, conversionContext, stringValue);
            }
        }
    }

    private String substituteWildCards(String valString) {
        ConfigurationPath configurationPath = getConfigurationPath();
        if (configurationPath.isNotEmpty()) {
            return configurationPath.resolveValue(valString);
        }
        return valString;
    }

    @Override
    public <T> T getBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        T bean = context.getBean(this, beanType, qualifier);
        if (tracer != null) {
            tracer.traceBeanResolved(
                traced(),
                beanType,
                qualifier,
                bean
            );
            String disabledBeanMessage = context.resolveDisabledBeanMessage(
                this,
                beanType,
                qualifier
            );
            if (disabledBeanMessage != null) {
                tracer.traceBeanDisabled(
                    traced(),
                    beanType,
                    qualifier,
                    disabledBeanMessage
                );
            }
        }
        return bean;
    }

    @Override
    public <T> T getBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBean(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType) {
        return context.getBeanRegistration(this, definition, beanType, null);
    }

    @Override
    public <T> BeanRegistration<T> getQualifiedBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType,
                                                                Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("qualifier", qualifier);
        return context.getBeanRegistration(this, definition, beanType, qualifier);
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType,
                                                       Segment<?, ?> lookupPoint) {
        return getBeanRegistrationAt(definition, beanType, null, lookupPoint);
    }

    @Override
    public <T> BeanRegistration<T> getQualifiedBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType,
                                                                Qualifier<T> qualifier, Segment<?, ?> lookupPoint) {
        ArgumentUtils.requireNonNull("qualifier", qualifier);
        return getBeanRegistrationAt(definition, beanType, qualifier, lookupPoint);
    }

    private <T> BeanRegistration<T> getBeanRegistrationAt(BeanDefinition<? extends T> definition, Argument<T> beanType,
                                                          @Nullable Qualifier<T> qualifier, Segment<?, ?> lookupPoint) {
        path.push(lookupPoint);
        try {
            return context.getBeanRegistration(this, definition, beanType, qualifier);
        } finally {
            path.pop();
        }
    }

    @Override
    public <T> T getBean(BeanDefinition<? extends T> definition, Argument<T> beanType) {
        return traceResolved(beanType, null, getBeanRegistration(definition, beanType).getBean());
    }

    @Override
    public <T> T getQualifiedBean(BeanDefinition<? extends T> definition, Argument<T> beanType, Qualifier<T> qualifier) {
        return traceResolved(beanType, qualifier, getQualifiedBeanRegistration(definition, beanType, qualifier).getBean());
    }

    private <T> T traceResolved(Argument<T> beanType, @Nullable Qualifier<T> qualifier, T bean) {
        if (tracer != null) {
            tracer.traceBeanResolved(
                traced(),
                beanType,
                qualifier,
                bean
            );
        }
        return bean;
    }

    @Override
    public <T> T getBean(BeanDefinition<T> definition) {
        return context.getBean(definition);
    }

    @Override
    public <T> Collection<T> getBeansOfType(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Collection<T> beans = context.getBeansOfType(this, beanType, qualifier);
        if (tracer != null) {
            traceBeanCollection(beanType, qualifier, beans);
        }
        return beans;
    }

    @Override
    public <T> Collection<T> getBeansOfType(Class<T> beanType) {
        return getBeansOfType(Argument.of(beanType));
    }

    @Override
    public <T> Collection<T> getBeansOfType(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeansOfType(Argument.of(beanType), qualifier);
    }

    private <T> void traceBeanCollection(Argument<T> beanType, @Nullable Qualifier<T> qualifier, Collection<T> beans) {
        Objects.requireNonNull(tracer);
        for (T bean : beans) {
            tracer.traceBeanResolved(traced(), beanType, qualifier, bean);
        }
        String disabledBeanMessage = context.resolveDisabledBeanMessage(
            this,
            beanType,
            qualifier
        );
        if (disabledBeanMessage != null) {
            tracer.traceBeanDisabled(
                traced(),
                beanType,
                qualifier,
                disabledBeanMessage
            );
        }
    }

    @Override
    public <T> Stream<T> streamOfType(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return context.streamOfType(this, beanType, qualifier);
    }

    @Override
    public <T> Stream<T> streamOfType(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return streamOfType(Argument.of(beanType), qualifier);
    }

    @Override
    public <V> Map<String, V> mapOfType(Argument<V> beanType, @Nullable Qualifier<V> qualifier) {
        Map<String, V> beanMap = context.mapOfType(this, beanType, qualifier);
        if (tracer != null) {
            traceBeanCollection(beanType, qualifier, beanMap.values());
        }
        return beanMap;
    }

    @Override
    public <T> Optional<T> findBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Optional<T> resolved = context.findBean(this, beanType, qualifier);
        if (tracer != null) {
            tracer.traceBeanResolved(
                traced(),
                beanType,
                qualifier,
                resolved.orElse(null)
            );
            String disabledBeanMessage = context.resolveDisabledBeanMessage(
                this,
                beanType,
                qualifier
            );
            if (disabledBeanMessage != null) {
                tracer.traceBeanDisabled(
                    traced(),
                    beanType,
                    qualifier,
                    disabledBeanMessage
                );
            }
        }
        return resolved;
    }

    @Override
    public <T> Optional<T> findBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBean(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<T> getBeansOfType(Argument<T> beanType) {
        return context.getBeansOfType(this, beanType);
    }

    @Override
    public <T> T getProxyTargetBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return context.getProxyTargetBean(this, Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<BeanRegistration<T>> getBeanRegistrations(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Collection<BeanRegistration<T>> registrations = context.getBeanRegistrations(this, beanType, qualifier);
        if (tracer != null) {
            traceBeanCollection(
                beanType,
                qualifier,
                registrations.stream().map(BeanRegistration::getBean).collect(Collectors.toList())
            );
        }
        return registrations;
    }

    /**
     * Copy the state from a previous resolution context.
     *
     * @param context The previous context
     */
    public void copyStateFrom(AbstractBeanResolutionContext context) {
        // the copy continues the resolution of its source: the trace patterns are not applied to it again
        tracer = context.tracer;
        tracedResolution = tracer == null ? null : new TracedResolution(this);
        path.addAll(context.path);
        if (path instanceof DefaultPath defaultPath && context.path instanceof DefaultPath sourcePath) {
            defaultPath.lookupPointSize = sourcePath.lookupPointSize;
        }
        rootBeanSegment = context.rootBeanSegment;
        if (context.tracedCreations != null) {
            tracedCreations = new ArrayDeque<>(context.tracedCreations);
        }
        qualifier = context.qualifier;
        if (context.attributes != null) {
            getAttributesOrCreate().putAll(context.attributes);
        }
    }

    /**
     * Copies this context for the lookups of a provider built at its current injection point. The path of the copy
     * locates the lookups, so that a bean they create sees the injection point, but it is not the path of the
     * resolutions they make: a bean on it is not in creation for them, so it neither forms a cycle with nor is
     * filtered out of what they resolve.
     *
     * @return The copy
     * @since 5.3.0
     */
    @Internal
    public BeanResolutionContext copyForLookupPoint() {
        BeanResolutionContext copy = copy();
        if (copy.getPath() instanceof DefaultPath defaultPath) {
            defaultPath.markLookupPoint();
        }
        return copy;
    }

    @Override
    public BeanResolutionContext copyForLazyProxyTarget(BeanDefinition<?> proxyBeanDefinition) {
        BeanResolutionContext copy = copyForProxyTarget(proxyBeanDefinition);
        if (copy instanceof AbstractBeanResolutionContext abstractCopy) {
            // taken by the creation of the proxy once the proxy is instantiated, for its registration
            if (lazyProxyTargetCopies == null) {
                lazyProxyTargetCopies = new HashMap<>(2);
            }
            // keyed by the class of the definition the proxy resolves its target with, which is the target's
            lazyProxyTargetCopies.put(proxyBeanDefinition.getClass(), abstractCopy);
        }
        return copy;
    }

    private BeanResolutionContext copyForProxyTarget(BeanDefinition<?> proxyBeanDefinition) {
        BeanResolutionContext copy = copy();
        if (!context.getBeanResolutionCustomizer().shouldPreserveLazyProxyTargetResolutionPath(this, proxyBeanDefinition)) {
            copy.getPath().clear();
        }
        // the copy shares attribute values with this context, and these belong to the creation in progress: a target
        // resolved later, possibly by several threads at once, must start its own
        copy.removeAttribute(SHARED_INTERCEPTOR_REGISTRATIONS);
        copy.removeAttribute(INTERCEPTOR_REGISTRATIONS);
        if (copy instanceof AbstractBeanResolutionContext abstractCopy) {
            abstractCopy.lazyProxyTarget = true;
            if (creationState != null) {
                abstractCopy.lazyProxyDependencies = creationState.dependencies;
            }
        }
        return copy;
    }

    /**
     * Copies this context for a runtime proxy, whose definition resolves a target through it for as long as the
     * proxy lives. A proxy can do so from any thread, and on every call, so that only
     * {@link #copyForLazyProxyTarget(BeanDefinition) a copy} that is never written to can be shared: each creation of
     * a target happens in its own copy, and a call neither meets another call nor what a failed one left behind.
     *
     * <p>A call of a proxy comes when the resolution that created the proxy is over, so the copy starts from an empty
     * path, whatever the path is now. The proxy creator can also resolve the one target it keeps while it creates the
     * proxy: that one remains a part of the creation, see {@link #runtimeProxyTargetContext()}.</p>
     *
     * <p>A target that calls its own proxy while it is created is not reported as a circular dependency: the call
     * resolves a further target, and without an end to it the thread runs out of stack.</p>
     *
     * @param proxyDefinition The definition of the proxy
     * @param targetDefinition The definition of the target of the proxy
     * @return The context for the proxy to retain
     * @since 5.2.23
     */
    @Internal
    public final BeanResolutionContext copyForRuntimeProxyTarget(BeanDefinition<?> proxyDefinition, BeanDefinition<?> targetDefinition) {
        // the creation of a proxy definition takes the copy back for its registration, and nothing takes it for another
        BeanResolutionContext copy = proxyDefinition instanceof ProxyBeanDefinition<?>
            ? copyForLazyProxyTarget(targetDefinition) : copyForProxyTarget(targetDefinition);
        copy.getPath().clear();
        if (creationState != null && copy instanceof AbstractBeanResolutionContext retained) {
            retained.runtimeProxyCreator = new RuntimeProxyCreator(this, creationState, Thread.currentThread().threadId());
        }
        return copy;
    }

    /**
     * @return The context to resolve the target of a runtime proxy through at this moment: the one creating the proxy,
     * on the thread creating it and for as long as it does, so that the target and what it receives are owned by the
     * proxy; this context otherwise
     * @since 5.2.23
     */
    @Internal
    public final BeanResolutionContext runtimeProxyTargetContext() {
        RuntimeProxyCreator creator = runtimeProxyCreator;
        if (creator == null) {
            return this;
        }
        // only the creating thread can read what its context is creating
        if (creator.thread == Thread.currentThread().threadId() && creator.context.creationState == creator.creation) {
            return creator.context;
        }
        // the creation is over, or the proxy left it early and what it resolves from now on is not owned by it: the
        // proxy can outlive what created it by far, and has no use for it any more
        runtimeProxyCreator = null;
        return this;
    }

    /**
     * What creates a runtime proxy.
     *
     * @param context The context creating the proxy
     * @param creation The creation of the proxy
     * @param thread The thread creating the proxy, the only one to which the other two mean anything
     */
    private record RuntimeProxyCreator(AbstractBeanResolutionContext context, BeanCreationState creation, long thread) {
    }

    /**
     * Takes the copy of this context made for the lazy proxy of the given target while the proxy was created.
     *
     * @param targetDefinitionType The class of the definition of the proxy's target
     * @return The context the proxy retains, or {@code null} if the proxy retains none
     */
    @Nullable
    final AbstractBeanResolutionContext takeLazyProxyTargetCopy(Class<?> targetDefinitionType) {
        return lazyProxyTargetCopies == null ? null : lazyProxyTargetCopies.remove(targetDefinitionType);
    }

    /**
     * Keeps the dependents created with the target a lazy proxy caches on the context the proxy retains, so that
     * they live as long as the proxy and are destroyed with the target.
     *
     * @param dependents The dependents of the cached target
     */
    final void setCachedProxyTargetDependents(List<BeanRegistration<?>> dependents) {
        this.cachedProxyTargetDependents = dependents;
    }

    /**
     * @return The currently retained dependents, without resolving a target or transferring ownership
     */
    final List<BeanRegistration<?>> getCachedProxyTargetDependents() {
        List<BeanRegistration<?>> dependents = cachedProxyTargetDependents;
        return dependents == null ? List.of() : List.copyOf(dependents);
    }

    /**
     * @return The dependents of the cached target, which are forgotten, or {@code null}
     */
    @Nullable
    final List<BeanRegistration<?>> takeCachedProxyTargetDependents() {
        List<BeanRegistration<?>> dependents = cachedProxyTargetDependents;
        cachedProxyTargetDependents = null;
        return dependents;
    }

    /**
     * Whether this context was copied by {@link #copyForLazyProxyTarget(BeanDefinition)}. Such a context is retained
     * by the lazy proxy for its whole life and the proxy target is resolved through it on every intercepted call,
     * possibly from several threads at once, so a bean must not be created directly in it. Beans are created in a
     * copy of it, which starts without the attributes a creation in progress keeps.
     *
     * @return True if the context is retained by a lazy proxy
     * @since 5.2.0
     */
    final boolean isLazyProxyTarget() {
        return lazyProxyTarget;
    }

    @Override
    public <T> void addDependentBean(BeanRegistration<T> beanRegistration) {
        if (beanRegistration.getBeanDefinition() == rootDefinition) {
            // Don't add self
            return;
        }
        if (context.getBeanResolutionCustomizer().shouldDestroyDependentBeanAfterResolution(this, beanRegistration.getBeanDefinition())) {
            if (dependentBeansToDestroyAfterResolution == null) {
                dependentBeansToDestroyAfterResolution = new ArrayList<>(3);
            }
            dependentBeansToDestroyAfterResolution.add(beanRegistration);
            return;
        }
        if (dependentBeans == null) {
            dependentBeans = new ArrayList<>(3);
        }
        dependentBeans.add(beanRegistration);
    }

    @Override
    public void destroyInjectScopedBeans() {
        List<CreatedBean<?>> beans = injectScopedBeans;
        if (beans != null) {
            injectScopedBeans = null;
            for (CreatedBean<?> bean : beans) {
                DefaultCustomScopeRegistry.destroyInjectScopedBean(context, bean);
            }
        }
    }

    /**
     * Keeps a bean the inject scope created for the creation in progress, to be destroyed when that creation calls
     * {@link #destroyInjectScopedBeans()}.
     *
     * @param createdBean The created bean
     */
    final void addInjectScopedBean(CreatedBean<?> createdBean) {
        if (injectScopedBeans == null) {
            injectScopedBeans = new ArrayList<>(2);
        }
        injectScopedBeans.add(createdBean);
    }

    /**
     * Starts the inject scope of a creation. A creation nested in another one, which shares this context, keeps its
     * own inject scoped beans apart from those of the outer creation.
     *
     * @return The inject scoped beans of the outer creation, to pass to {@link #endInjectScope(List)}
     */
    final @Nullable List<CreatedBean<?>> beginInjectScope() {
        List<CreatedBean<?>> outer = injectScopedBeans;
        injectScopedBeans = null;
        return outer;
    }

    /**
     * Ends the inject scope of a creation. The beans the creation did not destroy, such as those of a creation that
     * failed, are destroyed, and the beans of the outer creation are restored.
     *
     * @param outer The inject scoped beans of the outer creation, as returned by {@link #beginInjectScope()}
     */
    final void endInjectScope(@Nullable List<CreatedBean<?>> outer) {
        try {
            destroyInjectScopedBeans();
        } finally {
            injectScopedBeans = outer;
        }
    }

    @Override
    public List<BeanRegistration<?>> getAndResetDependentBeans() {
        destroyDependentBeansAfterResolution();
        if (dependentBeans == null) {
            return Collections.emptyList();
        }
        final List<BeanRegistration<?>> registrations = Collections.unmodifiableList(dependentBeans);
        dependentBeans = null;
        return registrations;
    }

    @Override
    public List<BeanRegistration<?>> getDependentBeans() {
        if (dependentBeans == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(dependentBeans);
    }

    private void destroyDependentBeansAfterResolution() {
        if (dependentBeansToDestroyAfterResolution != null) {
            for (BeanRegistration<?> beanRegistration : dependentBeansToDestroyAfterResolution) {
                context.destroyBean(beanRegistration);
            }
            dependentBeansToDestroyAfterResolution = null;
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Only a context that records a {@link BeanDependencyGraph} attributes the lookup to the produced definition,
     * by pushing a segment for it; any other context looks the factory up as generated code used to, with no
     * segment, allocation or circular dependency check of its own.</p>
     */
    @Override
    public <F> F getFactoryBean(BeanDefinition<?> producedDefinition, Class<F> factoryType, @Nullable Qualifier<F> qualifier) {
        if (!context.isTrackingBeanDependencies()) {
            F factory = getBean(factoryType, qualifier);
            markDependentAsFactory();
            return factory;
        }
        path.push(new FactorySegment(producedDefinition, getCurrentQualifier(), factoryType));
        try {
            F factory = getBean(factoryType, qualifier);
            markDependentAsFactory();
            return factory;
        } finally {
            path.pop();
        }
    }

    @Override
    public void markDependentAsFactory() {
        if (dependentBeans != null) {
            // an interceptor created for the construction of the bean is resolved before its factory, and is not it
            for (int i = 0; i < dependentBeans.size(); i++) {
                if (!(dependentBeans.get(i) instanceof BeanDisposingRegistration<?> registration && registration.isCreatedAsInterceptor())) {
                    dependentFactory = dependentBeans.remove(i);
                    return;
                }
            }
        }
    }

    @Override
    @Nullable
    public BeanRegistration<?> getAndResetDependentFactoryBean() {
        BeanRegistration<?> result = this.dependentFactory;
        this.dependentFactory = null;
        return result;
    }

    @Override
    @Nullable
    public List<BeanRegistration<?>> popDependentBeans() {
        List<BeanRegistration<?>> result = this.dependentBeans;
        this.dependentBeans = null;
        // the factory of the parent bean is destroyed once the parent bean is created, the nested creation must
        // neither take it for its own factory nor destroy it
        if (dependentBeansToDestroyAfterResolution == null && dependentFactory == null) {
            emptyParentDependents++;
        } else {
            if (parentDependentsStack == null) {
                parentDependentsStack = new ArrayDeque<>(3);
            }
            parentDependentsStack.push(new ParentDependents(dependentBeansToDestroyAfterResolution, dependentFactory, emptyParentDependents));
            emptyParentDependents = 0;
        }
        dependentBeansToDestroyAfterResolution = null;
        dependentFactory = null;
        return result;
    }

    @Override
    public void pushDependentBeans(@Nullable List<BeanRegistration<?>> dependentBeans) {
        if (this.dependentBeans != null && !this.dependentBeans.isEmpty()) {
            throw new IllegalStateException("Found existing dependent beans!");
        }
        this.dependentBeans = dependentBeans;
        if (emptyParentDependents > 0) {
            emptyParentDependents--;
            dependentBeansToDestroyAfterResolution = null;
            dependentFactory = null;
        } else if (parentDependentsStack != null && !parentDependentsStack.isEmpty()) {
            ParentDependents parentDependents = parentDependentsStack.pop();
            dependentBeansToDestroyAfterResolution = parentDependents.beansToDestroyAfterResolution();
            dependentFactory = parentDependents.factory();
            emptyParentDependents = parentDependents.emptyBelow();
        }
    }

    @Override
    public final BeanContext getContext() {
        return context;
    }

    @Override
    @Nullable
    public final BeanDefinition getRootDefinition() {
        return rootDefinition;
    }

    @Override
    public final Path getPath() {
        return path;
    }

    @Override
    public final Object setAttribute(CharSequence key, @Nullable Object value) {
        return getAttributesOrCreate().put(key, value);
    }

    /**
     * @param key The key
     * @return The attribute value
     */
    @Override
    @Nullable
    public final Object getAttribute(CharSequence key) {
        if (attributes == null) {
            return null;
        }
        return attributes.get(key);
    }

    @Override
    @Nullable
    public final Object removeAttribute(CharSequence key) {
        if (attributes != null && key != null) {
            return attributes.remove(key);
        }
        return null;
    }

    @Override
    @Nullable
    public Map<CharSequence, Object> getAttributes() {
        return attributes;
    }

    @Override
    public void setAttributes(@Nullable Map<CharSequence, Object> attributes) {
        this.attributes = attributes;
    }

    @Nullable
    @Override
    public Qualifier<?> getCurrentQualifier() {
        return qualifier;
    }

    @Override
    public void setCurrentQualifier(@Nullable Qualifier<?> qualifier) {
        this.qualifier = qualifier;
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext) {
        if (attributes == null) {
            return Optional.empty();
        }
        Object value = attributes.get(name);
        if (value != null && conversionContext.getArgument().getType().isInstance(value)) {
            return Optional.of((T) value);
        }
        return Optional.empty();
    }

    @Override
    public <T> Optional<T> get(CharSequence name, Class<T> requiredType) {
        if (attributes == null) {
            return Optional.empty();
        }
        Object value = attributes.get(name);
        if (requiredType.isInstance(value)) {
            return Optional.of((T) value);
        }
        return Optional.empty();
    }

    private Map<CharSequence, Object> getAttributesOrCreate() {
        if (attributes == null) {
            attributes = new LinkedHashMap<>(2);
        }
        return attributes;
    }

    public final <T> Collection<BeanDefinition<T>> findBeanDefinitions(Argument<T> argument, @Nullable BeanDefinition<?> bd) {
        return context.findBeanCandidates(this, argument, bd);
    }

    public final <T> BeanRegistration<T> getBeanRegistration(Argument<T> argument, @Nullable Qualifier<T> qualifier) {
        return context.getBeanRegistration(this, argument, qualifier);
    }

    @Override
    public <T> T getProxyTargetBean(BeanDefinition<T> definition, Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return context.getProxyTargetBean(this, definition, beanType, qualifier);
    }

    @Override
    public <I> Collection<BeanRegistration<I>> getInterceptorRegistrations(Argument<I> interceptorType, @Nullable Qualifier<I> binding) {
        return context.getInterceptorRegistrations(this, interceptorType, binding);
    }

    /**
     * Finds the interceptor of the given definition created for the bean this context resolves for, among its
     * dependents.
     *
     * @param definition The definition of the interceptor
     * @param <I>        The interceptor type
     * @return The registration, or {@code null} when none was created for the bean
     */
    @Nullable
    <I> BeanRegistration<I> findInterceptor(BeanDefinition<I> definition) {
        return findInterceptor(getDependentBeans(), definition);
    }

    /**
     * Finds the interceptor of the given definition among dependents, one created to intercept the bean they depend
     * on rather than injected into it.
     *
     * @param dependents The dependents, or {@code null}
     * @param definition The definition of the interceptor
     * @param <I>        The interceptor type
     * @return The registration, or {@code null}
     */
    @SuppressWarnings("unchecked")
    @Nullable
    static <I> BeanRegistration<I> findInterceptor(@Nullable List<BeanRegistration<?>> dependents, BeanDefinition<I> definition) {
        if (dependents != null) {
            for (BeanRegistration<?> dependent : dependents) {
                if (dependent instanceof BeanDisposingRegistration<?> registration
                    && registration.isCreatedAsInterceptor()
                    && registration.beanDefinition.equals(definition)) {
                    return (BeanRegistration<I>) registration;
                }
            }
        }
        return null;
    }

    @Override
    public <T> BeanRegistration<T> getProxyTargetBeanRegistration(BeanDefinition<T> definition, Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return context.getProxyTargetBeanRegistration(this, definition, beanType, qualifier);
    }

    /**
     * Class that represents a default path.
     */
    @SuppressWarnings("java:S2160") // a path equals another path with the same segments, whatever is traced
    class DefaultPath extends ArrayDeque<Segment<?, ?>> implements Path {

        public static final String RIGHT_ARROW = "\\---> ";
        public static final String RIGHT_ARROW_EMOJI = " ↪️  ";
        private static final String CIRCULAR_ERROR_MSG = "Circular dependency detected";

        /** Whether the segment of the bean the path is started for is being pushed. */
        private boolean creatingRootBean;

        /**
         * The number of segments at the bottom of the path that only locate a lookup: the path of the injection
         * point a provider was built for. They are read as the point the lookup resolves at, but the resolution in
         * progress is not theirs: a bean the lookup creates may depend on a bean of that path again without a cycle,
         * and they do not filter out candidates.
         */
        private int lookupPointSize;

        DefaultPath() {
            super(4);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Deque<?> other) || size() != other.size()) {
                return false;
            }
            Iterator<Segment<?, ?>> it1 = iterator();
            Iterator<?> it2 = other.iterator();
            while (it1.hasNext()) {
                if (!Objects.equals(it1.next(), it2.next())) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            int hash = 1;
            for (Segment<?, ?> segment : this) {
                hash = 31 * hash + (segment == null ? 0 : segment.hashCode());
            }
            return hash;
        }

        /**
         * Marks the segments of this path as only locating the lookups made with it.
         */
        void markLookupPoint() {
            lookupPointSize = size();
        }

        /**
         * @return The segment the resolution in progress is at, or {@code null} when the path holds only the segments
         * of a lookup point
         */
        @Nullable Segment<?, ?> peekResolution() {
            return size() > lookupPointSize ? peek() : null;
        }

        /**
         * Whether the resolution in progress already passed the segment, ignoring the segments of a lookup point.
         *
         * @param segment The segment
         * @return Whether it is on the path of the resolution in progress
         */
        private boolean resolves(Segment<?, ?> segment) {
            int resolutionSize = size() - lookupPointSize;
            if (resolutionSize <= 0) {
                return false;
            }
            if (lookupPointSize == 0) {
                return contains(segment);
            }
            Iterator<Segment<?, ?>> i = iterator();
            for (int n = 0; n < resolutionSize && i.hasNext(); n++) {
                if (i.next().equals(segment)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void clear() {
            super.clear();
            lookupPointSize = 0;
        }

        /**
         * A snapshot of the path, in its own order, for rendering a message.
         *
         * <p>Rendering reads the path several times -- iterating it, and asking for its
         * size and for the index of an element -- so it must not read the live list. A
         * segment's own {@code toString} can resolve something that pushes onto the path
         * part way through, and iteration then fails with a
         * {@link java.util.ConcurrentModificationException} thrown from inside the
         * constructor of the exception being reported, which replaces a
         * {@code Circular dependency detected} message and its path with an unrelated
         * error naming neither. Reporting a failure must not be able to fail.
         *
         * <p>This addresses modification by the rendering thread, which is the case a
         * resolution context has: the path belongs to one thread's resolution. It is not a
         * guard against another thread mutating the path concurrently, and cannot be --
         * {@link java.util.LinkedList#toArray()} walks its nodes without checking
         * {@code modCount}, so the copy itself would be unsafe.
         *
         * <p>The order is the list's own, not the descending order the renderers walk in,
         * so that an index into it means what it meant before: {@code lastIndexOf} is used
         * to locate the start of the cycle and a reversed copy would mirror the answer.
         *
         * @return The segments, head first
         */
        private List<Segment<?, ?>> messageSnapshot() {
            return new ArrayList<>(this);
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            List<Segment<?, ?>> segments = messageSnapshot();
            Collections.reverse(segments);
            Iterator<Segment<?, ?>> i = segments.iterator();
            String ls = CachedEnvironment.getProperty("line.separator");
            StringBuilder pathString = new StringBuilder().append(ls);

            String spaces = "";
            while (i.hasNext()) {
                pathString.append(i.next());
                if (i.hasNext()) {
                    pathString
                        .append(ls)
                        .append(spaces)
                        .append(ansiSupported ? RIGHT_ARROW_EMOJI : RIGHT_ARROW);
                    spaces += "      ";
                }
            }
            return pathString.toString();
        }

        @Override
        public String toString() {
            return toConsoleString(false);
        }

        @Override
        public String toCircularString() {
            return toConsoleCircularString(false);
        }

        @SuppressWarnings("MagicNumber")
        @Override
        public String toConsoleCircularString(boolean ansiSupported) {
            // One snapshot for the whole render: the size, the cycle index and the
            // iteration all have to agree with each other, and with the live path they
            // need not.
            List<Segment<?, ?>> segments = messageSnapshot();
            if (segments.isEmpty()) {
                return "";
            }
            int size = segments.size();
            // `lastIndexOf` against the list's own order, as before; the head is what
            // `iterator().next()` used to return.
            int cycleIndex = segments.lastIndexOf(segments.get(0));
            if (cycleIndex > 0) {
                cycleIndex = size - cycleIndex;
            } else {
                cycleIndex = 0;
            }

            List<Segment<?, ?>> descending = new ArrayList<>(segments);
            Collections.reverse(descending);
            Iterator<Segment<?, ?>> i = descending.iterator();
            StringBuilder pathString = new StringBuilder();
            String ls = CachedEnvironment.getProperty("line.separator");

            String spaces = "";
            int index = 0;
            // The last element ends the cycle and is repeated in the path, so we skip it
            // and point to an already present element instead
            while (i.hasNext() && index < size - 1) {
                String segmentString = i.next().toString();
                if (index == cycleIndex) {
                    pathString.append(ls).append(spaces).append("^").append("  ")
                        .append(ansiSupported ? RIGHT_ARROW_EMOJI : RIGHT_ARROW);
                    spaces = spaces + "|  ";
                } else if (index != 0) {
                    pathString
                        .append(ls)
                        .append(spaces)
                        .append(ansiSupported ? RIGHT_ARROW_EMOJI : RIGHT_ARROW);
                }
                pathString.append(segmentString);
                spaces = spaces + "      ";
                ++index;
            }

            int cyclePointerIndex = spaces.indexOf("|");
            if (cyclePointerIndex < 0) {
                return toString();
            }
            String dashes = String.join("", Collections.nCopies(spaces.length() - cyclePointerIndex - 1, "-"));
            pathString
                .append(ls).append(spaces).append("|")
                .append(ls).append(spaces, 0, cyclePointerIndex)
                .append("+").append(dashes).append("+");

            return pathString.toString();
        }

        @Override
        public Optional<Segment<?, ?>> currentSegment() {
            return Optional.ofNullable(peek());
        }

        @Override
        public Path pushConstructorResolve(BeanDefinition declaringType, Argument argument) {
            ConstructorInjectionPoint<?> constructor = declaringType.getConstructor();
            if (constructor instanceof MethodInjectionPoint<?, ?> methodInjectionPoint) {
                return pushConstructorResolve(declaringType, methodInjectionPoint.getName(), argument, constructor.getArguments());
            }
            return pushConstructorResolve(declaringType, CONSTRUCTOR_METHOD_NAME, argument, constructor.getArguments());
        }

        @Override
        public Path pushConstructorResolve(BeanDefinition declaringType, String methodName, Argument argument, Argument[] arguments) {
            try {
                if (CONSTRUCTOR_METHOD_NAME.equals(methodName)) {
                    ConstructorSegment constructorSegment = new ConstructorArgumentSegment(declaringType, (Qualifier<Object>) getCurrentQualifier(), methodName, argument, arguments);
                    detectCircularDependency(declaringType, argument, constructorSegment);
                } else {
                    // a parameter of the method that constructs the bean: a factory method or a @Creator method
                    MethodArgumentSegment methodSegment = new MethodArgumentSegment(declaringType, (Qualifier<Object>) getCurrentQualifier(), methodName, argument, arguments, null, true);
                    if (resolves(methodSegment)) {
                        push(methodSegment);
                        throw new CircularDependencyException(AbstractBeanResolutionContext.this, argument, CIRCULAR_ERROR_MSG);
                    } else {
                        push(methodSegment);
                    }
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();
            return this;
        }

        @Override
        public Path pushBeanCreate(BeanDefinition<?> declaringType, Argument<?> beanType) {
            // the segment of the bean itself is not an injection point: tracers see the creation of the bean instead
            creatingRootBean = true;
            try {
                pushConstructorResolve(declaringType, beanType);
            } finally {
                creatingRootBean = false;
            }
            rootBeanSegment = peek();
            return this;
        }

        /**
         * @param segment A segment of this path
         * @return The segment as an injection point to trace, or null if it is not one
         */
        private BeanResolutionTracer.@Nullable Injection tracedInjection(@Nullable Segment<?, ?> segment) {
            if (creatingRootBean || segment == rootBeanSegment) {
                return null;
            }
            // the factory lookup a dependency graph records is not an injection point
            return segment instanceof BeanResolutionTracer.Injection injection ? injection : null;
        }

        /**
         * @return The injection points of this path to trace, from the outermost to the innermost
         */
        private List<BeanResolutionTracer.Injection> tracedInjections() {
            List<BeanResolutionTracer.Injection> injections = new ArrayList<>(size());
            Iterator<Segment<?, ?>> segments = descendingIterator();
            while (segments.hasNext()) {
                BeanResolutionTracer.Injection injection = tracedInjection(segments.next());
                if (injection != null) {
                    injections.add(injection);
                }
            }
            return Collections.unmodifiableList(injections);
        }

        @SuppressWarnings("java:S1181") // the injection must end for the tracers whatever failed
        private void traceResolution() {
            if (tracer != null) {
                BeanResolutionTracer.Injection injection = tracedInjection(peek());
                if (injection != null) {
                    try {
                        tracer.traceInjectBean(traced(), injection);
                    } catch (RuntimeException | Error tracerFailure) {
                        // the caller never gets the path to close: the injection ends here
                        try {
                            tracer.traceInjectComplete(traced(), injection);
                        } catch (RuntimeException | Error secondary) {
                            if (secondary != tracerFailure) {
                                tracerFailure.addSuppressed(secondary);
                            }
                        }
                        pop();
                        throw tracerFailure;
                    }
                }
            }
        }

        /**
         * Traces an injection point that was pushed and rejected at once, for which the path is not closed.
         */
        private void traceRejectedResolution() {
            if (tracer != null) {
                BeanResolutionTracer.Injection injection = tracedInjection(peek());
                if (injection != null) {
                    tracer.traceInjectBean(traced(), injection);
                    tracer.traceInjectComplete(traced(), injection);
                }
            }
        }

        @Override
        public Path pushMethodArgumentResolve(BeanDefinition declaringType, MethodInjectionPoint methodInjectionPoint, Argument argument) {
            try {
                MethodSegment<?, ?> methodSegment = new MethodArgumentSegment(declaringType, (Qualifier<Object>) getCurrentQualifier(), methodInjectionPoint.getName(), argument,
                    methodInjectionPoint.getArguments(), (CallableInjectionPoint<Object>) methodInjectionPoint);
                if (resolves(methodSegment)) {
                    push(methodSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, methodInjectionPoint, argument, CIRCULAR_ERROR_MSG);
                } else {
                    push(methodSegment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();

            return this;
        }

        @Override
        public Path pushMethodArgumentResolve(BeanDefinition declaringType, String methodName, Argument argument, Argument[] arguments) {
            try {
                MethodSegment<?, ?> methodSegment = new MethodArgumentSegment(declaringType, (Qualifier<Object>) getCurrentQualifier(), methodName, argument, arguments, null);
                if (resolves(methodSegment)) {
                    push(methodSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, declaringType, methodName, argument, CIRCULAR_ERROR_MSG);
                } else {
                    push(methodSegment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();

            return this;
        }

        @Override
        public Path pushEventListenerResolve(BeanDefinition<?> declaringType, Argument<?> eventType) {
            try {
                EventListenerSegment<?, ?> segment = new EventListenerSegment<>(
                    declaringType,
                    eventType
                );
                if (resolves(segment)) {
                    push(segment);
                    throw new CircularDependencyException(
                        AbstractBeanResolutionContext.this,
                        eventType,
                        CIRCULAR_ERROR_MSG
                    );
                } else {
                    push(segment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();

            return this;
        }

        @Override
        public Path pushFieldResolve(BeanDefinition declaringType, FieldInjectionPoint fieldInjectionPoint) {
            try {
                FieldSegment<?, ?> fieldSegment = new FieldSegment<>(declaringType, getCurrentQualifier(), fieldInjectionPoint.asArgument());
                if (resolves(fieldSegment)) {
                    push(fieldSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, fieldInjectionPoint, CIRCULAR_ERROR_MSG);
                } else {
                    push(fieldSegment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();
            return this;
        }

        @Override
        public Path pushFieldResolve(BeanDefinition declaringType, Argument fieldAsArgument) {
            try {
                FieldSegment<?, ?> fieldSegment = new FieldSegment<>(declaringType, getCurrentQualifier(), fieldAsArgument);
                if (resolves(fieldSegment)) {
                    push(fieldSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, declaringType, fieldAsArgument.getName(), CIRCULAR_ERROR_MSG);
                } else {
                    push(fieldSegment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();
            return this;
        }

        @Override
        public Path pushAnnotationResolve(BeanDefinition beanDefinition, Argument annotationMemberBeanAsArgument) {
            try {
                AnnotationSegment annotationSegment = new AnnotationSegment(beanDefinition, getCurrentQualifier(), annotationMemberBeanAsArgument);
                if (resolves(annotationSegment)) {
                    push(annotationSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, beanDefinition, annotationMemberBeanAsArgument.getName(), CIRCULAR_ERROR_MSG);
                } else {
                    push(annotationSegment);
                }
            } catch (CircularDependencyException e) {
                traceRejectedResolution();
                throw e;
            }
            traceResolution();
            return this;
        }

        private void detectCircularDependency(BeanDefinition declaringType, Argument argument, Segment constructorSegment) {
            if (resolves(constructorSegment)) {
                Segment last = peek();
                if (last != null) {

                    BeanDefinition declaringBean = last.getDeclaringType();
                    // if the currently injected segment is a constructor argument and the type to be constructed is the
                    // same as the candidate, then filter out the candidate to avoid a circular injection problem
                    if (!declaringBean.equals(declaringType)) {
                        if (declaringType instanceof ProxyBeanDefinition<?> proxyBeanDefinition) {
                            // take into account proxies
                            if (!proxyBeanDefinition.getTargetDefinitionType().equals(declaringBean.getClass())) {
                                push(constructorSegment);
                                throw new CircularDependencyException(AbstractBeanResolutionContext.this, argument, CIRCULAR_ERROR_MSG);
                            } else {
                                push(constructorSegment);
                            }
                        } else if (declaringBean instanceof ProxyBeanDefinition<?> proxyBeanDefinition) {
                            // take into account proxies
                            if (!proxyBeanDefinition.getTargetDefinitionType().equals(declaringType.getClass())) {
                                push(constructorSegment);
                                throw new CircularDependencyException(AbstractBeanResolutionContext.this, argument, CIRCULAR_ERROR_MSG);
                            } else {
                                push(constructorSegment);
                            }
                        } else {
                            push(constructorSegment);
                            throw new CircularDependencyException(AbstractBeanResolutionContext.this, argument, CIRCULAR_ERROR_MSG);
                        }
                    } else {
                        push(constructorSegment);
                    }
                } else {
                    push(constructorSegment);
                    throw new CircularDependencyException(AbstractBeanResolutionContext.this, argument, CIRCULAR_ERROR_MSG);
                }
            } else {
                push(constructorSegment);
            }
        }

        @Override
        public void close() {
            try {
                if (tracer != null) {
                    BeanResolutionTracer.Injection injection = tracedInjection(peek());
                    if (injection != null) {
                        tracer.traceInjectComplete(traced(), injection);
                    }
                }
            } finally {
                // a failing tracer must not leave the injection point on the path
                Path.super.close();
            }
        }
    }

    /**
     * A segment that represents a method argument.
     */
    public static final class ConstructorArgumentSegment extends ConstructorSegment implements ArgumentInjectionPoint<Object, Object> {
        public ConstructorArgumentSegment(BeanDefinition<Object> declaringType, @Nullable Qualifier<Object> qualifier, String methodName, Argument<Object> argument, Argument<Object>[] arguments) {
            super(declaringType, qualifier, methodName, argument, arguments);
        }

        @Override
        public BeanDefinition<Object> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        @Nullable
        public Qualifier<Object> getDeclaringBeanQualifier() {
            return getDeclaringTypeQualifier();
        }

    }

    /**
     * A segment that represents a constructor.
     */
    @SuppressWarnings("java:S2160") // segments are equal by declaring type, qualifier, name and argument, which detects circular dependencies
    public static class ConstructorSegment extends AbstractSegment<Object, Object> implements ArgumentInjectionPoint<Object, Object>, BeanResolutionTracer.Injection {

        private static final String ANN_ADAPTER = "io.micronaut.aop.Adapter";
        private final String methodName;
        private final Argument<Object>[] arguments;

        /**
         * @param declaringBeanDefinition The declaring class
         * @param qualifier               The qualifier
         * @param methodName              The methodName
         * @param argument                The argument
         * @param arguments               The arguments
         */
        ConstructorSegment(BeanDefinition<Object> declaringBeanDefinition, @Nullable Qualifier<Object> qualifier, String methodName, Argument<Object> argument, Argument<Object>[] arguments) {
            super(declaringBeanDefinition, qualifier, declaringBeanDefinition.getBeanType().getName(), argument);
            this.methodName = methodName;
            this.arguments = arguments;
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            return BeanResolutionTracer.Injection.Kind.CONSTRUCTOR;
        }

        @Override
        public String getMemberName() {
            return methodName;
        }

        @Override
        public String toString() {
            return toConsoleString(false);
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            StringBuilder baseString;
            BeanDefinition<Object> declaringType = getDeclaringType();
            TypeInformation<Object> typeInformation = declaringType.getTypeInformation();
            if (declaringType.hasDeclaredStereotype(ANN_ADAPTER)) {
                ExecutableMethod<Object, ?> method = declaringType.getExecutableMethods().iterator().next();
                // Not great, but to produce accurate debug output we have to reach into AOP internals
                Class<?> beanType = method.classValue(ANN_ADAPTER, "adaptedBean").orElse(declaringType.getBeanType());
                String beanMethod = method.stringValue(ANN_ADAPTER, "adaptedMethod").orElse("unknown");
                baseString = new StringBuilder(TypeFormat.getBeanTypeString(
                    ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED,
                    beanType,
                    declaringType.asArgument().getTypeVariables(),
                    declaringType.getAnnotationMetadata()
                )).append(MEMBER_SEPARATOR);
                baseString.append(beanMethod);
            } else if (CONSTRUCTOR_METHOD_NAME.equals(methodName)) {
                baseString = new StringBuilder(
                    ansiSupported ? AnsiColour.magentaBold("new ") : "new "
                );
                baseString.append(typeInformation.getBeanTypeString(
                    ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED
                ));
            } else {
                baseString = new StringBuilder(typeInformation.getBeanTypeString(
                    ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED
                )).append(MEMBER_SEPARATOR);
                baseString.append(methodName);
            }
            outputArguments(baseString, arguments, ansiSupported);
            return baseString.toString();
        }

        @Override
        public InjectionPoint<Object> getInjectionPoint() {
            return this;
        }

        @Override
        public CallableInjectionPoint<Object> getOuterInjectionPoint() {
            return getDeclaringType().getConstructor();
        }

        @Override
        public BeanDefinition<Object> getDeclaringBean() {
            return ConstructorSegment.this.getDeclaringType();
        }

        @Override
        @Nullable
        public Qualifier<Object> getDeclaringBeanQualifier() {
            return ConstructorSegment.this.getDeclaringTypeQualifier();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return getArgument().getAnnotationMetadata();
        }

    }

    /**
     * A segment that represents a method argument. Its {@link #getOuterInjectionPoint()} is
     * the method the argument belongs to: for an injected method that is the bean's
     * {@link MethodInjectionPoint}, and for a factory method argument it is the bean's
     * {@link ConstructorInjectionPoint}, as for a constructor argument.
     */
    public static final class MethodArgumentSegment extends MethodSegment<Object, Object> implements ArgumentInjectionPoint<Object, Object> {
        /** Whether the method constructs the bean, which a factory method or a static @Creator method does. */
        private final boolean construction;
        @Nullable
        private CallableInjectionPoint<Object> outer;

        /**
         * @param declaringType The declaring type
         * @param qualifier     The qualifier
         * @param methodName    The method name
         * @param argument      The argument
         * @param arguments     The arguments
         * @param outer         The method the argument belongs to, or {@code null} to find it
         *                      among the declaring type's methods on demand
         */
        public MethodArgumentSegment(BeanDefinition<Object> declaringType,
                                     @Nullable Qualifier<Object> qualifier,
                                     String methodName,
                                     Argument<Object> argument,
                                     Argument<Object>[] arguments,
                                     @Nullable CallableInjectionPoint<Object> outer) {
            this(declaringType, qualifier, methodName, argument, arguments, outer, false);
        }

        MethodArgumentSegment(BeanDefinition<Object> declaringType,
                              @Nullable Qualifier<Object> qualifier,
                              String methodName,
                              Argument<Object> argument,
                              Argument<Object>[] arguments,
                              @Nullable CallableInjectionPoint<Object> outer,
                              boolean construction) {
            super(declaringType, qualifier, methodName, argument, arguments);
            this.outer = outer;
            this.construction = construction;
        }

        /**
         * The method this argument belongs to. When the segment was pushed without a
         * {@link MethodInjectionPoint}, the declaring type's factory method and injected
         * methods are searched for the method by name and arguments; when none matches (a
         * setter that is not an injected method, for example) this segment, which is itself
         * the {@link CallableInjectionPoint} of the method, is answered.
         *
         * @return The method the argument belongs to, never {@code null}
         */
        @Override
        public CallableInjectionPoint<Object> getOuterInjectionPoint() {
            CallableInjectionPoint<Object> outer = this.outer;
            if (outer == null) {
                outer = findMethod();
                this.outer = outer;
            }
            return outer;
        }

        private CallableInjectionPoint<Object> findMethod() {
            BeanDefinition<Object> declaringType = getDeclaringType();
            ConstructorInjectionPoint<Object> constructor = declaringType.getConstructor();
            if (isThisMethod(constructor)) {
                // a factory method
                return constructor;
            }
            for (MethodInjectionPoint<Object, ?> methodInjectionPoint : declaringType.getInjectedMethods()) {
                if (isThisMethod(methodInjectionPoint)) {
                    return methodInjectionPoint;
                }
            }
            return this;
        }

        private boolean isThisMethod(@Nullable CallableInjectionPoint<Object> callable) {
            return callable instanceof MethodInjectionPoint<?, ?> method
                && getName().equals(method.getName())
                && Arrays.equals(getArguments(), callable.getArguments());
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            if (!construction) {
                return BeanResolutionTracer.Injection.Kind.METHOD;
            }
            // a factory method is declared by the factory, a static @Creator method by the bean itself
            BeanDefinition<Object> definition = getDeclaringType();
            return definition.getConstructor().getDeclaringBeanType() == definition.getBeanType()
                ? BeanResolutionTracer.Injection.Kind.CONSTRUCTOR : BeanResolutionTracer.Injection.Kind.FACTORY_METHOD;
        }

        @Override
        public String toString() {
            return toConsoleString(false);
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            BeanDefinition<?> declaringBean = getDeclaringBean();
            if (declaringBean.hasAnnotation(Factory.class)) {
                String beanDescription = declaringBean.getBeanDescription(
                    ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED,
                    false
                );

                var baseString = new StringBuilder(beanDescription);
                String methodName = getName();
                if (!CONSTRUCTOR_METHOD_NAME.equals(methodName)) {
                    String memberSeparator = ansiSupported ? AnsiColour.CYAN_BOLD + MEMBER_SEPARATOR + AnsiColour.RESET : MEMBER_SEPARATOR;
                    baseString.append(memberSeparator);
                    baseString.append(methodName);
                }

                outputArguments(baseString, getArguments(), ansiSupported);
                return baseString.toString();
            } else {
                return super.toConsoleString(ansiSupported);
            }
        }
    }

    /**
     * Represents a segment that is an event listener.
     *
     * @param <B> The bean type
     * @param <T> The event type
     */
    public static class EventListenerSegment<B, T> extends AbstractSegment<B, T> implements CallableInjectionPoint<B>, BeanResolutionTracer.Injection {
        /**
         * @param declaringClass The declaring class
         * @param eventType      The argument
         */
        EventListenerSegment(
            BeanDefinition<B> declaringClass,
            Argument<T> eventType) {
            super(declaringClass, null, eventType.getName(), eventType);
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            return BeanResolutionTracer.Injection.Kind.EVENT_LISTENER;
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            if (ansiSupported) {
                String event = getArgument().getTypeString(TypeFormat.ANSI_SIMPLE);
                return event + " ➡️  " +
                    getDeclaringBean().getBeanDescription(TypeFormat.ANSI_SHORTENED);
            } else {
                String event = getArgument().getTypeString(TypeFormat.SIMPLE);
                return event + " -> " +
                    getDeclaringBean().getBeanDescription(TypeFormat.SHORTENED);
            }
        }

        @Override
        public InjectionPoint<B> getInjectionPoint() {
            return this;
        }

        @Override
        public Argument<?>[] getArguments() {
            return new Argument[]{getArgument()};
        }

        @Override
        public BeanDefinition<B> getDeclaringBean() {
            return getDeclaringType();
        }
    }

    /**
     * A segment that represents a method.
     */
    @SuppressWarnings("java:S2160") // segments are equal by declaring type, qualifier, name and argument, which detects circular dependencies
    public static class MethodSegment<B, T> extends AbstractSegment<B, T> implements CallableInjectionPoint<B>, BeanResolutionTracer.Injection {

        private final Argument<Object>[] arguments;

        /**
         * @param declaringType The declaring type
         * @param qualifier     The qualifier
         * @param methodName    The method name
         * @param argument      The argument
         * @param arguments     The arguments
         */
        MethodSegment(BeanDefinition<B> declaringType, @Nullable Qualifier<B> qualifier, String methodName, Argument<T> argument, Argument<Object>[] arguments) {
            super(declaringType, qualifier, methodName, argument);
            this.arguments = arguments;
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            return BeanResolutionTracer.Injection.Kind.METHOD;
        }

        @Override
        public String toString() {
            return toConsoleString(false);
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            StringBuilder baseString = new StringBuilder(
                getDeclaringType().getTypeInformation().getBeanTypeString(
                    ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED
                )
            );
            String memberSeparator = ansiSupported ? AnsiColour.CYAN_BOLD + MEMBER_SEPARATOR + AnsiColour.RESET : MEMBER_SEPARATOR;
            baseString.append(memberSeparator);
            baseString.append(getName());
            outputArguments(baseString, arguments, ansiSupported);
            return baseString.toString();
        }

        @Override
        public InjectionPoint<B> getInjectionPoint() {
            return this;
        }

        @Override
        public BeanDefinition<B> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        public Argument<?>[] getArguments() {
            return arguments;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return getArgument().getAnnotationMetadata();
        }

        @Override
        @Nullable
        public Qualifier<B> getDeclaringBeanQualifier() {
            return getDeclaringTypeQualifier();
        }
    }

    /**
     * A segment that represents a field. It is a {@link FieldInjectionPoint}, so the kind of
     * injection can be told from the public injection point hierarchy alone; as a field has
     * no enclosing constructor or method its {@link #getOuterInjectionPoint()} is {@code null}.
     *
     * @param <B> The declaring bean type
     * @param <T> The field type
     */
    public static final class FieldSegment<B, T> extends AbstractSegment<B, T> implements FieldInjectionPoint<B, T>, ArgumentInjectionPoint<B, T>, BeanResolutionTracer.Injection {

        /**
         * @param declaringClass The declaring class
         * @param qualifier      The qualifier
         * @param argument       The argument
         */
        FieldSegment(BeanDefinition<B> declaringClass, @Nullable Qualifier<B> qualifier, Argument<T> argument) {
            super(declaringClass, qualifier, argument.getName(), argument);
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            return BeanResolutionTracer.Injection.Kind.FIELD;
        }

        @Override
        public String toString() {
            return toConsoleString(false);
        }

        @Override
        public String toConsoleString(boolean ansiSupported) {
            String beanDescription = getDeclaringType().getBeanDescription(
                ansiSupported ? TypeFormat.ANSI_SHORTENED : TypeFormat.SHORTENED,
                false
            );
            StringBuilder baseString = new StringBuilder(beanDescription);
            String memberSeparator = ansiSupported ? AnsiColour.CYAN_BOLD + MEMBER_SEPARATOR + AnsiColour.RESET : MEMBER_SEPARATOR;
            baseString.append(memberSeparator);
            baseString.append(getName());

            return baseString.toString();
        }

        @Override
        public InjectionPoint<B> getInjectionPoint() {
            return this;
        }

        @Override
        public BeanDefinition<B> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        @Nullable
        public CallableInjectionPoint<B> getOuterInjectionPoint() {
            // a field is not an argument of a constructor or method
            return null;
        }

        @Override
        public Class<T> getType() {
            return getArgument().getType();
        }

        @Override
        public Field getField() {
            return ReflectionUtils.getRequiredField(getDeclaringType().getBeanType(), getName());
        }

        @Override
        public Argument<T> asArgument() {
            return getArgument();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return getArgument().getAnnotationMetadata();
        }

        @Override
        @Nullable
        public Qualifier<B> getDeclaringBeanQualifier() {
            return getDeclaringTypeQualifier();
        }
    }

    /**
     * A segment that represents annotation.
     *
     * @since 3.3.0
     */
    public static final class AnnotationSegment<B> extends AbstractSegment<B, B> implements InjectionPoint<B>, BeanResolutionTracer.Injection {

        /**
         * @param beanDefinition The bean definition
         * @param qualifier      The qualifier
         * @param argument       The argument
         */
        AnnotationSegment(BeanDefinition<B> beanDefinition, @Nullable Qualifier<B> qualifier, Argument<B> argument) {
            super(beanDefinition, qualifier, argument.getName(), argument);
        }

        @Override
        public BeanResolutionTracer.Injection.Kind getKind() {
            return BeanResolutionTracer.Injection.Kind.ANNOTATION;
        }

        @Override
        public String toString() {
            return getName();
        }

        @Override
        public InjectionPoint<B> getInjectionPoint() {
            return this;
        }

        @Override
        public BeanDefinition<B> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return getArgument().getAnnotationMetadata();
        }

        @Override
        @Nullable
        public Qualifier<B> getDeclaringBeanQualifier() {
            return getDeclaringTypeQualifier();
        }
    }

    /**
     * The lookup of the factory a produced bean is created from, which the dependency graph records as a constructor
     * dependency of the produced bean. Pushed only while the graph is recorded, and never checked for circularity:
     * the factory's own construction is.
     */
    static final class FactorySegment extends AbstractSegment<Object, Object> implements InjectionPoint<Object> {

        /**
         * @param producedDefinition The definition of the produced bean
         * @param qualifier          The qualifier the produced bean is resolved under
         * @param factoryType        The factory type
         */
        @SuppressWarnings("unchecked")
        FactorySegment(BeanDefinition<?> producedDefinition, @Nullable Qualifier<?> qualifier, Class<?> factoryType) {
            super((BeanDefinition<Object>) producedDefinition, (Qualifier<Object>) qualifier, "factory", (Argument<Object>) Argument.of(factoryType, "factory"));
        }

        @Override
        public String toString() {
            return getTypeName(getDeclaringType().getBeanType()) + " from factory " + getTypeName(getArgument().getType());
        }

        @Override
        public InjectionPoint<Object> getInjectionPoint() {
            return this;
        }

        @Override
        public BeanDefinition<Object> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return AnnotationMetadata.EMPTY_METADATA;
        }

        @Override
        @Nullable
        public Qualifier<Object> getDeclaringBeanQualifier() {
            return getDeclaringTypeQualifier();
        }
    }

    /**
     * Abstract class for a Segment.
     */
    protected abstract static class AbstractSegment<B, T> implements Segment<B, T>, Named {

        /** Marks that the injection point declares no qualifier. */
        private static final Object NO_QUALIFIER = new Object();

        /**
         * The separator between a type and its member when printing to user.
         */
        protected static final String MEMBER_SEPARATOR = "#";

        private final BeanDefinition<B> declaringComponent;
        @Nullable
        private final Qualifier<B> qualifier;
        private final String name;
        private final Argument<T> argument;
        /** The qualifier the injection point declares, or {@link #NO_QUALIFIER}, resolved when asked for. */
        @Nullable
        private Object declaredQualifier;

        /**
         * @param declaringClass The declaring class
         * @param qualifier      The qualifier
         * @param name           The name
         * @param argument       The argument
         */
        AbstractSegment(BeanDefinition<B> declaringClass, @Nullable Qualifier<B> qualifier, String name, Argument<T> argument) {
            this.declaringComponent = declaringClass;
            this.qualifier = qualifier;
            this.name = name;
            this.argument = argument;
        }

        /**
         * A common method for retrieving a name for type. The default behavior is to use the shortened type name.
         *
         * @param type The type
         * @return The name to be shown to user
         */
        protected String getTypeName(Class<?> type) {
            if (InterceptedBean.class.isAssignableFrom(type)) {
                Class<?>[] interfaces = type.getInterfaces();
                Set<String> interfaceNames = Arrays.stream(interfaces)
                    .map(Class::getName)
                    .collect(Collectors.toSet());
                if (type.isInterface() && interfaceNames.contains("io.micronaut.aop.Introduced")) {
                    return NameUtils.getShortenedName(
                        interfaces[0].getTypeName()
                    );
                } else {
                    return NameUtils.getShortenedName(
                        type.getSuperclass().getTypeName()
                    );
                }
            } else {
                return NameUtils.getShortenedName(type.getTypeName());
            }
        }

        @Override
        public String getName() {
            return name;
        }

        /**
         * @return The name of the member that declares the injection point
         */
        public String getMemberName() {
            return getName();
        }

        /**
         * @return The qualifier the injection point declares, or {@code null} for none, resolved once when asked for
         */
        public @Nullable Qualifier<?> getQualifier() {
            Object resolved = declaredQualifier;
            if (resolved == null) {
                Qualifier<?> qualifier = Qualifiers.forArgument(argument);
                resolved = qualifier == null ? NO_QUALIFIER : qualifier;
                // a race only resolves the same qualifier twice
                declaredQualifier = resolved;
            }
            return resolved == NO_QUALIFIER ? null : (Qualifier<?>) resolved;
        }

        @Override
        public BeanDefinition<B> getDeclaringType() {
            return declaringComponent;
        }

        /**
         * @return The bean that declares the injection point
         */
        public BeanDefinition<B> getDeclaringBean() {
            return getDeclaringType();
        }

        @Override
        @Nullable
        public Qualifier<B> getDeclaringTypeQualifier() {
            return qualifier == null ? declaringComponent.getDeclaredQualifier() : qualifier;
        }

        @Override
        public Argument<T> getArgument() {
            return argument;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }

            AbstractSegment that = (AbstractSegment) o;

            return declaringComponent.equals(that.declaringComponent)
                && Objects.equals(getDeclaringTypeQualifier(), that.getDeclaringTypeQualifier())
                && name.equals(that.name)
                && argument.equals(that.argument)
                && Objects.equals(argument.getAnnotationMetadata().getAnnotationNames(), that.argument.getAnnotationMetadata().getAnnotationNames());
        }

        @Override
        public int hashCode() {
            return Objects.hash(declaringComponent, getDeclaringTypeQualifier(), name, argument, argument.getAnnotationMetadata().getAnnotationNames());
        }

        /**
         * @param baseString    The base string
         * @param arguments     The arguments
         * @param ansiSupported Whether ANSI colour is supported
         */
        void outputArguments(StringBuilder baseString, Argument[] arguments, boolean ansiSupported) {
            baseString.append(ansiSupported ? AnsiColour.brightCyan("(") : "(");
            for (int i = 0; i < arguments.length; i++) {
                Argument<?> argument = arguments[i];
                boolean isInjectedArgument = argument.equals(getArgument());
                if (isInjectedArgument) {
                    if (ansiSupported) {
                        baseString.append(AnsiColour.BLUE_UNDERLINED);
                    }
                    baseString.append('[');
                }
                String beanTypeString = argument.getBeanTypeString(
                    ansiSupported && !isInjectedArgument ? TypeFormat.ANSI_SIMPLE : TypeFormat.SIMPLE
                );
                baseString.append(beanTypeString)
                    .append(' ')
                    .append(ansiSupported && !isInjectedArgument ? AnsiColour.brightBlue(argument.getName()) : argument.getName());
                if (isInjectedArgument) {
                    baseString.append(']');
                    if (ansiSupported) {
                        baseString.append(AnsiColour.RESET);
                    }
                }

                if (i != arguments.length - 1) {
                    Argument<?> next = arguments[i + 1];
                    if (getDeclaringType().getBeanType().isSynthetic() &&
                        next.getName().startsWith("$")) {
                        // skip synthetic arguments
                        break;
                    }
                    baseString.append(", ");
                }
            }
            baseString.append(ansiSupported ? AnsiColour.brightCyan(")") : ")");

        }
    }

    /**
     * The dependents of a parent bean kept aside by {@link #popDependentBeans()} while a nested bean is created.
     *
     * @param beansToDestroyAfterResolution The dependents to destroy once the parent bean is resolved
     * @param factory                       The factory bean of the parent bean to destroy once it is created
     * @param emptyBelow                    How many frames below this one kept aside nothing
     */
    private record ParentDependents(@Nullable List<BeanRegistration<?>> beansToDestroyAfterResolution,
                                    @Nullable BeanRegistration<?> factory,
                                    int emptyBelow) {
    }
}
