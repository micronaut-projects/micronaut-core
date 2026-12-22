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
package io.micronaut.http.gateway;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.context.scope.refresh.RefreshEvent;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A gateway that is disabled does not refresh the routes of its locators.
 */
class DisabledGatewayTest {

    static final String SPEC = "DisabledGatewayTest";

    @Test
    void aDisabledGatewayDoesNotRefreshItsLocators() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", SPEC,
            "micronaut.gateway.enabled", false,
            "micronaut.gateway.refresh-interval", "50ms"))) {
            assertFalse(context.containsBean(GatewayRouteRefresher.class));
            context.publishEvent(new RefreshEvent());
            Thread.sleep(300);
            assertEquals(0, context.getBean(CountingLocator.class).loads.get(), "the locator was not asked for routes");
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class CountingLocator implements GatewayRouteLocator {
        final AtomicInteger loads = new AtomicInteger();

        @Override
        public CompletionStage<List<GatewayRoute>> getRoutes() {
            loads.incrementAndGet();
            return CompletableFuture.completedFuture(List.of());
        }
    }
}
