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
package io.micronaut.context;

import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.DependsOn;
import io.micronaut.context.annotation.Executable;
import io.micronaut.context.annotation.Parallel;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.context.beans.BeanDefinitionService;
import io.micronaut.context.beans.DefaultBeanDefinitionService;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.context.condition.Failure;
import io.micronaut.context.env.CachedEnvironment;
import io.micronaut.context.env.ConfigurationPath;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.context.env.PropertyPlaceholderResolver;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.context.event.ApplicationEventPublisherFactory;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanDestroyedEvent;
import io.micronaut.context.event.BeanDestroyedEventListener;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.context.event.BeanPreDestroyEvent;
import io.micronaut.context.event.BeanPreDestroyEventListener;
import io.micronaut.context.event.ShutdownEvent;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.context.exceptions.BeanContextException;
import io.micronaut.context.exceptions.BeanCreationException;
import io.micronaut.context.exceptions.BeanDestructionException;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.context.exceptions.ConstructorAdviceException;
import io.micronaut.context.exceptions.DependencyInjectionException;
import io.micronaut.context.exceptions.DisabledBeanException;
import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.context.exceptions.NonUniqueBeanException;
import io.micronaut.context.processor.BeanDefinitionProcessor;
import io.micronaut.context.processor.ExecutableMethodProcessor;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ResourceKind;
import io.micronaut.context.reload.RetainingBeanContext;
import io.micronaut.context.reload.RetentionCriteria;
import io.micronaut.context.scope.BeanCreationContext;
import io.micronaut.context.watch.ClassChangeWatchRequest;
import io.micronaut.context.watch.ConfigurationChange;
import io.micronaut.context.watch.ConfigurationWatchRequest;
import io.micronaut.context.watch.DefinitionWatchRequest;
import io.micronaut.context.watch.MethodWatchRequest;
import io.micronaut.context.watch.ReloadingConfigurationWatcher;
import io.micronaut.context.watch.ResourceChange;
import io.micronaut.context.watch.ResourceWatchRequest;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.context.scope.CustomScope;
import io.micronaut.context.scope.CustomScopeRegistry;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationMetadataProvider;
import io.micronaut.core.annotation.AnnotationMetadataResolver;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NextMajorVersion;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.io.scan.ClassPathResourceLoader;
import io.micronaut.core.io.service.MicronautMetaServiceLoaderUtils;
import io.micronaut.core.naming.NameResolver;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.naming.Named;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.ReturnType;
import io.micronaut.core.type.UnsafeExecutable;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.core.value.ValueResolver;
import io.micronaut.inject.BeanConfiguration;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.DelegatingBeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.inject.DisposableBeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.InitializingBeanDefinition;
import io.micronaut.inject.InjectableBeanDefinition;
import io.micronaut.inject.InjectionPoint;
import io.micronaut.inject.InstantiatableBeanDefinition;
import io.micronaut.inject.MethodExecutionHandle;
import io.micronaut.inject.ParametrizedInstantiatableBeanDefinition;
import io.micronaut.inject.ProxyBeanDefinition;
import io.micronaut.inject.QualifiedBeanType;
import io.micronaut.inject.ReplacesDefinition;
import io.micronaut.inject.UnsafeExecutionHandle;
import io.micronaut.inject.ValidatedBeanDefinition;
import io.micronaut.inject.provider.AbstractProviderDefinition;
import io.micronaut.inject.proxy.InterceptedBean;
import io.micronaut.inject.proxy.InterceptedBeanProxy;
import io.micronaut.inject.qualifiers.AnyQualifier;
import io.micronaut.inject.qualifiers.FilteringQualifier;
import io.micronaut.inject.qualifiers.Qualified;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.inject.qualifiers.TypeArgumentQualifier;
import io.micronaut.inject.validation.BeanDefinitionValidator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EventListener;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The default context implementations.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
@NextMajorVersion("Remove public in v6")
@SuppressWarnings("MagicNumber")
public sealed class DefaultBeanContext implements ConfigurableBeanContext, RetainingBeanContext, WatchableBeanContext, BeanWatchNotifier permits DefaultApplicationContext {

    protected static final Logger LOG = LoggerFactory.getLogger(DefaultBeanContext.class);
    protected static final Logger LOG_LIFECYCLE = LoggerFactory.getLogger(DefaultBeanContext.class.getPackage().getName() + ".lifecycle");
    private static final String SCOPED_PROXY_ANN = "io.micronaut.runtime.context.scope.ScopedProxy";
    private static final String ARGUMENT_DEFINITION = "definition";
    private static final String ARGUMENT_CHANGE = "change";
    private static final String HELD_CONFIGURATION = "the configuration [";
    private static final String AROUND_TYPE = "io.micronaut.aop.Around";
    private static final String INTRODUCTION_TYPE = "io.micronaut.aop.Introduction";
    private static final String INTERCEPTOR_BEAN_TYPE = "io.micronaut.aop.InterceptorBean";
    /**
     * The maximum number of additional destruction passes performed during {@link #stop()} to destroy
     * singletons created by {@code @PreDestroy} hooks, bounding a hook that always creates a new bean.
     */
    private static final int MAX_SHUTDOWN_PASSES = 10;

    private static final Predicate<BeanDefinition<?>> FILTER_OUT_ANY_PROVIDERS = new Predicate<BeanDefinition<?>>() { // Keep anonymous for hot path
        @Override
        public boolean test(BeanDefinition<?> candidate) {
            return candidate.getDeclaredQualifier() == null || !candidate.getDeclaredQualifier().equals(AnyQualifier.INSTANCE);
        }
    };

    private static final String MSG_COULD_NOT_BE_LOADED = "] could not be loaded: ";
    public static final String MSG_BEAN_DEFINITION = "Bean definition [";

    private static final String PARALLEL_BEAN_DISCOVERY_THREAD = "micronaut-parallel-bean-discovery";

    /**
     * How long {@link #stop()} waits for the parallel bean discovery thread and any in-flight
     * parallel bean initializations before it proceeds to destroy the singletons.
     */
    private static final long PARALLEL_SHUTDOWN_TIMEOUT_MS = 10_000L;

    protected final AtomicBoolean running = new AtomicBoolean(false);
    protected final AtomicBoolean configured = new AtomicBoolean(false);
    protected final AtomicBoolean initializing = new AtomicBoolean(false);
    protected final AtomicBoolean terminating = new AtomicBoolean(false);
    // whether the start failed, which leaves the context initializing, though it never runs
    private volatile boolean startFailed;
    /**
     * Advances when {@link #stop()} starts running its callbacks, the {@link ShutdownEvent} listeners and the
     * destruction callbacks of the beans, and again when the last of them has returned, so it is odd while they run.
     * Until then dependency groups may be created and resolved through, on any thread, and what they create is
     * destroyed before the shutdown completes. Work compares the phase it started in with the one it completes in, so
     * that work which outlived the callbacks is rolled back. Advanced, and read when recording, while holding
     * {@link #shutdownDependents}.
     */
    private final AtomicLong shutdownPhase = new AtomicLong();
    /** What dependency groups created during shutdown, destroyed before it completes. Guarded by itself. */
    private final List<ShutdownDependent> shutdownDependents = new ArrayList<>();
    /**
     * How many singletons were published while the shutdown callbacks run, so that one published after the last
     * destruction pass took its snapshot is destroyed by another pass. Guarded by {@link #shutdownDependents}.
     */
    private long singletonsPublishedDuringShutdown;

    final BeanResolutionTraceMode traceMode;
    final Set<String> tracePatterns;
    /** The tracer of the trace mode, which only traces the beans matching the trace patterns, or null for none. */
    final @Nullable BeanResolutionTracer modeTracer;
    /** The registered and the active discovered tracers, which trace every bean, or null for none. */
    @SuppressWarnings("java:S3077") // only the reference is published, replaced when the context is configured
    volatile @Nullable BeanResolutionTracer customTracer;
    /** The tracer of the trace mode combined with the custom tracer, or null when there is no tracer of the mode. */
    @SuppressWarnings("java:S3077") // only the reference is published, replaced when the context is configured
    volatile @Nullable BeanResolutionTracer combinedTracer;
    final Map<BeanIdentifier, BeanRegistration<?>> singlesInCreation = new ConcurrentHashMap<>(5);
    private final BeanWatchRegistry watches = new BeanWatchRegistry(this);

    protected final SingletonScope singletonScope = new SingletonScope();

    private final BeanContextConfiguration beanContextConfiguration;

    private final Map<String, List<String>> disabledConfigurations = new ConcurrentHashMap<>(5);
    private final Map<String, BeanConfiguration> beanConfigurations = new HashMap<>(10);

    final Map<BeanKey, Boolean> containsBeanCache = new ConcurrentHashMap<>(30);
    private final Map<Class<?>, Boolean> containsBeanByClassCache = new ConcurrentHashMap<>(30);
    private final Map<CharSequence, Object> attributes = Collections.synchronizedMap(new HashMap<>(5));

    private final Map<BeanKey, CollectionHolder> singletonBeanRegistrations = new ConcurrentHashMap<>(50);
    private final Map<Class<?>, CollectionHolder> singletonBeanRegistrationsByClass = new ConcurrentHashMap<>(32);

    /**
     * The most entries a candidate cache takes. The lookup keys are bounded by the lookup sites, but a caller can
     * look up any number of qualifiers, such as names that match no bean: past the bound a lookup is answered
     * without being cached, rather than evicting entries the application keeps using.
     */
    private static final int MAX_CACHED_CANDIDATES = 2048;

    /**
     * The concrete candidate of a lookup that fails when several candidates match.
     */
    private final Map<BeanKey<?>, Optional<BeanDefinition<?>>> beanConcreteCandidateCache = new ConcurrentHashMap<>(64);

    /**
     * The concrete candidate of a lookup that settles for no candidate when several match.
     */
    private final Map<BeanKey<?>, Optional<BeanDefinition<?>>> beanConcreteCandidateNonUniqueCache = new ConcurrentHashMap<>(16);

    /**
     * The publisher {@link #publishEvent(Object)} uses for each type of event, dropped with the candidate caches:
     * looking it up each time created a publisher bean per event.
     */
    private final Map<Class<?>, EventPublisher> eventPublishers = new ConcurrentHashMap<>(16);

    private final Map<BeanKey<?>, Optional<BeanDefinition<?>>> beanProxyTargetCache = new ConcurrentHashMap<>(16);

    private final Map<Argument<?>, Collection<BeanDefinition<?>>> beanCandidateCache = new ConcurrentHashMap<>(64);

    /**
     * The candidates {@link #inject(Object)} narrows to the exact class of an instance, by that class: kept apart from
     * {@link #beanCandidateCache}, whose entries hold every candidate assignable to a type.
     */
    private final Map<Class<?>, Collection<BeanDefinition<?>>> instanceCandidateCache = new ConcurrentHashMap<>(16);

    /**
     * Advanced before the caches are purged for a singleton instance registered or destroyed: a collection of
     * singletons resolved while it moved is not cached, as it may hold the instance the purge was for. Unlike
     * {@link #beanDefinitionsEpoch} it leaves the collections cached for the types of other instances valid.
     */
    private final AtomicLong singletonInstancePurges = new AtomicLong();

    /**
     * Whether the compile-time index of a self-indexed annotation holds every bean carrying it, by annotation type,
     * with the {@link #beanDefinitionsEpoch} it was computed at.
     */
    private final Map<Argument<?>, IndexExhaustiveness> indexExhaustiveCache = new ConcurrentHashMap<>(5);

    /**
     * Advanced after bean definitions are added, so that an index exhaustiveness computed before is not used.
     */
    private final AtomicLong beanDefinitionsEpoch = new AtomicLong();

    private final ClassLoader classLoader;

    private final CustomScopeRegistry customScopeRegistry;
    // the interceptors of targets this context holds no registration for, by the definition of the target
    private final BeanResolutionCustomizer beanResolutionCustomizer;
    private final RuntimeBeanDefinition<BeanDependencyResolver> dependencyResolverDefinition = RuntimeBeanDefinition
        .<BeanDependencyResolver>builder(BeanDependencyResolver.class, () -> new DefaultBeanDependencyResolver(this))
        .build();

    private final RuntimeBeanDefinition<InterceptionTarget> interceptionTargetDefinition = RuntimeBeanDefinition
        .<InterceptionTarget>builder(InterceptionTarget.class, () -> {
            throw new NoSuchBeanException(InterceptionTarget.class);
        })
        .build();

    private @Nullable BeanDefinitionValidator beanValidator;
    private @Nullable List<BeanConfiguration> beanConfigurationsList;

    @Nullable List<Map.Entry<Class<?>, ListenersSupplier<BeanInitializedEventListener>>> beanInitializedEventListeners;
    private @Nullable List<Map.Entry<Class<?>, ListenersSupplier<BeanCreatedEventListener>>> beanCreationEventListeners;
    private @Nullable List<Map.Entry<Class<?>, ListenersSupplier<BeanPreDestroyEventListener>>> beanPreDestroyEventListeners;
    private @Nullable List<Map.Entry<Class<?>, ListenersSupplier<BeanDestroyedEventListener>>> beanDestroyedEventListeners;

    private final boolean eventsEnabled;
    private final boolean eagerBeansEnabled;
    /**
     * Whether the startup pass has fed the executable method processors: a processor recreated before it, such as by
     * the first batch of a watch, is fed by that pass, not again by {@link #recreateBean(Object)}.
     */
    private volatile boolean startupMethodsProcessed;
    /**
     * Whether the definitions may change after startup in a way processors must follow: the context tracks bean
     * dependencies or runs in development mode. Only then is a processor fed, through an adapter, the definitions added
     * after startup; any other context leaves processors as they always were, at no cost. Decided as the context starts.
     */
    private volatile boolean adaptsProcessors;
    /**
     * The recorded dependency graph, null when the context does not track dependencies. Decided by the configuration
     * as the context is constructed, or by its environment as it starts (see {@link #isBeanDependencyTrackingEnabledOnStart()}),
     * in both cases before the context creates a bean; it only ever goes from null to a graph.
     *
     * <p>Not volatile on purpose: it is read on every bean creation, and it is written only inside the synchronized
     * {@link #start()}, before the context creates its first bean. Another thread that creates beans got the context
     * through a happens-before edge after that (it started the context, or was handed it by the starter), so it sees
     * the graph; a thread racing {@code start()} itself is not supported by the context anyway.</p>
     */
    @Nullable
    private DefaultBeanDependencyGraph dependencyGraph;
    /**
     * How many recreations, and destructions of a bean with its dependents, were refused because they would have
     * destroyed the running application: written on a refusal only, and read by a development runtime, never on a
     * bean's creation or lookup.
     */
    private final AtomicLong refusedRecreations = new AtomicLong();
    /**
     * The refusals of {@link #refusedRecreations} made on each thread, by thread id, which a development runtime reads to
     * tell those of the listeners it notified on its own thread from those of other threads meanwhile. Only the threads
     * that had a recreation refused have an entry.
     */
    private final Map<Long, AtomicLong> refusedRecreationsByThread = new ConcurrentHashMap<>();
    /**
     * Registrations of a previous context to adopt on the first start, released once adopted so that
     * neither the previous context nor its classloader stays reachable through them.
     */
    private Collection<BeanRegistration<?>> registrationsToAdopt;
    /**
     * While a {@link #stopRetaining(RetentionCriteria)} is in progress, which registrations it keeps.
     */
    private final AtomicReference<@Nullable RetentionCriteria> retentionCriteria = new AtomicReference<>();
    /**
     * The instances the {@link #stopRetaining(RetentionCriteria)} in progress keeps, once decided; read without the
     * lock by {@link #isRetainedOnStop(Object)} once it is.
     */
    @Nullable
    private volatile Set<Object> retainedOnStopBeans; // NOSONAR java:S3077 published whole once decided, never modified after
    private final List<BeanRegistration<?>> retainedOnStop = new ArrayList<>();
    /**
     * Retained registrations this context has no definition for, destroyed once its listeners exist.
     */
    private final List<BeanRegistration<?>> rejectedRetainedRegistrations = new ArrayList<>();
    /**
     * Instances adopted under at least one registration, so a rejection under another does not destroy them.
     */
    private Set<Object> adoptedRetainedBeans = Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * While retained registrations are adopted, the instances this context adopts, by identity.
     */
    private Set<Object> adoptingRetainedBeans = Set.of();
    /**
     * While retained registrations are adopted, the runtime definitions of the previous context this one registered
     * for them, by identity: they are not this context's own definitions, which a retained bean may be adopted under.
     */
    private Set<BeanDefinition<?>> registeredRetainedDefinitions = Set.of();
    /**
     * Adopted registrations of instances that bean created listeners replaced in the previous context, to wrap again
     * with this context's listeners once they are known.
     */
    private List<BeanRegistration<?>> adoptedToWrap = new ArrayList<>();
    /**
     * What this context's bean created listeners created for instances it adopted: its own, unlike what they owned before.
     */
    private final List<BeanRegistration<?>> createdForAdopted = new ArrayList<>();

    /**
     * The definitions the legacy {@link ExecutableMethodProcessorListener} gave every method of to a processor it was
     * given, by processor, so that the startup pass does not give them again. Null outside a start.
     */
    private @Nullable Map<ExecutableMethodProcessor<?>, Collection<BeanDefinition<Object>>> givenByLegacyListener;

    private @Nullable ForkJoinTask<?> checkEnabledBeans;

    /**
     * The thread that discovers {@link Parallel} beans, retained so that {@link #stop()} can
     * interrupt and join it instead of letting it outlive the context. An {@link AtomicReference}
     * so that the shutdown claims the thread and clears the field in one step, and a discovery
     * started concurrently cannot have its thread dropped without being joined.
     */
    private final AtomicReference<Thread> parallelBeanDiscoveryThread = new AtomicReference<>();

    /**
     * The in-flight parallel bean initializations. Each entry is completed by its worker when the
     * initialization finishes, successfully or not.
     */
    private final Set<ParallelInitialization> parallelInitializationTasks = ConcurrentHashMap.newKeySet();

    /**
     * The parallel initialization a worker thread is currently running, so that a shutdown
     * triggered from that worker does not wait for the worker itself.
     */
    @SuppressWarnings("ThreadLocalUsage") // per context by design
    private final ThreadLocal<ParallelInitialization> currentParallelInitialization = new ThreadLocal<>();

    protected MutableConversionService conversionService;

    protected final BeanDefinitionService beanDefinitionProvider;

    /**
     * Construct a new bean context using the same classloader that loaded this DefaultBeanContext class.
     */
    public DefaultBeanContext() {
        this(BeanContext.class.getClassLoader());
    }

    /**
     * Construct a new bean context with the given class loader.
     *
     * @param classLoader The class loader
     */
    public DefaultBeanContext(ClassLoader classLoader) {
        this(new BeanContextConfiguration() {
            @Override
            public ClassLoader getClassLoader() {
                ArgumentUtils.requireNonNull("classLoader", classLoader);
                return classLoader;
            }
        });
    }

    /**
     * Construct a new bean context with the given class loader.
     *
     * @param resourceLoader The resource loader
     */
    public DefaultBeanContext(ClassPathResourceLoader resourceLoader) {
        this(new BeanContextConfiguration() {
            @Override
            public ClassLoader getClassLoader() {
                ArgumentUtils.requireNonNull("resourceLoader", resourceLoader);
                return resourceLoader.getClassLoader();
            }
        });
    }

    /**
     * Creates a new bean context with the given configuration.
     *
     * @param contextConfiguration The context configuration
     */
    public DefaultBeanContext(BeanContextConfiguration contextConfiguration) {
        ArgumentUtils.requireNonNull("contextConfiguration", contextConfiguration);
        // enable classloader logging
        System.setProperty(ClassUtils.PROPERTY_MICRONAUT_CLASSLOADER_LOGGING, "true");
        this.classLoader = contextConfiguration.getClassLoader();
        this.beanContextConfiguration = contextConfiguration;
        BeanResolutionCustomizer configuredCustomizer = Objects.requireNonNull(contextConfiguration.beanResolutionCustomizer(), "Bean resolution customizer cannot be null");
        this.beanResolutionCustomizer = Objects.requireNonNull(configuredCustomizer.forContext(this), "Bean resolution customizer cannot be null");
        this.customScopeRegistry = Objects.requireNonNull(createCustomScopeRegistry(), "Scope registry cannot be null");
        BeanResolutionTraceConfiguration traceConfiguration = beanContextConfiguration
            .getTraceConfiguration();
        this.traceMode = traceConfiguration.mode();
        this.tracePatterns = traceConfiguration.classPatterns();
        this.modeTracer = traceMode.getTracer().orElse(null);
        this.combinedTracer = modeTracer;
        this.eventsEnabled = contextConfiguration.eventsEnabled();
        this.eagerBeansEnabled = contextConfiguration.eagerBeansEnabled();
        this.dependencyGraph = contextConfiguration.beanDependencyTrackingEnabled() ? new DefaultBeanDependencyGraph() : null;
        this.registrationsToAdopt = List.copyOf(contextConfiguration.getRetainedRegistrations());
        this.conversionService = MutableConversionService.create();
        beanDefinitionProvider = new DefaultBeanDefinitionService(beanContextConfiguration, beanResolutionCustomizer);
    }

    /**
     * Allows customizing the custom scope registry.
     *
     * @return The custom scope registry to use.
     * @since 3.0.0
     */
    protected CustomScopeRegistry createCustomScopeRegistry() {
        CustomScopeRegistryFactory factory = beanContextConfiguration.customScopeRegistryFactory();
        if (factory != null) {
            return Objects.requireNonNull(factory.create(this), "Custom scope registry cannot be null");
        }
        return new DefaultCustomScopeRegistry(this);
    }

    /**
     * @return The custom scope registry
     */
    @Internal
    CustomScopeRegistry getCustomScopeRegistry() {
        return customScopeRegistry;
    }

    BeanResolutionCustomizer getBeanResolutionCustomizer() {
        return beanResolutionCustomizer;
    }

    @SuppressWarnings("unchecked")
    private <T> Argument<T> resolveBeanLookupArgument(Argument<T> beanType) {
        Argument<?> resolvedBeanType = beanResolutionCustomizer.resolveBeanLookupArgument(beanType);
        return (Argument<T>) Objects.requireNonNull(resolvedBeanType, "Resolved bean lookup argument cannot be null");
    }

    @Override
    public boolean isRunning() {
        return running.get() && !initializing.get();
    }

    /**
     * Whether the context is stopping or stopped: neither running nor starting, or its start failed. Unlike
     * {@code !isRunning()}, false while the context starts, such as while a {@link StartupEvent} listener runs.
     *
     * @return Whether the context is stopping or stopped
     * @since 5.3.0
     */
    @Internal
    public boolean isStoppingOrStopped() {
        // initializing is read before running: a start sets running before it clears initializing, so a start that
        // completes between the two reads is never seen as neither
        boolean starting = initializing.get();
        return startFailed || terminating.get() || !starting && !running.get();
    }

    /**
     * The start method will read all bean definition classes found on the classpath and initialize any pre-required
     * state.
     */
    @Override
    public synchronized BeanContext start() {
        requireNoFailedStart();
        if (!isRunning()) {

            if (initializing.compareAndSet(false, true)) {
                try {
                    startContext();
                } catch (RuntimeException | Error e) {
                    // the context never runs: a request still in flight is answered as by a stopped one
                    startFailed = true;
                    throw e;
                }
                running.set(true);
                initializing.set(false);
            }
        }
        return this;
    }

    /**
     * Refuses to start a context whose previous start failed until {@link #stopFailedStart(Collection)} cleans it up.
     */
    final void requireNoFailedStart() {
        if (startFailed) {
            throw new IllegalStateException("Clean up the failed start before restarting the bean context");
        }
    }

    private void startContext() {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Starting BeanContext");
        }
        if (dependencyGraph == null && isBeanDependencyTrackingEnabledOnStart()) {
            // development mode was switched on by configuration rather than by system property: the
            // environment is started and no bean has been created yet, so the graph sees every bean
            dependencyGraph = new DefaultBeanDependencyGraph();
        }
        adaptsProcessors = dependencyGraph != null || isDevelopmentMode();
        configureAndStartContext();
        if (LOG.isDebugEnabled()) {
            String activeConfigurations = beanConfigurations
                .values()
                .stream()
                .filter(config -> config.isEnabled(this))
                .map(BeanConfiguration::getName)
                .collect(Collectors.joining(","));
            if (StringUtils.isNotEmpty(activeConfigurations)) {
                LOG.debug("Loaded active configurations: {}", activeConfigurations);
            }
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("BeanContext Started.");
        }
        publishEvent(new StartupEvent(this));
    }

    /**
     * Whether the context, which was not configured to track bean dependencies, tracks them after all as it
     * starts, before it reads its definitions and creates any bean. An application context does so when its
     * environment switches development mode on by configuration.
     *
     * @return True to start recording the dependency graph
     */
    boolean isBeanDependencyTrackingEnabledOnStart() {
        return false;
    }

    /**
     * Registers conversion service.
     */
    protected void registerConversionService() {
        //noinspection resource
        registerSingleton(MutableConversionService.class, conversionService, null, false);
    }

    /**
     * Tracks when a bean or configuration is disabled.
     *
     * @param conditionContext The conditional context
     * @param <C>              The component type
     */
    @Internal
    <C extends AnnotationMetadataProvider> void trackDisabledComponent(ConditionContext<C> conditionContext) {
        C component = conditionContext.getComponent();
        List<String> reasons = extractFailureReasons(conditionContext.getFailures());
        if (component instanceof QualifiedBeanType<?> beanType) {
            beanDefinitionProvider.trackDisabled(beanType, reasons);
        } else if (component instanceof BeanConfiguration configuration) {
            this.disabledConfigurations.put(configuration.getName(), reasons);
        }
    }

    private static List<String> extractFailureReasons(List<Failure> failures) {
        if (failures.isEmpty()) {
            return List.of();
        }
        if (failures.size() == 1) {
            return List.of(failures.get(0).getMessage());
        }
        List<String> list = new ArrayList<>(failures.size());
        for (Failure failure : failures) {
            list.add(failure.getMessage());
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * The close method will shut down the context calling {@link jakarta.annotation.PreDestroy} hooks on loaded
     * singletons.
     */
    @Override
    public synchronized BeanContext stop() {
        // Only mark as terminating if a shutdown is actually going to run, otherwise the flag would be left set forever
        if (isRunning() && terminating.compareAndSet(false, true)) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Stopping BeanContext");
            }
            synchronized (shutdownDependents) {
                shutdownPhase.incrementAndGet();
            }
            Throwable failure = runRecordingFailure(this::publishShutdownEvent, null);
            try {
                attributes.clear();

                // wait for parallel bean startup to finish so that the singletons it creates are
                // included in the destruction pass below instead of being registered behind it
                awaitParallelStartupTermination();

                // dedup by identity: identity hash codes are not unique across live objects
                DestroyedSingletons processed = new DestroyedSingletons();
                failure = destroySingletons(singletonScope.getBeanRegistrations(), processed, failure);

                // a @PreDestroy hook is free to resolve beans, which may create brand-new singletons
                // registered after the snapshot above was taken, or dependents of a group that outlives
                // the context. Destroy those stragglers too, with a bound so a pathological hook that
                // always creates a bean cannot spin forever
                for (int pass = 0; ; pass++) {
                    failure = destroyUnreturnedRetained(failure);
                    long publishedSingletons;
                    synchronized (shutdownDependents) {
                        publishedSingletons = singletonsPublishedDuringShutdown;
                    }
                    List<BeanRegistration> stragglers = singletonScope.getBeanRegistrations()
                        .stream()
                        .filter(br -> !processed.contains(br))
                        .toList();
                    synchronized (shutdownDependents) {
                        // a dependent recorded, or a singleton published, by another thread after the check above is
                        // destroyed by the next pass; one completing after the callbacks ended is rolled back
                        if (stragglers.isEmpty() && shutdownDependents.isEmpty()
                            && publishedSingletons == singletonsPublishedDuringShutdown) {
                            closeShutdownWindow();
                            break;
                        }
                        if (pass == MAX_SHUTDOWN_PASSES) {
                            if (LOG.isWarnEnabled()) {
                                LOG.warn("Beans are still being created during shutdown after {} destruction passes. "
                                    + "Giving up, {} bean(s) will not be destroyed.", MAX_SHUTDOWN_PASSES,
                                    stragglers.size() + shutdownDependents.size());
                            }
                            closeShutdownWindow();
                            shutdownDependents.clear();
                            break;
                        }
                    }
                    // a singleton created during shutdown goes first: what its own resolver created is destroyed
                    // with it, after its destruction callbacks, and only the rest is left to destroy here
                    failure = destroySingletons(stragglers, processed, failure);
                    failure = destroyShutdownDependents(failure);
                }
            } catch (RuntimeException | Error e) {
                failure = recordFailure(failure, e);
            } finally {
                synchronized (shutdownDependents) {
                    closeShutdownWindow();
                }
                try {
                    failure = traceShutdown(failure);
                    // before the reset: the destruction listeners still run for what a failed stop cannot return
                    failure = destroyUnreturnedRetained(failure);
                    failure = resetContext(failure);
                } catch (RuntimeException | Error e) {
                    failure = recordFailure(failure, e);
                } finally {
                    initializing.set(false);
                    running.set(false);
                    configured.set(false);
                    startFailed = false;
                    terminating.set(false);
                }
            }
            if (failure instanceof RuntimeException exception) {
                throw exception;
            }
            if (failure instanceof Error error) {
                throw error;
            }
        }
        return this;
    }

    /**
     * A failed retaining stop cannot hand ownership to its caller: destroys what it would have returned.
     *
     * @param failure The failure of the stop, if any
     * @return The first failure, with subsequent failures suppressed
     */
    private @Nullable Throwable destroyUnreturnedRetained(@Nullable Throwable failure) {
        if (failure == null || retainedOnStop.isEmpty()) {
            return failure;
        }
        List<BeanRegistration<?>> unreturned = List.copyOf(retainedOnStop);
        retainedOnStop.clear();
        retentionCriteria.set(null);
        retainedOnStopBeans = Set.of();
        for (BeanRegistration<?> registration : unreturned) {
            failure = runRecordingFailure(() -> destroyBean(registration), failure);
        }
        return failure;
    }

    private @Nullable Throwable traceShutdown(@Nullable Throwable failure) {
        return runRecordingFailure(() -> {
            BeanResolutionTracer tracer = combinedTracer != null ? combinedTracer : customTracer;
            if (tracer != null) {
                tracer.traceContextShutdown(this);
            }
        }, failure);
    }

    /**
     * Clears what the context holds, so that it can start again. The lifecycle flags are reset by the caller, whatever
     * this throws.
     *
     * @param failure The failure to preserve, if any
     * @return The first failure, with subsequent failures suppressed
     */
    private @Nullable Throwable resetContext(@Nullable Throwable failure) {
        if (checkEnabledBeans != null) {
            checkEnabledBeans.cancel(true);
        }
        singlesInCreation.clear();
        beanConfigurations.clear();
        disabledConfigurations.clear();
        singletonScope.clear();
        createdForAdopted.clear();
        failure = runRecordingFailure(watches::clear, failure);
        startupMethodsProcessed = false;
        attributes.clear();
        beanInitializedEventListeners = null;
        beanCreationEventListeners = null;
        beanPreDestroyEventListeners = null;
        beanDestroyedEventListeners = null;
        beanDefinitionProvider.reset();
        invalidateCaches();
        beanConfigurationsList = null;
        beanValidator = null;
        if (dependencyGraph != null) {
            dependencyGraph.clear();
        }
        return failure;
    }

    /**
     * Runs a step after steps that may have failed. The first failure wins, and a later failure is suppressed by it.
     *
     * @param step The step
     * @param failure The failure so far, if any
     * @return The first failure, with subsequent failures suppressed
     */
    static @Nullable Throwable runRecordingFailure(Runnable step, @Nullable Throwable failure) {
        try {
            step.run();
        } catch (RuntimeException | Error e) {
            return recordFailure(failure, e);
        }
        return failure;
    }

    private static Throwable recordFailure(@Nullable Throwable failure, Throwable next) {
        if (failure == null) {
            return next;
        }
        if (failure != next) {
            failure.addSuppressed(next);
        }
        return failure;
    }

    /**
     * Tells the listeners the context stops. One a context whose start failed cannot create, most likely for what failed
     * its start, must not leave the beans it did create alive.
     */
    private void publishShutdownEvent() {
        if (!startFailed) {
            publishEvent(new ShutdownEvent(this));
            return;
        }
        try {
            publishEvent(new ShutdownEvent(this));
        } catch (RuntimeException | Error e) {
            LOG.debug("A listener of the shutdown of a context that failed to start failed: {}", e.getMessage(), e);
        }
    }

    @Override
    public AnnotationMetadata resolveMetadata(@Nullable Class<?> type) {
        if (type == null) {
            return AnnotationMetadata.EMPTY_METADATA;
        }
        return findBeanDefinitionInternal(Argument.of(type), null)
            .map(AnnotationMetadataProvider::getAnnotationMetadata)
            .orElse(AnnotationMetadata.EMPTY_METADATA);
    }

    @Override
    public <T> DefinitionWatchRequest<T> definitions(Argument<T> beanType) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return new BeanWatchRequests.DefinitionRequest<>(watches, beanType);
    }

    @Override
    public <A extends Annotation> MethodWatchRequest<A> methods(Class<A> annotationType) {
        ArgumentUtils.requireNonNull("annotationType", annotationType);
        return new BeanWatchRequests.MethodRequest<>(watches, annotationType, null, null);
    }

    @Override
    public ConfigurationWatchRequest configuration() {
        return new BeanWatchRequests.ConfigurationRequest(watches, null);
    }

    @Override
    public ConfigurationWatchRequest configuration(String prefix) {
        ArgumentUtils.requireNonNull("prefix", prefix);
        return new BeanWatchRequests.ConfigurationRequest(watches, prefix);
    }

    @Override
    public ResourceWatchRequest resources(ResourceKind kind) {
        ArgumentUtils.requireNonNull("kind", kind);
        return new BeanWatchRequests.ResourceRequest(watches, kind);
    }

    @Override
    public ClassChangeWatchRequest classChanges() {
        return new BeanWatchRequests.ClassChangeRequest(watches, this::isDevelopmentMode);
    }

    /**
     * @return Whether the context runs in development mode, the only mode in which classes change
     */
    private boolean isDevelopmentMode() {
        if (this instanceof PropertyResolver propertyResolver) {
            return DevelopmentMode.isEnabled(propertyResolver);
        }
        return DevelopmentMode.isEnabledBySystemProperty();
    }

    /**
     * Delivers a change of definitions to the watches: the removed definitions are no longer resolvable,
     * the added ones are. A development launcher calls this once per reload, after swapping the definitions.
     *
     * @param removed The definitions retired
     * @param added The definitions added
     */
    @Override
    public void notifyDefinitionChange(Collection<? extends BeanDefinition<?>> removed, Collection<? extends BeanDefinition<?>> added) {
        watches.definitionsChanged(removed, added);
    }

    /**
     * Delivers a configuration change to the watches whose prefix it touches. The configuration refresh
     * calls this after rebinding the configuration beans; a watch answering
     * {@link ReloadingConfigurationWatcher.Outcome#RECREATE} has its bean recreated before this returns.
     *
     * @param change The change
     * @return The outcomes of the watches delivered to
     */
    @Override
    public List<ReloadingConfigurationWatcher.Outcome> notifyConfigurationChange(ConfigurationChange change) {
        ArgumentUtils.requireNonNull(ARGUMENT_CHANGE, change);
        return watches.configurationChanged(change);
    }

    /**
     * Delivers a resource change to the watches its kind and files concern. An initial change is kept
     * as the state of its kind, which a watch registered later receives as its first batch.
     *
     * @param change The change
     */
    @Override
    public void notifyResourceChange(ResourceChange change) {
        ArgumentUtils.requireNonNull(ARGUMENT_CHANGE, change);
        watches.resourcesChanged(change);
    }

    /**
     * Delivers a class change to the class change watches. The event publisher calls this for every
     * {@link ClassChangeEvent} it publishes, ahead of the listeners of the event.
     *
     * @param change The change
     */
    @Override
    public void notifyClassChange(ClassChangeEvent change) {
        ArgumentUtils.requireNonNull(ARGUMENT_CHANGE, change);
        watches.classesChanged(change);
    }

    /**
     * @return Whether a class change watch is registered and active, so that a publisher of class changes is not empty
     */
    @Override
    public boolean hasClassChangeWatches() {
        return watches.hasClassChangeWatches();
    }

    /**
     * The processors fed through an adapter, which see additions only and cannot follow a reload.
     *
     * @return The adapted processors
     */
    @Override
    public Collection<Object> adaptedProcessors() {
        return watches.adaptedProcessors();
    }

    @Override
    public boolean isRecreateSupported() {
        return dependencyGraph != null;
    }

    @Override
    public boolean recreate(Object bean) {
        Objects.requireNonNull(bean, "bean");
        // without the graph the dependents are unknown, and would keep the destroyed instance
        if (dependencyGraph == null) {
            logRecreateUnsupported(bean.getClass().getName());
            return false;
        }
        return isRecreatable(singletonScope.findBeanRegistration(bean)) && recreateBean(bean);
    }

    @Override
    public <T> boolean recreate(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "beanType");
        if (dependencyGraph == null) {
            logRecreateUnsupported(beanType.getTypeName());
            return false;
        }
        BeanDefinition<T> definition = findBeanDefinition(beanType, qualifier).orElse(null);
        if (definition == null) {
            return false;
        }
        BeanRegistration<T> held = singletonScope.findBeanRegistration(definition);
        if (held == null || !isRecreatable(held)) {
            return false;
        }
        return recreateBean(held.bean);
    }

    private static void logRecreateUnsupported(String beanType) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Not recreating a bean of [{}]: the context does not track bean dependencies (see isRecreateSupported())", beanType);
        }
    }

    /**
     * Whether a registration is a singleton of the singleton scope that its definition can create anew: a bean of a
     * custom scope stays with its scope, and the definition of a singleton registered at runtime may only hand back the
     * instance it was given, which would be destroyed and returned again.
     */
    private static boolean isRecreatable(@Nullable BeanRegistration<?> registration) {
        return registration != null && registration.bean != null && !(registration.getBeanDefinition() instanceof RuntimeBeanDefinition<?>);
    }

    /**
     * Forgets the candidates computed so far, so that a configuration entry added or removed since,
     * an {@code @EachProperty} bean that now exists or no longer does, is seen on the next lookup. The
     * configuration refresh calls this before it rebinds.
     */
    @Internal
    @Experimental
    public void invalidateConfigurationCandidates() {
        invalidateCaches();
    }

    /**
     * Replaces a singleton with a new instance of its definition, destroying first the beans that received
     * it, as the dependency graph records, so that they are created again on top of the new instance.
     *
     * <p>An {@link ExecutableMethodProcessor} among them is created again at once, as the startup pass created it,
     * since nothing else would ask for it, and is given the methods the startup pass gave it.</p>
     *
     * @param bean The bean to recreate
     * @return Whether the context held the bean and replaced it; a prototype is nobody's to replace, and one whose
     * recreation would stop the running application is kept (see {@link #tryRecreate(Object)}, which tells the two apart)
     */
    @Internal
    @Experimental
    public boolean recreateBean(Object bean) {
        return tryRecreate(bean) == Recreation.RECREATED;
    }

    /**
     * Replaces a singleton with a new instance of its definition, as {@link #recreateBean(Object)} does, and tells
     * what happened to this call: a caller that asked for the recreation learns whether it is the one that needs a
     * restart, whatever other callers had refused meanwhile.
     *
     * @param bean The bean to recreate
     * @return What happened
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public Recreation tryRecreate(Object bean) {
        BeanRegistration<Object> registration = findBeanRegistration(bean).orElse(null);
        if (registration == null) {
            return Recreation.NOT_HELD;
        }
        BeanDefinition<Object> definition = registration.getBeanDefinition();
        List<BeanDefinition<Object>> processors = new ArrayList<>(2);
        if (dependencyGraph != null) {
            if (refuseStoppingApplication(definition, "recreating")) {
                return Recreation.REFUSED;
            }
            List<BeanDefinition<?>> dependents = new ArrayList<>(dependencyGraph.transitiveDependentsOf(definition));
            Collections.reverse(dependents);
            for (BeanDefinition<?> dependent : dependents) {
                BeanRegistration<Object> held = singletonScope.findBeanRegistration((BeanDefinition<Object>) dependent);
                if (held != null) {
                    if (held.bean instanceof ExecutableMethodProcessor<?> && !processors.contains(held.getBeanDefinition())) {
                        processors.add(held.getBeanDefinition());
                    }
                    destroyBean(held);
                }
            }
        }
        destroyBean(registration);
        Object recreated = recreate(definition);
        if (recreated instanceof ExecutableMethodProcessor<?> processor) {
            processRecreated(definition, processor);
        }
        // in the order they were created, the reverse of the order they were destroyed in
        Collections.reverse(processors);
        for (BeanDefinition<Object> processorDefinition : processors) {
            if (processorDefinition != definition && recreate(processorDefinition) instanceof ExecutableMethodProcessor<?> processor) {
                processRecreated(processorDefinition, processor);
            }
        }
        return Recreation.RECREATED;
    }

    /**
     * Creates the bean of the definition of a destroyed singleton again, under the qualifier the singleton was held
     * by. The definition of any qualifier that a lookup by a qualifier qualified is resolved for that qualifier:
     * resolved without one, it would be the singleton of a lookup without a qualifier.
     *
     * @param definition The definition of the destroyed singleton
     * @param <T>        The bean type
     * @return The new bean
     */
    private <T> T recreate(BeanDefinition<T> definition) {
        if (definition instanceof BeanDefinitionDelegate<T> qualified
            && qualified.isQualifierOnly()
            && AnyQualifier.INSTANCE.equals(qualified.getDelegate().getDeclaredQualifier())) {
            Qualifier<T> qualifier = qualified.getDeclaredQualifier();
            if (qualifier != null) {
                return getQualifiedBeanRegistration(definition, definition.asArgument(), qualifier).bean;
            }
        }
        return getBean(definition);
    }

    /**
     * Refuses to destroy a singleton and the singletons that depend on it, as a recreation does, when that would
     * destroy the running application: a held {@link ApplicationContextLifeCycle}, such as an embedded server, that is
     * running, which stops the whole context when it is destroyed. A codec, a configuration or a resolver the server
     * received is such a bean, and a watcher recreating it on a change would otherwise end the application. Nothing
     * is destroyed: the running instances are kept, the refusal is logged and counted, and a development runtime
     * restarts the application instead (see {@link #refusedRecreations()}).
     *
     * <p>Only asked where the context records the dependency graph, as in development mode: a recreation without it
     * destroys no dependent.</p>
     *
     * @param definition The definition of the singleton to destroy with its dependents
     * @param action What would destroy it, for the log, such as {@code recreating}
     * @return Whether it is refused: the caller destroys nothing
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public boolean refuseStoppingApplication(BeanDefinition<?> definition, String action) {
        DefaultBeanDependencyGraph graph = dependencyGraph;
        if (graph == null) {
            return false;
        }
        Object application = runningApplication(definition);
        if (application == null) {
            for (BeanDefinition<?> dependent : graph.transitiveDependentsOf(definition)) {
                application = runningApplication(dependent);
                if (application != null) {
                    break;
                }
            }
        }
        if (application == null) {
            return false;
        }
        refusedRecreations.incrementAndGet();
        refusedRecreationsByThread.computeIfAbsent(Thread.currentThread().threadId(), id -> new AtomicLong()).incrementAndGet();
        if (LOG.isInfoEnabled()) {
            LOG.info("Not {} [{}]: it would destroy [{}], which stops the running application. The running instances are kept until a restart",
                action, definition.getBeanType().getName(), application.getClass().getName());
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private @Nullable Object runningApplication(BeanDefinition<?> definition) {
        BeanRegistration<?> held = singletonScope.findBeanRegistration((BeanDefinition<Object>) definition);
        return held != null && held.bean instanceof ApplicationContextLifeCycle<?> lifeCycle && lifeCycle.isRunning() ? lifeCycle : null;
    }

    /**
     * How many recreations, or destructions of a bean with its dependents, this context refused because they would
     * have stopped the running application (see {@link #refuseStoppingApplication(BeanDefinition, String)}), whoever
     * asked for them: a development runtime restarts the application when the count grew past what it already
     * restarted for, so that the change is applied anyway. A caller that asked for a recreation itself learns whether
     * it was refused from {@link #tryRecreate(Object)}, not from this count, which other callers move too.
     *
     * @return The number of refusals so far
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public long refusedRecreations() {
        return refusedRecreations.get();
    }

    /**
     * How many of the {@link #refusedRecreations() refusals} were made on the current thread: a development runtime
     * that notified listeners on its thread learns which refusals they made, and not those of other threads meanwhile.
     *
     * @return The number of refusals made on the current thread
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public long refusedRecreationsOnCurrentThread() {
        AtomicLong refusals = refusedRecreationsByThread.get(Thread.currentThread().threadId());
        return refusals == null ? 0 : refusals.get();
    }

    /**
     * What {@link #tryRecreate(Object)} did.
     *
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public enum Recreation {
        /**
         * The singleton was replaced by a new instance, and the beans that received it destroyed, to be created again.
         */
        RECREATED,
        /**
         * The context does not hold the object as a singleton, as for a prototype: nothing was recreated.
         */
        NOT_HELD,
        /**
         * Recreating it would have stopped the running application: the running instances are kept until a restart,
         * and the refusal is {@link #refusedRecreations() counted}.
         */
        REFUSED
    }

    /**
     * Gives a processor created again by {@link #recreateBean(Object)} the methods the startup pass gives a
     * processor of its annotation: those of the processed definitions whose executable stereotypes include it. The
     * adapter the processor was given as it was created sees later additions only, so nothing is given twice.
     *
     * <p>A deprecated processor, one whose annotation is not processed on startup, was also given, as it was created,
     * every method of the definitions whose class carries its annotation, by the legacy
     * {@link ExecutableMethodProcessorListener}. Those definitions, selected as the listener selects them, are skipped
     * here, so that the processor is given only what the listener did not give it, such as methods carrying the
     * annotation in a class that does not.</p>
     *
     * @param processorDefinition The definition of the processor
     * @param processor The new processor
     */
    @SuppressWarnings({"java:S3776", "unchecked", "rawtypes"})
    private void processRecreated(BeanDefinition<?> processorDefinition, ExecutableMethodProcessor<?> processor) {
        if (!startupMethodsProcessed) {
            // the startup pass has not run yet, and gives the processor its methods when it does, or never runs, without
            // eager beans
            return;
        }
        List<Argument<?>> typeArguments = processorDefinition.getTypeArguments(ExecutableMethodProcessor.class);
        if (typeArguments.size() != 1) {
            return;
        }
        Class<?> annotationType = typeArguments.get(0).getType();
        Set<BeanDefinition<?>> givenAsCreated = processorDefinition.hasAnnotation(Deprecated.class)
            ? new HashSet<>(getBeanDefinitions(Qualifiers.byStereotype((Class) annotationType)))
            : Set.of();
        boolean started = false;
        try {
            for (BeanDefinition<Object> processed : processedBeanDefinitions()) {
                if (givenAsCreated.contains(processed)) {
                    // the legacy listener gave the new processor every method of this definition as it created it
                    continue;
                }
                for (ExecutableMethod<Object, ?> method : processed.getExecutableMethodsForProcessing()) {
                    if (!method.getAnnotationMetadata().getAnnotationTypesByStereotype(Executable.class).contains(annotationType)) {
                        continue;
                    }
                    if (!started) {
                        started = true;
                        if (processor instanceof LifeCycle<?> cycle) {
                            cycle.start();
                        }
                    }
                    processor.process(processed, method);
                }
            }
        } finally {
            if (started && processor instanceof LifeCycle<?> cycle) {
                cycle.stop();
            }
        }
    }

    @Override
    public <T> Optional<T> refreshBean(@Nullable BeanIdentifier identifier) {
        if (identifier == null) {
            return Optional.empty();
        }
        BeanRegistration<T> beanRegistration = singletonScope.findBeanRegistration(identifier);
        if (beanRegistration != null) {
            refreshBean(beanRegistration);
            return Optional.of(beanRegistration.bean);
        }
        return Optional.empty();
    }

    @Override
    public <T> void refreshBean(BeanRegistration<T> beanRegistration) {
        Objects.requireNonNull(beanRegistration, "BeanRegistration cannot be null");
        T bean = beanRegistration.bean;
        if (bean != null) {
            BeanDefinition<T> definition = beanRegistration.definition();
            if (definition instanceof InjectableBeanDefinition<T> injectableBeanDefinition) {
                if (dependencyGraph != null) {
                    // the injections about to run replace the ones recorded, they do not join them
                    dependencyGraph.removeReinjectable(definition);
                }
                injectableBeanDefinition.inject(this, bean);
            }
        }
    }

    @Override
    public Collection<BeanRegistration<?>> getActiveBeanRegistrations(Qualifier<?> qualifier) {
        if (qualifier == null) {
            return Collections.emptyList();
        }
        return singletonScope.getBeanRegistrations(qualifier);
    }

    @Override
    public <T> Collection<BeanRegistration<T>> getActiveBeanRegistrations(Class<T> beanType) {
        if (beanType == null) {
            return Collections.emptyList();
        }
        return singletonScope.getBeanRegistrations(beanType);
    }

    @Override
    public <T> Collection<BeanRegistration<T>> getBeanRegistrations(Class<T> beanType) {
        if (beanType == null) {
            return Collections.emptyList();
        }
        return getBeanRegistrations(null, Argument.of(beanType), null);
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeanRegistration(null, Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<BeanRegistration<T>> getBeanRegistrations(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        if (beanType == null) {
            return Collections.emptyList();
        }
        return getBeanRegistrations(null, Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<BeanRegistration<T>> getBeanRegistrations(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeanRegistrations(
            null,
            Objects.requireNonNull(beanType, "Bean type cannot be null"),
            qualifier
        );
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeanRegistration(
            null,
            Objects.requireNonNull(beanType, "Bean type cannot be null"),
            qualifier
        );
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<T> beanDefinition) {
        return resolveBeanRegistration(null, beanDefinition);
    }

    @Override
    public <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType) {
        return getBeanRegistration(null, definition, beanType, null);
    }

    @Override
    public <T> BeanRegistration<T> getQualifiedBeanRegistration(BeanDefinition<? extends T> definition, Argument<T> beanType,
                                                                Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("qualifier", qualifier);
        return getBeanRegistration(null, definition, beanType, qualifier);
    }

    /**
     * Resolves the given definition as the given bean type, as {@link #getBeanRegistration(BeanDefinition, Argument)}
     * does, on behalf of the bean the resolution context resolves for: a bean the resolution creates that has no
     * scope of its own is recorded as a dependent of the resolution context, as one a lookup by type creates is.
     *
     * <p>A definition declared with {@link io.micronaut.context.annotation.Any @Any} is resolved for the given
     * qualifier, as a lookup with that qualifier resolves it and as
     * {@link #getQualifiedBeanRegistration(BeanDefinition, Argument, Qualifier)} does: without a qualifier it is
     * resolved as a lookup by type without a qualifier resolves it. Any other definition is resolved with its
     * declared qualifier.</p>
     *
     * @param resolutionContext The resolution context, or {@code null}
     * @param definition        The bean definition
     * @param beanType          The potentially parameterized bean type to resolve the definition as
     * @param qualifier         The qualifier the definition is resolved for, or {@code null}
     * @param <T>               The bean type
     * @return The bean registration
     * @throws NoSuchBeanException if the definition is not a candidate for the bean type
     * @since 5.3.0
     */
    @SuppressWarnings("unchecked")
    final <T> BeanRegistration<T> getBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                      BeanDefinition<? extends T> definition,
                                                      Argument<T> beanType,
                                                      @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull(ARGUMENT_DEFINITION, definition);
        ArgumentUtils.requireNonNull("beanType", beanType);
        // resolved as the requested type, of which the definition's own type is a subtype
        BeanDefinition<T> beanDefinition = chosenDefinition((BeanDefinition<T>) definition, qualifier);
        // the definition is already chosen: only whether it is a candidate for the type is checked, as the lookup
        // would check it, and the candidate lookup and its caches are skipped
        Argument<T> resolvedBeanType = resolveCandidateBeanType(beanType, beanDefinition);
        if (!isInjectableCandidate(resolvedBeanType, beanDefinition)) {
            throw new NoSuchBeanException(beanType, null, "The bean definition [" + beanDefinition + "] is not a candidate for that type.");
        }
        BeanRegistration<T> registration = resolveBeanRegistration(resolutionContext, beanDefinition, resolvedBeanType, resolvedQualifier(beanDefinition, qualifier));
        if (registration.bean == null) {
            // only a nullable definition gets here: any other fails to instantiate when it produces no bean
            registration = resolveNullBeanRegistration(beanType, resolvedBeanType, registration);
        }
        return registration;
    }

    @Override
    public <T> Optional<BeanRegistration<T>> findBeanRegistration(T bean) {
        if (bean == null) {
            return Optional.empty();
        }
        BeanRegistration<T> beanRegistration = singletonScope.findBeanRegistration(bean);
        if (beanRegistration != null) {
            return Optional.of(beanRegistration);
        }
        return customScopeRegistry.findBeanRegistration(bean);
    }

    @Override
    public <T, R> Optional<MethodExecutionHandle<T, R>> findExecutionHandle(Class<T> beanType, String method, Class<?>... arguments) {
        return findExecutionHandle(beanType, null, method, arguments);
    }

    @Override
    public MethodExecutionHandle<?, Object> createExecutionHandle(BeanDefinition<?> beanDefinition, ExecutableMethod<Object, ?> method) {
        if (method instanceof UnsafeExecutable<?, ?>) {
            return new BeanContextUnsafeExecutionHandle(method, beanDefinition, (UnsafeExecutable<Object, Object>) method);
        }
        return new BeanContextExecutionHandle(method, beanDefinition);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T, R> Optional<MethodExecutionHandle<T, R>> findExecutionHandle(Class<T> beanType, @Nullable Qualifier<?> q, String method, Class<?>... arguments) {
        Qualifier<T> qualifier = (Qualifier<T>) q;
        Optional<BeanDefinition<T>> foundBean = findBeanDefinition(beanType, qualifier);
        if (foundBean.isEmpty()) {
            return Optional.empty();
        }
        BeanDefinition<T> beanDefinition = foundBean.get();
        Optional<ExecutableMethod<T, R>> foundMethod = findMatchingMethod(beanDefinition, method, arguments);
        return foundMethod.map(executableMethod -> new BeanExecutionHandle<>(this, beanDefinition, beanType, qualifier, executableMethod));
    }

    @Override
    public <T, R> Optional<ExecutableMethod<T, R>> findExecutableMethod(Class<T> beanType, String method, Class<?>... arguments) {
        if (beanType == null) {
            return Optional.empty();
        }
        Argument<T> beanArgument = Argument.of(beanType);
        Collection<BeanDefinition<T>> definitions = getBeanDefinitions(beanArgument);
        // a bean enumerable by this type only because it is @Indexed by it does not have the type's methods
        BeanDefinition<T> beanDefinition = definitions.stream()
            .filter(definition -> isInjectableCandidate(beanArgument, definition))
            .findFirst()
            .orElse(null);
        if (beanDefinition == null) {
            return Optional.empty();
        }
        Optional<ExecutableMethod<T, R>> foundMethod = findMatchingMethod(beanDefinition, method, arguments);
        // This metadata lookup also supports discovering a method by name without its parameter types.
        return foundMethod.or(() -> beanDefinition.<R>findPossibleMethods(method).findFirst());
    }

    private static <T, R> Optional<ExecutableMethod<T, R>> findMatchingMethod(BeanDefinition<T> beanDefinition,
                                                                           String method,
                                                                           Class<?>... arguments) {
        Optional<ExecutableMethod<T, R>> foundMethod = beanDefinition.findMethod(method, arguments);
        if (foundMethod.isPresent()) {
            return foundMethod;
        }
        ExecutableMethod<T, R> acceptingMatch = null;
        Class<?>[] acceptingParameterTypes = null;
        ExecutableMethod<T, R> boundedMatch = null;
        Iterator<ExecutableMethod<T, R>> methods = beanDefinition.<R>findPossibleMethods(method).iterator();
        while (methods.hasNext()) {
            ExecutableMethod<T, R> candidate = methods.next();
            Class<?>[] parameterTypes = candidate.getArgumentTypes();
            if (parameterTypes.length != arguments.length) {
                continue;
            }
            if (isAssignable(parameterTypes, arguments)) {
                // Like javac, prefer the most specific accepting overload; incomparable ones keep the earliest declared.
                if (acceptingParameterTypes == null || isMoreSpecific(parameterTypes, acceptingParameterTypes)) {
                    acceptingMatch = candidate;
                    acceptingParameterTypes = parameterTypes;
                }
            } else if (boundedMatch == null && isAssignable(arguments, parameterTypes)) {
                // Routing also supplies broad discovery bounds, such as Object for a controller's ID parameter.
                boundedMatch = candidate;
            }
        }
        return Optional.ofNullable(acceptingMatch != null ? acceptingMatch : boundedMatch);
    }

    /**
     * Whether each type is assignable from the type at the same position.
     *
     * @param types The types to assign to
     * @param from The types to assign from, as many as the types
     * @return Whether every position is assignable
     */
    private static boolean isAssignable(Class<?>[] types, Class<?>[] from) {
        for (int i = 0; i < types.length; i++) {
            if (!types[i].isAssignableFrom(from[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMoreSpecific(Class<?>[] parameterTypes, Class<?>[] otherParameterTypes) {
        boolean narrower = false;
        for (int i = 0; i < parameterTypes.length; i++) {
            Class<?> parameterType = parameterTypes[i];
            Class<?> otherParameterType = otherParameterTypes[i];
            if (!otherParameterType.isAssignableFrom(parameterType)) {
                return false;
            }
            narrower |= parameterType != otherParameterType;
        }
        return narrower;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T, R> Optional<MethodExecutionHandle<T, R>> findExecutionHandle(T bean, String method, Class<?>... arguments) {
        if (bean != null) {
            Class<T> aClass = (Class<T>) bean.getClass();
            return findBeanDefinition(aClass)
                .flatMap(definition -> DefaultBeanContext.<T, R>findMatchingMethod(definition, method, arguments))
                .map(executableMethod -> new ObjectExecutionHandle<>(bean, executableMethod));
        }
        return Optional.empty();
    }

    @Override
    public <T> BeanContext registerSingleton(Class<T> type, T singleton, @Nullable Qualifier<T> qualifier, boolean inject) {
        purgeCacheForBeanInstance(singleton);

        BeanDefinition<T> beanDefinition;
        if (inject && running.get()) {
            // Bean cannot be injected before the start of the context
            beanDefinition = findConcreteCandidate(null, Argument.of(type), qualifier, false).orElse(null);
            if (beanDefinition == null) {
                // Purge cache miss
                purgeCacheForBeanInstance(singleton);
            }
        } else {
            beanDefinition = null;
        }
        if (beanDefinition != null && !(beanDefinition instanceof RuntimeBeanDefinition<T>) && beanDefinition.getBeanType().isInstance(singleton)) {
            if (inject) {
                try (BeanResolutionContext context = newResolutionContext(beanDefinition, null)) {
                    doInjectAndInitialize(context, singleton, beanDefinition);
                }
            }
        } else {
            RuntimeBeanDefinition<T> runtimeBeanDefinition = RuntimeBeanDefinition.builder(type, () -> singleton)
                .singleton(true)
                .exposedTypes(ReflectionUtils.getAllClassesInHierarchy(type).toArray(Class<?>[]::new))
                .qualifier(qualifier)
                .build();

            registerBeanDefinition(runtimeBeanDefinition);
            beanDefinition = runtimeBeanDefinition;
        }
        var registration = BeanRegistration.of(
            this,
            new BeanKey<>(beanDefinition, qualifier),
            beanDefinition,
            singleton
        );
        singletonScope.registerSingletonBean(registration, qualifier);
        // purged again once the scope holds the instance: a lookup between the first purge and the registration
        // cached the type without it
        purgeCacheForBeanInstance(singleton);
        return this;
    }

    /**
     * Purges the lookups of the types of an instance. A caller changing the singleton scope does so before this,
     * so that a lookup that sees the new purge count also sees the scope after the change.
     *
     * @param singleton The instance
     * @param <T> The instance type
     */
    private <T> void purgeCacheForBeanInstance(T singleton) {
        // the bean definitions are unchanged: only an in-flight collection resolution may hold the instance
        singletonInstancePurges.incrementAndGet();
        purgeLookupCaches(type -> type.isInstance(singleton) || resolveBeanLookupArgument(type).isInstance(singleton));
    }

    private void purgeLookupCaches(Predicate<Argument<?>> affected) {
        beanCandidateCache.entrySet().removeIf(entry -> affected.test(entry.getKey()));
        beanConcreteCandidateCache.entrySet().removeIf(entry -> affected.test(entry.getKey().beanType));
        beanConcreteCandidateNonUniqueCache.entrySet().removeIf(entry -> affected.test(entry.getKey().beanType));
        instanceCandidateCache.keySet().removeIf(instanceType -> affected.test(Argument.of(instanceType)));
        singletonScope.clearLookups();
        eventPublishers.clear();
        singletonBeanRegistrations.entrySet().removeIf(entry -> affected.test(entry.getKey().beanType));
        singletonBeanRegistrationsByClass.keySet().removeIf(cls -> affected.test(Argument.of(cls)));
        containsBeanCache.entrySet().removeIf(entry -> affected.test(entry.getKey().beanType));
        containsBeanByClassCache.keySet().removeIf(cls -> affected.test(Argument.of(cls)));
    }

    final BeanResolutionContext newResolutionContext(BeanDefinition<?> beanDefinition, @Nullable BeanResolutionContext currentContext) {
        if (currentContext == null) {
            return new SingletonBeanResolutionContext(beanDefinition);
        } else {
            return currentContext;
        }
    }

    @Override
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    @Override
    public BeanDefinitionValidator getBeanValidator() {
        if (beanValidator == null) {
            this.beanValidator = findBean(BeanDefinitionValidator.class).orElse(BeanDefinitionValidator.DEFAULT);
        }
        return beanValidator;
    }

    @Override
    public Optional<BeanConfiguration> findBeanConfiguration(String configurationName) {
        BeanConfiguration configuration = beanConfigurations.get(configurationName);
        if (configuration != null) {
            return Optional.of(configuration);
        } else {
            return Optional.empty();
        }
    }

    @Override
    public <T> BeanDefinition<T> getBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBeanDefinition(beanType, qualifier)
            .orElseThrow(() -> newNoSuchBeanException(null, beanType, qualifier, null));
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        BeanDefinition<T> beanDefinition = singletonScope.findCachedSingletonBeanDefinition(beanType, qualifier);
        if (beanDefinition != null) {
            return Optional.of(beanDefinition);
        }
        //noinspection resource
        BeanRegistration<T> lookedUp = isTraced() ? null : singletonScope.findLookedUpSingleton(new BeanKey<>(beanType, qualifier), beanDefinitionsEpoch.get());
        if (lookedUp != null) {
            // the singleton a full lookup of the key selected, under the definition it is registered with
            return Optional.of(lookedUp.beanDefinition);
        }
        return findConcreteCandidate(null, beanType, qualifier, true);
    }

    private <T> Optional<BeanDefinition<T>> findBeanDefinitionInternal(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findConcreteCandidate(null, beanType, qualifier, false);
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBeanDefinition(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<BeanDefinition<T>> getBeanDefinitions(Class<T> beanType) {
        return getBeanDefinitions(Argument.of(beanType));
    }

    @Override
    public <T> Collection<BeanDefinition<T>> getBeanDefinitions(Argument<T> beanType) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        Collection<BeanDefinition<T>> candidates = findBeanCandidatesInternal(null, beanType);
        return Collections.unmodifiableCollection(candidates);
    }

    @Override
    public <T> Collection<BeanDefinition<T>> getBeanDefinitions(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        return getBeanDefinitions(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<BeanDefinition<T>> getBeanDefinitions(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        Collection<BeanDefinition<T>> candidates = findBeanCandidatesInternal(null, beanType);
        if (qualifier != null) {
            candidates = filterQualified(beanType, qualifier, candidates);
        }
        return Collections.unmodifiableCollection(candidates);
    }

    @Override
    public <T> boolean containsBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        if (qualifier == null) {
            Boolean cached = containsBeanByClassCache.get(beanType);
            if (cached != null) {
                return cached;
            }
            long epoch = beanDefinitionsEpoch.get();
            boolean result = containsBean(Argument.of(beanType), null);
            cacheCandidate(containsBeanByClassCache, beanType, result, epoch);
            return result;
        }
        return containsBean(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> boolean containsBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        BeanKey<T> beanKey = new BeanKey<>(beanType, qualifier);
        Boolean result = containsBeanCache.get(beanKey);
        if (result != null) {
            return result;
        }
        long epoch = beanDefinitionsEpoch.get();
        Argument<T> lookupBeanType = resolveBeanLookupArgument(beanType);
        result = singletonScope.containsBean(beanKey) ||
            !isTraced() && singletonScope.findLookedUpSingleton(beanKey, epoch) != null ||
            lookupBeanType != beanType && singletonScope.containsBean(lookupBeanType, qualifier) ||
            isCandidatePresent(beanKey.beanType, qualifier) ||
            (!lookupBeanType.equals(beanType) && isCandidatePresent(lookupBeanType, qualifier));

        cacheCandidate(containsBeanCache, beanKey, result, epoch);
        return result;
    }

    @Override
    public <T> T getBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        if (qualifier == null && !isTraced() && dependencyGraph == null) {
            //noinspection resource
            BeanRegistration<T> lookedUp = singletonScope.findLookedUpSingleton(beanType, beanDefinitionsEpoch.get());
            if (lookedUp != null) {
                return lookedUp.bean;
            }
        }
        return getBean(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> T getBean(Class<T> beanType) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        if (!isTraced() && dependencyGraph == null) {
            //noinspection resource
            BeanRegistration<T> lookedUp = singletonScope.findLookedUpSingleton(beanType, beanDefinitionsEpoch.get());
            if (lookedUp != null) {
                return lookedUp.bean;
            }
        }
        return getBean(Argument.of(beanType), null);
    }

    @Override
    public <T> T getBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        try {
            return getBean(null, beanType, qualifier);
        } catch (DisabledBeanException e) {
            if (AbstractBeanContextConditional.ConditionLog.LOG.isDebugEnabled()) {
                AbstractBeanContextConditional.ConditionLog.LOG.debug("Bean of type [{}] disabled for reason: {}", beanType.getSimpleName(), e.getMessage(), e);
            }
            throw newNoSuchBeanException(
                null,
                beanType,
                qualifier,
                "Bean of type [" + beanType.getTypeString(true) + "] disabled for reason: " + e.getMessage()
            );
        }
    }

    @Override
    public <T> Optional<T> findBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        if (qualifier == null && !isTraced() && dependencyGraph == null) {
            long epoch = beanDefinitionsEpoch.get();
            Object lookedUp = singletonScope.findLookedUpBeanOrMissing(beanType, epoch);
            if (lookedUp != null) {
                //noinspection unchecked
                return lookedUp == SingletonScope.MISSING_SINGLETON ? Optional.empty() : Optional.of((T) lookedUp);
            }
            Optional<T> result = findBean(null, beanType, null);
            if (result.isEmpty() && isRunning() && beanDefinitionsEpoch.get() == epoch && !containsBean(Argument.of(beanType), null)) {
                singletonScope.indexMissing(beanType, epoch, MAX_CACHED_CANDIDATES);
            }
            return result;
        }
        return findBean(null, beanType, qualifier);
    }

    @Override
    public <T> Optional<T> findBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBean(null, beanType, qualifier);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Collection<T> getBeansOfType(Class<T> beanType) {
        if (dependencyGraph == null) {
            CollectionHolder<T> existing = singletonBeanRegistrationsByClass.get(beanType);
            if (existing != null && existing.epoch >= beanDefinitionsEpoch.get()) {
                Collection<BeanRegistration<T>> cached = existing.registrations.get();
                if (cached != null) {
                    return extractBeans(cached);
                }
            }
        }
        return getBeansOfType(null, Argument.of(beanType));
    }

    @Override
    public <T> Collection<T> getBeansOfType(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeansOfType(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Collection<T> getBeansOfType(Argument<T> beanType) {
        return getBeansOfType(null, beanType);
    }

    @Override
    public <T> Collection<T> getBeansOfType(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeansOfType(null, beanType, qualifier);
    }

    @Override
    public <T> Stream<T> streamOfType(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return streamOfType((BeanResolutionContext) null, beanType, qualifier);
    }

    @Override
    public <T> Stream<T> streamOfType(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return streamOfType((BeanResolutionContext) null, beanType, qualifier);
    }

    @Override
    public <V> Map<String, V> mapOfType(Argument<V> beanType, @Nullable Qualifier<V> qualifier) {
        return mapOfType(null, beanType, qualifier);
    }

    /**
     * Obtains a stream of beans of the given type and qualifier.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean concrete type
     * @return A stream
     */
    protected <T> Stream<T> streamOfType(@Nullable BeanResolutionContext resolutionContext, Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return streamOfType(resolutionContext, Argument.of(beanType), qualifier);
    }

    /**
     * Obtains a map of beans of the given type and qualifier.
     *
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <V>               The bean type
     * @return A map of beans, never {@code null}.
     * @since 4.0.0
     */
    protected <V> Map<String, V> mapOfType(@Nullable BeanResolutionContext resolutionContext, Argument<V> beanType, @Nullable Qualifier<V> qualifier) {
        // try and find a bean that implements the map with the generics
        Argument<Map<String, V>> mapType = Argument.mapOf(Argument.STRING, beanType);
        @SuppressWarnings("unchecked") Qualifier<Map<String, V>> mapQualifier = (Qualifier<Map<String, V>>) qualifier;
        BeanDefinition<Map<String, V>> existingBean = findBeanDefinitionInternal(mapType, mapQualifier).orElse(null);
        if (existingBean != null) {
            return getBean(existingBean);
        }
        Collection<BeanRegistration<V>> beanRegistrations = getBeanRegistrations(resolutionContext, beanType, qualifier);
        if (beanRegistrations.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            return beanRegistrations.stream().collect(Collectors.toUnmodifiableMap(
                DefaultBeanContext::resolveKey,
                reg -> reg.bean
            ));
        } catch (IllegalStateException e) { // occurs for duplicate keys
            throw new BeanInstantiationException(
                "Injecting a map of beans requires `@Named` qualifier. Multiple beans were found missing a qualifier resulting in duplicate keys: " + e.getMessage(),
                new NonUniqueBeanException(
                    beanType.getType(),
                    beanRegistrations.stream().map(reg -> reg.beanDefinition).iterator()
                )
            );
        }
    }

    private static String resolveKey(BeanRegistration<?> reg) {
        BeanDefinition<?> definition = reg.beanDefinition;
        if (definition instanceof NameResolver resolver && resolver.resolveName().isPresent()) {
            return resolver.resolveName().get();
        }
        Qualifier<?> declaredQualifier = definition.getDeclaredQualifier();
        if (declaredQualifier != null) {
            String name = Qualifiers.findName(declaredQualifier);
            if (name != null) {
                return name;
            }
        }
        // Must be the primary or a single bean
        Class<?> candidateType = reg.beanDefinition.getBeanType();
        String candidateSimpleName = candidateType.getSimpleName();
        return NameUtils.decapitalize(candidateSimpleName);
    }

    /**
     * Obtains a stream of beans of the given type and qualifier.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean concrete type
     * @return A stream
     */
    @Internal
    public <T> Stream<T> streamOfType(@Nullable BeanResolutionContext resolutionContext, Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        return getBeanRegistrations(resolutionContext, beanType, qualifier).stream()
            .map(BeanRegistration::getBean);
    }

    @Override
    public <T> T inject(T instance) {
        Objects.requireNonNull(instance, "Instance cannot be null");

        Collection<BeanDefinition<T>> candidates = findBeanCandidatesForInstance(instance);
        BeanDefinition<T> beanDefinition;
        if (candidates.size() == 1) {
            beanDefinition = candidates.iterator().next();
        } else if (!candidates.isEmpty()) {
            beanDefinition = lastChanceResolve(Argument.of((Class<T>) instance.getClass()), null, true, candidates);
        } else {
            beanDefinition = null;
        }

        if (beanDefinition != null && !(beanDefinition instanceof RuntimeBeanDefinition<T>)) {
            try (BeanResolutionContext resolutionContext = newResolutionContext(beanDefinition, null)) {
                final BeanKey<T> beanKey = new BeanKey<>(beanDefinition.getBeanType(), null);
                resolutionContext.addInFlightBean(
                    beanKey,
                    new BeanRegistration<>(beanKey, beanDefinition, instance)
                );
                doInjectAndInitialize(
                    resolutionContext,
                    instance,
                    beanDefinition
                );
            }
        }
        return instance;

    }

    @Override
    public <T> T createBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return createBean(null, beanType, qualifier);
    }

    @Override
    public <T> T createBean(Class<T> beanType, @Nullable Qualifier<T> qualifier, @Nullable Map<String, Object> argumentValues) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        Argument<T> beanArg = Argument.of(beanType);
        Optional<BeanDefinition<T>> candidate = findBeanDefinition(beanArg, qualifier);
        if (candidate.isPresent()) {
            BeanDefinition<T> beanDefinition = candidate.get();
            try (BeanResolutionContext resolutionContext = newResolutionContext(beanDefinition, null)) {
                if (beanDefinition instanceof InstantiatableBeanDefinition<T> instantiatableBeanDefinition) {
                    return createBeanWithArgumentValues(resolutionContext, instantiatableBeanDefinition, beanArg, qualifier, argumentValues);
                }
            }
        }
        throw newNoSuchBeanException(
            null,
            beanArg,
            qualifier,
            null
        );
    }

    @Override
    public <T> T createBean(Class<T> beanType, @Nullable Qualifier<T> qualifier, @Nullable Object... args) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        final Argument<T> beanArg = Argument.of(beanType);
        Optional<BeanDefinition<T>> candidate = findBeanDefinition(beanArg, qualifier);
        if (candidate.isPresent()) {
            BeanDefinition<T> definition = candidate.get();
            try (BeanResolutionContext resolutionContext = newResolutionContext(definition, null)) {
                return doCreateBeanWithArguments(resolutionContext, definition, beanArg, qualifier, args);
            }
        }
        throw newNoSuchBeanException(
            null,
            Argument.of(beanType),
            qualifier,
            null
        );
    }

    @Override
    public <T> T createBean(BeanDefinition<T> definition, @Nullable Object... args) {
        ArgumentUtils.requireNonNull(ARGUMENT_DEFINITION, definition);
        try (BeanResolutionContext resolutionContext = newResolutionContext(definition, null)) {
            return doCreateBeanWithArguments(resolutionContext, definition, Argument.of(definition.getBeanType()), null, args);
        }
    }

    @SuppressWarnings("java:S1181") // A failed creation is traced whatever failed it, then rethrown
    private <T> T doCreateBeanWithArguments(BeanResolutionContext resolutionContext,
                                            BeanDefinition<T> definition,
                                            Argument<T> beanType,
                                            @Nullable Qualifier<T> qualifier,
                                            @Nullable Object... args) {
        // the creation encloses the resolution of the arguments, which pushes the injection points of the constructor
        AbstractBeanResolutionContext traced = traceCreation(resolutionContext, definition, beanType, qualifier);
        T bean;
        try {
            Map<String, Object> argumentValues = resolveArgumentValues(resolutionContext, definition, args);
            if (LOG.isTraceEnabled()) {
                LOG.trace("Computed bean argument values: {}", argumentValues);
            }
            if (definition instanceof InstantiatableBeanDefinition<T> instantiatableBeanDefinition) {
                bean = createBeanInCreation(resolutionContext, instantiatableBeanDefinition, beanType, qualifier, argumentValues);
            } else {
                throw new BeanInstantiationException("BeanDefinition doesn't support creating a new instance of the bean");
            }
        } catch (RuntimeException | Error e) {
            if (traced != null) {
                traced.traceCreationFailed(definition, e);
            }
            throw e;
        }
        if (traced != null) {
            traced.traceCreationEnd(definition);
        }
        return bean;
    }

    /**
     * Creates a bean the caller supplies the arguments of, outside the registrations the context tracks.
     *
     * <p>The creation is begun on the resolution context as {@link #createRegistration} begins the creation of a
     * bean the context resolves, so that what is resolved on behalf of the bean knows it is being created: the
     * interceptors created for it, those a subclass proxy is injected with among them, are told the bean, see
     * {@link InterceptionTarget}, and a {@link BeanDependencyResolver} it injects is owned by it. The context
     * holds no registration for the bean, so what the creation owns is not released with it; see
     * {@link #destroyBean(Object)} for what is.</p>
     *
     * <p>The creation is traced if the context is.</p>
     */
    @SuppressWarnings("java:S1181") // A failed creation is traced whatever failed it, then rethrown
    private <T> T createBeanWithArgumentValues(BeanResolutionContext resolutionContext,
                                               InstantiatableBeanDefinition<T> definition,
                                               Argument<T> beanType,
                                               @Nullable Qualifier<T> qualifier,
                                               @Nullable Map<String, Object> argumentValues) {
        AbstractBeanResolutionContext traced = traceCreation(resolutionContext, definition, beanType, qualifier);
        T bean;
        try {
            bean = createBeanInCreation(resolutionContext, definition, beanType, qualifier, argumentValues);
        } catch (RuntimeException | Error e) {
            if (traced != null) {
                traced.traceCreationFailed(definition, e);
            }
            throw e;
        }
        if (traced != null) {
            traced.traceCreationEnd(definition);
        }
        return bean;
    }

    /**
     * Creates a bean the caller supplies the arguments of within a creation begun on the resolution context, see
     * {@link #createBeanWithArgumentValues}. The caller traces the creation.
     */
    private <T> T createBeanInCreation(BeanResolutionContext resolutionContext,
                                       InstantiatableBeanDefinition<T> definition,
                                       Argument<T> beanType,
                                       @Nullable Qualifier<T> qualifier,
                                       @Nullable Map<String, Object> argumentValues) {
        AbstractBeanResolutionContext creatingContext = resolutionContext instanceof AbstractBeanResolutionContext creating ? creating : null;
        BeanCreationState previousCreation = creatingContext == null ? null : creatingContext.creationState;
        if (creatingContext != null) {
            creatingContext.beginCreation(definition);
        }
        try {
            T bean = resolveByBeanFactory(resolutionContext, definition, qualifier, argumentValues);
            return postBeanCreated(resolutionContext, definition, beanType, qualifier, bean);
        } finally {
            if (creatingContext != null) {
                creatingContext.creationState = previousCreation;
            }
        }
    }

    @Nullable
    private <T> Map<String, Object> resolveArgumentValues(BeanResolutionContext resolutionContext, BeanDefinition<T> definition, @Nullable Object[] args) {
        Argument<?>[] requiredArguments;
        if (definition instanceof ParametrizedInstantiatableBeanDefinition<T> parametrizedInstantiatableBeanDefinition) {
            requiredArguments = parametrizedInstantiatableBeanDefinition.getRequiredArguments();
        } else {
            return null;
        }
        if (LOG.isTraceEnabled()) {
            LOG.trace("Creating bean for parameters: {}", ArrayUtils.toString(args));
        }
        MutableConversionService conversionService = getConversionService();
        Map<String, Object> argumentValues = CollectionUtils.newLinkedHashMap(requiredArguments.length);
        BeanResolutionContext.Path currentPath = resolutionContext.getPath();
        for (int i = 0; i < requiredArguments.length; i++) {
            Argument<?> requiredArgument = requiredArguments[i];
            try (BeanResolutionContext.Path ignored = currentPath.pushConstructorResolve(definition, requiredArgument)) {
                Class<?> argumentType = requiredArgument.getType();
                if (args.length > i) {
                    Object val = args[i];
                    if (val != null) {
                        if (matchesDeclaredType(val, requiredArgument)) {
                            argumentValues.put(requiredArgument.getName(), val);
                        } else {
                            argumentValues.put(requiredArgument.getName(), conversionService.convert(val, requiredArgument).orElseThrow(() ->
                                new BeanInstantiationException(resolutionContext, "Invalid bean @Argument [" + requiredArgument + "]. Cannot convert object [" + val + "] to required type: " + argumentType)
                            ));
                        }
                    } else if (!requiredArgument.isDeclaredNullable()) {
                        throw new BeanInstantiationException(resolutionContext, "Invalid bean @Argument [" + requiredArgument + "]. Argument cannot be null");
                    }
                } else {
                    // attempt resolve from context
                    Optional<?> existingBean = findBean(resolutionContext, argumentType, null);
                    if (existingBean.isPresent()) {
                        argumentValues.put(requiredArgument.getName(), existingBean.get());
                    } else if (!requiredArgument.isDeclaredNullable()) {
                        throw new BeanInstantiationException(resolutionContext, "Invalid bean @Argument [" + requiredArgument + "]. No bean found for type: " + argumentType);
                    }
                }
            }
        }
        return argumentValues;
    }

    /**
     * Whether a value can be passed for an argument as it is. The elements of a collection or map must
     * match the declared type arguments too, otherwise the value needs a conversion.
     *
     * @param value    The value
     * @param argument The declared argument
     * @return Whether the value needs no conversion
     */
    private static boolean matchesDeclaredType(@Nullable Object value, Argument<?> argument) {
        if (value == null) {
            // the conversion drops null elements unless they are declared nullable
            return argument.isNullable();
        }
        Class<?> type = argument.getType();
        if (!ReflectionUtils.getWrapperType(type).isInstance(value)) {
            return false;
        }
        Map<String, Argument<?>> typeVariables = argument.getTypeVariables();
        if (!CollectionUtils.isIterableOrMap(type) || typeVariables.isEmpty()) {
            return true;
        }
        if (value instanceof Map<?, ?> map) {
            return allMatchDeclaredType(map.keySet(), typeVariables.get("K"))
                && allMatchDeclaredType(map.values(), typeVariables.get("V"));
        }
        if (value instanceof Collection<?> collection) {
            Argument<?> elementArgument = argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            // the conversion keeps a collection of objects as it is, including null elements
            return elementArgument.getType() == Object.class || allMatchDeclaredType(collection, elementArgument);
        }
        // the elements are not inspected, since the iterable may only support a single iteration. The conversion
        // collects them for an Iterable, but cannot create another iterable type
        return type != Iterable.class;
    }

    private static boolean allMatchDeclaredType(Collection<?> values, @Nullable Argument<?> argument) {
        if (argument == null) {
            return true;
        }
        for (Object value : values) {
            if (!matchesDeclaredType(value, argument)) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    @Override
    public <T> T destroyBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return findBeanDefinition(beanType, qualifier)
            .map(this::destroyBean)
            .orElse(null);
    }

    @Override
    public <T> T destroyBean(T bean) {
        ArgumentUtils.requireNonNull("bean", bean);
        Optional<BeanRegistration<T>> beanRegistration = findBeanRegistration(bean);
        if (beanRegistration.isPresent()) {
            destroyBean(beanRegistration.get());
        } else {
            Optional<BeanDefinition<T>> beanDefinition = findBeanDefinition((Class<T>) bean.getClass());
            if (beanDefinition.isPresent()) {
                BeanDefinition<T> definition = beanDefinition.get();
                BeanKey<T> key = new BeanKey<>(definition, definition.getDeclaredQualifier());
                destroyBean(BeanRegistration.of(this, key, definition, bean, retainedInterceptorDependents(bean)));
            }
        }
        return bean;
    }

    /**
     * The interceptor registrations a proxy retained, narrowed to the ones that live and die with their target.
     *
     * <p>{@link #destroyBean(Object)} builds a registration of its own only when the context tracks none for the
     * instance, which is the case for a bean created with {@code createBean}. The dependents the tracked path would
     * have carried were never recorded, so on that path a {@code @Prototype} interceptor was never destroyed with
     * its target. A generated proxy that retained its interceptor registrations for lifecycle interception is the
     * one thing that survived from creation to destruction, and those registrations stand in for the missing
     * dependents.</p>
     *
     * <p>Singleton interceptors are left out, because a singleton is never a dependent of one target: the tracked
     * path resolves it from the singleton scope instead of creating it for the bean, and destroying it here would
     * take it away from every other bean it advises. This is the same rule
     * {@link #destroyBean(BeanRegistration, boolean)} applies when it skips a singleton proxy definition destroyed
     * as a dependent; here it has to cover plain definitions too, since an interceptor is rarely proxied itself.</p>
     *
     * @param bean The bean being destroyed
     * @return The non-singleton interceptor registrations to destroy with the bean, or {@code null} if there are none
     */
    @Nullable
    private static List<BeanRegistration<?>> retainedInterceptorDependents(Object bean) {
        if (!(bean instanceof InterceptedBean intercepted)) {
            return null;
        }
        List<? extends BeanRegistration<?>> registrations = intercepted.$interceptorRegistrations();
        if (registrations.isEmpty()) {
            return null;
        }
        List<BeanRegistration<?>> dependents = new ArrayList<>(registrations.size());
        for (BeanRegistration<?> registration : registrations) {
            if (!registration.beanDefinition.isSingleton()) {
                dependents.add(registration);
            }
        }
        return dependents.isEmpty() ? null : dependents;
    }

    @Override
    @Nullable
    public <T> T destroyBean(Class<T> beanType) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return destroyBean(Argument.of(beanType), null);
    }

    @Nullable
    private <T> T destroyBean(BeanDefinition<T> beanDefinition) {
        if (beanDefinition.isSingleton()) {
            BeanRegistration<T> beanRegistration = singletonScope.findBeanRegistration(beanDefinition);
            if (beanRegistration != null) {
                destroyBean(beanRegistration);
                return beanRegistration.bean;
            }
        }
        throw new IllegalArgumentException("Cannot destroy non-singleton bean using bean definition! Use 'destroyBean(BeanRegistration)` or `destroyBean(<BeanInstance>)`.");
    }

    @Override
    public <T> void destroyBean(BeanRegistration<T> registration) {
        if (registration instanceof RetainedRegistration<T> retained) {
            // a registration stopRetaining returned that no context adopted: destroyed with what it owned, once
            // for an instance returned under several registrations
            if (retained.destroyed.compareAndSet(false, true)) {
                destroyBean(retained.original, false);
            }
            return;
        }
        destroyBean(registration, false);
    }

    @Override
    public <T> void destroyDependentBean(BeanRegistration<T> registration) {
        ArgumentUtils.requireNonNull("registration", registration);
        destroyBean(registration, true);
    }

    private <T> void destroyBean(BeanRegistration<T> registration, boolean dependent) {
        if (dependent && registration.beanDefinition instanceof ProxyBeanDefinition
            && !(registration.bean instanceof InterceptedBeanProxy)
            && registration.beanDefinition.isSingleton() && !registration.hasOwnLifecycle()) {
            // Ignoring a shared singleton must not claim its destruction or release its dependencies.
            return;
        }
        if (registration instanceof BeanDisposingRegistration<?> disposing && !disposing.beginDestruction()) {
            return;
        }
        try (DefaultBeanResolutionContext resolutionContext =
                 new DefaultBeanResolutionContext(this, registration.getBeanDefinition(), null, true)) {
            destroyRegistration(resolutionContext, registration, dependent);
        }
    }

    @SuppressWarnings("java:S1181") // Release dependents even when destruction fails with an Error, then rethrow it.
    private <T> void destroyRegistration(DefaultBeanResolutionContext resolutionContext,
                                         BeanRegistration<T> registration, boolean dependent) {
        stopDependencyResolution(resolutionContext, registration, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (LOG_LIFECYCLE.isDebugEnabled()) {
            LOG_LIFECYCLE.debug("Destroying bean [{}] with identifier [{}]", registration.bean, registration.identifier);
        }
        if (registration.beanDefinition instanceof ProxyBeanDefinition) {
            if (registration.bean instanceof InterceptedBeanProxy) {
                // Ignore the proxy and destroy the target; a watch registered while the proxy was created goes with it
                watches.closeOwnedBy(registration.bean);
                destroyProxyTargetBean(registration, dependent);
                return;
            }
        }
        T beanToDestroy = registration.beanOrNull();
        BeanDefinition<T> definition = registration.getBeanDefinition();
        if (beanToDestroy != null) {
            if (definition.isSingleton()) {
                // only a singleton registration is cached; the candidates of the types of a dependent bean stay
                // the scope drops the instance first: a lookup that sees the purge count after it cannot find the instance
                singletonScope.purgeCacheForBeanInstance(definition, beanToDestroy);
                purgeCacheForBeanInstance(beanToDestroy);
            }
            watches.closeOwnedBy(beanToDestroy);
        }
        if (dependencyGraph != null) {
            // what a destroyed bean held is released with it; what held the bean stays recorded until that is destroyed.
            // A singleton definition may have a fresh registration beside the scoped instance, and both record under it
            dependencyGraph.destroyed(registration, definition.isSingleton() && singletonScope.findBeanRegistration(definition) != null);
        }
        if (beanToDestroy == null) {
            // A @Nullable factory method produced no bean, so there is no instance for the pre-destroy listeners
            // or a @PreDestroy method to see. What the factory method resolved to produce it is still released.
            releaseDependents(registration, null);
            return;
        }
        try {
            beanToDestroy = triggerPreDestroyListeners(resolutionContext, definition, beanToDestroy);
            if (definition instanceof DisposableBeanDefinition<T> disposable) {
                disposeWithLogging(resolutionContext, disposable, registration, beanToDestroy);
            }
            stopLifecycleIfRequired(beanToDestroy, definition, dependent);
        } catch (RuntimeException | Error failure) {
            releaseDependents(registration, failure);
            throw failure;
        }
        releaseDependents(registration, null);
        triggerBeanDestroyedListeners(definition, beanToDestroy);
    }

    private <T> void disposeWithLogging(DefaultBeanResolutionContext resolutionContext,
                                       DisposableBeanDefinition<T> definition,
                                       BeanRegistration<T> registration, T beanToDestroy) {
        try {
            disposeBean(resolutionContext, definition, registration, beanToDestroy);
        } catch (Exception e) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Error disposing bean [{}]... Continuing...", beanToDestroy, e);
            }
        }
    }

    @SuppressWarnings("java:S1181") // Preserve a destruction failure and attach cleanup Errors instead of replacing it.
    private void releaseDependents(BeanRegistration<?> registration, @Nullable Throwable failure) {
        try {
            if (registration instanceof BeanDisposingRegistration<?> disposing) {
                disposing.getDependencies().close(this);
            } else {
                registration.close();
            }
        } catch (RuntimeException | Error cleanup) {
            if (failure == null) {
                throw cleanup;
            }
            if (failure != cleanup) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    private <T> void stopLifecycleIfRequired(T bean, BeanDefinition<T> definition, boolean dependent) {
        if (bean instanceof LifeCycle<?> cycle && !dependent) {
            destroyLifeCycleBean(cycle, definition);
        }
    }

    /**
     * Disposes of the bean, exposing the registrations it owns so that {@code @PreDestroy} advice can reuse
     * interceptor instances that were already created for the same bean.
     *
     * <p>The scenario is a bean with lifecycle advice but no around proxy, so it has no instance field in which
     * interceptor registrations could have been retained. A bean is destroyed long after it was created and with a
     * fresh resolution context, so without this the pre-destroy advice would resolve a new interceptor and a
     * {@code @Prototype} interceptor could not release the state it set up in {@code @PostConstruct}.</p>
     *
     * <p>The registrations are retained by the bean registration created alongside the bean. Beans created through
     * {@code createBean} and destroyed through {@code destroyBean(Object)} have no bean registration and therefore
     * retain the existing fresh-resolution behaviour, unless a generated proxy retained the registrations itself,
     * in which case {@code destroyBean(Object)} destroys the non-singleton ones with the target.</p>
     *
     * @param resolutionContext The destruction invocation
     * @param definition    The disposable definition
     * @param registration  The registration of the bean being destroyed
     * @param beanToDestroy The bean
     * @param <T>           The bean type
     * @since 5.2.0
     */
    private <T> void disposeBean(DefaultBeanResolutionContext resolutionContext,
                                 DisposableBeanDefinition<T> definition,
                                 BeanRegistration<T> registration,
                                 T beanToDestroy) {
        List<BeanRegistration<?>> dependents = registration.dependentBeans();
        InterceptorCandidates candidates = registration instanceof BeanDisposingRegistration<?> disposingRegistration
            ? disposingRegistration.getInterceptorCandidates()
            : InterceptorCandidates.Unresolved.INSTANCE;
        if (!dependents.isEmpty()) {
            resolutionContext.setAttribute(BeanResolutionContext.EXISTING_DEPENDENT_BEANS, dependents);
        }
        if (candidates instanceof InterceptorCandidates.Resolved resolved) {
            // An explicitly resolved empty set must also prevent discovery during destruction.
            resolutionContext.setBeanInterceptors(definition, resolved.registrations());
        }
        definition.dispose(resolutionContext, this, beanToDestroy);
    }

    /**
     * Destroy a lifecycle bean.
     *
     * @param cycle      The cycle
     * @param definition The definition
     * @param <T>        The bean type
     */
    @Internal
    protected <T> void destroyLifeCycleBean(LifeCycle<?> cycle, BeanDefinition<T> definition) {
        try {
            cycle.stop();
        } catch (Exception e) {
            throw new BeanDestructionException(definition, e);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T triggerPreDestroyListeners(BeanResolutionContext resolutionContext, BeanDefinition<T> beanDefinition, T bean) {
        if (!configured.get()) {
            // An in-flight resolution can roll back after shutdown completed. Its beans still need disposal,
            // but the context's listeners have already been destroyed and must not be resolved again.
            return bean;
        }
        if (beanPreDestroyEventListeners == null) {
            beanPreDestroyEventListeners = loadBeanEventListeners(BeanPreDestroyEventListener.class);
        }
        if (!beanPreDestroyEventListeners.isEmpty()) {
            BeanPreDestroyEvent<T> event = new BeanPreDestroyEvent<>(this, beanDefinition, bean, resolutionContext);
            Class<T> beanType = getBeanType(beanDefinition);
            List<ListenersSupplier.ListenerAndOrder<BeanPreDestroyEventListener>> listeners = new ArrayList<>();
            for (Map.Entry<Class<?>, ListenersSupplier<BeanPreDestroyEventListener>> entry : beanPreDestroyEventListeners) {
                if (entry.getKey().isAssignableFrom(beanType)) {
                    for (ListenersSupplier.ListenerAndOrder<BeanPreDestroyEventListener> listener : entry.getValue().get(null)) {
                        listeners.add(listener);
                    }
                }
            }
            if (listeners.size() > 1) {
                listeners.sort(OrderUtil.COMPARATOR_ZERO);
            }
            for (ListenersSupplier.ListenerAndOrder<BeanPreDestroyEventListener> listener : listeners) {
                try {
                    bean = (T) Objects.requireNonNull(
                        listener.bean.onPreDestroy(event),
                        "PreDestroy event listener illegally returned null: " + listener.bean.getClass()
                    );
                } catch (Exception e) {
                    throw new BeanDestructionException(beanDefinition, e);
                }
            }
        }
        return bean;
    }

    @SuppressWarnings("java:S1181") // Remove the scoped target even when a dependent fails with an Error, then rethrow it.
    private <T> void destroyProxyTargetBean(BeanRegistration<T> registration, boolean dependent) {
        BeanDefinition<T> proxyTargetBeanDefinition = findProxyTargetBeanDefinition(registration.beanDefinition)
            .orElseThrow(() -> new IllegalStateException("Cannot find a proxy target bean definition for: " + registration.beanDefinition));
        Optional<CustomScope<?>> declaredScope = customScopeRegistry.findDeclaredScope(proxyTargetBeanDefinition);
        if (registration.bean instanceof InterceptedBeanProxy<?> proxy
            && proxy.$beanDependencies() != null) {
            // The proxy retains the original owner even if the caller only retained the bean instance.
            // Its prototype target and advice are ordinary dependents; scoped and swapped-in targets are borrowed.
            Throwable failure = null;
            try {
                proxy.$beanDependencies().close();
            } catch (RuntimeException | Error e) {
                failure = e;
            } finally {
                proxy.clearCachedInterceptedTarget();
            }
            if (!dependent && declaredScope.isPresent()) {
                // Runs even when a dependent failed to be destroyed, or the scope would keep the target alive.
                // Removal by definition waits for a creation in flight, so a target about to be published is not missed.
                try {
                    declaredScope.get().remove(proxyTargetBeanDefinition);
                } catch (RuntimeException | Error e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure instanceof RuntimeException exception) {
                throw exception;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            return;
        }
        List<BeanRegistration<?>> proxyDependents = registration instanceof BeanDisposingRegistration<?> disposingRegistration
            ? disposingRegistration.dependentBeans()
            : null;
        if (declaredScope.isEmpty()
            && !proxyTargetBeanDefinition.isSingleton()
            && registration.bean instanceof InterceptedBeanProxy
            && ((InterceptedBeanProxy<T>) registration.bean).hasCachedInterceptedTarget()) {
            // Scope is not present, try to get the actual target bean and destroy it
            InterceptedBeanProxy<T> interceptedProxy = (InterceptedBeanProxy<T>) registration.bean;
            T interceptedTarget = interceptedProxy.interceptedTarget();
            BeanRegistration<T> targetRegistration = interceptedProxy.interceptedTargetRegistration();
            if (!(targetRegistration instanceof BeanDisposingRegistration && targetRegistration.bean == interceptedTarget)
                && destroyProxyTargetBeforeProxyDependents(registration, proxyTargetBeanDefinition, interceptedTarget, proxyDependents)) {
                interceptedProxy.clearCachedInterceptedTarget();
                return;
            }
        }
        Set<Object> destroyed = Collections.emptySet();
        if (proxyDependents != null) {
            destroyed = Collections.newSetFromMap(new IdentityHashMap<>());
            for (BeanRegistration<?> beanRegistration : proxyDependents) {
                destroyDependentBean(beanRegistration);
                destroyed.add(beanRegistration.bean);
            }
        }
        if (declaredScope.isEmpty()) {
            if (proxyTargetBeanDefinition.isSingleton()) {
                return;
            }
            if (registration.bean instanceof InterceptedBeanProxy) {
                InterceptedBeanProxy<T> interceptedProxy = (InterceptedBeanProxy<T>) registration.bean;
                if (interceptedProxy.hasCachedInterceptedTarget()) {
                    T interceptedTarget = interceptedProxy.interceptedTarget();
                    if (destroyed.contains(interceptedTarget)) {
                        return;
                    }
                    BeanRegistration<T> targetRegistration = interceptedProxy.interceptedTargetRegistration();
                    if (targetRegistration instanceof BeanDisposingRegistration<T> _ && targetRegistration.bean == interceptedTarget) {
                        // resolved after the proxy was created, so not among its dependents: destroyed through its own
                        // registration, with the interceptors created for it, unless it was destroyed already
                        destroyBean(targetRegistration);
                        interceptedProxy.clearCachedInterceptedTarget();
                    }
                }
            }
            return;
        }
        CustomScope<?> customScope = declaredScope.get();
        if (dependent) {
            return;
        }
        Optional<BeanRegistration<T>> targetBeanRegistration = customScope.findBeanRegistration(proxyTargetBeanDefinition);
        if (targetBeanRegistration.isPresent()) {
            BeanRegistration<T> targetRegistration = targetBeanRegistration.get();
            customScope.remove(targetRegistration.identifier);
            if (registration.bean instanceof InterceptedBeanProxy<?> interceptedProxy) {
                interceptedProxy.clearCachedInterceptedTarget();
            }
        }
    }

    /**
     * Destroys the target of a proxy that resolved its interceptors for itself before the dependents of the proxy.
     *
     * <p>The target is destroyed with the dependents of the proxy and its own as one: its pre-destroy is intercepted
     * by the interceptors the proxy held, which are still alive then, and every dependent is destroyed once, after
     * it. An interceptor created with the target gives way to the one of the same definition the proxy held, so that
     * the pre-destroy is intercepted once, and is destroyed after the target too.</p>
     *
     * @return {@code false} when the target is among the dependents of the proxy with a registration that cannot
     * be marked destroyed, and is left to be destroyed with them
     */
    private <T> boolean destroyProxyTargetBeforeProxyDependents(BeanRegistration<T> proxyRegistration,
                                                               BeanDefinition<T> targetDefinition,
                                                               T target,
                                                               @Nullable List<BeanRegistration<?>> proxyDependents) {
        BeanRegistration<?> tracked = null;
        if (proxyDependents != null) {
            for (BeanRegistration<?> dependent : proxyDependents) {
                if (dependent.bean == target) {
                    tracked = dependent;
                    break;
                }
            }
        }
        List<BeanRegistration<?>> targetDependents;
        List<?> targetInterceptorRegistrations = null;
        if (tracked == null) {
            // the dependents created with a target a lazy proxy caches are kept on the context the proxy retains
            targetDependents = takeCachedProxyTargetDependents(proxyRegistration);
        } else if (tracked instanceof BeanDisposingRegistration<?> trackedRegistration) {
            if (!trackedRegistration.beginDestruction()) {
                // destroyed already: only the dependents of the proxy are left
                return false;
            }
            targetDependents = trackedRegistration.dependentBeans();
            targetInterceptorRegistrations = trackedRegistration.getInterceptorCandidates().legacyRegistrations();
        } else {
            return false;
        }
        List<BeanRegistration<?>> dependents = new ArrayList<>();
        List<BeanRegistration<?>> shadowed = null;
        if (proxyDependents != null) {
            for (BeanRegistration<?> dependent : proxyDependents) {
                if (dependent != tracked) {
                    dependents.add(dependent);
                }
            }
        }
        if (targetDependents != null) {
            for (BeanRegistration<?> dependent : targetDependents) {
                if (isInterceptorOfDefinitionIn(dependent, proxyDependents)) {
                    if (shadowed == null) {
                        shadowed = new ArrayList<>(2);
                    }
                    shadowed.add(dependent);
                } else {
                    dependents.add(dependent);
                }
            }
        }
        BeanRegistration<T> targetRegistration = BeanRegistration.of(this,
            new BeanKey<>(targetDefinition, targetDefinition.getDeclaredQualifier()),
            targetDefinition,
            target,
            dependents,
            targetInterceptorRegistrations
        );
        // a target found among the dependents of the proxy is destroyed as one of them, as before
        destroyBean(targetRegistration, tracked != null);
        if (shadowed != null) {
            for (int i = shadowed.size() - 1; i >= 0; i--) {
                destroyDependentBean(shadowed.get(i));
            }
        }
        return true;
    }

    private static boolean isInterceptorOfDefinitionIn(BeanRegistration<?> registration, @Nullable List<BeanRegistration<?>> proxyDependents) {
        if (proxyDependents != null
            && registration instanceof BeanDisposingRegistration<?> disposingRegistration && disposingRegistration.isCreatedAsInterceptor()) {
            for (BeanRegistration<?> dependent : proxyDependents) {
                if (dependent != registration && dependent.beanDefinition.equals(registration.beanDefinition)) {
                    return true;
                }
            }
        }
        return false;
    }

    private <T> void triggerBeanDestroyedListeners(BeanDefinition<T> beanDefinition, T bean) {
        if (!configured.get()) {
            return;
        }
        if (beanDestroyedEventListeners == null) {
            beanDestroyedEventListeners = loadBeanEventListeners(BeanDestroyedEventListener.class);
        }
        if (!beanDestroyedEventListeners.isEmpty()) {
            BeanDestroyedEvent<T> event = new BeanDestroyedEvent<>(this, beanDefinition, bean);
            Class<T> beanType = getBeanType(beanDefinition);
            List<ListenersSupplier.ListenerAndOrder<BeanDestroyedEventListener>> listeners = new ArrayList<>();
            for (Map.Entry<Class<?>, ListenersSupplier<BeanDestroyedEventListener>> entry : beanDestroyedEventListeners) {
                if (entry.getKey().isAssignableFrom(beanType)) {
                    for (ListenersSupplier.ListenerAndOrder<BeanDestroyedEventListener> listener : entry.getValue().get(null)) {
                        listeners.add(listener);
                    }
                }
            }
            if (listeners.size() > 1) {
                listeners.sort(OrderUtil.COMPARATOR_ZERO);
            }
            for (ListenersSupplier.ListenerAndOrder<BeanDestroyedEventListener> listener : listeners) {
                try {
                    listener.bean.onDestroyed(event);
                } catch (Exception e) {
                    throw new BeanDestructionException(beanDefinition, e);
                }
            }
        }
    }

    private <T> Class<T> getBeanType(BeanDefinition<T> beanDefinition) {
        if (beanDefinition instanceof ProxyBeanDefinition) {
            return ((ProxyBeanDefinition<T>) beanDefinition).getTargetType();
        }
        return beanDefinition.getBeanType();
    }

    /**
     * Find an active singleton bean for the given definition and qualifier.
     *
     * @param beanDefinition The bean definition
     * @param qualifier      The qualifier
     * @param <T>            The bean generic type
     * @return The bean registration
     */
    @Nullable
    protected <T> BeanRegistration<T> getActiveBeanRegistration(BeanDefinition<T> beanDefinition, Qualifier qualifier) {
        if (beanDefinition == null) {
            return null;
        }
        return singletonScope.findBeanRegistration(beanDefinition, qualifier);
    }

    /**
     * Creates a bean.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean generic type
     * @return The instance
     */
    protected <T> T createBean(@Nullable BeanResolutionContext resolutionContext,
                               Class<T> beanType,
                               @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);

        Optional<BeanDefinition<T>> concreteCandidate = findBeanDefinition(beanType, qualifier);
        if (concreteCandidate.isPresent()) {
            BeanDefinition<T> candidate = concreteCandidate.get();
            try (BeanResolutionContext context = newResolutionContext(candidate, resolutionContext)) {
                if (candidate instanceof InstantiatableBeanDefinition<T> instantiatableBeanDefinition) {
                    return createBeanWithArgumentValues(context, instantiatableBeanDefinition, Argument.of(beanType), qualifier, Collections.emptyMap());
                } else {
                    throw new BeanInstantiationException("BeanDefinition doesn't support creating a new instance of the bean");
                }
            }
        }
        throw newNoSuchBeanException(
            resolutionContext,
            Argument.of(beanType),
            qualifier,
            null
        );
    }

    /**
     * Injects a bean.
     *
     * @param resolutionContext        The bean resolution context
     * @param requestingBeanDefinition The requesting bean definition
     * @param instance                 The instance
     * @param <T>                      The instance type
     * @return The instance
     */
    @Internal
    protected <T> T inject(BeanResolutionContext resolutionContext,
                           @Nullable BeanDefinition<?> requestingBeanDefinition,
                           T instance) {
        @SuppressWarnings("unchecked") Class<T> beanType = (Class<T>) instance.getClass();
        Optional<BeanDefinition<T>> concreteCandidate = findBeanDefinition(beanType, null);
        if (concreteCandidate.isPresent()) {
            BeanDefinition<T> definition = concreteCandidate.get();
            if (requestingBeanDefinition != null && requestingBeanDefinition.equals(definition)) {
                // bail out, don't inject for bean definition in creation
                return instance;
            }
            doInjectAndInitialize(resolutionContext, instance, definition);
        }
        return instance;
    }

    /**
     * Get all beans of the given type.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param <T>               The bean type parameter
     * @return The found beans
     */
    protected <T> Collection<T> getBeansOfType(@Nullable BeanResolutionContext resolutionContext, Argument<T> beanType) {
        return getBeansOfType(resolutionContext, beanType, null);
    }

    /**
     * Get all beans of the given type and qualifier.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found beans
     */
    @Internal
    public <T> Collection<T> getBeansOfType(@Nullable BeanResolutionContext resolutionContext,
                                            Argument<T> beanType,
                                            @Nullable Qualifier<T> qualifier) {
        Collection<BeanRegistration<T>> beanRegistrations = getBeanRegistrations(resolutionContext, beanType, qualifier);
        return extractBeans(beanRegistrations);
    }

    private static <T> List<T> extractBeans(Collection<BeanRegistration<T>> beanRegistrations) {
        int size = beanRegistrations.size();
        if (size == 0) {
            return new ArrayList<>(0);
        }
        List<T> list = new ArrayList<>(size);
        if (beanRegistrations instanceof List<BeanRegistration<T>> regList) {
            for (int i = 0; i < size; i++) {
                list.add(regList.get(i).getBean());
            }
        } else {
            for (BeanRegistration<T> beanRegistration : beanRegistrations) {
                list.add(beanRegistration.getBean());
            }
        }
        return list;
    }

    @Override
    public <T> T getProxyTargetBean(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return getProxyTargetBean(null, Argument.of(beanType), qualifier);
    }

    @Override
    public <T> T getProxyTargetBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return getProxyTargetBean(null, beanType, qualifier);
    }

    /**
     * Resolves the proxy target for a given bean type. If the bean has no proxy then the original bean is returned.
     *
     * @param resolutionContext The bean resolution context
     * @param beanType          The bean type
     * @param qualifier         The bean qualifier
     * @param <T>               The generic type
     * @return The proxied instance
     * @since 3.1.0
     */
    @UsedByGeneratedCode
    public <T> T getProxyTargetBean(@Nullable BeanResolutionContext resolutionContext,
                                    Argument<T> beanType,
                                    @Nullable Qualifier<T> qualifier) {
        BeanDefinition<T> definition = getProxyTargetBeanDefinition(beanType, qualifier);
        return getProxyTargetBean(resolutionContext, definition, beanType, qualifier);
    }

    /**
     * Resolves the proxy target for a given proxy bean definition. If the bean has no proxy then the original bean is returned.
     *
     * @param resolutionContext The bean resolution context
     * @param definition        The proxy bean definition
     * @param beanType          The bean type
     * @param qualifier         The bean qualifier
     * @param <T>               The generic type
     * @return The proxied instance
     * @since 4.3.0
     */
    @Internal
    @UsedByGeneratedCode
    public <T> T getProxyTargetBean(@Nullable BeanResolutionContext resolutionContext,
                                    BeanDefinition<T> definition,
                                    Argument<T> beanType,
                                    @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> registration = Objects.requireNonNull(resolveBeanRegistration(resolutionContext, definition, beanType, qualifier));
        if (registration.bean == null) {
            // let the customizer decide what a null target becomes, as bean lookup does
            registration = resolveNullBeanRegistration(beanType, beanType, registration);
        }
        if (registration.bean != null
            && registration instanceof BeanDisposingRegistration<T> disposingRegistration
            && !registration.beanDefinition.isSingleton()) {
            // the proxy keeps the target and not its registration: remember what was created with the target,
            // so that it is destroyed with the target when the proxy is
            // they are kept on the context the proxy retains, and only for a proxy that caches its target: a proxy
            // that resolves a new target on every call must leave nothing behind
            List<BeanRegistration<?>> dependents = disposingRegistration.dependentBeans();
            if (!dependents.isEmpty()
                && resolutionContext instanceof AbstractBeanResolutionContext retained && retained.isLazyProxyTarget()
                && definition.booleanValue(AROUND_TYPE, "cacheableLazyTarget").orElse(false)) {
                retained.setCachedProxyTargetDependents(dependents);
            }
        }
        return registration.bean;
    }

    /**
     * Resolves the proxy target for a given proxy bean definition together with the registration the context holds
     * for it: the singleton scope's for a singleton, the one a custom scope stores for a scoped bean, or the one
     * created for a prototype. It carries the non-singleton interceptors created for the target.
     *
     * @param resolutionContext The bean resolution context
     * @param definition        The proxy target bean definition
     * @param beanType          The bean type
     * @param qualifier         The bean qualifier
     * @param <T>               The generic type
     * @return The registration of the proxy target
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    public <T> BeanRegistration<T> getProxyTargetBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                                 BeanDefinition<T> definition,
                                                                 Argument<T> beanType,
                                                                 @Nullable Qualifier<T> qualifier) {
        if (resolutionContext instanceof AbstractBeanResolutionContext retained
            && retained.isLazyProxyTarget() && retained.lazyProxyDependencies != null
            && definition.booleanValue(AROUND_TYPE, "cacheableLazyTarget").orElse(false)
            && isUnscoped(definition)) {
            return retained.lazyProxyDependencies.resolve(this, null, resolution -> {
                resolution.copyStateFrom(retained);
                return resolveTargetRegistration(resolution, definition, beanType, qualifier);
            });
        }
        return resolveTargetRegistration(resolutionContext, definition, beanType, qualifier);
    }

    private <T> BeanRegistration<T> resolveTargetRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                              BeanDefinition<T> definition,
                                                              Argument<T> beanType,
                                                              @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> registration = Objects.requireNonNull(resolveBeanRegistration(resolutionContext, definition, beanType, qualifier, true));
        if (registration.bean == null) {
            registration = resolveNullBeanRegistration(beanType, beanType, registration);
        }
        return registration;
    }

    /**
     * Takes the dependents created with the target a lazy proxy caches, which are kept on the resolution context
     * the proxy retains.
     *
     * @param proxyRegistration The registration of the proxy
     * @return The dependents of the cached target, or {@code null} if there are none
     */
    @Nullable
    private static List<BeanRegistration<?>> takeCachedProxyTargetDependents(BeanRegistration<?> proxyRegistration) {
        if (proxyRegistration instanceof BeanDisposingRegistration<?> disposingRegistration) {
            AbstractBeanResolutionContext retained = disposingRegistration.getProxyTargetContext();
            if (retained != null) {
                return retained.takeCachedProxyTargetDependents();
            }
        }
        return null;
    }

    @Override
    public <T, R> Optional<ExecutableMethod<T, R>> findProxyTargetMethod(Class<T> beanType, String method, Class<?>... arguments) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        ArgumentUtils.requireNonNull("method", method);
        BeanDefinition<T> definition = getProxyTargetBeanDefinition(beanType, null);
        return definition.findMethod(method, arguments);
    }

    @Override
    public <T, R> Optional<ExecutableMethod<T, R>> findProxyTargetMethod(Class<T> beanType, Qualifier<T> qualifier, String method, Class<?>... arguments) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        ArgumentUtils.requireNonNull("method", method);
        BeanDefinition<T> definition = getProxyTargetBeanDefinition(beanType, qualifier);
        return definition.findMethod(method, arguments);
    }

    @Override
    public <T, R> Optional<ExecutableMethod<T, R>> findProxyTargetMethod(Argument<T> beanType, Qualifier<T> qualifier, String method, Class<?>... arguments) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        ArgumentUtils.requireNonNull("method", method);
        BeanDefinition<T> definition = getProxyTargetBeanDefinition(beanType, qualifier);
        return definition.findMethod(method, arguments);
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findProxyTargetBeanDefinition(Argument.of(beanType), qualifier);
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findBeanDefinitionByDefinitionClass(Class<? extends BeanDefinition<T>> definitionClass) {
        ArgumentUtils.requireNonNull("definitionClass", definitionClass);
        return Optional.ofNullable(beanDefinitionProvider.findBeanDefinitionByDefinitionClass(this, definitionClass));
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(BeanDefinition<T> proxyBeanDefinition) {
        ArgumentUtils.requireNonNull("proxyBeanDefinition", proxyBeanDefinition);
        if (proxyBeanDefinition instanceof ProxyBeanDefinition<T> proxyDefinition) {
            return findBeanDefinitionByDefinitionClass(proxyDefinition.getTargetDefinitionType());
        }
        return Optional.empty();
    }

    @Override
    @SuppressWarnings("java:S2789") // performance optimization
    public <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        BeanKey<T> key = new BeanKey<>(beanType, qualifier);

        Optional beanDefinition = beanProxyTargetCache.get(key);
        if (beanDefinition == null) {
            long epoch = beanDefinitionsEpoch.get();
            beanDefinition = findProxyTargetNoCache(null, beanType, qualifier);
            cacheCandidate(beanProxyTargetCache, key, beanDefinition, epoch);
        }
        return beanDefinition;
    }

    @Override
    public Collection<BeanDefinition<Object>> getBeanDefinitions(@Nullable Qualifier<Object> qualifier) {
        if (qualifier == null) {
            return Collections.emptyList();
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Finding candidate beans for qualifier: {}", qualifier);
        }
        Collection<BeanDefinition<Object>> candidates;
        if (qualifier instanceof FilteringQualifier<Object> filteringQualifier) {
            @SuppressWarnings("unchecked")
            Argument<Object> indexedArgument = (Argument<Object>) filteringQualifier.getIndexedArgument();
            if (indexedArgument != null && isIndexExhaustive(indexedArgument, filteringQualifier)) {
                // the compile-time index holds every bean this qualifier selects, so there is nothing to filter
                candidates = new ArrayList<>(getBeanDefinitions(indexedArgument));
                removeReplacedBeans(candidates);
                return candidates;
            }
            // Keep anonymous
            Predicate<BeanDefinitionReference<Object>> predicate = new Predicate<>() {
                @Override
                public boolean test(BeanDefinitionReference<Object> qbt) {
                    return filteringQualifier.doesQualify(Object.class, qbt);
                }
            };
            candidates = beanDefinitionProvider.getBeanDefinitions(this, predicate, null);
            // the qualifier decides on each definition alone, so removing what it kept is removing it before
            removeReplacedBeans(candidates);
        } else {
            List<BeanDefinition<Object>> definitions = new ArrayList<>();
            beanDefinitionProvider.getBeanDefinitions(this, Argument.OBJECT_ARGUMENT, null, null).forEach(definitions::add);
            // a qualifier that reduces may choose among the definitions, so it is given only those not replaced
            removeReplacedBeans(definitions);
            candidates = qualifier.reduce(Object.class, definitions.stream()).toList();
        }
        return candidates;
    }

    /**
     * Removes the definitions an enabled definition replaces, whether that one is among them or not, as
     * {@link #getBeanDefinitions(Argument, Qualifier)} removes them from every candidate of the type before the qualifier.
     *
     * @param definitions The definitions
     */
    private void removeReplacedBeans(Collection<BeanDefinition<Object>> definitions) {
        if (definitions.isEmpty()) {
            return;
        }
        Iterator<BeanDefinition<Object>> replacing = beanDefinitionProvider.getReplacingBeans(this).iterator();
        if (!replacing.hasNext()) {
            return;
        }
        Set<BeanDefinition<Object>> replacingBeans = new LinkedHashSet<>();
        while (replacing.hasNext()) {
            BeanDefinition<Object> definition = replacing.next();
            if (definition.isConfigurationProperties()) {
                // as a lookup by type does, an each bean replaces only through the beans it produces
                collectIterableBeans(null, definition, replacingBeans, Argument.OBJECT_ARGUMENT);
            } else {
                replacingBeans.add(definition);
            }
        }
        List<BeanDefinition<Object>> replacements = new ArrayList<>(replacingBeans.size());
        for (BeanDefinition<Object> definition : replacingBeans) {
            if (definition.getReplacesDefinition() != null) {
                replacements.add(definition);
            }
        }
        if (!replacements.isEmpty()) {
            definitions.removeIf(definition -> checkIfReplacementExists(replacements, definition));
        }
    }

    /**
     * Whether every bean the qualifier selects is indexed by the annotation type it reports. A bean compiled
     * before that annotation was indexed by itself carries the annotation without the index, as every module
     * released against an earlier version does, so only filtering every reference finds it. That is checked
     * once per annotation type, and the index is taken only when no such bean is present.
     *
     * @param indexedArgument The type the qualifier reports the beans it selects are indexed by
     * @param qualifier       The qualifier
     * @return True if the index holds every bean the qualifier selects
     */
    private boolean isIndexExhaustive(Argument<?> indexedArgument, FilteringQualifier<Object> qualifier) {
        long epoch = beanDefinitionsEpoch.get();
        IndexExhaustiveness cached = indexExhaustiveCache.get(indexedArgument);
        if (cached != null && cached.epoch() == epoch) {
            return cached.exhaustive();
        }
        boolean exhaustive = true;
        Class<?> indexedType = indexedArgument.getType();
        for (BeanDefinitionReference<Object> reference : beanDefinitionProvider.getBeanReferences()) {
            // the qualifier first: few references match it, and getIndexes() reads the annotation metadata of
            // any reference that was compiled without indexes
            if (qualifier.doesQualify(Object.class, reference) && !isIndexedBy(reference, indexedType)) {
                exhaustive = false;
                break;
            }
        }
        // stored with the epoch read before computing, so a result that raced a registration is never used
        indexExhaustiveCache.put(indexedArgument, new IndexExhaustiveness(epoch, exhaustive));
        return exhaustive;
    }

    private static boolean isIndexedBy(BeanDefinitionReference<?> reference, Class<?> indexedType) {
        for (Class<?> index : reference.getIndexes()) {
            if (index == indexedType) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the compile-time index of an annotation holds every bean carrying it.
     *
     * @param epoch      The {@link #beanDefinitionsEpoch} it was computed at
     * @param exhaustive True if the index holds every bean carrying the annotation
     */
    private record IndexExhaustiveness(long epoch, boolean exhaustive) {
    }

    @Override
    public Collection<BeanDefinition<Object>> getAllBeanDefinitions() {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Finding all bean definitions");
        }
        return beanDefinitionProvider.getBeanDefinitions(this, null);
    }

    @Override
    public Collection<DisabledBean<?>> getDisabledBeans() {
        return beanDefinitionProvider.getDisabledBeans(this);
    }

    @Override
    public Collection<BeanDefinitionReference<Object>> getBeanDefinitionReferences() {
        return beanDefinitionProvider.getBeanReferences();
    }

    @Override
    public BeanContext registerBeanConfiguration(BeanConfiguration configuration) {
        Objects.requireNonNull(configuration, "Configuration cannot be null");
        this.beanConfigurations.put(configuration.getName(), configuration);
        beanDefinitionProvider.registerConfiguration(configuration);
        return this;
    }

    @Override
    public <B> BeanContext registerBeanDefinition(RuntimeBeanDefinition<B> definition) {
        beanDefinitionProvider.addBeanDefinition(definition);
        // before the purge: a lookup that computed its answer without the definition then drops it, see cacheCandidate
        beanDefinitionsEpoch.incrementAndGet();
        purgeCacheForBeanDefinition(definition);
        if (CustomScope.class.isAssignableFrom(definition.getBeanType())) {
            // a bean of this scope resolved earlier left the scope's absence recorded in the registry
            customScopeRegistry.invalidate();
        }
        if (watches.hasRegistrations()) {
            watches.definitionsChanged(List.of(), List.of(definition));
        }
        return this;
    }

    private void purgeCacheForBeanDefinition(RuntimeBeanDefinition<?> definition) {
        if (beanCandidateCache.isEmpty() && beanConcreteCandidateCache.isEmpty() && beanConcreteCandidateNonUniqueCache.isEmpty() &&
            instanceCandidateCache.isEmpty() && singletonBeanRegistrations.isEmpty() && singletonBeanRegistrationsByClass.isEmpty() &&
            containsBeanCache.isEmpty() && containsBeanByClassCache.isEmpty()) {
            return;
        }
        Class<?> beanType = definition.getBeanType();
        Class<?>[] indexedTypes = definition.getIndexes();
        purgeLookupCaches(cachedType -> isAffectedByRegistration(cachedType, beanType, indexedTypes)
            || isAffectedByRegistration(resolveBeanLookupArgument(cachedType), beanType, indexedTypes));
    }

    private static boolean isAffectedByRegistration(Argument<?> cachedType,
                                                     Class<?> beanType,
                                                     Class<?>[] indexedTypes) {
        if (cachedType.isAssignableFrom(beanType)) {
            return true;
        }
        Class<?> rawCachedType = cachedType.getType();
        for (Class<?> indexedType : indexedTypes) {
            if (indexedType == rawCachedType) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get a bean of the given type.
     *
     * @param resolutionContext The bean context resolution
     * @param beanType          The bean type
     * @param <T>               The bean type parameter
     * @return The found bean
     */
    @UsedByGeneratedCode
    public <T> T getBean(@Nullable BeanResolutionContext resolutionContext, Class<T> beanType) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return getBean(resolutionContext, Argument.of(beanType), null);
    }

    @Override
    public <T> T getBean(BeanDefinition<T> definition) {
        ArgumentUtils.requireNonNull(ARGUMENT_DEFINITION, definition);
        return resolveBeanRegistration(null, definition).bean;
    }

    /**
     * Get a bean of the given type and qualifier.
     *
     * @param resolutionContext The bean context resolution
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found bean
     */
    public <T> T getBean(@Nullable BeanResolutionContext resolutionContext,
                         Class<T> beanType,
                         @Nullable Qualifier<T> qualifier) {
        return getBean(resolutionContext, Argument.of(beanType), qualifier);
    }

    /**
     * Get a bean of the given type and qualifier.
     *
     * @param resolutionContext The bean context resolution
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found bean
     * @since 3.0.0
     */
    public <T> T getBean(@Nullable BeanResolutionContext resolutionContext,
                         Argument<T> beanType,
                         @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return java.util.Objects.requireNonNull(resolveBeanRegistration(resolutionContext, beanType, qualifier, true)).bean;
    }

    /**
     * Get a bean of the given bean definition, type and qualifier.
     *
     * @param resolutionContext The bean context resolution
     * @param beanDefinition    The bean definition
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found bean
     * @since 3.5.0
     */
    @Internal
    public <T> T getBean(@Nullable BeanResolutionContext resolutionContext,
                         BeanDefinition<T> beanDefinition,
                         Argument<T> beanType,
                         @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanDefinition", beanDefinition);
        ArgumentUtils.requireNonNull("beanType", beanType);
        return resolveBeanRegistration(resolutionContext, beanDefinition, beanType, qualifier).bean;
    }

    /**
     * Find an optional bean of the given type and qualifier.
     *
     * @param resolutionContext The bean context resolution
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found bean wrapped as an {@link Optional}
     */
    public <T> Optional<T> findBean(@Nullable BeanResolutionContext resolutionContext,
                                    Class<T> beanType,
                                    @Nullable Qualifier<T> qualifier) {
        return findBean(resolutionContext, Argument.of(beanType), qualifier);
    }

    /**
     * Find an optional bean of the given type and qualifier.
     *
     * @param resolutionContext The bean context resolution
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type parameter
     * @return The found bean wrapped as an {@link Optional}
     * @since 3.0.0
     */
    @Internal
    public <T> Optional<T> findBean(@Nullable BeanResolutionContext resolutionContext,
                                    Argument<T> beanType,
                                    @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        // allow injection the bean context
        if (isContextInterface(beanType.getType())) {
            return Optional.of((T) this);
        }

        try {
            BeanRegistration<T> beanRegistration = resolveBeanRegistration(resolutionContext, beanType, qualifier, false);
            if (beanRegistration == null || beanRegistration.bean == null) {
                return Optional.empty();
            } else {
                return Optional.of(beanRegistration.bean);
            }
        } catch (DisabledBeanException e) {
            if (AbstractBeanContextConditional.ConditionLog.LOG.isDebugEnabled()) {
                AbstractBeanContextConditional.ConditionLog.LOG.debug("Bean of type [{}] disabled for reason: {}", beanType.getSimpleName(), e.getMessage());
            }
            return Optional.empty();
        }
    }

    @Override
    public BeanContextConfiguration getContextConfiguration() {
        return this.beanContextConfiguration;
    }

    @SuppressWarnings("unchecked")
    @Override
    public void publishEvent(Object event) {
        if (eventsEnabled) {
            Objects.requireNonNull(event, "Event cannot be null");
            eventPublisher(event.getClass()).publishEvent(event);
        }
    }

    @Override
    public Future<Void> publishEventAsync(Object event) {
        if (eventsEnabled) {
            Objects.requireNonNull(event, "Event cannot be null");
            return eventPublisher(event.getClass()).publishEventAsync(event);
        }
        return CompletableFuture.completedFuture(null);
    }

    @SuppressWarnings("unchecked")
    private ApplicationEventPublisher<Object> eventPublisher(Class<?> eventType) {
        long epoch = beanDefinitionsEpoch.get();
        EventPublisher cached = eventPublishers.get(eventType);
        // only an entry of the current epoch: one written by a lookup that raced a registration is rejected even
        // before that lookup removes it, as a registration moves the epoch before it purges
        if (cached != null && cached.epoch() == epoch) {
            return cached.publisher();
        }
        BeanRegistration<ApplicationEventPublisher<Object>> registration =
            getBeanRegistration((Argument) Argument.of(ApplicationEventPublisher.class, eventType), null);
        ApplicationEventPublisher<Object> publisher = registration.bean();
        // only the built-in publisher, which its factory keeps one of per type of event: a publisher of another
        // definition keeps its own scope, a prototype one being created for every event
        if (registration.beanDefinition instanceof ApplicationEventPublisherFactory<?>) {
            cacheCandidate(eventPublishers, eventType, new EventPublisher(publisher, epoch), epoch);
        }
        return publisher;
    }

    @Override
    public <T> Optional<BeanDefinition<T>> findProxyBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        for (BeanDefinition<T> beanDefinition : getBeanDefinitions(beanType, qualifier)) {
            // a bean enumerable by this type only because it is @Indexed by it is never a proxy of it
            if (beanDefinition.isProxy() && isInjectableCandidate(beanType, beanDefinition)) {
                return Optional.of(beanDefinition);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<BeanDependencyGraph> findDependencyGraph() {
        return Optional.ofNullable(dependencyGraph);
    }

    /**
     * Invalidates the bean caches. For testing only.
     */
    @Internal
    protected void invalidateCaches() {
        beanDefinitionsEpoch.incrementAndGet();
        beanCandidateCache.clear();
        instanceCandidateCache.clear();
        beanConcreteCandidateCache.clear();
        beanConcreteCandidateNonUniqueCache.clear();
        singletonScope.clearLookups();
        eventPublishers.clear();
        singletonBeanRegistrations.clear();
        singletonBeanRegistrationsByClass.clear();
        indexExhaustiveCache.clear();
        containsBeanCache.clear();
        containsBeanByClassCache.clear();
        beanProxyTargetCache.clear();
    }

    /**
     * Resolves the {@link BeanConfiguration} class instances. Default implementation uses ServiceLoader pattern.
     *
     * @return The bean definition classes
     */
    protected Iterable<BeanConfiguration> resolveBeanConfigurations() {
        if (beanConfigurationsList == null) {
            beanConfigurationsList = MicronautMetaServiceLoaderUtils.findMetaMicronautServiceEntries(
                classLoader,
                BeanConfiguration.class,
                null
            );
        }
        return beanConfigurationsList;
    }

    private void initializeEventListeners() {
        if (eventsEnabled) {
            this.beanCreationEventListeners = loadBeanEventListeners(BeanCreatedEventListener.class);
            this.beanCreationEventListeners.add(new AbstractMap.SimpleEntry<>(BeanDefinitionProcessor.class, new BeanDefinitionProcessorListenerSupplier()));
            this.beanCreationEventListeners.add(new AbstractMap.SimpleEntry<>(ExecutableMethodProcessor.class, new ExecutableMethodProcessorListenerSupplier()));
            this.beanInitializedEventListeners = loadBeanEventListeners(BeanInitializedEventListener.class);
        }
    }

    private <T extends EventListener> List<Map.Entry<Class<?>, ListenersSupplier<T>>> loadBeanEventListeners(Class<T> listenerType) {
        final Map<Class<?>, List<BeanDefinition<T>>> typeToListener = getTypeToListenerMap(listenerType);
        if (typeToListener.isEmpty()) {
            return new ArrayList<>(1);
        }
        List<Map.Entry<Class<?>, ListenersSupplier<T>>> eventToListeners = new ArrayList<>(typeToListener.size());
        for (Map.Entry<Class<?>, List<BeanDefinition<T>>> e : typeToListener.entrySet()) {
            eventToListeners.add(new AbstractMap.SimpleEntry<>(e.getKey(), new EventListenerListenersSupplier<>(
                Argument.of(listenerType, e.getKey()),
                e.getValue()
            )));
        }
        return eventToListeners;
    }

    private <T extends EventListener> Map<Class<?>, List<BeanDefinition<T>>> getTypeToListenerMap(Class<T> listenerType) {
        Argument<T> listenerArgument = Argument.of(listenerType);
        final Collection<BeanDefinition<T>> beanDefinitions = getBeanDefinitions(listenerArgument);
        if (beanDefinitions.isEmpty()) {
            return Collections.emptyMap();
        }
        final HashMap<Class<?>, List<BeanDefinition<T>>> typeToListener = CollectionUtils.newHashMap(beanDefinitions.size());
        for (BeanDefinition<T> beanCreatedDefinition : beanDefinitions) {
            // A bean only indexed by the listener type, without implementing it, is enumerable but is not a listener
            if (!isInjectableCandidate(listenerArgument, beanCreatedDefinition)) {
                continue;
            }
            List<Argument<?>> typeArguments = beanCreatedDefinition.getTypeArguments(listenerType);
            Argument<?> argument = CollectionUtils.last(typeArguments);
            if (argument == null) {
                argument = Argument.OBJECT_ARGUMENT;
            }
            typeToListener.computeIfAbsent(argument.getType(), aClass -> new ArrayList<>(10))
                .add(beanCreatedDefinition);
        }
        return typeToListener;
    }

    private void initializeContext() {
        // the startup batch: every watch registered so far learns what the context holds, before any
        // processor or eager bean runs, since those may register watches of their own and get theirs at once
        watches.start();
        if (!eagerBeansEnabled) {
            return;
        }
        processExecutableMethodsProcessAtStartup();
        initializeEagerBeans();
        processParallelBeans();
        checkEnabledBeans = ForkJoinPool.commonPool().submit(new ForkJoinTask<Boolean>() {

            @Override
            public Boolean getRawResult() {
                return Boolean.TRUE;
            }

            @Override
            protected void setRawResult(Boolean value) {
            }

            @Override
            protected boolean exec() {
                for (BeanDefinitionReference<Object> unused : beanDefinitionProvider.getBeanReferences(DefaultBeanContext.this)) {
                    if (isCancelled()) {
                        return true;
                    }
                }
                return true;
            }
        });
    }

    /**
     * Records that the legacy {@link ExecutableMethodProcessorListener} gave the processor every method of the
     * definitions, so that the startup pass does not give them again.
     *
     * @param processor The processor
     * @param definitions The definitions
     */
    void givenByLegacyListener(ExecutableMethodProcessor<?> processor, Collection<BeanDefinition<Object>> definitions) {
        Map<ExecutableMethodProcessor<?>, Collection<BeanDefinition<Object>>> given = givenByLegacyListener;
        if (given != null) {
            given.put(processor, new HashSet<>(definitions));
        }
    }

    private void processExecutableMethodsProcessAtStartup() {
        Iterator<BeanDefinition<Object>> processedIterator = beanDefinitionProvider.getProcessedBeans(this).iterator();
        if (!processedIterator.hasNext()) {
            givenByLegacyListener = null;
            startupMethodsProcessed = true;
            return;
        }
        List<BeanDefinition<Object>> processedBeans = new ArrayList<>(16);
        do {
            processedBeans.add(processedIterator.next());
        } while (processedIterator.hasNext());
        filterReplacedBeans(processedBeans);
        Map<Class<? extends Annotation>, Collection<ExecutableMethodProcessor>> processorsByAnnotation = null;
        Map<ExecutableMethodProcessor<?>, Collection<BeanDefinition<Object>>> given = givenByLegacyListener;
        for (BeanDefinition<Object> definition : processedBeans) {
            for (ExecutableMethod<Object, ?> method : definition.getExecutableMethodsForProcessing()) {
                AnnotationMetadata methodAnnotations = method.getAnnotationMetadata();
                for (Class<? extends Annotation> annotation : methodAnnotations.getAnnotationTypesByStereotype(Executable.class)) {
                    if (processorsByAnnotation == null) {
                        processorsByAnnotation = CollectionUtils.newLinkedHashMap(4);
                    }
                    Collection<ExecutableMethodProcessor> processors = processorsByAnnotation.get(annotation);
                    if (processors == null) {
                        processors = getBeansOfType(ExecutableMethodProcessor.class, Qualifiers.byTypeArguments(annotation));
                        processorsByAnnotation.put(annotation, processors);
                        for (ExecutableMethodProcessor<?> processor : processors) {
                            if (processor instanceof LifeCycle<?> cycle) {
                                cycle.start();
                            }
                        }
                    }
                    for (ExecutableMethodProcessor<?> processor : processors) {
                        if (given != null && given.getOrDefault(processor, Set.of()).contains(definition)) {
                            // the legacy listener gave the processor every method of this definition already
                            continue;
                        }
                        processor.process(definition, method);
                    }
                }
            }
        }
        givenByLegacyListener = null;

        if (processorsByAnnotation != null) {
            for (Map.Entry<Class<? extends Annotation>, Collection<ExecutableMethodProcessor>> entry : processorsByAnnotation.entrySet()) {
                for (ExecutableMethodProcessor<?> processor : entry.getValue()) {
                    if (processor instanceof LifeCycle<?> cycle) {
                        cycle.stop();
                    }
                    // what is registered after startup reaches the processor through an adapter that sees additions only
                    adaptProcessor(entry.getKey(), processor);
                }
            }
        }
        startupMethodsProcessed = true;
    }

    /**
     * The definitions with methods marked for processing at startup, replaced beans filtered out.
     *
     * @return The definitions
     */
    List<BeanDefinition<Object>> processedBeanDefinitions() {
        List<BeanDefinition<Object>> processedBeans = new ArrayList<>();
        beanDefinitionProvider.getProcessedBeans(this).forEach(processedBeans::add);
        filterReplacedBeans(processedBeans);
        return processedBeans;
    }

    /**
     * The enabled definitions with an executable method annotated with the given annotation. Only their conditions are
     * evaluated: the provider caches a definition whose conditions fail as disabled, so evaluating those of every
     * definition, as {@link #getAllBeanDefinitions()} does, would disable for good a definition whose
     * {@code @Requires(beans = ...)} fails only until its bean is registered. A definition whose class is absent is
     * left out: the scan asks for no such bean, as a startup that never looks one up does not load it.
     *
     * @param annotationType The annotation
     * @param runtimeOnly Whether only the definitions registered at runtime are read, which the index of the
     * definitions processed at startup leaves out
     * @return The definitions
     */
    List<BeanDefinition<Object>> definitionsWithMethodsAnnotated(Class<? extends Annotation> annotationType, boolean runtimeOnly) {
        return beanDefinitionProvider.getBeanDefinitions(this, runtimeOnly ? RuntimeBeanDefinition.class::isInstance : DefaultBeanContext::isClassPresent, definition -> {
            for (ExecutableMethod<Object, ?> method : definition.getExecutableMethods()) {
                if (method.getAnnotationMetadata().hasStereotype(annotationType)) {
                    return true;
                }
            }
            return false;
        });
    }

    /**
     * The definitions a watch of every type lists: those {@link #getBeanDefinitions(Argument, Qualifier)} lists for
     * {@code Object}, without the definitions whose class is absent, as {@link #definitionsWithMethodsAnnotated} leaves
     * them out.
     *
     * @param qualifier The qualifier of the watch
     * @param <T> The bean type of the watch
     * @return The definitions
     */
    @SuppressWarnings("unchecked")
    <T> Collection<BeanDefinition<T>> definitionsOfEveryType(@Nullable Qualifier<T> qualifier) {
        Argument<T> everyType = (Argument<T>) Argument.OBJECT_ARGUMENT;
        // findBeanCandidates for Object, filtering the references as well: it is not shared, since that lookup is a hot path
        // and takes no reference filter, and the cached candidates include the absent definitions. Keep the two in step
        Collection<BeanDefinition<T>> candidates = collectBeanCandidates(null, everyType, true,
            beanDefinitionProvider.getBeanDefinitions(this, everyType, DefaultBeanContext::isClassPresent, (Predicate) FILTER_OUT_ANY_PROVIDERS));
        return Collections.unmodifiableCollection(qualifier != null ? qualifier.filterQualified(everyType.getType(), candidates) : candidates);
    }

    private static boolean isClassPresent(BeanDefinitionReference<?> reference) {
        return !(reference instanceof AbstractInitializableBeanDefinitionAndReference<?> definition && definition.isClassAbsent());
    }

    /**
     * Feeds a processor the methods of definitions added after startup, in a context whose definitions may change after
     * startup (see {@link #adaptsProcessors}); in any other context this does nothing.
     *
     * @param annotationType The annotation the processor handles
     * @param processor The processor
     * @param <A> The annotation type
     */
    @Internal
    @SuppressWarnings("unchecked")
    <A extends Annotation> void adaptProcessor(Class<A> annotationType, ExecutableMethodProcessor<?> processor) {
        if (adaptsProcessors) {
            watches.adapt(annotationType, (ExecutableMethodProcessor<A>) processor);
        }
    }

    /**
     * Feeds a processor the definitions added after startup, in a context whose definitions may change after startup
     * (see {@link #adaptsProcessors}); in any other context this does nothing.
     *
     * @param annotationType The annotation the processor handles
     * @param processor The processor
     */
    @Internal
    void adaptProcessor(Class<? extends Annotation> annotationType, BeanDefinitionProcessor<?> processor) {
        if (adaptsProcessors) {
            watches.adapt(annotationType, processor);
        }
    }

    private void initializeEagerBeans() {
        Iterator<BeanDefinition<Object>> iterator = beanDefinitionProvider.getEagerInitBeans(this).iterator();
        if (iterator.hasNext()) {
            final List<BeanDefinition<Object>> eagerInit = new ArrayList<>(20);
            do {
                BeanDefinition<Object> contextScopeBean = iterator.next();
                try {
                    loadEagerBeans(contextScopeBean, eagerInit);
                } catch (Throwable e) {
                    throw new BeanInstantiationException(MSG_BEAN_DEFINITION + (contextScopeBean.getName()) + MSG_COULD_NOT_BE_LOADED + e.getMessage(), e);
                }
            } while (iterator.hasNext());
            filterReplacedBeans(eagerInit);
            OrderUtil.sortOrdered(eagerInit);
            for (BeanDefinition<Object> eagerInitDefinition : eagerInit) {
                try {
                    initializeEagerBean(eagerInitDefinition);
                } catch (DisabledBeanException e) {
                    if (AbstractBeanContextConditional.ConditionLog.LOG.isDebugEnabled()) {
                        AbstractBeanContextConditional.ConditionLog.LOG.debug("Bean of type [{}] disabled for reason: {}", eagerInitDefinition.getBeanType().getSimpleName(), e.getMessage());
                    }
                } catch (Throwable e) {
                    throw new BeanInstantiationException(MSG_BEAN_DEFINITION + eagerInitDefinition.getName() + MSG_COULD_NOT_BE_LOADED + e.getMessage(), e);
                }
            }
        }
    }

    /**
     * Find bean candidates for the given type.
     *
     * @param <T>               The bean generic type
     * @param resolutionContext The current resolution context
     * @param beanType          The bean type
     * @param filter            A bean definition to filter out
     * @return The candidates
     */
    @Internal
    public final <T> Collection<BeanDefinition<T>> findBeanCandidates(@Nullable BeanResolutionContext resolutionContext,
                                                                      Argument<T> beanType,
                                                                      @Nullable BeanDefinition<?> filter) {
        Predicate<BeanDefinition<T>> predicate = candidate ->
            isInjectableCandidate(beanType, candidate) && (filter == null || !candidate.equals(filter));
        return findBeanCandidates(resolutionContext, beanType, true, predicate);
    }

    /**
     * Find bean candidates for the given type.
     *
     * @param <T>               The bean generic type
     * @param resolutionContext The current resolution context
     * @param beanType          The bean type
     * @param collectIterables  Whether iterables should be collected
     * @param predicate         The predicate to filter candidates
     * @return The candidates
     */
    protected <T> Collection<BeanDefinition<T>> findBeanCandidates(@Nullable BeanResolutionContext resolutionContext,
                                                                   Argument<T> beanType,
                                                                   boolean collectIterables,
                                                                   @Nullable Predicate<BeanDefinition<T>> predicate) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Finding candidate beans for type: {}", beanType);
        }
        if (beanType.getType() == Object.class) {
            // Don't include @Any providers when looking up all beans - otherwise we will add bean providers
            // definitionsOfEveryType repeats this lookup for Object: keep the two in step
            if (predicate == null) {
                predicate = (Predicate) FILTER_OUT_ANY_PROVIDERS;
            } else {
                predicate = predicate.and(FILTER_OUT_ANY_PROVIDERS);
            }
        }
        Iterable<BeanDefinition<T>> beanDefinitions;
        if (resolutionContext == null) {
            beanDefinitions = beanDefinitionProvider.getBeanDefinitions(this, beanType, null, predicate);
        } else {
            beanDefinitions = beanDefinitionProvider.getBeanDefinitions(resolutionContext, beanType, null, predicate);
        }
        return collectBeanCandidates(
            resolutionContext,
            beanType,
            collectIterables,
            beanDefinitions
        );
    }

    private <T> Set<BeanDefinition<T>> collectBeanCandidates(
        @Nullable BeanResolutionContext resolutionContext,
        Argument<T> beanType,
        boolean collectIterables,
        Iterable<BeanDefinition<T>> beanDefinitions) {

        Iterator<BeanDefinition<T>> iterator = beanDefinitions.iterator();
        Set<BeanDefinition<T>> candidates;
        if (iterator.hasNext()) {
            candidates = new LinkedHashSet<>();
            while (iterator.hasNext()) {
                BeanDefinition<T> candidate = iterator.next();
                if (collectIterables && candidate.isConfigurationProperties()) {
                    collectIterableBeans(resolutionContext, candidate, candidates, beanType);
                } else {
                    candidates.add(candidate);
                }
            }
            filterReplacedBeans(candidates);
        } else {
            candidates = Collections.emptySet();
        }

        if (LOG.isDebugEnabled()) {
            if (candidates.isEmpty()) {
                LOG.debug("No bean candidates found for type: {}", beanType);
            } else {
                for (BeanDefinition<?> candidate : candidates) {
                    LOG.debug("  {} {} {}", candidate.getBeanType(), candidate.getDeclaredQualifier(), candidate);
                }
            }
        }
        return candidates;
    }

    /**
     * Collects iterable beans from a given iterable.
     *
     * @param resolutionContext The resolution context
     * @param iterableBean      The iterable
     * @param targetSet         The target set
     * @param beanType          The bean type
     * @param <T>               The bean type
     */
    protected <T> void collectIterableBeans(@Nullable BeanResolutionContext resolutionContext,
                                            BeanDefinition<T> iterableBean,
                                            Set<BeanDefinition<T>> targetSet,
                                            Argument<T> beanType) {
        // no-op
    }

    /**
     * Find bean candidates for the given type.
     *
     * @param instance The bean instance
     * @param <T>      The bean generic type
     * @return The candidates
     */
    protected <T> Collection<BeanDefinition<T>> findBeanCandidatesForInstance(T instance) {
        ArgumentUtils.requireNonNull("instance", instance);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Finding candidate beans for instance: {}", instance);
        }
        final Class<?> beanClass = instance.getClass();
        @SuppressWarnings("rawtypes")
        Collection cachedCandidates = instanceCandidateCache.get(beanClass);
        if (cachedCandidates != null) {
            return cachedCandidates;
        }
        long epoch = beanDefinitionsEpoch.get();
        java.lang.Iterable<BeanDefinition<Object>> iterable = beanDefinitionProvider.getBeanDefinitions(
            this,
            Argument.OBJECT_ARGUMENT,
            ref -> ref.getBeanType().isInstance(instance),
            null
        );
        Iterator<BeanDefinition<Object>> iterator = iterable.iterator();
        List<BeanDefinition<T>> candidates;
        if (iterator.hasNext()) {
            // try narrow to exact type
            List<BeanDefinition<T>> list = new ArrayList<>(2);
            while (iterator.hasNext()) {
                BeanDefinition<Object> beanDefinition = iterator.next();
                if (beanDefinition.getBeanType() == beanClass) {
                    list.add((BeanDefinition<T>) beanDefinition);
                }
            }
            // as a lookup of the type does: a definition replaced by another of the class is not a candidate
            filterReplacedBeans(list);
            candidates = List.copyOf(list);
        } else {
            candidates = List.of();
        }
        if (!candidates.isEmpty()) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Resolved bean candidates {} for instance: {}", candidates, instance);
            }
        } else {
            if (LOG.isDebugEnabled()) {
                LOG.debug("No bean candidates found for instance: {}", instance);
            }
        }
        cacheCandidate((Map) instanceCandidateCache, beanClass, candidates, epoch);
        return candidates;
    }

    /**
     * Registers an active configuration.
     *
     * @param configuration The configuration to register
     */
    protected synchronized void registerConfiguration(BeanConfiguration configuration) {
        ArgumentUtils.requireNonNull("configuration", configuration);
        beanConfigurations.put(configuration.getName(), configuration);
        beanDefinitionProvider.registerConfiguration(configuration);
    }

    private <T> T resolveByBeanFactory(BeanResolutionContext resolutionContext,
                                       BeanDefinition<T> beanDefinition,
                                       @Nullable Qualifier<T> qualifier,
                                       @Nullable Map<String, Object> argumentValues) {
        Qualifier<T> declaredQualifier = beanDefinition.getDeclaredQualifier();
        Qualifier<?> prevQualifier = resolutionContext.getCurrentQualifier();
        // the creation, including the listeners and validation that follow in postBeanCreated, owns the
        // watches registered meanwhile; a failure anywhere in it closes them
        watches.beginCreation(beanDefinition);
        boolean created = false;
        DefaultBeanDependencyGraph graph = dependencyGraph;
        // what the instance receives is counted once however many injection points receive it
        DefaultBeanDependencyGraph.Creation creation = graph == null ? null : graph.beginCreation(beanDefinition);
        // the inject scoped beans belong to the creation that receives them: a creation nested in it, or one that
        // shares the context, must neither destroy nor keep them
        AbstractBeanResolutionContext injectScopeContext = resolutionContext instanceof AbstractBeanResolutionContext abstractContext ? abstractContext : null;
        List<CreatedBean<?>> outerInjectScopedBeans = injectScopeContext == null ? null : injectScopeContext.beginInjectScope();
        try {
            resolutionContext.setCurrentQualifier(declaredQualifier != null && !AnyQualifier.INSTANCE.equals(declaredQualifier) ? declaredQualifier : qualifier);
            createDependsOnBeans(resolutionContext, beanDefinition);
            T bean;
            if (beanDefinition instanceof ParametrizedInstantiatableBeanDefinition<T> parametrizedInstantiatableBeanDefinition) {
                Argument<Object>[] requiredArguments = parametrizedInstantiatableBeanDefinition.getRequiredArguments();
                Map<String, Object> convertedValues = getRequiredArgumentValues(resolutionContext, requiredArguments, argumentValues, beanDefinition);
                bean = parametrizedInstantiatableBeanDefinition.instantiate(resolutionContext, this, convertedValues);
            } else if (beanDefinition instanceof InstantiatableBeanDefinition<T> instantiatableBeanDefinition) {
                bean = instantiatableBeanDefinition.instantiate(resolutionContext, this);
            } else {
                throw new BeanInstantiationException(resolutionContext, "Expected InstantiatableBeanDefinition [" + beanDefinition + "]");
            }
            if (bean == null && !isNullableBeanDefinition(beanDefinition)) {
                throw new BeanInstantiationException(resolutionContext, "InstantiatableBeanDefinition [" + beanDefinition + "] returned null");
            }
            if (bean instanceof Qualified qualified && declaredQualifier != null) {
                qualified.$withBeanQualifier(declaredQualifier);
            }
            created = true;
            return bean;
        } catch (ConstructorAdviceException e) {
            // Advice around the constructor rejected the construction. An exception thrown by advice reaches
            // its caller as it was thrown when the advice is around a method, so it does here too.
            throw e.getAdviceCause();
        } catch (DependencyInjectionException | DisabledBeanException |
                 BeanInstantiationException e) {
            throw e;
        } catch (Throwable e) {
            if (!resolutionContext.getPath().isEmpty()) {
                throw new BeanInstantiationException(resolutionContext, e);
            }
            throw new BeanInstantiationException(beanDefinition, e);
        } finally {
            if (!created) {
                watches.endCreation(beanDefinition, null);
            }
            resolutionContext.setCurrentQualifier(prevQualifier);
            if (creation != null) {
                creation.end();
            }
            if (injectScopeContext != null) {
                injectScopeContext.endInjectScope(outerInjectScopedBeans);
            }
        }
    }

    /**
     * Creates the beans a definition declares with {@link DependsOn} so that they exist before the bean is
     * instantiated. Being required components they are also destroyed after the bean.
     *
     * @param resolutionContext The resolution context
     * @param beanDefinition    The definition about to be instantiated
     */
    private void createDependsOnBeans(BeanResolutionContext resolutionContext, BeanDefinition<?> beanDefinition) {
        boolean hasDependsOn = beanDefinition instanceof AbstractInitializableBeanDefinition<?> abstractDef
            ? abstractDef.hasDependsOnAnnotation()
            : beanDefinition.hasAnnotation(DependsOn.class);
        if (!hasDependsOn) {
            return;
        }
        for (Class<?> dependency : beanDefinition.classValues(DependsOn.class)) {
            if (getBeansOfType(resolutionContext, Argument.of(dependency)).isEmpty()) {
                throw new BeanInstantiationException(resolutionContext, "Bean [" + beanDefinition.getName() + "] depends on [" + dependency.getName() + "] but no bean of that type exists");
            }
        }
    }

    private <T> T postBeanCreated(BeanResolutionContext resolutionContext,
                                  BeanDefinition<T> beanDefinition,
                                  Argument<T> beanType,
                                  @Nullable Qualifier<T> qualifier,
                                  T bean) {
        Qualifier<T> finalQualifier = qualifier != null ? qualifier : beanDefinition.getDeclaredQualifier();
        T settled = null;
        try {
            bean = triggerBeanCreatedEventListener(resolutionContext, beanDefinition, bean, beanType, finalQualifier);

            if (beanDefinition instanceof ValidatedBeanDefinition<T> validatedBeanDefinition) {
                bean = validatedBeanDefinition.validate(resolutionContext, bean);
            }
            if (LOG_LIFECYCLE.isDebugEnabled()) {
                LOG_LIFECYCLE.debug("Created bean [{}] from definition [{}] with qualifier [{}]", bean, beanDefinition, finalQualifier);
            }
            settled = bean;
            return bean;
        } finally {
            // the instance the listeners settled on owns the watches registered since the creation began
            watches.endCreation(beanDefinition, settled);
        }
    }

    private <T> T triggerBeanCreatedEventListener(BeanResolutionContext resolutionContext,
                                                  BeanDefinition<T> beanDefinition,
                                                  T bean,
                                                  Argument<T> beanType,
                                                  @Nullable Qualifier<T> finalQualifier) {
        if (bean != null && !(beanDefinition instanceof AbstractProviderDefinition<?>)) {
            if (!(bean instanceof BeanCreatedEventListener) && CollectionUtils.isNotEmpty(beanCreationEventListeners)) {
                Class<T> beanClass = beanDefinition.getBeanType();
                @SuppressWarnings("java:S3740") // the listener suppliers hold raw listeners
                List<ListenersSupplier.ListenerAndOrder<BeanCreatedEventListener>> listeners = null;
                for (Map.Entry<Class<?>, ListenersSupplier<BeanCreatedEventListener>> entry : beanCreationEventListeners) {
                    if (entry.getKey().isAssignableFrom(beanClass)) {
                        for (ListenersSupplier.ListenerAndOrder<BeanCreatedEventListener> listener : entry.getValue().get(resolutionContext)) {
                            if (listeners == null) {
                                listeners = new ArrayList<>(2);
                            }
                            listeners.add(listener);
                        }
                    }
                }
                if (listeners == null) {
                    // most beans have no listener: skip the key and the event
                    return bean;
                }
                if (listeners.size() > 1) {
                    listeners.sort(OrderUtil.COMPARATOR_ZERO);
                }
                BeanKey<T> beanKey = new BeanKey<>(beanDefinition, finalQualifier);
                for (ListenersSupplier.ListenerAndOrder<BeanCreatedEventListener> listener : listeners) {
                    bean = (T) listener.bean.onCreated(new BeanCreatedEvent<T>(
                        this,
                        beanDefinition,
                        beanKey,
                        beanType,
                        bean,
                        resolutionContext.getRootDefinition(),
                        resolutionContext.getDependentBeans()
                    ));
                    if (bean == null) {
                        throw new BeanInstantiationException(resolutionContext, "Listener [" + listener + "] returned null from onCreated event");
                    }
                }
            }
        }
        return bean;
    }

    private <T> Map<String, Object> getRequiredArgumentValues(BeanResolutionContext resolutionContext,
                                                              Argument<?>[] requiredArguments,
                                                              @Nullable Map<String, Object> argumentValues,
                                                              BeanDefinition<T> beanDefinition) {
        Map<String, Object> convertedValues;
        if (argumentValues == null) {
            convertedValues = requiredArguments.length == 0 ? null : CollectionUtils.newLinkedHashMap(requiredArguments.length);
            argumentValues = Collections.emptyMap();
        } else {
            convertedValues = CollectionUtils.newLinkedHashMap(requiredArguments.length);
        }
        if (convertedValues == null) {
            return Collections.emptyMap();
        }
        MutableConversionService conversionService = getConversionService();
        for (Argument<?> requiredArgument : requiredArguments) {
            String argumentName = requiredArgument.getName();
            Object val = argumentValues.get(argumentName);
            if (val == null) {
                if (!requiredArgument.isDeclaredNullable()) {
                    throw new BeanInstantiationException(resolutionContext, "Missing bean argument [" + requiredArgument + "] for type: " + beanDefinition.getBeanType().getName() + ". Required arguments: " + ArrayUtils.toString(requiredArguments));
                }
            } else {
                Object convertedValue;
                if (matchesDeclaredType(val, requiredArgument)) {
                    convertedValue = val;
                } else {
                    convertedValue = conversionService.convert(val, requiredArgument).orElseThrow(() ->
                        new BeanInstantiationException(resolutionContext, "Invalid bean argument [" + requiredArgument + "]. Cannot convert object [" + val + "] to required type: " + requiredArgument.getType())
                    );
                }
                convertedValues.put(argumentName, convertedValue);
            }
        }
        return convertedValues;
    }

    /**
     * Fall back method to attempt to find a candidate for the given definitions.
     *
     * @param beanType   The bean type
     * @param qualifier  The qualifier
     * @param candidates The candidates, always more than 1
     * @param <T>        The generic time
     * @return The concrete bean definition
     */
    protected <T> BeanDefinition<T> findConcreteCandidate(Class<T> beanType,
                                                          @Nullable Qualifier<T> qualifier,
                                                          Collection<BeanDefinition<T>> candidates) {
        if (qualifier instanceof AnyQualifier) {
            return candidates.iterator().next();
        } else {
            throw new NonUniqueBeanException(beanType, candidates.iterator());
        }
    }

    private void processParallelBeans() {
        if (!eagerBeansEnabled || !beanDefinitionProvider.hasParallelBeans()) {
            return;
        }
        Thread thread = new Thread(this::discoverParallelBeans, PARALLEL_BEAN_DISCOVERY_THREAD);
        // a daemon thread cannot keep the JVM alive if condition evaluation below blocks
        thread.setDaemon(true);
        parallelBeanDiscoveryThread.set(thread);
        thread.start();
    }

    private void discoverParallelBeans() {
        try {
            runParallelBeanDiscovery();
        } catch (Exception e) {
            // the discovery thread is the last handler for its own failures. the definitions are
            // iterated lazily, so a condition that throws fails in the loop header rather than in
            // the guarded body below, and would otherwise vanish with the thread
            LOG.error("Parallel bean discovery failed: {}", e.getMessage(), e);
        } finally {
            // there is nothing left to join: drop the reference rather than hold a terminated
            // thread, and its thread locals, for as long as the context runs. only this thread's
            // own registration is cleared, never one a later discovery has installed
            parallelBeanDiscoveryThread.compareAndSet(Thread.currentThread(), null);
        }
    }

    private void runParallelBeanDiscovery() {
        Iterable<BeanDefinition<Object>> parallelBeans = beanDefinitionProvider.getParallelBeans(this);
        Collection<BeanDefinition<Object>> parallelDefinitions = new ArrayList<>(20);
        for (BeanDefinition<Object> beanDefinition : parallelBeans) {
            if (isParallelStartupAborted()) {
                return;
            }
            try {
                loadEagerBeans(beanDefinition, parallelDefinitions);
            } catch (Throwable e) {
                LOG.error("Parallel Bean definition [{}{}{}]", beanDefinition.getName(), MSG_COULD_NOT_BE_LOADED, e.getMessage(), e);
                if (isShutdownOnError(beanDefinition)) {
                    stopFromParallelWorker();
                    return;
                }
            }
        }

        filterReplacedBeans(parallelDefinitions);

        for (BeanDefinition<Object> beanDefinition : parallelDefinitions) {
            if (isParallelStartupAborted()) {
                return;
            }
            submitParallelInitialization(beanDefinition);
        }
        parallelDefinitions.clear();
    }

    /**
     * Submits a parallel bean initialization, tracking it so that {@link #stop()} can wait for it.
     *
     * @param beanDefinition The definition to initialize
     */
    @SuppressWarnings("java:S1181") // an Error from a bean constructor must still honour shutdownOnError; it is logged, not swallowed
    private void submitParallelInitialization(BeanDefinition<Object> beanDefinition) {
        ParallelInitialization task = new ParallelInitialization();
        // register before submitting so that a task can never run unobserved by stop()
        parallelInitializationTasks.add(task);
        if (isParallelStartupAborted()) {
            completeParallelInitialization(task);
            return;
        }
        try {
            ForkJoinPool.commonPool().execute(() -> {
                currentParallelInitialization.set(task);
                try {
                    initializeParallelBean(beanDefinition);
                } catch (Throwable e) {
                    LOG.error("Parallel Bean definition [{}{}{}]", beanDefinition.getName(), MSG_COULD_NOT_BE_LOADED, e.getMessage(), e);
                    if (isShutdownOnError(beanDefinition)) {
                        stopFromParallelWorker();
                    }
                } finally {
                    currentParallelInitialization.remove();
                    completeParallelInitialization(task);
                }
            });
        } catch (Throwable e) {
            completeParallelInitialization(task);
            throw e;
        }
    }

    private void completeParallelInitialization(ParallelInitialization task) {
        // count down before removing, so that a task is only ever absent from the set once its
        // latch has fired. the other order leaves a window where the set looks empty to a waiter
        // that has not yet taken this task's latch
        task.completed.countDown();
        parallelInitializationTasks.remove(task);
    }

    private void initializeParallelBean(BeanDefinition<Object> beanDefinition) {
        if (isParallelStartupAborted()) {
            // shutdown began before this bean was created: never register it in the first place
            return;
        }
        List<BeanRegistration<Object>> registrations = new ArrayList<>(1);
        initializeEagerBean(beanDefinition, registrations::add);
        if (isShuttingDown()) {
            // shutdown began while this bean was being constructed. stop() waits for in-flight
            // initializations, so normally it will have seen these registrations; if it timed out
            // waiting they landed too late for the destruction pass and are destroyed here instead
            for (BeanRegistration<Object> registration : registrations) {
                destroyLateParallelBean(registration);
            }
        }
    }

    private void destroyLateParallelBean(BeanRegistration<Object> registration) {
        try {
            // only destroy a registration that is still active, so a bean the destruction pass
            // already picked up is not destroyed twice
            BeanRegistration<Object> active = singletonScope.findBeanRegistration(registration.beanDefinition);
            if (active != null) {
                destroyBean(active);
            }
        } catch (Exception e) {
            LOG.error("Error destroying parallel bean [{}] registered after the context was stopped: {}", registration.beanDefinition.getName(), e.getMessage(), e);
        }
    }

    private static boolean isShutdownOnError(BeanDefinition<?> beanDefinition) {
        return beanDefinition.getAnnotationMetadata().booleanValue(Parallel.class, "shutdownOnError").orElse(true);
    }

    /**
     * @return Whether parallel startup work should stop because the context is shutting down or has
     * already been shut down
     */
    private boolean isParallelStartupAborted() {
        return Thread.currentThread().isInterrupted() || isShuttingDown();
    }

    /**
     * @return Whether the context is shutting down or has already been shut down
     */
    private boolean isShuttingDown() {
        return terminating.get() || (!running.get() && !initializing.get());
    }

    /**
     * Stops the context from a parallel startup worker. The worker is one of the threads
     * {@link #stop()} waits for, so it must not trigger a shutdown that is already under way.
     */
    private void stopFromParallelWorker() {
        if (terminating.get()) {
            return;
        }
        stop();
    }

    /**
     * Waits for the parallel startup work to finish, so that {@link #stop()} does not race the
     * registration of parallel singletons. Bounded: a blocked discovery or initialization delays
     * shutdown by at most {@link #PARALLEL_SHUTDOWN_TIMEOUT_MS}.
     */
    private void awaitParallelStartupTermination() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PARALLEL_SHUTDOWN_TIMEOUT_MS);
        Thread discoveryThread = parallelBeanDiscoveryThread.getAndSet(null);
        if (discoveryThread != null && discoveryThread.isAlive() && discoveryThread != Thread.currentThread()) {
            discoveryThread.interrupt();
            try {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                discoveryThread.join(Math.max(1, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (discoveryThread.isAlive() && LOG.isWarnEnabled()) {
                LOG.warn("Parallel bean discovery thread [{}] did not terminate within {}ms of the context being stopped", discoveryThread.getName(), PARALLEL_SHUTDOWN_TIMEOUT_MS);
            }
        }

        ParallelInitialization ownTask = currentParallelInitialization.get();
        if (ownTask != null) {
            // this shutdown was triggered from within a parallel initialization; that task cannot
            // complete until stop() returns, so waiting for it would deadlock
            parallelInitializationTasks.remove(ownTask);
        }
        while (true) {
            Iterator<ParallelInitialization> it = parallelInitializationTasks.iterator();
            if (!it.hasNext()) {
                return;
            }
            ParallelInitialization task = it.next();
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || !task.await(remaining)) {
                if (LOG.isWarnEnabled()) {
                    LOG.warn("{} parallel bean initialization(s) did not complete within {}ms of the context being stopped", parallelInitializationTasks.size(), PARALLEL_SHUTDOWN_TIMEOUT_MS);
                }
                return;
            }
            parallelInitializationTasks.remove(task);
        }
    }

    /**
     * An in-flight parallel bean initialization, tracked so that {@link #stop()} can wait for it.
     */
    private static final class ParallelInitialization {

        private final CountDownLatch completed = new CountDownLatch(1);

        /**
         * @param timeoutNanos How long to wait
         * @return Whether the initialization finished within the given time
         */
        private boolean await(long timeoutNanos) {
            try {
                return completed.await(timeoutNanos, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private <T> void filterReplacedBeans(Collection<BeanDefinition<T>> candidates) {
        if (candidates.size() > 1) {
            List<BeanDefinition<T>> replacements = new ArrayList<>(2);
            for (BeanDefinition<T> candidate : candidates) {
                if (candidate.getReplacesDefinition() != null) {
                    replacements.add(candidate);
                }
            }
            if (!replacements.isEmpty()) {
                candidates.removeIf(definition -> checkIfReplacementExists(replacements, definition));
            }
        }
    }

    private <T> boolean checkIfReplacementExists(List<BeanDefinition<T>> replacements,
                                                 BeanDefinition<T> definitionToBeReplaced) {
        for (BeanDefinition<T> replacement : replacements) {
            if (isReplacedBy(definitionToBeReplaced, replacement, replacements)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a bean replaces another. Beans can match each other's {@link io.micronaut.context.annotation.Replaces}
     * in a cycle, when one replaces another that replaces a supertype of both. A bean does not replace a bean of such
     * a cycle that names a narrower target. If a cycle remains without those then no bean of it names the narrower
     * target, so its beans remain alongside each other rather than removing each other.
     *
     * @param definition   The bean that may be replaced
     * @param replacement  The bean that may replace it
     * @param replacements All the beans that declare a replacement
     * @param <T>          The bean type
     * @return True if the definition is replaced by the replacement
     */
    private <T> boolean isReplacedBy(BeanDefinition<T> definition,
                                     BeanDefinition<T> replacement,
                                     List<BeanDefinition<T>> replacements) {
        return replacesExplicitly(replacement, definition, replacements) &&
            !isReachable(definition, replacement, replacements, (from, to) -> replacesExplicitly(from, to, replacements));
    }

    private <T> boolean replacesExplicitly(BeanDefinition<T> replacement,
                                           BeanDefinition<T> definition,
                                           List<BeanDefinition<T>> replacements) {
        if (!matchesReplacement(replacement, definition)) {
            return false;
        }
        boolean namesNarrowerTarget = definition.getReplacesDefinition() instanceof DefaultReplacesDefinition<T> narrower
            && replacement.getReplacesDefinition() instanceof DefaultReplacesDefinition<T> wider
            && narrower.isNarrowerThan(wider);
        return !namesNarrowerTarget || !isReachable(definition, replacement, replacements, this::matchesReplacement);
    }

    private <T> boolean matchesReplacement(BeanDefinition<T> replacement, BeanDefinition<T> definition) {
        ReplacesDefinition<T> replaces = replacement.getReplacesDefinition();
        return replaces != null &&
            definition.isCanBeReplaced() &&
            isNotTheSameDefinition(replacement, definition) &&
            isNotTheTargetOfProxy(replacement, definition) &&
            replaces.replaces(replacement, definition);
    }

    private <T> boolean isReachable(BeanDefinition<T> from,
                                    BeanDefinition<T> target,
                                    List<BeanDefinition<T>> replacements,
                                    BiPredicate<BeanDefinition<T>, BeanDefinition<T>> edge) {
        Deque<BeanDefinition<T>> pending = new ArrayDeque<>();
        Set<BeanDefinition<T>> visited = new HashSet<>();
        pending.add(from);
        visited.add(from);
        while (!pending.isEmpty()) {
            BeanDefinition<T> current = pending.poll();
            for (BeanDefinition<T> next : replacements) {
                if (!visited.contains(next) && edge.test(current, next)) {
                    if (next.equals(target)) {
                        return true;
                    }
                    visited.add(next);
                    pending.add(next);
                }
            }
        }
        return false;
    }

    /**
     * Filters the candidates by the qualifier, for which a bean that replaces another also satisfies the qualifiers
     * declared by the bean it replaces. The qualifier is compared with those declared qualifiers rather than with the
     * replaced bean, so a replacement does not take on anything else about it, such as its type arguments. Candidates
     * have already had replaced beans removed, so those are looked up again, and only when a candidate that does not
     * qualify could have replaced one.
     *
     * @param beanType   The bean type
     * @param qualifier  The qualifier
     * @param candidates The candidates, without replaced beans
     * @param <T>        The bean type
     * @return The candidates that satisfy the qualifier
     */
    private <T> Collection<BeanDefinition<T>> filterQualified(Argument<T> beanType,
                                                              Qualifier<T> qualifier,
                                                              Collection<BeanDefinition<T>> candidates) {
        Collection<BeanDefinition<T>> qualified = qualifier.filterQualified(beanType.getType(), candidates);
        if (qualified.size() == candidates.size()) {
            return qualified;
        }
        boolean replacementPresent = false;
        for (BeanDefinition<T> candidate : candidates) {
            if (candidate.getReplacesDefinition() != null && !qualified.contains(candidate)) {
                replacementPresent = true;
                break;
            }
        }
        if (!replacementPresent) {
            return qualified;
        }
        Set<BeanDefinition<T>> definitions = findDefinitionsIncludingReplaced(beanType);
        List<BeanDefinition<T>> replacements = new ArrayList<>(2);
        Deque<BeanDefinition<T>> replaced = new ArrayDeque<>();
        for (BeanDefinition<T> definition : definitions) {
            if (definition.getReplacesDefinition() != null) {
                replacements.add(definition);
            }
            if (!candidates.contains(definition)) {
                Qualifier<T> declaredQualifier = definition.getDeclaredQualifier();
                if (declaredQualifier != null && declaredQualifier.contains(qualifier)) {
                    replaced.add(definition);
                }
            }
        }
        Set<BeanDefinition<T>> result = new LinkedHashSet<>(qualified);
        Set<BeanDefinition<T>> visited = new HashSet<>(replaced);
        while (!replaced.isEmpty()) {
            BeanDefinition<T> definition = replaced.poll();
            for (BeanDefinition<T> replacement : replacements) {
                if (isReplacedBy(definition, replacement, replacements)) {
                    if (candidates.contains(replacement)) {
                        result.add(replacement);
                    } else if (visited.add(replacement)) {
                        replaced.add(replacement);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Finds the definitions of a type before replaced beans are removed. These are the raw definitions, without the
     * expansion of {@link io.micronaut.context.annotation.EachProperty} and
     * {@link io.micronaut.context.annotation.EachBean} that candidates have, so a qualifier that such a bean only gets
     * dynamically is not inherited by its replacement.
     *
     * @param beanType The bean type
     * @param <T>      The bean type
     * @return The definitions
     */
    private <T> Set<BeanDefinition<T>> findDefinitionsIncludingReplaced(Argument<T> beanType) {
        Set<BeanDefinition<T>> definitions = new LinkedHashSet<>();
        Argument<T> lookupBeanType = resolveBeanLookupArgument(beanType);
        for (Argument<T> type : lookupBeanType.equals(beanType) ? List.of(beanType) : List.of(beanType, lookupBeanType)) {
            Predicate<BeanDefinition<T>> predicate = candidate -> !candidate.isAbstract() && isInjectableCandidate(type, candidate);
            beanDefinitionProvider.getBeanDefinitions(this, type, null, predicate).forEach(definitions::add);
        }
        return definitions;
    }

    private <T> boolean isNotTheSameDefinition(BeanDefinition<T> replacingCandidate, BeanDefinition<T> definitionToBeReplaced) {
        if (replacingCandidate instanceof BeanDefinitionDelegate<T> beanDefinitionDelegate) {
            replacingCandidate = beanDefinitionDelegate.getDelegate();
        }
        if (definitionToBeReplaced instanceof BeanDefinitionDelegate<T> beanDefinitionDelegate) {
            definitionToBeReplaced = beanDefinitionDelegate.getDelegate();
        }
        return replacingCandidate != definitionToBeReplaced;
    }

    private <T> boolean isNotTheTargetOfProxy(BeanDefinition<T> replacingCandidate, BeanDefinition<T> definitionToBeReplaced) {
        return !(replacingCandidate.isProxy()
            && replacingCandidate instanceof ProxyBeanDefinition<T> proxyBeanDefinition &&
            proxyBeanDefinition.getTargetDefinitionType() == definitionToBeReplaced.getClass());
    }

    private <T> void doInjectAndInitialize(BeanResolutionContext resolutionContext, T instance, BeanDefinition<T> beanDefinition) {
        if (beanDefinition instanceof InjectableBeanDefinition<T> injectableBeanDefinition) {
            injectableBeanDefinition.inject(resolutionContext, this, instance);
            if (beanDefinition instanceof InitializingBeanDefinition<T> initializingBeanDefinition) {
                initializingBeanDefinition.initialize(resolutionContext, this, instance);
            }
        } else {
            throw new BeanContextException(MSG_BEAN_DEFINITION + beanDefinition + "] doesn't support injection!");
        }
    }

    private void loadEagerBeans(BeanDefinition<Object> beanDefinition, Collection<BeanDefinition<Object>> collector) {
        try (BeanResolutionContext resolutionContext = newResolutionContext(beanDefinition, null)) {
            if (beanDefinition.isEnabled(this, resolutionContext)) {
                collector.add(beanDefinition);
            }
        }
    }

    private void initializeEagerBean(BeanDefinition<Object> beanDefinition) {
        initializeEagerBean(beanDefinition, null);
    }

    @SuppressWarnings("unchecked")
    private void initializeEagerBean(BeanDefinition<Object> beanDefinition, @Nullable Consumer<BeanRegistration<Object>> registrationConsumer) {
        if (beanDefinition.isIterable() || beanDefinition.hasStereotype(ConfigurationReader.class.getName())) {
            Set<BeanDefinition<Object>> beanCandidates = new HashSet<>(5);

            collectIterableBeans(
                null,
                beanDefinition,
                beanCandidates,
                Argument.OBJECT_ARGUMENT
            );
            for (BeanDefinition beanCandidate : beanCandidates) {
                BeanRegistration<Object> registration = intializeEagerBean(
                    null,
                    beanCandidate,
                    beanCandidate.asArgument(),
                    beanCandidate.hasAnnotation(Context.class) ? null : beanDefinition.getDeclaredQualifier()
                );
                if (registrationConsumer != null) {
                    registrationConsumer.accept(registration);
                }
            }

        } else {
            BeanRegistration<Object> registration = intializeEagerBean(null, beanDefinition, beanDefinition.asArgument(), null);
            if (registrationConsumer != null) {
                registrationConsumer.accept(registration);
            }
        }
    }

    /**
     * Resolve the {@link BeanRegistration} by an argument and a qualifier.
     *
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param throwNoSuchBean   Throw if it doesn't exist
     * @param <T>               The type
     * @return The bean registration
     */
    @Nullable
    private <T> BeanRegistration<T> resolveBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                            Argument<T> beanType,
                                                            @Nullable Qualifier<T> qualifier,
                                                            boolean throwNoSuchBean) {
        // allow injection the bean context
        final Class<T> beanClass = beanType.getType();
        if (isContextInterface(beanClass)) {
            @SuppressWarnings("unchecked")
            BeanDefinition<T> def = (BeanDefinition<T>) new DefaultRuntimeBeanDefinition<>(
                Argument.of(beanClass),
                ctx -> (T) this,
                null,
                null,
                true,
                null,
                ReflectionUtils.EMPTY_CLASS_ARRAY,
                java.util.Collections.emptyMap(),
                new DefaultRuntimeBeanDefinition.InjectionPointSpec[0]
            );
            return BeanRegistration.of(this, BeanIdentifier.of(beanClass.getName()), def, (T) this);
        }
        if (beanClass == BeanDependencyResolver.class && qualifier == null) {
            if (resolutionContext == null || resolutionContext.getPath().isEmpty()) {
                throw new BeanContextException("BeanDependencyResolver must be injected into a managed bean");
            }
            @SuppressWarnings("unchecked")
            BeanRegistration<T> resolver = (BeanRegistration<T>) createRegistration(resolutionContext,
                Argument.of(BeanDependencyResolver.class), null, dependencyResolverDefinition, true);
            if (dependencyGraph != null && resolver.bean() instanceof DefaultBeanDependencyResolver dependencyResolver) {
                // what the bean later resolves or creates through the resolver is the bean's, as an injection would be
                dependencyResolver.owner(dependencyGraph.ownerOf(resolutionContext), true);
            }
            return resolver;
        }
        if (beanClass == InterceptionTarget.class) {
            // any qualifier is ignored: the qualifier of an enclosing @EachBean is carried to the interceptor
            @SuppressWarnings("unchecked")
            BeanRegistration<T> target = (BeanRegistration<T>) provideInterceptionTarget(resolutionContext, throwNoSuchBean);
            return target;
        }
        if (InjectionPoint.class.isAssignableFrom(beanClass)) {
            return provideInjectionPoint(resolutionContext, beanType, qualifier, throwNoSuchBean);
        }
        BeanKey<T> beanKey = new BeanKey<>(beanType, qualifier);

        if (LOG.isTraceEnabled()) {
            LOG.trace("Looking up existing bean for key: {}", beanKey);
        }

        BeanRegistration<T> inFlightBeanRegistration = resolutionContext != null ? resolutionContext.getInFlightBean(beanKey) : null;
        if (inFlightBeanRegistration != null) {
            return inFlightBeanRegistration;
        }

        // Fast singleton lookup
        BeanRegistration<T> beanRegistration = singletonScope.findCachedSingletonBeanRegistration(beanKey);
        if (beanRegistration != null) {
            // the cache holds the singletons registered explicitly, including those adopted from a registration that
            // was: a bean that receives one of them depends on it as on any singleton, or recreating it would leave the
            // bean holding the destroyed instance
            recordDependency(resolutionContext, beanRegistration.beanDefinition, qualifier);
            return beanRegistration;
        }

        BeanRegistration<T> lookedUp = isTraced() ? null : singletonScope.findLookedUpSingleton(beanKey, beanDefinitionsEpoch.get());
        if (lookedUp != null) {
            // a plain singleton a full lookup of the key resolved, recorded as that lookup would record it
            recordDependency(resolutionContext, lookedUp.beanDefinition, qualifier);
            return lookedUp;
        }

        if (!configured.get()) {
            // the bean definitions are unavailable before configuration and are reset on stop;
            // fail with the lifecycle error rather than an NPE from the definition lookup
            assertContextState();
        }

        // read before the candidates: an index entry that raced a registration carries an obsolete epoch
        long epoch = beanDefinitionsEpoch.get();
        // the singleton cache was probed above: go straight to the candidates
        Optional<BeanDefinition<T>> concreteCandidate = findConcreteCandidate(resolutionContext, beanKey, true);

        BeanRegistration<T> registration;

        if (concreteCandidate.isPresent()) {
            BeanDefinition<T> definition = concreteCandidate.get();
            Argument<T> resolvedBeanType = resolveCandidateBeanType(beanType, definition);

            if (definition.isContainerType() && beanClass != definition.getBeanType()) {
                throw new NonUniqueBeanException(beanClass, Collections.singletonList(definition).iterator());
            }
            registration = resolveBeanRegistration(resolutionContext, definition, resolvedBeanType, qualifier);
            if (registration.bean == null) {
                registration = resolveNullBeanRegistration(beanType, resolvedBeanType, registration);
            } else if (resolvedBeanType == beanType && !isTraced() && isPlainSingleton(definition, registration, qualifier)) {
                // stamped with the epoch read before the candidates: a lookup made after a registration rejects it
                singletonScope.indexLookup(beanKey, registration, epoch, MAX_CACHED_CANDIDATES);
            }
        } else {
            registration = null;
        }
        if (registration == null && throwNoSuchBean) {
            throw newNoSuchBeanException(resolutionContext, beanType, qualifier, null);
        }
        if (registration != null && registration.bean == null && throwNoSuchBean && !isNullableBeanDefinition(registration.beanDefinition)) {
            throw newNoSuchBeanException(resolutionContext, beanType, qualifier, null);
        }
        return registration;
    }

    private <T> Argument<T> resolveCandidateBeanType(Argument<T> requestedBeanType, BeanDefinition<T> beanDefinition) {
        if (beanResolutionCustomizer.isCandidateBean(requestedBeanType, beanDefinition)) {
            return requestedBeanType;
        }
        Argument<T> lookupBeanType = resolveBeanLookupArgument(requestedBeanType);
        if (!lookupBeanType.equals(requestedBeanType) && beanResolutionCustomizer.isCandidateBean(lookupBeanType, beanDefinition)) {
            return lookupBeanType;
        }
        return requestedBeanType;
    }

    @SuppressWarnings("unchecked")
    private <T> BeanRegistration<T> resolveNullBeanRegistration(Argument<T> beanType,
                                                                Argument<T> resolvedBeanType,
                                                                BeanRegistration<T> registration) {
        Optional<?> resolvedNullBean = beanResolutionCustomizer.resolveNullBean(beanType, resolvedBeanType, registration.beanDefinition);
        if (resolvedNullBean.isPresent()) {
            return BeanRegistration.of(this, registration.identifier, registration.beanDefinition, (T) resolvedNullBean.get());
        }
        return registration;
    }

    private static boolean isNullableBeanDefinition(BeanDefinition<?> beanDefinition) {
        return beanDefinition.getAnnotationMetadata().hasStereotype(io.micronaut.core.annotation.AnnotationUtil.NULLABLE);
    }

    private void assertContextState() {
        if (!this.running.get() && !this.initializing.get()) {
            // resolving against a context in the wrong lifecycle state, including a stale
            // reference held across shutdown, is what IllegalStateException means in the JDK
            throw new IllegalStateException("Cannot resolve beans until the context is running");
        }
    }

    /**
     * Whether the type is one of the interfaces this context implements and resolves as itself, compared by
     * identity: a hash set probe of the class was a fifth of a cached singleton lookup.
     */
    private boolean isContextInterface(Class<?> type) {
        return (type == BeanContext.class
            || type == ApplicationContext.class
            || type == BeanLocator.class
            || type == BeanDefinitionRegistry.class
            || type == PropertyResolver.class
            || type == WatchableBeanContext.class
            || type == AnnotationMetadataResolver.class
            || type == ExecutionHandleLocator.class
            || type == ValueResolver.class
            || type == PropertyPlaceholderResolver.class) && type.isInstance(this);
    }

    /**
     * Trigger a no such bean exception. Subclasses can improve the exception with downstream diagnosis as necessary.
     *
     * @param <T>               The type of the bean
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param message           A message to use
     * @return A no such bean exception
     */
    @Internal
    protected <T> NoSuchBeanException newNoSuchBeanException(
        @Nullable BeanResolutionContext resolutionContext,
        Argument<T> beanType,
        @Nullable Qualifier<T> qualifier,
        @Nullable String message) {
        if (message != null) {
            return new NoSuchBeanException(beanType, qualifier, message);
        } else {
            String disabledMessage = resolveDisabledBeanMessage(resolutionContext, beanType, qualifier);

            if (disabledMessage != null) {
                return new NoSuchBeanException(beanType, qualifier, disabledMessage);
            } else {
                return new NoSuchBeanException(beanType, qualifier);
            }
        }
    }

    /**
     * Resolves the message to use for a disabled bean.
     *
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The bean type
     * @return The message or null if none exists
     */
    @Nullable
    protected <T> String resolveDisabledBeanMessage(@Nullable BeanResolutionContext resolutionContext, Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        StringBuilder stringBuilder = new StringBuilder();
        resolveDisabledBeanMessage("", stringBuilder, java.util.Objects.requireNonNullElse(CachedEnvironment.getProperty("line.separator"), System.lineSeparator()), resolutionContext, beanType, qualifier);
        return stringBuilder.isEmpty() ? null : stringBuilder.toString();
    }

    @Internal
    final <T> void resolveDisabledBeanMessage(String linePrefix,
                                              StringBuilder messageBuilder,
                                              String lineSeparator,
                                              @Nullable BeanResolutionContext resolutionContext,
                                              Argument<T> beanType,
                                              @Nullable Qualifier<T> qualifier) {
        if (linePrefix.length() == 10) {
            // Break possible cyclic dependencies
            return;
        }

        for (Map.Entry<String, List<String>> entry : disabledConfigurations.entrySet()) {
            String pkg = entry.getKey();
            if (beanType.getTypeName().startsWith(pkg + ".")) {
                messageBuilder.append(lineSeparator)
                    .append(linePrefix)
                    .append("* [")
                    .append(beanType.getTypeString(true))
                    .append("] is disabled because it is within the package [")
                    .append(pkg)
                    .append("] which is disabled due to bean requirements: ")
                    .append(lineSeparator);
                for (String failure : entry.getValue()) {
                    messageBuilder
                        .append(linePrefix)
                        .append(" - ")
                        .append(failure)
                        .append(lineSeparator);
                }
                messageBuilder.setLength(messageBuilder.length() - lineSeparator.length());
                return;
            }
        }

        Collection<BeanDefinition<T>> beanDefinitions = collectBeanCandidates(
            resolutionContext,
            beanType,
            false,
            beanDefinitionProvider.getDisabledBeans(this).stream().<BeanDefinition<T>>mapMulti((disabledBean, consumer) -> {
                if (beanResolutionCustomizer.isCandidateBean(beanType, disabledBean)) {
                    consumer.accept((BeanDefinition<T>) disabledBean);
                }
            }).toList()
        ).stream()
            .sorted(Comparator.comparing(BeanDefinition::getName))
            .toList();
        if (qualifier != null) {
            beanDefinitions = qualifier.filterQualified(beanType.getType(), beanDefinitions);
        }

        if (!beanDefinitions.isEmpty()) {
            for (BeanDefinition<T> beanDefinition : beanDefinitions) {
                messageBuilder
                    .append(lineSeparator)
                    .append(linePrefix)
                    .append("* [").append(beanDefinition.asArgument().getTypeString(true));
                if (!beanDefinition.getBeanType().equals(beanType.getType())) {
                    messageBuilder.append("] a candidate of [")
                        .append(beanType.getTypeString(true));
                }
                messageBuilder.append("] is disabled because:")
                    .append(lineSeparator);
                if (beanDefinition instanceof DisabledBean<T> disabledBean) {
                    for (String failure : disabledBean.reasons()) {
                        messageBuilder
                            .append(linePrefix)
                            .append(" - ")
                            .append(failure)
                            .append(lineSeparator);
                        String prefix = "No bean of type [";
                        if (failure.startsWith(prefix)) {
                            ClassUtils.forName(failure.substring(prefix.length(), failure.indexOf("]")), classLoader)
                                .ifPresent(beanClass -> {
                                    messageBuilder.setLength(messageBuilder.length() - lineSeparator.length());
                                    resolveDisabledBeanMessage(linePrefix + " ",
                                        messageBuilder,
                                        lineSeparator,
                                        resolutionContext,
                                        Argument.of(beanClass),
                                        null);
                                    messageBuilder.append(lineSeparator);
                                });
                        }
                    }
                    messageBuilder.setLength(messageBuilder.length() - lineSeparator.length());
                }
            }
        }
    }

    private <T> @Nullable BeanRegistration<T> provideInjectionPoint(@Nullable BeanResolutionContext resolutionContext,
                                                                    Argument<T> beanType,
                                                                    @Nullable Qualifier<T> qualifier,
                                                                    boolean throwNoSuchBean) {
        final BeanResolutionContext.Path path = resolutionContext != null ? resolutionContext.getPath() : null;
        BeanResolutionContext.Segment<?, ?> injectionPointSegment = null;
        if (path != null) {
            final Iterator<BeanResolutionContext.Segment<?, ?>> i = path.iterator();
            if (i.hasNext()) {
                injectionPointSegment = i.next();
                BeanResolutionContext.Segment<?, ?> segment = null;
                if (i.hasNext()) {
                    segment = i.next();
                    if (segment.getDeclaringType().hasStereotype(INTRODUCTION_TYPE)) {
                        segment = i.hasNext() ? i.next() : null;
                    }
                }
                if (segment != null) {
                    T ip = (T) segment.getInjectionPoint();
                    if (ip != null && beanType.isInstance(ip)) {
                        BeanDefinition<?> declaring = segment.getDeclaringType();
                        if (declaring != null) {
                            @SuppressWarnings("unchecked") BeanDefinition<T> bd = (BeanDefinition<T>) declaring;
                            return BeanRegistration.of(this, BeanIdentifier.of(InjectionPoint.class.getName()), bd, ip);
                        }
                        if (throwNoSuchBean) {
            throw newNoSuchBeanException(resolutionContext, beanType, qualifier, "");

                        }
                        return null;
                    }
                }
            }
        }
        if (injectionPointSegment == null || !injectionPointSegment.getArgument().isNullable()) {
            throw new BeanContextException("Failed to obtain injection point. No valid injection path present in path: " + path);
        } else if (throwNoSuchBean) {
            throw newNoSuchBeanException(
                resolutionContext,
                beanType,
                qualifier,
                null
            );
        }
        return null;
    }

    /**
     * Resolve the {@link BeanRegistration} by a {@link BeanDefinition}.
     *
     * @param resolutionContext The resolution context
     * @param definition        The bean type
     * @param <T>               The type
     * @return The bean registration or {@link NoSuchBeanException}
     */
    private <T> BeanRegistration<T> resolveBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                            BeanDefinition<T> definition) {
        BeanDefinition<T> chosen = chosenDefinition(definition, null);
        return resolveBeanRegistration(resolutionContext, chosen, chosen.asArgument(), resolvedQualifier(chosen, null));
    }

    /**
     * The definition a definition the caller has chosen is resolved by. A definition of any qualifier that a lookup
     * qualified, as a lookup by a qualifier returns it, is qualified again for the given qualifier: the definition of
     * any qualifier itself is resolved. Without a qualifier this is only done for the delegate a lookup by the any
     * qualifier made, whose own qualifier is the any qualifier and which adds nothing else to the definition; a
     * delegate a lookup qualified by another qualifier, and any other delegate, such as the one of an
     * {@link io.micronaut.context.annotation.EachBean @EachBean} of a bean of any qualifier, is resolved as it is.
     *
     * @param definition The bean definition
     * @param qualifier  The qualifier the definition is resolved for, or {@code null}
     * @param <T>        The bean type
     * @return The definition to resolve
     */
    private static <T> BeanDefinition<T> chosenDefinition(BeanDefinition<T> definition, @Nullable Qualifier<T> qualifier) {
        if (definition instanceof BeanDefinitionDelegate<T> qualified
            && AnyQualifier.INSTANCE.equals(qualified.getDelegate().getDeclaredQualifier())
            && (qualifier != null || (AnyQualifier.INSTANCE.equals(qualified.getDeclaredQualifier()) && qualified.isQualifierOnly()))) {
            return qualified.getDelegate();
        }
        return definition;
    }

    /**
     * The qualifier a definition the caller has chosen is resolved for. Only a definition of any qualifier is resolved
     * for the given one, as a lookup by type with that qualifier resolves it when it picks the definition: without a
     * qualifier it is resolved as a lookup without one resolves it, and held by its scope under the plain
     * definition. Any other definition keeps its declared qualifier, the key its scope holds it by.
     *
     * @param definition The bean definition
     * @param qualifier  The qualifier the definition is resolved for, or {@code null}
     * @param <T>        The bean type
     * @return The qualifier to resolve the definition with
     */
    private static <T> @Nullable Qualifier<T> resolvedQualifier(BeanDefinition<T> definition, @Nullable Qualifier<T> qualifier) {
        Qualifier<T> declaredQualifier = definition.getDeclaredQualifier();
        return AnyQualifier.INSTANCE.equals(declaredQualifier) ? qualifier : declaredQualifier;
    }

    /**
     * Resolve the {@link BeanRegistration} by a {@link BeanDefinition}.
     *
     * @param resolutionContext The resolution context
     * @param definition        The bean type
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The type
     * @return The bean registration
     */
    private <T> BeanRegistration<T> resolveBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                            BeanDefinition<T> definition,
                                                            Argument<T> beanType,
                                                            @Nullable Qualifier<T> qualifier) {
        return resolveBeanRegistration(resolutionContext, definition, beanType, qualifier, false);
    }

    /**
     * Resolve the {@link BeanRegistration} by a {@link BeanDefinition}.
     *
     * @param resolutionContext The resolution context
     * @param definition        The bean type
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param heldRegistration  Whether a scoped bean comes back in the registration its scope stores, which carries
     *                          what was created for the bean, rather than in one built for it
     * @param <T>               The type
     * @return The bean registration
     */
    private <T> BeanRegistration<T> resolveBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                            BeanDefinition<T> definition,
                                                            Argument<T> beanType,
                                                            @Nullable Qualifier<T> qualifier,
                                                            boolean heldRegistration) {
        assertContextState();
        final boolean isScopedProxyDefinition = definition instanceof AbstractInitializableBeanDefinition<?> abstractDef
            ? abstractDef.isScopedProxyDefinition(SCOPED_PROXY_ANN)
            : definition.hasStereotype(SCOPED_PROXY_ANN);

        if (qualifier != null && AnyQualifier.INSTANCE.equals(definition.getDeclaredQualifier())) {
            // Any factory bean should be stored as a new bean definition with a qualifier
            definition = BeanDefinitionDelegate.create(definition, qualifier);
        }

        if (definition.isSingleton() && !isScopedProxyDefinition) {
            BeanRegistration<T> beanRegistration = singletonScope.findBeanRegistration(definition, beanType, qualifier);
            if (beanRegistration == null) {
                beanRegistration = singletonScope.getOrCreate(this, resolutionContext, definition, beanType, qualifier);
            }
            recordDependency(resolutionContext, beanRegistration.beanDefinition, qualifier);
            return beanRegistration;
        }

        final boolean isProxy = definition.isProxy();

        if (isProxy && isScopedProxyDefinition) {
            // AOP proxy
            Qualifier<T> q = qualifier;
            if (q == null) {
                q = definition.getDeclaredQualifier();
            }
            BeanRegistration<T> registration = createRegistration(resolutionContext, beanType, q, definition, true);
            T bean = registration.bean;
            if (bean instanceof Qualified) {
                if (q != null) {
                    ((Qualified<T>) bean).$withBeanQualifier(q);
                }
            }
            // the receiving bean holds the scoped proxy, which is what a reload must know
            recordDependency(resolutionContext, registration.beanDefinition, q);
            return registration;
        }

        CustomScope<?> customScope = findCustomScope(resolutionContext, definition, isProxy, isScopedProxyDefinition);
        if (customScope != null) {
            if (isProxy) {
                definition = getProxyTargetBeanDefinition(beanType, qualifier);
            }
            BeanRegistration<T> scoped = getOrCreateScopedRegistration(resolutionContext, customScope, qualifier, definition, heldRegistration);
            recordDependency(resolutionContext, scoped.beanDefinition, qualifier);
            return scoped;
        }
        // Unknown scope, prototype scope etc
        BeanRegistration<T> prototype = createRegistration(resolutionContext, beanType, qualifier, definition, true, false, true);
        // a prototype belongs to the bean that received it, and what the prototype received is recorded
        // under the prototype's definition, so a path through it is not lost
        recordDependency(resolutionContext, prototype.beanDefinition, qualifier);
        return prototype;
    }

    private <T> BeanRegistration<T> intializeEagerBean(@Nullable BeanResolutionContext resolutionContext,
                                                       BeanDefinition<T> definition,
                                                       Argument<T> beanType,
                                                       @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> beanRegistration = singletonScope.findBeanRegistration(definition, beanType, qualifier);
        if (beanRegistration != null) {
            return beanRegistration;
        }
        return singletonScope.getOrCreate(this, resolutionContext, definition, beanType, qualifier);
    }

    @Nullable
    private <T> CustomScope<?> findCustomScope(@Nullable BeanResolutionContext resolutionContext,
                                               BeanDefinition<T> definition,
                                               boolean isProxy,
                                               boolean isScopedProxyDefinition) {
        Optional<Class<? extends Annotation>> scope = definition.getScope();
        if (scope.isPresent()) {
            Class<? extends Annotation> scopeAnnotation = scope.get();
            if (scopeAnnotation == Prototype.class) {
                // a prototype bean has no lifecycle of its own, so a scope declared on the
                // injection point (such as @InjectScope) still applies to it
                return findInjectionPointDeclaredScope(resolutionContext, definition);
            }
            CustomScope<?> customScope = customScopeRegistry.findScope(scopeAnnotation).orElse(null);
            if (customScope != null) {
                return customScope;
            }
        } else {
            Optional<String> scopeName = definition.getScopeName();
            if (scopeName.isPresent()) {
                String scopeAnnotation = scopeName.get();
                if (Prototype.class.getName().equals(scopeAnnotation)) {
                    // a prototype bean has no lifecycle of its own, so a scope declared on the
                    // injection point (such as @InjectScope) still applies to it
                    return findInjectionPointDeclaredScope(resolutionContext, definition);
                }
                CustomScope<?> customScope = customScopeRegistry.findScope(scopeAnnotation).orElse(null);
                if (customScope != null) {
                    return customScope;
                }
            }
        }

        CustomScope<?> injectionPointScope = findInjectionPointDeclaredScope(resolutionContext, definition);
        if (injectionPointScope != null) {
            return injectionPointScope;
        }

        if (!isScopedProxyDefinition || !isProxy) {
            return customScopeRegistry.findDeclaredScope(definition).orElse(null);
        }
        return null;
    }

    @Nullable
    private CustomScope<?> findInjectionPointDeclaredScope(@Nullable BeanResolutionContext resolutionContext,
                                                           @Nullable BeanDefinition<?> definition) {
        if (resolutionContext != null) {
            BeanResolutionContext.Segment<?, ?> currentSegment = resolutionContext
                .getPath()
                .currentSegment()
                .orElse(null);
            if (currentSegment != null) {
                if (definition != null && isFactoryOf(definition, currentSegment.getDeclaringType())) {
                    // the bean is the factory that produces the segment's bean rather than an injection point of
                    // it, and a scope declared on the produced bean does not apply to its factory. Applying it
                    // would resolve the factory through the very scope that is creating the produced bean,
                    // re-entering that scope for a second bean while the first is still being created.
                    return null;
                }
                Argument<?> argument = currentSegment.getArgument();
                return customScopeRegistry.findDeclaredScope(argument).orElse(null);
            }
        }
        return null;
    }

    /**
     * Whether the given definition is the factory the produced bean's definition declares its factory method on.
     *
     * @param definition   The definition being resolved
     * @param producedBean The definition of the bean the current segment produces
     * @return True if the definition is the factory of the produced bean
     */
    private static boolean isFactoryOf(BeanDefinition<?> definition, @Nullable BeanDefinition<?> producedBean) {
        return producedBean != null && producedBean.getDeclaringType().orElse(null) == definition.getBeanType();
    }

    private <T> BeanRegistration<T> getOrCreateScopedRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                                  CustomScope<?> registeredScope,
                                                                  @Nullable Qualifier<T> qualifier,
                                                                  BeanDefinition<T> definition,
                                                                  boolean heldRegistration) {
        BeanKey<T> beanKey = new BeanKey<>(definition.asArgument(), qualifier);
        AtomicReference<BeanRegistration<T>> created = heldRegistration ? new AtomicReference<>() : null;
        T bean = registeredScope.getOrCreate(
            new ScopedBeanCreationContext<>(resolutionContext, beanKey, qualifier, definition, created)
        );
        if (created != null) {
            // the scope hands back the bean alone: the registration it stores is the one created above, or on a hit
            // the one it finds for the bean
            BeanRegistration<T> registration = created.get();
            if (registration != null && registration.bean == bean) {
                return registration;
            }
            Optional<BeanRegistration<T>> stored = registeredScope.findBeanRegistration(bean);
            if (stored.isPresent()) {
                return stored.get();
            }
        }
        return BeanRegistration.of(this, beanKey, definition, bean);
    }

    @Internal
    final <T> BeanRegistration<T> createRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                     Argument<T> beanType,
                                                     @Nullable Qualifier<T> qualifier,
                                                     BeanDefinition<T> definition,
                                                     boolean dependent) {
        return createRegistration(resolutionContext, beanType, qualifier, definition, dependent, false, false);
    }

    final <T> BeanRegistration<T> createFreshRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                         BeanDefinition<T> definition) {
        BeanRegistration<T> registration = createRegistration(resolutionContext, definition.asArgument(), definition.getDeclaredQualifier(),
            definition, resolutionContext != null, true, true);
        if (dependencyGraph != null) {
            // what the fresh instance received is recorded under its definition as it is created; a singleton's
            // fresh instance shares those edges with the scoped one, so destroying either must not forget them
            dependencyGraph.freshCreated(registration);
        }
        return registration;
    }

    /**
     * Records that the owner of a resolver received a bean through it, as the bean's injection would have been.
     *
     * @param owner The owner, or null when the graph is not recorded or the resolver has none
     * @param registration The received registration
     */
    final void recordOwnedDependency(DefaultBeanDependencyGraph.@Nullable Owner owner, BeanRegistration<?> registration) {
        if (dependencyGraph != null && owner != null) {
            dependencyGraph.recordOwned(owner, registration.getBeanDefinition());
        }
    }

    /**
     * Whether the context records a {@link BeanDependencyGraph}.
     *
     * @return True when bean dependencies are tracked
     */
    final boolean isTrackingBeanDependencies() {
        return dependencyGraph != null;
    }

    /**
     * Records, when the graph is recorded, that the bean being created received the given bean at the current
     * injection point. A provider is recorded as what it resolves: an edge, marked lazy, to each definition its type
     * argument and qualifier select, since every provider of a kind shares one definition that names no target.
     *
     * @param resolutionContext The resolution context of the receiving bean
     * @param received The definition of the received bean
     * @param qualifier The qualifier the bean was resolved with
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void recordDependency(@Nullable BeanResolutionContext resolutionContext, BeanDefinition<?> received, @Nullable Qualifier<?> qualifier) {
        DefaultBeanDependencyGraph graph = dependencyGraph;
        if (graph == null || resolutionContext == null) {
            return;
        }
        BeanDefinition<?> target = received instanceof BeanDefinitionDelegate<?> delegate ? delegate.getDelegate() : received;
        if (target instanceof AbstractProviderDefinition<?>) {
            Argument provided = DefaultBeanDependencyGraph.providedArgument(resolutionContext);
            // a provider of Object names no target: every bean would be a candidate
            Collection<? extends BeanDefinition<?>> candidates = provided != null && provided.getType() != Object.class
                ? getBeanDefinitions(provided, (Qualifier) providerQualifier(resolutionContext, qualifier))
                : List.of();
            // a provider resolves through this context on every call, whatever it resolves today: with no candidate
            // to name, the lazy edge goes to the provider itself, so that holding it is still recorded
            graph.recordProvided(resolutionContext, candidates.isEmpty() ? List.of(received) : candidates);
            return;
        }
        graph.record(resolutionContext, received);
    }

    /**
     * The qualifier a provider resolves under, as {@link AbstractProviderDefinition} decides it: the qualifier it was
     * looked up with, or for a provider injected into an iterable bean without one, the name the resolution carries.
     *
     * @param resolutionContext The resolution context injecting the provider
     * @param qualifier The qualifier the provider was looked up with
     * @return The qualifier the provider resolves under
     */
    private static @Nullable Qualifier<?> providerQualifier(BeanResolutionContext resolutionContext, @Nullable Qualifier<?> qualifier) {
        if (qualifier != null) {
            return qualifier;
        }
        BeanResolutionContext.Segment<?, ?> segment = resolutionContext.getPath().currentSegment().orElse(null);
        Object name = resolutionContext.getAttribute(Named.class.getName());
        return name != null && segment != null && segment.getDeclaringType().isIterable() ? Qualifiers.byName(name.toString()) : null;
    }

    @SuppressWarnings("java:S1181") // A failed creation is traced whatever failed it, then rethrown
    private <T> BeanRegistration<T> createRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                      Argument<T> beanType,
                                                      @Nullable Qualifier<T> qualifier,
                                                      BeanDefinition<T> definition,
                                                      boolean dependent,
                                                      boolean customizeNull,
                                                      boolean ownLifecycle) {
        if (resolutionContext instanceof AbstractBeanResolutionContext abstractContext && abstractContext.isLazyProxyTarget()) {
            // The context is retained by a lazy proxy, which resolves its target through it on every call. Create
            // the bean in a copy, so that the created bean is not recorded as a dependent of the retained context
            // and the resolution path is not shared by concurrent calls.
            resolutionContext = resolutionContext.copy();
        }
        try (BeanResolutionContext context = newResolutionContext(definition, resolutionContext)) {
            AbstractBeanResolutionContext traced = traceCreation(context, definition, beanType, qualifier);
            if (traced == null) {
                return createRegistrationInContext(context, beanType, qualifier, definition, dependent, customizeNull, ownLifecycle);
            }
            BeanRegistration<T> registration;
            try {
                registration = createRegistrationInContext(context, beanType, qualifier, definition, dependent, customizeNull, ownLifecycle);
            } catch (RuntimeException | Error e) {
                traced.traceCreationFailed(definition, e);
                throw e;
            }
            traced.traceCreationEnd(definition);
            return registration;
        }
    }

    /**
     * Starts tracing the creation of a bean, if the context is traced.
     *
     * @param context The resolution context of the creation
     * @param definition The definition of the bean
     * @param beanType The type the bean is created for
     * @param qualifier The qualifier the bean is created for
     * @return The traced context, which the caller ends the creation with, or null when it is not traced
     */
    private static <T> @Nullable AbstractBeanResolutionContext traceCreation(BeanResolutionContext context,
                                                                            BeanDefinition<T> definition,
                                                                            Argument<T> beanType,
                                                                            @Nullable Qualifier<T> qualifier) {
        if (context instanceof AbstractBeanResolutionContext traced && traced.isTraced()) {
            traced.traceCreationStart(definition, resolveCreatedBeanType(beanType, qualifier));
            return traced;
        }
        return null;
    }

    private static <T> Argument<T> resolveCreatedBeanType(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        if (qualifier instanceof TypeArgumentQualifier<T> taq) {
            Class<?>[] typeArguments = taq.getTypeArguments();
            return Argument.of(
                beanType.getType(),
                beanType.getAnnotationMetadata(),
                typeArguments
            );
        }
        return beanType;
    }

    @SuppressWarnings({"unchecked", "NullAway"}) // Nullable factory definitions may produce a registration without an instance.
    private <T> BeanRegistration<T> createRegistrationInContext(BeanResolutionContext context,
                                                               Argument<T> beanType,
                                                               @Nullable Qualifier<T> qualifier,
                                                               BeanDefinition<T> definition,
                                                               boolean dependent,
                                                               boolean customizeNull,
                                                               boolean ownLifecycle) {
        final BeanResolutionContext.Path path = context.getPath();
        final boolean isNewPath = path.isEmpty();
        if (isNewPath) {
            path.pushBeanCreate(definition, resolveCreatedBeanType(beanType, qualifier));
        }
        try {
            AbstractBeanResolutionContext creatingContext = context instanceof AbstractBeanResolutionContext creating ? creating : null;
            BeanCreationState previousCreation = creatingContext == null ? null : creatingContext.creationState;
            BeanCreationState creation = creatingContext == null
                ? new BeanCreationState(definition, List.of()) : creatingContext.beginCreation(definition);
            try {
                List<BeanRegistration<?>> parentDependentBeans = context.popDependentBeans();
                BeanRegistration<T> beanRegistration;
                try {
                    T bean;
                    if (definition instanceof InstantiatableBeanDefinition<T> instantiatableBeanDefinition) {
                        bean = resolveByBeanFactory(context, instantiatableBeanDefinition, qualifier, Collections.emptyMap());
                    } else {
                        throw new BeanInstantiationException("BeanDefinition doesn't support creating a new instance of the bean");
                    }
                    InterceptorCandidates interceptorCandidates;
                    try {
                        interceptorCandidates = creation.lifecycleInterceptorCandidates();
                        if (context.getAttribute(BeanResolutionContext.INTERCEPTOR_REGISTRATIONS) instanceof Map<?, ?> registrations) {
                            Object value = registrations.remove(definition);
                            if (value instanceof List<?> list) {
                                interceptorCandidates = new InterceptorCandidates.Resolved((List) list);
                            }
                        }
                    } catch (RuntimeException | Error e) {
                        // the creation the instance began ends here, failed, as postBeanCreated would have ended it
                        watches.endCreation(definition, null);
                        throw e;
                    }
                    T created = bean;
                    bean = postBeanCreated(context, definition, beanType, qualifier, bean);
                    if (customizeNull && bean == null) {
                        bean = (T) beanResolutionCustomizer.resolveNullBean(beanType, beanType, definition).orElse(null);
                    }

                    BeanRegistration<?> dependentFactoryBean = context.getAndResetDependentFactoryBean();
                    if (dependentFactoryBean != null) {
                        destroyBean(dependentFactoryBean);
                    }
                    Qualifier<T> registrationQualifier = qualifier;
                    if (registrationQualifier == null) {
                        // a definition of any qualifier resolved without one is held under no qualifier, which the
                        // registration is identified by too, or a custom scope could not remove it by it
                        registrationQualifier = resolvedQualifier(definition, null);
                    }
                    BeanKey<T> beanKey = new BeanKey<>(beanType, registrationQualifier);
                    List<BeanRegistration<?>> dependentBeans = context.getAndResetDependentBeans();
                    BeanDisposingRegistration<T> disposing = new BeanDisposingRegistration<>(this, beanKey, definition, bean,
                        dependentBeans, interceptorCandidates, creation.dependencies, ownLifecycle);
                    if (dependencyGraph != null && created != bean) {
                        // a listener replaced the instance: a development context retains the one it received
                        disposing.setBeforeListeners(created);
                    }
                    beanRegistration = disposing;
                } catch (RuntimeException | Error e) {
                    destroyDependentsOfFailedBean(context, e);
                    destroyCreatedBeans(creation.dependencies.takeDependents(), e);
                    context.pushDependentBeans(parentDependentBeans);
                    throw e;
                }
                if (definition instanceof ProxyBeanDefinition<?> proxyDefinition
                    && context instanceof AbstractBeanResolutionContext creating
                    && beanRegistration instanceof BeanDisposingRegistration<T> disposingRegistration) {
                    // the context a lazy proxy retains holds what is created with the target it caches
                    disposingRegistration.setProxyTargetContext(creating.takeLazyProxyTargetCopy(proxyDefinition.getTargetDefinitionType()));
                }
                context.pushDependentBeans(parentDependentBeans);
                if (dependent) {
                    context.addDependentBean(beanRegistration);
                }
                return beanRegistration;
            } finally {
                if (creatingContext != null) {
                    creatingContext.creationState = previousCreation;
                }
            }
        } finally {
            if (isNewPath) {
                path.close();
            }
        }
    }

    /**
     * Destroys the objects created for a bean whose creation failed: its dependents, and its factory bean when the
     * factory is not a singleton.
     *
     * <p>Nothing else would destroy them. They are owned by the registration of the bean, which is never created, and
     * the resolution context that collected them is either discarded or goes on to collect the dependents of the bean
     * whose creation this one is nested in. The dependents are destroyed as the dependents of a destroyed bean are,
     * in the reverse of the order they were created in, and the factory bean as it is once a bean has been created.
     * A failure to destroy one of them is added to the failure of the creation.</p>
     *
     * @param context The resolution context of the failed creation
     * @param failure The failure of the creation
     */
    @SuppressWarnings("java:S1181") // Factory cleanup Errors must not replace the original creation failure.
    private void destroyDependentsOfFailedBean(BeanResolutionContext context, Throwable failure) {
        BeanRegistration<?> dependentFactoryBean = context.getAndResetDependentFactoryBean();
        destroyCreatedBeans(context.getAndResetDependentBeans(), failure);
        if (dependentFactoryBean != null) {
            try {
                destroyBean(dependentFactoryBean);
            } catch (RuntimeException | Error e) {
                if (failure != e) {
                    failure.addSuppressed(e);
                }
            }
        }
    }

    /**
     * Find a concrete candidate for the given qualifier.
     *
     * @param beanType       The bean type
     * @param qualifier      The qualifier
     * @param throwNonUnique Whether to throw an exception if the bean is not found
     * @param <T>            The bean generic type
     * @return The concrete bean definition candidate
     */
    @SuppressWarnings({"unchecked", "rawtypes", "java:S2789"}) // performance optimization
    private <T> Optional<BeanDefinition<T>> findConcreteCandidate(@Nullable BeanResolutionContext resolutionContext,
                                                                  Argument<T> beanType,
                                                                  @Nullable Qualifier<T> qualifier,
                                                                  boolean throwNonUnique) {
        if (beanType.getType() == Object.class && qualifier == null) {
            return Optional.empty();
        }
        return findConcreteCandidate(resolutionContext, new BeanKey<>(beanType, qualifier), throwNonUnique);
    }

    /**
     * Find a concrete candidate for a lookup key, which the caller already made.
     *
     * @param resolutionContext The resolution context
     * @param beanKey           The lookup key
     * @param throwNonUnique    Whether to throw an exception if several candidates match
     * @param <T>               The bean generic type
     * @return The concrete bean definition candidate
     */
    @SuppressWarnings({"unchecked", "rawtypes", "java:S2789"}) // performance optimization
    private <T> Optional<BeanDefinition<T>> findConcreteCandidate(@Nullable BeanResolutionContext resolutionContext,
                                                                  BeanKey<T> beanKey,
                                                                  boolean throwNonUnique) {
        if (beanKey.beanType.getType() == Object.class && beanKey.qualifier == null) {
            return Optional.empty();
        }
        if (!throwNonUnique) {
            // the rarer lookup that settles for no candidate when several match keeps a cache of its own
            Optional beanDefinition = beanConcreteCandidateNonUniqueCache.get(beanKey);
            if (beanDefinition == null) {
                long epoch = beanDefinitionsEpoch.get();
                beanDefinition = findConcreteCandidateNoCache(resolutionContext, beanKey.beanType, beanKey.qualifier, false);
                cacheCandidate(beanConcreteCandidateNonUniqueCache, beanKey, beanDefinition, epoch);
            }
            return beanDefinition;
        }
        Optional beanDefinition = beanConcreteCandidateCache.get(beanKey);
        if (beanDefinition == null) {
            long epoch = beanDefinitionsEpoch.get();
            beanDefinition = findConcreteCandidateNoCache(
                resolutionContext,
                beanKey.beanType,
                beanKey.qualifier,
                true);
            cacheCandidate(beanConcreteCandidateCache, beanKey, beanDefinition, epoch);
        }
        return beanDefinition;
    }

    /**
     * @return Whether a tracer follows the resolutions, which then all take the full lookup
     */
    private boolean isTraced() {
        return combinedTracer != null || customTracer != null;
    }

    /**
     * Whether the next lookup of the same key may return the registration without a full lookup: a singleton, neither
     * a scoped proxy nor a container type, whose registration is the one its definition holds. The full lookup that
     * selected it reported any ambiguity, and a registration of a definition moves the epoch the entry is checked against.
     * An {@code @Any} factory bean looked up by a qualifier is the delegate made for that qualifier, and an
     * {@code @EachBean} member or a runtime definition is held by its identity, as a lookup may select another
     * instance of the same definition.
     */
    private boolean isPlainSingleton(BeanDefinition<?> definition, BeanRegistration<?> registration, @Nullable Qualifier<?> qualifier) {
        if (!definition.isSingleton() || definition.isContainerType() || definition.hasStereotype(SCOPED_PROXY_ANN)) {
            return false;
        }
        if (qualifier != null && AnyQualifier.INSTANCE.equals(definition.getDeclaredQualifier())) {
            return registration.beanDefinition instanceof BeanDefinitionDelegate<?> delegate
                && qualifier.equals(delegate.getDeclaredQualifier())
                && SingletonScope.isSameDefinition(delegate.getDelegate(), definition)
                && singletonScope.holds(delegate, registration);
        }
        if (definition instanceof BeanDefinitionDelegate<?> || definition instanceof RuntimeBeanDefinition<?>) {
            return singletonScope.holds(definition, registration);
        }
        return registration.beanDefinition == definition;
    }

    /**
     * Caches a lookup's answer unless the bean definitions changed since the lookup began: a registration bumps
     * the epoch before it purges the caches, so either the purge removes the answer or this check does.
     */
    private <K, V> void cacheCandidate(Map<K, V> cache, K key, V value, long epoch) {
        if (cache.size() < MAX_CACHED_CANDIDATES) {
            cache.put(key, value);
            if (beanDefinitionsEpoch.get() != epoch) {
                cache.remove(key, value);
            }
        }
    }

    private <T> Optional<BeanDefinition<T>> findConcreteCandidateNoCache(@Nullable BeanResolutionContext resolutionContext,
                                                                         Argument<T> beanType,
                                                                         @Nullable Qualifier<T> qualifier,
                                                                         boolean throwNonUnique) {

        Predicate<BeanDefinition<T>> predicate = candidate -> !candidate.isAbstract() && isInjectableCandidate(beanType, candidate);
        Collection<BeanDefinition<T>> candidates = findBeanCandidates(resolutionContext, beanType, true, predicate);
        Optional<BeanDefinition<T>> beanDefinition = pickOneBean(beanType, qualifier, throwNonUnique, candidates);
        if (beanDefinition.isPresent()) {
            return beanDefinition;
        }
        Argument<T> lookupBeanType = resolveBeanLookupArgument(beanType);
        if (!lookupBeanType.equals(beanType)) {
            Predicate<BeanDefinition<T>> lookupPredicate = candidate -> !candidate.isAbstract() && isInjectableCandidate(lookupBeanType, candidate);
            candidates = findBeanCandidates(resolutionContext, lookupBeanType, true, lookupPredicate);
            return pickOneBean(lookupBeanType, qualifier, throwNonUnique, candidates);
        }
        return Optional.empty();
    }

    private <T> Optional<BeanDefinition<T>> findProxyTargetNoCache(@Nullable BeanResolutionContext resolutionContext,
                                                                   Argument<T> beanType,
                                                                   @Nullable Qualifier<T> qualifier) {

        // TODO: Improve
        List<BeanDefinition<Object>> targetProxyBeans = CollectionUtils.iterableToList(beanDefinitionProvider.getTargetProxyBeans(this));
        Collection<BeanDefinition<T>> candidates = collectBeanCandidates(
            resolutionContext,
            beanType,
            true,
            targetProxyBeans.stream().<BeanDefinition<T>>mapMulti((beanDefinition, consumer) -> {
                if (beanResolutionCustomizer.isCandidateBean(beanType, beanDefinition) || isTypedProxyTargetOf(beanType, beanDefinition)) {
                    consumer.accept((BeanDefinition<T>) beanDefinition);
                }
            }).toList()
        );
        return pickOneBean(beanType, qualifier, false, candidates);
    }

    /**
     * A proxy looks its target up by the target's class, which a target restricted to the types it exposes is no
     * candidate of. Such a target is still the one of its class whose type arguments the lookup names.
     */
    private static boolean isTypedProxyTargetOf(Argument<?> beanType, BeanDefinition<?> beanDefinition) {
        Class<?> beanClass = beanType.getType();
        Set<Class<?>> exposedTypes = beanDefinition.getExposedTypes();
        if (beanDefinition.getBeanType() != beanClass || exposedTypes.isEmpty() || exposedTypes.contains(beanClass)) {
            return false;
        }
        Argument<?>[] requestedArguments = beanType.getTypeParameters();
        if (requestedArguments.length == 0) {
            return true;
        }
        List<Argument<?>> candidateArguments = beanDefinition.getTypeArguments(beanClass);
        if (candidateArguments.size() != requestedArguments.length) {
            return false;
        }
        for (int i = 0; i < requestedArguments.length; i++) {
            Argument<?> requested = requestedArguments[i];
            Argument<?> candidate = candidateArguments.get(i);
            if (!requested.isAssignableFrom(candidate.getType())
                && !(candidate.isTypeVariable() && candidate.isAssignableFrom(requested.getType()))) {
                return false;
            }
        }
        return true;
    }

    private <T> Optional<BeanDefinition<T>> pickOneBean(Argument<T> beanType,
                                                        @Nullable Qualifier<T> qualifier,
                                                        boolean throwNonUnique,
                                                        Collection<BeanDefinition<T>> candidates) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        if (qualifier != null) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Qualifying bean [{}] for qualifier: {} ", beanType.getName(), qualifier);
            }
            candidates = filterQualified(beanType, qualifier, candidates);
            if (candidates.isEmpty()) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("No qualifying beans of type [{}] found for qualifier: {} ", beanType.getName(), qualifier);
                }
                return Optional.empty();
            }
        }
        BeanDefinition<T> definition;
        if (candidates.size() == 1) {
            definition = candidates.iterator().next();
        } else {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Searching for @Primary for type [{}] from candidates: {} ", beanType.getName(), candidates);
            }
            definition = lastChanceResolve(beanType, qualifier, throwNonUnique, candidates);
        }
        if (LOG.isDebugEnabled() && definition != null) {
            if (qualifier != null) {
                LOG.debug("Found concrete candidate [{}] for type: {} {} ", definition, qualifier, beanType.getName());
            } else {
                LOG.debug("Found concrete candidate [{}] for type: {} ", definition, beanType.getName());
            }
        }
        return Optional.ofNullable(definition);
    }

    @Override
    public final <T> List<BeanDefinition<T>> selectAmong(@Nullable Argument<T> beanType, Collection<BeanDefinition<T>> candidates) {
        Objects.requireNonNull(candidates, "Candidates cannot be null");
        return BeanSelection.select(beanType, null, candidates, beanResolutionCustomizer);
    }

    @Nullable
    private <T> BeanDefinition<T> lastChanceResolve(Argument<T> beanType,
                                                    @Nullable Qualifier<T> qualifier,
                                                    boolean throwNonUnique,
                                                    Collection<BeanDefinition<T>> candidates) {
        List<BeanDefinition<T>> remaining = BeanSelection.select(beanType, qualifier, candidates, beanResolutionCustomizer);
        if (remaining.size() == 1) {
            BeanDefinition<T> bean = remaining.get(0);
            LOG.debug("Picked bean {} with the highest precedence for type {} and qualifier {}", bean, beanType, qualifier);
            return bean;
        }
        List<BeanDefinition<T>> considered = BeanSelection.primaryCandidates(candidates);
        boolean allSecondary = considered.stream().allMatch(candidate -> candidate.hasDeclaredStereotype(Secondary.class));
        if (allSecondary) {
            throw new NonUniqueBeanException(beanType.getType(), considered.iterator());
        }
        if (throwNonUnique) {
            return findConcreteCandidate(beanType.getType(), qualifier, remaining);
        }
        return null;
    }

    private void readAllBeanConfigurations() {
        if (beanConfigurations.isEmpty()) {
            Iterable<BeanConfiguration> beanConfigurations = resolveBeanConfigurations();
            for (BeanConfiguration beanConfiguration : beanConfigurations) {
                registerConfiguration(beanConfiguration);
            }
        }
    }

    private void configureAndStartContext() {
        // each start runs the startup pass again, which needs what the legacy listener gives the processors it creates;
        // without eager beans the startup pass does not run
        givenByLegacyListener = eagerBeansEnabled ? Collections.synchronizedMap(new IdentityHashMap<>()) : null;
        registerConversionService();
        configureContextInternal();
        initializeEventListeners();
        wrapAdoptedRegistrations();
        destroyRejectedRetainedRegistrations();
        initializeTypeConverters();
        initializeContext();
    }

    /**
     * Stops the context, destroying every singleton except those the given predicate accepts, which
     * are returned instead so that a new context can {@link ApplicationContextBuilder#retainedRegistrations(Collection) adopt}
     * them. No {@code @PreDestroy} method runs and no destruction event is published for a retained bean.
     *
     * <p>For a development launcher restarting the application: a connection pool or a client survives
     * the restart, and the beans that depend on it are created again on top of it. The launcher is
     * responsible for retaining only beans whose classes and dependencies are not being replaced, which
     * the {@link BeanDependencyGraph} tells it. When the graph is recorded, the singletons a retained bean
     * holds are retained with it, since it keeps them anyway, and a bean is not retained at all when it or
     * one of them is a proxy or a {@link CustomScope}, or holds a {@link BeanProvider}, a {@code Provider}, a proxy,
     * the context, its environment, its event publisher or its conversion service, because those would keep resolving
     * through this stopped context, or keep the instances its scopes created; without the graph the predicate answers
     * for all of that.
     * When the graph is recorded, a bean that a {@link io.micronaut.context.event.BeanCreatedEventListener} replaced,
     * by a wrapper that may hold this context, is retained as the listeners received it; the wrapper is dropped, neither
     * destroyed nor announced. The adopting context runs its own listeners on every retained bean, as the bean's
     * creation would have, so a listener that configures what it receives must be idempotent.
     * Whoever holds the returned registrations destroys them eventually, through the context that adopted
     * them or {@link #destroyBean(BeanRegistration)}.</p>
     *
     * @param retain Which singleton registrations to keep alive
     * @return The retained registrations, in no particular order
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public Collection<BeanRegistration<?>> stopRetaining(Predicate<BeanRegistration<?>> retain) {
        ArgumentUtils.requireNonNull("retain", retain);
        return stopRetaining(new PredicateRetentionCriteria(retain));
    }

    /**
     * The criteria of {@link #stopRetaining(Predicate)}, which know of no configuration change: a configuration bean a
     * retained bean holds is retained with it, as any other bean it holds.
     *
     * @param retain Which singleton registrations to keep alive
     */
    private record PredicateRetentionCriteria(Predicate<BeanRegistration<?>> retain) implements RetentionCriteria {
        @Override
        public boolean retain(BeanRegistration<?> registration) {
            return retain.test(registration);
        }

        @Override
        public Set<String> observedConfigurationPrefixes(BeanRegistration<?> registration) {
            return Set.of();
        }
    }

    /**
     * Stops the context as {@link #stopRetaining(Predicate)} does, retaining the singletons the criteria
     * {@link RetentionCriteria#retain(BeanRegistration) retain}. A configuration bean, one of
     * {@link io.micronaut.context.annotation.ConfigurationProperties}, {@link io.micronaut.context.annotation.EachProperty}
     * or another {@link ConfigurationReader}, that a retained bean holds does not keep it from being retained when its
     * prefix is one of the prefixes {@link RetentionCriteria#observedConfigurationPrefixes(BeanRegistration) whose change releases} the
     * retained bean, or under one: the configuration bean is not retained, the next context creates its own, and the
     * retained bean keeps what it copied from it, which stays valid until a change under that prefix releases the
     * bean. A retained bean must therefore not keep its configuration bean, only its values. A configuration bean
     * under another prefix, held by the retained bean or by any singleton or prototype of its closure, such as the
     * factory that produced it, is observed: it is left out of the closure as well, and the bean is released when the
     * criteria say the change behind the restart {@link RetentionCriteria#touches(String) touched} its prefix, the
     * entry's own for an {@link io.micronaut.context.annotation.EachProperty} entry. The prefixes the criteria name
     * thus only need to cover what the bean reads outside configuration beans, such as a raw property value.
     *
     * @param criteria Which singleton registrations to keep alive
     * @return The retained registrations, in no particular order
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public synchronized Collection<BeanRegistration<?>> stopRetaining(RetentionCriteria criteria) {
        ArgumentUtils.requireNonNull("criteria", criteria);
        retainedOnStop.clear();
        retentionCriteria.set(criteria);
        try {
            stop();
        } catch (RuntimeException | Error failure) {
            // A failure of the bean context's own stop has destroyed what it would have returned, before its reset. What
            // is left here was retained by a stop that succeeded, and is unreturned because the cleanup after it, the
            // environment's stop of an application context, failed: the context is reset by then, so these are destroyed
            // without the destruction listeners, which it no longer has.
            retentionCriteria.set(null);
            retainedOnStopBeans = Set.of();
            for (BeanRegistration<?> registration : retainedOnStop) {
                runRecordingFailure(() -> destroyBean(registration), failure);
            }
            retainedOnStop.clear();
            throw failure;
        } finally {
            retentionCriteria.set(null);
            retainedOnStopBeans = null;
        }
        List<BeanRegistration<?>> retained = List.copyOf(retainedOnStop);
        retainedOnStop.clear();
        return retained;
    }

    /**
     * Stops a context whose {@link #start()} failed, which {@link #stop()} takes for one that never ran, so that the beans
     * it created so far would stay alive. Those are destroyed as a stop destroys them.
     *
     * <p>The retained beans this context was configured with are not its own, and its failure is no reason to destroy
     * them: however far the start got, adopting them or not, each is handed back as it was given, for another context to
     * adopt, unless this context destroyed it for not being able to adopt it. No {@code @PreDestroy} method runs on
     * them. What this context made of them, a wrapper its listeners returned or the registrations it adopted them under,
     * is dropped with it, neither destroyed nor announced, and what its listeners created for them is destroyed. A failure
     * of the stop is logged, and they are handed back all the same.</p>
     *
     * <p>The same goes for a context that was configured and never started, which adopted them as it was configured. Any
     * other context is not stopped: one that was only built still has the retained beans it was configured with, and hands those
     * back, and one that started has adopted them, and hands nothing back. Must not be called while another thread starts
     * the context, whose lock this waits for.</p>
     *
     * @param retained The retained registrations this context was configured with
     * @return The retained registrations still alive and adopted by no context
     * @since 5.3.0
     */
    @Internal
    @Experimental
    public synchronized Collection<BeanRegistration<?>> stopFailedStart(Collection<BeanRegistration<?>> retained) {
        if (startFailed || !running.get() && configured.get()) {
            try {
                stopFailedStartContext(retained);
            } catch (RuntimeException | Error e) {
                // the survivors are handed back all the same: the stop does not destroy them, and its caller would not know which they are
                LOG.warn("The context that failed to start could not be stopped cleanly: {}", e.getMessage(), e);
            }
        }
        Collection<BeanRegistration<?>> unadopted = registrationsToAdopt;
        registrationsToAdopt = List.of();
        return unadopted;
    }

    /**
     * Destroys what a failed start created, and leaves the retained registrations still alive as the ones to hand back.
     *
     * @param retained The retained registrations this context was configured with
     */
    private void stopFailedStartContext(Collection<BeanRegistration<?>> retained) {
        List<BeanRegistration<?>> alive = new ArrayList<>(retained.size());
        Set<Object> kept = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BeanRegistration<?> registration : retained) {
            if (!(registration instanceof RetainedRegistration<?> given) || !given.destroyed.get()) {
                alive.add(registration);
                kept.add(registration.bean);
                kept.add(originalOf(registration).bean);
            }
        }
        for (BeanRegistration<?> registration : singletonScope.getBeanRegistrations()) {
            if (registration instanceof BeanDisposingRegistration<?> disposing && kept.contains(disposing.getBeforeListeners())) {
                kept.add(registration.bean);
            }
        }
        try {
            // what stop() takes for a context that runs, as it would have had its start not failed
            destroyCreatedBeans(createdForAdopted, null);
            createdForAdopted.clear();
            rejectedRetainedRegistrations.clear();
            startFailed = true;
            retentionCriteria.set(new PredicateRetentionCriteria(registration -> false));
            retainedOnStopBeans = kept;
            running.set(true);
            initializing.set(false);
            stop();
        } finally {
            retentionCriteria.set(null);
            retainedOnStopBeans = null;
            startFailed = false;
            terminating.set(false);
            running.set(false);
            // the stop does not destroy them, failed or not: handed back
            registrationsToAdopt = List.copyOf(alive);
        }
    }

    /**
     * Registers the singletons of a previous context this one was configured with, under this context's
     * definitions, before any bean is created, so that lookups and injections find the adopted instances.
     */
    private void adoptRetainedRegistrations() {
        Collection<BeanRegistration<?>> registrations = registrationsToAdopt;
        // adopted once: a later restart of this context must not register instances it has destroyed since
        registrationsToAdopt = List.of();
        if (registrations.isEmpty()) {
            return;
        }
        registeredRetainedDefinitions = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            adoptRetainedRegistrations(registrations);
        } finally {
            registeredRetainedDefinitions = Set.of();
        }
    }

    private void adoptRetainedRegistrations(Collection<BeanRegistration<?>> registrations) {
        // a registered instance first: an @EachBean member of it, which comes before it in the destruction order the
        // registrations follow, is only found once this context has the instance's definition
        for (BeanRegistration<?> registration : registrations) {
            BeanDefinition<?> definition = originalOf(registration).getBeanDefinition();
            if (definition instanceof BeanDefinitionDelegate<?> delegate) {
                definition = delegate.getDelegate();
            }
            if (definition instanceof RuntimeBeanDefinition<?> runtime) {
                boolean explicit = !(registration instanceof RetainedRegistration<?> retained) || retained.explicitSingleton;
                resolveAdoptedDefinition(runtime, explicit);
            }
        }
        // decided for all before any is registered: a bean whose held dependency cannot be adopted is not
        // adopted either, since it would keep holding a bean this context destroys
        Map<BeanRegistration<?>, BeanDefinition<?>> adoptable = new LinkedHashMap<>();
        List<BeanRegistration<?>> rejected = new ArrayList<>();
        for (BeanRegistration<?> registration : registrations) {
            BeanDefinition<?> definition = resolveAdoption(registration);
            if (definition != null) {
                adoptable.put(registration, definition);
            } else {
                rejected.add(registration);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (BeanRegistration<?> registration : List.copyOf(adoptable.keySet())) {
                BeanRegistration<?> rejectedDependency = rejectedDependencyOf(registration, rejected);
                if (rejectedDependency != null) {
                    if (LOG_LIFECYCLE.isWarnEnabled()) {
                        LOG_LIFECYCLE.warn("Retained bean [{}] is destroyed instead of adopted because the bean [{}] it holds cannot be adopted", registration.bean, rejectedDependency.bean);
                    }
                    adoptable.remove(registration);
                    // destroyed before the dependency it holds, as a shutdown would order them
                    rejected.add(0, registration);
                    changed = true;
                }
            }
        }
        Set<Object> adopting = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BeanRegistration<?> registration : adoptable.keySet()) {
            adopting.add(originalOf(registration).bean);
            adopting.add(registration.bean);
        }
        adoptingRetainedBeans = adopting;
        try {
            for (Map.Entry<BeanRegistration<?>, BeanDefinition<?>> entry : adoptable.entrySet()) {
                adopt(entry.getKey(), entry.getValue());
            }
        } finally {
            adoptingRetainedBeans = Set.of();
        }
        for (BeanRegistration<?> registration : rejected) {
            // as it was given: its destruction is recorded with it, for a context that then fails to hand back only what lives
            rejectedRetainedRegistrations.add(registration);
        }
    }

    private static <T> BeanRegistration<T> originalOf(BeanRegistration<T> registration) {
        return registration instanceof RetainedRegistration<T> retained ? retained.original : registration;
    }

    /**
     * The retained registration of a singleton the given bean holds that cannot be adopted, if any.
     */
    @Nullable
    private BeanRegistration<?> rejectedDependencyOf(BeanRegistration<?> registration, List<BeanRegistration<?>> rejected) {
        if (!(registration instanceof RetainedRegistration<?> retained)) {
            return null;
        }
        for (BeanDependencyGraph.BeanDependency edge : retained.dependencies) {
            if (edge.lazy()) {
                continue;
            }
            for (BeanRegistration<?> candidate : rejected) {
                // the carried edges name the definitions of the stopped context, as the registrations do
                if (originalOf(candidate).beanDefinition == edge.dependency()) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * The definition this context adopts the retained bean under, or null when it cannot: there is no
     * definition for it here, or this context already holds another instance under it.
     */
    @Nullable
    private <T> BeanDefinition<T> resolveAdoption(BeanRegistration<T> registration) {
        BeanRegistration<T> original = originalOf(registration);
        BeanDefinition<T> definition = resolveAdoptedDefinition(original.getBeanDefinition());
        if (definition == null) {
            if (LOG_LIFECYCLE.isWarnEnabled()) {
                LOG_LIFECYCLE.warn("Retained bean [{}] has no definition in this context and is destroyed instead of adopted", original.bean);
            }
            return null;
        }
        BeanRegistration<T> existing = singletonScope.findBeanRegistration(definition);
        if (existing == null) {
            // an instance supplied to this context's builder is registered under a runtime definition of its own
            existing = singletonScope.findBeanRegistration(definition, definition.asArgument(), definition.getDeclaredQualifier());
        }
        if (existing != null && existing.bean != original.bean) {
            // this context already holds a bean under the definition, supplied to its builder: what was chosen
            // for this context wins over what the previous one had, and the retained bean is destroyed
            if (LOG_LIFECYCLE.isWarnEnabled()) {
                LOG_LIFECYCLE.warn("Retained bean [{}] is displaced by the bean [{}] this context already holds and is destroyed", original.bean, existing.bean);
            }
            return null;
        }
        return definition;
    }

    /**
     * Destroys the retained beans this context could not adopt, once the bean event listeners exist so
     * that their destruction is announced like any other.
     */
    private void destroyRejectedRetainedRegistrations() {
        if (rejectedRetainedRegistrations.isEmpty() && adoptedRetainedBeans.isEmpty()) {
            return;
        }
        List<BeanRegistration<?>> rejected = List.copyOf(rejectedRetainedRegistrations);
        rejectedRetainedRegistrations.clear();
        Set<Object> adopted = adoptedRetainedBeans;
        adoptedRetainedBeans = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> destroyed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BeanRegistration<?> registration : rejected) {
            // an instance adopted under another of its registrations lives on; one rejected under several is destroyed once
            Object bean = originalOf(registration).bean;
            if (adopted.contains(bean) || !destroyed.add(bean)) {
                continue;
            }
            destroyBean(registration);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void adopt(BeanRegistration<T> registration, BeanDefinition<?> resolved) {
        BeanRegistration<T> original = originalOf(registration);
        BeanDefinition<T> definition = (BeanDefinition<T>) resolved;
        // the adopted registration keeps owning what the original owned: the prototypes it received and its
        // interceptor registrations are destroyed with it, as they would have been. They are bound to this
        // context, so the stopped one is not kept reachable through them
        List<BeanRegistration<?>> dependents = null;
        List<?> interceptorRegistrations = null;
        if (original instanceof BeanDisposingRegistration<T> disposing) {
            List<BeanRegistration<?>> owned = disposing.dependentBeans();
            dependents = rebindAll(owned);
            interceptorRegistrations = rebindInterceptors(disposing.getInterceptorCandidates().legacyRegistrations(), owned, dependents);
        }
        // a retained registration carries the instance as the listeners received it when they replaced it: that one is
        // registered, and this context's listeners run on it once they are initialized, whether or not the previous
        // context's listeners replaced it
        BeanRegistration<T> adopted = BeanRegistration.of(this, original.getIdentifier(), definition, registration.getBean(), dependents, interceptorRegistrations);
        if (adopted instanceof BeanDisposingRegistration<T> disposing && registration instanceof RetainedRegistration<T> retained) {
            // this context may never bind the configuration the bean was made from, which a later change still releases it for
            disposing.setAdoptedConfigurationPrefixes(retained.configurationPrefixes);
        }
        boolean explicit = !(registration instanceof RetainedRegistration<?> retained) || retained.explicitSingleton;
        singletonScope.registerSingletonBean(adopted, definition.getDeclaredQualifier(), explicit);
        adoptedToWrap.add(adopted);
        // the prototypes the instance owns are one set however many registrations it is adopted under
        boolean firstRegistration = adoptedRetainedBeans.add(original.bean);
        if (dependencyGraph != null && registration instanceof RetainedRegistration<T> retained) {
            for (BeanDependencyGraph.BeanDependency edge : retained.dependencies) {
                if (!firstRegistration && edge.dependent() != original.getBeanDefinition()) {
                    // the edges of the prototypes it owns, already counted once per prototype instance
                    continue;
                }
                // an edge of the bean itself, or of a prototype it owns: both ends are re-keyed to this context
                BeanDefinition<?> dependent = edge.dependent() == original.getBeanDefinition() ? definition : resolveAdoptedDefinition(edge.dependent());
                BeanDefinition<?> dependency = resolveAdoptedDefinition(edge.dependency());
                if (dependent != null && dependency != null) {
                    dependencyGraph.record(new BeanDependencyGraph.BeanDependency(dependent, dependency, edge.kind(), edge.lazy(), edge.collection()));
                }
            }
        }
        if (LOG_LIFECYCLE.isDebugEnabled()) {
            LOG_LIFECYCLE.debug("Adopted retained bean [{}] with identifier [{}]", original.bean, original.identifier);
        }
    }

    /**
     * Applies this context's bean created listeners to every adopted instance, as its creation would have: a listener
     * the application changed since the previous context applies to a retained bean too, and a wrapper bound to the
     * stopped context, such as one holding its bean locator, is made again bound to this one, around the same retained
     * instance. The listeners run on the instance they received before, never on the previous context's replacement,
     * whose state is not carried over: a listener that configures rather than replaces what it receives sees the
     * retained instance again, so it must be idempotent. Between the adoption and this, while the context is configured,
     * the instance is registered as the listeners received it, as a bean created then would be, since the listeners
     * only apply once they are initialized.
     */
    private void wrapAdoptedRegistrations() {
        if (adoptedToWrap.isEmpty()) {
            return;
        }
        List<BeanRegistration<?>> adopted = adoptedToWrap;
        adoptedToWrap = new ArrayList<>();
        boolean replaced = false;
        for (BeanRegistration<?> registration : adopted) {
            replaced |= wrapAdopted(registration);
        }
        if (replaced) {
            // a collection of beans resolved since the adoption holds the instances as they were adopted
            singletonBeanRegistrations.clear();
            singletonBeanRegistrationsByClass.clear();
        }
    }

    /**
     * @return Whether the adopted registration was replaced by one of what the listeners returned
     */
    private <T> boolean wrapAdopted(BeanRegistration<T> adopted) {
        BeanDefinition<T> definition = adopted.beanDefinition;
        if (singletonScope.findBeanRegistration(definition) != adopted) {
            // destroyed or replaced since it was adopted, by what configured this context
            return false;
        }
        T instance = adopted.bean;
        T wrapped;
        List<BeanRegistration<?>> created;
        try (BeanResolutionContext context = newResolutionContext(definition, null)) {
            try {
                // as the creation of the bean applies them: the listeners, then the validation of what they returned
                wrapped = triggerBeanCreatedEventListener(context, definition, instance, definition.asArgument(), definition.getDeclaredQualifier());
                if (definition instanceof ValidatedBeanDefinition<T> validatedBeanDefinition) {
                    wrapped = validatedBeanDefinition.validate(context, wrapped);
                }
            } catch (RuntimeException | Error e) {
                // what the listeners created for it is owned by nothing
                destroyDependentsOfFailedBean(context, e);
                throw e;
            }
            created = context.getAndResetDependentBeans();
        }
        createdForAdopted.addAll(created);
        if (wrapped == instance && created.isEmpty()) {
            return false;
        }
        List<BeanRegistration<?>> dependents = new ArrayList<>(adopted.dependentBeans());
        dependents.addAll(created);
        List<?> interceptorRegistrations = adopted instanceof BeanDisposingRegistration<T> disposing
            ? disposing.getInterceptorCandidates().legacyRegistrations() : null;
        BeanRegistration<T> registration = BeanRegistration.of(this, adopted.identifier, definition, wrapped, dependents, interceptorRegistrations);
        if (wrapped != instance && registration instanceof BeanDisposingRegistration<T> disposing) {
            // retained again as the listeners received it on the next restart
            disposing.setBeforeListeners(instance);
        }
        if (registration instanceof BeanDisposingRegistration<T> disposing) {
            disposing.setAdoptedConfigurationPrefixes(adoptedConfigurationPrefixesOf(adopted));
        }
        singletonScope.registerSingletonBean(registration, definition.getDeclaredQualifier(), singletonScope.isExplicitRegistration(adopted));
        if (LOG_LIFECYCLE.isDebugEnabled()) {
            LOG_LIFECYCLE.debug("Wrapped adopted bean [{}] again as [{}]", instance, wrapped);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private <T> RetainedRegistration<T> retainedRegistration(BeanRegistration<T> registration,
                                                             List<BeanDependencyGraph.BeanDependency> dependencies,
                                                             Set<String> configurationPrefixes,
                                                             AtomicBoolean destroyed) {
        T beforeListeners = registration instanceof BeanDisposingRegistration<T> disposing ? (T) disposing.getBeforeListeners() : null;
        return new RetainedRegistration<>(registration, dependencies, configurationPrefixes, destroyed, beforeListeners, singletonScope.isExplicitRegistration(registration));
    }

    /**
     * This context's definition for a definition of the context the bean was retained from.
     *
     * @param retained The retained definition
     * @param <T> The bean type
     * @return The definition to register the bean under, or null when this context has none for it
     */
    @Nullable
    private <T> BeanDefinition<T> resolveAdoptedDefinition(BeanDefinition<T> retained) {
        return resolveAdoptedDefinition(retained, false);
    }

    /**
     * This context's definition for a definition of the context the bean was retained from.
     *
     * @param retained The retained definition
     * @param explicit Whether the retained bean was registered explicitly, rather than created by its definition
     * @param <T> The bean type
     * @return The definition to register the bean under, or null when this context has none for it
     */
    @SuppressWarnings("unchecked")
    @Nullable
    private <T> BeanDefinition<T> resolveAdoptedDefinition(BeanDefinition<T> retained, boolean explicit) {
        if (retained instanceof RuntimeBeanDefinition<T> runtime) {
            // a registered instance: nothing generated to look up. The definition is registered here so that
            // the instance is found through every type it exposes, not only its own class
            Collection<BeanDefinition<T>> candidates = getBeanDefinitions(runtime.asArgument(), runtime.getDeclaredQualifier());
            for (BeanDefinition<T> candidate : candidates) {
                if (candidate == runtime) {
                    return retained;
                }
            }
            BeanRegistration<T> explicitHere = singletonScope.findCachedSingletonBeanRegistration(runtime.asArgument(), runtime.getDeclaredQualifier());
            if (explicitHere != null && explicitHere.beanDefinition instanceof RuntimeBeanDefinition<T>) {
                // An instance explicitly supplied to this context displaces the retained one.
                return explicitHere.beanDefinition;
            }
            BeanDefinition<T> own = explicit ? null : findOwnRuntimeDefinition(runtime, candidates);
            if (own != null) {
                // this context defines the singleton itself, as a runtime definition of the same type and qualifier:
                // the bean a definition created is adopted under that one instead of being registered next to it
                return own;
            }
            registerBeanDefinition(runtime);
            registeredRetainedDefinitions.add(runtime);
            return retained;
        }
        if (retained instanceof BeanDefinitionDelegate<T> delegate) {
            if (AnyQualifier.INSTANCE.equals(delegate.getDelegate().getDeclaredQualifier())) {
                BeanDefinition<T> template = resolveAdoptedDefinition(delegate.getDelegate(), explicit);
                return template == null ? null : BeanDefinitionDelegate.create(template, delegate.getDeclaredQualifier());
            }
            // an @EachProperty entry or an @EachBean member: this context makes its own delegate from its
            // configuration and beans, and the retained bean is registered under that one. No delegate here
            // means the entry was removed or the origin is gone, and the bean is destroyed like any other
            BeanDefinition<T> found = findBeanDefinition(delegate.asArgument(), delegate.getDeclaredQualifier())
                .filter(definition -> definition.isEnabled(this))
                .orElse(null);
            if (found == null) {
                found = findTypedDelegateDefinition(delegate);
            }
            return found != null ? found : resolveNestedEntryDefinition(delegate);
        }
        BeanDefinition<T> definition = findBeanDefinitionByDefinitionClass((Class<? extends BeanDefinition<T>>) retained.getClass()).orElse(null);
        return definition != null && definition.isEnabled(this) ? definition : null;
    }

    /**
     * The one runtime singleton definition of this context, not one registered for another retained bean, that has
     * the type and the qualifier of the retained definition.
     */
    @Nullable
    private <T> BeanDefinition<T> findOwnRuntimeDefinition(RuntimeBeanDefinition<T> runtime, Collection<BeanDefinition<T>> candidates) {
        BeanDefinition<T> own = null;
        for (BeanDefinition<T> candidate : candidates) {
            if (candidate instanceof RuntimeBeanDefinition<T>
                && candidate.isSingleton()
                && candidate.getBeanType() == runtime.getBeanType()
                && Objects.equals(candidate.getDeclaredQualifier(), runtime.getDeclaredQualifier())
                && !registeredRetainedDefinitions.contains(candidate)) {
                if (own != null) {
                    // more than one: none is the one the retained bean stands for
                    return null;
                }
                own = candidate;
            }
        }
        return own;
    }

    /**
     * This context's delegate for a retained {@code @EachBean} member or {@code @EachProperty} entry whose definition
     * restricts the types it is exposed as, with {@code @Bean(typed = ...)}, so that it is not found by its own class:
     * it is looked up by each type it exposes, and taken only when it is a delegate of the same generated definition,
     * making beans of the same class, so that another bean exposed as the same type under the same name is not taken.
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private <T> BeanDefinition<T> findTypedDelegateDefinition(BeanDefinitionDelegate<T> delegate) {
        Set<Class<?>> exposed = delegate.getExposedTypes();
        if (exposed.isEmpty() || exposed.contains(delegate.getBeanType())) {
            return null;
        }
        Class<?> generated = delegate.getTarget().getClass();
        for (Class<?> type : exposed) {
            for (BeanDefinition<Object> candidate : getBeanDefinitions((Argument<Object>) Argument.of(type), (Qualifier<Object>) delegate.getDeclaredQualifier())) {
                if (candidate instanceof BeanDefinitionDelegate<Object> found
                    && found.getTarget().getClass() == generated
                    && found.getBeanType() == delegate.getBeanType()
                    && found.isEnabled(this)) {
                    return (BeanDefinition<T>) found;
                }
            }
        }
        return null;
    }

    /**
     * This context's definition for an {@code @EachProperty} entry nested in the entry of another configuration, which
     * a lookup finds only within the configuration path of its parent: no lookup has walked that path yet while the
     * retained beans are adopted. The entry's delegate is made again from the path it was created under, over this
     * context's definition, as the walk would make it, as long as this context's configuration still has the entry. It
     * equals the delegate the walk makes later, so lookups find the adopted instance under it.
     */
    @Nullable
    private <T> BeanDefinition<T> resolveNestedEntryDefinition(BeanDefinitionDelegate<T> delegate) {
        ConfigurationPath path = delegate.getConfigurationPath().orElse(null);
        Qualifier<T> qualifier = delegate.getDeclaredQualifier();
        // only an entry of configuration nested in another's: an @EachBean member, or a top-level entry, is found by the
        // lookup when its origin or its entry is still there, and is gone otherwise
        if (path == null || qualifier == null || !path.hasDynamicSegments() || delegate.getTarget() instanceof BeanDefinitionDelegate<T>
            || !delegate.getTarget().hasStereotype(ConfigurationReader.class)
            || !(this instanceof PropertyResolver resolver) || !resolver.containsProperties(path.prefix())) {
            return null;
        }
        BeanDefinition<T> target = resolveAdoptedDefinition(delegate.getTarget());
        if (target == null) {
            return null;
        }
        BeanDefinitionDelegate<T> again = BeanDefinitionDelegate.create(target, qualifier, path.copy());
        return again.isEnabled(this) ? again : null;
    }

    @Nullable
    private List<BeanRegistration<?>> rebindAll(@Nullable List<BeanRegistration<?>> registrations) {
        if (registrations == null) {
            return null;
        }
        List<BeanRegistration<?>> rebound = new ArrayList<>(registrations.size());
        for (BeanRegistration<?> registration : registrations) {
            rebound.add(rebind(registration));
        }
        return rebound;
    }

    /**
     * Rebinds the interceptor candidates a retained bean kept. A candidate the bean also owns is the registration
     * its owned dependents were rebound to, so the adopted owner sees one registration for it, as the original did.
     */
    @Nullable
    private List<?> rebindInterceptors(@Nullable List<BeanRegistration<?>> registrations,
                                       List<BeanRegistration<?>> owned,
                                       @Nullable List<BeanRegistration<?>> reboundOwned) {
        if (registrations == null) {
            return null;
        }
        List<Object> rebound = new ArrayList<>(registrations.size());
        for (BeanRegistration<?> registration : registrations) {
            int index = indexOfIdentity(owned, registration);
            rebound.add(index >= 0 && reboundOwned != null ? reboundOwned.get(index) : rebind(registration));
        }
        return rebound;
    }

    private static int indexOfIdentity(List<BeanRegistration<?>> registrations, BeanRegistration<?> registration) {
        for (int i = 0; i < registrations.size(); i++) {
            if (registrations.get(i) == registration) {
                return i;
            }
        }
        return -1;
    }

    /**
     * A registration a retained bean owns (a prototype it received, an interceptor of its own), bound to
     * this context instead of the stopped one, under this context's definition where it has one.
     */
    @SuppressWarnings("unchecked")
    private <T> BeanRegistration<T> rebind(BeanRegistration<T> registration) {
        if (!(registration instanceof BeanDisposingRegistration<T> disposing)) {
            return registration;
        }
        if (disposing.getBean() instanceof DefaultBeanDependencyResolver && disposing.getBeanDefinition() != dependencyResolverDefinition) {
            // a resolver the bean received, or a group it opened: bound to the stopped context, and through its owner to
            // that context's graph. What it resolved stays owned, under a resolver of this context; the bean only used
            // the resolver while it was created, and a bean that kept it would hold the stopped context anyway
            List<BeanRegistration<?>> owned = rebindAll(disposing.dependentBeans());
            DefaultBeanDependencyResolver resolver = new DefaultBeanDependencyResolver(this);
            BeanRegistration<T> rebound = (BeanRegistration<T>) BeanRegistration.of(this, disposing.getIdentifier(), dependencyResolverDefinition,
                resolver, owned, null);
            // the singletons it resolved that this context adopts too, which the bean's destruction is ordered before, as
            // registrations of this context; one the stopped context destroyed is not held, it would keep that context's
            // generation reachable
            List<BeanRegistration<?>> required = new ArrayList<>();
            for (BeanRegistration<?> shared : disposing.getDependencies().requiredBeans()) {
                BeanRegistration<?> here = adoptingRetainedBeans.contains(shared.getBean()) ? sharedRegistration(shared) : null;
                if (here != null) {
                    required.add(here);
                }
            }
            resolver.dependencies.requireAll(required);
            return rebound;
        }
        BeanDefinition<T> definition = resolveAdoptedDefinition(disposing.getBeanDefinition());
        List<BeanRegistration<?>> owned = disposing.dependentBeans();
        List<BeanRegistration<?>> dependents = rebindAll(owned);
        return BeanRegistration.of(
            this,
            disposing.getIdentifier(),
            definition != null ? definition : disposing.getBeanDefinition(),
            disposing.getBean(),
            dependents,
            rebindInterceptors(disposing.getInterceptorCandidates().legacyRegistrations(), owned, dependents)
        );
    }

    /**
     * A registration of this context for a shared instance a rebound resolver orders its destruction by: the instance
     * under this context's definition, as it is adopted, without what the stopped context's registration owned. The
     * stopped context's definition is not held: it was configured with that context's environment.
     */
    @Nullable
    private <S> BeanRegistration<S> sharedRegistration(BeanRegistration<S> shared) {
        BeanDefinition<S> definition = resolveAdoptedDefinition(shared.getBeanDefinition());
        return definition == null ? null : BeanRegistration.of(this, shared.getIdentifier(), definition, shared.getBean());
    }

    /**
     * Collects what a retained bean received, and what the prototypes it owns received, since those
     * travel with it and may hold a singleton the bean therefore holds too.
     */
    private void collectDependencies(BeanRegistration<?> registration, List<BeanDependencyGraph.BeanDependency> into, Set<Object> visited) {
        if (dependencyGraph == null || !visited.add(registration)) {
            return;
        }
        into.addAll(dependencyGraph.dependenciesOf(registration.beanDefinition));
        if (registration instanceof BeanDisposingRegistration<?> disposing && !disposing.dependentBeans().isEmpty()) {
            for (BeanRegistration<?> dependent : disposing.dependentBeans()) {
                collectDependencies(dependent, into, visited);
            }
        }
    }

    /**
     * A registration {@link #stopRetaining(Predicate)} returns: the original registration, so the
     * adopting context keeps what it owned, and what the bean received, so that context's graph knows, with the
     * prefixes of the configuration it was made from, which that context may never bind.
     *
     * @param <T> The bean type
     */
    private static final class RetainedRegistration<T> extends BeanRegistration<T> implements DependentBeanProvider {
        private final BeanRegistration<T> original;
        private final List<BeanDependencyGraph.BeanDependency> dependencies;
        private final Set<String> configurationPrefixes;
        /**
         * Shared by the registrations of one instance, so a launcher destroying them all destroys it once.
         */
        private final AtomicBoolean destroyed;
        private final boolean explicitSingleton;

        RetainedRegistration(BeanRegistration<T> original, List<BeanDependencyGraph.BeanDependency> dependencies,
                             Set<String> configurationPrefixes, AtomicBoolean destroyed, @Nullable T beforeListeners, boolean explicitSingleton) {
            super(original.identifier, original.beanDefinition, beforeListeners != null ? beforeListeners : original.bean);
            this.original = original;
            this.dependencies = dependencies;
            this.configurationPrefixes = configurationPrefixes;
            this.destroyed = destroyed;
            this.explicitSingleton = explicitSingleton;
        }

        @Override
        public List<BeanRegistration<?>> dependentBeans() {
            return original instanceof DependentBeanProvider provider ? provider.dependentBeans() : List.of();
        }
    }

    protected void initializeTypeConverters() {
    }

    @SuppressWarnings("unchecked")
    private <T> Collection<BeanDefinition<T>> findBeanCandidatesInternal(@Nullable BeanResolutionContext resolutionContext, Argument<T> beanType) {
        Collection<BeanDefinition<T>> beanDefinitions = findBeanCandidatesCached(resolutionContext, beanType);
        Argument<T> lookupBeanType = resolveBeanLookupArgument(beanType);
        if (!lookupBeanType.equals(beanType)) {
            Collection<BeanDefinition<T>> lookupBeanDefinitions = findBeanCandidatesCached(resolutionContext, lookupBeanType);
            if (!lookupBeanDefinitions.isEmpty()) {
                Set<BeanDefinition<T>> merged = new LinkedHashSet<>(beanDefinitions);
                merged.addAll(lookupBeanDefinitions);
                return merged;
            }
        }
        return beanDefinitions;
    }

    @SuppressWarnings("unchecked")
    private <T> Collection<BeanDefinition<T>> findBeanCandidatesCached(@Nullable BeanResolutionContext resolutionContext, Argument<T> beanType) {
        @SuppressWarnings("rawtypes")
        Collection beanDefinitions = beanCandidateCache.get(beanType);
        if (beanDefinitions == null) {
            long epoch = beanDefinitionsEpoch.get();
            beanDefinitions = findBeanCandidates(resolutionContext, beanType, true, null);
            cacheCandidate(beanCandidateCache, beanType, beanDefinitions, epoch);
        }
        return beanDefinitions;
    }

    /**
     * Obtains the bean registration for the given type and qualifier.
     *
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The generic type
     * @return A {@link BeanRegistration}
     */
    @Internal
    public <T> BeanRegistration<T> getBeanRegistration(@Nullable BeanResolutionContext resolutionContext,
                                                       Argument<T> beanType,
                                                       @Nullable Qualifier<T> qualifier) {
        return java.util.Objects.requireNonNull(resolveBeanRegistration(resolutionContext, beanType, qualifier, true));
    }

    /**
     * Obtains the registrations of the interceptors bound to the bean a resolution context resolves for, as the bean's
     * own: a singleton or an interceptor of a custom scope from its scope, any other the instance created for the bean
     * earlier, found among its dependents, or one created now as a new dependent, marked as created to intercept it.
     *
     * @param resolutionContext The resolution context of the bean
     * @param interceptorType   The interceptor type
     * @param binding           The interceptor binding qualifier
     * @param <I>               The interceptor type
     * @return The registrations, in order
     * @see BeanResolutionContext#getInterceptorRegistrations(Argument, Qualifier)
     */
    <I> Collection<BeanRegistration<I>> getInterceptorRegistrations(AbstractBeanResolutionContext resolutionContext,
                                                                    Argument<I> interceptorType,
                                                                    @Nullable Qualifier<I> binding) {
        assertContextState();
        Collection<BeanDefinition<I>> candidates = findBeanCandidatesInternal(resolutionContext, interceptorType);
        if (!candidates.isEmpty()) {
            candidates = applyBeanResolutionFilters(resolutionContext, interceptorType, candidates);
            if (binding != null) {
                candidates = binding.filterQualified(interceptorType.getType(), candidates);
            }
        }
        boolean owned = false;
        for (BeanDefinition<I> candidate : candidates) {
            if (isUnscoped(candidate)) {
                owned = true;
                break;
            }
        }
        if (!owned) {
            // every interceptor comes from its scope, as any lookup gets it
            return getBeanRegistrations(resolutionContext, interceptorType, binding);
        }
        List<BeanRegistration<I>> registrations = new ArrayList<>(candidates.size());
        BeanDefinition<?> interceptedDefinition = resolutionContext.interceptedDefinition();
        // when the creation of one fails, the ones created before it stay the dependents of the resolution context
        for (BeanDefinition<I> candidate : candidates) {
            BeanRegistration<I> existing = isUnscoped(candidate) ? resolutionContext.findInterceptor(candidate) : null;
            if (existing != null) {
                registrations.add(existing);
            } else if (isUnscoped(candidate)) {
                int created = registrations.size();
                AbstractBeanResolutionContext.InterceptorCreation outer = resolutionContext.interceptorCreation;
                resolutionContext.interceptorCreation = interceptedDefinition == null ? null
                    : new AbstractBeanResolutionContext.InterceptorCreation(candidate, interceptedDefinition);
                try {
                    addCandidateToList(resolutionContext, candidate, interceptorType, binding, registrations);
                } finally {
                    resolutionContext.interceptorCreation = outer;
                }
                markCreatedAsInterceptors(registrations.subList(created, registrations.size()));
            } else {
                addCandidateToList(resolutionContext, candidate, interceptorType, binding, registrations);
            }
        }
        registrations.sort(OrderUtil.ORDERED_COMPARATOR);
        return registrations;
    }

    /**
     * Provides the bean the interceptor being created is created for, see {@link InterceptionTarget}.
     */
    private @Nullable BeanRegistration<InterceptionTarget> provideInterceptionTarget(@Nullable BeanResolutionContext resolutionContext,
                                                                                    boolean throwNoSuchBean) {
        BeanDefinition<?> target = resolutionContext instanceof AbstractBeanResolutionContext context
            ? context.findInterceptionTarget() : null;
        if (target == null) {
            if (throwNoSuchBean) {
                throw new NoSuchBeanException(Argument.of(InterceptionTarget.class), null,
                    "It is only available to an unscoped interceptor the container creates for an intercepted bean.");
            }
            return null;
        }
        return BeanRegistration.of(this, BeanIdentifier.of(InterceptionTarget.class.getName()), interceptionTargetDefinition,
            new DefaultInterceptionTarget(target));
    }

    private static <I> void markCreatedAsInterceptors(List<BeanRegistration<I>> created) {
        for (BeanRegistration<I> registration : created) {
            if (registration instanceof BeanDisposingRegistration<I> disposingRegistration) {
                disposingRegistration.markCreatedAsInterceptor();
            }
        }
    }

    /**
     * Destroys beans created for something that does not, or no longer, own them, the last created first.
     *
     * @param created The registrations of the beans
     * @param failure The failure they are destroyed for, which a failure to destroy one is added to as suppressed,
     *                or {@code null} to log runtime exceptions and rethrow errors after attempting all destructions
     */
    @SuppressWarnings("java:S1181") // Attempt every destruction before rethrowing an Error or suppressing it on the original failure.
    void destroyCreatedBeans(@Nullable List<BeanRegistration<?>> created, @Nullable Throwable failure) {
        if (created == null) {
            return;
        }
        Error cleanupError = null;
        for (int i = created.size() - 1; i >= 0; i--) {
            try {
                destroyDependentBean(created.get(i));
            } catch (RuntimeException | Error e) {
                if (failure != null) {
                    if (failure != e) {
                        failure.addSuppressed(e);
                    }
                } else if (e instanceof Error error) {
                    if (cleanupError == null) {
                        cleanupError = error;
                    } else if (cleanupError != error) {
                        cleanupError.addSuppressed(error);
                    }
                } else if (LOG.isErrorEnabled()) {
                    LOG.error(e.getMessage(), e);
                }
            }
        }
        if (cleanupError != null) {
            throw cleanupError;
        }
    }

    /**
     * Whether no scope holds a bean of the given definition: a prototype, one with no scope, or one of a scope
     * nothing implements, which is created for whoever asks for it.
     */
    boolean isUnscoped(BeanDefinition<?> definition) {
        if (definition.isSingleton()) {
            return false;
        }
        String scope = definition.getScopeName().orElse(null);
        return scope == null || Prototype.class.getName().equals(scope) || customScopeRegistry.findDeclaredScope(definition).isEmpty();
    }

    /**
     * Obtains the bean registrations for the given type and qualifier.
     *
     * @param resolutionContext The resolution context
     * @param beanType          The bean type
     * @param qualifier         The qualifier
     * @param <T>               The generic type
     * @return An unmodifiable collection of {@link BeanRegistration}, which may be shared with other lookups
     */
    @SuppressWarnings("unchecked")
    @Internal
    public <T> Collection<BeanRegistration<T>> getBeanRegistrations(@Nullable BeanResolutionContext resolutionContext,
                                                                    Argument<T> beanType,
                                                                    @Nullable Qualifier<T> qualifier) {
        assertContextState();
        boolean hasQualifier = qualifier != null;
        if (LOG.isDebugEnabled()) {
            if (hasQualifier) {
                LOG.debug("Resolving beans for type: {} {} ", qualifier, beanType.getTypeName());
            } else {
                LOG.debug("Resolving beans for type: {}", beanType.getTypeName());
            }
        }

        BeanKey<T> key = new BeanKey<>(beanType, qualifier);
        if (LOG.isTraceEnabled()) {
            LOG.trace("Looking up existing beans for key: {}", key);
        }
        long epoch = beanDefinitionsEpoch.get();
        long instancePurges = singletonInstancePurges.get();
        // a constructor or method excluding its own bean belongs to this resolution, not to the shared lookup key:
        // the collection is shared only when the exclusion removes no candidate of the type
        BeanDefinition<?> excludedBean = findPathExcludedBean(resolutionContext);
        Collection<BeanDefinition<T>> beanDefinitions = null;
        boolean cacheable = true;
        if (excludedBean != null) {
            beanDefinitions = findBeanCandidatesInternal(resolutionContext, beanType);
            cacheable = !excludesCandidate(excludedBean, beanDefinitions);
        }
        Collection<BeanRegistration<T>> cached;
        if (cacheable) {
            CollectionHolder<T> existing = singletonBeanRegistrations.get(key);
            if (existing != null) {
                if (existing.epoch >= epoch) {
                    cached = existing.registrations.get();
                    if (cached != null) {
                        logResolvedExistingBeanRegistrations(beanType, qualifier, cached);
                        return recordCachedDependencies(resolutionContext, cached);
                    }
                } else {
                    // resolved before the bean definitions changed: it frees its place for the answer of now
                    singletonBeanRegistrations.remove(key, existing);
                }
            }
        }

        if (beanDefinitions == null) {
            beanDefinitions = findBeanCandidatesInternal(resolutionContext, beanType);
        }
        if (!beanDefinitions.isEmpty()) {
            beanDefinitions = applyBeanResolutionFilters(resolutionContext, beanType, beanDefinitions);
            if (qualifier != null) {
                beanDefinitions = filterQualified(beanType, qualifier, beanDefinitions);
            }
        }

        Collection<BeanRegistration<T>> beanRegistrations;
        if (beanDefinitions.isEmpty()) {
            beanRegistrations = Collections.emptySet();
        } else {
            boolean allCandidatesAreSingleton = true;
            for (BeanDefinition<T> definition : beanDefinitions) {
                if (!definition.isSingleton()) {
                    allCandidatesAreSingleton = false;
                    break;
                }
            }
            CollectionHolder<T> holder = cacheable && allCandidatesAreSingleton ? holderFor(key, epoch) : null;
            if (holder != null) {
                synchronized (holder) {
                    cached = holder.registrations.get();
                    if (cached != null) {
                        logResolvedExistingBeanRegistrations(beanType, qualifier, cached);
                        return recordCachedDependencies(resolutionContext, cached);
                    }
                    Collection<BeanRegistration<T>> resolved = List.copyOf(resolveBeanRegistrations(resolutionContext, beanDefinitions, beanType, qualifier));
                    // only into a holder of the epoch the candidates were found at: a newer holder is not given an older answer
                    if (holder.epoch == epoch) {
                        holder.registrations.set(resolved);
                        boolean plainClassKey = qualifier == null
                            && beanType.getTypeParameters().length == 0
                            && beanType.getAnnotationMetadata().isEmpty();
                        if (plainClassKey && singletonBeanRegistrationsByClass.size() < MAX_CACHED_CANDIDATES) {
                            singletonBeanRegistrationsByClass.put(beanType.getType(), holder);
                        }
                        if (beanDefinitionsEpoch.get() != epoch || singletonInstancePurges.get() != instancePurges) {
                            singletonBeanRegistrations.remove(key, holder);
                            if (plainClassKey) {
                                singletonBeanRegistrationsByClass.remove(beanType.getType(), holder);
                            }
                        }
                    }
                    return resolved;
                }
            } else {
                beanRegistrations = Collections.unmodifiableList(resolveBeanRegistrations(resolutionContext, beanDefinitions, beanType, qualifier));
            }
        }
        if (LOG.isDebugEnabled() && !beanRegistrations.isEmpty()) {
            if (hasQualifier) {
                LOG.debug("Found {} bean registrations for type [{} {}]", beanRegistrations.size(), qualifier, beanType.getName());
            } else {
                LOG.debug("Found {} bean registrations for type [{}]", beanRegistrations.size(), beanType.getName());
            }
            for (BeanRegistration<?> beanRegistration : beanRegistrations) {
                LOG.debug("  {} {}", beanRegistration.definition(), beanRegistration.definition().getDeclaredQualifier());
            }
        }
        return beanRegistrations;
    }

    /**
     * The holder to resolve a collection into: the one of the key when it is of this epoch or a newer one, else a new
     * one replacing a stale holder of the key, or taking a new place while the cache is below its bound.
     *
     * @param key   The lookup key
     * @param epoch The bean definitions epoch the lookup began at
     * @param <T>   The bean type
     * @return The holder or {@code null} when the cache is full
     */
    @SuppressWarnings("unchecked")
    private <T> @Nullable CollectionHolder<T> holderFor(BeanKey<T> key, long epoch) {
        boolean hasRoom = singletonBeanRegistrations.size() < MAX_CACHED_CANDIDATES;
        return singletonBeanRegistrations.compute(key, (beanKey, current) -> {
            if (current != null && current.epoch >= epoch) {
                return current;
            }
            return current != null || hasRoom ? new CollectionHolder<T>(epoch) : null;
        });
    }

    /**
     * The bean a constructor or method being injected excludes from its own candidates, to avoid injecting the bean
     * into itself: the bean declaring the segment at the top of the path, a proxy also excluding its target.
     *
     * @param resolutionContext The resolution context
     * @return The bean or {@code null}
     */
    private static @Nullable BeanDefinition<?> findPathExcludedBean(@Nullable BeanResolutionContext resolutionContext) {
        if (resolutionContext == null) {
            return null;
        }
        BeanResolutionContext.Path path = resolutionContext.getPath();
        // the segments of a lookup point locate a provider's lookup, the bean declaring them is not in creation
        BeanResolutionContext.Segment<?, ?> segment = path instanceof AbstractBeanResolutionContext.DefaultPath defaultPath ? defaultPath.peekResolution() : path.peek();
        if (segment instanceof AbstractBeanResolutionContext.ConstructorSegment || segment instanceof AbstractBeanResolutionContext.MethodSegment) {
            return segment.getDeclaringType();
        }
        return null;
    }

    private static boolean isExcludedByPath(BeanDefinition<?> excludedBean, BeanDefinition<?> candidate) {
        return candidate.equals(excludedBean)
            || excludedBean instanceof ProxyBeanDefinition<?> proxyBeanDefinition && proxyBeanDefinition.getTargetDefinitionType().equals(candidate.getClass());
    }

    private static <T> boolean excludesCandidate(BeanDefinition<?> excludedBean, Collection<BeanDefinition<T>> candidates) {
        for (BeanDefinition<T> candidate : candidates) {
            if (isExcludedByPath(excludedBean, candidate)) {
                return true;
            }
        }
        return false;
    }

    private <T> List<BeanRegistration<T>> resolveBeanRegistrations(@Nullable BeanResolutionContext resolutionContext,
                                                                  Collection<BeanDefinition<T>> beanDefinitions,
                                                                  Argument<T> beanType,
                                                                  @Nullable Qualifier<T> qualifier) {
        List<BeanRegistration<T>> beansOfTypeList = new ArrayList<>(beanDefinitions.size());
        for (BeanDefinition<T> definition : beanDefinitions) {
            addCandidateToList(resolutionContext, definition, beanType, qualifier, beansOfTypeList);
        }
        beansOfTypeList.sort(OrderUtil.ORDERED_COMPARATOR);
        return beansOfTypeList;
    }

    /**
     * Records, when the graph is recorded, that the bean being created received each member of a cached collection,
     * as resolving the members afresh would have: the receiver that first resolved the collection is not the only one.
     *
     * @param resolutionContext The resolution context of the receiving bean
     * @param registrations The cached registrations
     * @param <T> The bean type
     * @return The registrations
     */
    private <T> Collection<BeanRegistration<T>> recordCachedDependencies(@Nullable BeanResolutionContext resolutionContext,
                                                                         Collection<BeanRegistration<T>> registrations) {
        if (dependencyGraph != null && resolutionContext != null) {
            for (BeanRegistration<T> registration : registrations) {
                recordDependency(resolutionContext, registration.beanDefinition, registration.beanDefinition.getDeclaredQualifier());
            }
        }
        return registrations;
    }

    private <T> void logResolvedExistingBeanRegistrations(Argument<T> beanType, @Nullable Qualifier<T> qualifier, Collection<BeanRegistration<T>> existing) {
        if (LOG.isDebugEnabled()) {
            if (qualifier == null) {
                LOG.debug("Found {} existing beans for type [{}]: {} ", existing.size(), beanType.getName(), existing);
            } else {
                LOG.debug("Found {} existing beans for type [{} {}]: {} ", existing.size(), qualifier, beanType.getName(), existing);
            }
        }
    }

    private <T> Collection<BeanDefinition<T>> applyBeanResolutionFilters(@Nullable BeanResolutionContext resolutionContext,
                                                                         Argument<T> beanType,
                                                                         Collection<BeanDefinition<T>> candidates) {
        Argument<T> lookupBeanType = resolveBeanLookupArgument(beanType);
        // if the currently injected segment is a constructor or method argument and the type to be constructed is the
        // same as the candidate, then filter out the candidate to avoid a circular injection problem
        BeanDefinition<?> excludedBean = findPathExcludedBean(resolutionContext);
        candidates = new LinkedHashSet<>(candidates); // Make mutable
        for (Iterator<BeanDefinition<T>> iterator = candidates.iterator(); iterator.hasNext(); ) {
            BeanDefinition<T> c = iterator.next();
            if (c.isAbstract() || excludedBean != null && isExcludedByPath(excludedBean, c)) {
                iterator.remove();
            } else if (!isInjectableCandidate(beanType, c) && (lookupBeanType.equals(beanType) || !isInjectableCandidate(lookupBeanType, c))) {
                iterator.remove();
            }
        }
        return candidates;
    }

    /**
     * Whether the candidate can be provided as the requested type. A bean that is only enumerable by the
     * requested type because it is {@link io.micronaut.core.annotation.Indexed} by it, without implementing it,
     * can be listed via {@link #getBeanDefinitions(Argument)} but cannot be instantiated or injected as that type.
     *
     * @param beanType  The requested bean type
     * @param candidate The candidate
     * @param <T>       The bean type
     * @return True if the candidate is a candidate for the requested type
     */
    private <T> boolean isInjectableCandidate(Argument<T> beanType, BeanDefinition<T> candidate) {
        return beanType.getType() == Object.class || beanResolutionCustomizer.isCandidateBean(beanType, candidate);
    }

    @Internal
    public long beanDefinitionsEpoch() {
        return beanDefinitionsEpoch.get();
    }

    @Internal
    public boolean isFastSingletonLookupAllowed() {
        return dependencyGraph == null && combinedTracer == null && customTracer == null && isRunning();
    }

    @Internal
    public boolean isActiveRegistration(BeanRegistration<?> registration) {
        return registration.active;
    }

    /**
     * Finds the singleton registration a lookup of the type and qualifier would return when it is already created.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The bean type
     * @return The created singleton registration or {@code null}
     * @since 5.3.0
     */
    @Internal
    public <T> @Nullable BeanRegistration<T> findCreatedSingletonRegistration(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        if (!isFastSingletonLookupAllowed()) {
            return null;
        }
        Class<T> beanClass = beanType.getType();
        if (isContextInterface(beanClass) || beanClass == BeanDependencyResolver.class
            || beanClass == InterceptionTarget.class || InjectionPoint.class.isAssignableFrom(beanClass)) {
            return null;
        }
        BeanKey<T> beanKey = new BeanKey<>(beanType, qualifier);
        BeanRegistration<T> lookedUp = singletonScope.findLookedUpSingleton(beanKey, beanDefinitionsEpoch.get());
        if (lookedUp != null) {
            return lookedUp;
        }
        // only a candidate a full lookup selected, with its resolution context: selecting one here, without that
        // context, could cache a different answer for the lookups that follow. Checked first, so that a provider of
        // a prototype bails out before any singleton lookup
        Object cached = beanConcreteCandidateCache.get(beanKey);
        if (!(cached instanceof Optional<?> candidate) || candidate.isEmpty()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        BeanDefinition<T> definition = (BeanDefinition<T>) candidate.get();
        boolean isScopedProxy = definition instanceof AbstractInitializableBeanDefinition<?> abstractDef
            ? abstractDef.isScopedProxyDefinition(SCOPED_PROXY_ANN)
            : definition.hasStereotype(SCOPED_PROXY_ANN);
        if (!definition.isSingleton() || definition.isContainerType() || isScopedProxy
            || qualifier != null && AnyQualifier.INSTANCE.equals(definition.getDeclaredQualifier())
            || resolveCandidateBeanType(beanType, definition) != beanType) {
            return null;
        }
        return singletonScope.findBeanRegistration(definition, beanType, qualifier);
    }

    /**
     * Finds the singleton a lookup of the type and qualifier would return when it is already created, so that a
     * provider can return it without copying the resolution context it retained. Returns {@code null} whenever the
     * full lookup could do more than return an existing instance: a dependency graph or a tracer recording it, a
     * type the context provides itself, no candidate a full lookup selected yet, or a candidate that is not a plain
     * singleton.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The bean type
     * @return The created singleton or {@code null}
     */
    @Internal
    public <T> @Nullable T findCreatedSingleton(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        //noinspection resource
        BeanRegistration<T> registration = findCreatedSingletonRegistration(beanType, qualifier);
        return registration != null ? registration.bean : null;
    }

    /**
     * Whether a full lookup of the type and qualifier selected a candidate that is not a singleton, so that a
     * provider can stop looking for a created singleton. Reads only the candidates full lookups selected.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The bean type
     * @return True if the selected candidate is not a singleton
     */
    @Internal
    public <T> boolean isSelectedCandidateNotSingleton(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Object cached = beanConcreteCandidateCache.get(new BeanKey<>(beanType, qualifier));
        return cached instanceof Optional<?> candidate && candidate.isPresent()
            && !((BeanDefinition<?>) candidate.get()).isSingleton();
    }

    /**
     * Whether exactly one injectable bean candidate exists for the requested type and qualifier.
     *
     * @param beanType  The requested bean type
     * @param qualifier The requested qualifier
     * @param <T>       The bean type
     * @return True if exactly one injectable candidate exists
     */
    @Internal
    public <T> boolean isUniqueBeanCandidate(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Collection<BeanDefinition<T>> candidates = findBeanCandidatesInternal(null, beanType);
        candidates = applyBeanResolutionFilters(null, beanType, candidates);
        if (qualifier != null && !candidates.isEmpty()) {
            candidates = filterQualified(beanType, qualifier, candidates);
        }
        return candidates.size() == 1;
    }

    private <T> void addCandidateToList(@Nullable BeanResolutionContext resolutionContext,
                                        BeanDefinition<T> candidate,
                                        Argument<T> beanType,
                                        @Nullable Qualifier<T> qualifier,
                                        Collection<BeanRegistration<T>> beansOfTypeList) {
        BeanRegistration<T> beanRegistration = null;
        try {
            beanRegistration = resolveBeanRegistration(
                resolutionContext,
                candidate,
                candidate.asArgument(),
                candidate.getDeclaredQualifier()
            );
            if (LOG.isDebugEnabled()) {
                LOG.debug("Found a registration {} for candidate: {} with qualifier: {}", beanRegistration, candidate, qualifier);
            }
        } catch (DisabledBeanException e) {
            if (AbstractBeanContextConditional.ConditionLog.LOG.isDebugEnabled()) {
                AbstractBeanContextConditional.ConditionLog.LOG.debug("Bean of type [{}] disabled for reason: {}", beanType.getTypeName(), e.getMessage());
            }
        }

        if (beanRegistration != null) {
            if (candidate.isContainerType()) {
                Iterable<?> iterable = asIterable(beanRegistration.bean);
                if (iterable != null) {
                    int i = 0;
                    for (Object o : iterable) {
                        if (o == null || !beanType.isInstance(o)) {
                            continue;
                        }
                        BeanKey<T> elementKey = new BeanKey<>(beanType, (qualifier == null ? Qualifiers.byName(String.valueOf(i++)) : Qualifiers.byQualifiers(Qualifiers.byName(String.valueOf(i++)), qualifier)));
                        // An element of a container bean shares the container's definition: destroying it
                        // through the context would run destruction with a mismatched definition and purge
                        // the container's singleton registration, so close() stays a no-op unless the
                        // element carries its own lifecycle or disposal semantics
                        beansOfTypeList.add(candidate instanceof DisposableBeanDefinition || o instanceof LifeCycle ?
                            BeanRegistration.of(this, elementKey, candidate, (T) o) :
                            new BeanRegistration<>(elementKey, candidate, (T) o));
                    }
                }
            } else {
                beansOfTypeList.add(beanRegistration);
            }
        }
    }

    @Nullable
    private Iterable<?> asIterable(@Nullable Object container) {
        if (container == null) {
            return null;
        }
        if (container instanceof Object[] array) {
            return Arrays.asList(array);
        }
        if (container instanceof Iterable<?> iterable) {
            return iterable;
        }
        // a language integration may model a container that is not a java.lang.Iterable
        return getConversionService().convert(container, Iterable.class).orElse(null);
    }

    private <T> boolean isCandidatePresent(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        final Collection<BeanDefinition<T>> candidates = findBeanCandidates(null, beanType, true, candidate -> isInjectableCandidate(beanType, candidate));
        if (!candidates.isEmpty()) {
            if (qualifier != null) {
                return !filterQualified(beanType, qualifier, candidates).isEmpty();
            }
            return true;
        }
        return false;
    }

    /**
     * Destroys the given singleton registrations, skipping any bean already present in {@code processed}.
     *
     * @param registrations The registrations to destroy
     * @param processed     The singletons already destroyed, added to as beans are destroyed
     * @param failure       The failure to preserve, if any
     * @return The first failure, with subsequent failures suppressed
     */
    private @Nullable Throwable destroySingletons(Collection<BeanRegistration> registrations, DestroyedSingletons processed,
                                                  @Nullable Throwable failure) {
        // need to sort registered singletons so that beans with that require other beans appear first
        List<BeanRegistration> objects = (List) BeanDestructionOrder.sort((Collection) registrations);

        Set<Object> retainedBeans;
        try {
            retainedBeans = retainedBeans(objects);
        } catch (RuntimeException | Error e) {
            failure = recordFailure(failure, e);
            retentionCriteria.set(null);
            retainedOnStopBeans = Set.of();
            retainedBeans = Set.of();
        }
        for (BeanRegistration beanRegistration : objects) {
            Object bean = beanRegistration.bean;
            if (!processed.add(beanRegistration)) {
                continue;
            }
            if (bean != null && retainedBeans.contains(bean)) {
                // kept alive for the context that comes next: no @PreDestroy, no destruction event
                continue;
            }

            if (LOG_LIFECYCLE.isDebugEnabled()) {
                LOG_LIFECYCLE.debug("Destroying bean [{}] with identifier [{}]", bean, beanRegistration.identifier);
            }

            try {
                destroyBean(beanRegistration);
            } catch (BeanDestructionException e) {
                if (failure != null) {
                    failure.addSuppressed(e);
                }
                if (LOG.isErrorEnabled()) {
                    LOG.error(e.getMessage(), e);
                }
            } catch (RuntimeException | Error e) {
                failure = recordFailure(failure, e);
            }
        }
        return failure;
    }

    /**
     * The singletons a stop destroyed: each bean once, by identity, however many registrations share it, and each
     * registration a nullable factory produced no bean for, which has no instance to share and releases what it holds.
     */
    private static final class DestroyedSingletons {
        private final Set<Object> beans = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<BeanRegistration<?>> nullRegistrations = Collections.newSetFromMap(new IdentityHashMap<>());

        boolean add(BeanRegistration<?> registration) {
            Object bean = registration.bean;
            return bean != null ? beans.add(bean) : nullRegistrations.add(registration);
        }

        boolean contains(BeanRegistration<?> registration) {
            Object bean = registration.bean;
            return bean != null ? beans.contains(bean) : nullRegistrations.contains(registration);
        }
    }

    /**
     * The instances a {@link #stopRetaining(RetentionCriteria)} in progress keeps, and their registrations. An
     * instance registered under several definitions is kept when any of its registrations is accepted,
     * and every registration of it is kept, so the instance stays reachable under each of them.
     *
     * @param registrations The singleton registrations about to be destroyed
     * @return The retained instances, by identity; empty when no retention is in progress
     */
    private Set<Object> retainedBeans(List<BeanRegistration> registrations) {
        if (retentionCriteria.get() == null) {
            return Set.of();
        }
        // decided once, over the singletons as the stop found them: a singleton created while the context stops is not
        // retained, and what a shutdown listener asked about is what is retained
        Set<Object> retained = retainedOnStopBeans;
        if (retained == null) {
            retained = decideRetainedBeans(registrations);
            retainedOnStopBeans = retained;
        }
        return retained;
    }

    /**
     * Whether the {@link #stopRetaining(RetentionCriteria)} in progress keeps the given instance alive for the context
     * that comes next, so that what the stop shuts down, such as the graceful shutdown of the
     * {@link io.micronaut.context.event.ShutdownEvent}, leaves it running.
     *
     * @param bean The instance
     * @return True when a retention is in progress and retains it
     * @since 5.3.0
     */
    @Override
    @Internal
    @Experimental
    @SuppressWarnings({"unchecked", "rawtypes"})
    public boolean isRetainedOnStop(Object bean) {
        if (retentionCriteria.get() == null) {
            // no retention in progress: the common stop, which asks nothing more
            return false;
        }
        Set<Object> retained = retainedOnStopBeans;
        if (retained == null) {
            // the first question decides, over the singletons in destruction order; the later ones read the decision
            synchronized (this) {
                retained = retainedOnStopBeans;
                if (retained == null) {
                    retained = retainedBeans((List) BeanDestructionOrder.sort((Collection) singletonScope.getBeanRegistrations()));
                }
            }
        }
        return retained.contains(bean);
    }

    private Set<Object> decideRetainedBeans(List<BeanRegistration> registrations) {
        RetentionCriteria criteria = Objects.requireNonNull(retentionCriteria.get());
        Map<Object, AtomicBoolean> beans = new IdentityHashMap<>();
        Refusals refusals = new Refusals(criteria, registrations);
        Map<Object, List<BeanRegistration<?>>> registrationsByInstance = registrationsByInstance(registrations);
        // walked once for each registration: what decides whether a bean is retained also travels with it
        Map<BeanRegistration<?>, Set<String>> configurationPrefixes = new IdentityHashMap<>();
        for (BeanRegistration<?> registration : registrations) {
            if (registration.bean == null || !criteria.retain(registration)) {
                continue;
            }
            // a policy refusing the bean, under any of its registrations, overrides any that retains it
            if (refusals.isRefused(registration, List.of(registration))) {
                continue;
            }
            // a retained bean keeps the singletons it holds, so they are retained with it; one of them bound to
            // this context (a provider, a proxy, the context itself) keeps the whole closure from being retained,
            // except configuration: it is not retained, but made again by the next context
            List<BeanRegistration<?>> closure = new ArrayList<>();
            ClosureConfiguration configuration = new ClosureConfiguration(criteria.observedConfigurationPrefixes(registration), !(criteria instanceof PredicateRetentionCriteria));
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            BeanRegistration<?> bound = collectRetentionClosure(registration, configuration, closure, Collections.newSetFromMap(new IdentityHashMap<>()));
            if (bound != null) {
                if (LOG_LIFECYCLE.isWarnEnabled()) {
                    LOG_LIFECYCLE.warn("Bean [{}] is not retained across the restart: {} holds a provider, a proxy, a scope or the context, which are bound to this context",
                        registration.bean, bound == registration ? "it" : theBean(bound) + " it holds");
                }
                continue;
            }
            // a configuration bean left out of the closure is bound again by the next context, but what it received
            // may have reached the retained bean through it: a listener, a builder or a provider it was handed
            String carried = carriedThroughConfiguration(configuration, criteria, visited);
            if (carried != null) {
                if (LOG_LIFECYCLE.isWarnEnabled()) {
                    LOG_LIFECYCLE.warn("Bean [{}] is not retained across the restart: {}", registration.bean, carried);
                }
                continue;
            }
            // the configuration it was made from, under a prefix its criteria do not name, released it when the change touched it
            Set<String> prefixes = configurationPrefixesOf(registration, registrationsByInstance);
            configurationPrefixes.put(registration, prefixes);
            configuration.observe(prefixes);
            String touched = configuration.touchedBy(criteria);
            if (touched != null) {
                if (LOG_LIFECYCLE.isDebugEnabled()) {
                    LOG_LIFECYCLE.debug("Bean [{}] is not retained across the restart: the configuration under [{}] it was made from changed", registration.bean, touched);
                }
                continue;
            }
            // as does one refusing a singleton it holds, which would be retained with the closure otherwise
            if (refusals.isRefused(registration, closure.subList(1, closure.size()))) {
                continue;
            }
            // what it received is what it runs: a class the restart replaces, anywhere in the closure, would keep the old
            // generation of the application running in it
            Set<Object> examined = Collections.newSetFromMap(new IdentityHashMap<>());
            BeanRegistration<?> replacing = null;
            Class<?> replaced = null;
            for (BeanRegistration<?> member : closure) {
                replaced = replacedClassOf(member, criteria, configuration, examined);
                if (replaced != null) {
                    replacing = member;
                    break;
                }
            }
            if (replacing != null && replaced != null) {
                if (LOG_LIFECYCLE.isWarnEnabled()) {
                    LOG_LIFECYCLE.warn("Bean [{}] is not retained across the restart: {} bound to the class [{}], which the restart replaces",
                        registration.bean, replacing == registration ? "it is" : theBean(replacing) + " it holds is", replaced.getName());
                }
                continue;
            }
            // a configuration bean it received is left out of the closure, but one of a class the restart replaces may still
            // be held, as nothing makes the bean copy its values rather than keep it
            Class<?> replacedConfiguration = configuration.replacedBy(criteria);
            if (replacedConfiguration != null) {
                if (LOG_LIFECYCLE.isWarnEnabled()) {
                    LOG_LIFECYCLE.warn("Bean [{}] is not retained across the restart: it was made from configuration of the class [{}], which the restart replaces",
                        registration.bean, replacedConfiguration.getName());
                }
                continue;
            }
            for (BeanRegistration<?> member : closure) {
                beans.putIfAbsent(member.bean, new AtomicBoolean());
            }
        }
        // collected first: a decision that fails part of the way leaves nothing behind for the next one to append to
        List<BeanRegistration<?>> retainedRegistrations = new ArrayList<>();
        for (BeanRegistration<?> registration : registrations) {
            AtomicBoolean destroyed = registration.bean == null ? null : beans.get(registration.bean);
            if (destroyed != null) {
                // what the bean received travels with it, so the next context's graph knows what it holds
                List<BeanDependencyGraph.BeanDependency> dependencies = new ArrayList<>();
                if (dependencyGraph != null) {
                    collectDependencies(registration, dependencies, Collections.newSetFromMap(new IdentityHashMap<>()));
                }
                Set<String> prefixes = configurationPrefixes.get(registration);
                if (prefixes == null) {
                    // kept with a bean that holds it, or under another registration of its instance
                    prefixes = configurationPrefixesOf(registration, registrationsByInstance);
                }
                retainedRegistrations.add(retainedRegistration(registration, List.copyOf(dependencies), prefixes, destroyed));
                if (LOG_LIFECYCLE.isDebugEnabled()) {
                    LOG_LIFECYCLE.debug("Retaining bean [{}] with identifier [{}] across the restart", registration.bean, registration.identifier);
                }
            }
        }
        retainedOnStop.addAll(retainedRegistrations);
        return beans.keySet();
    }

    /**
     * The registrations of each instance, which several definitions may share: under the instance registered, and under
     * the one the bean created listeners received when they replaced it.
     */
    private static Map<Object, List<BeanRegistration<?>>> registrationsByInstance(List<BeanRegistration> registrations) {
        Map<Object, List<BeanRegistration<?>>> byInstance = new IdentityHashMap<>();
        for (BeanRegistration<?> registration : registrations) {
            addInstance(registration.bean, registration, byInstance);
            addInstance(beforeListenersOf(registration), registration, byInstance);
        }
        return byInstance;
    }

    private static void addInstance(@Nullable Object instance, BeanRegistration<?> registration, Map<Object, List<BeanRegistration<?>>> byInstance) {
        if (instance != null) {
            byInstance.computeIfAbsent(instance, key -> new ArrayList<>(1)).add(registration);
        }
    }

    @Nullable
    private static Object beforeListenersOf(BeanRegistration<?> registration) {
        return registration instanceof BeanDisposingRegistration<?> disposing ? disposing.getBeforeListeners() : null;
    }

    /**
     * The prefixes of the configuration a bean was made from: of the configuration beans it received, directly or
     * through what it holds or that configuration received, and those that the adopted beans among them were made from in
     * a previous context. An instance registered under several definitions was made from what any of them received, so
     * they are followed under every registration of it. They travel with the bean, since the context that adopts it makes
     * none of that configuration unless something else asks for it, and would not know at its own stop what a change
     * releases the bean for.
     *
     * @param root The registration of the bean
     * @param registrationsByInstance The registrations of each instance
     * @return The prefixes
     */
    private Set<String> configurationPrefixesOf(BeanRegistration<?> root, Map<Object, List<BeanRegistration<?>>> registrationsByInstance) {
        Set<String> prefixes = new LinkedHashSet<>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        // registrations of singletons, and definitions of the prototypes received
        Deque<Object> remaining = new ArrayDeque<>();
        visited.add(root);
        remaining.add(root);
        while (!remaining.isEmpty()) {
            Object member = remaining.remove();
            BeanDefinition<?> definition;
            if (member instanceof BeanRegistration<?> registration) {
                definition = registration.beanDefinition;
                prefixes.addAll(adoptedConfigurationPrefixesOf(registration));
                followInstance(registration.bean, registrationsByInstance, visited, remaining);
                followInstance(beforeListenersOf(registration), registrationsByInstance, visited, remaining);
            } else {
                definition = (BeanDefinition<?>) member;
            }
            String prefix = member == root ? null : configurationPrefixOf(definition);
            if (prefix != null) {
                prefixes.add(prefix);
            }
            if (dependencyGraph == null) {
                continue;
            }
            for (BeanDependencyGraph.BeanDependency edge : dependencyGraph.dependenciesOf(definition)) {
                BeanDefinition<?> dependency = edge.dependency();
                if (edge.lazy() || prefix != null && definition.hasStereotype(INTRODUCTION_TYPE) && isInterceptor(dependency)) {
                    // the advice of a configuration interface's introduction serves the configuration bean's own methods
                    continue;
                }
                Object received = dependency.isSingleton() ? singletonScope.findBeanRegistration(dependency) : dependency;
                if (received != null && visited.add(received)) {
                    remaining.add(received);
                }
            }
        }
        return Set.copyOf(prefixes);
    }

    private static void followInstance(@Nullable Object instance, Map<Object, List<BeanRegistration<?>>> registrationsByInstance,
                                       Set<Object> visited, Deque<Object> remaining) {
        if (instance == null || !visited.add(instance)) {
            // its registrations were added with the first of them
            return;
        }
        for (BeanRegistration<?> registration : registrationsByInstance.getOrDefault(instance, List.of())) {
            if (visited.add(registration)) {
                remaining.add(registration);
            }
        }
    }

    private static Set<String> adoptedConfigurationPrefixesOf(BeanRegistration<?> registration) {
        return registration instanceof BeanDisposingRegistration<?> disposing ? disposing.getAdoptedConfigurationPrefixes() : Set.of();
    }

    /**
     * A bean as a retention message names it.
     */
    private static String theBean(BeanRegistration<?> registration) {
        return "the bean [" + registration.bean + "]";
    }

    /**
     * What the criteria of a {@link #stopRetaining(RetentionCriteria)} in progress refuse, by instance: an instance
     * registered under several definitions is refused when any of its registrations is, as it is retained when any of
     * them is accepted, so that retaining it under another registration cannot bypass the refusal.
     */
    private static final class Refusals {
        private final RetentionCriteria criteria;
        private final List<BeanRegistration> registrations;
        // the refuser of each instance examined, null when nothing refused it
        private final Map<Object, @Nullable Object> refusedBy = new IdentityHashMap<>();

        Refusals(RetentionCriteria criteria, List<BeanRegistration> registrations) {
            this.criteria = criteria;
            this.registrations = registrations;
        }

        /**
         * Whether the criteria refuse a bean they retain, or one of the given members of its closure, which keeps the
         * whole closure from being retained. A refusal is deliberate, so it is logged at debug, naming what refused.
         */
        boolean isRefused(BeanRegistration<?> registration, List<BeanRegistration<?>> members) {
            for (BeanRegistration<?> member : members) {
                Object refuser = refuserOf(member);
                if (refuser != null) {
                    if (LOG_LIFECYCLE.isDebugEnabled()) {
                        LOG_LIFECYCLE.debug("Bean [{}] is not retained across the restart: {} refused by [{}]",
                            registration.bean, member.bean == registration.bean ? "it is" : theBean(member) + " it holds is", refuser.getClass().getName());
                    }
                    return true;
                }
            }
            return false;
        }

        @Nullable
        private Object refuserOf(BeanRegistration<?> member) {
            if (refusedBy.containsKey(member.bean)) {
                return refusedBy.get(member.bean);
            }
            Object refuser = criteria.refusedBy(member);
            for (BeanRegistration<?> other : registrations) {
                if (refuser != null) {
                    break;
                }
                if (other != member && other.bean == member.bean) {
                    refuser = criteria.refusedBy(other);
                }
            }
            refusedBy.put(member.bean, refuser);
            return refuser;
        }
    }

    /**
     * Whether a bean received something that resolves through this context on every use, a
     * {@link BeanProvider} or a lazy proxy, or is such a proxy itself. Adopted by another context it
     * would keep resolving through this stopped one, so it is not retained. Known only when the
     * dependency graph is recorded; without it the caller answers for what it retains.
     */
    /**
     * Collects a bean and the singletons it holds, directly or through the singletons they hold, into
     * the closure that is retained with it. Known only when the dependency graph is recorded; without it
     * the closure is the bean alone and the caller answers for what it holds.
     *
     * @param configuration The configuration of the retained bean: a configuration bean is left out of the closure
     * rather than examined, and its prefix observed when the criteria do not name it
     * @return The first member bound to this context, which keeps the closure from being retained, or null
     */
    @Nullable
    private BeanRegistration<?> collectRetentionClosure(BeanRegistration<?> registration, ClosureConfiguration configuration,
                                                       List<BeanRegistration<?>> closure, Set<Object> visited) {
        if (!visited.add(registration)) {
            return null;
        }
        if (!closure.isEmpty() && configuration.leavesOut(registration.beanDefinition, true)) {
            // the next context binds it again; the retained bean holds only what it copied, valid until a change releases it
            configuration.leftOutInstance(registration.bean);
            return null;
        }
        if (holdsContextBoundState(registration, configuration)) {
            return registration;
        }
        closure.add(registration);
        if (dependencyGraph == null) {
            return null;
        }
        return collectRetentionClosure(registration.beanDefinition, configuration, closure, visited);
    }

    /**
     * Follows what a definition's beans received: a singleton joins the closure, a prototype travels with
     * its owner and contributes what it received in turn.
     */
    @Nullable
    private BeanRegistration<?> collectRetentionClosure(BeanDefinition<?> definition, ClosureConfiguration configuration,
                                                       List<BeanRegistration<?>> closure, Set<Object> visited) {
        if (dependencyGraph == null) {
            return null;
        }
        for (BeanDependencyGraph.BeanDependency edge : dependencyGraph.dependenciesOf(definition)) {
            if (edge.lazy()) {
                continue;
            }
            BeanRegistration<?> bound;
            if (edge.dependency().isSingleton()) {
                BeanRegistration<?> dependency = singletonScope.findBeanRegistration(edge.dependency());
                bound = dependency == null ? null : collectRetentionClosure(dependency, configuration, closure, visited);
            } else if (configuration.leavesOut(edge.dependency(), true)) {
                bound = null;
            } else if (visited.add(edge.dependency())) {
                bound = collectRetentionClosure(edge.dependency(), configuration, closure, visited);
            } else {
                bound = null;
            }
            if (bound != null) {
                return bound;
            }
        }
        return null;
    }

    /**
     * What the configuration beans left out of a retained bean's closure received, which the retained bean may hold
     * through them although the next context binds the configuration again: their own dependencies, other
     * configuration beans aside, which are examined in turn. A provider, a proxy, a scope or the context among them,
     * or a bean holding one, is bound to this context, and a class the restart replaces among them, or held by them,
     * would keep the old generation of the application running in the retained bean.
     *
     * @param configuration The configuration of the retained bean's closure, with the configuration beans it left out
     * @param criteria The criteria, which know the classes the restart replaces
     * @param visited The members of the closure, examined already
     * @return Why the retained bean is refused, or null when what the configuration received is neither
     */
    @Nullable
    private String carriedThroughConfiguration(ClosureConfiguration configuration, RetentionCriteria criteria, Set<Object> visited) {
        if (dependencyGraph == null) {
            return null;
        }
        Set<Object> examined = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> inspected = Collections.newSetFromMap(new IdentityHashMap<>());
        List<BeanDefinition<?>> leftOut = configuration.leftOut;
        // the list grows as configuration that this configuration received is left out in turn
        for (int i = 0; i < leftOut.size(); i++) {
            BeanDefinition<?> held = leftOut.get(i);
            if (!inspected.add(held)) {
                continue;
            }
            for (BeanDependencyGraph.BeanDependency edge : dependencyGraph.dependenciesOf(held)) {
                BeanDefinition<?> dependency = edge.dependency();
                if (!edge.lazy() && held.hasStereotype(INTRODUCTION_TYPE) && isInterceptor(dependency)) {
                    // the advice of a configuration interface's introduction, which reads the environment for it: it
                    // serves the configuration bean's own methods and is reached only through the configuration bean
                    continue;
                }
                if (edge.lazy() || dependency.isProxy()) {
                    return HELD_CONFIGURATION + held.getBeanType().getName() + "] it was made from holds a provider or a proxy, which are bound to this context";
                }
                List<BeanRegistration<?>> received = new ArrayList<>();
                BeanRegistration<?> bound = null;
                Class<?> replaced = null;
                if (dependency.isSingleton()) {
                    BeanRegistration<?> registration = singletonScope.findBeanRegistration(dependency);
                    if (registration == null || configuration.leavesOut(registration.beanDefinition, true)) {
                        // another configuration bean, examined in turn
                        continue;
                    }
                    bound = collectRetentionClosure(registration, configuration, received, visited);
                } else if (configuration.leavesOut(dependency, true)) {
                    continue;
                } else if (isContextBound(dependency, configuration, Collections.newSetFromMap(new IdentityHashMap<>()))) {
                    return HELD_CONFIGURATION + held.getBeanType().getName() + "] it was made from holds a [" + dependency.getBeanType().getName() + "] bound to this context";
                } else {
                    bound = collectRetentionClosure(dependency, configuration, received, visited);
                    replaced = replacedClassOf(dependency, criteria, configuration, examined);
                }
                if (bound != null) {
                    return HELD_CONFIGURATION + held.getBeanType().getName() + "] it was made from holds the bean [" + bound.bean
                        + "], which holds a provider, a proxy, a scope or the context, which are bound to this context";
                }
                for (BeanRegistration<?> member : received) {
                    if (replaced != null) {
                        break;
                    }
                    replaced = replacedClassOf(member, criteria, configuration, examined);
                }
                if (replaced != null) {
                    return HELD_CONFIGURATION + held.getBeanType().getName() + "] it was made from holds what is bound to the class ["
                        + replaced.getName() + "], which the restart replaces";
                }
            }
        }
        return null;
    }

    /**
     * Whether a definition is of an interceptor, {@code @InterceptorBean}, which a proxy received to serve its own
     * methods. One declared otherwise is examined as any other bean, which may refuse more than needed, never less.
     */
    private static boolean isInterceptor(BeanDefinition<?> definition) {
        return definition.hasStereotype(INTERCEPTOR_BEAN_TYPE);
    }

    /**
     * Whether a prototype definition's beans are bound to this context: a proxy, or one that received a provider, a
     * proxy, or what the context owns, directly or through the prototypes it received. The singletons it received
     * are examined as members of a closure.
     */
    private boolean isContextBound(BeanDefinition<?> definition, ClosureConfiguration configuration, Set<Object> visited) {
        if (!visited.add(definition)) {
            return false;
        }
        if (definition.isProxy()) {
            return true;
        }
        for (Class<?> required : definition.getRequiredComponents()) {
            if (required.isInstance(this) || isContextOwnedType(required)) {
                return true;
            }
        }
        if (dependencyGraph != null) {
            for (BeanDependencyGraph.BeanDependency dependency : dependencyGraph.dependenciesOf(definition)) {
                if (dependency.lazy() || dependency.dependency().isProxy()) {
                    return true;
                }
                BeanDefinition<?> received = dependency.dependency();
                if (!received.isSingleton() && !configuration.leavesOut(received, true) && isContextBound(received, configuration, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The first class the restart replaces that a member of a retained bean's closure is bound to: its definition, its
     * instance, the instance the bean created listeners received, and the prototypes it owns or received.
     */
    @Nullable
    private Class<?> replacedClassOf(BeanRegistration<?> registration, RetentionCriteria criteria, ClosureConfiguration configuration, Set<Object> examined) {
        if (!examined.add(registration)) {
            return null;
        }
        Class<?> replaced = replacedClassOf(registration.beanDefinition, criteria, configuration, examined);
        if (replaced != null) {
            return replaced;
        }
        Object beforeListeners = registration instanceof BeanDisposingRegistration<?> disposing ? disposing.getBeforeListeners() : null;
        for (Object instance : new Object[] {registration.bean, beforeListeners}) {
            if (instance != null && criteria.isReplaced(instance.getClass())) {
                return instance.getClass();
            }
        }
        if (registration instanceof BeanDisposingRegistration<?> disposing) {
            for (BeanRegistration<?> dependent : disposing.dependentBeans()) {
                if (configuration.leavesOut(dependent.beanDefinition, false)) {
                    configuration.leftOutInstance(dependent.bean);
                    continue;
                }
                replaced = replacedClassOf(dependent, criteria, configuration, examined);
                if (replaced != null) {
                    return replaced;
                }
            }
        }
        return null;
    }

    @Nullable
    private Class<?> replacedClassOf(BeanDefinition<?> definition, RetentionCriteria criteria, ClosureConfiguration configuration, Set<Object> examined) {
        if (!examined.add(definition)) {
            return null;
        }
        BeanDefinition<?> generated = definition;
        while (generated instanceof DelegatingBeanDefinition<?> delegating) {
            generated = delegating.getTarget();
        }
        if (criteria.isReplaced(generated.getClass())) {
            return generated.getClass();
        }
        if (criteria.isReplaced(definition.getBeanType())) {
            return definition.getBeanType();
        }
        if (dependencyGraph != null) {
            for (BeanDependencyGraph.BeanDependency edge : dependencyGraph.dependenciesOf(definition)) {
                // a singleton it received is a member of the closure, examined as such
                if (edge.lazy() || edge.dependency().isSingleton() || configuration.leavesOut(edge.dependency(), false)) {
                    continue;
                }
                Class<?> replaced = replacedClassOf(edge.dependency(), criteria, configuration, examined);
                if (replaced != null) {
                    return replaced;
                }
            }
        }
        return null;
    }

    private boolean holdsContextBoundState(BeanRegistration<?> registration, ClosureConfiguration configuration) {
        return holdsContextBoundState(registration, configuration, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /**
     * The prefix of a configuration bean's definition, {@link io.micronaut.context.annotation.ConfigurationProperties},
     * {@link io.micronaut.context.annotation.EachProperty} or another {@link ConfigurationReader}: the entry's own for an
     * {@code @EachProperty} entry, and for its definition the prefix up to the first wildcard, which holds every entry.
     *
     * @return The prefix, or null when the definition is not of configuration or reads under no prefix
     */
    @Nullable
    static String configurationPrefixOf(BeanDefinition<?> definition) {
        if (!definition.hasStereotype(ConfigurationReader.class)) {
            return null;
        }
        String prefix = definition instanceof BeanDefinitionDelegate<?> delegate
            ? delegate.getConfigurationPath().map(ConfigurationPath::prefix).orElse(null) : null;
        if (prefix == null) {
            prefix = definition.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX).orElse(null);
        }
        if (prefix == null) {
            return null;
        }
        int wildcard = prefix.indexOf('*');
        if (wildcard >= 0) {
            int end = wildcard;
            while (end > 0 && (prefix.charAt(end - 1) == '.' || prefix.charAt(end - 1) == '[')) {
                end--;
            }
            prefix = prefix.substring(0, end);
        }
        return prefix.isEmpty() ? null : prefix;
    }

    /**
     * Whether a prefix is one of the given prefixes, or under one of them.
     */
    private static boolean isCovered(String prefix, Set<String> covering) {
        for (String candidate : covering) {
            if (prefix.equals(candidate) || prefix.length() > candidate.length() && prefix.startsWith(candidate)
                && (prefix.charAt(candidate.length()) == '.' || prefix.charAt(candidate.length()) == '[')) {
                return true;
            }
        }
        return false;
    }

    /**
     * The configuration of a retained bean's closure: the configuration beans a member of it holds are left out of it,
     * since the next context binds them again, and the prefixes of those the criteria do not
     * {@link RetentionCriteria#observedConfigurationPrefixes(BeanRegistration) name} are observed, so that a change under one releases
     * the bean. Criteria that know of no configuration change, those of {@link #stopRetaining(Predicate)}, leave out only
     * what they name, and the closure keeps the rest as any other bean.
     */
    private static final class ClosureConfiguration {
        private final Set<String> invalidatedBy;
        private final boolean observing;
        private Set<String> observed = Set.of();
        /**
         * The definitions of the configuration beans left out of the closure, whose own dependencies are examined.
         */
        private final List<BeanDefinition<?>> leftOut = new ArrayList<>();
        private Set<Class<?>> leftOutTypes = Set.of();

        ClosureConfiguration(Set<String> invalidatedBy, boolean observing) {
            this.invalidatedBy = invalidatedBy;
            this.observing = observing;
        }

        /**
         * Whether a definition is of configuration left out of the closure: under one of the prefixes the criteria
         * name, or under another one, which is then observed.
         *
         * @param definition The definition
         * @param observe Whether to observe its prefix: false where the definition stands for a bean found otherwise,
         * whose own definition, an entry's, is observed instead
         * @return True when it is left out
         */
        boolean leavesOut(BeanDefinition<?> definition, boolean observe) {
            if (!observing && invalidatedBy.isEmpty()) {
                return false;
            }
            String prefix = configurationPrefixOf(definition);
            if (prefix == null) {
                return false;
            }
            if (isCovered(prefix, invalidatedBy)) {
                if (observe) {
                    leftOut.add(definition);
                }
                return leaveOut(definition);
            }
            if (!observing) {
                return false;
            }
            if (observe) {
                observe(prefix);
                leftOut.add(definition);
            }
            return leaveOut(definition);
        }

        /**
         * Observes the prefixes of the configuration the bean was made from, under any registration of its instance and
         * in this context or a previous one, but for those the criteria name.
         *
         * @param prefixes The prefixes
         */
        void observe(Set<String> prefixes) {
            if (!observing) {
                return;
            }
            for (String prefix : prefixes) {
                if (!isCovered(prefix, invalidatedBy)) {
                    observe(prefix);
                }
            }
        }

        private void observe(String prefix) {
            if (observed.isEmpty()) {
                observed = new LinkedHashSet<>();
            }
            observed.add(prefix);
        }

        private boolean leaveOut(BeanDefinition<?> definition) {
            addLeftOutType(definition.getBeanType());
            return true;
        }

        /**
         * Records the class of a configuration bean left out of the closure, which may be a subclass or a wrapper of the
         * type of its definition, such as one a {@link BeanCreatedEventListener} returned.
         *
         * @param bean The configuration bean
         */
        void leftOutInstance(@Nullable Object bean) {
            if (bean != null) {
                addLeftOutType(bean.getClass());
            }
        }

        private void addLeftOutType(Class<?> type) {
            if (leftOutTypes.isEmpty()) {
                leftOutTypes = new LinkedHashSet<>();
            }
            leftOutTypes.add(type);
        }

        /**
         * The first class of a configuration bean left out of the closure that the restart replaces: the next context
         * binds the configuration again, but a retained bean that kept the instance, rather than copying its values,
         * would keep the class of the generation that stops.
         *
         * @param criteria The criteria, which know what the restart replaces
         * @return The class, or null when the restart replaces none
         */
        @Nullable
        Class<?> replacedBy(RetentionCriteria criteria) {
            for (Class<?> type : leftOutTypes) {
                if (criteria.isReplaced(type)) {
                    return type;
                }
            }
            return null;
        }

        /**
         * The first observed prefix the change behind the restart touched.
         *
         * @param criteria The criteria, which know the change
         * @return The prefix, or null when the change touched none
         */
        @Nullable
        String touchedBy(RetentionCriteria criteria) {
            for (String prefix : observed) {
                if (criteria.touches(prefix)) {
                    return prefix;
                }
            }
            return null;
        }
    }

    /**
     * Whether a type is one the context owns an instance of per context: the context itself and what it
     * registers or hands out for itself, which is stopped or discarded with it, and a custom scope, which holds the
     * instances created in this context and is what the scoped proxies of this context resolve through.
     */
    private static boolean isContextOwnedType(Class<?> type) {
        return BeanLocator.class.isAssignableFrom(type)
            || CustomScope.class.isAssignableFrom(type)
            || PropertyResolver.class.isAssignableFrom(type)
            || ApplicationEventPublisher.class.isAssignableFrom(type)
            || ConversionService.class.isAssignableFrom(type)
            || ResourceLoader.class.isAssignableFrom(type)
            || BeanResolutionContext.class.isAssignableFrom(type);
    }

    private boolean isContextOwned(@Nullable Object bean) {
        return bean == this
            || bean instanceof CustomScope<?>
            || bean instanceof PropertyResolver
            || bean instanceof ApplicationEventPublisher
            || bean instanceof ConversionService
            || bean instanceof ResourceLoader
            || bean instanceof BeanResolutionContext;
    }

    private boolean holdsContextBoundState(BeanRegistration<?> registration, ClosureConfiguration configuration, Set<Object> visited) {
        if (!visited.add(registration)) {
            return false;
        }
        if (registration.beanDefinition.isProxy() || isContextOwned(registration.bean)
            || registration instanceof BeanDisposingRegistration<?> disposing && isContextOwned(disposing.getBeforeListeners())) {
            return true;
        }
        // the context and what it owns (its environment, its event publishers, its conversion service, its
        // resource loader) are handed out without a recorded dependency: a bean holding one of them holds
        // the stopped context's
        for (Class<?> required : registration.beanDefinition.getRequiredComponents()) {
            if (required.isInstance(this) || isContextOwnedType(required)) {
                return true;
            }
        }
        if (dependencyGraph != null) {
            for (BeanDependencyGraph.BeanDependency dependency : dependencyGraph.dependenciesOf(registration.beanDefinition)) {
                // a provider or a proxy resolves through this context whatever it resolves, configuration included
                if (dependency.lazy() || dependency.dependency().isProxy()) {
                    return true;
                }
                // a singleton is observed under its own registration's definition, an entry's, as the closure finds it
                configuration.leavesOut(dependency.dependency(), !dependency.dependency().isSingleton());
            }
        }
        // what an owned prototype holds, the bean holds through it
        if (registration instanceof BeanDisposingRegistration<?> disposing && !disposing.dependentBeans().isEmpty()) {
            for (BeanRegistration<?> dependent : disposing.dependentBeans()) {
                if (!configuration.leavesOut(dependent.beanDefinition, true) && holdsContextBoundState(dependent, configuration, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public <T> CreatedBean<T> createBeanRegistration(BeanDefinition<T> definition) {
        ArgumentUtils.requireNonNull(ARGUMENT_DEFINITION, definition);
        long phase = shutdownPhase.get();
        if (isDependencyResolutionClosed()) {
            throw new IllegalStateException("Cannot create a bean before the context is configured or after its shutdown has begun");
        }
        BeanRegistration<T> registration = createFreshRegistration(null, definition);
        List<BeanRegistration<?>> created = List.of(registration);
        try {
            trackShutdownDependents(phase, null, created);
        } catch (IllegalStateException e) {
            destroyCreatedBeans(created, e);
            throw e;
        }
        return registration;
    }

    @Override
    public BeanDependencyGroup createDependencyGroup() {
        if (isDependencyResolutionClosed()) {
            throw new IllegalStateException("Cannot create a dependency group before the context is configured or after its shutdown has begun");
        }
        return new DefaultBeanDependencyResolver(this);
    }

    BeanRegistration<BeanDependencyResolver> newDependencyGroupRegistration(DefaultBeanDependencies parent,
                                                                            @Nullable DefaultBeanResolutionContext destructionContext) {
        DefaultBeanDependencyResolver group = new DefaultBeanDependencyResolver(this, new DefaultBeanDependencies(destructionContext));
        BeanRegistration<BeanDependencyResolver> registration = BeanRegistration.of(this,
            BeanIdentifier.of(BeanDependencyResolver.class.getName()), dependencyResolverDefinition, group);
        group.ownedBy(parent, registration);
        return registration;
    }

    boolean isContextConfigured() {
        return configured.get();
    }

    /**
     * Whether new groups and fresh registrations, and lookups through existing dependency groups and resolvers, are
     * rejected: before the context is configured, and once shutdown has begun, except while it runs its callbacks.
     * Those lookups are made on behalf of a shutdown event listener or a destruction callback, possibly on a thread
     * the callback waits for, and what they create is destroyed before the shutdown completes.
     *
     * @return Whether the lookups are rejected
     */
    boolean isDependencyResolutionClosed() {
        return !configured.get() || terminating.get() && !isShutdownWindowOpen(shutdownPhase.get());
    }

    /**
     * @return The current shutdown phase, which work that may be recorded as a shutdown dependent captures as it starts
     */
    long shutdownPhase() {
        return shutdownPhase.get();
    }

    private static boolean isShutdownWindowOpen(long phase) {
        return (phase & 1) == 1;
    }

    /**
     * Ends the shutdown callbacks: later work is rejected, and work that started before is rolled back as it
     * completes. Called while holding {@link #shutdownDependents}.
     */
    private void closeShutdownWindow() {
        if (isShutdownWindowOpen(shutdownPhase.get())) {
            shutdownPhase.incrementAndGet();
        }
    }

    /**
     * Whether work that started in the given phase completes in a shutdown window it may be recorded in: the one that
     * was open as it started, or one that opened while it ran. Called while holding {@link #shutdownDependents}.
     *
     * @param startPhase The phase the work started in
     * @return True to record it, false when no shutdown overlapped it
     * @throws IllegalStateException if the shutdown callbacks have completed since the work started
     */
    private boolean isInShutdownWindow(long startPhase) {
        long phase = shutdownPhase.get();
        if (phase == startPhase && !isShutdownWindowOpen(phase)) {
            return false;
        }
        if (!isShutdownWindowOpen(phase) || phase - startPhase > 1) {
            throw new IllegalStateException("Cannot complete a dependency resolution that outlived the context shutdown callbacks");
        }
        return true;
    }

    /**
     * Notes a singleton published into the scope. One published while the shutdown callbacks run is counted, so that
     * the shutdown makes another destruction pass for it. One whose creation outlived the callbacks belongs to a
     * context that has shut down: it is destroyed at once, and the lookup that created it fails, except for a parallel
     * initialization, which ends without a lookup.
     *
     * @param registration The registration
     * @param startPhase The shutdown phase its creation started in
     * @throws IllegalStateException if the shutdown callbacks completed while the singleton was being created
     */
    void singletonPublished(BeanRegistration<?> registration, long startPhase) {
        if (shutdownPhase.get() == startPhase && !isShutdownWindowOpen(startPhase)) {
            return;
        }
        synchronized (shutdownDependents) {
            long phase = shutdownPhase.get();
            if (phase == startPhase && !isShutdownWindowOpen(phase)) {
                return;
            }
            if (isShutdownWindowOpen(phase) && phase - startPhase <= 1) {
                singletonsPublishedDuringShutdown++;
                return;
            }
        }
        IllegalStateException failure = new IllegalStateException("Cannot create the singleton [" + registration.beanDefinition.getName()
            + "] after the context shutdown callbacks have completed");
        try {
            destroyBean(registration);
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
        }
        if (currentParallelInitialization.get() == null) {
            throw failure;
        }
        if (LOG.isWarnEnabled()) {
            LOG.warn(failure.getMessage(), failure);
        }
    }

    /**
     * Records the registrations a lookup created during shutdown, so they are destroyed before it completes.
     *
     * @param owner The dependencies that own the registrations, or null when the caller of the context owns them
     * @param startPhase The shutdown phase the lookup started in
     * @param created The registrations
     * @throws IllegalStateException if the shutdown callbacks have completed since the lookup started, the caller then
     * destroys the registrations
     */
    void trackShutdownDependents(long startPhase, @Nullable DefaultBeanDependencies owner, List<BeanRegistration<?>> created) {
        if (shutdownPhase.get() == startPhase && !isShutdownWindowOpen(startPhase)) {
            return;
        }
        synchronized (shutdownDependents) {
            if (!isInShutdownWindow(startPhase)) {
                return;
            }
            for (BeanRegistration<?> registration : created) {
                shutdownDependents.add(new ShutdownDependent(owner, registration));
            }
        }
    }

    /**
     * Destroys what was created during shutdown and is still held, in reverse creation order. A dependent already
     * destroyed with its owner, or released by it, is skipped. What the destruction itself creates is destroyed in
     * turn, for a bounded number of rounds: work on another thread may keep adding dependents while the callbacks run,
     * and what is left is for the next pass of {@link #stop()}, which bounds the passes.
     */
    private @Nullable Throwable destroyShutdownDependents(@Nullable Throwable failure) {
        for (int round = 0; round < MAX_SHUTDOWN_PASSES; round++) {
            List<ShutdownDependent> taken;
            synchronized (shutdownDependents) {
                if (shutdownDependents.isEmpty()) {
                    return failure;
                }
                taken = List.copyOf(shutdownDependents);
                shutdownDependents.clear();
            }
            for (int i = taken.size() - 1; i >= 0; i--) {
                ShutdownDependent dependent = taken.get(i);
                try {
                    if (dependent.owner() == null) {
                        // Destruction is claimed once, so a registration the caller closed is not destroyed again
                        dependent.registration().close();
                    } else if (dependent.owner().remove(dependent.registration())) {
                        destroyDependentBean(dependent.registration());
                    }
                } catch (RuntimeException e) {
                    // logged as the failed destruction of a singleton is: it fails the stop only alongside another failure
                    if (failure != null) {
                        failure.addSuppressed(e);
                    }
                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error destroying bean [{}] created during shutdown: {}", dependent.registration().bean, e.getMessage(), e);
                    }
                } catch (Error e) {
                    failure = recordFailure(failure, e);
                }
            }
        }
        return failure;
    }

    /**
     * Stops resolution through a registration being destroyed and through everything it owns. The destruction callbacks
     * may still resolve through the bean itself, its proxy target and the resolvers and groups injected into them, but
     * not through the other beans they own.
     *
     * @param invocation The destruction invocation whose callbacks may still resolve, or null
     * @param registration The registration
     * @param visited The registrations already stopped
     */
    private void stopDependencyResolution(@Nullable DefaultBeanResolutionContext invocation, BeanRegistration<?> registration,
                                          Set<BeanRegistration<?>> visited) {
        if (!visited.add(registration)) {
            return;
        }
        if (dependencyGraph != null && registration.getBean() instanceof DefaultBeanDependencyResolver resolver) {
            // the owner of the resolver is being destroyed: what it received through the resolver goes, and a lookup
            // racing the destruction records nothing
            resolver.releaseOwner(dependencyGraph);
        }
        DefaultBeanDependencies dependencies = registration.getDependencies();
        if (dependencies != null) {
            dependencies.stopResolving(invocation);
        }
        for (BeanRegistration<?> owned : registration.dependentBeans()) {
            stopDependencyResolution(owned.getBean() instanceof DefaultBeanDependencyResolver ? invocation : null, owned, visited);
        }
        if (registration.getBean() instanceof InterceptedBeanProxy<?> proxy && proxy.hasCachedInterceptedTarget()
            && findProxyTargetBeanDefinition(registration.getBeanDefinition()).map(this::isUnscoped).orElse(false)) {
            BeanRegistration<?> target = proxy.interceptedTargetRegistration();
            if (target != null) {
                stopDependencyResolution(invocation, target, visited);
            }
            if (registration instanceof BeanDisposingRegistration<?> disposing && disposing.getProxyTargetContext() != null) {
                for (BeanRegistration<?> owned : disposing.getProxyTargetContext().getCachedProxyTargetDependents()) {
                    stopDependencyResolution(owned.getBean() instanceof DefaultBeanDependencyResolver ? invocation : null, owned, visited);
                }
            }
        }
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        return MutableConvertibleValues.of(attributes);
    }

    @Override
    public Optional<Object> getAttribute(CharSequence name) {
        if (name != null) {
            return Optional.ofNullable(attributes.get(name));
        } else {
            return Optional.empty();
        }
    }

    @Override
    public <T> Optional<T> getAttribute(CharSequence name, Class<T> type) {
        if (name != null) {
            final Object o = attributes.get(name);
            if (type.isInstance(o)) {
                return Optional.of((T) o);
            } else if (o != null) {
                return getConversionService().convert(o, type);
            }
        }
        return Optional.empty();
    }

    @Override
    public BeanContext setAttribute(CharSequence name, @Nullable Object value) {
        if (name != null) {
            if (value != null) {
                attributes.put(name, value);
            } else {
                attributes.remove(name);
            }
        }
        return this;
    }

    @Override
    public <T> Optional<T> removeAttribute(CharSequence name, Class<T> type) {
        final Object o = attributes.remove(name);
        if (type.isInstance(o)) {
            return Optional.of((T) o);
        }
        return Optional.empty();
    }

    @Override
    public MutableConversionService getConversionService() {
        return conversionService;
    }

    @Override
    public final synchronized void configure() {
        if (this.running.get()) {
            configurationFailure("already running");
        }
        if (this.terminating.get()) {
            configurationFailure("currently terminating");
        }
        if (this.initializing.get()) {
            configurationFailure("currently initializing");
        }
        configureContextInternal();
    }

    /**
     * Configures the context reading all bean definitions.
     */
    @Internal
    void configureContextInternal() {
        if (configured.compareAndSet(false, true)) {
            initializeTracers();
            readAllBeanConfigurations();
            beanDefinitionProvider.initialize(this);
            // an index exhaustiveness computed before the bean definitions were read does not hold for them
            beanDefinitionsEpoch.incrementAndGet();
            // before anything resolves a bean, including the application context configurers that run next in
            // an application context: a configurer touching a retained type must find the retained instance
            adoptRetainedRegistrations();
        }
    }

    /**
     * Combines the registered tracers with the discovered tracers that activate for this context.
     */
    private void initializeTracers() {
        List<BeanResolutionTracer> tracers = new ArrayList<>(beanContextConfiguration.getBeanResolutionTracers());
        BeanResolutionTracerProvider.Activation activation = new CompositeBeanResolutionTracer.DefaultActivation(
            getTracerEnvironmentNames(),
            beanContextConfiguration.isBeanResolutionTracerDiscoveryEnabled()
        );
        CompositeBeanResolutionTracer.discover(classLoader, activation, tracers);
        BeanResolutionTracer custom = CompositeBeanResolutionTracer.of(tracers);
        if (modeTracer != null && custom != null) {
            tracers.add(0, modeTracer);
            combinedTracer = CompositeBeanResolutionTracer.of(tracers);
        } else {
            combinedTracer = modeTracer;
        }
        customTracer = custom;
    }

    /**
     * The environment names discovered tracers activate for.
     *
     * @return The active environment names
     */
    Set<String> getTracerEnvironmentNames() {
        return Set.of();
    }

    /**
     * A registration created during shutdown.
     *
     * @param owner The dependencies that own it, or null when the caller of the context does
     * @param registration The registration
     */
    private record ShutdownDependent(@Nullable DefaultBeanDependencies owner, BeanRegistration<?> registration) {
    }

    private static void configurationFailure(String message) {
        throw new ConfigurationException("Bean context is " + message + ". The configure() method can only be called prior to startup");
    }

    /**
     * @param <T> The type
     * @param <R> The return type
     */
    private abstract static sealed class AbstractExecutionHandle<T, R> implements MethodExecutionHandle<T, R> {
        protected final ExecutableMethod<T, R> method;

        /**
         * @param method The method
         */
        AbstractExecutionHandle(ExecutableMethod<T, R> method) {
            this.method = method;
        }

        @Override
        public ExecutableMethod<T, R> getExecutableMethod() {
            return method;
        }

        @Override
        public Argument[] getArguments() {
            return method.getArguments();
        }

        @Override
        public Method getTargetMethod() {
            return method.getTargetMethod();
        }

        @Override
        public String toString() {
            return method.toString();
        }

        @Override
        public String getMethodName() {
            return this.method.getMethodName();
        }

        @Override
        public ReturnType<R> getReturnType() {
            return method.getReturnType();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return method.getAnnotationMetadata();
        }
    }

    /**
     * @param <T> The targe type
     * @param <R> The return type
     */
    private static final class ObjectExecutionHandle<T, R> extends AbstractExecutionHandle<T, R> implements UnsafeExecutionHandle<T, R> {

        @Nullable
        private final UnsafeExecutable<T, R> unsafeExecutable;
        private final T target;

        /**
         * @param target The target type
         * @param method The method
         */
        ObjectExecutionHandle(T target, ExecutableMethod<T, R> method) {
            super(method);
            this.target = target;
            if (method instanceof UnsafeExecutable unsafeExecutable) {
                this.unsafeExecutable = unsafeExecutable;
            } else {
                this.unsafeExecutable = null;
            }
        }

        @Override
        public T getTarget() {
            return target;
        }

        @Override
        @Nullable
        public R invoke(@Nullable Object... arguments) {
            return method.invoke(target, arguments);
        }

        @Override
        @Nullable
        public R invokeUnsafe(@Nullable Object... arguments) {
            if (unsafeExecutable == null) {
                return invoke(arguments);
            }
            return unsafeExecutable.invokeUnsafe(target, arguments);
        }

        @Override
        public Class getDeclaringType() {
            return target.getClass();
        }

    }

    /**
     * @param <T>
     * @param <R>
     */
    private static final class BeanExecutionHandle<T, R> extends AbstractExecutionHandle<T, R> {
        private final DefaultBeanContext beanContext;
        private final Class<T> beanType;
        private final Argument<T> beanArgument;
        private final @Nullable Qualifier<T> qualifier;
        private final boolean isSingleton;
        private final BeanDefinition<T> definition;

        private volatile @Nullable T target;

        /**
         * @param beanContext The bean context
         * @param beanType    The bean type
         * @param qualifier   The qualifier
         * @param method      The method
         */
        BeanExecutionHandle(DefaultBeanContext beanContext, BeanDefinition<T> definition, Class<T> beanType, @Nullable Qualifier<T> qualifier, ExecutableMethod<T, R> method) {
            super(method);
            this.beanContext = beanContext;
            this.beanType = beanType;
            this.beanArgument = Argument.of(beanType);
            this.qualifier = qualifier;
            this.isSingleton = definition.isSingleton();
            this.definition = definition;
        }

        @Override
        public T getTarget() {
            T target = this.target;
            if (target == null) {
                synchronized (this) { // double check
                    target = this.target;
                    if (target == null) {
                        try (BeanResolutionContext resolutionContext = beanContext.newResolutionContext(definition, null)) {
                            target = beanContext.getBean(resolutionContext, beanArgument, qualifier);
                            this.target = target;
                        }
                    }
                }
            }
            return target;
        }

        @Override
        public Class getDeclaringType() {
            return beanType;
        }

        @Override
        @Nullable
        public R invoke(@Nullable Object... arguments) {
            if (isSingleton) {
                return method.invoke(getTarget(), arguments);
            } else {
                return method.invoke(beanContext.getBean(beanType, qualifier), arguments);
            }
        }
    }

    /**
     * Internal supplier of listeners.
     *
     * @param <T> The listener type
     * @author Denis Stepanov
     * @since 4.0.0
     */
    @Internal
    sealed interface ListenersSupplier<T extends EventListener> {

        /**
         * Retrieved the listeners lazily.
         *
         * @param beanResolutionContext The bean resolution context
         * @return the collection of listeners along with their order value for later sorting.
         */
        Iterable<ListenerAndOrder<T>> get(@Nullable BeanResolutionContext beanResolutionContext);

        record ListenerAndOrder<T>(T bean, int order) implements Ordered {
            @Override
            public int getOrder() {
                return order;
            }
        }
    }

    /**
     * The creation context a custom scope receives. It carries the resolution context of the injection point, which
     * the inject scope keeps the beans it creates on.
     *
     * @param <T> The bean type
     */
    final class ScopedBeanCreationContext<T> implements BeanCreationContext<T> {
        private final @Nullable BeanResolutionContext resolutionContext;
        private final BeanKey<T> beanKey;
        private final @Nullable Qualifier<T> qualifier;
        private final BeanDefinition<T> definition;
        /**
         * Receives the registration created, or {@code null}.
         */
        private final @Nullable AtomicReference<BeanRegistration<T>> created;

        private ScopedBeanCreationContext(@Nullable BeanResolutionContext resolutionContext,
                                          BeanKey<T> beanKey,
                                          @Nullable Qualifier<T> qualifier,
                                          BeanDefinition<T> definition,
                                          @Nullable AtomicReference<BeanRegistration<T>> created) {
            this.created = created;
            this.resolutionContext = resolutionContext;
            this.beanKey = beanKey;
            this.qualifier = qualifier;
            this.definition = definition;
        }

        /**
         * @return The resolution context of the injection point
         */
        @Nullable BeanResolutionContext resolutionContext() {
            return resolutionContext;
        }

        @Override
        public BeanDefinition<T> definition() {
            return definition;
        }

        @Override
        public BeanIdentifier id() {
            return beanKey;
        }

        @Override
        public CreatedBean<T> create() throws BeanCreationException {
            BeanRegistration<T> registration = createRegistration(resolutionContext == null ? null : resolutionContext.copy(), beanKey.beanType, qualifier, definition, true);
            if (created != null) {
                created.set(registration);
            }
            return registration;
        }
    }

    /**
     * Class used as a bean key.
     *
     * @param <T> The bean type
     */
    @SuppressWarnings("java:S1948")
    static final class BeanKey<T> implements BeanIdentifier {
        final Argument<T> beanType;
        final @Nullable Qualifier<T> qualifier;
        private final int hashCode;

        /**
         * A bean key for the given bean definition.
         *
         * @param definition The definition
         * @param qualifier  The qualifier
         */
        BeanKey(BeanDefinition<T> definition, @Nullable Qualifier<T> qualifier) {
            this(definition.asArgument(), qualifier);
        }

        /**
         * A bean key for the given bean definition.
         *
         * @param argument  The argument
         * @param qualifier The qualifier
         */
        BeanKey(Argument<T> argument, @Nullable Qualifier<T> qualifier) {
            this.beanType = argument;
            this.qualifier = qualifier;
            // the qualifier too: the candidate caches hold the lookups of one type under many qualifiers
            this.hashCode = 31 * argument.typeHashCode() + Objects.hashCode(qualifier);
        }

        /**
         * @param beanType      The bean type
         * @param qualifier     The qualifier
         * @param typeArguments The type arguments
         */
        BeanKey(Class<T> beanType, @Nullable Qualifier<T> qualifier, @Nullable Class<?>... typeArguments) {
            this(Argument.of(beanType, typeArguments), qualifier);
        }

        @Override
        public int length() {
            return toString().length();
        }

        @Override
        public char charAt(int index) {
            return toString().charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return toString().subSequence(start, end);
        }

        @Override
        public String toString() {
            return (qualifier != null ? qualifier + " " : "") + beanType.getName();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            BeanKey<?> beanKey = (BeanKey<?>) o;
            return beanType.equalsType(beanKey.beanType) &&
                Objects.equals(qualifier, beanKey.qualifier);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        @Override
        public String getName() {
            if (qualifier instanceof Named named) {
                return named.getName();
            }
            return Primary.SIMPLE_NAME;
        }
    }

    private final class EventListenerListenersSupplier<T extends EventListener> implements ListenersSupplier<T> {

        private final List<BeanDefinition<T>> listenersDefinitions;
        private final Argument<?> eventType;
        // The supplier can be triggered concurrently.
        // We allow for the listeners collection to be initialized multiple times.
        @SuppressWarnings("java:S3077")
        @Nullable
        private volatile List<ListenerAndOrder<T>> listeners;

        EventListenerListenersSupplier(Argument<?> eventType, List<BeanDefinition<T>> listenersDefinitions) {
            this.eventType = eventType;
            this.listenersDefinitions = listenersDefinitions;
        }

        @Override
        public Iterable<ListenerAndOrder<T>> get(@Nullable BeanResolutionContext beanResolutionContext) {
            if (listeners == null) {
                List<ListenerAndOrder<T>> listeners = new ArrayList<>(listenersDefinitions.size());
                List<BeanRegistration<T>> registrations = new ArrayList<>(listenersDefinitions.size());
                for (BeanDefinition<T> listenersDefinition : listenersDefinitions) {
                    BeanRegistration<T> registration;
                    if (beanResolutionContext == null) {
                        try (BeanResolutionContext context = newResolutionContext(listenersDefinition, null)) {
                            try (BeanResolutionContext.Path ignored = context.getPath().pushEventListenerResolve(
                                listenersDefinition,
                                eventType
                            )) {
                                registration = resolveBeanRegistration(context, listenersDefinition);
                            }
                        }
                    } else {
                        try (BeanResolutionContext.Path ignored = beanResolutionContext.getPath().pushEventListenerResolve(
                            listenersDefinition,
                            eventType
                        )) {
                            registration = resolveBeanRegistration(beanResolutionContext, listenersDefinition);
                        }
                    }
                    registrations.add(registration);
                }
                for (BeanRegistration<T> registration : registrations) {
                    listeners.add(new ListenerAndOrder<>(registration.getBean(), registration.getOrder()));
                }
                this.listeners = listeners;
            }
            return listeners;
        }
    }

    private static final class BeanDefinitionProcessorListenerSupplier implements ListenersSupplier<BeanCreatedEventListener> {

        @Override
        public Iterable<ListenerAndOrder<BeanCreatedEventListener>> get(@Nullable BeanResolutionContext beanResolutionContext) {
            return Collections.singletonList(new ListenerAndOrder<>(new BeanDefinitionProcessorListener(), 0));
        }

    }

    private static final class ExecutableMethodProcessorListenerSupplier implements ListenersSupplier<BeanCreatedEventListener> {

        @Override
        public Iterable<ListenerAndOrder<BeanCreatedEventListener>> get(@Nullable BeanResolutionContext beanResolutionContext) {
            return Collections.singletonList(new ListenerAndOrder<>(new ExecutableMethodProcessorListener(), 0));
        }

    }

    private final class SingletonBeanResolutionContext extends AbstractBeanResolutionContext {

        public SingletonBeanResolutionContext(@Nullable BeanDefinition<?> beanDefinition) {
            super(DefaultBeanContext.this, beanDefinition);
        }

        @Override
        public BeanResolutionContext copy() {
            SingletonBeanResolutionContext copy = new SingletonBeanResolutionContext(rootDefinition);
            copy.copyStateFrom(this);
            return copy;
        }

        @Override
        public <T> void addInFlightBean(BeanIdentifier beanIdentifier, BeanRegistration<T> beanRegistration) {
            singlesInCreation.put(beanIdentifier, beanRegistration);
        }

        @Override
        public void removeInFlightBean(BeanIdentifier beanIdentifier) {
            singlesInCreation.remove(beanIdentifier);
        }

        @Nullable
        @Override
        public <T> BeanRegistration<T> getInFlightBean(BeanIdentifier beanIdentifier) {
            return (BeanRegistration<T>) singlesInCreation.get(beanIdentifier);
        }
    }

    /**
     * The publisher of a type of event, with the bean definitions epoch its lookup began at.
     *
     * @param publisher The publisher
     * @param epoch     The epoch
     */
    private record EventPublisher(ApplicationEventPublisher<Object> publisher, long epoch) {
    }

    private static final class CollectionHolder<T> {
        final long epoch;
        // Holds an unmodifiable collection, published once
        final AtomicReference<@Nullable Collection<BeanRegistration<T>>> registrations = new AtomicReference<>();

        CollectionHolder(long epoch) {
            this.epoch = epoch;
        }
    }

    private final class BeanContextUnsafeExecutionHandle extends BeanContextExecutionHandle implements UnsafeExecutionHandle<Object, Object> {

        private final UnsafeExecutable<Object, Object> unsafeExecutionHandle;

        public BeanContextUnsafeExecutionHandle(ExecutableMethod<Object, ?> method, BeanDefinition<?> beanDefinition, UnsafeExecutable<Object, Object> unsafeExecutionHandle) {
            super(method, beanDefinition);
            this.unsafeExecutionHandle = unsafeExecutionHandle;
        }

        @Override
        @Nullable
        public Object invokeUnsafe(@Nullable Object... arguments) {
            return unsafeExecutionHandle.invokeUnsafe(getTarget(), arguments);
        }

        @Override
        public String toString() {
            return unsafeExecutionHandle.toString();
        }
    }

    private sealed class BeanContextExecutionHandle implements MethodExecutionHandle<Object, Object> {

        private final ExecutableMethod<Object, ?> method;
        private final BeanDefinition<?> beanDefinition;
        private volatile @Nullable Object target;

        public BeanContextExecutionHandle(ExecutableMethod<Object, ?> method, BeanDefinition<?> beanDefinition) {
            this.method = method;
            this.beanDefinition = beanDefinition;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return method.getAnnotationMetadata();
        }

        @Override
        public Object getTarget() {
            Object target = this.target;
            if (target == null) {
                synchronized (this) { // double check
                    target = this.target;
                    if (target == null) {
                        target = getBean(beanDefinition);
                        this.target = target;
                    }
                }
            }
            return target;
        }

        @Override
        public Class getDeclaringType() {
            return beanDefinition.getBeanType();
        }

        @Override
        public String getMethodName() {
            return method.getMethodName();
        }

        @Override
        public Argument[] getArguments() {
            return method.getArguments();
        }

        @Override
        public Method getTargetMethod() {
            return method.getTargetMethod();
        }

        @Override
        public ReturnType getReturnType() {
            return method.getReturnType();
        }

        @Override
        @Nullable
        public Object invoke( @Nullable Object... arguments) {
            return method.invoke(getTarget(), arguments);
        }

        @Override
        public ExecutableMethod<Object, Object> getExecutableMethod() {
            return (ExecutableMethod<Object, Object>) method;
        }

        @Override
        public String toString() {
            return method.toString();
        }
    }

    /**
     * The bean an interceptor is created for.
     *
     * @param definition The definition of the bean
     */
    private record DefaultInterceptionTarget(BeanDefinition<?> definition) implements InterceptionTarget {
    }
}
