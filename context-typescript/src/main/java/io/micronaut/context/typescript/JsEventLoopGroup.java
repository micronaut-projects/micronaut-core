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
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The event loops of an application: one JavaScript context for each executor it is given, all of one engine so that
 * they share compiled code. The executors are meant to be the event loops that serve requests, so that a request is
 * answered by the JavaScript of the loop it arrived on, without changing threads. How many there are is decided by
 * whoever supplies them.
 */
@Experimental
public final class JsEventLoopGroup implements AutoCloseable {

    private final List<JsEventLoop> loops;
    private final AtomicInteger next = new AtomicInteger();
    // what calls the static methods of a class, by the module and the name of the class
    private final Map<String, JsBean> statics = new ConcurrentHashMap<>();

    // the shared objects, of classes the configuration is bound to, that a loop has made its copy of
    private final Set<Object> sharedData = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    private JsEventLoopGroup(List<JsEventLoop> loops) {
        this.loops = List.copyOf(loops);
        this.loops.forEach(loop -> loop.shareWith(sharedData));
        this.loops.forEach(loop -> loop.join(this));
    }

    /**
     * Tells the loops how an object of a class that extends a Java class is given its Java object where TypeScript
     * creates it. To be called before any module is loaded.
     *
     * @param mappings The mappings the build wrote for those classes
     */
    void javaBases(List<JsJavaBaseMapping<?>> mappings) {
        List<JsJavaBaseMapping<?>> known = List.copyOf(mappings);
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
     * loop has done so. An event loop brings its own copy up to date and does not wait for the others.
     *
     * @param data The Java object
     */
    void dataInjected(JsSharedData data) {
        if (!sharedData.contains(data)) {
            // no loop has a copy yet: each makes its own from the object as it is then
            return;
        }
        JsEventLoop current = current();
        List<CompletableFuture<Object>> others = new ArrayList<>();
        for (JsEventLoop loop : loops) {
            if (loop != current) {
                others.add(loop.submit(() -> {
                    loop.refresh(data);
                    return null;
                }));
            }
        }
        if (current != null) {
            current.refresh(data);
            return;
        }
        CompletableFuture.allOf(others.toArray(CompletableFuture[]::new)).join();
    }

    /**
     * Creates a context on the thread of each executor. The contexts are created at the same time.
     *
     * @param engine The engine the contexts share
     * @param executors Schedulers that each run every task on one thread, as the event loops of a Netty group do
     * @param modules The modules the contexts can import
     * @param hostAccess What JavaScript may reach of Java and how its values convert, from {@link JsEventLoop#hostAccess}
     * @param blockingExecutor Runs the blocking calls of Java, or {@code null} to give each a virtual thread
     * @return The group
     */
    public static JsEventLoopGroup create(Engine engine,
                                          Iterable<? extends ScheduledExecutorService> executors,
                                          JsModuleFileSystem modules,
                                          HostAccess hostAccess,
                                          @Nullable Executor blockingExecutor) {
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
        return new JsEventLoopGroup(loops);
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
     * @return The loop of this group the calling thread runs, or {@code null} when the thread is none of them
     */
    public @Nullable JsEventLoop current() {
        JsEventLoop loop = JsEventLoop.current();
        return loop != null && loop.index() < loops.size() && loops.get(loop.index()) == loop ? loop : null;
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
            ran[i] = loop.submit(() -> {
                task.accept(loop);
                return null;
            });
        }
        return CompletableFuture.allOf(ran);
    }

    /**
     * Closes the contexts. The executors are left to their owner.
     */
    @Override
    public void close() {
        loops.forEach(JsEventLoop::close);
    }
}
