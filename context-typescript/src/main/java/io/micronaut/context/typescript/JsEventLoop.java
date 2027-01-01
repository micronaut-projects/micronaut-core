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
package io.micronaut.context.typescript;

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One JavaScript context and the single thread that runs it.
 *
 * <p>GraalJS refuses a context to two threads at once, so a context belongs to one event loop for its whole life:
 * the executor given to {@link #create} must run every task on the same thread, as a Netty {@code EventLoop} does.
 * The engine supplies promises and drains their jobs whenever a call from Java returns. Everything else an event
 * loop offers is installed here on top of the executor: timers, {@code setImmediate} and {@code queueMicrotask}, the
 * web APIs that the scripts of {@link JsScript} define, and
 * the conversion between promises and {@link CompletionStage}s, which hops back to the loop when a stage completes
 * on another thread.</p>
 *
 * <p>A worker context is the exception to the single thread. It is everything an event loop is, on the threads of an
 * executor: one of them is in it at a time, for a call that may block, and the next call may be made by another. What
 * says which thread runs a context is therefore not the thread it was created on but the one that has entered it,
 * which for an event loop is the same thread for its whole life.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public final class JsEventLoop implements AutoCloseable {

    // the prefix of the member an @EveryLoop method is kept as, which the run time calls on every loop
    static final String EVERY_LOOP_PREFIX = "__micronautEveryLoop$";
    static final int ISOLATED = -1;
    // Has the engine tell of a promise that is rejected and that nothing handles, see JsScript.UNHANDLED_REJECTIONS.
    // The contexts of an engine have the same options, so that they share the code it compiles
    static final String UNHANDLED_REJECTIONS = "js.unhandled-rejections";
    static final String HANDLER = "handler";
    // the one name an object has no property of once it is assigned: the assignment gives it another prototype
    private static final String PROTOTYPE_PROPERTY = "__proto__";

    // The loop a thread runs, for the life of the thread, or the worker it is in. It is no scoped value: a scoped
    // value is bound for the calls beneath a frame, and a thread of the server calls a bean with no frame of the run
    // time beneath the call. What the bean asks is which loop its own thread is, and only the thread can say.
    private static final ThreadLocal<@Nullable JsEventLoop> CURRENT = new ThreadLocal<>();
    private static final Logger LOG = LoggerFactory.getLogger(JsEventLoop.class);
    // A blocking call of Java gets a virtual thread of its own
    private static final Executor VIRTUAL_THREADS = Thread::startVirtualThread;
    private static final ClassValue<Boolean> PUBLISHER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return Publishers.isConvertibleToPublisher(type);
        }
    };
    // A publisher of one item at most, such as a Mono: awaited like a stage. One of many items is only iterated,
    // because a promise resolved with an awaitable takes its value, and a stream returned from an async function
    // would silently become its first item
    private static final ClassValue<Boolean> SINGLE_PUBLISHER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return Publishers.isConvertibleToPublisher(type) && (Publishers.isSingle(type) || Publishers.isCompletable(type));
        }
    };
    private static final HostAccess DEFAULT_HOST_ACCESS = hostAccess(List.of());

    private final ScheduledExecutorService executor;
    private final JsLoopMailbox mailbox;
    // the thread of the loop, or the one that is in the worker, for whoever asks from outside what it does
    private volatile @Nullable Thread thread; // NOSONAR a thread, replaced whole: the volatile write publishes it
    // what the tasks that have ended left behind to run after them, see afterTask. Used on the loop's thread alone
    private final ArrayDeque<Runnable> afterTask = new ArrayDeque<>();
    // the beans whose object this loop is to create, in the order they were created, until it has come to them. Used
    // on the loop's thread alone
    private final ArrayDeque<JsBean> toCreate = new ArrayDeque<>();
    // What the loop has begun and not finished: the calls of Java that wait for what JavaScript returned to settle,
    // and what JavaScript awaits of Java. Written on the loop's thread alone, and read by whoever reports it.
    private final AtomicInteger unfinished = new AtomicInteger();
    // who waits for the loop to have nothing unfinished, told on the loop's thread
    private final List<Runnable> idleWaiters = new ArrayList<>();
    private final JsModuleFileSystem modules;
    private final Context context;
    private final Engine engine;
    private final HostAccess hostAccess;
    // the contexts created beside the one of the application, closed with the loop
    private final List<Context> ownedContexts = new ArrayList<>();
    private JsFunctions.@Nullable Handover handover;
    // what the loop is called where a thread is told that it is not the one: by its thread, or as the worker it is
    private final String name;
    private final int index;
    private final Executor blockingExecutor;
    private final @Nullable Runnable onClose;
    private final AtomicBoolean closed = new AtomicBoolean();
    // completed once the loop has closed, by whichever close or cancel did it: a close task that the executor had
    // queued when another shut it down never runs, and its caller is done all the same
    private final CompletableFuture<@Nullable Void> finished = new CompletableFuture<>();
    // Bean instances owned by an isolated context (e.g. a Vitest file run), released when the isolated loop closes
    private final @Nullable IdentityHashMap<JsBean, Value> isolatedBeans;
    private final Value promiseFactory;
    private final Value followedLater;
    // What JavaScript is given for what the stages and publishers it was handed give, for as long as it holds them
    private final Map<Object, Function<Object, Object>> viewedResults = new WeakHashMap<>();
    private final Value asyncIterator;
    private final Value asyncIterable;
    private final Value objectOf;
    private final Value prototypeOf;
    private final Value instanceOf;
    private final Value propertyDefinition;
    private final Value arrayFactory;
    private final Value undefined;
    private final Value objectFactory;
    private final Value mapFactory;
    private final Value bigIntFactory;
    private final Value setFactory;
    private final JsLoopInterop interop;
    private final AtomicReference<@Nullable JsEventLoopGroup> group = new AtomicReference<>();
    private final JsTimers timers;
    private final JsWaitingCalls waitingCalls = new JsWaitingCalls(this);
    // what is told of a failure nothing awaits, until the application says what is
    private volatile Consumer<Throwable> uncaughtErrorHandler = // NOSONAR a function, replaced whole: the volatile write publishes it
        error -> LOG.error("A timer, an immediate callback or another task of JavaScript failed, and nothing awaited it", error);
    // evaluates a script in the scope of a module of this context, where the modules can be patched
    private final @Nullable Value modulePatcher;

    private JsEventLoop(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, Executor blockingExecutor, @Nullable String name, @Nullable Runnable onClose) {
        this.executor = executor;
        this.mailbox = new JsLoopMailbox(executor);
        this.modules = modules;
        this.index = index;
        this.blockingExecutor = blockingExecutor;
        this.onClose = onClose;
        this.isolatedBeans = index == ISOLATED ? new IdentityHashMap<>() : null;
        this.name = name != null ? name : "its event loop thread [" + Thread.currentThread().getName() + "]";
        this.engine = engine;
        this.hostAccess = hostAccess;
        this.timers = new JsTimers(this, executor);
        this.interop = new JsLoopInterop(this);
        Context.Builder builder = Context.newBuilder("js")
            .engine(engine)
            .allowIO(IOAccess.newBuilder().fileSystem(modules).build())
            .allowHostAccess(hostAccess)
            // every class by default, or those the build listed: what the configuration says, see JsAccess
            .allowHostClassLookup(modules.access()::allowsHostClass)
            .option("js.esm-eval-returns-exports", "true")
            .option(UNHANDLED_REJECTIONS, HANDLER);
        ClassLoader application = modules.classLoader();
        if (application != null) {
            // a Java type a module names is one of the application, whichever thread the loop was created on
            builder.hostClassLoader(application);
        }
        this.context = builder.build();
        try {
            // one script for all of them, which every context of the engine shares
            Value values = context.eval(JsScript.VALUES.source());
            this.promiseFactory = values.getMember("promise");
            this.followedLater = values.getMember("followedLater");
            this.asyncIterator = values.getMember("asyncIterator");
            this.asyncIterable = values.getMember("asyncIterable");
            this.objectOf = values.getMember("objectOf");
            this.prototypeOf = values.getMember("prototypeOf");
            this.instanceOf = values.getMember("instanceOf");
            this.propertyDefinition = values.getMember("define");
            this.arrayFactory = values.getMember("array");
            this.undefined = values.getMember("undefined").execute();
            this.objectFactory = values.getMember("object");
            this.mapFactory = values.getMember("map");
            this.bigIntFactory = values.getMember("bigInt");
            this.setFactory = values.getMember("set");
            JsPlatformInstaller.interoperate(this);
            CURRENT.set(this);
            this.thread = Thread.currentThread();
            this.modulePatcher = JsPlatformInstaller.installPlatform(this, context, timers, modules);
        } catch (RuntimeException | Error e) {
            // a loop that could not be created holds no context, and is not the loop of the thread
            if (CURRENT.get() == this) {
                CURRENT.remove();
            }
            context.close(true);
            throw e;
        }
    }

    /**
     * Creates a second context that this loop owns, beside the one that holds the application. It shares the engine,
     * so code that both run is compiled once, and it has the timers and the web APIs of the loop, so what runs in it
     * can wait for a promise. It has nothing of the application: none of its modules and none of its objects. It
     * suits code that is kept apart from the beans, such as the components a page is rendered from.
     *
     * <p>Its access to Java objects is the one the application's context has: GraalVM takes one host access for all
     * contexts of an engine. Code that must be kept from Java objects altogether needs an engine of its own.</p>
     *
     * <p>The context is used on the loop's thread and closed with the loop. To be called on the loop's thread.</p>
     *
     * @param configure Sets what else the context may do, such as looking up Java classes. The engine and the host
     *     access are set, and that a module evaluates to its exports.
     * @return The context
     */
    public Context newContext(Consumer<Context.Builder> configure) {
        requireEventLoop();
        Context.Builder builder = Context.newBuilder("js")
            .engine(engine)
            .allowHostAccess(hostAccess)
            .option("js.esm-eval-returns-exports", "true")
            .option(UNHANDLED_REJECTIONS, HANDLER);
        configure.accept(builder);
        Context created = builder.build();
        JsPlatformInstaller.installPlatform(this, created, timers, modules);
        ownedContexts.add(created);
        return created;
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @return The host access, to create every event loop of the engine with
     */
    public static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings) {
        return JsHostAccess.hostAccess(mappings);
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @param functions The functional interfaces that a function is handed to, beside those of the JDK
     * @return The host access, to create every event loop of the engine with
     */
    public static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings, Collection<? extends JsFunctionTypes> functions) {
        return JsHostAccess.hostAccess(mappings, functions);
    }

    static byte[] toBytes(Value array) {
        return JsHostAccess.toBytes(array);
    }

    /**
     * The bytes of Java as a script is given them: a buffer over the array, which GraalJS takes as the store of an
     * ArrayBuffer, so that the script copies them into a buffer of its own in one piece. An array of Java is an array
     * to JavaScript, which reads it an element, and a call out of the context, at a time.
     *
     * @param bytes The bytes, which the script may change
     * @return The buffer over them
     */
    static ByteBuffer toJsBytes(byte[] bytes) {
        return ByteBuffer.wrap(bytes);
    }

    // The publisher of an object that for await can iterate, or null for any other value
    static @Nullable Publisher<?> publisher(Value value) {
        return JsHostAccess.publisher(value);
    }

    // An object of JavaScript itself: not a Java object passing through, a function or an array. The TypeScript
    // compiler checked that it has the shape of the type it is handed to.
    static boolean isObject(Value value) {
        return JsHostAccess.isObject(value);
    }

    /**
     * Creates a context on the thread of an executor.
     *
     * @param engine The engine, shared by the event loops of an application so that they share compiled code
     * @param executor A scheduler that runs every task on one thread
     * @param modules The modules the context can import
     * @return The event loop
     */
    public static JsEventLoop create(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules) {
        return create(engine, executor, modules, DEFAULT_HOST_ACCESS);
    }

    /**
     * Creates a context on the thread of an executor.
     *
     * @param engine The engine, shared by the event loops of an application so that they share compiled code
     * @param executor A scheduler that runs every task on one thread
     * @param modules The modules the context can import
     * @param hostAccess What JavaScript may reach of Java and how its values convert, from {@link #hostAccess}. The
     *     contexts of an engine have to be given the same instance: the engine refuses a context configured differently.
     * @return The event loop
     */
    public static JsEventLoop create(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess) {
        return await(start(engine, executor, modules, hostAccess, 0, VIRTUAL_THREADS));
    }

    // Starts the creation of a context on the thread of an executor, so that the loops of a group are created together
    static CompletableFuture<JsEventLoop> start(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor) {
        return start(engine, executor, modules, hostAccess, index, blockingExecutor, null, null);
    }

    static CompletableFuture<JsEventLoop> start(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor, @Nullable String name, @Nullable Runnable onClose) {
        Executor blocking = blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS;
        return CompletableFuture.supplyAsync(() -> new JsEventLoop(engine, executor, modules, hostAccess, index, blocking, name, onClose), executor);
    }

    /**
     * Creates a worker: a context that has no thread of its own, which the threads of an executor enter one at a
     * time. To be called by a thread that has entered the executor of the worker. That thread is in the worker when
     * this returns.
     *
     * @param engine The engine
     * @param executor What the worker runs on
     * @param modules The modules the context can import
     * @param hostAccess What JavaScript may reach of Java, as the event loops of the engine have it
     * @param index The number of the worker, which follows those of the event loops
     * @param blockingExecutor Runs the blocking calls of Java, or {@code null} to give each a virtual thread
     * @param name What the worker is called
     * @return The worker
     */
    static JsEventLoop worker(Engine engine, JsWorkerExecutor executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor, String name) {
        return new JsEventLoop(engine, executor, modules, hostAccess, index, blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS, name, null);
    }

    boolean isIsolated() {
        return index == ISOLATED;
    }

    @Nullable Value isolatedBean(JsBean bean) {
        return isolatedBeans == null ? null : isolatedBeans.get(bean);
    }

    void holdIsolatedBean(JsBean bean, @Nullable Value object) {
        if (isolatedBeans == null) {
            return;
        }
        if (object == null) {
            isolatedBeans.remove(bean);
        } else {
            isolatedBeans.put(bean, object);
        }
    }

    /**
     * Says that the calling thread is in a worker. It can be the thread of an event loop of another application, or in
     * a worker of one, which {@link #left(JsEventLoop, JsEventLoop)} is told.
     *
     * @param worker The worker, or {@code null} where the thread is about to create it
     */
    static void entered(@Nullable JsEventLoop worker) {
        if (worker == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(worker);
            worker.thread = Thread.currentThread();
        }
    }

    /**
     * Says that the calling thread has left a worker.
     *
     * @param worker The worker that no thread is in any more, or {@code null} if the thread entered it more than once
     *     and is still in it, or if it was not created
     * @param caller What the thread was in before, or {@code null} for nothing
     */
    static void left(@Nullable JsEventLoop worker, @Nullable JsEventLoop caller) {
        if (worker != null) {
            worker.thread = null;
        }
        if (caller == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(caller);
        }
    }

    /**
     * @return Whether the thread of this loop waits for something, a lock or a value: it runs nothing meanwhile,
     *     unless it waits for a task. A worker that no thread is in waits for one.
     */
    boolean isStopped() {
        Thread runs = thread;
        return runs == null || switch (runs.getState()) {
            case BLOCKED, WAITING, TIMED_WAITING -> true;
            default -> false;
        };
    }

    /**
     * Has the loop create its object of a bean once it has done what it is doing. To be called on the loop's thread.
     *
     * @param bean The bean
     */
    void createLater(JsBean bean) {
        toCreate.add(bean);
        execute(() -> {
            JsBean next = toCreate.poll();
            if (next != null) {
                JsBeanLifecycle.createNow(next, this);
            }
        });
    }

    /**
     * Creates the objects of the beans that were created and whose object the loop has not come to yet, in the order of
     * the beans. To be called on the loop's thread.
     */
    void createThoseWaiting() {
        JsBean next;
        while ((next = toCreate.poll()) != null) {
            JsBeanLifecycle.createNow(next, this);
        }
    }

    /**
     * Creates the objects of the beans that were created before one that is called now, so that the objects are
     * created in the order of the beans. To be called on the loop's thread.
     *
     * @param called The bean that is called, whose object the caller creates
     */
    void createThoseBefore(JsBean called) {
        if (toCreate.contains(called)) {
            JsBean next;
            while ((next = toCreate.poll()) != null && next != called) {
                JsBeanLifecycle.createNow(next, this);
            }
        }
    }

    /**
     * @return What the threads of an executor enter this context through, or {@code null} for an event loop, which
     *     is one thread
     */
    @Nullable JsWorkerExecutor worker() {
        return executor instanceof JsWorkerExecutor entered ? entered : null;
    }

    // Whether an executor runs this loop
    boolean isRunBy(Executor other) {
        return executor == other;
    }

    /**
     * Stops what runs in the contexts and closes them, from a thread that is not in them.
     */
    @Internal
    public void cancel() {
        try {
            ownedContexts.forEach(owned -> owned.close(true));
            context.close(true);
        } finally {
            finishClose();
        }
    }

    private void finishClose() {
        if (closed.compareAndSet(false, true)) {
            try {
                if (onClose != null) {
                    onClose.run();
                }
            } finally {
                finished.complete(null);
            }
        }
    }

    static JsEventLoop await(CompletableFuture<JsEventLoop> created) {
        try {
            return created.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while creating a JavaScript context", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("Cannot create a JavaScript context: " + cause.getMessage(), cause);
        }
    }

    /**
     * @return The event loop the calling thread runs, or {@code null} when the thread is not an event loop
     */
    public static @Nullable JsEventLoop current() {
        return CURRENT.get();
    }

    /**
     * @return Whether the calling thread is the one that runs this loop's context: the thread of an event loop, or
     *     the thread that has entered a worker
     */
    public boolean inEventLoop() {
        return CURRENT.get() == this;
    }

    /**
     * @return Whether the calling thread is that of the loop, also where it is in a worker of another application now
     */
    boolean isHeldByCallingThread() {
        return thread == Thread.currentThread();
    }

    /**
     * @return The position of this loop in its group, or zero for a loop created on its own
     */
    public int index() {
        return index;
    }

    /**
     * @return The context. It is only to be used on the loop's thread.
     */
    public Context context() {
        return context;
    }

    /**
     * Runs a task on the loop's thread.
     *
     * @param task The task
     */
    public void execute(Runnable task) {
        // what is handed over runs with the propagated context of whoever hands it over, as the call would have if
        // it ran there: PropagatedContext.get() in a handler finds what a filter of the request added. A call on
        // the loop's thread hands over what runs later, when the thread has left the context of the call
        resume(JsPropagation.current(), task);
    }

    /**
     * Runs on the loop's thread what a call of JavaScript waits for: what settles a promise, or a callback. It runs
     * with the propagated context the call had when it began to wait, and not with that of the thread that hands the
     * task over, which is a thread of Java or the loop in the middle of another call. What continues after an
     * {@code await} runs inside the task, see {@link JsPropagation}.
     *
     * @param context The context of the call, or {@code null} where it had none
     * @param task The task
     */
    void resume(@Nullable PropagatedContext context, Runnable task) {
        Runnable carried = JsPropagation.carry(context, task);
        dispatch(() -> guarded(carried, context));
    }

    // As queue(Runnable), for what a loop that has closed has no use for
    void queueUnlessClosed(Runnable task) {
        try {
            queue(task);
        } catch (RejectedExecutionException e) {
            // nothing runs any more
        }
    }

    // Queues a task behind what the loop is doing, a wait included: the watch of blocked loops asks with it whether
    // the loop has come back
    void queue(Runnable task) {
        executor.execute(task);
    }

    /**
     * Runs something once the task the loop runs has ended, and before the callback of any timer or immediate: a task of
     * its own does, or that of the callback where it comes first. It runs with the propagated context of the caller. To
     * be called on the loop's thread.
     *
     * @param left What the task leaves behind
     */
    void afterTask(Runnable left) {
        afterTask.add(JsPropagation.carry(JsPropagation.current(), left));
        try {
            queue(this::runAfterTask);
        } catch (RejectedExecutionException e) {
            // the loop runs nothing behind this task
            runAfterTask();
        }
    }

    /**
     * Runs what the tasks before this one left behind, where nothing has yet. To be called on the loop's thread, as a
     * task begins.
     */
    void runAfterTask() {
        // what one of them leaves behind in turn is for after this task
        for (int waiting = afterTask.size(); waiting > 0; waiting--) {
            guarded(afterTask.remove());
        }
    }

    // Hands a task to the loop's thread, or to the loop as it waits where another thread hands it over
    private void dispatch(Runnable task) {
        if (CURRENT.get() == this) {
            executor.execute(task);
        } else {
            mailbox.hand(task);
        }
    }

    /**
     * Hands a call to another loop and waits for what it gives. An event loop that waits runs, as it waits, what other
     * threads hand it, so that two loops that need each other to answer do not wait for ever: an object of one loop
     * is read on its loop by the call the other loop carried there. Any other thread just waits.
     *
     * <p>The wait of an event loop ends when its thread is interrupted, with an {@link IllegalStateException}: the
     * call goes on where it was carried to.</p>
     *
     * @param target The loops that the call is handed to, or {@code null} for one that is in no group
     * @param handOver Hands the call over, and gives what it will give. The loop waits by the time it is called: a
     *     call handed over before that could need this loop, and find it neither waiting nor free.
     * @param <T> The type of the value
     * @return The value
     */
    static <T extends @Nullable Object> T waitFor(@Nullable JsEventLoopGroup target, Supplier<CompletableFuture<T>> handOver) {
        JsEventLoop current = CURRENT.get();
        if (current == null) {
            return handOver.get().join();
        }
        JsEventLoopGroup waiting = current.group();
        if (waiting == null || waiting == target) {
            return current.mailbox.waitFor(handOver);
        }
        // the other application may call this one, and has to know that it cannot wait for what this loop does later
        WaitingLoop marked = new WaitingLoop(waiting);
        try {
            return current.mailbox.waitFor(() -> PropagatedContext.getOrEmpty().plus(marked).propagate(handOver));
        } finally {
            marked.over = true;
        }
    }

    /**
     * Tells whoever waits for a task that a loop took and did not run that it will not run: a computation whose
     * value is waited for fails with the reason. Any other task has nobody waiting.
     *
     * @param task The task
     * @param reason Why it does not run
     */
    static void refuse(Runnable task, String reason) {
        if (task instanceof Submitted<?> submitted) {
            submitted.refuse(reason);
        }
    }

    /**
     * Computes a value on the loop's thread.
     *
     * @param task The computation
     * @param <T> The type of the value
     * @return The value, completed on the loop's thread
     */
    public <T extends @Nullable Object> CompletableFuture<T> submit(Supplier<T> task) {
        PropagatedContext context = JsPropagation.current();
        Submitted<T> submitted = new Submitted<>(this, context, context == null ? task : context.wrap(task), new CompletableFuture<>());
        JsEventLoop current = CURRENT.get();
        if (current != this && isHeldByCallingThread()) {
            // the thread went on from this loop to a worker of another application, which calls back: nobody else can
            // run it, and the loop does nothing until the thread returns
            CURRENT.set(this);
            try {
                submitted.run();
            } finally {
                left(null, current);
            }
        } else {
            dispatch(submitted);
        }
        return submitted.result();
    }

    /**
     * Gives a module that this context has evaluated what its methods and functions do now, see
     * {@link JsModulePatch}. To be called on the loop's thread.
     *
     * @param path The absolute path of the module
     * @param script The script that patches it, which is evaluated in the scope of the module
     * @return Whether the context had evaluated the module. One that has not reads it as it is now when it does.
     * @throws IllegalStateException If the modules of the context cannot be patched
     */
    boolean patchModule(String path, String script) {
        requireEventLoop();
        Value patcher = modulePatcher;
        if (patcher == null) {
            throw new IllegalStateException("The modules of this context do not hand over their scope, so they cannot be patched");
        }
        return patcher.execute(path, script).asBoolean();
    }

    /**
     * Imports a module. To be called on the loop's thread.
     *
     * @param path The absolute path of the module in the {@link JsModuleFileSystem}
     * @return The namespace of the module: its exports as members
     */
    public Value importModule(String path) {
        requireEventLoop();
        return context.eval(modules.importSource(path)).getMember("default");
    }

    /**
     * @return The value {@code undefined} of JavaScript
     */
    Value undefined() {
        return undefined;
    }

    /**
     * @return A new, empty array of JavaScript. To be called on the loop's thread.
     */
    public Value newArray() {
        return arrayFactory.execute();
    }

    /**
     * @return A new object of JavaScript without properties. To be called on the loop's thread.
     */
    public Value newObject() {
        return objectFactory.execute();
    }

    /**
     * Gives an object of JavaScript a property of any name, as {@code JSON.parse} does. To be called on the loop's
     * thread.
     *
     * @param object The object
     * @param name The name
     * @param value The value
     */
    void define(Value object, String name, @Nullable Object value) {
        if (PROTOTYPE_PROPERTY.equals(name)) {
            propertyDefinition.executeVoid(object, name, value);
        } else {
            object.putMember(name, value);
        }
    }

    /**
     * @return A new, empty {@code Map} of JavaScript. To be called on the loop's thread.
     */
    public Value newMap() {
        return mapFactory.execute();
    }

    /**
     * @param number A number
     * @return The {@code bigint} of JavaScript. To be called on the loop's thread.
     */
    Value newBigInt(BigInteger number) {
        return bigIntFactory.execute(number.toString());
    }

    /**
     * @return A new, empty {@code Set} of JavaScript. To be called on the loop's thread.
     */
    public Value newSet() {
        return setFactory.execute();
    }

    /**
     * Finds a class a module exports. To be called on the loop's thread.
     *
     * @param path The absolute path of the module
     * @param name The name the class is exported with
     * @return The class, which is looked up once for the loop
     */
    public Value exported(String path, String name) {
        return interop.exported(path, name);
    }

    /**
     * The function of a data class that makes its Java copy, on this loop. To be called on the loop's thread.
     *
     * @param copy How a data class is copied to Java by JavaScript
     * @return Its function on this loop, evaluated once
     */
    Value dataCopy(JsDataCopy copy) {
        return interop.dataCopy(copy);
    }

    /**
     * What the functions of data classes share on this loop. To be called on the loop's thread.
     *
     * @return The function {@link JsScript#DATA_COPIES} is, evaluated once
     */
    Value dataCopyParts() {
        return interop.dataCopyParts();
    }

    /**
     * Evaluates a function of JavaScript on this loop. To be called on the loop's thread.
     *
     * @param source A function of JavaScript, as one source that every loop evaluates
     * @return It evaluated on this loop
     */
    Value eval(Source source) {
        return context.eval(source);
    }

    /**
     * @param value A value of this loop. To be called on the loop's thread.
     * @param path The absolute path of a module
     * @param name The name a class is exported with
     * @return Whether the value is an object of that class, or of a class that extends it
     */
    public boolean isInstance(Value value, String path, String name) {
        return instanceOf.execute(value, exported(path, name)).asBoolean();
    }

    boolean isAsyncIterable(Value value) {
        return asyncIterable.execute(value).asBoolean();
    }

    Value objectOf(Value prototype) {
        return objectOf.execute(prototype);
    }

    Value prototypeOf(Value object) {
        return prototypeOf.execute(object);
    }

    Value classMappings() {
        return interop.classMappings();
    }

    /**
     * Exposes a Java result that arrives later to JavaScript, where it can be awaited.
     *
     * @param stage The stage. It may complete on any thread.
     * @return A promise that settles on the loop's thread when the stage completes
     */
    public Value toPromise(CompletionStage<?> stage) {
        return toPromise(stage, null);
    }

    // With how the value is copied where the promise is declared to be of a collection of JavaScript, or null
    Value toPromise(CompletionStage<?> stage, @Nullable String plan) {
        return toPromise(stage, plan, null);
    }

    // With what JavaScript is given for the value, or null where that is the value
    Value toPromise(CompletionStage<?> stage, @Nullable String plan, @Nullable Function<Object, Object> viewed) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            stage.whenComplete((value, failure) -> resumeUnlessClosed(carried, () -> finishing(() -> {
                if (failure == null) {
                    settle(resolve, reject, viewed == null || value == null ? value : viewed.apply(value), plan);
                } else {
                    // The Java exception itself, as a call that fails without a stage in between throws it
                    reject.executeVoid(JsConversions.toJs(this, unwrap(failure)));
                }
            })));
            // once the stage has taken the callback, which runs in a task after this one: a stage that throws
            // instead rejects the promise, and leaves nothing unfinished
            began();
            return null;
        });
    }

    // Settles a promise with what Java gave. What cannot be handed to this loop, such as an object of a class of
    // TypeScript that another loop created, rejects the promise: left to throw, it would leave whoever awaits it
    // waiting for ever.
    void settle(Value resolve, Value reject, @Nullable Object value) {
        settle(resolve, reject, value, null);
    }

    private void settle(Value resolve, Value reject, @Nullable Object value, @Nullable String plan) {
        Object given;
        try {
            given = JsConversions.resultToJs(this, value, plan);
        } catch (RuntimeException e) {
            reject.executeVoid(JsConversions.toJs(this, e));
            return;
        }
        resolve.executeVoid(given);
    }

    /**
     * Exposes the first item of a publisher to JavaScript, where it can be awaited. One item is requested and the
     * subscription is cancelled when it arrives. A publisher that completes without an item gives {@code null}.
     *
     * @param publisher The publisher. It may signal on any thread.
     * @return A promise that settles on the loop's thread
     */
    public Value toPromise(Publisher<?> publisher) {
        return toPromise(publisher, null);
    }

    private Value toPromise(Publisher<?> publisher, @Nullable Function<Object, Object> viewed) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            new JsFirstItemSubscriber(this, carried, viewed, arguments[0], arguments[1]).subscribeTo(publisher);
            return null;
        });
    }

    /**
     * Calls Java off the loop and exposes what it returns to JavaScript, where it can be awaited.
     *
     * @param call The call. It runs on a thread that may block, a virtual thread unless the group was given another
     *     executor, and so it must not touch a JavaScript object.
     * @return A promise that settles on the loop's thread
     */
    public Value blocking(Callable<?> call) {
        requireEventLoop();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            blocking(call, (result, failure) -> {
                if (failure == null) {
                    settle(resolve, reject, result);
                } else {
                    reject.executeVoid(JsConversions.toJs(this, failure));
                }
            });
            return null;
        });
    }

    /**
     * Calls Java off the loop, and has the loop go on with what the call returned or threw. The loop has begun
     * something until it has. To be called on the loop's thread.
     *
     * @param call The call, which runs on a thread that may block with the propagated context of the call that makes
     *     it, as what follows it does
     * @param then What the loop does with the result, or with the failure, on the loop's thread
     * @param <T> The type of the result
     * @throws RejectedExecutionException If the executor of blocking calls takes no more
     */
    <T> void blocking(Callable<T> call, BiConsumer<@Nullable T, @Nullable Throwable> then) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        Callable<T> carriedCall = JsPropagation.carry(carried, call);
        blockingExecutor.execute(() -> {
            T result;
            try {
                result = carriedCall.call();
            } catch (Throwable e) {
                Throwable failure = unwrap(e);
                resumeUnlessClosed(carried, () -> finishing(() -> then.accept(null, failure)));
                return;
            }
            resumeUnlessClosed(carried, () -> finishing(() -> then.accept(result, null)));
        });
        began();
    }

    // As resume, from a thread that tells the loop of something it began: a loop that has closed is told nothing
    private void resumeUnlessClosed(@Nullable PropagatedContext context, Runnable task) {
        try {
            resume(context, task);
        } catch (RejectedExecutionException e) {
            // the loop has ended, and whatever waited on it
        }
    }

    /**
     * Gives JavaScript a view of a Java object whose blocking methods return promises and run off the loop.
     *
     * @param methods The Java object and its blocking methods
     * @return The view, for this loop
     */
    public Object blockingView(JsBlockingMethods methods) {
        // an iterator that blocks gives a promise of itself, and is not what a loop of JavaScript takes
        return methods.target() instanceof Iterable<?> && !methods.methods().containsKey("iterator") ? new JsIterableView(this, methods) : new JsBlockingView(this, methods);
    }

    /**
     * Exposes what a JavaScript call returned as a publisher. To be called on the loop's thread.
     *
     * @param result An async iterable, such as what an async generator returns, whose items are published as they are
     *     requested; a promise or a plain value, published as the only item, or as none when it is {@code null}; or a
     *     Java publisher handed back untouched
     * @param converter Converts each item to Java, on the loop's thread
     * @param <T> The Java type of an item
     * @return The publisher. It signals on the loop's thread.
     */
    public <T> Publisher<T> toPublisher(Value result, PolyglotValueConverter<T> converter) {
        requireEventLoop();
        if (result.isHostObject() && isPublisher(result)) {
            return Publishers.convertToPublisher(ConversionService.SHARED, result.asHostObject());
        }
        Value iterator = asyncIterator.execute(result);
        if (iterator.isNull()) {
            // whoever subscribes, which may be later, is told what a promise fails with
            followedLater.executeVoid(result);
        }
        return subscriber -> resume(JsReactorContext.of(subscriber), () -> new JsSubscription<>(this, result, iterator.isNull() ? null : iterator, converter, subscriber).start());
    }

    /**
     * Follows what a JavaScript call returned to its eventual value. To be called on the loop's thread.
     *
     * @param result A promise, another thenable, or a plain value
     * @param converter Converts the settled value to Java. It runs on the loop's thread, the only place the value can
     *     be read.
     * @param <T> The Java type
     * @return The converted value, completed on the loop's thread
     */
    public <T> CompletableFuture<@Nullable T> toCompletableFuture(Value result, PolyglotValueConverter<T> converter) {
        requireEventLoop();
        CompletableFuture<@Nullable T> future = new CompletableFuture<>();
        // what Java does with the value runs with the propagated context of the call, whichever call settled it
        PropagatedContext carried = JsPropagation.current();
        if (result.isHostObject() && result.asHostObject() instanceof CompletionStage<?> stage) {
            // JavaScript handed back a Java stage untouched
            stage.whenComplete((value, failure) -> resumeOrFail(future, carried, () -> finishing(() -> {
                if (failure == null) {
                    complete(future, context.asValue(value), converter);
                } else {
                    future.completeExceptionally(unwrap(failure));
                }
            })));
            // the callback runs in a task after this one
            began();
        } else if (result.canInvokeMember("then")) {
            // a thenable that is no promise may call back more than once: what began is finished by the first call
            Awaited<T> settled = new Awaited<>(this, future, carried);
            result.invokeMember("then",
                (ProxyExecutable) arguments -> {
                    Value value = arguments.length > 0 ? arguments[0] : context.asValue(null);
                    settled.calledBack = true;
                    waitingCalls.remove(settled);
                    // not inside this promise job: what waits for the future may call JavaScript again
                    resumeOrFail(future, carried, () -> finishing(settled, () -> complete(future, value, converter)));
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    Throwable failure = rejection(arguments.length > 0 ? arguments[0] : null);
                    settled.calledBack = true;
                    waitingCalls.remove(settled);
                    resumeOrFail(future, carried, () -> finishing(settled, () -> future.completeExceptionally(failure)));
                    return null;
                });
            // the promise settles in a task of its own, after this one
            began();
            if (!settled.calledBack) {
                waitingCalls.add(settled);
            }
        } else {
            complete(future, result, converter);
        }
        return future;
    }

    // As resume, for what completes a future: one the loop that closed cannot complete fails, and nobody waits for it
    // for ever
    private void resumeOrFail(CompletableFuture<?> future, @Nullable PropagatedContext context, Runnable task) {
        try {
            resume(context, task);
        } catch (RejectedExecutionException e) {
            future.completeExceptionally(e);
        }
    }

    /**
     * @param handler Receives what a timer, an immediate callback or a listener of an event threw, and what a promise
     *     that nothing handles was rejected with. Nothing awaits those, so there is nowhere else for the failure to go.
     */
    public void onUncaughtError(Consumer<Throwable> handler) {
        this.uncaughtErrorHandler = handler;
    }

    /**
     * Reports a failure that nothing awaits, to the handler of uncaught errors.
     *
     * @param error The failure
     */
    void uncaught(Throwable error) {
        uncaughtErrorHandler.accept(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
    }

    /**
     * Says that the loop has begun something that ends in a task of its own: a call of Java waits for a promise, or
     * JavaScript awaits what Java gives later. To be called on the loop's thread, and followed by one call of
     * {@link #finished()} in the task that ends it.
     */
    void began() {
        unfinished.lazySet(unfinished.getPlain() + 1);
    }

    /**
     * Says that what {@link #began()} announced has ended. To be called on the loop's thread.
     */
    void finished() {
        // never below nothing: a source that said it ended twice would leave the loop never idle again
        int left = Math.max(0, unfinished.getPlain() - 1);
        unfinished.lazySet(left);
        if (left == 0 && !idleWaiters.isEmpty()) {
            List<Runnable> waiters = new ArrayList<>(idleWaiters);
            idleWaiters.clear();
            waiters.forEach(Runnable::run);
        }
    }

    /**
     * Runs what ends something that {@link #began()} announced, and says that it has ended once that has run: what
     * goes on in the same task, as the JavaScript after an {@code await}, may begin the next thing first, so that
     * the loop is not taken for idle between the two.
     *
     * @param end What settles the promise or completes the stage
     */
    void finishing(Runnable end) {
        try {
            end.run();
        } finally {
            finished();
        }
    }

    // As finishing(Runnable), for what may be ended more than once: only the first time counts
    private void finishing(Awaited<?> awaited, Runnable end) {
        if (awaited.ended) {
            end.run();
            return;
        }
        awaited.ended = true;
        finishing(end);
    }

    /**
     * @return How many things the loop has begun and not finished, as far as the calling thread can tell
     */
    int unfinished() {
        return Math.max(0, unfinished.get());
    }

    /**
     * Waits for the loop to have nothing left to finish: it has run what was queued for it, no call of Java waits
     * for a promise of it, and its JavaScript awaits nothing of Java. A timer that has not fired is not waited for.
     *
     * @return A stage that completes on the loop's thread: with {@code true} if the loop had nothing to finish when
     *     it came to answer, and with {@code false} once it has finished what it had. A loop that takes no more
     *     tasks finishes nothing, and answers {@code true}.
     */
    CompletableFuture<Boolean> idle() {
        CompletableFuture<Boolean> idle = new CompletableFuture<>();
        try {
            // behind what the loop has queued, a wait included
            queue(() -> {
                if (unfinished.getPlain() <= 0) {
                    idle.complete(true);
                } else {
                    idleWaiters.add(() -> idle.complete(false));
                }
            });
        } catch (RejectedExecutionException e) {
            idle.complete(true);
        }
        return idle;
    }

    /**
     * Cancels the timers and closes the context, on the loop's thread.
     */
    @Override
    public void close() {
        if (closed.get()) {
            return;
        }
        Runnable close = () -> {
            timers.cancelAll();
            idleNow();
            modules.removeStandIns();
            if (isolatedBeans != null) {
                isolatedBeans.clear();
            }
            CURRENT.remove();
            try {
                ownedContexts.forEach(owned -> owned.close(true));
                ownedContexts.clear();
            } finally {
                context.close();
            }
        };
        try {
            if (inEventLoop()) {
                close.run();
                return;
            }
            try {
                CompletableFuture.anyOf(CompletableFuture.runAsync(close, executor), finished).join();
            } catch (RejectedExecutionException e) {
                // the executor has shut down, and the thread of the loop with it: the contexts are closed from here
                idleNow();
                cancel();
            }
        } finally {
            finishClose();
        }
    }

    // Whoever waits for the loop to finish what it had is told, on a loop that finishes nothing any more: it has
    // nothing unfinished from now on, so that one who asks again is answered at once
    private void idleNow() {
        unfinished.set(0);
        List<Runnable> waiters = new ArrayList<>(idleWaiters);
        idleWaiters.clear();
        waiters.forEach(Runnable::run);
    }

    // What a rejected promise failed with
    static Throwable rejection(@Nullable Value reason) {
        return JsExceptions.rejection(reason);
    }

    static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException || current instanceof InvocationTargetException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    static boolean isPublisher(Value value) {
        return value.isHostObject() && value.asHostObject() != null && isPublisher((Object) value.asHostObject());
    }

    static boolean isPublisher(Object value) {
        return PUBLISHER.get(value.getClass());
    }

    static boolean isAwaitable(Value value) {
        if (!value.isHostObject()) {
            return false;
        }
        Object host = value.asHostObject();
        return host instanceof CompletionStage<?> || host instanceof JsSinglePublisher<?> || (host != null && SINGLE_PUBLISHER.get(host.getClass()));
    }

    static Publisher<Object> publisherOf(Value value) {
        return Publishers.convertToPublisher(ConversionService.SHARED, value.asHostObject());
    }

    // What JavaScript is given for what a stage or a publisher gives, or null where that is the value itself. Whoever
    // takes a value asks, and the publisher is not mapped: Reactor finds the context of a subscriber only where it is subscribed itself.
    @Nullable Function<Object, Object> viewOf(Value later) {
        return viewedResults.get(later.asHostObject());
    }

    // Hands JavaScript a stage or a publisher, of whose value or items it is given a view
    Object view(JsViewedResult viewed) {
        requireEventLoop();
        viewedResults.put(viewed.later(), viewed.viewed());
        return viewed.later();
    }

    Value awaitableToPromise(Value value) {
        Object host = value.asHostObject();
        return host instanceof CompletionStage<?> stage ? toPromise(stage, null, viewOf(value)) : toPromise(publisherOf(value), viewOf(value));
    }

    private static <T> void complete(CompletableFuture<@Nullable T> future, Value value, PolyglotValueConverter<T> converter) {
        try {
            future.complete(converter.convert(value));
        } catch (Exception e) {
            future.completeExceptionally(e);
        }
    }

    void guarded(Runnable task) {
        guarded(task, null);
    }

    // With the propagated context the task runs with, or null where it has none
    void guarded(Runnable task, @Nullable PropagatedContext context) {
        int bound = waitingCalls.bound();
        try {
            task.run();
        } catch (Exception e) {
            waitingCalls.failed(e, context, bound);
            // A scheduled task that throws is never run again, and nothing else would report the failure
            uncaughtErrorHandler.accept(e);
        } finally {
            waitingCalls.taskEnded();
        }
    }

    JsWaitingCalls waitingCalls() {
        return waitingCalls;
    }

    // Whether the loop has begun nothing but so many calls that wait for a promise, and no callback of a timer is to run
    boolean awaitsNothingBut(int calls) {
        return unfinished.getPlain() <= calls && !timers.pending();
    }

    // Micronaut is about to create the object of a bean whose class extends a Java class: its Java object exists
    void creating(@Nullable Value type) {
        interop.creating(type);
    }

    // The group tells its loops how the classes that extend a Java class are given a Java object
    void javaBases(List<JsJavaBaseMapping<?>> mappings) {
        interop.javaBases(mappings);
    }

    // The group tells its loops which classes extend a class that was compiled before them
    void laterSubclasses(Map<Class<?>, List<JsClassMapping<?>>> subclasses) {
        interop.laterSubclasses(subclasses);
    }

    /**
     * Converts an object of a class that extends a class compiled before it, which the Java type of that class does
     * not know of. To be called on the loop's thread.
     *
     * @param value An object of this loop
     * @param type The Java type of a class
     * @return The Java type of the class that extends it and that the object is of, or null if it is of none
     */
    @Nullable Object laterSubclass(Value value, Class<?> type) {
        return interop.laterSubclass(value, type);
    }

    // Called as the constructor of a class that extends a Java class calls super()
    void adopt(Value object, Value newTarget, Value arguments) {
        interop.adopt(object, newTarget, arguments);
    }

    /**
     * Gives the JavaScript object that stands for a Java object that is data. An object that is shared, of a class
     * the configuration is bound to, has one copy on the loop. Any other is copied each time. To be called on the
     * loop's thread.
     *
     * @param data The Java object
     * @return The JavaScript object, which belongs to the loop
     */
    Value dataObject(JsDataObject data) {
        return interop.dataObject(data);
    }

    /**
     * Brings the copy the loop has of a shared object up to date, if it has one: the object the classes of the loop
     * hold stays the same object, and is assigned what the Java object holds now. To be called on the loop's thread.
     *
     * @param data The Java object, which Micronaut has injected again
     */
    void refresh(JsSharedData data) {
        interop.refresh(data);
    }

    /**
     * Tells what JavaScript assigned to the copy the loop has of a shared object since the copy was last brought up to
     * date. To be called on the loop's thread.
     *
     * @param data The Java object
     * @return The names of the properties. None where the loop has no copy any more, since the Java object was destroyed.
     */
    Set<String> assigned(JsSharedData data) {
        return interop.assigned(data);
    }

    // Drops the copy the loop has of a shared object that Micronaut has destroyed. To be called on the loop's thread.
    void forget(JsSharedData data) {
        interop.forget(data);
    }

    /**
     * Gives an object that follows another: each time it is used, it is the object the supplier gives then. It is
     * what a class is handed for a bean that a proxy stands in front of. To be called on the loop's thread.
     *
     * @param current Gives the object that is meant at the moment, on the loop's thread
     * @param advised Gives what calls a method through the proxy, for the name of a method the proxy advises,
     *     and {@code null} for any other name
     * @return The object
     */
    Value following(Supplier<Value> current, Function<String, @Nullable ProxyExecutable> advised) {
        return interop.following(current, advised);
    }

    /**
     * @param instance An object of this loop. To be called on the loop's thread.
     * @param name The name of a method
     * @return Whether the object has the method from its class, and not as a property of its own
     */
    boolean inherits(Value instance, String name) {
        return interop.inherits(instance, name);
    }

    /**
     * Calls the method an object has from its class, whatever the object itself holds under the name. To be called
     * on the loop's thread.
     *
     * @param instance An object of this loop
     * @param name The name of the method
     * @param arguments The arguments
     * @return What the method returned
     */
    Value inherited(Value instance, String name, Object[] arguments) {
        return interop.inherited(instance, name, arguments);
    }

    @Nullable Object standsFor(Object java) {
        return interop.standsFor(java);
    }

    @Nullable Object readElsewhere(Object java, String member) {
        return interop.readElsewhere(java, member);
    }

    // The group tells its loops where it keeps which shared objects any of them has copied
    void shareWith(Set<Object> copiedByGroup) {
        interop.shareWith(copiedByGroup);
    }

    // and which group they are of
    void join(JsEventLoopGroup joined) {
        this.group.set(joined);
    }

    /**
     * @return The group the loop is one of, or null for a loop that was created on its own
     */
    @Nullable JsEventLoopGroup group() {
        return group.get();
    }

    // What the conversion of an argument is told that is being made. Of the thread of the loop.
    JsFunctions.@Nullable Handover handover() {
        return handover;
    }

    void handover(JsFunctions.@Nullable Handover made) {
        this.handover = made;
    }

    /**
     * Notes the Java object that stands for a JavaScript object: the bean whose object on this loop it is, or what
     * Java was handed in its place. The object carries it from then on, so that it is the same Java object each
     * time the object reaches Java. To be called on the loop's thread.
     *
     * @param object The JavaScript object
     * @param java The Java object
     */
    void remember(Value object, Object java) {
        interop.remember(object, java);
    }

    /**
     * @param object A JavaScript object of this loop. To be called on the loop's thread.
     * @return The Java object that stands for it, or null if it has none yet
     */
    @Nullable Object javaObjectOf(Value object) {
        return interop.javaObjectOf(object);
    }

    /**
     * Ties the JavaScript object of a class that extends a Java class to the Java object that is of that class. The
     * JavaScript object is given the Java object under a symbol. The prototype that stands for the Java class is
     * given a method for each method of the Java class, which calls that method on the Java object: it is what a
     * method the class inherits is, and what {@code super.method()} reaches from one it overrides. To be called on
     * the loop's thread.
     *
     * @param instance The JavaScript object
     * @param java The Java object, of the type the build wrote for the class
     * @param methods The names of the methods of the Java class
     */
    void extend(Value instance, Object java, String[] methods) {
        interop.extend(instance, java, methods);
    }

    void requireEventLoop() {
        if (!inEventLoop()) {
            throw new IllegalStateException("A JavaScript context is only used on " + name + ", not on [" + Thread.currentThread().getName() + "]");
        }
    }

    /**
     * A computation that was handed to a loop, with what waits for its value. A loop that closes before it came to
     * the computation refuses it, so that nobody waits for a value that never comes.
     *
     * @param loop The loop
     * @param context The propagated context it runs with, or {@code null} for none
     * @param task The computation
     * @param result Its value
     * @param <T> The type of the value
     */
    record Submitted<T>(JsEventLoop loop, @Nullable PropagatedContext context, Supplier<T> task, CompletableFuture<T> result) implements Runnable {

        @Override
        public void run() {
            int bound = loop.waitingCalls.bound();
            try {
                result.complete(task.get());
            } catch (Throwable e) {
                loop.waitingCalls.failed(e, context, bound);
                result.completeExceptionally(e);
            } finally {
                loop.waitingCalls.taskEnded();
            }
        }

        void refuse(String reason) {
            result.completeExceptionally(new RejectedExecutionException(reason));
        }
    }

    /**
     * Says to the work done for a call, on whichever thread and also after it has awaited something, that a loop waits
     * for the call.
     */
    static final class WaitingLoop implements PropagatedContextElement {

        private final JsEventLoopGroup group;
        private volatile boolean over;

        private WaitingLoop(JsEventLoopGroup group) {
            this.group = group;
        }

        /**
         * @param asked A group of loops
         * @return Whether it is a loop of that group which waits, and still does
         */
        boolean isOf(JsEventLoopGroup asked) {
            return !over && group == asked;
        }
    }

    /**
     * What a call of Java that waits for a promise is given.
     *
     * @param <T> The type of the value
     */
    private static final class Awaited<T> extends JsWaitingCalls.Call {
        private final JsEventLoop loop;
        private final CompletableFuture<@Nullable T> future;
        private final @Nullable PropagatedContext context;
        // whether the promise called back, and whether the loop was told that the call has ended
        private boolean calledBack;
        private boolean ended;

        Awaited(JsEventLoop loop, CompletableFuture<@Nullable T> future, @Nullable PropagatedContext context) {
            super(context);
            this.loop = loop;
            this.future = future;
            this.context = context;
        }

        @Override
        void failed(Throwable failure) {
            loop.resumeOrFail(future, context, () -> loop.finishing(this, () -> future.completeExceptionally(failure)));
        }
    }
}
