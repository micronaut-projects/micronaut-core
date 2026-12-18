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
package io.micronaut.http.client.netty;

import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ContextlessMessageBodyHandlerRegistry;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.IsolatedHttpClientConfiguration;
import io.netty.resolver.NoopAddressResolverGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The isolated clients that {@link HttpClient#createIsolated(HttpClientConfiguration)} creates
 * outside an application.
 */
class IsolatedClientWithoutContextTest {
    private HttpServer server;
    private String root;

    @BeforeEach
    void startServer() throws IOException, URISyntaxException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            boolean redirect = exchange.getRequestURI().getPath().equals("/moved");
            byte[] body = "direct".getBytes(StandardCharsets.UTF_8);
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                if (redirect) {
                    exchange.getResponseHeaders().add("Location", "/");
                    exchange.sendResponseHeaders(302, -1);
                } else {
                    exchange.sendResponseHeaders(200, body.length);
                    out.write(body);
                }
            }
        });
        server.start();
        InetSocketAddress address = server.getAddress();
        root = new URI("http", null, address.getAddress().getHostAddress(), address.getPort(), "/", null, null).toString();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void createsAnIsolatedNettyClient() {
        var settings = new DefaultHttpClientConfiguration();
        settings.setFollowRedirects(true);
        settings.setMaxContentLength(1024);
        try (var client = assertInstanceOf(DefaultHttpClient.class, HttpClient.createIsolated(settings))) {
            var configuration = assertInstanceOf(IsolatedHttpClientConfiguration.class, client.getConfiguration());
            assertEquals(1024, configuration.getMaxContentLength(), "copies the limits");
            assertFalse(configuration.isFollowRedirects(), "ignores the redirect setting");

            assertEquals("direct", client.toBlocking().retrieve(root));
            HttpResponse<String> moved = client.toBlocking().exchange(HttpRequest.GET(root + "moved"), String.class);
            assertEquals(302, moved.code(), "does not follow the redirect");
        }
    }

    @Test
    void sharesReadOnlyBuiltInBodyHandlersThatReadJson() {
        var factory = new NettyHttpClientFactory();
        try (var first = (DefaultHttpClient) factory.createIsolatedClient(new DefaultHttpClientConfiguration());
             var second = (DefaultHttpClient) factory.createIsolatedClient(new DefaultHttpClientConfiguration());
             var regular = (DefaultHttpClient) factory.createClient(null)) {
            assertSame(first.getHandlerRegistry(), second.getHandlerRegistry(), "isolated clients share the handlers");
            assertFalse(first.getHandlerRegistry() instanceof ContextlessMessageBodyHandlerRegistry, "shared registry is read-only");
            assertNotSame(regular.getHandlerRegistry(), first.getHandlerRegistry(), "regular client");
            assertTrue(first.getHandlerRegistry().findReader(Argument.mapOf(String.class, Object.class), MediaType.APPLICATION_JSON_TYPE).isPresent(),
                "JSON with the mapper on the classpath");
        }
    }

    @Test
    void resolvesOffItsEventLoopsAndClosesThemWithTheClient() {
        var roundRobin = new DefaultHttpClientConfiguration();
        roundRobin.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN);
        var noop = new DefaultHttpClientConfiguration();
        noop.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP);
        var factory = new NettyHttpClientFactory();
        var first = (DefaultHttpClient) factory.createIsolatedClient(new DefaultHttpClientConfiguration());
        try (first;
             var second = (DefaultHttpClient) factory.createIsolatedClient(new DefaultHttpClientConfiguration());
             var third = (DefaultHttpClient) factory.createIsolatedClient(roundRobin);
             var fourth = (DefaultHttpClient) factory.createIsolatedClient(noop)) {
            var shared = assertInstanceOf(OffloadedAddressResolverGroup.class, first.connectionManager().getResolverGroup(), "default mode");
            assertSame(shared, second.connectionManager().getResolverGroup(), "the clients share the group of a mode");
            assertNotSame(shared, assertInstanceOf(OffloadedAddressResolverGroup.class, third.connectionManager().getResolverGroup()), "a group per mode");
            assertSame(NoopAddressResolverGroup.INSTANCE, fourth.connectionManager().getResolverGroup(), "NOOP mode");
            assertNotSame(first.connectionManager().eventLoopGroup(), second.connectionManager().eventLoopGroup(), "each client owns its event loops");
            assertEquals("direct", first.toBlocking().retrieve(root), "a fetch through the group");
        }
        assertTrue(first.connectionManager().eventLoopGroup().isShuttingDown(), "closing the client closes its event loops");
    }

    @Test
    void rejectsANamedAddressResolverGroup() {
        var settings = new DefaultHttpClientConfiguration();
        settings.setAddressResolverGroupName("checked");

        var e = assertThrows(ConfigurationException.class, () -> HttpClient.createIsolated(settings));
        assertTrue(e.getMessage().contains("'checked'") && e.getMessage().contains("HttpClientRegistry#createIsolatedClient"), e.getMessage());
    }

    @Test
    void usesItsOwnEventLoopsWhicheverGroupIsNamed() {
        var settings = new DefaultHttpClientConfiguration();
        // without an application there is no event loop group to look up by name
        settings.setEventLoopGroup("other");
        try (var client = (DefaultHttpClient) HttpClient.createIsolated(settings)) {
            assertFalse(client.connectionManager().eventLoopGroup().isShuttingDown(), "its own event loops");
            assertEquals("direct", client.toBlocking().retrieve(root));
        }
    }
}
