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
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A route that returns a pending execution flow as a publisher, which another thread completes:
 * the response is written with the request in the propagated context.
 */
class PendingFlowPublisherContextTest {

    private static EmbeddedServer server;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "PendingFlowPublisherContextTest"
        ));
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURI());
    }

    @AfterAll
    static void stop() {
        client.close();
        server.close();
    }

    @Test
    void theResponseIsWrittenWithTheRequestWhenAnotherThreadCompletesTheFlow() {
        String body = client.toBlocking().retrieve(HttpRequest.GET("/pending-flow/value"), String.class);
        assertEquals("current request: /pending-flow/value", body);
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
                Schedulers.parallel().schedule(() -> flow.complete(new Value()), 20, TimeUnit.MILLISECONDS);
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
            String path = ServerRequestContext.currentRequest().map(HttpRequest::getPath).orElse("none");
            try {
                outputStream.write(("current request: " + path).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new CodecException("Failed to write the value", e);
            }
        }
    }
}
