package io.micronaut.http.netty.channel.loom;

import io.netty.channel.IoHandlerContext;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.ThreadPerTaskExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LoomCarrierGroupTest {
    private LoomCarrierGroup group;
    private LoomCarrierGroup.Runner runner;

    @BeforeEach
    void setUp() {
        assumeTrue(PrivateLoomSupport.isSupported() || LoomBranchSupport.isSupported(),
            "Loom internals are not accessible, run with --add-opens=java.base/java.lang=ALL-UNNAMED");
        group = createGroup();
        runner = group.runners.get(0);
    }

    private static LoomCarrierGroup createGroup() {
        return createGroup(1);
    }

    private static LoomCarrierGroup createGroup(int nThreads) {
        return createGroup(nThreads, Integer.MAX_VALUE, Duration.ZERO); // no work spilling
    }

    private static LoomCarrierGroup createGroup(int nThreads, int workSpillThreshold, Duration workSpillMinQueueAge) {
        return createGroup(nThreads, workSpillThreshold, workSpillMinQueueAge, Duration.ofSeconds(1), NioIoHandler.newFactory());
    }

    private static LoomCarrierGroup createGroup(int nThreads, int workSpillThreshold, Duration workSpillMinQueueAge, Duration blockTime, IoHandlerFactory ioHandlerFactory) {
        LoomCarrierConfiguration configuration = new LoomCarrierConfiguration(
            Duration.ofNanos(1), // one continuation per carrier loop iteration
            Duration.ofNanos(1),
            Duration.ofMillis(1),
            Duration.ofMillis(5),
            blockTime,
            10,
            workSpillThreshold,
            workSpillMinQueueAge,
            0 // no warmup, every thread goes straight to the runner
        );
        LoomCarrierGroup.Factory factory = new LoomCarrierGroup.Factory(new EventLoopLoomFactory(), configuration);
        return (LoomCarrierGroup) factory.create(nThreads, new ThreadPerTaskExecutor(new DefaultThreadFactory("loom-carrier-test")), ioHandlerFactory);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (group != null) {
            group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            assertTrue(group.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void threadCarriedByRunnerIsDetected() throws Exception {
        CompletableFuture<Boolean> onRunner = new CompletableFuture<>();
        CompletableFuture<Void> writeExecuted = new CompletableFuture<>();
        Thread thread = runner.newThread(() -> {
            try {
                onRunner.complete(runner.isOnRunner(Thread.currentThread()));
                // submitting an event loop task from a carried thread takes the expedite path
                // and yields to the carrier. The task must still be executed.
                runner.eventLoop().execute(() -> writeExecuted.complete(null));
            } catch (Throwable t) {
                onRunner.completeExceptionally(t);
                writeExecuted.completeExceptionally(t);
            }
        });
        thread.start();

        assertTrue(onRunner.get(10, TimeUnit.SECONDS));
        writeExecuted.get(10, TimeUnit.SECONDS);
        thread.join(10_000);
        assertFalse(thread.isAlive());

        assertFalse(runner.isOnRunner(Thread.currentThread()));
        CompletableFuture<Boolean> plainVirtual = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> plainVirtual.complete(runner.isOnRunner(Thread.currentThread())));
        assertFalse(plainVirtual.get(10, TimeUnit.SECONDS));
    }

    @Test
    void ioThreadIsOnRunner() throws Exception {
        CompletableFuture<Boolean> onRunner = new CompletableFuture<>();
        runner.eventLoop().execute(() -> onRunner.complete(runner.isOnRunner(Thread.currentThread())));
        assertTrue(onRunner.get(10, TimeUnit.SECONDS));
    }

    @Test
    void threadScheduledDirectlyByRunnerIsOnRunner() throws Exception {
        assumeTrue(PrivateLoomSupport.isSupported());
        CompletableFuture<Boolean> onRunner = new CompletableFuture<>();
        Thread.Builder.OfVirtual builder = Thread.ofVirtual().name("direct");
        PrivateLoomSupport.setScheduler(builder, runner);
        Thread thread = builder.unstarted(() -> onRunner.complete(runner.isOnRunner(Thread.currentThread())));
        thread.start();
        assertTrue(onRunner.get(10, TimeUnit.SECONDS));
        thread.join(10_000);
        assertFalse(thread.isAlive());
    }

    @Test
    void threadOfAnotherRunnerIsNotOnRunner() throws Exception {
        LoomCarrierGroup twoRunners = createGroup(2);
        try {
            LoomCarrierGroup.Runner first = twoRunners.runners.get(0);
            LoomCarrierGroup.Runner second = twoRunners.runners.get(1);

            // sticky thread of the first runner
            CompletableFuture<Boolean> stickyOnFirst = new CompletableFuture<>();
            CompletableFuture<Boolean> stickyOnSecond = new CompletableFuture<>();
            Thread sticky = first.newThread(() -> {
                stickyOnFirst.complete(first.isOnRunner(Thread.currentThread()));
                stickyOnSecond.complete(second.isOnRunner(Thread.currentThread()));
            });
            sticky.start();
            assertTrue(stickyOnFirst.get(10, TimeUnit.SECONDS));
            assertFalse(stickyOnSecond.get(10, TimeUnit.SECONDS));
            sticky.join(10_000);
            assertFalse(sticky.isAlive());

            // io thread of the first runner
            CompletableFuture<Boolean> ioOnFirst = new CompletableFuture<>();
            CompletableFuture<Boolean> ioOnSecond = new CompletableFuture<>();
            first.eventLoop().execute(() -> {
                ioOnFirst.complete(first.isOnRunner(Thread.currentThread()));
                ioOnSecond.complete(second.isOnRunner(Thread.currentThread()));
            });
            assertTrue(ioOnFirst.get(10, TimeUnit.SECONDS));
            assertFalse(ioOnSecond.get(10, TimeUnit.SECONDS));
        } finally {
            twoRunners.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            assertTrue(twoRunners.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void unmountedStickyThreadIsNotOnRunner() throws Exception {
        assumeTrue(PrivateLoomSupport.isCarrierThreadSupported());
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread thread = runner.newThread(() -> {
            parked.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        thread.start();
        assertTrue(parked.await(10, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING) {
            assertTrue(System.nanoTime() < deadline, "thread did not park");
            Thread.onSpinWait();
        }
        // scheduled by this runner, but currently not mounted on its carrier
        assertFalse(runner.isOnRunner(thread));
        release.countDown();
        thread.join(10_000);
        assertFalse(thread.isAlive());
    }

    @Test
    void spillsWhenFallingBehind() throws Exception {
        assertTrue(threadCreatedBehindBacklogIsSpilled(Duration.ofMillis(5)));
    }

    @Test
    void doesNotSpillFreshBacklog() throws Exception {
        assertFalse(threadCreatedBehindBacklogIsSpilled(Duration.ofHours(1)));
    }

    /**
     * Queue CPU heavy virtual threads on the first of two runners, then create another thread
     * from the IO thread of that runner once the backlog has waited for a while. The spill
     * threshold of 1 would always spill, so only the queue age decides. The busy threads are
     * scheduled by the first runner directly, so that they are never spilled themselves.
     *
     * @return whether the last thread ran on the second runner
     */
    private static boolean threadCreatedBehindBacklogIsSpilled(Duration minQueueAge) throws Exception {
        assumeTrue(PrivateLoomSupport.isSupported());
        LoomCarrierGroup twoRunners = createGroup(2, 1, minQueueAge);
        try {
            LoomCarrierGroup.Runner first = twoRunners.runners.get(0);
            LoomCarrierGroup.Runner second = twoRunners.runners.get(1);
            CompletableFuture<Boolean> onSecond = new CompletableFuture<>();
            first.eventLoop().execute(() -> {
                for (int i = 0; i < 4; i++) {
                    Thread.Builder.OfVirtual builder = Thread.ofVirtual().name("busy-" + i);
                    PrivateLoomSupport.setScheduler(builder, first);
                    builder.start(() -> {
                        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(20);
                        while (System.nanoTime() < end) {
                            Thread.onSpinWait();
                        }
                    });
                }
                // runs on the IO thread once a busy thread has finished, while the others wait
                first.eventLoop().schedule(() -> first.newThread(() -> onSecond.complete(second.isOnRunner(Thread.currentThread()))).start(),
                    1, TimeUnit.MILLISECONDS);
            });
            return onSecond.get(10, TimeUnit.SECONDS);
        } finally {
            twoRunners.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            assertTrue(twoRunners.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void externalEnqueueBeforeDrain() throws Exception {
        CountDownLatch ran = new CountDownLatch(1);
        assertTrue(runner.enqueueExternal(ran::countDown));
        assertFalse(runner.drained);
        // wake the carrier so it picks up the queued task
        runner.eventLoop().execute(() -> { });
        assertTrue(ran.await(10, TimeUnit.SECONDS));
    }

    @Test
    void externalEnqueueAfterDrainIsHandedOff() throws Exception {
        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
        assertTrue(group.awaitTermination(10, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!runner.drained) {
            assertTrue(System.nanoTime() < deadline, "carrier did not drain");
            Thread.onSpinWait();
        }

        CompletableFuture<String> ran = new CompletableFuture<>();
        assertFalse(runner.enqueueExternal(() -> ran.complete(Thread.currentThread().getName())));
        // the task runs on the default scheduler, i.e. a ForkJoinPool worker
        assertTrue(ran.get(10, TimeUnit.SECONDS).startsWith("ForkJoinPool"), ran.get());
        assertEquals(0, runner.enqueuing.get());
    }

    @Test
    void queuedContinuationsRunAfterShutdown() throws Exception {
        // occupy the carrier so that further continuations queue up behind this one
        CountDownLatch blockerStarted = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        Thread blocker = runner.newThread(() -> {
            blockerStarted.countDown();
            while (!release.get()) {
                Thread.onSpinWait();
            }
        });
        blocker.start();
        assertTrue(blockerStarted.await(10, TimeUnit.SECONDS));

        int n = 20;
        CountDownLatch completed = new CountDownLatch(n);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Thread thread = runner.newThread(completed::countDown);
            thread.start();
            threads.add(thread);
        }

        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
        release.set(true);
        assertTrue(group.awaitTermination(10, TimeUnit.SECONDS));

        // the carrier loop runs at most one continuation per iteration and exits as soon as the
        // event loop is terminated, so most of the queued threads have not run on it. They must
        // be handed over to the default scheduler instead of hanging forever.
        assertTrue(completed.await(10, TimeUnit.SECONDS), "queued virtual threads never ran after shutdown");
        for (Thread thread : threads) {
            thread.join(10_000);
            assertFalse(thread.isAlive());
        }
        blocker.join(10_000);
        assertFalse(blocker.isAlive());
    }

    @Test
    void continuationsSubmittedDuringTerminationRun() throws Exception {
        // The group created by setUp is not used here, every iteration gets a fresh one so
        // that the submissions race against the final drain of the carrier.
        int iterations = 30;
        int producers = 4;
        for (int i = 0; i < iterations; i++) {
            LoomCarrierGroup raceGroup = createGroup();
            LoomCarrierGroup.Runner raceRunner = raceGroup.runners.get(0);
            List<Thread> submitted = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch producersStarted = new CountDownLatch(producers);
            List<Thread> producerThreads = new ArrayList<>();
            for (int p = 0; p < producers; p++) {
                Thread producer = new Thread(() -> {
                    producersStarted.countDown();
                    // keep submitting until the loop is terminated, so some submissions land
                    // before, some during and some after the carrier exits
                    while (!raceGroup.isTerminated()) {
                        Thread thread = raceRunner.newThread(() -> { });
                        thread.start();
                        submitted.add(thread);
                        Thread.onSpinWait();
                    }
                }, "loom-carrier-test-producer-" + p);
                producer.start();
                producerThreads.add(producer);
            }
            assertTrue(producersStarted.await(10, TimeUnit.SECONDS));
            Thread.sleep(2);
            raceGroup.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            assertTrue(raceGroup.awaitTermination(10, TimeUnit.SECONDS));
            for (Thread producer : producerThreads) {
                producer.join(10_000);
                assertFalse(producer.isAlive());
            }
            assertFalse(submitted.isEmpty());
            for (Thread thread : submitted) {
                thread.join(10_000);
                assertFalse(thread.isAlive(), "virtual thread submitted around termination never ran in iteration " + i);
            }
        }
    }

    @Test
    void carrierDoesNotParkWhileContinuationsAreQueued() throws Exception {
        // The IO thread blocks on a monitor held by a parked virtual thread of this runner. That
        // holder is then made runnable by another thread carried by the runner, which queues the
        // holder's continuation without unparking the carrier. With one continuation per carrier
        // loop iteration, the carrier must not park while the holder is still queued, or the IO
        // thread waits forever.
        for (int i = 0; i < 20; i++) {
            Object lock = new Object();
            CountDownLatch holding = new CountDownLatch(1);
            Thread holder = runner.newThread(() -> {
                synchronized (lock) {
                    holding.countDown();
                    LockSupport.park();
                }
            });
            holder.start();
            assertTrue(holding.await(10, TimeUnit.SECONDS));
            awaitState(holder, Thread.State.WAITING);

            CompletableFuture<Void> ioDone = new CompletableFuture<>();
            runner.eventLoop().execute(() -> {
                synchronized (lock) {
                    ioDone.complete(null);
                }
            });
            awaitState(runner.ioThread, Thread.State.BLOCKED);

            Thread unparker = runner.newThread(() -> LockSupport.unpark(holder));
            unparker.start();

            ioDone.get(10, TimeUnit.SECONDS);
            holder.join(10_000);
            unparker.join(10_000);
            assertFalse(holder.isAlive(), "holder never ran in iteration " + i);
            assertFalse(unparker.isAlive(), "unparker never ran in iteration " + i);
        }
    }

    @Test
    void ioThreadFinishesOnShutdown() throws Exception {
        // The event loop is terminated before its IO thread is done: the thread still has to notify
        // the termination listeners, which can block. The carrier has to stay until it has finished.
        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
        assertTrue(group.awaitTermination(10, TimeUnit.SECONDS));
        assertTrue(runner.ioThread.join(Duration.ofSeconds(10)), "IO thread was abandoned by its carrier");
    }

    @Test
    void continuationSubmittedWhileAboutToBlockIsNotDelayed() throws Exception {
        assumeTrue(Epoll.isAvailable(), "Needs native epoll");
        CountDownLatch aboutToBlock = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        IoHandlerFactory epoll = EpollIoHandler.newFactory();
        LoomCarrierGroup epollGroup = createGroup(1, Integer.MAX_VALUE, Duration.ZERO, Duration.ofMinutes(1),
            ioExecutor -> new DelegateIoHandler(epoll.newHandler(ioExecutor)) {
                @Override
                public int run(IoHandlerContext context) {
                    return super.run(new HoldBeforeBlockingContext(context, aboutToBlock, release));
                }
            });
        try {
            assertTrue(aboutToBlock.await(10, TimeUnit.SECONDS));
            // The carrier has drained its queues, but epoll still ignores wakeups because it has not
            // announced yet that it will block.
            CountDownLatch ran = new CountDownLatch(1);
            epollGroup.runners.get(0).newThread(ran::countDown).start();
            release.set(true);
            assertTrue(ran.await(10, TimeUnit.SECONDS), "virtual thread was not started while the event loop was blocked");
        } finally {
            release.set(true);
            epollGroup.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            assertTrue(epollGroup.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    /**
     * {@link EpollIoHandler} asks for the deadline once it has decided to block, right before it
     * starts to accept wakeups. This context holds the IO thread at that point. It spins so that
     * the IO thread stays mounted on the carrier.
     */
    private record HoldBeforeBlockingContext(
        IoHandlerContext delegate,
        CountDownLatch aboutToBlock,
        AtomicBoolean release
    ) implements IoHandlerContext {
        @Override
        public boolean canBlock() {
            return delegate.canBlock();
        }

        @Override
        public long delayNanos(long currentTimeNanos) {
            return delegate.delayNanos(currentTimeNanos);
        }

        @Override
        public long deadlineNanos() {
            aboutToBlock.countDown();
            while (!release.get()) {
                Thread.onSpinWait();
            }
            return delegate.deadlineNanos();
        }
    }

    private static void awaitState(Thread thread, Thread.State state) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != state) {
            assertTrue(System.nanoTime() < deadline, thread + " did not reach " + state + ", is " + thread.getState());
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }
}
