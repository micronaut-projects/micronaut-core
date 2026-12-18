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
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A copy can turn off the proxy of the configuration it was made from, as a client that must reach
 * hosts directly does.
 */
class HttpClientConfigurationCopyProxyTest {
    private static final String SPEC = "HttpClientConfigurationCopyProxyTest";

    @Test
    void aCopyWithoutAProxyConnectsDirectly() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            var proxied = new DefaultHttpClientConfiguration();
            proxied.setProxyType(Proxy.Type.HTTP);
            proxied.setProxyAddress(new InetSocketAddress("127.0.0.1", closedPort));
            HttpClientConfiguration direct = proxied.copy();
            direct.setProxyType(Proxy.Type.DIRECT);
            direct.setProxyAddress(null); // a DIRECT type with an address fails to connect
            direct.setProxySelector(null);

            try (HttpClient viaProxy = HttpClient.create(server.getURL(), proxied);
                 HttpClient withoutProxy = HttpClient.create(server.getURL(), direct)) {
                assertThrows(HttpClientException.class, () -> viaProxy.toBlocking().retrieve("/copy-proxy"));
                assertEquals("direct", withoutProxy.toBlocking().retrieve("/copy-proxy"));
            }
            assertEquals(Proxy.Type.HTTP, proxied.getProxyType());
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
