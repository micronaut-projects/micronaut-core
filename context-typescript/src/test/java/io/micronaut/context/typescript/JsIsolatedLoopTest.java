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

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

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

    // A close whose task the executor still had queued when the loop was cancelled, as a run that timed out is, ends
    // with the loop: the task that was dropped would never run
    @Test
    void aCloseWhoseTaskWasDroppedEndsWithTheLoop() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
             JsEventLoopGroup group = JsEventLoopGroup.create(engine, List.of(executor), new JsModuleFileSystem(), JsEventLoop.hostAccess(List.of()), null)) {
            JsEventLoop loop = group.isolated("cancelled");
            CountDownLatch held = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CompletableFuture<Boolean> holding = loop.submit(() -> {
                held.countDown();
                return hold(release);
            });
            assertTrue(held.await(10, TimeUnit.SECONDS));
            Thread closing = Thread.ofPlatform().start(loop::close);
            // the close task is queued behind the one that holds the loop
            waitUntilWaiting(closing);
            loop.cancel();
            closing.join(Duration.ofSeconds(10));
            assertFalse(closing.isAlive(), "close() still waits for a task the cancelled loop dropped");
            release.countDown();
            holding.handle((value, failure) -> value).get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    // Two closes at once, as the end of a run of Vitest and the end of its stream are: both end
    @Test
    void twoClosesAtOnceBothEnd() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
             JsEventLoopGroup group = JsEventLoopGroup.create(engine, List.of(executor), new JsModuleFileSystem(), JsEventLoop.hostAccess(List.of()), null)) {
            for (int round = 0; round < 20; round++) {
                JsEventLoop loop = group.isolated("round-" + round);
                CountDownLatch release = new CountDownLatch(1);
                loop.submit(() -> hold(release));
                Thread first = Thread.ofPlatform().start(loop::close);
                Thread second = Thread.ofPlatform().start(loop::close);
                waitUntilWaiting(first);
                waitUntilWaiting(second);
                release.countDown();
                first.join(Duration.ofSeconds(10));
                second.join(Duration.ofSeconds(10));
                assertFalse(first.isAlive() || second.isAlive(), "a close of round " + round + " did not end");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    // holds the thread of a loop until it is released, or interrupted as an executor that shuts down does
    private static boolean hold(CountDownLatch release) {
        try {
            return release.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void waitUntilWaiting(Thread thread) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING && thread.isAlive() && System.nanoTime() < until) {
            Thread.sleep(5);
        }
    }
}
