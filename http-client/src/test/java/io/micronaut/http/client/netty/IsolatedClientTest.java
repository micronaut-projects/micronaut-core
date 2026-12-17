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
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IsolatedClientTest {
    @Test
    void sharesEventLoopsButSkipsApplicationCustomizersAndTlsSettings() {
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
            var source = new DefaultHttpClientConfiguration();
            var ssl = new ClientSslConfiguration();
            ssl.setInsecureTrustAllCertificates(true);
            ssl.setEndpointIdentification(false);
            source.setSslConfiguration(ssl);
            source.setMaxContentLength(12345);
            source.setExpectContinueTimeout(null);
            source.getConnectionPoolConfiguration().setEnabled(false);
            try (var isolated = (DefaultHttpClient) registry.createIsolatedClient(source)) {
                var copy = isolated.getConfiguration();
                assertEquals(12345, copy.getMaxContentLength());
                assertTrue(copy.getExpectContinueTimeout().isEmpty());
                assertNotSame(source.getConnectionPoolConfiguration(), copy.getConnectionPoolConfiguration());
                assertFalse(copy.getConnectionPoolConfiguration().isEnabled());
                var isolatedSsl = (ClientSslConfiguration) copy.getSslConfiguration();
                assertFalse(isolatedSsl.isInsecureTrustAllCertificates());
                assertTrue(isolatedSsl.isEndpointIdentification());
                assertSame(regular.connectionManager().getGroup(), isolated.connectionManager().getGroup());
                assertNotSame(regular.connectionManager(), isolated.connectionManager());
                String url = server.getURL() + "/missing-isolated";
                assertEquals(404, assertThrows(HttpClientResponseException.class, () -> isolated.toBlocking().exchange(url)).code());
                assertEquals(0, calls.get());
                assertEquals(404, assertThrows(HttpClientResponseException.class, () -> regular.toBlocking().exchange(url)).code());
                assertTrue(calls.get() > 0);
            }
            source.setExpectContinueTimeout(Duration.ofMillis(120));
            try (var isolated = (DefaultHttpClient) registry.createIsolatedClient(source)) {
                assertEquals(Optional.of(Duration.ofMillis(120)), isolated.getConfiguration().getExpectContinueTimeout());
            }
        }
    }
}
