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
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.TaskExecutors;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.jupiter.api.Test;
import reactor.core.scheduler.NonBlocking;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Coroutines started without a Micronaut event loop ({@code micronaut-context-python-netty} absent):
 * they are driven by a Python loop, which must neither block a Netty event loop nor start Python threads.
 */
final class PythonAsyncioFallbackLoopTest {

    @Test
    void runInExecutorUsesTheBlockingExecutorInsteadOfPythonThreads() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import java
                Thread = java.type("java.lang.Thread")
                async def offload():
                    loop = asyncio.get_running_loop()
                    caller = Thread.currentThread().getName()
                    worker = await loop.run_in_executor(None, lambda: Thread.currentThread().getName())
                    both = await asyncio.gather(
                        loop.run_in_executor(None, lambda: 1),
                        loop.run_in_executor(None, lambda: 2),
                    )
                    return caller + "|" + worker + "|" + str(sum(both))
                offload
                """).execute();

            CompletionStage<?> stage = PythonAsyncioRuntime.toCompletionStage(coroutine);
            String[] result = stage.toCompletableFuture().get(10, TimeUnit.SECONDS).toString().split("\\|");

            // the context refuses Python threads: the callable ran on Micronaut's blocking executor
            assertNotEquals(result[0], result[1]);
            assertTrue(result[1].startsWith("io-executor-thread"), result[1]);
            assertEquals("3", result[2]);
        }
    }

    @Test
    void aThreadPoolExecutorIsRefusedWithAnErrorTheCoroutineCanHandle() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                from concurrent.futures import ThreadPoolExecutor
                async def offload():
                    loop = asyncio.get_running_loop()
                    with ThreadPoolExecutor() as executor:
                        try:
                            await loop.run_in_executor(executor, lambda: "ignored")
                        except NotImplementedError as error:
                            # handled as the documented error, and the advice it gives works
                            return str(error) + "|" + await loop.run_in_executor(None, lambda: "io")
                offload
                """).execute();

            String[] result = PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture()
                .get(30, TimeUnit.SECONDS).toString().split("\\|");

            // the context refuses Python threads: the executor is refused before it starts one, which
            // would fail with a Java exception no Python handler catches
            assertTrue(result[0].contains("run_in_executor with a ThreadPoolExecutor"), result[0]);
            assertTrue(result[0].contains("does not allow the Python threads it starts"), result[0]);
            assertTrue(result[0].contains("loop.run_in_executor(None, ...)"), result[0]);
            assertEquals("io", result[1]);
            assertTheThreadRunsAnotherCoroutine(context);
        }
    }

    @Test
    void anExecutorThatStartsNoThreadsRunsTheCall() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import concurrent.futures
                class InlineExecutor(concurrent.futures.Executor):
                    def submit(self, fn, /, *args, **kwargs):
                        future = concurrent.futures.Future()
                        future.set_result(fn(*args, **kwargs))
                        return future
                async def offload():
                    return await asyncio.get_running_loop().run_in_executor(InlineExecutor(), lambda x: x * 2, 21)
                offload
                """).execute();

            Object result = PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(30, TimeUnit.SECONDS);

            assertEquals(42, ((Number) result).intValue());
        }
    }

    @Test
    void subprocessTransportsAreRefusedWithAnErrorThatNamesTheBlockingApi() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import subprocess
                async def spawn():
                    messages = []
                    for create in (
                        lambda: asyncio.create_subprocess_exec("echo", "hello", stdout=asyncio.subprocess.PIPE),
                        lambda: asyncio.create_subprocess_shell("echo hello", stdout=asyncio.subprocess.PIPE),
                    ):
                        try:
                            await asyncio.wait_for(create(), 10)
                        except NotImplementedError as error:
                            messages.append(str(error))
                    # called directly, the API is a coroutine: gather receives the refusal as its result
                    loop = asyncio.get_running_loop()
                    gathered = await asyncio.gather(
                        loop.subprocess_exec(asyncio.SubprocessProtocol, "echo", "hello"),
                        loop.subprocess_shell(asyncio.SubprocessProtocol, "echo hello"),
                        return_exceptions=True)
                    messages.extend(type(result).__name__ for result in gathered)
                    # the advice of the error: the blocking API on Micronaut's io executor
                    output = await asyncio.get_running_loop().run_in_executor(
                        None, lambda: subprocess.run(["echo", "hello"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout)
                    return "|".join(messages) + "|" + output.strip()
                spawn
                """).execute();

            String[] result = PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture()
                .get(30, TimeUnit.SECONDS).toString().split("\\|");

            assertEquals(5, result.length, String.join("|", result));
            assertTrue(result[0].contains("[subprocess_exec]"), result[0]);
            assertTrue(result[1].contains("[subprocess_shell]"), result[1]);
            for (int i = 0; i < 2; i++) {
                assertTrue(result[i].contains("subprocess.run") && result[i].contains("loop.run_in_executor(None, ...)"), result[i]);
            }
            assertEquals("NotImplementedError", result[2]);
            assertEquals("NotImplementedError", result[3]);
            assertEquals("hello", result[4]);
            assertTheThreadRunsAnotherCoroutine(context);
        }
    }

    @Test
    void aContextWithoutThreadsRefusesThreadPoolsAndSubprocessesOnTheStandardLoopToo() throws Exception {
        // sockets, so asyncio's own selector loop drives the coroutine, but no threads
        Context context = Context.newBuilder(PYTHON)
            .allowHostAccess(HostAccess.ALL)
            .allowHostClassLookup(name -> true)
            .allowIO(IOAccess.ALL)
            .allowNativeAccess(true)
            .allowCreateProcess(true)
            .build();
        try {
            PythonAsyncioRuntime.asyncioHelper(context, "as_publisher");
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                from asyncio import unix_events
                from concurrent.futures import ThreadPoolExecutor
                async def offload():
                    loop = asyncio.get_running_loop()
                    try:
                        await loop.run_in_executor(ThreadPoolExecutor(), lambda: "ignored")
                    except NotImplementedError as error:
                        executor_error = str(error)
                    if unix_events.can_use_pidfd():
                        # asyncio watches the child process without a thread: the supported path runs it
                        child = await asyncio.create_subprocess_exec("echo", "hello", stdout=asyncio.subprocess.PIPE)
                        output, _ = await child.communicate()
                        subprocess_error = f"pidfd:{child.returncode}:{output.decode().strip()}"
                    else:
                        try:
                            await asyncio.create_subprocess_exec("echo", "hello", stdout=asyncio.subprocess.PIPE)
                        except NotImplementedError as error:
                            subprocess_error = str(error)
                    return type(loop).__name__ + "|" + executor_error + "|" + subprocess_error
                offload
                """).execute();

            String[] result = PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture()
                .get(30, TimeUnit.SECONDS).toString().split("\\|");

            assertNotEquals("_MicronautFallbackLoop", result[0]);
            assertTrue(result[1].contains("run_in_executor with a ThreadPoolExecutor"), result[1]);
            assertTrue(result[2].equals("pidfd:0:hello") || result[2].contains("the Python thread that watches the child process"), result[2]);
            assertTheThreadRunsAnotherCoroutine(context);
        } finally {
            PythonContextRegistry.unregisterContext(context);
            context.close(true);
        }
    }

    @Test
    void withoutAWorkingDefaultExecutorTheSubprocessErrorGivesNoAdvice() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            // no sockets and no threads, and no Micronaut blocking executor: run_in_executor(None, ...) cannot work
            String message = context.eval(PYTHON, """
                import asyncio
                import micronaut_asyncio
                def _probe_fails():
                    raise RuntimeError("the thread probe was started")
                # reporting the unsupported API never probes for threads
                micronaut_asyncio._can_start_python_threads = _probe_fails
                loop = micronaut_asyncio._new_fallback_loop(None)
                try:
                    loop.run_until_complete(loop.subprocess_exec(asyncio.SubprocessProtocol, "echo", "hello"))
                    message = "started"
                except NotImplementedError as error:
                    message = type(loop).__name__ + "|" + str(error)
                finally:
                    loop.close()
                message
                """).asString();

            assertTrue(message.startsWith("_MicronautFallbackLoop|"), message);
            assertTrue(message.contains("[subprocess_exec]"), message);
            assertFalse(message.contains("run_in_executor"), message);
        }
    }

    @Test
    void aSubprocessWatchedWithAPidfdNeedsNoThreadProbe() {
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        try {
            PythonAsyncioRuntime.asyncioHelper(context, "as_publisher");
            String result = context.eval(PYTHON, """
                import asyncio
                import micronaut_asyncio
                def _probe_fails():
                    raise RuntimeError("the thread probe was started")
                micronaut_asyncio._can_start_python_threads = _probe_fails
                micronaut_asyncio._can_use_pidfd = lambda: True
                async def started(*args, **kwargs):
                    return "started " + " ".join(args)
                subprocess_exec = micronaut_asyncio._thread_checked_subprocess("subprocess_exec", started, False)
                asyncio.run(subprocess_exec("echo", "hello"))
                """).asString();

            assertEquals("started echo hello", result);
        } finally {
            PythonContextRegistry.unregisterContext(context);
            context.close(true);
        }
    }

    @Test
    void aFailureOtherThanTheRefusalOfAThreadIsNotTakenForIt() {
        try (Context context = Context.newBuilder(PYTHON).build()) {
            Value failing = context.eval(PYTHON, """
                def start():
                    raise RuntimeError("transient")
                start
                """);

            // thrown, not a denial the module would keep for the context
            PolyglotException e = assertThrows(PolyglotException.class, () -> PythonAsyncioRuntime.canStartThreads(failing));
            assertTrue(e.getMessage().contains("transient"), e.getMessage());

            Value refused = context.eval(PYTHON, """
                import _thread
                def start():
                    _thread.start_new_thread(lambda: None, ())
                start
                """);
            assertFalse(PythonAsyncioRuntime.canStartThreads(refused));
        }
    }

    @Test
    void aContextThatAllowsThreadsKeepsThreadPools() throws Exception {
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        try {
            PythonAsyncioRuntime.asyncioHelper(context, "as_publisher");
            Value coroutine = context.eval(PYTHON, """
                import asyncio
                import threading
                from concurrent.futures import ThreadPoolExecutor
                async def offload():
                    with ThreadPoolExecutor(thread_name_prefix="custom-pool") as executor:
                        return await asyncio.get_running_loop().run_in_executor(executor, lambda: threading.current_thread().name)
                offload
                """).execute();

            Object result = PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(30, TimeUnit.SECONDS);

            assertTrue(result.toString().startsWith("custom-pool"), result.toString());
        } finally {
            PythonContextRegistry.unregisterContext(context);
            context.close(true);
        }
    }

    /**
     * A thread the context refused used to leave the running loop of the calling thread set, so the next
     * coroutine started on it waited for a loop nobody drives.
     */
    private static void assertTheThreadRunsAnotherCoroutine(Context context) throws Exception {
        Value coroutine = context.eval(PYTHON, """
            import asyncio
            async def next_one():
                await asyncio.sleep(0)
                return "next"
            next_one
            """).execute();
        assertEquals("next", PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(30, TimeUnit.SECONDS));
    }

    @Test
    void coroutineStartedOnNonBlockingThreadWithoutEventLoopDoesNotBlockIt() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            // the stage a client call on this very event loop would complete: only the event loop can complete it
            CompletableFuture<String> response = new CompletableFuture<>();
            Value target = context.eval(PYTHON, """
                class Target:
                    pass
                Target()
                """);
            PythonCoercion.putMember(target, "client", PythonCoercion.asyncMemberValue(target, new DeferredClient(response)));
            Value coroutine = context.eval(PYTHON, """
                import java
                Thread = java.type("java.lang.Thread")
                async def call(target):
                    return Thread.currentThread().getName() + "|" + await target.client.exchange()
                call
                """).execute(target);

            CompletableFuture<CompletionStage<?>> started = new CompletableFuture<>();
            NonBlockingThread eventLoop = new NonBlockingThread(() -> {
                started.complete(PythonAsyncioRuntime.toCompletionStage(coroutine));
                // the event loop goes on with its work, completing the response
                response.complete("response");
            });
            eventLoop.start();

            // driving the coroutine on the event loop thread would wait for a response that thread never sends
            CompletionStage<?> stage = started.get(10, TimeUnit.SECONDS);
            String[] result = stage.toCompletableFuture().get(10, TimeUnit.SECONDS).toString().split("\\|");
            assertNotEquals(eventLoop.getName(), result[0]);
            assertEquals("response", result[1]);
            eventLoop.join(TimeUnit.SECONDS.toMillis(10));
        }
    }

    @Test
    void cancellingAnOffloadedCoroutineKeepsItsPooledContextUntilTheCoroutineHasLeftIt() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            // a response that never comes: only a cancel ends the coroutine
            CompletableFuture<String> never = new CompletableFuture<>();
            CountDownLatch entered = new CountDownLatch(1);
            AtomicBoolean cancelled = new AtomicBoolean();
            AtomicBoolean release = new AtomicBoolean();
            AtomicBoolean finished = new AtomicBoolean();
            CompletionStage<?> stage = startOnNonBlockingThread(() -> pool.withLeasedContextUntilComplete(c -> {
                Value target = deferredTarget(c, never);
                Value coroutine = c.eval(PYTHON, """
                    import asyncio
                    async def call(target, entered, cancelled, release, finished):
                        try:
                            entered.countDown()
                            await target.client.exchange()
                        except asyncio.CancelledError:
                            cancelled.set(True)
                            # the coroutine still runs in its context after the cancel, until the test lets it go
                            while not release.get():
                                await asyncio.sleep(0.01)
                            finished.set(True)
                            raise
                    call
                    """).execute(target, entered, cancelled, release, finished);
                return PythonAsyncioRuntime.toCompletionStage(coroutine);
            }));
            assertTrue(entered.await(60, TimeUnit.SECONDS), "the coroutine did not start");
            assertEquals(0, pool.availableContextCount());

            assertTrue(stage.toCompletableFuture().cancel(true));
            awaitTrue(cancelled::get, "the cancel did not reach the coroutine");

            assertEquals(0, pool.availableContextCount(), "the context was lent again while the coroutine runs in it");
            release.set(true);
            awaitTrue(() -> pool.availableContextCount() == 1, "the context was not released once the coroutine finished");
            assertTrue(finished.get(), "the context was released before the coroutine finished");
        }
    }

    @Test
    void anOffloadedCoroutineHoldsTheContextItsCallerLeasedForIt() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            AtomicReference<Context> leased = new AtomicReference<>();
            AtomicReference<Context> seen = new AtomicReference<>();
            // the worker runs the coroutine for the caller, which has returned: host calls of the coroutine
            // get the context leased for it rather than one of their own
            Supplier<String> callback = () -> pool.withContext(inner -> {
                seen.set(inner);
                return Thread.currentThread().getName();
            });
            CompletionStage<?> stage = startOnNonBlockingThread(() -> pool.withLeasedContextUntilComplete(c -> {
                leased.set(c);
                Value coroutine = c.eval(PYTHON, """
                    async def call(callback):
                        return callback.get()
                    call
                    """).execute(callback);
                return PythonAsyncioRuntime.toCompletionStage(coroutine);
            }));

            String worker = stage.toCompletableFuture().get(60, TimeUnit.SECONDS).toString();
            assertNotEquals("test-event-loop", worker);
            assertEquals(leased.get(), seen.get(), "the coroutine's host call did not get the context leased for it");
            awaitTrue(() -> pool.availableContextCount() == 1, "the context was not released once the coroutine finished");
            assertEquals(0, pool.overflowContextCount());
        }
    }

    @Test
    void cancellingACoroutineWhoseWorkerIsQueuedKeepsItsPooledContextUntilTheWorkerHasRun() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1,
            "micronaut.executors.io.type", "fixed",
            "micronaut.executors.io.number-of-threads", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            ExecutorService io = applicationContext.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.IO));
            // the only blocking thread is busy: the worker of the coroutine waits in the queue
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch unblock = new CountDownLatch(1);
            io.execute(() -> {
                busy.countDown();
                try {
                    unblock.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(busy.await(10, TimeUnit.SECONDS));
            AtomicBoolean ran = new AtomicBoolean();
            CompletionStage<?> stage = startOnNonBlockingThread(() -> pool.withLeasedContextUntilComplete(c -> {
                Value coroutine = c.eval(PYTHON, """
                    async def call(ran):
                        ran.set(True)
                    call
                    """).execute(ran);
                return PythonAsyncioRuntime.toCompletionStage(coroutine);
            }));

            assertTrue(stage.toCompletableFuture().cancel(true));
            assertEquals(0, pool.availableContextCount(), "the context was lent again while the worker that enters it is queued");

            unblock.countDown();
            awaitTrue(() -> pool.availableContextCount() == 1, "the context was not released once the worker had run");
            assertFalse(ran.get(), "the worker ran a cancelled coroutine");
        }
    }

    @Test
    void aCancelReachesAnOffloadedCoroutineOfAClosingContext() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            CompletableFuture<String> never = new CompletableFuture<>();
            CountDownLatch entered = new CountDownLatch(1);
            AtomicBoolean cancelled = new AtomicBoolean();
            AtomicReference<Context> leased = new AtomicReference<>();
            CompletionStage<?> stage = startOnNonBlockingThread(() -> pool.withLeasedContextUntilComplete(c -> {
                leased.set(c);
                Value target = deferredTarget(c, never);
                Value coroutine = c.eval(PYTHON, """
                    import asyncio
                    async def call(target, entered, cancelled):
                        try:
                            entered.countDown()
                            await target.client.exchange()
                        except asyncio.CancelledError:
                            cancelled.set(True)
                            raise
                    call
                    """).execute(target, entered, cancelled);
                return PythonAsyncioRuntime.toCompletionStage(coroutine);
            }));
            assertTrue(entered.await(60, TimeUnit.SECONDS), "the coroutine did not start");

            // the context closes once idle: only the cancel can end the coroutine the worker waits for
            CountDownLatch closed = new CountDownLatch(1);
            PythonContextRegistry.closeWhenIdle(leased.get(), closed::countDown);
            assertTrue(stage.toCompletableFuture().cancel(true));

            assertTrue(closed.await(30, TimeUnit.SECONDS), "the close waits for a coroutine the cancel never reached");
            assertTrue(cancelled.get());
        }
    }

    @Test
    void aCompletedCoroutineOfAFallbackLoopNoLongerHoldsItsCancellation() throws Exception {
        Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        try {
            // a plain context has no GraalPy virtual file system: load the module from the classpath
            PythonAsyncioRuntime.asyncioHelper(context, "as_publisher");
            Value coroutine = context.eval(PYTHON, """
                async def one():
                    return 1
                one
                """).execute();

            CompletionStage<?> stage = PythonAsyncioRuntime.toCompletionStage(coroutine);

            assertEquals(1, ((Number) stage.toCompletableFuture().get(10, TimeUnit.SECONDS)).intValue());
            // the cancellation captures the task and its loop: kept, they would keep the context reachable
            assertFalse(((PythonAsyncioRuntime.PythonCompletableFuture) stage).holdsCancelCallback(),
                "the completed stage still holds the cancellation of its Python task");
        } finally {
            PythonContextRegistry.unregisterContext(context);
            context.close(true);
        }
    }

    private static CompletionStage<?> startOnNonBlockingThread(Supplier<CompletionStage<?>> start) throws Exception {
        CompletableFuture<CompletionStage<?>> started = new CompletableFuture<>();
        NonBlockingThread eventLoop = new NonBlockingThread(() -> {
            try {
                started.complete(start.get());
            } catch (Throwable e) {
                started.completeExceptionally(e);
            }
        });
        eventLoop.start();
        // generous: the first evaluation in a fresh pooled context is slow in the interpreted runtime
        CompletionStage<?> stage = started.get(60, TimeUnit.SECONDS);
        eventLoop.join(TimeUnit.SECONDS.toMillis(60));
        return stage;
    }

    private static Value deferredTarget(Context context, CompletableFuture<String> response) {
        Value target = context.eval(PYTHON, """
            class Target:
                pass
            Target()
            """);
        PythonCoercion.putMember(target, "client", PythonCoercion.asyncMemberValue(target, new DeferredClient(response)));
        return target;
    }

    private static void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    public static final class DeferredClient {
        private final CompletableFuture<String> response;

        DeferredClient(CompletableFuture<String> response) {
            this.response = response;
        }

        public CompletionStage<String> exchange() {
            return response;
        }
    }

    private static final class NonBlockingThread extends Thread implements NonBlocking {
        NonBlockingThread(Runnable runnable) {
            super(runnable, "test-event-loop");
        }
    }
}
