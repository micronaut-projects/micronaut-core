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
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", "ClientConcurrencyLimitSpec"))) {
            // tag::limit[]
            String inventoryUrl = server.getURL() + "/inventory";
            DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
            configuration.setMaxConcurrentRequests(64);
            String inventory;
            try (HttpClient client = HttpClient.create(null, configuration)) {
                inventory = client.toBlocking().retrieve(inventoryUrl);
            }
            // end::limit[]
            assertEquals("available", inventory);
            var limiter = configuration.getConcurrencyLimiter();
            assertNotNull(limiter);
            assertEquals(64, limiter.getMaxConcurrent());
            assertEquals(1, limiter.getAcquiredCount());
        }
    }

    @Requires(property = "spec.name", value = "ClientConcurrencyLimitSpec")
    @Controller("/inventory")
    static class InventoryController {
        @Get
        String inventory() {
            return "available";
        }
    }
}
