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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pooled bean's instances are released when their context closes.
 *
 * <p>The references run both ways, which is why this needs a test rather than an argument: a stored
 * instance reaches its holder through the host-object back-reference, and a holder reaches every
 * context it has served because a {@code Value} holds its own {@code Context}. So a weak key never
 * fires whichever way round the map is put, and two earlier versions of this class leaked in
 * opposite directions -- one pinning every context a long-lived bean had served, the other
 * accumulating an entry per context for prototype beans. Neither was visible without looking.
 */
class PythonPooledInstanceLifetimeTest {

    @Test
    void closingAContextReleasesItsInstance() {
        try (Context first = Context.create(); Context second = Context.create()) {
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", context -> context.asValue("instance")
            );

            holder.in(first);
            holder.in(second);
            assertEquals(2, holder.contextCount(), "each context should have its own instance");

            PythonContextRegistry.unregisterContext(first);
            assertEquals(1, holder.contextCount(), "the closed context's instance was not released");

            PythonContextRegistry.unregisterContext(second);
            assertEquals(0, holder.contextCount(), "the second context's instance was not released");
        }
    }

    @Test
    void anInstanceIsResolvedOncePerContext() {
        try (Context context = Context.create()) {
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> ctx.asValue("instance")
            );

            assertEquals(holder.in(context), holder.in(context), "the instance should be cached");
            assertEquals(1, holder.contextCount());

            PythonContextRegistry.unregisterContext(context);
        }
    }

    @Test
    void anInstanceBuiltAcrossAResetIsNotKeptForTheStateCreatedSince() {
        try (Context context = Context.create()) {
            AtomicInteger constructed = new AtomicInteger();
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> {
                    Value value = ctx.asValue("instance " + constructed.incrementAndGet());
                    if (constructed.get() == 1) {
                        // the context is reset after the factory has built its first value and before it is published
                        PythonContextRegistry.unregisterContext(ctx);
                    }
                    return value;
                }
            );

            holder.in(context);
            Value next = holder.in(context);

            assertEquals(2, constructed.get(), "the value built for the dropped state was kept for the new one");
            assertEquals("instance 2", next.asString());
            assertEquals(next, holder.in(context), "the fresh instance should be cached");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void aLatePublisherOfADroppedStateLeavesTheReplacementInPlace() {
        try (Context context = Context.create()) {
            AtomicInteger constructed = new AtomicInteger();
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> ctx.asValue("instance " + constructed.incrementAndGet())
            );
            // the old publisher stored its instance and registered with the state of the time
            PythonContextRegistry.ContextState dropped = PythonContextRegistry.state(context);
            holder.in(context);
            PythonPooledInstance.Publication first = holder.publication(context);
            // the context is reset before that publisher checks the state: clear() forgets the instance, and
            // another thread publishes a replacement into the state created since
            PythonContextRegistry.unregisterContext(context);
            Value replacement = holder.in(context);
            assertEquals(2, constructed.get());

            // the old publisher resumes and sees its state dropped
            holder.releaseIfDropped(dropped, context, Objects.requireNonNull(first));

            assertEquals(replacement, holder.in(context), "the replacement was evicted");
            assertEquals(2, constructed.get(), "the bean was constructed again");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void aLatePublisherOfADroppedStateLeavesAReplacementOfTheSameValueInPlace() {
        try (Context context = Context.create()) {
            AtomicInteger constructed = new AtomicInteger();
            // a factory may hand out the same value again after a reset, such as one it caches
            Value shared = context.asValue("instance");
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> {
                    constructed.incrementAndGet();
                    return shared;
                }
            );
            PythonContextRegistry.ContextState dropped = PythonContextRegistry.state(context);
            holder.in(context);
            PythonPooledInstance.Publication first = holder.publication(context);
            PythonContextRegistry.unregisterContext(context);
            holder.in(context);
            assertEquals(2, constructed.get());

            holder.releaseIfDropped(dropped, context, Objects.requireNonNull(first));

            assertEquals(shared, holder.in(context));
            assertEquals(2, constructed.get(), "the replacement was evicted and the bean constructed a third time");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void aCallerAfterAResetIsNotHandedTheInstanceALatePublisherStored() {
        try (Context context = Context.create()) {
            AtomicInteger constructed = new AtomicInteger();
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> ctx.asValue("instance " + constructed.incrementAndGet())
            );
            // the old publisher built its instance and looked up the state of the time
            PythonContextRegistry.ContextState dropped = PythonContextRegistry.state(context);
            Value stale = context.asValue("stale");
            PythonPooledInstance.Publication late = new PythonPooledInstance.Publication(stale, dropped);
            // the context is reset before that publisher stores the instance
            PythonContextRegistry.unregisterContext(context);
            // the old publisher stores it: nothing is in the way, and clear() ran before, so nothing will forget it
            assertSame(late, holder.store(context, late));

            // a caller that starts after the reset reads the holder before the old publisher releases its entry
            Value fresh = holder.in(context);
            assertNotEquals(stale, fresh, "a caller after the reset was handed the instance of the dropped state");
            assertEquals(1, constructed.get());

            // the old publisher resumes, sees its state dropped and releases its own entry, which is gone already
            holder.releaseIfDropped(dropped, context, late);

            assertEquals(fresh, holder.in(context), "the replacement was evicted");
            assertEquals(1, constructed.get(), "the bean was constructed again");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void aPublisherAfterAResetDoesNotDeferToTheInstanceALatePublisherStored() {
        try (Context context = Context.create()) {
            PythonContextRegistry.ContextState dropped = PythonContextRegistry.state(context);
            Value stale = context.asValue("stale");
            PythonPooledInstance.Publication late = new PythonPooledInstance.Publication(stale, dropped);
            PythonContextRegistry.unregisterContext(context);
            AtomicReference<PythonPooledInstance> self = new AtomicReference<>();
            AtomicInteger constructed = new AtomicInteger();
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> {
                    // the caller after the reset found nothing and builds its instance; meanwhile the old
                    // publisher stores its own, so the caller's store collides with it
                    PythonPooledInstance h = Objects.requireNonNull(self.get());
                    assertSame(late, h.store(ctx, late));
                    return ctx.asValue("instance " + constructed.incrementAndGet());
                }
            );
            self.set(holder);

            Value fresh = holder.in(context);
            assertNotEquals(stale, fresh, "a publisher after the reset deferred to the instance of the dropped state");
            PythonPooledInstance.Publication stored = Objects.requireNonNull(holder.publication(context));
            assertSame(fresh, stored.value);
            assertSame(PythonContextRegistry.existingState(context), stored.state);

            holder.releaseIfDropped(dropped, context, late);

            assertEquals(fresh, holder.in(context), "the replacement was evicted");
            assertEquals(1, constructed.get(), "the bean was constructed again");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void aTeardownThatForgetsLateLeavesTheReplacementInPlace() {
        try (Context context = Context.create()) {
            AtomicInteger constructed = new AtomicInteger();
            PythonPooledInstance holder = PythonPooledInstance.producedBy(
                "Test", ctx -> ctx.asValue("instance " + constructed.incrementAndGet())
            );
            // the instance is published into the state of the time, whose teardown snapshots the holders
            PythonContextRegistry.ContextState dropped = PythonContextRegistry.state(context);
            holder.in(context);
            // the state is dropped and its instance released; another caller publishes a replacement into the
            // state created since, all before the teardown of the dropped state reaches this holder
            PythonContextRegistry.unregisterContext(context);
            Value replacement = holder.in(context);
            assertEquals(2, constructed.get());

            // the teardown resumes and forgets what the dropped state published, which is no longer there
            holder.forget(context, dropped);

            assertEquals(replacement, holder.in(context), "the teardown evicted the replacement");
            assertEquals(2, constructed.get(), "the bean was constructed a third time");
            PythonContextRegistry.unregisterContext(context);
            assertEquals(0, holder.contextCount());
        }
    }

    @Test
    void instancesPublishedConcurrentlyAreAllReleasedWhenTheContextCloses() throws Exception {
        int threads = 16;
        int holders = 64;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 200; round++) {
                try (Context context = Context.create()) {
                    List<PythonPooledInstance> published = new ArrayList<>();
                    for (int i = 0; i < holders; i++) {
                        published.add(PythonPooledInstance.producedBy("Test", ctx -> ctx.asValue("instance")));
                    }
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<?>> workers = new ArrayList<>();
                    for (int t = 0; t < threads; t++) {
                        int offset = t;
                        workers.add(executor.submit(() -> {
                            start.await();
                            // each thread publishes the holders in another order, so the adds to the context's set overlap
                            for (int i = 0; i < holders; i++) {
                                published.get((i + offset * 7) % holders).in(context);
                            }
                            return null;
                        }));
                    }
                    start.countDown();
                    for (Future<?> worker : workers) {
                        worker.get(1, TimeUnit.MINUTES);
                    }

                    PythonContextRegistry.unregisterContext(context);
                    for (PythonPooledInstance holder : published) {
                        assertEquals(0, holder.contextCount(), "round " + round + ": a holder published concurrently kept the instance of the closed context");
                    }
                }
            }
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(1, TimeUnit.MINUTES));
        }
    }

    @Test
    void anInstancePublishedWhileTheContextIsUnregisteredIsNotKeptUntracked() throws Exception {
        int threads = 8;
        int holders = 32;
        ExecutorService executor = Executors.newFixedThreadPool(threads + 1);
        try {
            for (int round = 0; round < 200; round++) {
                try (Context context = Context.create()) {
                    PythonContextRegistry.state(context);
                    List<PythonPooledInstance> published = new ArrayList<>();
                    for (int i = 0; i < holders; i++) {
                        published.add(PythonPooledInstance.producedBy("Test", ctx -> ctx.asValue("instance")));
                    }
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<?>> workers = new ArrayList<>();
                    for (int t = 0; t < threads; t++) {
                        int offset = t;
                        workers.add(executor.submit(() -> {
                            start.await();
                            for (int i = 0; i < holders; i++) {
                                published.get((i + offset * 5) % holders).in(context);
                            }
                            return null;
                        }));
                    }
                    workers.add(executor.submit(() -> {
                        start.await();
                        PythonContextRegistry.unregisterContext(context);
                        return null;
                    }));
                    start.countDown();
                    for (Future<?> worker : workers) {
                        worker.get(1, TimeUnit.MINUTES);
                    }

                    // a holder that published before the unregistration was told to forget the context; one that
                    // published after it registered with the state created since. None may hold an instance
                    // that no state of the context knows about: nothing would ever release it
                    PythonContextRegistry.ContextState live = PythonContextRegistry.existingState(context);
                    for (PythonPooledInstance holder : published) {
                        if (holder.contextCount() != 0) {
                            assertTrue(live != null && live.pooledHolders.contains(holder),
                                "round " + round + ": a holder kept an instance of a context whose state was dropped");
                        }
                    }
                    PythonContextRegistry.unregisterContext(context);
                    for (PythonPooledInstance holder : published) {
                        assertEquals(0, holder.contextCount());
                    }
                }
            }
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(1, TimeUnit.MINUTES));
        }
    }
}
