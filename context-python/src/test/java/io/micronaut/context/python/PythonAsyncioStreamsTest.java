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

import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protocol tests of {@code as_async_iterable} and {@code as_publisher}: demand, ordering,
 * cancellation, errors and the threads the Python side runs on.
 */
final class PythonAsyncioStreamsTest {

    @Test
    void demandAddedWhileTheDriverIsPublishedBeforeTheIncrementReachesItOnce() {
        // the adder reads no driver, then the driver is published and drains nothing, then the
        // adder counts its demand: the adder must pass it on itself
        assertDemandReachesTheDriverOnce(1);
    }

    @Test
    void demandAddedWhileTheDriverIsPublishedAfterTheIncrementReachesItOnce() {
        // the adder counts its demand, then the driver is published and drains it, then the adder
        // sees the driver: the demand must not be passed on a second time
        assertDemandReachesTheDriverOnce(2);
    }

    private static void assertDemandReachesTheDriverOnce(int publishOnRead) {
        String driver = "driver";
        List<Long> passed = new ArrayList<>();
        AtomicInteger reads = new AtomicInteger();
        // without a loop the creating thread publishes the driver concurrently with request(): this
        // handoff publishes it at a chosen read of the adder, the exact interleaving of the race. The
        // first read still sees no driver; a later read sees the one just published
        PythonAsyncioStreams.DemandHandoff<String> handoff = new PythonAsyncioStreams.DemandHandoff<>() {
            @Override
            String driver() {
                String seen = super.driver();
                if (reads.incrementAndGet() == publishOnRead) {
                    long pending = publish(driver);
                    if (pending > 0) {
                        passed.add(pending);
                    }
                    return publishOnRead == 1 ? seen : super.driver();
                }
                return seen;
            }
        };
        handoff.add(5, (current, total) -> {
            assertEquals(driver, current);
            passed.add(total);
        });
        assertEquals(List.of(5L), passed, "the driver received the requested total exactly once");
        assertEquals(driver, handoff.driver());
        handoff.add(3, (current, total) -> passed.add(total));
        assertEquals(List.of(5L, 3L), passed, "demand after publication goes straight to the driver");
    }

    private ThreadEventLoop eventLoop;
    private Context context;

    @BeforeEach
    void setUp() {
        eventLoop = new ThreadEventLoop();
        PythonAsyncioRuntime.setEventLoopProviders(List.of(() -> Optional.of(eventLoop)));
        context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        // a plain context has no GraalPy virtual file system: load the module from the classpath
        PythonAsyncioRuntime.asyncioHelper(context, "as_publisher");
    }

    @AfterEach
    void tearDown() throws Exception {
        PythonAsyncioRuntime.setEventLoopProviders(List.of());
        // stop the loop before the context: a callback still queued must not be entering a context
        // that is being closed under it
        eventLoop.close();
        context.close(true);
    }

    // ---- Java publisher -> Python async for ----

    @Test
    void asyncForConsumesAnOrderedStreamWithoutDropsOrDuplicates() throws Exception {
        context.getBindings(PYTHON).putMember("source", Flux.range(1, 1000));
        Object result = run("""
            from micronaut_asyncio import as_async_iterable
            async def consume():
                seen = []
                async with as_async_iterable(source) as items:
                    async for item in items:
                        seen.append(item)
                return seen
            consume()
            """);
        Value seen = Value.asValue(result);
        assertEquals(1000, seen.getArraySize());
        for (int i = 0; i < 1000; i++) {
            assertEquals(i + 1, seen.getArrayElement(i).asInt());
        }
    }

    @Test
    void everyIterationRequestsExactlyOneItemAndCallbacksRunOnTheLoop() throws Exception {
        ControllablePublisher publisher = new ControllablePublisher();
        context.getBindings(PYTHON).putMember("source", publisher);
        CompletionStage<?> stage = start("""
            import java
            from micronaut_asyncio import as_async_iterable
            Thread = java.type("java.lang.Thread")
            threads = []
            async def consume():
                items = as_async_iterable(source)
                first = await items.__anext__()
                threads.append(Thread.currentThread().getName())
                second = await items.__anext__()
                await items.aclose()
                return [first, second]
            consume()
            """);
        assertTrue(publisher.subscribed.await(5, TimeUnit.SECONDS), "the first __anext__ subscribes");
        publisher.awaitRequested(1);
        assertEquals(1, publisher.requested.get(), "one request per pending __anext__");
        publisher.emit("a");
        publisher.awaitRequested(2);
        publisher.emit("b");
        assertTrue(publisher.cancelled.await(5, TimeUnit.SECONDS), "aclose cancels the subscription");
        Value result = Value.asValue(stage.toCompletableFuture().get(10, TimeUnit.SECONDS));
        assertEquals("a", result.getArrayElement(0).asString());
        assertEquals("b", result.getArrayElement(1).asString());
        assertEquals(2, publisher.requested.get());
        String consumerThread = context.getBindings(PYTHON).getMember("threads").getArrayElement(0).asString();
        assertTrue(consumerThread.contains("python-stream-loop"), consumerThread);
    }

    @Test
    void breakingOutOfTheContextManagerCancelsUpstreamOnce() throws Exception {
        ControllablePublisher publisher = new ControllablePublisher();
        context.getBindings(PYTHON).putMember("source", publisher);
        CompletionStage<?> stage = start("""
            from micronaut_asyncio import as_async_iterable
            async def consume():
                async with as_async_iterable(source) as items:
                    async for item in items:
                        if item == "stop":
                            break
                return "done"
            consume()
            """);
        publisher.awaitRequested(1);
        publisher.emit("stop");
        assertEquals("done", stage.toCompletableFuture().get(10, TimeUnit.SECONDS));
        assertTrue(publisher.cancelled.await(5, TimeUnit.SECONDS));
        assertEquals(1, publisher.cancelCount.get());
        assertEquals(1, publisher.requested.get(), "no further request after the break");
    }

    @Test
    void completionAfterTheFinalItemEndsTheIterationAfterDrainingIt() throws Exception {
        Publisher<String> publisher = subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean emitted;

            @Override
            public void request(long n) {
                if (!emitted) {
                    emitted = true;
                    // the final item and the completion in one synchronous request
                    subscriber.onNext("last");
                    subscriber.onComplete();
                }
            }

            @Override
            public void cancel() {
                // nothing to release: the items were emitted synchronously
            }
        });
        context.getBindings(PYTHON).putMember("source", publisher);
        Object result = run("""
            from micronaut_asyncio import as_async_iterable
            async def consume():
                seen = []
                async for item in as_async_iterable(source):
                    seen.append(item)
                return seen
            consume()
            """);
        Value seen = Value.asValue(result);
        assertEquals(1, seen.getArraySize());
        assertEquals("last", seen.getArrayElement(0).asString());
    }

    @Test
    void emptyPublisherEndsTheIterationImmediately() throws Exception {
        context.getBindings(PYTHON).putMember("source", Flux.empty());
        Object result = run("""
            from micronaut_asyncio import as_async_iterable
            async def consume():
                count = 0
                async for item in as_async_iterable(source):
                    count += 1
                return count
            consume()
            """);
        assertEquals(0, Value.asValue(result).asInt());
    }

    @Test
    void publisherErrorSurfacesAsTheJavaException() throws Exception {
        context.getBindings(PYTHON).putMember("source", Flux.concat(Flux.just("one"), Flux.error(new IllegalStateException("upstream failed"))));
        Object result = run("""
            import java
            from micronaut_asyncio import as_async_iterable
            IllegalStateException = java.type("java.lang.IllegalStateException")
            async def consume():
                seen = []
                try:
                    async for item in as_async_iterable(source):
                        seen.append(item)
                except IllegalStateException as failure:
                    seen.append(failure.getMessage())
                return seen
            consume()
            """);
        Value seen = Value.asValue(result);
        assertEquals("one", seen.getArrayElement(0).asString());
        assertEquals("upstream failed", seen.getArrayElement(1).asString());
    }

    @Test
    void cancellingTheConsumerTaskDuringAnextCancelsTheSubscription() throws Exception {
        ControllablePublisher publisher = new ControllablePublisher();
        context.getBindings(PYTHON).putMember("source", publisher);
        Object result = run("""
            import asyncio
            from micronaut_asyncio import as_async_iterable
            async def consume():
                items = as_async_iterable(source)
                async def wait_for_item():
                    return await items.__anext__()
                task = asyncio.get_running_loop().create_task(wait_for_item())
                await asyncio.sleep(0.05)
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass
                return "cancelled=" + str(task.cancelled())
            consume()
            """);
        assertEquals("cancelled=True", result);
        assertTrue(publisher.cancelled.await(5, TimeUnit.SECONDS));
        assertEquals(1, publisher.cancelCount.get());
    }

    @Test
    void cancellingTheCoroutineStageCancelsTheSubscription() throws Exception {
        ControllablePublisher publisher = new ControllablePublisher();
        context.getBindings(PYTHON).putMember("source", publisher);
        CompletionStage<?> stage = start("""
            from micronaut_asyncio import as_async_iterable
            async def consume():
                async with as_async_iterable(source) as items:
                    async for item in items:
                        pass
            consume()
            """);
        publisher.awaitRequested(1);
        stage.toCompletableFuture().cancel(true);
        assertTrue(publisher.cancelled.await(5, TimeUnit.SECONDS), "a cancelled request cancels the stream");
    }

    @Test
    void aSecondItemForOneRequestIsRefusedAndCancelsThePublisher() throws Exception {
        // exactly the demand boundary: one request(1), two items. The second has no demand, so it is
        // refused rather than delivered or held.
        Value seen = Value.asValue(consumeOverflowing(2));

        assertEquals(2, seen.getArraySize(), seen.toString());
        assertEquals("one", seen.getArrayElement(0).asString());
        assertTrue(seen.getArrayElement(1).asString().contains("without demand"), seen.toString());
        assertTrue(context.getBindings(PYTHON).getMember("upstream_cancelled").asBoolean());
    }

    @Test
    void everyFurtherItemBeyondTheDemandIsRefusedToo() throws Exception {
        Value seen = Value.asValue(consumeOverflowing(3));

        assertEquals(2, seen.getArraySize(), seen.toString());
        assertEquals("one", seen.getArrayElement(0).asString());
        assertTrue(seen.getArrayElement(1).asString().contains("without demand"), seen.toString());
        assertTrue(context.getBindings(PYTHON).getMember("upstream_cancelled").asBoolean());
    }

    /**
     * Consume a publisher that answers its first {@code request(1)} with {@code items} items.
     *
     * @param items How many items the publisher emits for the single request
     * @return The values the iteration saw, the failure message last
     */
    private Object consumeOverflowing(int items) throws Exception {
        String[] names = {"one", "two", "three"};
        Publisher<String> misbehaving = subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean emitted;

            @Override
            public void request(long n) {
                if (!emitted) {
                    emitted = true;
                    for (int i = 0; i < items; i++) {
                        subscriber.onNext(names[i]);
                    }
                }
            }

            @Override
            public void cancel() {
                context.getBindings(PYTHON).putMember("upstream_cancelled", true);
            }
        });
        context.getBindings(PYTHON).putMember("source", misbehaving);
        return run("""
            import java
            from micronaut_asyncio import as_async_iterable
            IllegalStateException = java.type("java.lang.IllegalStateException")
            async def consume():
                seen = []
                try:
                    async for item in as_async_iterable(source):
                        seen.append(item)
                except IllegalStateException as failure:
                    seen.append(failure.getMessage())
                return seen
            consume()
            """);
    }

    @Test
    void overlappingAnextCallsAreRefused() throws Exception {
        ControllablePublisher publisher = new ControllablePublisher();
        context.getBindings(PYTHON).putMember("source", publisher);
        Object result = run("""
            import asyncio
            from micronaut_asyncio import as_async_iterable
            async def consume():
                items = as_async_iterable(source)
                first = asyncio.get_running_loop().create_task(items.__anext__())
                await asyncio.sleep(0)
                try:
                    await items.__anext__()
                    return "accepted"
                except RuntimeError as failure:
                    return str(failure)
                finally:
                    first.cancel()
            consume()
            """);
        assertTrue(result.toString().contains("previous __anext__ is still pending"), result.toString());
    }

    @Test
    void asyncIterableOutsideAnyLoopIsRefusedWithAClearMessage() {
        PythonAsyncioRuntime.setEventLoopProviders(List.of());
        context.getBindings(PYTHON).putMember("source", Flux.just("x"));
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, """
            from micronaut_asyncio import as_async_iterable
            as_async_iterable(source)
            """));
        assertTrue(failure.getMessage().contains("Micronaut asyncio runtime"), failure.getMessage());
    }

    @Test
    void asyncIterableRejectsAValueThatIsNotAPublisher() {
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, """
            from micronaut_asyncio import as_async_iterable
            as_async_iterable("not a publisher")
            """));
        assertTrue(failure.getMessage().contains("expects a Java Publisher"), failure.getMessage());
    }

    // ---- Python async generator -> Java publisher ----

    @Test
    void generatorPublisherDeliversAnOrderedStreamOnDemand() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def numbers():
                for value in range(1000):
                    yield value
            as_publisher(numbers)
            """);
        List<?> items = Flux.from(publisher).collectList().block(java.time.Duration.ofSeconds(30));
        assertNotNull(items);
        assertEquals(1000, items.size());
        for (int i = 0; i < 1000; i++) {
            assertEquals(i, ((Number) items.get(i)).intValue());
        }
        // the driver releases the execution after signalling completion, so it may still be unwinding
        awaitReleased();
    }

    @Test
    void aCallbackQueuedDuringAReadyStreamWithUnboundedDemandRunsBeforeTheStreamEnds() throws Exception {
        Publisher<?> publisher = publisher("""
            import asyncio
            from micronaut_asyncio import as_publisher
            produced = []
            seen_by_callback = []
            async def ready():
                # queued on the loop before the first item: it must not wait for the whole stream
                asyncio.get_running_loop().call_soon(lambda: seen_by_callback.append(len(produced)))
                for value in range(1000):
                    produced.append(value)
                    yield value
            as_publisher(ready)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        assertTrue(probe.subscribed.await(5, TimeUnit.SECONDS));
        probe.subscription.request(Long.MAX_VALUE);
        assertTrue(probe.terminated.await(30, TimeUnit.SECONDS));
        assertTrue(probe.completed.get());
        assertEquals(1000, probe.items.size());
        awaitReleased();
        Value seen = context.getBindings(PYTHON).getMember("seen_by_callback");
        assertEquals(1, seen.getArraySize());
        int producedBeforeCallback = seen.getArrayElement(0).asInt();
        assertTrue(producedBeforeCallback < 1000, "the queued callback waited for the whole ready stream");
    }

    @Test
    void zeroDemandNeverAdvancesTheGeneratorAndIncrementalDemandProducesExactlyThatMany() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            advances = []
            async def numbers():
                value = 0
                while True:
                    advances.append(value)
                    yield value
                    value += 1
            as_publisher(numbers)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        assertTrue(probe.subscribed.await(5, TimeUnit.SECONDS));
        Thread.sleep(100);
        assertEquals(0, advances(), "no demand, no advance");
        assertEquals(0, probe.items.size());

        probe.subscription.request(2);
        probe.awaitItems(2);
        Thread.sleep(100);
        assertEquals(2, advances(), "exactly the requested number of advances");
        assertEquals(List.of(0, 1), probe.intItems());

        probe.subscription.request(3);
        probe.awaitItems(5);
        Thread.sleep(100);
        assertEquals(5, advances());
        assertEquals(List.of(0, 1, 2, 3, 4), probe.intItems());
        assertFalse(probe.completed.get());
        assertEquals(1, activeExecutions(), "an open stream is an active execution");

        probe.subscription.cancel();
        awaitReleased();
        assertEquals(0, activeExecutions());
    }

    @Test
    void cancellationRunsTheGeneratorsFinallyBlockAndReleasesTheStream() throws Exception {
        Publisher<?> publisher = publisher("""
            import asyncio
            from micronaut_asyncio import as_publisher
            events = []
            async def slow():
                try:
                    yield "first"
                    events.append("awaiting")
                    await asyncio.sleep(30)
                    yield "never"
                finally:
                    events.append("finally")
            as_publisher(slow)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(2);
        probe.awaitItems(1);
        awaitEvent("awaiting");
        probe.subscription.cancel();
        awaitEvent("finally");
        awaitReleased();
        assertEquals(List.of("first"), probe.items);
        assertFalse(probe.completed.get());
        assertNull(probe.error.get());
    }

    @Test
    void exhaustionCompletesOnceAndTheGeneratorCleansUp() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            events = []
            async def two():
                try:
                    yield "a"
                    yield "b"
                finally:
                    events.append("finally")
            as_publisher(two)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(Long.MAX_VALUE);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(List.of("a", "b"), probe.items);
        assertTrue(probe.completed.get());
        assertEquals(1, probe.completions.get());
        awaitEvent("finally");
        awaitReleased();
    }

    @Test
    void aFailingGeneratorSignalsOnErrorWithThePythonFailure() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def failing():
                yield "a"
                raise ValueError("generator failed")
            as_publisher(failing)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(10);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(List.of("a"), probe.items);
        Throwable error = probe.error.get();
        assertInstanceOf(PolyglotException.class, error);
        assertTrue(error.getMessage().contains("generator failed"), error.getMessage());
        assertTrue(((PolyglotException) error).isGuestException());
        awaitReleased();
    }

    @Test
    void aJavaExceptionRaisedInTheGeneratorKeepsItsType() throws Exception {
        context.getBindings(PYTHON).putMember("failure", new IllegalStateException("java failure"));
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def failing():
                yield "a"
                raise failure
            as_publisher(failing)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(10);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        Throwable error = probe.error.get();
        assertInstanceOf(IllegalStateException.class, error);
        assertEquals("java failure", error.getMessage());
    }

    @Test
    void aNoneElementFailsTheStreamAndClosesTheGenerator() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            events = []
            async def nulls():
                try:
                    yield "a"
                    yield None
                    yield "c"
                finally:
                    events.append("finally")
            as_publisher(nulls)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(10);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(List.of("a"), probe.items);
        Throwable error = probe.error.get();
        assertNotNull(error);
        assertTrue(error.getMessage().contains("yielded None"), error.getMessage());
        awaitEvent("finally");
        awaitReleased();
    }

    @Test
    void nonPositiveDemandIsAReactiveStreamsViolation() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            advances = []
            async def numbers():
                advances.append(1)
                yield 1
            as_publisher(numbers)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(0);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalArgumentException.class, probe.error.get());
        assertTrue(probe.error.get().getMessage().contains("3.9"));
        Thread.sleep(100);
        assertEquals(0, advances());
        awaitReleased();
    }

    @Test
    void aViolationFromAnotherThreadIsNotSignalledWhileAnElementIsBeingDelivered() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def numbers():
                value = 0
                while True:
                    yield value
                    value += 1
            as_publisher(numbers)
            """);
        CountDownLatch inOnNext = new CountDownLatch(1);
        CountDownLatch releaseOnNext = new CountDownLatch(1);
        AtomicInteger inSignal = new AtomicInteger();
        AtomicInteger maxInSignal = new AtomicInteger();
        ProbeSubscriber probe = new ProbeSubscriber() {
            @Override
            public void onNext(Object item) {
                maxInSignal.accumulateAndGet(inSignal.incrementAndGet(), Math::max);
                try {
                    inOnNext.countDown();
                    releaseOnNext.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    super.onNext(item);
                    inSignal.decrementAndGet();
                }
            }

            @Override
            public void onError(Throwable throwable) {
                maxInSignal.accumulateAndGet(inSignal.incrementAndGet(), Math::max);
                super.onError(throwable);
                inSignal.decrementAndGet();
            }
        };
        publisher.subscribe(probe);
        probe.subscription.request(1);
        assertTrue(inOnNext.await(10, TimeUnit.SECONDS));

        // Reactive Streams 1.3: the failure waits for the element being delivered on the loop
        probe.subscription.request(0);
        assertEquals(1, probe.terminated.getCount(), "onError was signalled while onNext runs");
        releaseOnNext.countDown();

        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalArgumentException.class, probe.error.get());
        assertEquals(1, maxInSignal.get(), "signals overlapped");
        assertEquals(List.of(0), probe.intItems());
        awaitReleased();
    }

    @Test
    void aViolationFromAnotherThreadIsNotSignalledWhileOnSubscribeRuns() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def numbers():
                value = 0
                while True:
                    yield value
                    value += 1
            as_publisher(numbers)
            """);
        AtomicInteger inSignal = new AtomicInteger();
        AtomicInteger maxInSignal = new AtomicInteger();
        ProbeSubscriber probe = new ProbeSubscriber() {
            @Override
            public void onSubscribe(Subscription subscription) {
                maxInSignal.accumulateAndGet(inSignal.incrementAndGet(), Math::max);
                try {
                    // the subscriber hands the subscription to another thread before onSubscribe returns
                    Thread other = new Thread(() -> subscription.request(0));
                    other.start();
                    other.join(TimeUnit.SECONDS.toMillis(10));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    super.onSubscribe(subscription);
                    inSignal.decrementAndGet();
                }
            }

            @Override
            public void onError(Throwable throwable) {
                maxInSignal.accumulateAndGet(inSignal.incrementAndGet(), Math::max);
                super.onError(throwable);
                inSignal.decrementAndGet();
            }
        };
        publisher.subscribe(probe);

        // Reactive Streams 1.3: onError waits for onSubscribe to return
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalArgumentException.class, probe.error.get());
        assertEquals(1, maxInSignal.get(), "onError was signalled while onSubscribe runs");
        awaitReleased();
    }

    @Test
    void theIteratorFactoryRunsInThePropagatedContextOfAPlainSubscriber() throws Exception {
        bindContextualClient();
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            def values():
                # a synchronous factory reading the context, as __anext__ does
                element = target.client.propagatedElement()
                async def generate():
                    yield element
                return generate()
            as_publisher(values)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new TestElement("E3")).propagate()) {
            publisher.subscribe(probe);
        }
        probe.subscription.request(10);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertNull(probe.error.get());
        assertEquals(List.of("E3"), probe.items);
        awaitReleased();
    }

    @Test
    void theGeneratorAwaitsPublishersInTheReactorContextOfTheSubscriber() throws Exception {
        bindContextualClient();
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def values():
                yield await target.client.transaction()
                yield target.client.propagatedElement()
            as_publisher(values)
            """);
        PropagatedContext propagatedContext = PropagatedContext.empty().plus(new TestElement("E1"));
        List<?> items = Flux.from(publisher)
            .contextWrite(ctx -> ReactorPropagation.addPropagatedContext(ctx.put("tx", "T1"), propagatedContext))
            .collectList()
            .block(java.time.Duration.ofSeconds(10));
        assertEquals(List.of("T1", "E1"), items);
        awaitReleased();
    }

    @Test
    void theGeneratorRunsInThePropagatedContextOfAPlainSubscriber() throws Exception {
        bindContextualClient();
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def values():
                yield target.client.propagatedElement()
                yield await target.client.transaction()
            as_publisher(values)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new TestElement("E2")).propagate()) {
            publisher.subscribe(probe);
        }
        probe.subscription.request(10);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertNull(probe.error.get());
        assertEquals(List.of("E2", "none"), probe.items);
        awaitReleased();
    }

    @Test
    void demandSaturatesInsteadOfOverflowing() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def three():
                yield 1
                yield 2
                yield 3
            as_publisher(three)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(Long.MAX_VALUE);
        probe.subscription.request(Long.MAX_VALUE);
        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(List.of(1, 2, 3), probe.intItems());
        assertTrue(probe.completed.get());
    }

    @Test
    void eachSubscriptionGetsItsOwnGeneratorInstance() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            created = []
            async def numbers():
                created.append(len(created))
                yield len(created)
                yield len(created)
            as_publisher(numbers)
            """);
        ProbeSubscriber first = new ProbeSubscriber();
        ProbeSubscriber second = new ProbeSubscriber();
        publisher.subscribe(first);
        publisher.subscribe(second);
        first.subscription.request(10);
        second.subscription.request(10);
        assertTrue(first.terminated.await(10, TimeUnit.SECONDS));
        assertTrue(second.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(2, first.items.size());
        assertEquals(2, second.items.size());
        assertEquals(2, context.getBindings(PYTHON).getMember("created").getArraySize());
    }

    @Test
    void anAsyncIteratorObjectCanBeSubscribedToOnce() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            async def numbers():
                yield 1
            as_publisher(numbers())
            """);
        ProbeSubscriber first = new ProbeSubscriber();
        publisher.subscribe(first);
        first.subscription.request(10);
        assertTrue(first.terminated.await(10, TimeUnit.SECONDS));
        assertEquals(List.of(1), first.intItems());
        ProbeSubscriber second = new ProbeSubscriber();
        publisher.subscribe(second);
        second.subscription.request(1);
        assertTrue(second.terminated.await(10, TimeUnit.SECONDS));
        assertNotNull(second.error.get());
        assertTrue(second.error.get().getMessage().contains("subscribed to once"), second.error.get().getMessage());
    }

    @Test
    void subscriberCancellingFromOnNextStopsTheGenerator() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            advances = []
            async def numbers():
                value = 0
                while True:
                    advances.append(value)
                    yield value
                    value += 1
            as_publisher(numbers)
            """);
        ProbeSubscriber probe = new ProbeSubscriber() {
            @Override
            public void onNext(Object item) {
                super.onNext(item);
                subscription.cancel();
            }
        };
        publisher.subscribe(probe);
        probe.subscription.request(Long.MAX_VALUE);
        probe.awaitItems(1);
        awaitReleased();
        Thread.sleep(100);
        assertEquals(List.of(0), probe.intItems());
        assertEquals(1, advances());
    }

    @Test
    void theGeneratorRunsOnTheEventLoopThreadEvenWhenSubscribedElsewhere() throws Exception {
        Publisher<?> publisher = publisher("""
            import java
            from micronaut_asyncio import as_publisher
            Thread = java.type("java.lang.Thread")
            async def names():
                yield Thread.currentThread().getName()
            as_publisher(names)
            """);
        AtomicReference<Object> item = new AtomicReference<>();
        Thread subscribing = new Thread(() -> item.set(Flux.from(publisher).blockFirst(java.time.Duration.ofSeconds(10))), "subscriber-thread");
        subscribing.start();
        subscribing.join(TimeUnit.SECONDS.toMillis(15));
        assertNotNull(item.get());
        assertTrue(item.get().toString().contains("python-stream-loop"), item.get().toString());
    }

    @Test
    void asPublisherOutsideAnyLoopIsRefusedWithAClearMessage() {
        PythonAsyncioRuntime.setEventLoopProviders(List.of());
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, """
            from micronaut_asyncio import as_publisher
            async def numbers():
                yield 1
            as_publisher(numbers)
            """));
        assertTrue(failure.getMessage().contains("Micronaut asyncio runtime"), failure.getMessage());
    }

    @Test
    void asPublisherRejectsASynchronousGenerator() {
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, """
            from micronaut_asyncio import as_publisher
            def numbers():
                yield 1
            as_publisher(numbers())
            """));
        assertTrue(failure.getMessage().contains("async generator function or an async iterable"), failure.getMessage());
    }

    @Test
    void toPublisherExposesAnAsyncGeneratorObjectReturnedByABridgeMethod() throws Exception {
        Value generator = context.eval(PYTHON, """
            async def numbers():
                yield "x"
                yield "y"
            numbers()
            """);
        Publisher<?> publisher = PythonAsyncioRuntime.generatorToPublisher(generator);
        List<?> items = Flux.from(publisher).collectList().block(java.time.Duration.ofSeconds(10));
        assertEquals(List.of("x", "y"), items);
    }

    @Test
    void streamsRoundTripBetweenTheTwoDirections() throws Exception {
        Value make = context.eval(PYTHON, """
            from micronaut_asyncio import as_publisher, as_async_iterable
            async def doubled(source):
                async with as_async_iterable(source) as items:
                    async for item in items:
                        yield item * 2
            def make(source):
                return as_publisher(lambda: doubled(source))
            make
            """);
        Publisher<?> doubled = make.execute(Flux.range(1, 5)).asHostObject();
        List<?> items = Flux.from(doubled).collectList().block(java.time.Duration.ofSeconds(10));
        assertNotNull(items);
        assertEquals(List.of(2, 4, 6, 8, 10), items.stream().map(item -> ((Number) item).intValue()).toList());
        awaitReleased();
    }

    @Test
    void aStreamWhoseContextStartsClosingFailsAndReleasesItsLease() throws Exception {
        ProbeSubscriber probe = pausedGeneratorAfterFirstItem();
        CountDownLatch idle = new CountDownLatch(1);
        PythonContextRegistry.closeWhenIdle(context, idle::countDown);

        // the context refuses the frame this demand needs: no Python of the stream can run again
        probe.subscription.request(1);

        assertTrue(probe.terminated.await(10, TimeUnit.SECONDS), "the stream did not terminate");
        assertNotNull(probe.error.get());
        assertTrue(idle.await(10, TimeUnit.SECONDS), "the close-when-idle gate never ran: the lease outlived the stream");
        assertEquals(0, activeExecutions());
    }

    @Test
    void cancellingAStreamWhoseContextIsClosingReleasesItsLease() throws Exception {
        ProbeSubscriber probe = pausedGeneratorAfterFirstItem();
        CountDownLatch idle = new CountDownLatch(1);
        PythonContextRegistry.closeWhenIdle(context, idle::countDown);

        probe.subscription.cancel();

        assertTrue(idle.await(10, TimeUnit.SECONDS), "the close-when-idle gate never ran after a cancellation");
        assertEquals(0, activeExecutions());
        assertFalse(probe.completed.get());
    }

    @Test
    void cancellingAQueuedAdvanceAfterTheFirstItemClosesTheGeneratorAndReleasesTheStream() throws Exception {
        Publisher<?> publisher = publisher("""
            from micronaut_asyncio import as_publisher
            events = []
            async def two():
                try:
                    yield "first"
                    events.append("advanced")
                    yield "second"
                finally:
                    events.append("finally")
            as_publisher(two)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(1);
        probe.awaitItems(1);

        // hold the loop so the second request and the cancel queue behind each other: the request
        // creates the advance, and the cancel reaches it before its first step
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        eventLoop.execute(() -> {
            holding.countDown();
            try {
                resume.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(holding.await(10, TimeUnit.SECONDS));
        probe.subscription.request(1);
        probe.subscription.cancel();
        resume.countDown();

        awaitEvent("finally");
        awaitReleased();
        assertEquals(List.of("first"), probe.items);
        assertFalse(probe.completed.get());
        assertNull(probe.error.get());
        assertFalse(context.getBindings(PYTHON).getMember("events").toString().contains("advanced"),
            "the cancelled advance stepped the generator");
    }

    /**
     * A subscribed generator that produced one item and is suspended, holding its context's execution.
     *
     * @return The probe, subscribed and holding one item
     */
    private ProbeSubscriber pausedGeneratorAfterFirstItem() throws Exception {
        Publisher<?> publisher = publisher("""
            import asyncio
            from micronaut_asyncio import as_publisher
            async def paused():
                yield "first"
                await asyncio.sleep(30)
                yield "never"
            as_publisher(paused)
            """);
        ProbeSubscriber probe = new ProbeSubscriber();
        publisher.subscribe(probe);
        probe.subscription.request(1);
        probe.awaitItems(1);
        assertEquals(1, activeExecutions(), "an open stream holds an execution of its context");
        return probe;
    }

    // ---- helpers ----

    private Object run(String source) throws Exception {
        try {
            return start(source).toCompletableFuture().get(20, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private CompletionStage<?> start(String source) {
        Value coroutine = context.eval(PYTHON, source);
        return PythonAsyncioRuntime.toCompletionStage(coroutine);
    }

    private Publisher<?> publisher(String source) {
        return context.eval(PYTHON, source).asHostObject();
    }

    private void bindContextualClient() {
        Value target = context.eval(PYTHON, """
            class Target:
                pass
            Target()
            """);
        PythonCoercion.putMember(target, "client", PythonCoercion.asyncMemberValue(target, new ContextualClient()));
        context.getBindings(PYTHON).putMember("target", target);
    }

    private int advances() {
        return (int) context.getBindings(PYTHON).getMember("advances").getArraySize();
    }

    private void awaitEvent(String event) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Value events = context.getBindings(PYTHON).getMember("events");
            for (int i = 0; i < events.getArraySize(); i++) {
                if (event.equals(events.getArrayElement(i).asString())) {
                    return;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Event [" + event + "] did not happen: " + context.getBindings(PYTHON).getMember("events"));
    }

    private int activeExecutions() {
        return PythonContextRegistry.activeExecutions(context);
    }

    private void awaitReleased() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (activeExecutions() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(0, activeExecutions(), "the stream did not release its execution");
    }

    public record TestElement(String name) implements PropagatedContextElement {
    }

    /**
     * Members whose results read the Reactor context of their subscriber or the propagated context of the caller.
     */
    public static final class ContextualClient {

        public Mono<String> transaction() {
            return Mono.deferContextual(ctx -> Mono.just(ctx.getOrDefault("tx", "none")));
        }

        public String propagatedElement() {
            return PropagatedContext.getOrEmpty().find(TestElement.class).map(TestElement::name).orElse("none");
        }
    }

    /**
     * A publisher the test drives by hand: it records demand and cancellation and emits on request.
     */
    private static final class ControllablePublisher implements Publisher<Object> {
        final CountDownLatch subscribed = new CountDownLatch(1);
        final CountDownLatch cancelled = new CountDownLatch(1);
        final AtomicInteger cancelCount = new AtomicInteger();
        final AtomicLong requested = new AtomicLong();
        private volatile Subscriber<? super Object> subscriber;

        @Override
        public void subscribe(Subscriber<? super Object> subscriber) {
            this.subscriber = subscriber;
            subscriber.onSubscribe(new Subscription() {
                @Override
                public void request(long n) {
                    requested.addAndGet(n);
                }

                @Override
                public void cancel() {
                    cancelCount.incrementAndGet();
                    cancelled.countDown();
                }
            });
            subscribed.countDown();
        }

        void emit(Object item) {
            subscriber.onNext(item);
        }

        void awaitRequested(long expected) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (requested.get() < expected && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertTrue(requested.get() >= expected, "expected " + expected + " requests, saw " + requested.get());
        }
    }

    private static class ProbeSubscriber implements Subscriber<Object> {
        final List<Object> items = new CopyOnWriteArrayList<>();
        final CountDownLatch subscribed = new CountDownLatch(1);
        final CountDownLatch terminated = new CountDownLatch(1);
        final AtomicBoolean completed = new AtomicBoolean();
        final AtomicInteger completions = new AtomicInteger();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        volatile Subscription subscription;

        @Override
        public void onSubscribe(Subscription subscription) {
            this.subscription = subscription;
            subscribed.countDown();
        }

        @Override
        public void onNext(Object item) {
            items.add(item);
        }

        @Override
        public void onError(Throwable throwable) {
            error.set(throwable);
            terminated.countDown();
        }

        @Override
        public void onComplete() {
            completed.set(true);
            completions.incrementAndGet();
            terminated.countDown();
        }

        List<Integer> intItems() {
            List<Integer> result = new ArrayList<>();
            for (Object item : items) {
                result.add(((Number) item).intValue());
            }
            return result;
        }

        void awaitItems(int count) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (items.size() < count && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(count, items.size(), "items: " + items);
        }
    }

    /**
     * A real single-threaded loop: signals from other threads must be marshalled onto it.
     */
    private static final class ThreadEventLoop implements PythonEventLoop, AutoCloseable {
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> new Thread(runnable, "python-stream-loop"));
        private volatile Thread thread;

        ThreadEventLoop() {
            CompletableFuture<Void> started = new CompletableFuture<>();
            executor.execute(() -> {
                thread = Thread.currentThread();
                started.complete(null);
            });
            started.join();
        }

        @Override
        public boolean inEventLoop() {
            return Thread.currentThread() == thread;
        }

        @Override
        public void execute(Runnable runnable) {
            executor.execute(runnable);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable runnable, long delay, TimeUnit unit) {
            return executor.schedule(runnable, delay, unit);
        }

        @Override
        public double time() {
            return System.nanoTime() / 1_000_000_000.0d;
        }

        @Override
        public void close() throws InterruptedException {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "the loop thread did not stop");
        }
    }
}
