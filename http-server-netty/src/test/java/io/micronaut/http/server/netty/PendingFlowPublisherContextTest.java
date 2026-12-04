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
package io.micronaut.http.server.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.http.reactive.execution.ReactiveExecutionFlow;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.internal.ThreadExecutorMap;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A route that returns a pending execution flow as a publisher, which another thread completes:
 * the response is written with the request in the propagated context.
 */
class PendingFlowPublisherContextTest {

    private static final String TIMER_THREAD_PREFIX = "pending-flow-timer";
    private static final AtomicReference<String> WRITER_THREAD = new AtomicReference<>("");

    private static EmbeddedServer server;
    private static Scheduler timer;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        timer = Schedulers.newSingle(TIMER_THREAD_PREFIX);
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "PendingFlowPublisherContextTest"
        ));
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURI());
    }

    @AfterAll
    static void stop() {
        client.close();
        server.close();
        timer.dispose();
    }

    @Test
    void theResponseIsWrittenWithTheRequestWhenAnotherThreadCompletesTheFlow() {
        // the timer completes the flow only once the server attached its callback, so the response
        // is written on the thread of the timer, which does not carry the context of the request
        String body = client.toBlocking().retrieve(HttpRequest.GET("/pending-flow/value"), String.class);
        assertEquals("current request: /pending-flow/value", body);
        assertTrue(WRITER_THREAD.get().startsWith(TIMER_THREAD_PREFIX), "the response was not written on the thread that completed the flow: " + WRITER_THREAD.get());
    }

    record Value() {
    }

    @Requires(property = "spec.name", value = "PendingFlowPublisherContextTest")
    @Controller("/pending-flow")
    static class TestController {

        @Get(value = "/value", produces = MediaType.TEXT_PLAIN)
        Publisher<Value> value() {
            DelayedExecutionFlow<Value> flow = DelayedExecutionFlow.create();
            // completes on another thread that does not carry the context of the request, once
            // the server attached its callback to the flow. The callback is attached while the
            // event loop subscribes to the flow, and a value that arrives before the subscription
            // is done is delivered on the event loop: the timer starts after the task of the event
            // loop that subscribes
            Runnable complete = () -> {
                Runnable schedule = () -> PropagatedContext.empty().propagate(() -> timer.schedule(() -> flow.complete(new Value())));
                EventExecutor loop = ThreadExecutorMap.currentExecutor();
                if (loop != null) {
                    loop.execute(schedule);
                } else {
                    schedule.run();
                }
            };
            return ReactiveExecutionFlow.toPublisher(new AttachSignallingFlow<>(flow, new Once(complete)));
        }
    }

    /**
     * Runs an action once.
     */
    private static final class Once implements Runnable {
        private final AtomicBoolean done = new AtomicBoolean();
        private final Runnable action;

        Once(Runnable action) {
            this.action = action;
        }

        @Override
        public void run() {
            if (done.compareAndSet(false, true)) {
                action.run();
            }
        }
    }

    /**
     * A pending flow that signals once a callback is attached to it, or to a flow derived from it.
     *
     * @param delegate The flow
     * @param attached Run after a callback is attached
     * @param <T>      The value type
     */
    private record AttachSignallingFlow<T>(ExecutionFlow<T> delegate, Runnable attached) implements ExecutionFlow<T> {
        @Override
        public <R> ExecutionFlow<R> map(Function<? super T, ? extends R> transformer) {
            return new AttachSignallingFlow<>(delegate.map(transformer), attached);
        }

        @Override
        public <R> ExecutionFlow<R> flatMap(Function<? super T, ? extends ExecutionFlow<? extends R>> transformer) {
            return new AttachSignallingFlow<>(delegate.flatMap(transformer), attached);
        }

        @Override
        public <R> ExecutionFlow<R> then(Supplier<? extends ExecutionFlow<? extends R>> supplier) {
            return new AttachSignallingFlow<>(delegate.then(supplier), attached);
        }

        @Override
        public ExecutionFlow<T> onErrorResume(Function<? super Throwable, ? extends ExecutionFlow<? extends T>> fallback) {
            return new AttachSignallingFlow<>(delegate.onErrorResume(fallback), attached);
        }

        @Override
        public ExecutionFlow<T> putInContext(String key, Object value) {
            return new AttachSignallingFlow<>(delegate.putInContext(key, value), attached);
        }

        @Override
        public void onComplete(BiConsumer<? super T, @Nullable Throwable> fn) {
            delegate.onComplete(fn);
            attached.run();
        }

        @Override
        public void completeTo(CompletableFuture<T> completableFuture) {
            delegate.completeTo(completableFuture);
            attached.run();
        }

        @Override
        public @Nullable ImperativeExecutionFlow<T> tryComplete() {
            return delegate.tryComplete();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PendingFlowPublisherContextTest")
    @Produces(MediaType.TEXT_PLAIN)
    static class CurrentRequestWriter implements MessageBodyWriter<Value> {

        @Override
        public void writeTo(Argument<Value> type, MediaType mediaType, Value object, MutableHeaders outgoingHeaders, OutputStream outputStream) throws CodecException {
            WRITER_THREAD.set(Thread.currentThread().getName());
            String path = ServerRequestContext.currentRequest().map(HttpRequest::getPath).orElse("none");
            try {
                outputStream.write(("current request: " + path).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new CodecException("Failed to write the value", e);
            }
        }
    }
}
