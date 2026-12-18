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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpRequest;
import io.micronaut.web.router.RouteConditionContext;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The routes of a weight group under the context path of the server: the group matches the path
 * under the context path, as the router does.
 */
class WeightContextPathTest extends GatewayTestBase {

    static final String SPEC = "WeightContextPathTest";

    @Override
    String specName() {
        return SPEC;
    }

    @Override
    Map<String, Object> gatewayProperties() {
        return Map.of("micronaut.server.context-path", "/app");
    }

    @Test
    void theWeightedRoutesAreRoutedUnderTheContextPath() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < 60; i++) {
            RawHttp.Response response = get("/app/orders/inspect/x");
            assertEquals(200, response.status(), response.toString());
            assertEquals("/inspect/x", response.inspected("path"));
            counts.merge(response.header("X-Route"), 1, Integer::sum);
        }
        assertEquals(60, counts.getOrDefault("blue", 0) + counts.getOrDefault("green", 0), counts.toString());
        assertTrue(counts.getOrDefault("blue", 0) > 0 && counts.getOrDefault("green", 0) > 0, counts.toString());
    }

    @Test
    void theLocatedWeightedRoutesAreRoutedUnderTheContextPath() throws Exception {
        gateway.getApplicationContext().getBean(GatewayRouteRegistry.class).refresh().toCompletableFuture().get(10, java.util.concurrent.TimeUnit.SECONDS);
        // a path whose first segment is the context path
        for (int i = 0; i < 10; i++) {
            RawHttp.Response response = get("/app/app/inspect/x");
            assertEquals(200, response.status(), response.toString());
            assertEquals("/inspect/x", response.inspected("path"));
        }
    }

    @Test
    void aGroupMatchesThePathUnderTheContextPath() {
        GatewayRoute a = GatewayRoute.builder("a").uri("http://a").path("/orders/**").weight("g", 1).build();
        GatewayRoute b = GatewayRoute.builder("b").uri("http://b").path("/orders/**").weight("g", 0).build();
        WeightGroup group = WeightGroup.of(List.of(a, b), Map.of(), RouteConditionContext.fallback(), "/app/").get("g");
        assertEquals("a", group.chosen(HttpRequest.GET("/app/orders/1")));
        assertNull(group.chosen(HttpRequest.GET("/other/orders/1")), "not under the context path");
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Located implements GatewayRouteLocator {
        private final String upstream;

        Located(@Value("${test.upstream}") String upstream) {
            this.upstream = upstream;
        }

        @Override
        public java.util.concurrent.CompletionStage<List<GatewayRoute>> getRoutes() {
            return java.util.concurrent.CompletableFuture.completedFuture(List.of(
                GatewayRoute.builder("located-blue").path("/app/**").weight("located", 1).filters(GatewayFilters.stripPrefix(2)).uri(upstream).build(),
                GatewayRoute.builder("located-green").path("/app/**").weight("located", 1).filters(GatewayFilters.stripPrefix(2)).uri(upstream).build()));
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Routes implements GatewayRoutes {
        private final String upstream;

        Routes(@Value("${test.upstream}") String upstream) {
            this.upstream = upstream;
        }

        @Override
        public void routes(GatewayRouteBuilder gateway) {
            // the path filters see the path of the request, with the context path
            gateway.route("blue").path("/orders/**").weight("colors", 1)
                .filters(GatewayFilters.stripPrefix(2), GatewayFilters.addResponseHeader("X-Route", "blue")).uri(upstream);
            gateway.route("green").path("/orders/**").weight("colors", 1)
                .filters(GatewayFilters.stripPrefix(2), GatewayFilters.addResponseHeader("X-Route", "green")).uri(upstream);
        }
    }
}
