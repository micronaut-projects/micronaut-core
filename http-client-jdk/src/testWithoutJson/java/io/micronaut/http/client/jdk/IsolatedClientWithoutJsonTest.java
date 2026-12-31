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
import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.netty.DefaultHttpClient;
import io.micronaut.http.client.netty.NettyHttpClientFactory;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("resource") // a client is used after it is closed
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
        server.createContext("/json", exchange -> {
            byte[] json = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        server.start();
        try (ApplicationContext context = ApplicationContext.run()) {
            assertFalse(context.containsBean(JsonMapper.class));
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            String jsonUrl = url + "json";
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

            try (HttpClient nettyIsolated = netty.createIsolatedClient(new DefaultHttpClientConfiguration());
                 HttpClient jdkIsolated = jdk.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                // without a JSON mapper a JSON body cannot be read: the error names the content type
                for (HttpClient client : List.of(nettyIsolated, jdkIsolated)) {
                    var e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(jsonUrl, Map.class));
                    assertTrue(e.getMessage().contains("[application/json]"), e.getMessage());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theClientsCreatedOutsideAnApplicationReadNoJson() {
        assertThrows(IllegalStateException.class, JsonMapper::createDefault, "no JSON mapper on the classpath");
        var factory = new JdkHttpClientFactory();
        try (var regular = (DefaultJdkHttpClient) factory.createClient(null, new DefaultHttpClientConfiguration())) {
            // the factory loads without a JSON mapper, but its regular clients still need one
            assertThrows(IllegalStateException.class, () -> regular.getMessageBodyHandlerRegistry().findReader(Argument.STRING, MediaType.TEXT_PLAIN_TYPE),
                "regular client handlers");
        }
        try (HttpClient netty = new NettyHttpClientFactory().createIsolatedClient(new DefaultHttpClientConfiguration());
             HttpClient jdk = factory.createIsolatedClient(new DefaultHttpClientConfiguration())) {
            var nettyHandlers = ((DefaultHttpClient) netty).getHandlerRegistry();
            var jdkHandlers = ((DefaultJdkHttpClient) jdk).getMessageBodyHandlerRegistry();
            for (var handlers : List.of(nettyHandlers, jdkHandlers)) {
                assertTrue(handlers.findReader(Argument.mapOf(String.class, Object.class), MediaType.APPLICATION_JSON_TYPE).isEmpty(), "no JSON reader");
                assertTrue(handlers.findReader(Argument.STRING, MediaType.TEXT_PLAIN_TYPE).isPresent(), "a text reader");
            }
        }
    }
}
