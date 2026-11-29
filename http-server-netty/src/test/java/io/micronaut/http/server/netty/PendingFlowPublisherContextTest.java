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
import jakarta.inject.Singleton;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
        // a flow the timer completes before the server attaches to it is written on the request
        // thread, which does not exercise the propagation: the test repeats until a response was
        // written on the thread of the timer, and every response must name the request
        boolean writtenByTheTimer = false;
        for (int i = 0; i < 10 && !writtenByTheTimer; i++) {
            String body = client.toBlocking().retrieve(HttpRequest.GET("/pending-flow/value"), String.class);
            assertEquals("current request: /pending-flow/value", body);
            writtenByTheTimer = WRITER_THREAD.get().startsWith(TIMER_THREAD_PREFIX);
        }
        assertTrue(writtenByTheTimer, "no response was written on the thread that completed the flow");
    }

    record Value() {
    }

    @Requires(property = "spec.name", value = "PendingFlowPublisherContextTest")
    @Controller("/pending-flow")
    static class TestController {

        @Get(value = "/value", produces = MediaType.TEXT_PLAIN)
        Publisher<Value> value() {
            DelayedExecutionFlow<Value> flow = DelayedExecutionFlow.create();
            // completes on another thread, after the route returned, that does not carry the
            // context of the request
            PropagatedContext.empty().propagate(() -> {
                // long enough for the server to attach to the flow first, even on a slow machine
                timer.schedule(() -> flow.complete(new Value()), 200, TimeUnit.MILLISECONDS);
            });
            return ReactiveExecutionFlow.toPublisher(flow);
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
