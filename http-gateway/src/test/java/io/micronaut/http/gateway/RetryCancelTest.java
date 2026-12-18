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
package io.micronaut.http.gateway;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.MutableHttpResponse;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A client that goes away while the response of an attempt of a route with retries is being
 * handled: the response is closed, and the connection to the upstream with it.
 */
class RetryCancelTest extends GatewayTestBase {

    static final String SPEC = "RetryCancelTest";
    static final CountDownLatch FILTERING = new CountDownLatch(1);

    @Override
    String specName() {
        return SPEC;
    }

    @Override
    java.util.Map<String, Object> gatewayProperties() {
        // the client has its own event loop: the server sees the client leave while a response filter runs
        return java.util.Map.of(
            "micronaut.netty.event-loops.upstream.num-threads", 1,
            "micronaut.http.client.event-loop-group", "upstream");
    }

    @Test
    void theResponseOfAnAttemptIsClosedWhenTheClientLeavesWhileItIsHandled() throws Exception {
        CountDownLatch ended = new CountDownLatch(1);
        scripted.on("/leaving", (request, in, out, socket) -> {
            // more than the buffers hold: the upstream writes it all only if the gateway reads it,
            // or stops when the gateway closes the connection
            int size = 16 * 1024 * 1024;
            try {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + size + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                byte[] chunk = new byte[64 * 1024];
                for (int written = 0; written < size; written += chunk.length) {
                    out.write(chunk);
                }
                out.flush();
            } catch (java.io.IOException e) {
                // closed by the gateway
            }
            ended.countDown();
            return false;
        });
        try (RawHttp http = new RawHttp(gateway.getPort())) {
            http.send("GET /retried/leaving HTTP/1.1\r\nHost: localhost\r\n\r\n");
            assertTrue(FILTERING.await(10, TimeUnit.SECONDS));
        }
        assertTrue(ended.await(4, TimeUnit.SECONDS), "the response of the upstream was not closed when the client left");
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Routes implements GatewayRoutes {
        private final String scripted;

        Routes(@Value("${test.scripted}") String scripted) {
            this.scripted = scripted;
        }

        @Override
        public void routes(GatewayRouteBuilder gateway) {
            GatewayFilter slow = new GatewayFilter() {
                @Override
                public void filterResponse(ProxyExchange exchange, MutableHttpResponse<?> response) {
                    // the client leaves while the response is handled
                    FILTERING.countDown();
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            gateway.route("retried").path("/retried/**").filters(GatewayFilters.stripPrefix(1), slow)
                .retry(GatewayRetry.of(1).withStatuses(503).withBackoff(Duration.ofMillis(1), 1)).uri(scripted);
        }
    }
}
