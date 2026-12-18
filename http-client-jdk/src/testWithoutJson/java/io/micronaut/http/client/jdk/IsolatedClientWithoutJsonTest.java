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
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IsolatedClientWithoutJsonTest {
    @Test
    void bothClientsCanFetchBytesWithoutJsonAndCloseIndependently() throws Exception {
        byte[] response = {1, 2, 3};
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (ApplicationContext context = ApplicationContext.run()) {
            assertFalse(context.containsBean(JsonMapper.class));
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            var netty = context.getBean(HttpClientRegistry.class);
            var jdk = context.getBean(DefaultJdkHttpClientRegistry.class);
            assertFalse(netty instanceof DefaultJdkHttpClientRegistry);
            try (HttpClient isolated = netty.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                assertArrayEquals(response, isolated.toBlocking().retrieve(url, byte[].class));
            }
            var regular = jdk.getDefaultClient();
            var isolated = jdk.createIsolatedClient(new DefaultHttpClientConfiguration());
            try (isolated) {
                assertArrayEquals(response, isolated.toBlocking().retrieve(url, byte[].class));
                assertTrue(isolated.isRunning(), "isolated client running before close");
            }
            assertTrue(isolated.transport().client.awaitTermination(Duration.ofSeconds(5)), "transport terminated");
            assertFalse(isolated.isRunning(), "isolated client running after close");
            assertArrayEquals(response, regular.toBlocking().retrieve(url, byte[].class));
        } finally {
            server.stop(0);
        }
    }
}
