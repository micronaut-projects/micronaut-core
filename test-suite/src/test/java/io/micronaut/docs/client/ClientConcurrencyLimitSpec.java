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
package io.micronaut.docs.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ClientConcurrencyLimitSpec {

    @Test
    void requestUsesConfiguredLimit() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", "ClientConcurrencyLimitSpec"));
             InventoryFetcher fetcher = new InventoryFetcher()) {
            String inventoryUrl = server.getURL() + "/inventory";
            assertEquals("available", fetcher.fetch(inventoryUrl));
            assertEquals("available", fetcher.fetch(inventoryUrl));
            // another client of the same configuration shares its permits
            try (HttpClient other = HttpClient.create(null, fetcher.configuration)) {
                assertEquals("available", other.toBlocking().retrieve(inventoryUrl));
            }
            var limiter = fetcher.configuration.getConcurrencyLimiter();
            assertNotNull(limiter);
            assertEquals(64, limiter.getMaxConcurrent());
            assertEquals(3, limiter.getAcquiredCount());
        }
    }

    // tag::limit[]
    static class InventoryFetcher implements AutoCloseable {
        // keep one configuration: the clients created from it share its 64 permits
        final DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        private final HttpClient client;

        InventoryFetcher() {
            configuration.setMaxConcurrentRequests(64);
            client = HttpClient.create(null, configuration);
        }

        String fetch(String absoluteUrl) {
            return client.toBlocking().retrieve(absoluteUrl);
        }

        @Override
        public void close() {
            client.close();
        }
    }
    // end::limit[]

    @Requires(property = "spec.name", value = "ClientConcurrencyLimitSpec")
    @Controller("/inventory")
    static class InventoryController {
        @Get
        String inventory() {
            return "available";
        }
    }
}
