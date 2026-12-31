/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.http.body;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.body.stream.BaseSharedBuffer;
import io.micronaut.http.body.stream.BaseStreamingByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.body.stream.UpstreamBalancer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Streaming {@link io.micronaut.http.body.ByteBody} implementation based on NIO {@link ByteBuffer}s.
 *
 * @since 4.8.0
 * @author Jonas Konrad
 */
@Internal
public final class ReactiveByteBufferByteBody extends BaseStreamingByteBody<ReactiveByteBufferByteBody.SharedBuffer> implements CloseableByteBody {
    public ReactiveByteBufferByteBody(SharedBuffer sharedBuffer) {
        this(sharedBuffer, sharedBuffer.getRootUpstream());
    }

    private ReactiveByteBufferByteBody(SharedBuffer sharedBuffer, BufferConsumer.Upstream upstream) {
        super(sharedBuffer, upstream);
    }

    @Override
    public BufferConsumer.Upstream primary(@Nullable BufferConsumer primary) {
        BufferConsumer.Upstream upstream = this.upstream;
        if (upstream == null) {
            failClaim();
        }
        recordPrimaryOp();
        this.upstream = null;
        BaseSharedBuffer.logClaim();
        sharedBuffer.subscribe(primary, upstream);
        return upstream;
    }

    @Override
    protected ReactiveByteBufferByteBody derive(BufferConsumer.Upstream upstream) {
        return new ReactiveByteBufferByteBody(sharedBuffer, upstream);
    }

    @Override
    public CloseableByteBody split(SplitBackpressureMode backpressureMode) {
        BufferConsumer.Upstream upstream = this.upstream;
        if (upstream == null) {
            failClaim();
        }
        UpstreamBalancer.UpstreamPair pair = UpstreamBalancer.balancer(upstream, backpressureMode);
        this.upstream = pair.left();
        this.sharedBuffer.reserve();
        return new ReactiveByteBufferByteBody(sharedBuffer, pair.right());
    }

    @Override
    public ExecutionFlow<? extends CloseableAvailableByteBody> bufferFlow() {
        BufferConsumer.Upstream upstream = this.upstream;
        if (upstream == null) {
            failClaim();
        }
        recordPrimaryOp();
        this.upstream = null;
        BaseSharedBuffer.logClaim();
        upstream.start();
        upstream.onBytesConsumed(Long.MAX_VALUE);
        // the trailers are complete once the body is: keep them on the buffered body
        return sharedBuffer.subscribeFull(upstream).map(rb -> AvailableByteArrayBody.withTrailers(AvailableByteArrayBody.create(rb), trailers()));
    }

    @Override
    public void close() {
        BufferConsumer.Upstream upstream = this.upstream;
        if (upstream == null) {
            return;
        }
        recordClosed();
        this.upstream = null;
        BaseSharedBuffer.logClaim();
        upstream.allowDiscard();
        upstream.disregardBackpressure();
        upstream.start();
        sharedBuffer.subscribe(null, upstream);
    }

    /**
     * Simple implementation of {@link BaseSharedBuffer} that consumes {@link ByteBuffer}s.<br>
     * Buffering is done using a {@link ByteArrayOutputStream}. Concurrency control is done through
     * a non-reentrant lock based on {@link AtomicReference}.
     */
    public static final class SharedBuffer extends BaseSharedBuffer implements BufferConsumer {
        private static final Object COMPLETE = new Object();

        // fields for concurrency control, see #submit
        private final ReentrantLock lock = new ReentrantLock();
        private final ConcurrentLinkedQueue<Object> workQueue = new ConcurrentLinkedQueue<>();

        SharedBuffer(ReadBufferFactory readBufferFactory, BodySizeLimits limits, Upstream rootUpstream) {
            super(readBufferFactory, limits, rootUpstream);
        }

        /**
         * Run a task non-concurrently with other submitted tasks. This method fulfills multiple
         * constraints:<br>
         * <ul>
         *     <li>It does not block (like a simple lock would) when another thread is already
         *     working. Instead, the submitted task will be run at a later time on the other
         *     thread.</li>
         *     <li>Tasks submitted on one thread will not be reordered (local order). This is
         *     similar to {@code EventLoopFlow} semantics.</li>
         *     <li>Reentrant calls (calls to {@code submit} from inside a submitted task) will
         *     run the task immediately (required by servlet), except for the bytes, the
         *     completion and the failure of the upstream, see {@link #submitUpstream}.</li>
         *     <li>There is no executor to run tasks. This ensures good locality when submissions
         *     have low contention (i.e. tasks are usually run immediately on the submitting
         *     thread).</li>
         * </ul>
         *
         * @param task The task to run
         */
        private void submit(Runnable task) {
            if (lock.isHeldByCurrentThread()) {
                // reentrant: run it now, not the task at the head of the queue, which may be
                // upstream data deferred by submitUpstream
                task.run();
                return;
            }
            if (workQueue.isEmpty() && lock.tryLock()) {
                try {
                    if (workQueue.isEmpty()) {
                        task.run();
                    } else {
                        workQueue.add(task);
                    }
                    drainLocked();
                } finally {
                    lock.unlock();
                }
                if (!workQueue.isEmpty()) {
                    drain();
                }
                return;
            }
            workQueue.add(task);
            drain();
        }

        private void drain() {
            while (!workQueue.isEmpty()) {
                if (!lock.tryLock()) {
                    break;
                }
                try {
                    drainLocked();
                } finally {
                    lock.unlock();
                }
            }
        }

        private void drainLocked() {
            Object todo;
            while ((todo = workQueue.poll()) != null) {
                if (todo instanceof ReadBuffer rb) {
                    super.add(rb);
                } else if (todo == COMPLETE) {
                    super.complete();
                } else {
                    ((Runnable) todo).run();
                }
            }
        }

        /**
         * Run a task that passes on the bytes, the completion or the failure of the upstream. A
         * reentrant call, e.g. from an upstream that emits the next bytes on the thread that
         * asks for them while a subscriber is given the previous bytes, is run once the running
         * task completed: run now, it would reach the subscribers that were not given the
         * previous bytes yet before those, and complete them before they got them.
         *
         * @param task The task to run
         */
        private void submitUpstream(Runnable task) {
            if (lock.isHeldByCurrentThread()) {
                // the outermost submit on this thread runs it once the running task completed
                workQueue.add(task);
            } else {
                submit(task);
            }
        }

        void reserve() {
            submit(this::reserve0);
        }

        void subscribe(@Nullable BufferConsumer consumer, Upstream upstream) {
            submit(() -> subscribe0(consumer, upstream));
        }

        public DelayedExecutionFlow<ReadBuffer> subscribeFull(Upstream specificUpstream) {
            DelayedExecutionFlow<ReadBuffer> flow = DelayedExecutionFlow.create();
            flow.onCancel(() -> submit(() -> cancelFull0(flow, specificUpstream)));
            submit(() -> subscribeFull0(flow, specificUpstream, false));
            return flow;
        }

        @Override
        public void add(ReadBuffer rb) {
            if (lock.isHeldByCurrentThread()) {
                workQueue.add(rb);
                return;
            }
            if (workQueue.isEmpty() && lock.tryLock()) {
                try {
                    if (workQueue.isEmpty()) {
                        super.add(rb);
                    } else {
                        workQueue.add(rb);
                    }
                    drainLocked();
                } finally {
                    lock.unlock();
                }
                if (!workQueue.isEmpty()) {
                    drain();
                }
                return;
            }
            workQueue.add(rb);
            drain();
        }

        @Override
        public void addAndComplete(ReadBuffer rb) {
            submitUpstream(() -> super.addAndComplete(rb));
        }

        @Override
        public void error(Throwable e) {
            submitUpstream(() -> super.error(e));
        }

        @Override
        public void complete() {
            if (lock.isHeldByCurrentThread()) {
                workQueue.add(COMPLETE);
                return;
            }
            if (workQueue.isEmpty() && lock.tryLock()) {
                try {
                    if (workQueue.isEmpty()) {
                        super.complete();
                    } else {
                        workQueue.add(COMPLETE);
                    }
                    drainLocked();
                } finally {
                    lock.unlock();
                }
                if (!workQueue.isEmpty()) {
                    drain();
                }
                return;
            }
            workQueue.add(COMPLETE);
            drain();
        }

        @Override
        public void complete(HttpHeaders trailers) {
            submitUpstream(() -> super.complete(trailers));
        }

        @Override
        protected void submitDeferred(Runnable task) {
            submitUpstream(task);
        }
    }
}
