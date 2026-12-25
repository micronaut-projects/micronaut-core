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
package example.react;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Spike V1: how many pages a second the same application renders with a rendering context for each event loop and
 * with the pool of the React module. A measurement to read, not a test: it asserts nothing, and runs only where
 * {@code -Pmicronaut.typescript.react-benchmark} asks for it.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.react-benchmark", matches = ".+")
class ReactRenderComparisonTest {

    private static final int CLIENTS = 8;
    private static final int WARM_UP = 1500;
    private static final int MEASURED = 4000;

    @Test
    void pagesASecond() throws Exception {
        Assumptions.assumeTrue(getClass().getClassLoader().getResource("views/ssr-components.mjs") != null, "No React server bundle is on the class path");
        for (int round = 1; round <= 4; round++) {
            for (boolean eventLoops : new boolean[] {true, false}) {
                System.out.printf("[react-benchmark] round %d, %s: %.0f pages/s%n", round, eventLoops ? "a context for each event loop" : "the pool of the React module", measure(eventLoops));
            }
        }
    }

    private static double measure(boolean eventLoops) throws Exception {
        Map<String, Object> properties = Map.of(
            "micronaut.server.port", -1,
            EventLoopReactContexts.ENABLED, String.valueOf(eventLoops));
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
             HttpClient client = HttpClient.create(server.getURL());
             ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            BlockingHttpClient blocking = client.toBlocking();
            request(clients, blocking, WARM_UP);
            long start = System.nanoTime();
            request(clients, blocking, MEASURED);
            return MEASURED / ((System.nanoTime() - start) / 1_000_000_000d);
        }
    }

    private static void request(ExecutorService clients, BlockingHttpClient client, int count) throws Exception {
        List<Future<?>> running = new ArrayList<>();
        for (int i = 0; i < CLIENTS; i++) {
            running.add(clients.submit(() -> {
                for (int j = 0; j < count / CLIENTS; j++) {
                    if (!client.retrieve("/pages/hello/Sam").contains("Hello there")) {
                        throw new IllegalStateException("Not the page");
                    }
                }
            }));
        }
        for (Future<?> client1 : running) {
            client1.get(120, TimeUnit.SECONDS);
        }
    }
}
