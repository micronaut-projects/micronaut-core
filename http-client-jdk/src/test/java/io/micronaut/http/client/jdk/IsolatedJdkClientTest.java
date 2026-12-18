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
package io.micronaut.http.client.jdk;

import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.http.body.ContextlessMessageBodyHandlerRegistry;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IsolatedJdkClientTest {
    private HttpServer server;
    private String url;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = "direct".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        url = "http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    @ResourceLock("java.net.ProxySelector")
    void ignoresTheJvmDefaultProxySelector() {
        ProxySelector previous = ProxySelector.getDefault();
        // a proxy nothing listens on: a client that used it would fail to connect
        ProxySelector.setDefault(ProxySelector.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1)));
        try (ApplicationContext context = ApplicationContext.run();
             var isolated = context.getBean(DefaultJdkHttpClientRegistry.class).createIsolatedClient(new DefaultHttpClientConfiguration())) {
            assertEquals("direct", isolated.toBlocking().retrieve(url));
        } finally {
            ProxySelector.setDefault(previous);
        }
    }

    @Test
    void closingTheBlockingViewClosesTheClient() throws InterruptedException {
        try (ApplicationContext context = ApplicationContext.run()) {
            var isolated = context.getBean(DefaultJdkHttpClientRegistry.class).createIsolatedClient(new DefaultHttpClientConfiguration());
            var blocking = isolated.toBlocking();
            assertEquals("direct", blocking.retrieve(url));
            assertTrue(blocking.isRunning(), "blocking view running before close");
            blocking.close();
            assertTrue(isolated.transport().client.awaitTermination(Duration.ofSeconds(5)), "transport terminated");
            assertFalse(blocking.isRunning(), "blocking view running after close");
            assertFalse(isolated.isRunning(), "client running after closing its blocking view");
        }
    }

    @Test
    void closingTwiceAndClosingTheClientBehindABlockingViewIsHarmless() throws InterruptedException {
        try (ApplicationContext context = ApplicationContext.run()) {
            var isolated = context.getBean(DefaultJdkHttpClientRegistry.class).createIsolatedClient(new DefaultHttpClientConfiguration());
            var blocking = isolated.toBlocking();
            isolated.close();
            assertDoesNotThrow(isolated::close, "second close");
            assertTrue(isolated.transport().client.awaitTermination(Duration.ofSeconds(5)), "transport terminated");
            assertFalse(blocking.isRunning(), "blocking view of a closed client");
            assertDoesNotThrow(blocking::close, "closing the blocking view of a closed client");
        }
    }

    @Test
    void ignoresTheNettyTransportSettings() {
        var configuration = new DefaultHttpClientConfiguration();
        configuration.setEventLoopGroup("missing-event-loop-group");
        configuration.setAddressResolverGroupName("missing-resolver-group");
        configuration.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP);
        try (ApplicationContext context = ApplicationContext.run();
             var isolated = context.getBean(DefaultJdkHttpClientRegistry.class).createIsolatedClient(configuration)) {
            assertEquals("direct", isolated.toBlocking().retrieve(url));
        }
    }

    @Test
    void sharesTheBuiltInBodyHandlers() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var registry = context.getBean(DefaultJdkHttpClientRegistry.class);
            try (var first = registry.createIsolatedClient(new DefaultHttpClientConfiguration());
                 var second = registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertSame(first.getMessageBodyHandlerRegistry(), second.getMessageBodyHandlerRegistry(), "isolated clients");
                // a shared registry that could be cast back to its mutable type would let one client
                // add a handler that every other isolated client uses
                assertFalse(first.getMessageBodyHandlerRegistry() instanceof ContextlessMessageBodyHandlerRegistry, "shared registry is read-only");
                assertNotSame(((DefaultJdkHttpClient) registry.getDefaultClient()).getMessageBodyHandlerRegistry(), first.getMessageBodyHandlerRegistry(), "regular client");
                assertEquals("direct", second.toBlocking().retrieve(url));
            }
        }
    }

    @Test
    void closingTheBlockingViewOfARegularClientKeepsItOpen() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var regular = context.getBean(DefaultJdkHttpClientRegistry.class).getDefaultClient();
            var blocking = regular.toBlocking();
            blocking.close();
            assertTrue(blocking.isRunning(), "blocking view of a regular client");
            assertEquals("direct", regular.toBlocking().retrieve(url));
        }
    }
}
