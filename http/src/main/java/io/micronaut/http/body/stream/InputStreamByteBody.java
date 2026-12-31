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
package io.micronaut.http.body.stream;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.InternalByteBody;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;

import java.io.InputStream;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * {@link io.micronaut.http.body.ByteBody} implementation that reads from an InputStream.
 *
 * @since 4.6.0
 * @author Jonas Konrad
 */
@Experimental
public final class InputStreamByteBody extends InternalByteBody implements CloseableByteBody {
    // originally from micronaut-servlet

    private final Context context;
    private @Nullable ExtendedInputStream stream;

    private InputStreamByteBody(Context context, ExtendedInputStream stream) {
        this.context = context;
        this.stream = stream;
    }

    /**
     * Create a new stream-based {@link CloseableByteBody}. Ownership of the stream is transferred
     * to the returned body.
     *
     * @param stream The stream backing the body
     * @param length The expected content length (see {@link #expectedLength()})
     * @param ioExecutor An executor where blocking {@link InputStream#read()} may be performed
     * @param bufferFactory A {@link ByteBufferFactory} for buffer-based methods
     * @return The body
     * @deprecated Please pass a {@link ByteBodyFactory} instead
     * ({@link #create(InputStream, OptionalLong, Executor, ByteBodyFactory)})
     */
    public static CloseableByteBody create(InputStream stream, OptionalLong length, Executor ioExecutor, ByteBufferFactory<?, ?> bufferFactory) {
        ArgumentUtils.requireNonNull("bufferFactory", bufferFactory);
        return create(stream, length, ioExecutor, ByteBodyFactory.createDefault(bufferFactory));
    }

    /**
     * Create a new stream-based {@link CloseableByteBody}. Ownership of the stream is transferred
     * to the returned body.
     *
     * @param stream The stream backing the body
     * @param length The expected content length (see {@link #expectedLength()})
     * @param ioExecutor An executor where blocking {@link InputStream#read()} may be performed
     * @param bodyFactory A {@link ByteBodyFactory} for buffer-based methods
     * @return The body
     */
    public static CloseableByteBody create(InputStream stream, OptionalLong length, Executor ioExecutor, ByteBodyFactory bodyFactory) {
        ArgumentUtils.requireNonNull("stream", stream);
        ArgumentUtils.requireNonNull("length", length);
        ArgumentUtils.requireNonNull("ioExecutor", ioExecutor);
        ArgumentUtils.requireNonNull("bodyFactory", bodyFactory);
        return new InputStreamByteBody(new Context(length, ioExecutor, bodyFactory), ExtendedInputStream.wrap(stream));
    }

    @Override
    public CloseableByteBody allowDiscard() {
        if (stream == null) {
            failClaim();
        }
        stream.allowDiscard();
        return this;
    }

    @Override
    public void close() {
        if (stream != null) {
            recordClosed();
            stream.close();
            stream = null;
        }
    }

    @Override
    public CloseableByteBody split(SplitBackpressureMode backpressureMode) {
        if (stream == null) {
            failClaim();
        }
        StreamPair.Pair pair = StreamPair.createStreamPair(stream, backpressureMode);
        stream = pair.left();
        return new InputStreamByteBody(context, pair.right());
    }

    @Override
    public OptionalLong expectedLength() {
        return context.expectedLength();
    }

    @Override
    public ExtendedInputStream toInputStream() {
        ExtendedInputStream s = stream;
        if (s == null) {
            failClaim();
        }
        recordPrimaryOp();
        stream = null;
        BaseSharedBuffer.logClaim();
        return s;
    }

    @Override
    public Flux<byte[]> toByteArrayPublisher() {
        // the declared type of this method is a Flux: the reads run without Reactor
        return Flux.from(new StreamPublisher<>(toInputStream(), context.ioExecutor(), null));
    }

    @Override
    public Publisher<ReadBuffer> toReadBufferPublisher() {
        return new StreamPublisher<>(toInputStream(), context.ioExecutor(), context.bodyFactory.readBufferFactory());
    }

    @Override
    public ExecutionFlow<? extends CloseableAvailableByteBody> bufferFlow() {
        ExtendedInputStream s = toInputStream();
        return ExecutionFlow.async(context.ioExecutor, () -> {
            try (ExtendedInputStream t = s) {
                return ExecutionFlow.just(context.bodyFactory().copyOf(t));
            } catch (Exception e) {
                return ExecutionFlow.error(e);
            }
        });
    }

    @Override
    public CloseableByteBody move() {
        return new InputStreamByteBody(context, toInputStream());
    }

    /**
     * Reads the stream on the IO executor as the bytes are requested, one read per requested
     * array, and closes the stream when it ends, fails or is cancelled.
     *
     * @param <T> The type of the published chunks
     */
    private static final class StreamPublisher<T> implements Publisher<T>, Subscription, Runnable {
        private final ExtendedInputStream stream;
        private final Executor executor;
        private final @Nullable ReadBufferFactory readBufferFactory;
        private @Nullable Subscriber<? super T> subscriber;

        // guarded by this
        private long demand;
        /**
         * A read task is scheduled or running.
         */
        private boolean reading;
        private volatile boolean cancelled;
        private boolean done;
        /**
         * The failure of a request for no arrays, delivered by the read task.
         */
        private @Nullable Throwable badRequest;

        StreamPublisher(ExtendedInputStream stream, Executor executor, @Nullable ReadBufferFactory readBufferFactory) {
            this.stream = stream;
            this.executor = executor;
            this.readBufferFactory = readBufferFactory;
        }

        @Override
        public void subscribe(Subscriber<? super T> s) {
            synchronized (this) {
                if (subscriber != null) {
                    BodyPublishers.reject(s, "The bytes of a stream are published to a single subscriber");
                    return;
                }
                subscriber = s;
            }
            s.onSubscribe(this);
        }

        @Override
        public void request(long n) {
            synchronized (this) {
                if (n <= 0) {
                    if (badRequest == null) {
                        badRequest = BodyPublishers.nonPositiveRequest(n);
                    }
                } else {
                    demand = BodyPublishers.addCap(demand, n);
                }
                if (reading || done || cancelled) {
                    return;
                }
                reading = true;
            }
            try {
                executor.execute(this);
            } catch (RejectedExecutionException e) {
                boolean signal;
                synchronized (this) {
                    signal = !cancelled && !done;
                    done = true;
                    reading = false;
                }
                stream.close();
                if (signal) {
                    Objects.requireNonNull(subscriber).onError(e);
                }
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public void run() {
            Subscriber<? super T> s = Objects.requireNonNull(subscriber);
            ReadBufferFactory rbf = readBufferFactory;
            while (true) {
                Throwable bad;
                synchronized (this) {
                    if (cancelled) {
                        reading = false;
                        break;
                    }
                    bad = badRequest;
                    if (bad == null) {
                        if (demand == 0) {
                            reading = false;
                            return;
                        }
                        if (demand != Long.MAX_VALUE) {
                            demand--;
                        }
                    }
                }
                if (bad != null) {
                    finish();
                    s.onError(bad);
                    return;
                }
                byte @Nullable [] bytes;
                try {
                    bytes = stream.readSome();
                } catch (Throwable e) {
                    if (cancelled) {
                        synchronized (this) {
                            reading = false;
                        }
                        return;
                    }
                    finish();
                    s.onError(e);
                    return;
                }
                if (bytes == null) {
                    if (cancelled) {
                        synchronized (this) {
                            reading = false;
                        }
                        return;
                    }
                    finish();
                    s.onComplete();
                    return;
                }
                if (cancelled) {
                    // cancelled while the array was read: it is not delivered
                    synchronized (this) {
                        reading = false;
                    }
                    break;
                }
                T item;
                try {
                    item = rbf != null ? (T) rbf.adapt(bytes) : (T) bytes;
                } catch (Throwable e) {
                    // the bytes cannot be delivered: the body fails, the subscriber did nothing wrong
                    finish();
                    s.onError(e);
                    return;
                }
                try {
                    s.onNext(item);
                } catch (Throwable e) {
                    // a subscriber that throws is cancelled (rule 2.13)
                    synchronized (this) {
                        cancelled = true;
                        reading = false;
                    }
                    break;
                }
            }
            // cancelled while reading
            stream.close();
        }

        private void finish() {
            synchronized (this) {
                done = true;
                reading = false;
            }
            stream.close();
        }

        @Override
        public void cancel() {
            synchronized (this) {
                if (cancelled || done) {
                    return;
                }
                cancelled = true;
            }
            // Closing must unblock an active read, not wait for it to finish. Cancellation may
            // come from the event loop, and close() may block, so it runs on the io executor
            closeOnExecutor();
        }

        /**
         * Close the stream on the io executor, since close() may block and cancellation may come
         * from the event loop. The close is queued like any other io task: with the default
         * (cached) io executor it runs right away, but on a saturated fixed-size io executor it
         * waits for a free thread, so it can't interrupt a read that blocks every thread of that
         * pool.
         */
        private void closeOnExecutor() {
            try {
                executor.execute(stream::close);
            } catch (RejectedExecutionException e) {
                stream.close();
            }
        }
    }

    private record Context(
        OptionalLong expectedLength,
        Executor ioExecutor,
        ByteBodyFactory bodyFactory
    ) {
    }
}
