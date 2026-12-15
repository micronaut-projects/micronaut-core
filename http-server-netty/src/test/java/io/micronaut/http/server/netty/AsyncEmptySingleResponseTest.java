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
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.annotation.PreDestroy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A single publisher that completes empty on another thread, after the route returned it, gets
 * the same response as one that is empty right away.
 */
class AsyncEmptySingleResponseTest {

    private static EmbeddedServer server;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "AsyncEmptySingleResponseTest"
        ));
        client = server.getApplicationContext().createBean(HttpClient.class, server.getURI());
    }

    @AfterAll
    static void stop() {
        client.close();
        server.close();
    }

    @Test
    void anEmptyMonoOfABodyIsNotFound() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET("/async-empty/string"), String.class));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
    }

    @Test
    void anEmptyMonoOfVoidIsOk() {
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("/async-empty/void"), String.class);
        assertEquals(HttpStatus.OK, response.getStatus());
        assertNull(response.body());
    }

    @Test
    void aResponseWithAnEmptyMonoBodyIsNotFound() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET("/async-empty/response"), String.class));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
    }

    @Requires(property = "spec.name", value = "AsyncEmptySingleResponseTest")
    @Controller("/async-empty")
    static class TestController {

        /**
         * Delays on a thread of this test, not of the global schedulers of Reactor: a thread
         * created during another test belongs to the resource scope of that test, which the leak
         * detector closed, so the response could not be allocated on it.
         */
        private final Scheduler delays = Schedulers.newSingle("async-empty-delays");

        @PreDestroy
        void close() {
            delays.dispose();
        }

        private <T> Mono<T> emptyLater() {
            // completes on a timer thread, after the route returned
            return Mono.delay(Duration.ofMillis(20), delays).then(Mono.empty());
        }

        @Get("/string")
        Mono<String> string() {
            return emptyLater();
        }

        @Get("/void")
        Mono<Void> voidBody() {
            return emptyLater();
        }

        @Get("/response")
        HttpResponse<Mono<String>> response() {
            return HttpResponse.ok(emptyLater());
        }
    }
}
