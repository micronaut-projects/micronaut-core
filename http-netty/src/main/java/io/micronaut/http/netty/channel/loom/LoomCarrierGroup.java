/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.http.netty.channel.loom;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.NativeImageUtils;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoEventLoop;
import io.netty.channel.IoHandler;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ManualIoEventLoop;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.util.AttributeMap;
import io.netty.util.DefaultAttributeMap;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.FastThreadLocalThread;
import io.netty.util.internal.ThreadExecutorMap;
import io.netty.util.internal.shaded.org.jctools.queues.MpscUnboundedArrayQueue;
import jakarta.inject.Singleton;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.FlightRecorder;
import jdk.jfr.StackTrace;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Netty {@link EventLoopGroup} that can also carry virtual threads.
 *
 * @since 4.9.0
 * @author Jonas Konrad
 */
@NullUnmarked
@Internal
@Experimental
public final class LoomCarrierGroup extends MultiThreadIoEventLoopGroup {
    /**
     * Whether a Flight Recorder was seen, for {@link #isJfrRecorderInitialized()}. Deliberately a
     * plain field, not {@code volatile} or an {@code AtomicBoolean}: it is read on every carrier
     * task and loop tick, {@link FlightRecorder#isInitialized()} never reverts, and a thread that
     * reads a stale {@code false} only makes one more call to that method, which is itself a
     * volatile read.
     */
    private static boolean jfrRecorderSeen;

    List<Runner> runners;

    private LoomCarrierGroup(Factory factory, int nThreads, Executor executor, IoHandlerFactory ioHandlerFactory) {
        super(nThreads, executor, ioHandlerFactory, factory);
    }

    @Override
    protected IoEventLoop newChild(Executor executor, IoHandlerFactory ioHandlerFactory, Object... args) {
        if (runners == null) {
            // newChild is called from the super constructor, so we must initialize the fields here
            runners = new ArrayList<>();
        }
        Runner runner = new Runner(runners.size(), (Factory) args[0], ioHandlerFactory);
        this.runners.add(runner);
        executor.execute(runner);
        return runner.delegate;
    }

    private static Thread unstartedVirtualThread(String name, Consumer<Thread.Builder.OfVirtual> builderModifier, Runnable task) {
        Thread.Builder.OfVirtual builder = Thread.ofVirtual().name(name);
        builderModifier.accept(builder);
        return builder.unstarted(task);
    }

    /**
     * Whether the JFR events of the carrier may be recorded now. This is {@code false} in a native
     * image, when the {@code jdk.jfr} module is not in the runtime, and while no Flight Recorder
     * exists. It never initializes an event class.
     * <p>
     * HotSpot registers a JFR event class with the Flight Recorder when the class is initialized,
     * and the first registration sets up JFR's metadata, even when nothing is recording. Every way
     * of starting a recording creates the Flight Recorder first, so the event classes are
     * initialized, and their event types registered, by the first carrier task or loop tick after
     * a Flight Recorder exists. A recording that enables an event by name before then still gets
     * the events. A task that is already scheduled when a recording enables the event produces no
     * event.
     * <p>
     * The HTTP server handlers of http-server-netty have a copy of this check in their own package
     * ({@code JfrSupport}), so that neither is public API.
     *
     * @return {@code true} if a Flight Recorder exists, so that JFR event classes may be used
     */
    private static boolean isJfrRecorderInitialized() {
        if (!NativeImageUtils.JFR_AVAILABLE) {
            return false;
        }
        if (jfrRecorderSeen) {
            return true;
        }
        if (FlightRecorder.isInitialized()) {
            jfrRecorderSeen = true;
            return true;
        }
        return false;
    }

    /**
     * Factory for creating {@link LoomCarrierGroup} instances.
     */
    @Singleton
    @Requires(condition = PrivateLoomSupport.PrivateLoomCondition.class)
    public static final class Factory {
        final EventLoopLoomFactory holder;
        final LoomCarrierConfiguration configuration;

        Factory(EventLoopLoomFactory holder, LoomCarrierConfiguration configuration) {
            this.holder = holder;
            this.configuration = configuration;
        }

        public EventLoopGroup create(int nThreads, Executor executor, IoHandlerFactory ioHandlerFactory) {
            return new LoomCarrierGroup(this, nThreads, executor, ioHandlerFactory);
        }
    }

    final class Runner implements Runnable, EventLoopVirtualThreadScheduler, ThreadFactory, Executor, LoomBranchSupport.VirtualThreadSchedulerProxy {
        final int id;
        final Factory factory;
        final ManualIoEventLoop delegate;
        final AttributeMap attributeMap = new DefaultAttributeMap();
        IoHandler backingHandler;
        Thread carrier;

        /**
         * The continuation of the virtual thread responsible for running the event loop.
         */
        Runnable ioContinuation;
        Thread ioThread;
        /**
         * {@code true} when the {@link #ioContinuation} has been scheduled but has not run yet.
         */
        volatile boolean ioContinuationScheduled;
        /**
         * Queue for continuations submitted outside the event loop.
         */
        final Queue<Runnable> globalLoomQueue = new MpscUnboundedArrayQueue<>(4096);
        /**
         * Queue for continuations submitted on the event loop.
         */
        final Deque<ScheduledTask> localLoomQueue = new ArrayDeque<>();
        /**
         * Set to {@code true} during continuation execution to prevent recursion.
         */
        volatile boolean loomNested;
        /**
         * Set to {@code true} when a task is submitted to the event loop to signal that we should
         * stop execution of continuations to get straight to running the submitted task. This can
         * improve latency, because event loop tasks are often responsible for writes, but it may
         * harm throughput.
         */
        volatile boolean expediteWrite = false;
        /**
         * Whether we should block for the next {@link ManualIoEventLoop#run(long, long)} call.
         */
        volatile boolean block;
        /**
         * If {@code true}, continuations from {@link #localLoomQueue} are executed in FIFO mode,
         * otherwise FILO mode is used.
         */
        boolean continuationsFifo = false;
        /**
         * Summed execution time of continuations since {@link #continuationsFifo} was last
         * flipped.
         */
        long continuationTime = 0L;
        /**
         * This is set to {@code true} when there is a backlog of
         * {@link LoomCarrierConfiguration#throughputModeThreshold()} queued tasks. This improves
         * throughput at cost of latency.
         */
        boolean throughputMode = false;
        /**
         * Set to {@code true} during a blocking call to {@link ManualIoEventLoop#run(long, long)}.
         * This enables immediate execution of submitted continuations to further improve latency
         * when there are few concurrent requests.
         */
        boolean idle = false;

        /**
         * Number of active continuations (scheduled or running). This counter is only updated from
         * the event loop thread. Only the sum with {@link #activeThreadsExternal} is meaningful.
         */
        volatile int activeThreadsLocal = 0;
        /**
         * Number of active continuations (scheduled or running). This counter is only updated from
         * external threads. Only the sum with {@link #activeThreadsLocal} is meaningful.
         */
        final AtomicInteger activeThreadsExternal = new AtomicInteger();
        /**
         * Set to {@code true} by the carrier right before it drains the queues after its loop
         * has exited. Once set, external submissions must not use {@link #globalLoomQueue}
         * anymore, because nobody would take them out again.
         */
        volatile boolean drained = false;
        /**
         * Number of external threads that are currently between the {@link #drained} check
         * and the enqueue in {@link #globalLoomQueue}. The carrier waits for this to drop to
         * zero before it drains, so that no submission can slip in behind the drain.
         */
        final AtomicInteger enqueuing = new AtomicInteger();

        int warmupTasks;

        Runner(int id, Factory factory, IoHandlerFactory ioHandlerFactory) {
            this.id = id;
            this.factory = factory;
            this.warmupTasks = factory.configuration.normalWarmupTasks();
            IoHandlerFactory proxied = ioExecutor -> {
                backingHandler = ioHandlerFactory.newHandler(ioExecutor);
                return new DelegateIoHandler(backingHandler) {
                    @Override
                    public void wakeup() {
                        // this is called on EventLoop.execute

                        if (block) {
                            block = false;
                            super.wakeup();
                        }

                        // we don't need to wake up if we're running on a vthread carried by this event loop.
                        Thread thread = Thread.currentThread();
                        if (isOnRunner(thread)) {
                            if (!throughputMode) {
                                expediteWrite = true;
                                Thread.yield();
                            }
                        }
                    }
                };
            };
            this.delegate = new ManualIoEventLoop(null, proxied) {
                @Override
                protected boolean canBlock() {
                    // The IO handler may ignore a wakeup() that arrives before it has announced
                    // that it will block. It calls this method again after that announcement, so
                    // a continuation submitted in between is noticed here.
                    return globalLoomQueue.isEmpty();
                }
            };
        }

        @Override
        public AttributeMap attributeMap() {
            return attributeMap;
        }

        @Override
        public EventExecutor eventLoop() {
            return delegate;
        }

        /**
         * Check whether the given virtual thread is currently carried by this runner.
         *
         * @param thread The thread to check
         * @return {@code true} if the thread is a virtual thread scheduled by this runner and
         * mounted on the {@link #carrier}
         */
        boolean isOnRunner(Thread thread) {
            if (!thread.isVirtual()) {
                return false;
            }
            Object scheduler;
            if (LoomBranchSupport.isSupported()) {
                assert thread == Thread.currentThread();
                scheduler = LoomBranchSupport.currentScheduler();
            } else {
                scheduler = PrivateLoomSupport.getScheduler(thread);
            }
            if (!ownsScheduler(scheduler)) {
                return false;
            }
            // A sticky thread may temporarily run on the default scheduler (e.g. after a sleep),
            // in which case the carrier of this runner still needs to be woken up.
            return !PrivateLoomSupport.isCarrierThreadSupported() || PrivateLoomSupport.getCarrierThread(thread) == carrier;
        }

        /**
         * Check whether the given virtual thread scheduler submits continuations to this runner.
         * Virtual threads never use the runner directly as their scheduler, they use one of the
         * {@link IoScheduler} or {@link StickyScheduler} wrappers.
         *
         * @param scheduler The scheduler
         * @return {@code true} if the scheduler belongs to this runner
         */
        private boolean ownsScheduler(Object scheduler) {
            if (scheduler == this) {
                return true;
            } else if (scheduler instanceof IoScheduler s) {
                return s.runner == this;
            } else if (scheduler instanceof StickyScheduler s) {
                return s.io == this;
            } else {
                return false;
            }
        }

        /**
         * Number of active (scheduled or running) virtual threads.
         *
         * @return The number of active virtual threads
         */
        int activeThreads() {
            return activeThreadsLocal + activeThreadsExternal.get();
        }

        /**
         * Whether this runner is falling behind, i.e. the oldest continuation in the
         * {@link #localLoomQueue} has waited for at least
         * {@link LoomCarrierConfiguration#workSpillMinQueueAge()}. New virtual threads are only
         * spilled to other runners in that case.
         *
         * <p>The local queue may only be accessed on the {@link #carrier}. Virtual threads are
         * normally created by the IO thread of this runner, but if they are not, this only
         * applies the thread count based {@link LoomCarrierConfiguration#workSpillThreshold()}.
         * Without access to the carrier thread, {@link #isOnRunner} only checks the scheduler,
         * and a sticky thread temporarily running on the default scheduler would pass it, so the
         * queue age is not checked at all in that case.
         *
         * @return {@code true} if new work should be spilled to other runners
         */
        private boolean isFallingBehind() {
            long minAge = factory.configuration.workSpillMinQueueAge().toNanos();
            if (minAge <= 0 || !PrivateLoomSupport.isCarrierThreadSupported() || !isOnRunner(Thread.currentThread())) {
                return true;
            }
            ScheduledTask oldest = localLoomQueue.peekLast();
            return oldest != null && System.nanoTime() - oldest.scheduleTime() >= minAge;
        }

        @Override
        public Thread newThread(Runnable r) {
            return unstartedVirtualThread("loom-on-netty-" + id + "-" + Long.toHexString(ThreadLocalRandom.current().nextLong()), b -> {
                if (warmupTasks > 0) {
                    warmupTasks--;
                    if (!LoomBranchSupport.isSupported()) {
                        PrivateLoomSupport.setScheduler(b, PrivateLoomSupport.getDefaultScheduler());
                    }
                    return;
                }

                Runner dst = Runner.this;
                int active = activeThreads();
                if (active >= factory.configuration.workSpillThreshold() && isFallingBehind()) {
                    // spill to a less busy event loop
                    for (Runner runner : runners) {
                        int a = runner.activeThreads();
                        if (a < active) {
                            dst = runner;
                            active = a;
                        }
                    }
                }
                if (LoomBranchSupport.isSupported()) {
                    LoomBranchSupport.setScheduler(b, new StickyScheduler(dst));
                } else {
                    PrivateLoomSupport.setScheduler(b, new StickyScheduler(dst));
                }
            }, r);
        }

        @Override
        public void run() {
            carrier = Thread.currentThread();

            ioThread = unstartedVirtualThread(
                "loom-on-netty-" + id + "-io",
                b -> {
                    if (LoomBranchSupport.isSupported()) {
                        LoomBranchSupport.setScheduler(b, new IoScheduler(this));
                    } else {
                        PrivateLoomSupport.setScheduler(b, new IoScheduler(this));
                    }
                },
                () -> FastThreadLocalThread.runWithFastThreadLocal(this::runIo)
            );
            ioThread.start();
            assert ioContinuationScheduled;

            // Wait for the IO thread instead of delegate.isTerminated(): the event loop is marked as
            // terminated before the IO thread has notified the termination listeners. That can
            // block on a lock, and nobody else would run the IO thread again to pass the lock on.
            while (ioThread.isAlive()) {
                boolean ioContinuationScheduled = this.ioContinuationScheduled;
                // Only park when there is no other work: continuations left over from the last
                // time slice, or queued without an unpark (e.g. by a virtual thread mounted on this
                // carrier), would otherwise wait for the IO thread. If the IO thread is itself
                // blocked on a monitor that one of those continuations has to release, nothing
                // would ever unpark the carrier.
                if (!ioContinuationScheduled && localLoomQueue.isEmpty() && globalLoomQueue.isEmpty()) {
                    LockSupport.park();
                    ioContinuationScheduled = this.ioContinuationScheduled;
                }
                if (ioContinuationScheduled) {
                    this.ioContinuationScheduled = false;
                    ioContinuation.run();
                }

                // Phase 3: Run continuations
                tick(3);
                globalToLocal();
                throughputMode = localLoomQueue.size() > factory.configuration.throughputModeThreshold();
                if (runContinuations(null, System.nanoTime() + timeSlice()) || expediteWrite) {
                    block = false;
                }
            }

            // The carrier is gone, so any continuation still queued here would never run. Hand
            // those virtual threads over to the default scheduler instead. Submissions that
            // start after this point go straight to the default scheduler (see enqueueExternal),
            // and submissions that already passed the drained check finish their enqueue before
            // the drain starts.
            drained = true;
            while (enqueuing.get() != 0) {
                Thread.onSpinWait();
            }
            globalToLocal();
            while (!localLoomQueue.isEmpty()) {
                runOnDefaultScheduler(localLoomQueue.pollLast().task());
            }
        }

        private static void runOnDefaultScheduler(Runnable command) {
            if (LoomBranchSupport.isSupported()) {
                LoomBranchSupport.runOnDefaultScheduler(command);
            } else {
                PrivateLoomSupport.getDefaultScheduler().execute(command);
            }
        }

        private void runIo() {
            delegate.setOwningThread(Thread.currentThread());
            ThreadExecutorMap.setCurrentExecutor(delegate);
            factory.holder.targetScheduler.set(this);

            while (!delegate.isShuttingDown()) {
                // Phase 1/2: run IO (blocking/non-blocking) and event loop tasks
                long waitNanos;
                if (block) {
                    waitNanos = factory.configuration.blockTime().toNanos();
                    idle = true;
                    tick(1);
                } else {
                    waitNanos = -1;
                    tick(2);
                }
                block = delegate.run(waitNanos, timeSlice()) == 0;
                idle = false;
                expediteWrite = false;

                Thread.yield();

                // Phase 4: Run event loop tasks, e.g. write ops submitted by the virtual threads
                tick(4);
                if (delegate.runNonBlockingTasks(timeSlice()) != 0) {
                    block = false;
                }
            }

            while (!delegate.isTerminated()) {
                delegate.runNow(-1);
                Thread.yield();
            }
        }

        /**
         * Move tasks from the {@link #globalLoomQueue} to the {@link #localLoomQueue}.
         */
        private void globalToLocal() {
            while (true) {
                Runnable task = globalLoomQueue.poll();
                if (task == null) {
                    break;
                }
                // It would be nice to use the real scheduled time here, but then we'd have to
                // place the task somewhere in the middle of the queue rather than just at the
                // start.
                localLoomQueue.addFirst(new ScheduledTask(System.nanoTime(), task));
            }
        }

        private long timeSlice() {
            return (throughputMode ? factory.configuration.timeSliceThroughput() : factory.configuration.timeSliceLatency()).toNanos();
        }

        private boolean runContinuations(@Nullable Runnable immediateTask, long deadline) {
            assert !loomNested;

            boolean ranAny = false;
            loomNested = true;
            long now;
            do {
                now = System.nanoTime();
                // select a task
                Runnable task;
                if (immediateTask == null) {
                    if (localLoomQueue.isEmpty()) {
                        break;
                    }
                    if (continuationsFifo) {
                        task = localLoomQueue.pollLast().task();
                    } else {
                        task = localLoomQueue.pollFirst().task();
                    }
                } else {
                    task = immediateTask;
                    immediateTask = null;
                }
                ranAny = true;
                task.run();
                //noinspection NonAtomicOperationOnVolatileField
                activeThreadsLocal--;
                long end = System.nanoTime();
                continuationTime += end - now;
                now = end;

                // decide whether to switch between fifo and filo modes
                if (continuationTime > factory.configuration.fifoSwitchTime().toNanos()) {
                    if (continuationsFifo) {
                        continuationsFifo = false;
                    } else {
                        ScheduledTask last = localLoomQueue.peekLast();
                        continuationsFifo = last != null && now - last.scheduleTime > factory.configuration.taskFifoThreshold().toNanos();
                    }
                    continuationTime = 0;
                }
            } while (now < deadline && !expediteWrite);
            loomNested = false;
            return ranAny;
        }

        private void executeIo(Thread thread, Runnable command) {
            if (thread == ioThread) {
                Thread t = Thread.currentThread();
                ioContinuation = command;
                ioContinuationScheduled = true;
                if (t != carrier && !isOnRunner(t)) {
                    LockSupport.unpark(carrier);
                }
            } else {
                LoomBranchSupport.runOnDefaultScheduler(command);
            }
        }

        private void executeIo(Runnable command) {
            // special handling for the continuation of the IO thread.
            Runnable ioContinuation = this.ioContinuation;
            if (ioContinuation == null) {
                ioContinuation = command;
                this.ioContinuation = command;
            }
            if (ioContinuation == command) {
                Thread t = Thread.currentThread();
                ioContinuationScheduled = true;
                if (t != carrier && !isOnRunner(t)) {
                    LockSupport.unpark(carrier);
                }
                return;
            }

            PrivateLoomSupport.getDefaultScheduler().execute(command);
        }

        @Override
        public void execute(Runnable task) {
            execute(null, task);
        }

        @Override
        public void execute(Thread thread, Runnable command) {
            if (delegate.isShuttingDown()) {
                runOnDefaultScheduler(command);
                return;
            }

            // JFR
            ContinuationScheduled scheduled;
            if (isJfrRecorderInitialized() && ContinuationScheduled.INSTANCE.isEnabled()) {
                scheduled = new ContinuationScheduled();
                long hash = System.identityHashCode(command);
                scheduled.hashCode = hash;
                scheduled.virtualThreadName = thread == null ? null : thread.getName();

                Runnable r = command;
                command = () -> {
                    ContinuationStarted started = new ContinuationStarted();
                    started.begin();

                    r.run();

                    started.end();
                    started.hashCode = hash;
                    started.virtualThreadName = thread == null ? null : thread.getName();
                    started.commit();
                };
            } else {
                scheduled = null;
            }

            if (Thread.currentThread() == carrier) {
                //noinspection NonAtomicOperationOnVolatileField
                activeThreadsLocal++;
                long time = System.nanoTime();
                if (idle && !loomNested && !expediteWrite) {
                    if (scheduled != null) {
                        scheduled.scheduleMode = 2;
                        scheduled.queueDepth = -1;
                        scheduled.commit();
                    }
                    runContinuations(command, time + factory.configuration.timeSliceLatency().toNanos());
                } else {
                    if (scheduled != null) {
                        scheduled.scheduleMode = 1;
                        scheduled.queueDepth = localLoomQueue.size();
                        scheduled.commit();
                    }
                    localLoomQueue.addFirst(new ScheduledTask(time, command));
                }
            } else {
                activeThreadsExternal.incrementAndGet();
                if (scheduled != null) {
                    scheduled.scheduleMode = 3;
                    scheduled.queueDepth = globalLoomQueue.size();
                    scheduled.commit();
                }
                if (!enqueueExternal(command)) {
                    // lost the race against the final drain, the task was handed off instead
                    activeThreadsExternal.decrementAndGet();
                    return;
                }

                if (isOnRunner(Thread.currentThread())) {
                    if (!throughputMode && !expediteWrite) {
                        Thread.yield();
                    }
                } else {
                    backingHandler.wakeup();
                    // wakeup() only interrupts a blocking IO operation. The carrier does not
                    // always wait inside that operation: whenever the IO virtual thread is
                    // parked, the carrier waits in LockSupport.park() in run() instead, and
                    // only an unpark gets it back to the queues. The unpark is cheap and
                    // idempotent, and a carrier that is not parked just skips its next park.
                    LockSupport.unpark(carrier);
                }
            }
        }

        /**
         * Add a task to the {@link #globalLoomQueue}, unless the carrier has already drained
         * it, in which case the task is run on the default scheduler instead.
         *
         * @param command The task
         * @return {@code true} if the task was queued, {@code false} if it was handed off
         */
        boolean enqueueExternal(Runnable command) {
            enqueuing.incrementAndGet();
            try {
                if (drained) {
                    runOnDefaultScheduler(command);
                    return false;
                }
                globalLoomQueue.add(command);
                return true;
            } finally {
                enqueuing.decrementAndGet();
            }
        }

        private void tick(int type) {
            if (isJfrRecorderInitialized() && LoopTick.INSTANCE.isEnabled()) {
                LoopTick tick = new LoopTick();
                tick.loopIndex = id;
                tick.type = type;
                tick.activeThreads = activeThreads();
                tick.commit();
            }
        }
    }

    record IoScheduler(Runner runner) implements Executor, EventLoopVirtualThreadScheduler, LoomBranchSupport.VirtualThreadSchedulerProxy {
        @Override
        public AttributeMap attributeMap() {
            return runner.attributeMap();
        }

        @Override
        public EventExecutor eventLoop() {
            return runner.eventLoop();
        }

        @Override
        public void execute(Thread thread, Runnable task) {
            runner.executeIo(thread, task);
        }

        @Override
        public void execute(Runnable command) {
            runner.executeIo(command);
        }
    }

    record StickyScheduler(Runner io) implements Executor, EventLoopVirtualThreadScheduler, LoomBranchSupport.VirtualThreadSchedulerProxy {
        @Override
        public void execute(Runnable command) {
            Thread currentThread = Thread.currentThread();
            Executor dst;
            if (currentThread instanceof ForkJoinWorkerThread fjwt && fjwt.getPool() == PrivateLoomSupport.getDefaultScheduler()) {
                dst = PrivateLoomSupport.getDefaultScheduler();
            } else if (currentThread.isVirtual() && PrivateLoomSupport.getScheduler(currentThread) == PrivateLoomSupport.getDefaultScheduler()) {
                dst = PrivateLoomSupport.getDefaultScheduler();
            } else {
                // move back to event loop whenever possible (e.g. after sleep)
                dst = io;
            }
            dst.execute(command);
        }

        @Override
        public void execute(Thread thread, Runnable task) {
            LoomBranchSupport.VirtualThreadSchedulerProxy dst;
            if (Thread.currentThread().isVirtual()) {
                dst = LoomBranchSupport.currentScheduler();
                if (dst instanceof EventLoopVirtualThreadScheduler) {
                    if (dst instanceof IoScheduler s) {
                        dst = s.runner;
                    } else if (dst instanceof StickyScheduler s) {
                        dst = s.io;
                    }
                } else {
                    dst = (t, r) -> LoomBranchSupport.runOnDefaultScheduler(r);
                }
            } else {
                dst = io;
            }
            dst.execute(thread, task);
        }

        @Override
        public AttributeMap attributeMap() {
            return io.attributeMap();
        }

        @Override
        public EventExecutor eventLoop() {
            return io.eventLoop();
        }
    }

    private record ScheduledTask(
        long scheduleTime,
        Runnable task
    ) {
    }

    @StackTrace(false)
    @Enabled(false)
    static class ContinuationScheduled extends Event {
        static final ContinuationScheduled INSTANCE = new ContinuationScheduled();

        long hashCode;
        String virtualThreadName;
        int scheduleMode;
        int queueDepth;
    }

    @StackTrace(false)
    @Enabled(false)
    static class ContinuationStarted extends Event {
        long hashCode;
        String virtualThreadName;
    }

    @StackTrace(false)
    @Enabled(false)
    static class LoopTick extends Event {
        static final LoopTick INSTANCE = new LoopTick();

        int loopIndex;
        int type;
        int activeThreads;
    }
}
