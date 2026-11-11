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
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One JavaScript context and the single thread that runs it.
 *
 * <p>GraalJS refuses a context to two threads at once, so a context belongs to one event loop for its whole life:
 * the executor given to {@link #create} must run every task on the same thread, as a Netty {@code EventLoop} does.
 * The engine supplies promises and drains their jobs whenever a call from Java returns. Everything else an event
 * loop offers is installed here on top of the executor: timers, {@code setImmediate} and {@code queueMicrotask}, and
 * the conversion between promises and {@link CompletionStage}s, which hops back to the loop when a stage completes
 * on another thread.</p>
 */
@Experimental
public final class JsEventLoop implements AutoCloseable {

    private static final Object[] NO_ARGUMENTS = new Object[0];

    private final ScheduledExecutorService executor;
    private final JsModuleFileSystem modules;
    private final Context context;
    private final Thread thread;
    private final Value promiseFactory;
    private final Value errorFactory;
    private final Map<Integer, ScheduledFuture<?>> timers = new HashMap<>();
    private int lastTimer;
    private volatile Consumer<Throwable> uncaughtErrorHandler = Throwable::printStackTrace;

    private JsEventLoop(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules) {
        this.executor = executor;
        this.modules = modules;
        this.thread = Thread.currentThread();
        this.context = Context.newBuilder("js")
            .engine(engine)
            .allowIO(IOAccess.newBuilder().fileSystem(modules).build())
            .allowHostAccess(HostAccess.ALL)
            .allowHostClassLookup(name -> true)
            .option("js.esm-eval-returns-exports", "true")
            .build();
        this.promiseFactory = context.eval("js", "(register) => new Promise((resolve, reject) => { register(resolve, reject); })");
        this.errorFactory = context.eval("js", "(message) => new Error(message)");
        Value global = context.getBindings("js");
        global.putMember("setTimeout", (ProxyExecutable) arguments -> startTimer(arguments, false));
        global.putMember("setInterval", (ProxyExecutable) arguments -> startTimer(arguments, true));
        global.putMember("clearTimeout", (ProxyExecutable) this::clearTimer);
        global.putMember("clearInterval", (ProxyExecutable) this::clearTimer);
        global.putMember("setImmediate", (ProxyExecutable) this::setImmediate);
        context.eval("js", "globalThis.queueMicrotask = (callback) => { Promise.resolve().then(callback); };");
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
        try {
            return CompletableFuture.supplyAsync(() -> new JsEventLoop(engine, executor, modules), executor).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while creating a JavaScript context", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("Cannot create a JavaScript context: " + cause.getMessage(), cause);
        }
    }

    /**
     * @return Whether the calling thread is the one that runs this loop's context
     */
    public boolean inEventLoop() {
        return Thread.currentThread() == thread;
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
        executor.execute(() -> guarded(task));
    }

    /**
     * Computes a value on the loop's thread.
     *
     * @param task The computation
     * @param <T> The type of the value
     * @return The value, completed on the loop's thread
     */
    public <T> CompletableFuture<T> submit(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, executor);
    }

    /**
     * Imports a module. To be called on the loop's thread.
     *
     * @param path The absolute path of the module in the {@link JsModuleFileSystem}
     * @return The namespace of the module: its exports as members
     */
    public Value importModule(String path) {
        requireEventLoop();
        return context.eval(modules.importSource(path));
    }

    /**
     * Exposes a Java result that arrives later to JavaScript, where it can be awaited.
     *
     * @param stage The stage. It may complete on any thread.
     * @return A promise that settles on the loop's thread when the stage completes
     */
    public Value toPromise(CompletionStage<?> stage) {
        requireEventLoop();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            stage.whenComplete((value, failure) -> execute(() -> {
                if (failure == null) {
                    resolve.executeVoid(value);
                } else {
                    Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                    reject.executeVoid(errorFactory.execute(String.valueOf(cause.getMessage())));
                }
            }));
            return null;
        });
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
    public <T> CompletableFuture<T> toCompletableFuture(Value result, Function<Value, T> converter) {
        requireEventLoop();
        CompletableFuture<T> future = new CompletableFuture<>();
        if (result.isHostObject() && result.asHostObject() instanceof CompletionStage<?> stage) {
            // JavaScript handed back a Java stage untouched
            stage.whenComplete((value, failure) -> execute(() -> {
                if (failure == null) {
                    complete(future, context.asValue(value), converter);
                } else {
                    future.completeExceptionally(failure);
                }
            }));
        } else if (result.canInvokeMember("then")) {
            result.invokeMember("then",
                (ProxyExecutable) arguments -> {
                    complete(future, arguments.length > 0 ? arguments[0] : context.asValue(null), converter);
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    future.completeExceptionally(new JsRejectionException(arguments.length > 0 ? arguments[0].toString() : "undefined"));
                    return null;
                });
        } else {
            complete(future, result, converter);
        }
        return future;
    }

    /**
     * @param handler Receives what a timer or an immediate callback threw. Nothing awaits those, so there is nowhere
     *     else for the failure to go.
     */
    public void onUncaughtError(Consumer<Throwable> handler) {
        this.uncaughtErrorHandler = handler;
    }

    /**
     * Cancels the timers and closes the context, on the loop's thread.
     */
    @Override
    public void close() {
        Runnable close = () -> {
            timers.values().forEach(timer -> timer.cancel(false));
            timers.clear();
            context.close();
        };
        if (inEventLoop()) {
            close.run();
        } else {
            CompletableFuture.runAsync(close, executor).join();
        }
    }

    private static <T> void complete(CompletableFuture<T> future, Value value, Function<Value, T> converter) {
        try {
            future.complete(converter.apply(value));
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
        }
    }

    private Object startTimer(Value[] arguments, boolean repeat) {
        Value callback = arguments[0];
        // A delay under a millisecond runs after one, as in Node.js
        long delay = arguments.length > 1 && arguments[1].isNumber() ? Math.max(1, (long) arguments[1].asDouble()) : 1;
        Object[] callbackArguments = arguments.length > 2 ? Arrays.copyOfRange(arguments, 2, arguments.length) : NO_ARGUMENTS;
        int id = ++lastTimer;
        Runnable task = () -> guarded(() -> {
            if (!repeat) {
                timers.remove(id);
            }
            callback.executeVoid(callbackArguments);
        });
        timers.put(id, repeat
            ? executor.scheduleAtFixedRate(task, delay, delay, TimeUnit.MILLISECONDS)
            : executor.schedule(task, delay, TimeUnit.MILLISECONDS));
        return id;
    }

    private @Nullable Object clearTimer(Value[] arguments) {
        if (arguments.length > 0 && arguments[0].fitsInInt()) {
            ScheduledFuture<?> timer = timers.remove(arguments[0].asInt());
            if (timer != null) {
                timer.cancel(false);
            }
        }
        return null;
    }

    private @Nullable Object setImmediate(Value[] arguments) {
        Value callback = arguments[0];
        Object[] callbackArguments = arguments.length > 1 ? Arrays.copyOfRange(arguments, 1, arguments.length) : NO_ARGUMENTS;
        execute(() -> callback.executeVoid(callbackArguments));
        return null;
    }

    private void guarded(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            // A scheduled task that throws is never run again, and nothing else would report the failure
            uncaughtErrorHandler.accept(e);
        }
    }

    private void requireEventLoop() {
        if (!inEventLoop()) {
            throw new IllegalStateException("A JavaScript context is only used on its event loop thread [" + thread.getName() + "], not on [" + Thread.currentThread().getName() + "]");
        }
    }
}
