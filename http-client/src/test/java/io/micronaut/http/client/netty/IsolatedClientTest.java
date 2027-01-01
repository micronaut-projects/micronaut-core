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
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ContextlessMessageBodyHandlerRegistry;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.context.scope.refresh.RefreshEvent;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.DefaultNameResolver;
import io.netty.resolver.NoopAddressResolverGroup;
import io.netty.util.concurrent.EventExecutor;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The settings an isolated client copies are covered by IsolatedHttpClientConfigurationTest.
class IsolatedClientTest {
    @Test
    void sharesTheEventLoopsButNotTheConnections() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var registry = context.getBean(HttpClientRegistry.class);
            var regular = (DefaultHttpClient) registry.getDefaultClient();
            try (var isolated = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertSame(regular.connectionManager().getGroup(), isolated.connectionManager().getGroup(), "event loop group");
                assertNotSame(regular.connectionManager(), isolated.connectionManager(), "connection manager");
                assertTrue(isolated.isRunning(), "running before close");
                isolated.close();
                assertFalse(isolated.isRunning(), "running after close");
                assertTrue(regular.isRunning(), "regular client still running");
            }
        }
    }

    @Test
    void usesTheConfiguredEventLoopGroup() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.netty.event-loops.isolated.num-threads", 1))) {
            var configuration = new DefaultHttpClientConfiguration();
            configuration.setEventLoopGroup("isolated");
            try (var isolated = (DefaultHttpClient) context.getBean(HttpClientRegistry.class).createIsolatedClient(configuration)) {
                assertSame(context.getBean(EventLoopGroup.class, Qualifiers.byName("isolated")), isolated.connectionManager().getGroup(), "event loop group");
            }
        }
    }

    @Test
    void namesAMissingAddressResolverGroup() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var configuration = new DefaultHttpClientConfiguration();
            configuration.setAddressResolverGroupName("missing-group");
            var registry = context.getBean(HttpClientRegistry.class);
            var e = assertThrows(ConfigurationException.class, () -> registry.createIsolatedClient(configuration));
            assertTrue(e.getMessage().contains("'missing-group'"), e.getMessage());
            assertTrue(e.getMessage().contains("address-resolver-group-name"), e.getMessage());
        }
    }

    @Test
    void usesTheConfiguredAddressResolverGroup() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class)) {
            var context = server.getApplicationContext();
            var resolvers = new AtomicInteger();
            context.registerSingleton(AddressResolverGroup.class, new AddressResolverGroup<InetSocketAddress>() {
                @Override
                protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
                    resolvers.incrementAndGet();
                    return new DefaultNameResolver(executor).asAddressResolver();
                }
            }, Qualifiers.byName("isolated-test"));
            var configuration = new DefaultHttpClientConfiguration();
            configuration.setAddressResolverGroupName("isolated-test");
            String url = "http://localhost:" + server.getPort() + "/missing-isolated";
            try (var isolated = context.getBean(HttpClientRegistry.class).createIsolatedClient(configuration)) {
                assertEquals(404, assertThrows(HttpClientResponseException.class, () -> isolated.toBlocking().exchange(url)).code());
            }
            assertTrue(resolvers.get() > 0, "resolvers created by the configured group");
        }
    }

    @Test
    void resolvesOffTheEventLoopsUnlessAGroupIsNamed() throws Exception {
        HttpServer server = okServer();
        var eventLoop = new DefaultEventLoop();
        var context = ApplicationContext.run();
        var registry = context.getBean(HttpClientRegistry.class);
        var roundRobin = new DefaultHttpClientConfiguration();
        roundRobin.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN);
        var noop = new DefaultHttpClientConfiguration();
        noop.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP);
        OffloadedAddressResolverGroup shared;
        try (var first = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration());
             var second = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration());
             var thirdRoundRobin = (DefaultHttpClient) registry.createIsolatedClient(roundRobin);
             var fourthNoop = (DefaultHttpClient) registry.createIsolatedClient(noop)) {
            shared = assertInstanceOf(OffloadedAddressResolverGroup.class, first.connectionManager().getResolverGroup(), "default mode");
            assertSame(shared, second.connectionManager().getResolverGroup(), "the isolated clients share the group");
            var roundRobinGroup = assertInstanceOf(OffloadedAddressResolverGroup.class, thirdRoundRobin.connectionManager().getResolverGroup(), "round-robin mode");
            assertNotSame(shared, roundRobinGroup, "a group per mode");
            assertSame(NoopAddressResolverGroup.INSTANCE, fourthNoop.connectionManager().getResolverGroup(), "NOOP mode");
            assertEquals("ok", first.toBlocking().retrieve(urlOf(server)), "a fetch through the group");
            var resolver = shared.getResolver(eventLoop);
            context.close();
            var resolution = resolver.resolve(InetSocketAddress.createUnresolved("localhost", 80));
            assertTrue(resolution.await(5, TimeUnit.SECONDS), "completed");
            assertFalse(resolution.isSuccess(), "the registry closes the group");
        } finally {
            server.stop(0);
            eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    private static HttpServer okServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                exchange.sendResponseHeaders(200, body.length);
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    @Test
    void sharesTheBuiltInBodyHandlers() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var registry = context.getBean(HttpClientRegistry.class);
            try (var first = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration());
                 var second = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertSame(first.getHandlerRegistry(), second.getHandlerRegistry(), "isolated clients");
                // a shared registry that could be cast back to its mutable type would let one client
                // add a handler that every other isolated client uses
                assertFalse(first.getHandlerRegistry() instanceof ContextlessMessageBodyHandlerRegistry, "shared registry is read-only");
                assertNotSame(((DefaultHttpClient) registry.getDefaultClient()).getHandlerRegistry(), first.getHandlerRegistry(), "regular client");
            }
        }
    }

    @Test
    void theBuiltInBodyHandlersReadJsonOnlyWithAMapper() {
        var withoutMapper = NettyHttpClient.createDefaultMessageBodyHandlerRegistry(null);
        assertTrue(withoutMapper.findReader(Argument.STRING, MediaType.TEXT_PLAIN_TYPE).isPresent(), "text without a mapper");
        assertTrue(withoutMapper.findReader(Argument.mapOf(String.class, Object.class), MediaType.APPLICATION_JSON_TYPE).isEmpty(), "no JSON without a mapper");

        // a client built without a registry gets the built-in handlers, with the default mapper
        try (var client = DefaultHttpClient.builder().build()) {
            assertTrue(client.getHandlerRegistry().findReader(Argument.mapOf(String.class, Object.class), MediaType.APPLICATION_JSON_TYPE).isPresent(), "JSON with the default mapper");
        }
    }

    @Test
    void closingAClientStopsTrackingIt() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var registry = context.getBean(DefaultNettyHttpClientRegistry.class);
            var isolated = registry.createIsolatedClient(new DefaultHttpClientConfiguration());
            assertTrue(registry.tracks(isolated.getNettyHttpClient()), "tracked while open");
            isolated.close();
            assertFalse(registry.tracks(isolated.getNettyHttpClient()), "tracked after close");
        }
    }

    @Test
    void keepsItsConnectionsOnARefresh() throws IOException {
        List<Integer> clientPorts = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            clientPorts.add(exchange.getRemoteAddress().getPort());
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                exchange.sendResponseHeaders(200, body.length);
                out.write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try (ApplicationContext context = ApplicationContext.run()) {
            var registry = context.getBean(HttpClientRegistry.class);
            try (var isolated = registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertTrue(reusesAConnectionAfterARefresh(context, isolated, url, clientPorts), "the isolated client reuses its connection");
            }
            try (var regular = context.createBean(HttpClient.class, url)) {
                assertFalse(reusesAConnectionAfterARefresh(context, regular, url, clientPorts), "a regular client opens a new connection");
            }
        } finally {
            server.stop(0);
        }
    }

    /**
     * A response can reach the caller just before its connection is back in the pool. The next request
     * then opens another connection, so this looks at several requests.
     *
     * @return Whether a request after a refresh used a connection opened before it
     */
    private static boolean reusesAConnectionAfterARefresh(ApplicationContext context, HttpClient client, String url, List<Integer> clientPorts) {
        clientPorts.clear();
        client.toBlocking().retrieve(url);
        List<Integer> before = List.copyOf(clientPorts);
        context.publishEvent(new RefreshEvent());
        for (int i = 0; i < 5; i++) {
            client.toBlocking().retrieve(url);
        }
        return clientPorts.stream().skip(before.size()).anyMatch(before::contains);
    }

    @Test
    void closingTheBlockingViewClosesTheClient() {
        try (ApplicationContext context = ApplicationContext.run()) {
            var isolated = context.getBean(HttpClientRegistry.class).createIsolatedClient(new DefaultHttpClientConfiguration());
            isolated.toBlocking().close();
            assertFalse(isolated.isRunning(), "running after closing the blocking view");
        }
    }

    @Test
    void closingTheRegistryClosesOpenIsolatedClients() {
        var context = ApplicationContext.run();
        var isolated = context.getBean(HttpClientRegistry.class).createIsolatedClient(new DefaultHttpClientConfiguration());
        assertTrue(isolated.isRunning(), "running before the registry closes");
        context.close();
        assertFalse(isolated.isRunning(), "running after the registry closes");
    }

    @Test
    void skipsTheApplicationClientCustomizers() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class)) {
            var context = server.getApplicationContext();
            var registry = context.getBean(HttpClientRegistry.class);
            var calls = new AtomicInteger();
            context.getBean(NettyClientCustomizer.Registry.class).register(new NettyClientCustomizer() {
                @Override
                public void onInitialPipelineBuilt() {
                    calls.incrementAndGet();
                }
            });
            var regular = (DefaultHttpClient) registry.getDefaultClient();
            String url = server.getURL() + "/missing-isolated";
            try (var isolated = (DefaultHttpClient) registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertEquals(404, assertThrows(HttpClientResponseException.class, () -> isolated.toBlocking().exchange(url)).code());
                assertEquals(0, calls.get(), "customizer calls for the isolated client");
            }
            assertEquals(404, assertThrows(HttpClientResponseException.class, () -> regular.toBlocking().exchange(url)).code());
            assertTrue(calls.get() > 0, "customizer calls for the regular client");
        }
    }

    /**
     * @param server A server bound to the loopback address
     * @return Its root URL, with an IPv6 address in brackets when the JVM prefers IPv6
     */
    private static String urlOf(HttpServer server) {
        InetSocketAddress address = server.getAddress();
        try {
            return new URI("http", null, address.getAddress().getHostAddress(), address.getPort(), "/", null, null).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
