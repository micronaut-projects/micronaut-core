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

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
