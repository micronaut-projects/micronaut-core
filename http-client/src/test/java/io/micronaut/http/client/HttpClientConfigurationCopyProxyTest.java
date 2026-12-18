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
package io.micronaut.http.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A copy can turn off the proxy of the configuration it was made from, as a client that must reach
 * hosts directly does.
 */
class HttpClientConfigurationCopyProxyTest {
    private static final String SPEC = "HttpClientConfigurationCopyProxyTest";

    @Test
    void aCopyWithoutAProxyConnectsDirectly() throws Exception {
        try (RejectingProxy proxy = new RejectingProxy();
             EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            var proxied = new DefaultHttpClientConfiguration();
            proxied.setProxyType(Proxy.Type.HTTP);
            proxied.setProxyAddress(new InetSocketAddress("127.0.0.1", proxy.port()));
            HttpClientConfiguration direct = proxied.copy();
            direct.setProxyType(Proxy.Type.DIRECT);
            direct.setProxyAddress(null); // a DIRECT type with an address fails to connect
            direct.setProxySelector(null);

            try (HttpClient viaProxy = HttpClient.create(server.getURL(), proxied);
                 HttpClient withoutProxy = HttpClient.create(server.getURL(), direct)) {
                assertThrows(HttpClientException.class, () -> viaProxy.toBlocking().retrieve("/copy-proxy"));
                int proxiedConnections = proxy.connections();
                assertTrue(proxiedConnections > 0, "the original configuration goes through the proxy");
                assertEquals("direct", withoutProxy.toBlocking().retrieve("/copy-proxy"));
                assertEquals(proxiedConnections, proxy.connections(), "the copy does not go through the proxy");
            }
            assertEquals(Proxy.Type.HTTP, proxied.getProxyType());
        }
    }

    /**
     * A proxy that holds its port for the whole test, so no other listener can take it, and closes
     * every connection it accepts.
     */
    private static final class RejectingProxy implements AutoCloseable {
        private final ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final AtomicInteger connections = new AtomicInteger();
        private final Thread acceptor = Thread.ofPlatform().daemon().start(this::rejectAll);

        RejectingProxy() throws IOException {
        }

        int port() {
            return socket.getLocalPort();
        }

        int connections() {
            return connections.get();
        }

        private void rejectAll() {
            while (!socket.isClosed()) {
                try (Socket ignored = socket.accept()) {
                    connections.incrementAndGet();
                } catch (IOException e) {
                    // the socket was closed at the end of the test
                }
            }
        }

        @Override
        public void close() throws Exception {
            socket.close();
            acceptor.join(5_000);
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Controller("/copy-proxy")
    static class DirectController {
        @Get
        String get() {
            return "direct";
        }
    }
}
