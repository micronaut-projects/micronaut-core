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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A group that an event loop of a run time asks for on its own executor is refused before any of its loops starts, so
 * that the refusal leaves no loop behind on the other executors.
 */
class JsEventLoopGroupCreateTest extends AbstractJsApiTest {

    @Test
    void aGroupThatWouldRunOnTheCallingLoopIsRefusedBeforeALoopStarts() throws Exception {
        ScheduledThreadPoolExecutor other = new ScheduledThreadPoolExecutor(1);
        try {
            JsEventLoop loop = group.loops().get(0);
            ScheduledExecutorService own = (ScheduledExecutorService) netty.iterator().next();

            String refused = loop.submit(() -> {
                try {
                    JsEventLoopGroup.create(engine, List.of(other, own), modules, JsEventLoop.hostAccess(List.of()), null).close();
                    return "created";
                } catch (IllegalStateException e) {
                    return e.getMessage();
                }
            }).get(10, TimeUnit.SECONDS);

            assertEquals("The JavaScript event loops are closed, or are being closed", refused);
            // nothing was started on the executor that comes before the refused one
            assertEquals(0, other.getTaskCount());
        } finally {
            other.shutdownNow();
        }
    }
}
