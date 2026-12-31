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
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.BeanDestroyedEvent;
import io.micronaut.context.event.BeanDestroyedEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.runtime.exceptions.ApplicationStartupException;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;

/**
 * Provides a pool of GraalPy {@link Context} instances built on a shared {@link Engine}.
 * <p>
 * The first context (primary) is created synchronously and is not part of the pool. It is exposed
 * via {@link PythonContextRuntime#getContext()} and used for non-pooled operations. Remaining pooled
 * contexts are created lazily by generated bridge calls that borrow from the pool, except for the
 * {@link PythonPoolConfiguration#prestart() pre-started} ones, which a background thread creates once
 * the application has started.
 */
@Singleton
@io.micronaut.context.annotation.Context
@Internal
final class PythonPool implements PythonContextExecutor, BeanDestroyedEventListener<Context>, GracefulShutdownCapable, Ordered,
    ApplicationEventListener<StartupEvent> {
    /**
     * The name of the thread that pre-starts pooled contexts.
     */
    static final String PRESTART_THREAD_NAME = "python-pool-prestart";

    /**
     * The GraalPy option that lets more than one context of a process load C extension modules.
     */
    static final String ISOLATE_NATIVE_MODULES_OPTION = "python.IsolateNativeModules";

    /**
     * Whether the context it is evaluated in may access native code, after every customizer has run.
     */
    private static final Source NATIVE_ACCESS_SOURCE = Source.newBuilder(PYTHON,
        "__graalpython__.native_access_is_available()", "micronaut-native-access.py").cached(true).buildLiteral();

    private static final Logger LOG = LoggerFactory.getLogger(PythonPool.class);

    /**
     * Contexts to pre-start when none is configured, outside the test environment: enough for the
     * first request not to wait for a context to initialize, without making an idle application
     * pay for a pool it may never fill.
     */
    private static final int DEFAULT_PRESTART = 1;

    /**
     * Processors per pooled context when no size is configured. See {@link #computeDefaultSize()}.
     */
    private static final int PROCESSORS_PER_CONTEXT = 2;

    /**
     * The fewest contexts to default to. One context serialises every Python call and is
     * markedly slower than a few.
     */
    private static final int MIN_DEFAULT_SIZE = 2;

    /**
     * The most contexts to default to, however many processors there are.
     */
    private static final int MAX_DEFAULT_SIZE = 8;

    private final Engine engine;
    private final HostAccess hostAccess;
    private final ApplicationContext applicationContext;
    private final GraalPyContextConfiguration contextConfiguration;
    private final @Nullable Duration warnThreshold;
    private final @Nullable Duration maxWait;

    private final Context primaryContext;
    private final PythonApplicationRuntime runtime;

    private @Nullable Thread creatingContext = null;
    private final Queue<Context> pooledQueue = new ArrayDeque<>();
    private final List<Context> pooledContexts = new CopyOnWriteArrayList<>();
    private final Map<PythonEventLoop, Context> eventLoopContexts = new ConcurrentHashMap<>();
    /**
     * The contexts of terminated loops that wait to be idle before they close: still contexts of the
     * pool for its shutdown, which must not report it drained while one executes. Guarded by this for
     * additions, so a snapshot sees a context either here or in {@link #eventLoopContexts}.
     */
    private final java.util.Set<Context> retiringContexts = ConcurrentHashMap.newKeySet();
    /**
     * The contexts created beyond the target size for a thread that must not wait for one (see
     * {@link #borrowWithoutWaiting()}), closed once released. Guarded by this for additions, so a
     * snapshot of the pool sees each of them.
     */
    private final java.util.Set<Context> overflowContexts = ConcurrentHashMap.newKeySet();
    /**
     * The handles that detach the termination listeners of the event-loop contexts, by context: a loop
     * that outlives the application (a shared loop, kept across dev-mode restarts) must not keep the
     * closed pool and its contexts reachable through a listener.
     */
    private final Map<Context, Runnable> terminationListeners = new ConcurrentHashMap<>();
    private final Map<Context, Map<String, Value>> cache = new ConcurrentHashMap<>();

    private final Map<String, Map<String, Object>> scriptInjections = new ConcurrentHashMap<>();
    /** Bumped by every injection; a context applies the injections of a script when it is behind. */
    private final AtomicLong injectionVersion = new AtomicLong();
    /** The injection version each context has applied, per script. */
    private final Map<Context, Map<String, Long>> appliedInjections = new ConcurrentHashMap<>();
    private final Map<String, java.util.Set<String>> asyncScriptInjections = new ConcurrentHashMap<>();

    private final AtomicInteger size = new AtomicInteger(0);
    private final AtomicLong borrows = new AtomicLong();
    private final AtomicLong waits = new AtomicLong();
    private final AtomicLong totalWaitNanos = new AtomicLong();
    private final AtomicLong maxWaitNanos = new AtomicLong();
    private int activeContexts;
    private int waitingThreads;
    private final AtomicBoolean gracefulShutdownStarted = new AtomicBoolean();
    private final CompletableFuture<Void> gracefulShutdown = new CompletableFuture<>();
    private final int targetSize;
    private final int prestart;
    private volatile boolean closed;
    /** Set once the application stops: no context is pre-started after it; guarded by this. */
    private boolean prestartStopped;
    private final AtomicReference<@Nullable Thread> prestartThread = new AtomicReference<>();
    /**
     * Whether C extension modules may load in one context only (see {@link #nativeModulesWarning}): a pre-started
     * context then imports no application module, which could take the C API from the context that would
     * otherwise have loaded the extension first. Written by {@link #init()}, before the application starts.
     */
    private volatile boolean nativeModulesShareOneContext = true;
    /**
     * Whether every context of the pool is known to load C extension modules in isolation (see
     * {@link #isolationIsVerified}). Otherwise a pre-started context that may access native code imports no
     * application module, whatever the primary context may do: a customizer can give each context other settings.
     * Written by {@link #init()}, before the application starts.
     */
    private volatile boolean nativeModulesIsolated;

    /**
     * Create the pool coordinator around the primary context and shared engine.
     * <p>
     * The primary context is supplied by the context factory and remains outside the borrow/release
     * queue. Additional contexts created by this class share the engine and host access settings.
     *
     * @param engine The shared GraalPy engine
     * @param hostAccess The host access policy used for newly created contexts
     * @param primaryContext The primary context used by non-pooled runtime calls
     * @param runtime The runtime of the application that registers the pool
     * @param applicationContext The application context used to obtain the class loader
     * @param configuration The Python pool configuration
     */
    @Inject
    PythonPool(@Named(PythonContextRuntime.PYTHON) Engine engine,
               @Named(PythonContextRuntime.PYTHON) HostAccess hostAccess,
               @Named(PythonContextRuntime.PYTHON) Context primaryContext,
               PythonApplicationRuntime runtime,
               ApplicationContext applicationContext,
               GraalPyContextConfiguration contextConfiguration,
               PythonPoolConfiguration configuration) {
        this.engine = engine;
        this.runtime = runtime;
        this.primaryContext = primaryContext;
        this.hostAccess = hostAccess;
        this.applicationContext = applicationContext;
        this.contextConfiguration = contextConfiguration;
        int configuredPoolSize = configuration.size();
        this.warnThreshold = configuration.warnWait();
        this.maxWait = configuration.maxWait();
        this.targetSize = configuration.enabled() ? (configuredPoolSize > 0 ? configuredPoolSize : computeDefaultSize()) : 0;
        this.prestart = prestartCount(configuration.prestart(), targetSize,
            applicationContext.getEnvironment().getActiveNames().contains(Environment.TEST));
    }

    /**
     * The number of pooled contexts to create once the application has started.
     * <p>
     * Unless configured, one outside the test environment and none in it: a test suite starts and stops
     * many applications, most of which never borrow a pooled context, and a context being built competes
     * with the tests for processors.
     *
     * @param configured The configured number, or {@code null} for the default
     * @param targetSize The pool size, {@code 0} when pooling is disabled
     * @param testEnvironment Whether the test environment is active
     * @return The number of contexts to pre-start, at most the pool size
     */
    static int prestartCount(@Nullable Integer configured, int targetSize, boolean testEnvironment) {
        int requested;
        if (configured != null) {
            requested = configured;
        } else {
            requested = testEnvironment ? 0 : DEFAULT_PRESTART;
        }
        return Math.clamp(requested, 0, Math.max(targetSize, 0));
    }

    /**
     * The pool size to use when none is configured.
     *
     * <p>Scaled down from the processor count and capped, rather than multiplied up. The
     * previous default of {@code processors * 2} grew with core count, so a larger machine
     * made it worse rather than better, and it sat past the point where more contexts stop
     * paying for themselves on every workload measured.
     *
     * <p>How far down to scale depends on something this release changes. A Python bean
     * that is not itself pooled is a single instance living in one context, so the more
     * contexts there are, the smaller the share of requests served on the one that owns it
     * -- and until a pooled type could take constructor arguments, a service with a
     * dependency could not be pooled. Measured that way, on a 12-core machine and 32
     * concurrent clients against a paged read of 20 rows, throughput peaked at 3 and fell
     * away: 1,240 at 3, 899 at 6, 847 at 24.
     *
     * <p>With the services pooled the relationship inverts, because contexts now add
     * concurrency instead of dividing the traffic reaching one of them. The same
     * application and load, re-measured:
     *
     * <table>
     *   <caption>Throughput by pool size, services pooled</caption>
     *   <tr><th>size</th><td>3</td><td>4</td><td>6</td><td>8</td><td>12</td><td>16</td></tr>
     *   <tr><th>paged read</th><td>1511</td><td>1948</td><td>2205</td><td>1609</td><td>1423</td><td>1407</td></tr>
     *   <tr><th>keyed read</th><td>9191</td><td>10873</td><td>13336</td><td>15603</td><td>17581</td><td>16510</td></tr>
     *   <tr><th>write</th><td>2854</td><td>3126</td><td>3668</td><td>3986</td><td>3611</td><td>3467</td></tr>
     * </table>
     *
     * <p>Three peaks in three places -- 6, 12 and 8 -- and they order by how much Python
     * work a request does: the paged read builds 20 objects per response and turns over
     * soonest, the keyed read does almost nothing per request and keeps gaining. So there
     * is no one right answer, and this picks the best compromise rather than any peak. Of
     * the sizes measured, 6 is the only one within 25% of every scenario's own best, and it
     * is what {@code processors / 2} yields on that machine.
     *
     * <p>Choosing 6 over 8 rests on the paged read falling away between them, so that pair was
     * measured twice: 2,205 and 2,193 at 6 against 1,609 and 1,437 at 8. The fall is real and
     * steeper than one run suggested.
     *
     * <p>Which is also the limit of what the cap can do. From sixteen processors up the default
     * is 8, and 8 is where the paged read measured 1,609 and 1,437 against about 2,200 at 6 --
     * so on a larger machine the heavier workload sits 27% to 35% below its own best. That is not
     * a reason to lower the cap on this evidence: the same table has the keyed read still gaining
     * at 12, so a lower cap would move the shortfall onto the lighter workload rather than remove
     * it. Which way it should go depends on whether the peak travels with the core count or stays
     * near an absolute number, and one machine cannot say. A workload of either shape on a large
     * machine should set {@code micronaut.python.pool.size} and measure.
     *
     * <p>One machine, one application, and one run per point except that pair: the shape --
     * small, capped, not linear in core count -- is better supported than the constant, and
     * {@code processors / 2} is a curve fitted to twelve cores rather than a law. A workload
     * doing more Python work per request wants fewer contexts and one doing less wants more;
     * that is what {@code micronaut.python.pool.size} is for, and a workload sensitive to it
     * should measure rather than trust this.
     *
     * @return The default pool size
     */
    private static int computeDefaultSize() {
        return defaultSizeForProcessors(Runtime.getRuntime().availableProcessors());
    }

    /**
     * The default pool size for a processor count. Separated from {@link #computeDefaultSize()}
     * so that the arithmetic can be exercised for machines other than the one running the test.
     *
     * @param processors The number of available processors
     * @return The default pool size
     */
    static int defaultSizeForProcessors(int processors) {
        return Math.min(MAX_DEFAULT_SIZE, Math.max(MIN_DEFAULT_SIZE, processors / PROCESSORS_PER_CONTEXT));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /**
     * Initialize the optional pool around the already-created primary context.
     * <p>
     * When pooling is disabled or context reuse is enabled this method deliberately unregisters
     * the pool from the {@link PythonApplicationRuntime}. Otherwise it exposes the pool immediately and
     * prepares the primary context cache. Pooled contexts are created lazily by {@link #borrow()}.
     */
    @PostConstruct
    void init() {
        // If reuseContext is enabled, skip pool initialization entirely
        if (PythonContextRuntime.isReuseContext()) {
            LOG.debug("Context reuse enabled; skipping Python context pool initialization");
            runtime.pool(null);
            return;
        }
        // Register pool and prepare caches if enabled
        if (targetSize <= 0) {
            LOG.debug("Python context pool disabled via configuration; skipping initialization");
            runtime.pool(null);
            return;
        }
        runtime.pool(this);
        cache.put(primaryContext, new ConcurrentHashMap<>());
        // reported before the first request rather than left to fail the requests that happen to reach a
        // context other than the one that loaded a C extension first
        nativeModulesShareOneContext = warnIfNativeModulesShareOneContext();
    }

    /**
     * Log a warning when the pooled contexts may access native code but cannot all load C extension modules.
     * <p>
     * Native access is read from the primary context, which pooled contexts are built like, so it reflects
     * {@code graalpy.context.allow-native-access}, {@code allow-all-access} and every
     * {@link GraalPyContextCustomizer}. A {@link org.graalvm.polyglot.Context.Builder} cannot be read back and
     * GraalPy does not expose its options to Python, so {@value #ISOLATE_NATIVE_MODULES_OPTION} is recognised
     * only where it can be configured outside the builder: the context and engine options and the
     * {@code polyglot.} system property. Set to any value there, the choice was made and is not warned about;
     * only {@code true}, on a platform where GraalPy can isolate native modules, lets every context load them, and
     * only while no {@link GraalPyContextCustomizer} is registered: customizers run after the options and may turn
     * isolation off, so the value read here could not be the one the contexts have.
     *
     * @return Whether only one context may be able to load C extension modules, also when that could not be determined
     */
    private boolean warnIfNativeModulesShareOneContext() {
        Optional<String> isolation = isolateNativeModulesValue();
        String osName = System.getProperty("os.name", "");
        boolean customized = !GraalPyContextCustomizers.load(applicationContext.getClassLoader()).isEmpty();
        if (isolationIsVerified(isolation.orElse(null), osName, customized)) {
            nativeModulesIsolated = true;
            return false;
        }
        boolean nativeAccess;
        try {
            nativeAccess = primaryContext.eval(NATIVE_ACCESS_SOURCE).asBoolean();
        } catch (RuntimeException e) {
            // the warning is advice only: never fail startup over it
            LOG.debug("Could not determine whether the Python contexts may access native code", e);
            return true;
        }
        String warning = nativeModulesWarning(nativeAccess, isolation.isPresent(), osName);
        if (warning != null) {
            LOG.warn(warning);
        }
        // with the option set to false (or unsupported), no warning, but still one context only
        return nativeAccess;
    }

    /**
     * Whether a configured value of {@value #ISOLATE_NATIVE_MODULES_OPTION} isolates native modules: it is {@code true}
     * and GraalPy can isolate them on this platform, which it cannot on macOS.
     *
     * @param value  The configured value
     * @param osName The name of the operating system
     * @return Whether every context can load C extension modules
     */
    static boolean isolatesNativeModules(String value, String osName) {
        return Boolean.parseBoolean(value.trim()) && !osName.toLowerCase(Locale.ROOT).startsWith("mac");
    }

    /**
     * Whether every context of the pool is known to load C extension modules in isolation: the configured value of
     * {@value #ISOLATE_NATIVE_MODULES_OPTION} isolates them (see {@link #isolatesNativeModules}), and no
     * {@link GraalPyContextCustomizer}, which runs after the options are applied, could have changed it.
     *
     * @param value      The configured value, or {@code null} when it is not configured where it can be read
     * @param osName     The name of the operating system
     * @param customized Whether a context customizer is registered
     * @return Whether the isolation of the contexts is verified
     */
    static boolean isolationIsVerified(@Nullable String value, String osName, boolean customized) {
        return value != null && !customized && isolatesNativeModules(value, osName);
    }

    /**
     * The value of {@value #ISOLATE_NATIVE_MODULES_OPTION} where it can be read.
     *
     * @return The value set in the context options, the engine options, or as a system property the engine reads
     */
    private Optional<String> isolateNativeModulesValue() {
        String contextValue = contextConfiguration.getOptions().get(ISOLATE_NATIVE_MODULES_OPTION);
        if (contextValue != null) {
            return Optional.of(contextValue);
        }
        Optional<String> engineValue = applicationContext.findBean(GraalPyEngineFactory.GraalPyEngineConfiguration.class)
            .map(engineConfiguration -> engineConfiguration.configuredOptions.get(ISOLATE_NATIVE_MODULES_OPTION));
        if (engineValue.isPresent()) {
            return engineValue;
        }
        // the engine reads polyglot.* system properties only while graalpy.engine.use-system-properties is on
        boolean useSystemProperties = applicationContext.getProperty(
            GraalPyEngineFactory.GraalPyEngineConfiguration.PREFIX + ".use-system-properties", Boolean.class).orElse(true);
        return useSystemProperties ? Optional.ofNullable(System.getProperty("polyglot." + ISOLATE_NATIVE_MODULES_OPTION)) : Optional.empty();
    }

    /**
     * The warning that the contexts of the pool cannot all load C extension modules.
     * <p>
     * Unless {@value #ISOLATE_NATIVE_MODULES_OPTION} is enabled, GraalPy lets only one context of a
     * process load the C API, and it never releases it: once a context has imported a C extension (numpy,
     * pydantic-core, or {@code sqlite3} of the standard library), importing one in any other context fails
     * with {@code SystemError}. Which context gets there first depends on the traffic, so without the
     * warning a pooled application that uses a C extension fails only some of its requests.
     * <p>
     * Native module isolation copies the C API and the extension modules once per context. It needs
     * {@code patchelf} on Linux and {@code delvewheel} on Windows, and GraalPy cannot relocate the
     * Mach-O libraries of macOS, where the only remedy is to disable the pool.
     *
     * @param nativeAccess Whether the contexts are allowed native access, without which no C extension loads
     * @param isolationConfigured Whether {@value #ISOLATE_NATIVE_MODULES_OPTION} is configured, to any value
     * @param osName The name of the operating system
     * @return The warning, or {@code null} when there is nothing to warn about
     */
    static @Nullable String nativeModulesWarning(boolean nativeAccess, boolean isolationConfigured, String osName) {
        if (!nativeAccess || isolationConfigured) {
            // without native access no context loads a C extension; with the option set, the choice was made
            return null;
        }
        String remedy;
        if (osName.toLowerCase(Locale.ROOT).startsWith("mac")) {
            remedy = "GraalPy cannot isolate native modules on macOS: disable the pool with "
                + PythonPoolConfiguration.PREFIX + ".enabled = false when the application uses C extensions.";
        } else {
            remedy = "Enable the GraalPy option " + ISOLATE_NATIVE_MODULES_OPTION + " (graalpy.context.options.\""
                + ISOLATE_NATIVE_MODULES_OPTION + "\" = \"true\"), which needs patchelf on Linux or delvewheel on Windows"
                + " (delvewheel 1.13.0 or later) on the PATH or in the virtual environment, or disable the pool with "
                + PythonPoolConfiguration.PREFIX + ".enabled = false.";
        }
        return "Native access is allowed and the Python context pool is enabled, but GraalPy lets only one context"
            + " in the process load C extension modules such as numpy: importing one in any other context fails with"
            + " SystemError. " + remedy;
    }

    /**
     * Pre-start the configured number of pooled contexts on a background thread once the application
     * has started, so the first requests find a context ready rather than paying for its initialization.
     *
     * @param event The startup event
     */
    @Override
    public void onApplicationEvent(StartupEvent event) {
        if (prestart <= 0 || runtime.pool() != this) {
            // pre-starting is off, or there is no pool: pooling is disabled or the context is reused
            return;
        }
        Thread thread = Thread.ofPlatform()
            .name(PRESTART_THREAD_NAME)
            .daemon(true)
            .unstarted(this::prestartContexts);
        thread.setContextClassLoader(applicationContext.getClassLoader());
        prestartThread.set(thread);
        thread.start();
    }

    /**
     * The thread pre-starting contexts, while it runs or after it finished.
     *
     * @return The thread, or {@code null} when nothing was pre-started
     */
    @Nullable Thread prestartThread() {
        return prestartThread.get();
    }

    private void prestartContexts() {
        long start = System.nanoTime();
        int created = 0;
        try {
            List<PythonContextRuntime.PythonClassReference> applicationClasses = applicationClassesToWarmUp();
            // bounded: an event loop that takes a pooled context lowers the count again
            while (created < prestart && prestartContext(applicationClasses)) {
                created++;
            }
            if (LOG.isDebugEnabled()) {
                LOG.debug("Pre-started {} pooled Python context(s) in {}ms", created, Duration.ofNanos(System.nanoTime() - start).toMillis());
            }
        } catch (RuntimeException e) {
            if (isPrestartStopped()) {
                LOG.debug("Pre-starting pooled Python contexts stopped by shutdown", e);
            } else {
                // not fatal: requests create the contexts they need on demand, as without pre-starting
                LOG.warn("Failed to pre-start a pooled Python context; contexts are created on demand instead", e);
            }
        }
    }

    /**
     * Create one pooled context and make it available, unless the pool already holds as many as are
     * pre-started (a request may have created one first) or the application is stopping.
     * <p>
     * The context is created through the same single creation slot as a borrow, so a request that
     * arrives while it is being created waits for it and then borrows it, rather than creating another.
     * <p>
     * The application classes are imported after the slot is freed, with the context held as a borrow
     * holds it: an import that calls back into the pool (a module that runs Python of another bean when
     * it loads) resolves in the context it runs in rather than waiting for a creation slot this thread
     * holds. A request that arrives meanwhile finds the context busy, as it would find a borrowed one.
     *
     * @param applicationClasses The application classes to import into the context before it is borrowed
     * @return Whether a context was created
     */
    private boolean prestartContext(List<PythonContextRuntime.PythonClassReference> applicationClasses) {
        synchronized (this) {
            while (true) {
                if (prestartStopped || closed || gracefulShutdownStarted.get() || size.get() >= prestart) {
                    return false;
                }
                if (creatingContext == null) {
                    creatingContext = Thread.currentThread();
                    break;
                }
                try {
                    // a request is creating a context; it may be all the pool needs
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        Context created = null;
        Context held = null;
        try {
            // idle until borrowed: not counted as active
            created = createBorrowedPooledContext(true, false, false);
            if (created != null) {
                warmUp(created);
            }
        } finally {
            synchronized (this) {
                creatingContext = null;
                // a closing pool has the context in its snapshot and closes it
                if (created != null && !closed) {
                    if (applicationClasses.isEmpty()) {
                        pooledQueue.add(created);
                    } else {
                        // held as a borrow holds it until the application classes are imported
                        activeContexts++;
                        held = created;
                    }
                }
                notifyAll();
            }
        }
        if (held != null) {
            try {
                importApplicationClasses(held, applicationClasses);
            } finally {
                release(held);
            }
        }
        return created != null;
    }

    /**
     * The Python classes of the application's beans, which a pre-started context imports before its first
     * borrow (see {@link #importApplicationClasses}).
     * <p>
     * Empty when C extension modules may load in one context only: importing the module of a bean that uses
     * one could take the C API from the context that would otherwise have loaded it, and fail that context
     * instead. Read from the bean definitions whose generated type carries {@link io.micronaut.context.python.annotation.PythonClass}, so the list
     * holds only the classes of beans whose requirements are met, each once, also those of beans that expose only some
     * of their types. A pre-started context that may access native code imports none of them unless native module
     * isolation is verified (see {@link #importApplicationClasses}).
     *
     * @return The class references, in the order of the bean definitions
     */
    private List<PythonContextRuntime.PythonClassReference> applicationClassesToWarmUp() {
        if (nativeModulesShareOneContext) {
            LOG.debug("Pre-started Python contexts do not import the application's modules: C extension modules may load in one context only");
            return List.of();
        }
        java.util.Set<PythonContextRuntime.PythonClassReference> classes = new java.util.LinkedHashSet<>();
        try {
            for (BeanDefinition<?> definition : applicationContext.getBeanDefinitions(ValueCoercible.class)) {
                addApplicationClass(classes, definition.getBeanType());
            }
            // a bean that exposes only some of its types (@Bean(typed = ...)) is no candidate for ValueCoercible:
            // looked up by the types it exposes, as the application looks it up, so that a bean another
            // replaces (@Replaces) or that is disabled is not imported
            for (Class<?> exposedType : typesExposedByPythonBeansOnly()) {
                for (BeanDefinition<?> definition : applicationContext.getBeanDefinitions(exposedType)) {
                    if (ValueCoercible.class.isAssignableFrom(definition.getBeanType())) {
                        addApplicationClass(classes, definition.getBeanType());
                    }
                }
            }
        } catch (RuntimeException e) {
            // advisory: the first borrow of each context imports what it needs, as without warming up
            LOG.debug("Could not list the Python classes of the application's beans; pre-started contexts import them on first use", e);
            return List.of();
        }
        return List.copyOf(classes);
    }

    /**
     * The types that beans generated from Python classes expose when they do not expose themselves as
     * {@link ValueCoercible}, as {@code @Bean(typed = ...)} declares.
     *
     * @return The exposed types, in the order of the bean definitions
     */
    private java.util.Set<Class<?>> typesExposedByPythonBeansOnly() {
        java.util.Set<Class<?>> exposedOnly = new java.util.LinkedHashSet<>();
        for (BeanDefinitionReference<Object> reference : applicationContext.getBeanDefinitionReferences()) {
            java.util.Set<Class<?>> exposedTypes = reference.getExposedTypes();
            if (!exposedTypes.isEmpty() && !exposedTypes.contains(ValueCoercible.class)
                && ValueCoercible.class.isAssignableFrom(reference.getBeanType())
                && reference.isPresent()) {
                exposedOnly.addAll(exposedTypes);
            }
        }
        return exposedOnly;
    }

    /**
     * Whether a pooled context may access native code. Read from the context itself, since a
     * {@link GraalPyContextCustomizer} runs for each context and may allow native access to one and not another.
     *
     * @param context The pooled context, held by the calling thread
     * @return Whether it may access native code, also when that could not be determined
     */
    private static boolean mayAccessNativeCode(Context context) {
        try {
            return PythonContextRegistry.withTrackedExecutionFrame(context, true, () -> context.eval(NATIVE_ACCESS_SOURCE).asBoolean());
        } catch (RuntimeException e) {
            LOG.debug("Could not determine whether a pre-started Python context may access native code", e);
            return true;
        }
    }

    private static void addApplicationClass(java.util.Set<PythonContextRuntime.PythonClassReference> classes, Class<?> beanType) {
        PythonContextRuntime.PythonClassReference classReference = PythonContextRuntime.pythonClassReference(beanType);
        if (classReference != null) {
            classes.add(classReference);
        }
    }

    /**
     * Import the modules of the application's classes into a pre-started context and resolve the classes, as
     * the first borrow that uses each of them would: the import of the application is what a first request
     * on a warm context still paid for. Only imports run, the way a first use imports a module; no instance
     * is created and no method is called. A class that fails to import is left to its first use, which
     * imports it again and reports the failure where it did before; the others are imported regardless.
     *
     * @param context The pre-started context, held by the calling thread and not available to borrowers
     * @param applicationClasses The classes to import
     */
    private void importApplicationClasses(Context context, List<PythonContextRuntime.PythonClassReference> applicationClasses) {
        if (!nativeModulesIsolated && mayAccessNativeCode(context)) {
            LOG.debug("A pre-started Python context that may access native code does not import the application's modules: C extension modules may load in one context only");
            return;
        }
        long start = System.nanoTime();
        int imported = 0;
        int failed = 0;
        for (PythonContextRuntime.PythonClassReference classReference : applicationClasses) {
            if (isPrestartStopped()) {
                LOG.debug("Importing the application's classes into a pre-started Python context stopped by shutdown");
                return;
            }
            try {
                // a frame per class: a closing pool waits for the import running, not for the whole list
                PythonContextRegistry.withTrackedExecutionFrame(context, true, () -> PythonContextRuntime.findClass(classReference, context));
                imported++;
            } catch (RuntimeException e) {
                failed++;
                if (isPrestartStopped()) {
                    LOG.debug("Importing the application's classes into a pre-started Python context stopped by shutdown", e);
                    return;
                }
                LOG.debug("Could not import the Python class [{}] into a pre-started context; its first use imports it instead",
                    classReference.displayName(), e);
            }
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Imported {} application class(es) into a pre-started Python context in {}ms ({} failed)",
                imported, Duration.ofNanos(System.nanoTime() - start).toMillis(), failed);
        }
    }

    /**
     * Do the work every context does on its first borrow, ahead of it: import the runtime module the
     * bridge calls go through, which imports {@code asyncio} and other modules that are slow to load.
     * Measured on a small application this was most of the first request, far more than building the
     * context. A failure leaves the context as a borrow would find it, so the borrow imports it again.
     * The application's own classes are imported afterwards, by {@link #importApplicationClasses}.
     *
     * @param context The pre-started context, not yet available to borrowers
     */
    private void warmUp(Context context) {
        long start = System.nanoTime();
        try {
            PythonContextRegistry.withExecutionFrame(context, () -> PythonContextRuntime.helper(context, "__micronaut_import_module"));
        } catch (RuntimeException e) {
            if (isPrestartStopped()) {
                LOG.debug("Warming up a pre-started Python context stopped by shutdown", e);
            } else {
                LOG.warn("Failed to warm up a pre-started Python context; its first borrow does instead", e);
            }
            return;
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Warmed up pre-started Python context in {}ms", Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
    }

    private synchronized boolean isPrestartStopped() {
        return prestartStopped || closed;
    }

    /**
     * Borrow a pooled context, creating one lazily while the pool is below its target size.
     * <p>
     * Borrowed contexts must be returned with {@link #release(Context)} so the bounded pool does
     * not starve subsequent generated bridge calls.
     *
     * @return A pooled context ready for exclusive use by the caller
     */
    Context borrow() {
        return borrow0(true, true);
    }

    /**
     * Borrow a pooled context without waiting for one to be released: an idle context, or a new one,
     * beyond the target size when the pool is full. For a thread that executes Python of a context
     * another thread holds alone, such as a worker of {@code asyncio.run_in_executor}: the holder may be
     * awaiting that very worker, so waiting for a release could wait for the holder, which waits for
     * the worker. A context beyond the target size is closed by {@link #release(Context)} rather than
     * kept. The borrow waits only for a context another thread is creating, which no lease holds up.
     *
     * @return A context ready for exclusive use by the caller
     */
    private Context borrowWithoutWaiting() {
        return borrow0(true, false);
    }

    /**
     * Return a borrowed context to the tail of the available queue.
     *
     * @param c The context previously obtained from {@link #borrow()}
     */
    void release(Context c) {
        if (!overflowContexts.isEmpty() && overflowContexts.contains(c)) {
            closeOverflowContext(c);
            return;
        }
        boolean closeNow;
        synchronized (this) {
            if (activeContexts > 0) {
                activeContexts--;
            }
            if (closed) {
                // The pool is closing or closed. A context still tracked in pooledContexts is closed by
                // closePool once idle; one that was already removed would otherwise leak.
                closeNow = !pooledContexts.contains(c);
            } else {
                closeNow = false;
                pooledQueue.add(c);
                notifyAll();
            }
        }
        if (closeNow) {
            closeContext(c);
        }
    }

    int pooledContextCount() {
        return size.get();
    }

    /**
     * The contexts created beyond the target size that are not closed yet.
     *
     * @return The number of such contexts
     */
    int overflowContextCount() {
        return overflowContexts.size();
    }

    int availableContextCount() {
        synchronized (this) {
            return pooledQueue.size();
        }
    }

    @Override
    // resource: the pool owns its contexts and closes them, not a caller holding one;
    // DataFlowIssue: T may be nullable, and the callback's null is the result
    @SuppressWarnings({"resource", "DataFlowIssue"})
    public <T extends @Nullable Object> T withContext(Function<Context, T> callback) {
        Objects.requireNonNull(callback, "callback");
        if (PythonContextRuntime.isReuseContext() || targetSize <= 0) {
            return PythonContextRuntime.withPrimaryContext(callback);
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            Context eventLoopContext = getEventLoopContext(eventLoop);
            // no Java monitor around the call: the GIL already serialises guest execution.
            // A tracked frame: a closing event-loop context refuses the call instead of being revived.
            return PythonContextRegistry.withTrackedExecutionFrame(eventLoopContext, () -> callback.apply(eventLoopContext));
        }
        // a callback reached from guest code of a context the thread holds alone gets it; borrowing a
        // second one would wait forever once every context is held by such a caller. That holds for a
        // held context of any frame of the thread, also below a frame of the primary context (a
        // withContext callback that called a static method). The primary context itself is not the
        // caller's alone: a caller in frames of it only borrows one
        Context held = PythonContextRegistry.leasedContext(this::isPoolContext);
        if (held != null && held == PythonContextRegistry.currentContext()) {
            return callback.apply(held);
        }
        if (held != null) {
            // below another frame, the held context is entered again so the callback sees it as current
            return PythonContextRegistry.withExecutionFrame(held, () -> callback.apply(held));
        }
        // a thread executing in a pooled context it does not hold, such as a worker of run_in_executor,
        // shares it with the holder and the holder's other workers: it takes a context of its own, and
        // without waiting for a release, since the holder may be awaiting it
        boolean holdsNone = PythonContextRegistry.innermostContext(this::isPoolContext) == null;
        Context borrowed = holdsNone ? borrow() : borrowWithoutWaiting();
        try {
            return PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> callback.apply(borrowed));
        } finally {
            release(borrowed);
        }
    }

    /**
     * Whether a context is one the pool lends for exclusive use: a pooled context or one beyond the target size.
     *
     * @param context A context, or a view of it
     * @return Whether the context is one of the pool's contexts that a caller holds alone when borrowed
     */
    private boolean isPoolContext(Context context) {
        return pooledContexts.contains(context) || (!overflowContexts.isEmpty() && overflowContexts.contains(context));
    }

    /**
     * @return The application context the pool was built with
     */
    ApplicationContext applicationContext() {
        return applicationContext;
    }

    /**
     * Borrow a context, hand it to the callback, and release it after the callback completes.
     *
     * <p>For a caller that resolves its own value in the context rather than a class cached by
     * the pool: a pooled bean with constructor arguments owns its per-context instances, because
     * the pool's cache is keyed by class and two such beans of one class can hold different
     * dependencies.
     *
     * @param fn The callback that receives the borrowed context
     * @param <T> The callback result type
     * @return The callback result
     */
    <T> T withLeasedContext(java.util.function.Function<Context, T> fn) {
        return inContext(fn);
    }

    /**
     * Runs a callback against a context, reusing the one this thread is already executing in
     * rather than borrowing a second.
     *
     * <p>Borrowing while holding is a deadlock, not an inefficiency: every caller ends up holding
     * one context and waiting for another, and the contexts they wait for are the ones they hold.
     * It is also wrong before it is slow -- a value belongs to the context it was created in, so
     * host code reached from guest code has to answer in the context that called it.
     *
     * <p>Every leasing path goes through here or {@link #inContextUntilComplete}, so a new caller
     * cannot reintroduce the deadlock by forgetting the check.
     *
     * @param fn The callback that receives the context
     * @param <T> The callback result type
     * @return The callback result
     */
    private <T> T inContext(java.util.function.Function<Context, T> fn) {
        Context entered = PythonContextRegistry.currentContext();
        if (entered != null) {
            return fn.apply(entered);
        }
        Context c = borrow();
        try {
            return PythonContextRegistry.withLeasedExecutionFrame(c, () -> fn.apply(c));
        } finally {
            release(c);
        }
    }

    /**
     * {@link #inContext} for a callback returning a stage, which keeps the lease until the stage
     * completes. A reused context is not leased: it belongs to the caller's frame, as it does on
     * the event-loop path.
     *
     * @param fn The callback that receives the context and returns the stage
     * @return The stage
     */
    private CompletionStage<?> inContextUntilComplete(Function<Context, CompletionStage<?>> fn) {
        Context entered = PythonContextRegistry.currentContext();
        if (entered != null) {
            return fn.apply(entered);
        }
        return leaseUntilComplete(fn);
    }

    /**
     * Borrow a context and keep it leased until the stage the callback returns completes; see
     * {@link #withLeasedContext} and {@link #withClassUntilComplete}.
     *
     * @param fn The callback that receives the borrowed context and returns the stage
     * @return The stage
     */
    CompletionStage<?> withLeasedContextUntilComplete(Function<Context, CompletionStage<?>> fn) {
        return inContextUntilComplete(fn);
    }

    /**
     * Borrow a context, resolve a cached class value in that context, and release the context after the callback completes.
     *
     * @param classReference The Python class reference
     * @param fn The callback that receives the context-local class value
     * @param <T> The callback result type
     * @return The callback result
     */
    <T> T withClass(PythonContextRuntime.PythonClassReference classReference, java.util.function.Function<Value, T> fn) {
        return inContext(c -> fn.apply(getOrCreateClass(c, classReference)));
    }

    /**
     * Borrow a context, resolve a cached script/module value in that context, and release the
     * context after the callback completes.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @param fn The callback that receives the context-local script value
     * @param <T> The callback result type
     * @return The callback result
     */
    <T> T withScript(String packageName, String scriptName, java.util.function.Function<Value, T> fn) {
        return inContext(c -> fn.apply(getOrCreateScript(c, packageName, scriptName)));
    }

    /**
     * Borrow a context, resolve a cached class value in it and keep the context leased until the
     * stage the callback returns completes.
     * <p>
     * A coroutine returned by a bridge call runs on the context that created it, so that context is
     * not idle, and must not be lent to another caller, until the coroutine is done.
     *
     * @param classReference The Python class reference
     * @param fn The callback that receives the context-local class value and returns the stage
     * @return The stage
     */
    CompletionStage<?> withClassUntilComplete(PythonContextRuntime.PythonClassReference classReference, Function<Value, CompletionStage<?>> fn) {
        return inContextUntilComplete(c -> fn.apply(getOrCreateClass(c, classReference)));
    }

    /**
     * Borrow a context, resolve a cached script value in it and keep the context leased until the
     * stage the callback returns completes; see {@link #withClassUntilComplete}.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @param fn The callback that receives the context-local script value and returns the stage
     * @return The stage
     */
    CompletionStage<?> withScriptUntilComplete(String packageName, String scriptName, Function<Value, CompletionStage<?>> fn) {
        return inContextUntilComplete(c -> fn.apply(getOrCreateScript(c, packageName, scriptName)));
    }

    private CompletionStage<?> leaseUntilComplete(Function<Context, CompletionStage<?>> fn) {
        Context c = borrow();
        CompletionStage<?> stage = null;
        try {
            stage = Objects.requireNonNull(PythonContextRegistry.withLeasedExecutionFrame(c, () -> fn.apply(c)), "stage");
        } finally {
            if (stage == null) {
                // the coroutine was never produced: the lease ends with the failure
                release(c);
            }
        }
        AtomicBoolean released = new AtomicBoolean();
        stage.whenComplete((ignored, ignoredFailure) -> {
            if (released.compareAndSet(false, true)) {
                // the stage can complete while Python still runs in the context: a cancel or a timeout of
                // the caller, or the coroutine completing the future before it has unwound. The context
                // is lent to the next caller only once nothing executes in it any longer
                PythonContextRegistry.onNoActiveExecutions(c, () -> release(c));
            }
        });
        return stage;
    }

    /**
     * Borrow a context, resolve a cached evaluated value in that context, and release the context
     * after the callback completes.
     *
     * @param expression The Python expression or statements to evaluate
     * @param fn The callback that receives the context-local value
     * @param <T> The callback result type
     * @return The callback result
     */
    <T> T withValue(String expression, java.util.function.Function<Value, T> fn) {
        return inContext(c -> fn.apply(getOrCreateValue(c, expression)));
    }

    /**
     * Resolve a class instance for a caller that owns no context.
     * <p>
     * The value comes from the primary context, which the pool never hands out for exclusive use: a
     * value taken from an idle pooled context would be shared with whichever thread borrows that
     * context next. Callers that need the value in a pooled context re-coerce it there through
     * {@link PooledValueCoercible#asPolyglotValue(Context)}.
     *
     * @param classReference The class reference
     * @return A class value of the primary context
     */
    Value getAnyClass(PythonContextRuntime.PythonClassReference classReference) {
        // the primary context is shared: the load runs inside a frame of it
        return PythonContextRegistry.withExecutionFrame(primaryContext, () -> getOrCreateClass(primaryContext, classReference));
    }

    /**
     * Resolve a cached class instance in a caller-selected context.
     *
     * @param context The context that should own the value
     * @param classReference The Python class reference
     * @return The context-local class value
     */
    Value getClass(Context context, PythonContextRuntime.PythonClassReference classReference) {
        return getOrCreateClass(context, classReference);
    }

    /**
     * Resolve a script/module for a caller that owns no context; see {@link #getAnyClass}.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @return A script value of the primary context
     */
    Value getAnyScript(String packageName, String scriptName) {
        // the primary context is shared: the load and any pending injection run inside a frame of it
        return PythonContextRegistry.withExecutionFrame(primaryContext, () -> getOrCreateScript(primaryContext, packageName, scriptName));
    }

    /**
     * Resolve a cached script/module value in a caller-selected context.
     *
     * @param context The context that should own the value
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @return The context-local script value
     */
    Value getScript(Context context, String packageName, String scriptName) {
        return getOrCreateScript(context, packageName, scriptName);
    }

    /**
     * Resolve a cached evaluated value in a caller-selected context.
     *
     * @param context The context that should own the value
     * @param expression The Python expression or statements to evaluate
     * @return The context-local value
     */
    Value getValue(Context context, String expression) {
        return getOrCreateValue(context, expression);
    }

    /**
     * Resolve a class instance in the dedicated context associated with an asyncio event loop.
     *
     * @param eventLoop The Python event loop that owns the context
     * @param classReference The Python class reference
     * @return The event-loop-local class value
     */
    Value getEventLoopClass(PythonEventLoop eventLoop, PythonContextRuntime.PythonClassReference classReference) {
        return getOrCreateClass(getOrCreateEventLoopContext(eventLoop), classReference);
    }

    /**
     * Resolve a script/module in the dedicated context associated with an asyncio event loop.
     *
     * @param eventLoop The Python event loop that owns the context
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @return The event-loop-local script value
     */
    Value getEventLoopScript(PythonEventLoop eventLoop, String packageName, String scriptName) {
        return getOrCreateScript(getOrCreateEventLoopContext(eventLoop), packageName, scriptName);
    }

    /**
     * Record and apply a host value injection for a script/module across existing and future
     * pooled contexts.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @param attribute The script member to set
     * @param value The host value to coerce into each target context
     */
    void injectScript(String packageName, String scriptName, String attribute, Object value) {
        injectScript(packageName, scriptName, attribute, value, false);
    }

    /**
     * Record and apply an async-aware host value injection for a script/module across existing and
     * future pooled contexts.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @param attribute The script member to set
     * @param value The host value to adapt for async/event-loop use
     */
    void injectScriptAsync(String packageName, String scriptName, String attribute, Object value) {
        injectScript(packageName, scriptName, attribute, value, true);
    }

    private void injectScript(String packageName, String scriptName, String attribute, Object value, boolean async) {
        String key = scriptKey(packageName, scriptName);
        scriptInjections.computeIfAbsent(key, ignored -> new ConcurrentHashMap<>()).put(attribute, value);
        if (async) {
            asyncScriptInjections.computeIfAbsent(key, ignored -> ConcurrentHashMap.newKeySet()).add(attribute);
        }
        // recorded only: a pooled context may be borrowed by another thread and an event-loop context
        // belongs to its loop's thread, so each context applies the injection itself, inside its
        // owner's execution frame, the next time the script is asked for
        injectionVersion.incrementAndGet();
    }

    /**
     * Apply the injections recorded for a script that this context has not applied yet. Called by the
     * context's owner: a borrowed pooled context, an event-loop context on its loop, or the primary
     * context inside a frame.
     */
    private void applyPendingInjections(Context context, String key, Value script) {
        Map<String, Long> applied = appliedInjections.computeIfAbsent(context, ignored -> new ConcurrentHashMap<>());
        long version = injectionVersion.get();
        Long done = applied.get(key);
        if (done != null && done == version) {
            return;
        }
        // the version is read before the injections, so one recorded meanwhile is applied again later
        applyInjections(key, script);
        applied.put(key, version);
    }

    Context getEventLoopContext(PythonEventLoop eventLoop) {
        return getOrCreateEventLoopContext(eventLoop);
    }

    /**
     * The context associated with an asyncio event loop, if one was created.
     *
     * @param eventLoop The Python event loop
     * @return The event-loop context, or null
     */
    @Nullable Context findEventLoopContext(PythonEventLoop eventLoop) {
        return eventLoopContexts.get(eventLoop);
    }

    private Context getOrCreateEventLoopContext(PythonEventLoop eventLoop) {
        Context existing = eventLoopContexts.get(eventLoop);
        if (existing != null) {
            return existing;
        }
        Context created = borrow0(false, true);
        Context result;
        boolean poolClosed;
        synchronized (this) {
            poolClosed = closed;
            if (poolClosed) {
                result = created;
            } else {
                existing = eventLoopContexts.putIfAbsent(eventLoop, created);
                result = existing == null ? created : existing;
            }
        }
        if (poolClosed) {
            closeContext(created);
            throw new IllegalStateException("Pool closed");
        }
        if (!result.equals(created)) {
            cache.remove(created);
            closeContext(created);
        } else {
            // outside the pool monitor: a loop that has terminated already runs the listener at once
            terminationListeners.put(created, eventLoop.onTermination(() -> retireEventLoopContext(eventLoop, created)));
            if (closed || !created.equals(eventLoopContexts.get(eventLoop))) {
                // the pool closed, or the loop terminated, while the listener was registered: it has
                // nothing left to do, and closePool may have detached the listeners before this one
                detachTerminationListener(created);
            }
        }
        return result;
    }

    private void detachTerminationListener(Context context) {
        Runnable detach = terminationListeners.remove(context);
        if (detach != null) {
            detach.run();
        }
    }

    /**
     * Forget the context of an event loop that terminated and close it once nothing executes in it:
     * a replacement loop gets a context of its own, so the old one would otherwise stay open until
     * the pool closes. Marked closing at once, the context refuses new tracked calls instead of being
     * revived; a call already running in it completes first. Runs at most once per context, and not
     * once the pool is closing, which closes the contexts still in the map itself.
     *
     * @param eventLoop The terminated event loop
     * @param context Its context
     */
    private void retireEventLoopContext(PythonEventLoop eventLoop, Context context) {
        boolean retired;
        synchronized (this) {
            // the same monitor as closeContexts' snapshot: a context is closed by the pool or here, never both
            retired = !closed && eventLoopContexts.remove(eventLoop, context);
            if (retired) {
                retiringContexts.add(context);
            }
        }
        // the listener ran: the loop holds it no longer
        terminationListeners.remove(context);
        if (!retired) {
            return;
        }
        // no monitor is held while the context closes: guest code still running in it must be able to finish
        PythonContextRegistry.closeWhenIdle(context, () -> {
            try {
                GraalPyContextFactory.closeContext(context);
            } catch (RuntimeException e) {
                // reported by closeContext; the call whose exit closes the context, or the loop's
                // termination, must not fail for it
                LOG.debug("Closing the Python context of a terminated event loop failed", e);
            } finally {
                cache.remove(context);
                appliedInjections.remove(context);
                retiringContexts.remove(context);
            }
        });
    }

    /**
     * Close a context created beyond the target size once nothing executes in it any longer: it is
     * released, and the pool keeps no more contexts than its target. Guest code it started that still
     * runs completes first.
     *
     * @param context The released context
     */
    private void closeOverflowContext(Context context) {
        PythonContextRegistry.closeWhenIdle(context, () -> {
            try {
                GraalPyContextFactory.closeContext(context);
            } catch (RuntimeException e) {
                // reported by closeContext; the release that closes the context must not fail for it
                LOG.debug("Closing a Python context beyond the pool target failed", e);
            } finally {
                cache.remove(context);
                appliedInjections.remove(context);
                overflowContexts.remove(context);
            }
        });
    }

    /**
     * @param pooled When {@code true}, this context should be counted towards {@link #size} and
     *               included in {@link #pooledContexts}.
     * @param waitForRelease When {@code false}, a full pool creates a context beyond its target size
     *               instead of waiting for a release; see {@link #borrowWithoutWaiting()}
     */
    private Context borrow0(boolean pooled, boolean waitForRelease) {
        long start = System.nanoTime();
        long lastWarned = start;
        borrows.incrementAndGet();
        long maxWaitNanosLimit = maxWait != null && maxWait.isPositive() ? maxWait.toNanos() : 0L;
        boolean waited = false;
        boolean overflow;
        synchronized (this) {
            boolean countingWait = false;
            try {
                while (true) {
                    if (closed) {
                        throw new IllegalStateException("Pool closed");
                    }
                    Context polled = pooledQueue.poll();
                    if (polled != null) {
                        if (!pooled) {
                            size.decrementAndGet();
                            pooledContexts.remove(polled);
                        } else {
                            activeContexts++;
                        }
                        recordWait(start, waited);
                        return polled;
                    }
                    if (creatingContext == null && (!pooled || !waitForRelease || size.get() < targetSize)) {
                        // Serialize creation to bound the transient CPU and memory cost of GraalPy startup.
                        creatingContext = Thread.currentThread();
                        overflow = pooled && size.get() >= targetSize;
                        break;
                    }
                    long waitNanos = 0L;
                    // max-wait bounds how long a borrow blocks without a context, as BlockingQueue.poll(timeout)
                    // does: a context released or a creation slot freed by the time a timed-out waiter has
                    // re-entered the monitor is granted above, rather than failing next to it
                    if (maxWaitNanosLimit > 0L) {
                        long remainingNanos = maxWaitNanosLimit - (System.nanoTime() - start);
                        if (remainingNanos <= 0L) {
                            recordWait(start, waited);
                            throw new IllegalStateException("Timed out after " + maxWait + " waiting for a Python context (pool target: "
                                + targetSize + ", current: " + size.get() + ", queue: " + pooledQueue.size() + ")");
                        }
                        waitNanos = remainingNanos;
                    }
                    waited = true;
                    if (!countingWait) {
                        waitingThreads++;
                        countingWait = true;
                    }
                    try {
                        // Another thread is creating a context; wait for it or for a release.
                        if (warnThreshold != null && warnThreshold.isPositive() && LOG.isWarnEnabled()) {
                            long now = System.nanoTime();
                            long warnNanos = lastWarned + warnThreshold.toNanos() - now;
                            if (warnNanos <= 0L) {
                                LOG.warn("No available Python contexts; waiting {} so far (pool target: {}, current: {}, queue: {})", Duration.ofNanos(now - start), targetSize, size.get(), pooledQueue.size());
                                lastWarned = now;
                                warnNanos = warnThreshold.toNanos();
                            }
                            waitNanos = waitNanos > 0L ? Math.min(waitNanos, warnNanos) : warnNanos;
                        }
                        if (waitNanos > 0L) {
                            // Object.wait(0, 0) means wait forever; ensure at least 1ns when a bounded wait is requested.
                            long millis = waitNanos / 1_000_000L;
                            int nanosPart = (int) (waitNanos % 1_000_000L);
                            if (millis == 0L && nanosPart == 0) {
                                nanosPart = 1;
                            }
                            wait(millis, nanosPart);
                        } else {
                            wait();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while waiting for a Python context", e);
                    }
                    // We were notified, retry polling after checking the closed state.
                }
            } finally {
                if (countingWait) {
                    waitingThreads--;
                }
            }
        }
        recordWait(start, waited);
        assert creatingContext == Thread.currentThread();
        try {
            if (overflow) {
                LOG.debug("Creating a Python context beyond the pool target of {} for a thread that must not wait for one", targetSize);
            }
            Context created = createBorrowedPooledContext(pooled && !overflow, pooled && !overflow, overflow);
            if (created == null) {
                throw new IllegalStateException("Pool closed");
            }
            return created;
        } finally {
            synchronized (this) {
                creatingContext = null;
                notifyAll();
            }
        }
    }

    private void recordWait(long start, boolean waited) {
        if (!waited) {
            return;
        }
        long elapsed = System.nanoTime() - start;
        waits.incrementAndGet();
        totalWaitNanos.addAndGet(elapsed);
        maxWaitNanos.accumulateAndGet(elapsed, Math::max);
    }

    @Override
    public PythonPoolStatistics statistics() {
        int idle;
        int active;
        int waiting;
        boolean poolClosed;
        synchronized (this) {
            idle = pooledQueue.size();
            active = activeContexts;
            waiting = waitingThreads;
            poolClosed = closed;
        }
        return new PythonPoolStatistics(targetSize > 0, targetSize, size.get(), idle, eventLoopContexts.size(),
            borrows.get(), waits.get(), totalWaitNanos.get() / 1_000_000, maxWaitNanos.get() / 1_000_000, poolClosed,
            active, waiting);
    }

    /**
     * @param pooled When {@code true}, the context is counted towards {@link #size} and included in {@link #pooledContexts}
     * @param borrowed When {@code true}, the context goes straight to a borrower and is counted as active;
     *                 a pre-started context goes to the idle queue instead
     * @param overflow When {@code true}, the context is beyond the target size and closed once released
     * @return The created context, or {@code null} if the pool closed meanwhile
     */
    private @Nullable Context createBorrowedPooledContext(boolean pooled, boolean borrowed, boolean overflow) {
        assert Thread.currentThread() == creatingContext;

        if (closed) {
            return null;
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Creating Pooled Python context {}", size.get());
        }
        Context c = createContext();
        // Registration and the closed check share the pool monitor with closePool's snapshot, so a
        // context created while the pool closes is either in that snapshot or closed right here.
        synchronized (this) {
            if (!closed) {
                cache.put(c, new ConcurrentHashMap<>());
                if (pooled) {
                    pooledContexts.add(c);
                    size.incrementAndGet();
                    if (borrowed) {
                        activeContexts++;
                    }
                } else if (overflow) {
                    overflowContexts.add(c);
                }
                return c;
            }
        }
        closeContext(c);
        return null;
    }

    private Context createContext() {
        assert Thread.currentThread() == creatingContext;

        try {
            return GraalPyContextFactory.buildContext(
                hostAccess,
                engine,
                applicationContext.getClassLoader(),
                contextConfiguration
            );
        } catch (IOException e) {
            throw new ApplicationStartupException("Failed to create Python context: " + e.getMessage(), e);
        }
    }

    private static void closeContext(Context context) {
        try {
            GraalPyContextFactory.closeContext(context);
        } catch (PolyglotException e) {
            if (e.isCancelled()) {
                LOG.debug("Python pool context was already cancelled while closing", e);
            } else {
                LOG.warn("Unexpected error while closing Python pool context", e);
                throw e;
            }
        } catch (RuntimeException | Error e) {
            LOG.warn("Unexpected error while closing Python pool context", e);
            throw e;
        }
    }

    /**
     * Waits until no context of the pool is being created, so that every context that read the application's
     * files before they changed is registered.
     *
     * @param deadlineNanos The {@link System#nanoTime()} to give up at
     * @return Whether no context is being created
     * @throws InterruptedException if the thread is interrupted
     */
    boolean awaitContextCreation(long deadlineNanos) throws InterruptedException {
        synchronized (this) {
            while (creatingContext != null) {
                long remaining = deadlineNanos - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return true;
        }
    }

    /**
     * @return The pooled contexts created so far, borrowed or idle
     */
    List<Context> pooledContextsSnapshot() {
        return List.copyOf(pooledContexts);
    }

    /**
     * @return The contexts of the asyncio event loops, by loop
     */
    Map<PythonEventLoop, Context> eventLoopContextsSnapshot() {
        return Map.copyOf(eventLoopContexts);
    }

    private List<Context> snapshotIncludingPrimary() {
        List<Context> contexts = new ArrayList<>(pooledContexts.size() + eventLoopContexts.size() + retiringContexts.size()
            + overflowContexts.size() + 1);
        contexts.add(primaryContext);
        contexts.addAll(pooledContexts);
        contexts.addAll(eventLoopContexts.values());
        // a retiring context closes by itself once idle, but it is the pool's until then, as is one
        // beyond the target size, which its release closes
        contexts.addAll(retiringContexts);
        contexts.addAll(overflowContexts);
        return contexts;
    }

    /*
     * Guest code never runs inside a ConcurrentHashMap remapping function: the map holds a bin lock
     * there, so Python code re-entering the runtime for the same key would fail with a recursive
     * update, and other threads would wait on the bin for as long as the guest code runs.
     * A duplicate load settles with putIfAbsent instead.
     */
    private Value getOrCreateClass(Context c, PythonContextRuntime.PythonClassReference classReference) {
        Map<String, Value> m = cache.computeIfAbsent(c, _ -> new ConcurrentHashMap<>());
        String key = classReference.cacheKey();
        Value existing = m.get(key);
        if (existing != null) {
            return existing;
        }
        Value cls = loadClass(c, classReference);
        Value created = cls.canInstantiate() ? cls.newInstance() : cls;
        Value prior = m.putIfAbsent(key, created);
        return prior != null ? prior : created;
    }

    private Value getOrCreateScript(Context c, String packageName, String scriptName) {
        Map<String, Value> m = cache.computeIfAbsent(c, _ -> new ConcurrentHashMap<>());
        String key = scriptKey(packageName, scriptName);
        Value existing = m.get(key);
        if (existing == null) {
            Value script = loadScript(c, packageName, scriptName);
            Value prior = m.putIfAbsent(key, script);
            existing = prior != null ? prior : script;
        }
        applyPendingInjections(c, key, existing);
        return existing;
    }

    private void applyInjections(String key, Value script) {
        scriptInjections.getOrDefault(key, Map.of())
            .forEach((attribute, value) -> script.putMember(
                attribute,
                coerceInjectedValue(script, value, asyncScriptInjections.getOrDefault(key, java.util.Set.of()).contains(attribute))
            ));
    }

    private Value getOrCreateValue(Context c, String expression) {
        Map<String, Value> m = cache.computeIfAbsent(c, _ -> new ConcurrentHashMap<>());
        String key = valueKey(expression);
        Value existing = m.get(key);
        if (existing != null) {
            return existing;
        }
        Value created = c.eval(PYTHON, expression);
        Value prior = m.putIfAbsent(key, created);
        return prior != null ? prior : created;
    }

    private static @Nullable Object coerceInjectedValue(Value script, Object value, boolean async) {
        if (async) {
            return PythonCoercion.asyncMemberValue(script, value);
        }
        // Introduction and other stateful Python wrappers cannot be reconstructed from Java-side
        // state. Keep them as host proxies when injecting them into pooled modules, as they were
        // before context-local request argument conversion was introduced.
        if (value instanceof ValueCoercible && !(value instanceof PooledValueCoercible)) {
            return value;
        }
        return PythonCoercion.coerceToContext(value, script.getContext());
    }

    private static String scriptKey(String pkg, String script) {
        return "script:" + Objects.toString(pkg, PYTHON) + ":" + script;
    }

    private static String valueKey(String expression) {
        return "value:" + expression;
    }

    private static Value loadClass(Context ctx, PythonContextRuntime.PythonClassReference classReference) {
        return PythonContextRuntime.findClass(classReference, ctx);
    }

    private static Value loadScript(Context ctx, String packageName, String scriptName) {
        return PythonContextRuntime.findScript(packageName, scriptName, ctx);
    }

    @Override
    public void onDestroyed(BeanDestroyedEvent<Context> event) {
        synchronized (this) {
            // none is pre-started from now on; one being built is closed by the pool once it is
            prestartStopped = true;
            notifyAll();
        }
        if (PythonContextRuntime.isReuseContext()) {
            return;
        }
        PythonContextRegistry.onNoActiveExecutionsAfterCurrentFrame(event.getBean(), this::closePool);
    }

    /**
     * Complete once every pooled, event-loop and primary context is idle.
     * <p>
     * The pool keeps serving borrows while the application drains: requests that are still in flight
     * may need a context, and the contexts are only closed when the primary context bean is destroyed.
     */
    @Override
    public CompletionStage<?> shutdownGracefully() {
        if (gracefulShutdownStarted.compareAndSet(false, true)) {
            List<Context> contexts;
            synchronized (this) {
                contexts = snapshotIncludingPrimary();
            }
            PythonContextRegistry.onNoActiveExecutions(contexts, () -> gracefulShutdown.complete(null));
        }
        return gracefulShutdown;
    }

    /**
     * Stop handing out contexts and close them once none of them executes Python any more.
     */
    private void closePool() {
        List<Context> contexts;
        synchronized (this) {
            closed = true;
            notifyAll();
            contexts = snapshotIncludingPrimary();
        }
        // the pool closes its event-loop contexts itself: loops that outlive it no longer reach it
        for (Context context : List.copyOf(terminationListeners.keySet())) {
            detachTerminationListener(context);
        }
        PythonContextRegistry.closeWhenIdle(contexts, this::closeContexts);
    }

    private void closeContexts() {
        List<Context> snapshot;
        List<Context> eventLoopSnapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(pooledContexts);
            pooledContexts.removeAll(snapshot);
            pooledQueue.removeAll(snapshot);
            size.set(0);
            eventLoopSnapshot = new ArrayList<>(eventLoopContexts.values());
            eventLoopContexts.clear();
        }
        cache.clear();
        appliedInjections.clear();
        scriptInjections.clear();
        asyncScriptInjections.clear();
        List<Context> contexts = new ArrayList<>(snapshot.size() + eventLoopSnapshot.size());
        contexts.addAll(snapshot);
        contexts.addAll(eventLoopSnapshot);
        // every context is closed; the first failure is reported after the last close
        List<Runnable> closes = new ArrayList<>(contexts.size());
        for (Context context : contexts) {
            closes.add(() -> GraalPyContextFactory.closeContext(context));
        }
        PythonContextRegistry.runEach(closes);
    }
}
