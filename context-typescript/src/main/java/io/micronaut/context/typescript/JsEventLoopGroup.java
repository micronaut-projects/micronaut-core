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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The event loops of an application: one JavaScript context for each executor it is given, all of one engine so that
 * they share compiled code. The executors are meant to be the event loops that serve requests, so that a request is
 * answered by the JavaScript of the loop it arrived on, without changing threads. How many there are is decided by
 * whoever supplies them.
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public final class JsEventLoopGroup implements AutoCloseable {

    private final List<JsEventLoop> loops;
    private final AtomicInteger next = new AtomicInteger();
    // what calls the static methods of a class, by the module and the name of the class
    private final Map<String, JsBean> statics = new ConcurrentHashMap<>();

    // the shared objects, of classes the configuration is bound to, that a loop has made its copy of
    private final Set<Object> sharedData = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    // what the loops were created with, and told since, which a worker created later is given too
    private final Engine engine;
    private final JsModuleFileSystem modules;
    private final HostAccess hostAccess;
    private final @Nullable Executor blockingExecutor;
    private volatile List<JsJavaBaseMapping<?>> javaBases = List.of(); // NOSONAR an immutable value, replaced whole: the volatile write publishes it
    private volatile Map<Class<?>, List<JsClassMapping<?>>> laterSubclasses = Map.of(); // NOSONAR an immutable value, replaced whole: the volatile write publishes it
    // the worker contexts, for an application that has said where its executors are found
    private final AtomicReference<@Nullable JsWorkers> workers = new AtomicReference<>();
    // short-lived isolated contexts (for example per-file Vitest runs) sharing this group's engine and beans
    private final List<JsEventLoop> isolatedLoops = new CopyOnWriteArrayList<>();
    private final AtomicInteger isolatedIds = new AtomicInteger();
    private final AtomicReference<@Nullable JsHttpClient> httpClient = new AtomicReference<>();
    // what threads of Java wait for, until it is complete
    private final Set<CompletableFuture<?>> awaited = ConcurrentHashMap.newKeySet();
    private volatile boolean over;

    private JsEventLoopGroup(List<JsEventLoop> loops, Engine engine, JsModuleFileSystem modules, HostAccess hostAccess, @Nullable Executor blockingExecutor) {
        this.loops = List.copyOf(loops);
        this.engine = engine;
        this.modules = modules;
        this.hostAccess = hostAccess;
        this.blockingExecutor = blockingExecutor;
        this.loops.forEach(loop -> loop.shareWith(sharedData));
        this.loops.forEach(loop -> loop.join(this));
    }

    /**
     * Says where the executors are found that a method may be marked to run on, by their names. Such a method then
     * runs in a worker context when a thread that is no event loop calls it: a context that the threads of its
     * executor enter one at a time, in which the method may block. Until this is called, such a method runs on an
     * event loop as any other does.
     *
     * @param executors Finds an executor by its name, or gives {@code null} where there is none of that name
     * @param most How many worker contexts an executor may have, at least one. They are created as they are needed.
     */
    public void workers(Function<String, ? extends @Nullable Executor> executors, int most) {
        if (most < 1) {
            throw new IllegalArgumentException("An executor needs at least one worker context");
        }
        this.workers.set(new JsWorkers(this, engine, modules, hostAccess, blockingExecutor, executors, most));
    }

    /**
     * @param client Sends what the loops fetch
     */
    void httpClient(JsHttpClient client) {
        this.httpClient.set(client);
    }

    @Nullable JsHttpClient httpClient() {
        return httpClient.get();
    }

    /**
     * @param executor The name of an executor
     * @return Its worker contexts, or {@code null} where the application has no executor of that name
     */
    JsWorkers.@Nullable Pool workers(String executor) {
        JsWorkers known = workers.get();
        return known == null ? null : known.pool(executor);
    }

    /**
     * @return The worker contexts that have been created, of every executor
     */
    List<JsEventLoop> startedWorkers() {
        JsWorkers known = workers.get();
        return known == null ? List.of() : known.started();
    }

    /**
     * @return The event loops, and after them the worker and isolated contexts that are currently open
     */
    List<JsEventLoop> contexts() {
        List<JsEventLoop> started = startedWorkers();
        if (started.isEmpty() && isolatedLoops.isEmpty()) {
            return loops;
        }
        List<JsEventLoop> all = new ArrayList<>(loops);
        all.addAll(started);
        all.addAll(isolatedLoops);
        return all;
    }

    /**
     * Starts an isolated event loop backed by this group's shared engine and modules, on a dedicated thread of its
     * own. Each isolated loop has its own JavaScript context, module cache, and globals, while sharing compiled code
     * and application beans with the group. Call {@link JsEventLoop#close()} when done to release its context and
     * thread.
     *
     * @param name A label for the isolated loop and its thread
     * @return The isolated event loop
     */
    @Internal
    public JsEventLoop isolated(String name) {
        int id = isolatedIds.incrementAndGet();
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "typescript-isolated-" + id);
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        AtomicReference<@Nullable JsEventLoop> ref = new AtomicReference<>();
        Runnable onClose = () -> {
            JsEventLoop created = ref.get();
            if (created != null) {
                isolatedLoops.remove(created);
            }
            executor.shutdownNow();
        };
        try {
            JsEventLoop isolated = JsEventLoop.await(JsEventLoop.start(engine, executor, modules, hostAccess, JsEventLoop.ISOLATED, blockingExecutor, name, onClose));
            ref.set(isolated);
            adopt(isolated);
            isolatedLoops.add(isolated);
            return isolated;
        } catch (RuntimeException | Error e) {
            executor.shutdownNow();
            throw e;
        }
    }

    // Gives a worker that was just created what the loops were given
    void adopt(JsEventLoop worker) {
        worker.shareWith(sharedData);
        worker.join(this);
        worker.javaBases(javaBases);
        Map<Class<?>, List<JsClassMapping<?>>> later = laterSubclasses;
        if (!later.isEmpty()) {
            worker.laterSubclasses(later);
        }
    }

    /**
     * Tells the loops how an object of a class that extends a Java class is given its Java object where TypeScript
     * creates it. To be called before any module is loaded.
     *
     * @param mappings The mappings the build wrote for those classes
     */
    void javaBases(List<JsJavaBaseMapping<?>> mappings) {
        List<JsJavaBaseMapping<?>> known = List.copyOf(mappings);
        this.javaBases = known;
        loops.forEach(loop -> loop.javaBases(known));
    }

    /**
     * Tells the loops which classes extend a class that was compiled before them. To be called before any module
     * is loaded.
     *
     * @param mappings The mappings the build wrote for the classes of the application
     */
    void laterSubclasses(List<? extends JsClassMapping<?>> mappings) {
        Map<Class<?>, List<JsClassMapping<?>>> later = new HashMap<>();
        for (JsClassMapping<?> mapping : mappings) {
            for (Class<?> extended : mapping.extendedBefore()) {
                later.computeIfAbsent(extended, ignored -> new ArrayList<>()).add(mapping);
            }
        }
        if (later.isEmpty()) {
            return;
        }
        // the most derived class is asked first, since an object of it is one of every class it extends
        later.values().forEach(subclasses -> subclasses.sort((left, right) -> depth(right, subclasses) - depth(left, subclasses)));
        Map<Class<?>, List<JsClassMapping<?>>> known = Map.copyOf(later);
        this.laterSubclasses = known;
        loops.forEach(loop -> loop.laterSubclasses(known));
    }

    // How many of the classes a class extends
    private static int depth(JsClassMapping<?> mapping, List<JsClassMapping<?>> all) {
        int depth = 0;
        for (JsClassMapping<?> other : all) {
            if (other != mapping && other.targetType().isAssignableFrom(mapping.targetType())) {
                depth++;
            }
        }
        return depth;
    }

    /**
     * Brings the copies the loops have of a shared object up to date: Micronaut has injected the Java object again,
     * as it does when the configuration it is bound to changes. A thread that is no event loop waits until every
     * loop has done so, and every worker context. An event loop brings its own copy up to date and does not wait for
     * the others.
     *
     * @param data The Java object
     */
    @SuppressWarnings("resource") // the loops are the group's, which closes them
    void dataInjected(JsSharedData data) {
        if (!sharedData.contains(data)) {
            // no loop has a copy yet: each makes its own from the object as it is then
            return;
        }
        JsEventLoop current = current();
        JsLoopsAwaited awaited = new JsLoopsAwaited(this);
        for (JsEventLoop loop : contexts()) {
            if (loop != current) {
                awaited.hand(loop, () -> {
                    loop.refresh(data);
                    return JsBeanLifecycle.DONE;
                });
            }
        }
        if (current != null) {
            current.refresh(data);
            return;
        }
        awaited.await();
    }

    /**
     * Has the loops drop the copies they have of a shared object, and every worker context: Micronaut destroys the
     * Java object, as it does with a bean it refreshes, and creates another where one is asked for again. Nobody
     * waits for the loops.
     *
     * @param data The Java object
     */
    void dataDestroyed(JsSharedData data) {
        if (!sharedData.remove(data)) {
            // no loop has a copy
            return;
        }
        for (JsEventLoop loop : contexts()) {
            try {
                loop.execute(() -> loop.forget(data));
            } catch (RejectedExecutionException e) {
                // the loop takes no more tasks: the application stops, and the context goes with all it holds
            }
        }
    }

    /**
     * Creates a context on the thread of each executor. The contexts are created at the same time.
     *
     * @param engine The engine the contexts share
     * @param executors Schedulers that each run every task on one thread, as the event loops of a Netty group do
     * @param modules The modules the contexts can import
     * @param hostAccess What JavaScript may reach of Java and how its values convert, from {@link JsEventLoop#hostAccess(java.util.Collection)}
     * @param blockingExecutor Runs the blocking calls of Java, or {@code null} to give each a virtual thread
     * @return The group
     */
    @SuppressWarnings("resource") // the loop of the calling thread is the run time's; those started here go to the group
    public static JsEventLoopGroup create(Engine engine,
                                          Iterable<? extends ScheduledExecutorService> executors,
                                          JsModuleFileSystem modules,
                                          HostAccess hostAccess,
                                          @Nullable Executor blockingExecutor) {
        JsEventLoop current = JsEventLoop.current();
        // checked for every executor before a loop is started, so that a refusal leaves no loop behind
        for (ScheduledExecutorService executor : executors) {
            if (current != null && current.isRunBy(executor)) {
                // an event loop of a run time that closes asked for a bean, which has Micronaut create another run
                // time: the thread would wait for itself, and the run time that closes for the thread
                throw new IllegalStateException("The JavaScript event loops are closed, or are being closed");
            }
        }
        List<CompletableFuture<JsEventLoop>> starting = new ArrayList<>();
        for (ScheduledExecutorService executor : executors) {
            starting.add(JsEventLoop.start(engine, executor, modules, hostAccess, starting.size(), blockingExecutor));
        }
        if (starting.isEmpty()) {
            throw new IllegalArgumentException("A group needs at least one event loop");
        }
        List<JsEventLoop> loops = new ArrayList<>(starting.size());
        RuntimeException failure = null;
        for (CompletableFuture<JsEventLoop> created : starting) {
            try {
                loops.add(JsEventLoop.await(created));
            } catch (RuntimeException e) {
                failure = failure == null ? e : failure;
            }
        }
        if (failure != null) {
            loops.forEach(JsEventLoop::close);
            throw failure;
        }
        return new JsEventLoopGroup(loops, engine, modules, hostAccess, blockingExecutor);
    }

    /**
     * @return The loops, in the order of the executors
     */
    public List<JsEventLoop> loops() {
        return loops;
    }

    /**
     * @return How many loops there are
     */
    public int size() {
        return loops.size();
    }

    /**
     * @return The loop of this group the calling thread runs, or the worker context of this group the thread has
     *     entered, or {@code null} when the thread is neither
     */
    @SuppressWarnings("resource") // the loops are the group's, which closes them
    public @Nullable JsEventLoop current() {
        JsEventLoop loop = JsEventLoop.current();
        return loop != null && loop.group() == this ? loop : null;
    }

    /**
     * @return Whether the calling thread is one of a loop or in a worker of this group, also where it has gone on to a
     *     worker of another application, which calls this one: a promise that the loop is to settle is not settled
     *     before the thread is back
     */
    @SuppressWarnings("resource") // the loops are the group's, which closes them
    boolean isHeldByCallingThread() {
        if (current() != null) {
            return true;
        }
        if (JsEventLoop.current() != null) {
            for (JsEventLoop loop : contexts()) {
                if (loop.isHeldByCallingThread()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return Whether the calling thread cannot wait for a promise of this group: it is one of its loops, as
     *     {@link #isHeldByCallingThread()} says, or works for a call that one of its loops waits for. That loop runs what it
     *     is handed meanwhile, but settles nothing later.
     */
    boolean isNeededByItself() {
        return isHeldByCallingThread()
            || PropagatedContext.getOrEmpty().findAll(JsEventLoop.WaitingLoop.class).anyMatch(waiting -> waiting.isOf(this));
    }

    /**
     * Notes what a thread is about to wait for, which fails if the group closes first: whichever way its loop or
     * worker ends, what would complete it may never run.
     *
     * @param result What the thread waits for
     * @param <T> The type of the value
     * @return The same
     */
    <T extends @Nullable Object> CompletableFuture<T> awaited(CompletableFuture<T> result) {
        if (!result.isDone()) {
            awaited.add(result);
            result.whenComplete((ignored, failure) -> awaited.remove(result));
            if (over) {
                result.completeExceptionally(new IllegalStateException(JsWorkerExecutor.CLOSED));
            }
        }
        return result;
    }

    /**
     * @return The loop that takes the next call made from a thread that is no event loop. The loops take turns.
     */
    public JsEventLoop next() {
        return loops.get(Math.floorMod(next.getAndIncrement(), loops.size()));
    }

    /**
     * @return The loop that runs the tests of an application: the first one. A test is one object and what it leaves
     *     in a static field its class finds again, so everything of a test runs on the same loop.
     */
    public JsEventLoop first() {
        return loops.get(0);
    }

    /**
     * Gives what calls the static methods of a class. A class exists once on every loop, as an object of a bean
     * does, so a static method is called the way a method of a bean is: at once on the loop of the calling thread,
     * and from any other thread on a loop in turn. What a static field holds is the state of one loop.
     *
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @return The class, to call its static methods on
     */
    public JsBean statics(String module, String exportName) {
        return statics.computeIfAbsent(module + "#" + exportName, ignored -> JsBean.ofClass(this, module, exportName));
    }

    /**
     * Runs a task on every loop, each on its own thread.
     *
     * @param task The task, given the loop it runs on
     * @return A stage that completes when the task has run on every loop, with the first failure if one failed
     */
    public CompletableFuture<Void> onEveryLoop(Consumer<JsEventLoop> task) {
        CompletableFuture<?>[] ran = new CompletableFuture<?>[loops.size()];
        for (int i = 0; i < ran.length; i++) {
            JsEventLoop loop = loops.get(i);
            ran[i] = loop.<@Nullable Object>submit(() -> {
                task.accept(loop);
                return null;
            });
        }
        return CompletableFuture.allOf(ran);
    }

    /**
     * Waits for the loops and the worker contexts to have nothing left to finish, see {@link JsEventLoop#idle()}:
     * what was queued for them has run, no call of Java waits for a promise, and no JavaScript awaits Java. The
     * contexts go on taking calls as they wait, since what finishes may need them, so the wait lasts for as long as
     * calls keep arriving: whoever waits sets a limit.
     *
     * @return A stage that completes when a round of asking every context found none with something to finish. It
     *     does not fail.
     */
    CompletableFuture<@Nullable Void> idle() {
        CompletableFuture<@Nullable Void> idle = new CompletableFuture<>();
        awaitIdle(idle);
        return idle;
    }

    private void awaitIdle(CompletableFuture<@Nullable Void> idle) {
        List<CompletableFuture<Boolean>> asked = new ArrayList<>();
        for (JsEventLoop loop : contexts()) {
            asked.add(loop.idle());
        }
        CompletableFuture.allOf(asked.toArray(CompletableFuture[]::new)).whenComplete((ignored, failure) -> {
            for (CompletableFuture<Boolean> answer : asked) {
                if (failure == null && !answer.join()) {
                    // while that context finished what it had, it may have handed another something: ask them again
                    awaitIdle(idle);
                    return;
                }
            }
            idle.complete(null);
        });
    }

    /**
     * @return How many things the loops and the worker contexts have begun and not finished: the calls of Java that
     *     wait for a promise, and what JavaScript awaits of Java
     */
    long unfinished() {
        long unfinished = 0;
        for (JsEventLoop loop : contexts()) {
            unfinished += loop.unfinished();
        }
        return unfinished;
    }

    /**
     * Closes the contexts. The executors are left to their owner.
     */
    @Override
    public void close() {
        // every context is closed, whichever fails to close: the first failure is thrown once all are
        RuntimeException failed = null;
        JsWorkers known = workers.get();
        if (known != null) {
            try {
                known.close();
            } catch (RuntimeException e) {
                failed = e;
            }
        }
        for (JsEventLoop isolated : List.copyOf(isolatedLoops)) {
            try {
                isolated.close();
            } catch (RuntimeException e) {
                if (failed == null) {
                    failed = e;
                } else {
                    failed.addSuppressed(e);
                }
            }
        }
        for (JsEventLoop loop : loops) {
            try {
                loop.close();
            } catch (RuntimeException e) {
                if (failed == null) {
                    failed = e;
                } else {
                    failed.addSuppressed(e);
                }
            }
        }
        over = true;
        for (CompletableFuture<?> result : awaited) {
            result.completeExceptionally(new IllegalStateException(JsWorkerExecutor.CLOSED));
        }
        if (failed != null) {
            throw failed;
        }
    }
}
