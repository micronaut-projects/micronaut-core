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
package io.micronaut.dev;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.ReloadableBeanIntrospector;
import io.micronaut.core.io.service.MicronautMetaServiceLoaderUtils;
import io.micronaut.core.util.NativeImageUtils;
import io.micronaut.dev.loader.DevClassLoader;
import io.micronaut.dev.loader.GenerationClassLoader;
import io.micronaut.inject.annotation.AnnotationMetadataSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.beans.Introspector;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps what lives as long as the JVM from keeping a retired generation of a {@link DevRuntime}: what a library of the
 * parent tier initializes once and keeps, the threads that took a generation's loader as their context class loader,
 * and what the process-wide caches hold of a retired generation. Reports the generations that stay reachable.
 */
@Internal
final class GenerationMemory {

    // the runtime's logger: what is logged here is logged as the runtime's
    private static final Logger LOG = LoggerFactory.getLogger(DevRuntime.class);
    private static final int LEAK_TOLERANCE = 2;
    /**
     * What Netty initializes once per JVM and keeps: {@code PlatformDependent} keeps the exception that tells why it does
     * not use {@code Unsafe}, whose stack trace holds the classes on the stack of the thread that first used Netty. It reads
     * its system properties, such as {@code io.netty.noUnsafe}, then: in development mode they are those the JVM was
     * launched with, not those an application's {@code main} would set before it runs Micronaut. H2's {@code DbException}
     * preallocates the exceptions it reports an out of memory error with, whose stack traces hold the classes on the stack
     * of the thread that first opened a connection; it loads its messages then, in the locale the JVM was launched with,
     * not one an application's {@code main} would set before it opens a connection. H2's {@code OnExitDatabaseCloser}
     * creates, as it initializes, the shutdown hook that closes the databases opened with {@code DB_CLOSE_ON_EXIT}, the
     * default for a database in a file, and registers it as the first such database opens: a thread never started until
     * the JVM exits, with the context class loader of the thread that opened the database. UCP's
     * {@code UniversalConnectionPoolManagerBase} registers a shutdown hook as it initializes, a thread that is never
     * started until the JVM exits and so has the context class loader of the thread that first used a pool; it is not
     * among the live threads a restart gives the parent tier's loader. It reads {@code oracle.ucp.*} system properties
     * then, such as whether to register the hook at all. Micronaut's {@code PrivateLoomSupport} keeps the exception that
     * tells why it cannot reach the JDK's virtual thread internals, without {@code --add-opens}, whose stack trace holds
     * the classes on the stack of the thread that first checked, such as the generation's declarative clients. Netty's
     * {@code OpenSsl} keeps, the same way, the exception that tells why netty-tcnative is not available, which an HTTP
     * client's SSL support first asks for as the client is created.
     */
    private static final List<String> PARENT_TIER_STATICS = List.of(
        "io.netty.util.internal.PlatformDependent",
        "io.micronaut.http.netty.channel.loom.PrivateLoomSupport",
        "io.netty.handler.ssl.OpenSsl",
        "org.h2.message.DbException",
        "org.h2.engine.OnExitDatabaseCloser",
        "oracle.ucp.admin.UniversalConnectionPoolManagerBase"
    );
    /**
     * What a library of the parent tier initializes once per JVM and keeps only on HotSpot: Truffle's
     * {@code LibGraalObject}, on a JVM with libgraal, registers a shutdown hook as it initializes, as UCP does, which the
     * first polyglot engine asks for. In a native image, such as a native development launcher, Truffle runs without
     * libgraal, and the {@code truffle-runtime} classes a parent tier may hold cannot initialize there: they fail with an
     * {@link InternalError}, since the image keeps only the polyglot internals its own Truffle runtime uses.
     */
    private static final List<String> HOTSPOT_PARENT_TIER_STATICS = List.of(
        "com.oracle.truffle.runtime.hotspot.libgraal.LibGraalObject"
    );
    /**
     * Reactor's schedulers: the shared ones live as long as the JVM and create their threads as work needs them.
     */
    private static final String REACTOR_SCHEDULERS = "reactor.core.scheduler.Schedulers";
    /**
     * Hikari's connection bag keeps, in a thread local of each platform thread that returned a connection to it, the
     * pool's connections, which hold the pool and, through it, the thread local itself: the entry never clears, and a
     * closed pool stays as long as such a thread lives. In development mode the threads outlive the pools: the event
     * loops are retained across restarts, while a change to the data sources closes a pool and creates another. Hikari
     * holds those connections weakly when this property says so, as it does on its own when a loader other than the
     * system class loader defines it.
     */
    private static final String HIKARI_WEAK_REFERENCES = "com.zaxxer.hikari.useWeakReferences";
    private static final String HIKARI_BAG = "com.zaxxer.hikari.util.ConcurrentBag";
    /**
     * Whether there is a {@link Introspector} to flush: {@code java.desktop} may be left out of the runtime.
     */
    private static final boolean JAVA_DESKTOP = ModuleLayer.boot().findModule("java.desktop").isPresent();

    private final DevClassLoader classLoader;
    // at most one check pending: reloads in quick succession start one thread and one collection
    private final AtomicBoolean leakCheckPending = new AtomicBoolean();
    private volatile boolean reactorThreads;

    /**
     * @param classLoader The runtime's reloadable loader
     */
    GenerationMemory(DevClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * Initializes, on the launcher's thread and outside any generation, what a library of the parent tier initializes
     * once per JVM and keeps for good, such as Netty's {@code PlatformDependent}. Initialized by the first generation, it
     * would keep that generation: an exception created then holds, in its stack trace, the classes of the generation's
     * frames, its application class among them, and a thread created then, such as UCP's shutdown hook, holds the
     * generation's loader as its context class loader. They are initialized with the parent tier's loader as the
     * context class loader. The threads of Reactor's schedulers, which live as long as the JVM, are
     * given the parent tier's loader as their context class loader, not the loader of the generation they are created
     * from, and run each task with the current generation's. Hikari holds weakly what its pools keep in the threads that
     * use them, unless the application says otherwise. A library missing from the classpath is skipped.
     */
    void initializeParentTierStatics() {
        ClassLoader parentTier = parentTier();
        useWeakHikariThreadLocals(parentTier);
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        // a thread a library creates as it initializes, such as UCP's shutdown hook, takes the parent tier's loader
        thread.setContextClassLoader(parentTier);
        try {
            for (String name : parentTierStatics(NativeImageUtils.inImageRuntimeCode())) {
                try {
                    Class.forName(name, true, parentTier);
                } catch (ClassNotFoundException | LinkageError | InternalError e) {
                    // not there, or not initializable outside the application: the generation that uses it initializes it
                    LOG.trace("Not initialized ahead of the first generation: {}", name, e);
                }
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
        try {
            // the helper links to the Reactor of the launcher's own loader: used only when that is the parent tier's
            Class<?> schedulers = Class.forName(REACTOR_SCHEDULERS, false, parentTier);
            if (schedulers == Class.forName(REACTOR_SCHEDULERS, false, DevRuntime.class.getClassLoader())) {
                ReactorThreads.use(classLoader, parentTier);
                reactorThreads = true;
            }
        } catch (ClassNotFoundException | LinkageError e) {
            LOG.trace("The threads of Reactor's schedulers keep the context class loader of the thread that creates them", e);
        }
    }

    /**
     * The classes of the parent tier to initialize ahead of the first generation, without those that only HotSpot can
     * initialize when the runtime is a native image.
     *
     * @param inImage Whether the runtime is a native image
     * @return The classes of the parent tier to initialize ahead of the first generation
     */
    static List<String> parentTierStatics(boolean inImage) {
        if (inImage) {
            return PARENT_TIER_STATICS;
        }
        List<String> statics = new ArrayList<>(PARENT_TIER_STATICS);
        statics.addAll(HOTSPOT_PARENT_TIER_STATICS);
        return statics;
    }

    private static void useWeakHikariThreadLocals(ClassLoader parentTier) {
        if (System.getProperty(HIKARI_WEAK_REFERENCES) != null) {
            // the application's own choice
            return;
        }
        try {
            Class.forName(HIKARI_BAG, false, parentTier);
        } catch (ClassNotFoundException | LinkageError e) {
            return;
        }
        // read as each pool is created: the first generation's pools hold their connections weakly too
        System.setProperty(HIKARI_WEAK_REFERENCES, "true");
    }

    /**
     * Releases the threads of Reactor's shared schedulers, when {@link #initializeParentTierStatics()} gave them the
     * parent tier's loader: they end with the schedulers, and the schedule hook keeps the runtime's loader no longer.
     */
    void releaseReactorThreads() {
        if (reactorThreads) {
            ReactorThreads.release(classLoader);
        }
    }

    /**
     * Gives the live threads whose context class loader is a retired generation, such as the housekeeper a retained
     * connection pool started in the generation that created it, the parent tier's loader: see {@link GenerationThreads}.
     * The threads of the runtime itself are left as they are.
     *
     * @param current The thread restarting the application
     * @param applicationThread The thread running the application's main, if any
     */
    void releaseThreads(Thread current, @Nullable Thread applicationThread) {
        List<String> released = GenerationThreads.release(classLoader.liveRetiredGenerations(), parentTier(), Arrays.asList(current, applicationThread));
        if (!released.isEmpty() && LOG.isDebugEnabled()) {
            LOG.debug("Gave {} thread(s) the parent tier's loader as their context class loader, in place of a retired generation: {}", released.size(), released);
        }
    }

    private ClassLoader parentTier() {
        return classLoader.getParent() != null ? classLoader.getParent() : DevRuntime.class.getClassLoader();
    }

    /**
     * Forgets what the process-wide caches hold of a retired generation: the introspections the shared introspector
     * indexed for its loader, held softly so that they would keep it until the memory runs short, its service entries,
     * and what the JDK's {@code java.beans} caches hold softly of the classes read through its {@code Introspector}.
     *
     * @param retired The retired generation
     */
    static void forgetRetired(GenerationClassLoader retired) {
        MicronautMetaServiceLoaderUtils.invalidate();
        ReloadableBeanIntrospector.invalidateShared(retired);
        // what a stopping context cached again after the swap goes too
        AnnotationMetadataSupport.retireClassLoader(retired);
        flushBeanInfos();
    }

    /**
     * Flushes the caches of {@link Introspector}, which cannot be flushed for one class loader. A flush empties the bean
     * infos of the calling thread's group only, so it runs on a thread of each group: a template rendered on a virtual
     * thread, say, reads its model in the group of the virtual threads.
     */
    @SuppressWarnings("java:S3014") // the JDK keys this cache by thread group, so an executor cannot reach it
    private static void flushBeanInfos() {
        if (NativeImageUtils.inImageRuntimeCode() || !JAVA_DESKTOP) {
            // a native image never unloads a class it defined at runtime
            return;
        }
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        ThreadGroup[] groups = new ThreadGroup[root.activeGroupCount()];
        int count = root.enumerate(groups);
        // enumerating a group leaves the group itself out
        groups = Arrays.copyOf(groups, count + 1);
        groups[count] = root;
        try {
            for (ThreadGroup group : groups) {
                Thread.ofPlatform().group(group).daemon().name("micronaut-dev-bean-info-flush").start(Introspector::flushCaches).join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Warns, a moment after a reload, of the retired generations older than the tolerance that are still reachable.
     */
    void detectLeaks() {
        if (NativeImageUtils.inImageRuntimeCode()) {
            // a native image never unloads a class it defined at runtime: every retired generation stays, as the budget expects
            return;
        }
        if (oldRetiredGenerations().isEmpty() || !leakCheckPending.compareAndSet(false, true)) {
            // nothing older than the tolerance is reachable even before a collection, or a check pending covers this reload
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(2000);
                // only a collection tells a retired generation the collector has yet to reach from one the application keeps;
                // it runs on this thread, a moment after the reload, and only while an old generation is still reachable
                System.gc(); // NOSONAR leak detection: a retired generation's loader is unreachable only once it is collected
                List<Integer> old = oldRetiredGenerations();
                if (!old.isEmpty()) {
                    LOG.warn("{} retired generation(s) {} are still reachable after the reload: a static cache or a thread of the application keeps old classes alive", old.size(), old);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                leakCheckPending.set(false);
            }
        }, "micronaut-dev-leak-detector");
        thread.setDaemon(true);
        thread.start();
    }

    private List<Integer> oldRetiredGenerations() {
        return olderThanTolerance(classLoader.liveRetiredGenerations().stream().map(GenerationClassLoader::generation).toList(), classLoader.generation());
    }

    /**
     * The retired generations that a reload should have released: those older than the tolerance.
     *
     * @param retired The generations of the retired loaders still reachable
     * @param current The current generation
     * @return The retired generations older than the tolerance
     */
    static List<Integer> olderThanTolerance(List<Integer> retired, int current) {
        return retired.stream().filter(generation -> generation < current - LEAK_TOLERANCE).toList();
    }
}
