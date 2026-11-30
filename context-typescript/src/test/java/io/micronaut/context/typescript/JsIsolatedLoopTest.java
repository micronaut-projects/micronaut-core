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
package io.micronaut.context.typescript;

import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that isolated event loops created by {@link JsEventLoopGroup#isolated(String)} have their own module
 * caches, globals, stand-in modules, and bean instances without leaking state across runs or into application loops.
 */
class JsIsolatedLoopTest {

    @Test
    void isolatedLoopsDoNotShareModuleStateGlobalsOrStandIns() throws Exception {
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/app/dep.js", "export function value() { return 'real'; }\n")
            .module("/app/state.js", """
                import { value } from './dep.js';
                export let count = 0;
                export function bump() {
                    count++;
                    return count + ':' + value();
                }
                """);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
             JsEventLoopGroup group = JsEventLoopGroup.create(engine, List.of(executor), modules, JsEventLoop.hostAccess(List.of()), null)) {
            // Load the real module on the application loop first
            String appBefore = group.first().submit(() -> group.first().exported("/app/state.js", "bump").execute().asString()).get();
            assertEquals("1:real", appBefore);

            // First isolated loop mocks /app/dep.js and mutates module state and globalThis
            try (JsEventLoop first = group.isolated("run-1")) {
                String result = first.submit(() -> {
                    modules.standIn("/app/dep.js", "export function value() { return 'mocked'; }\n");
                    first.context().eval("js", "globalThis.__isolatedLeak = 'from-run-1';");
                    return first.exported("/app/state.js", "bump").execute().asString();
                }).get();
                assertEquals("1:mocked", result);
            }

            // Second isolated loop sees fresh module state, the real /app/dep.js, and no global leak
            try (JsEventLoop second = group.isolated("run-2")) {
                String result = second.submit(() -> {
                    Value leaked = second.context().eval("js", "globalThis.__isolatedLeak");
                    assertTrue(leaked.isNull());
                    return second.exported("/app/state.js", "bump").execute().asString();
                }).get();
                assertEquals("1:real", result);
            }

            // Application loop retains its own untouched state and has no global leak
            String appAfter = group.first().submit(() -> {
                assertTrue(group.first().context().eval("js", "globalThis.__isolatedLeak").isNull());
                return group.first().exported("/app/state.js", "bump").execute().asString();
            }).get();
            assertEquals("2:real", appAfter);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void isolatedLoopsHoldTheirOwnBeanInstancesAndReleaseThemOnClose() throws Exception {
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/app/counter.js", """
                export class Counter {
                    constructor() { this.value = 0; }
                    next() { return ++this.value; }
                }
                """);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
             JsEventLoopGroup group = JsEventLoopGroup.create(engine, List.of(executor), modules, JsEventLoop.hostAccess(List.of()), null)) {
            JsBean counter = new JsBean(group, "/app/counter.js", "Counter");
            assertEquals(1, counter.call("next", Value::asInt));

            JsEventLoop first = group.isolated("bean-run-1");
            try {
                int a = first.submit(() -> ((Value) counter.on(first)).invokeMember("next").asInt()).get();
                int b = first.submit(() -> ((Value) counter.on(first)).invokeMember("next").asInt()).get();
                assertEquals(1, a);
                assertEquals(2, b);
                assertTrue(group.contexts().contains(first));
            } finally {
                first.close();
            }

            assertFalse(group.contexts().contains(first));
            assertNull(first.isolatedBean(counter));

            // Application loop counter was untouched by the isolated run
            assertEquals(2, counter.call("next", Value::asInt));
        } finally {
            executor.shutdownNow();
        }
    }
}
