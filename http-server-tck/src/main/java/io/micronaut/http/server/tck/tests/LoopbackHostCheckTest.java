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
package io.micronaut.http.server.tck.tests;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.tck.AssertionUtils;
import io.micronaut.http.tck.HttpResponseAssertion;
import io.micronaut.http.tck.ServerUnderTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.micronaut.http.tck.TestScenario.asserts;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code micronaut.server.loopback-host-check}: a server bound to a loopback address answers only the hosts that name
 * this machine and those of {@code micronaut.server.allowed-hosts-on-loopback}, so that a page of another site
 * cannot reach it under a name of its own that resolves to {@code 127.0.0.1} (DNS rebinding). A server that does not
 * report the address it is bound to is not checked, and the tests that need the check are skipped for it.
 */
@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
public class LoopbackHostCheckTest {

    private static final String SPEC_NAME = "LoopbackHostCheckTest";
    private static final String PATH = "/loopback-host-check";
    private static final String REBOUND_HOST = "attacker.example";
    private static final Map<String, Object> LOOPBACK = Map.of("micronaut.server.host", "127.0.0.1");

    @Test
    void reboundHostIsRefusedOnLoopbackBind() throws IOException {
        asserts(SPEC_NAME, LOOPBACK, get(REBOUND_HOST), (server, request) -> {
            assumeListenerAddressReported(server);
            AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.MISDIRECTED_REQUEST)
                .headers(Map.of(HttpHeaders.CACHE_CONTROL, "no-store"))
                .build());
            assertEquals(1, server.getApplicationContext().getBean(CountingFilter.class).count.get(), "only the probe reached the filters");
        });
    }

    @Test
    void loopbackNamesAreAnsweredOnLoopbackBind() throws IOException {
        for (String host : List.of("localhost", "app.localhost", "127.0.0.1", "[::1]")) {
            asserts(SPEC_NAME, LOOPBACK, get(host), (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, ok()));
        }
    }

    @Test
    void configuredHostIsAnsweredOnLoopbackBind() throws IOException {
        Map<String, Object> configuration = Map.of(
            "micronaut.server.host", "127.0.0.1",
            "micronaut.server.allowed-hosts-on-loopback", List.of("myapp.test"));
        asserts(SPEC_NAME, configuration, get("myapp.test"), (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, ok()));
        asserts(SPEC_NAME, configuration, get(REBOUND_HOST), (server, request) -> {
            assumeListenerAddressReported(server);
            AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder().status(HttpStatus.MISDIRECTED_REQUEST).build());
        });
    }

    @Test
    void checkCanBeTurnedOff() throws IOException {
        asserts(SPEC_NAME,
            Map.of("micronaut.server.host", "127.0.0.1", "micronaut.server.loopback-host-check", false),
            get(REBOUND_HOST),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, ok()));
    }

    @Test
    void reboundHostIsAnsweredOnWildcardBind() throws IOException {
        asserts(SPEC_NAME, get(REBOUND_HOST), (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, ok()));
    }

    private static HttpRequest<?> get(String host) {
        return HttpRequest.GET(PATH).header(HttpHeaders.HOST, host);
    }

    private static HttpResponseAssertion ok() {
        return HttpResponseAssertion.builder().status(HttpStatus.OK).body("ok").build();
    }

    /**
     * Skips the test when the server does not report the address its listener is bound to, which it then does not
     * check. A server that reports an address must report the loopback address it was bound to.
     */
    private static void assumeListenerAddressReported(ServerUnderTest server) {
        String reported = server.exchange(HttpRequest.GET(PATH + "/listener").header(HttpHeaders.HOST, "localhost"), String.class)
            .body();
        Assumptions.assumeFalse("none".equals(reported), "the server does not report its listener address");
        assertEquals("loopback", reported, "the listener address of a server bound to 127.0.0.1");
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller(PATH)
    static class LoopbackHostController {
        @Get(produces = "text/plain")
        String index() {
            return "ok";
        }

        @Get(value = "/listener", produces = "text/plain")
        String listener(HttpRequest<?> request) {
            if (!(request instanceof ServerHttpRequest<?> serverRequest) || serverRequest.getListenerAddress() == null) {
                return "none";
            }
            if (serverRequest.getListenerAddress() instanceof InetSocketAddress address
                && address.getAddress() != null
                && address.getAddress().isLoopbackAddress()) {
                return "loopback";
            }
            return "other: " + serverRequest.getListenerAddress();
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter(PATH + "/**")
    static class CountingFilter {
        final AtomicInteger count = new AtomicInteger();

        @RequestFilter
        void filter(HttpRequest<?> request) {
            count.incrementAndGet();
        }
    }
}
