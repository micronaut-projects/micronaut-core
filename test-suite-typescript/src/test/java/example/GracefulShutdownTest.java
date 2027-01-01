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
package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.runtime.graceful.GracefulShutdownManager;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An application that shuts down gracefully waits for its TypeScript: the run time is one of the beans that are asked
 * to finish, and reports the calls its event loops have not finished.
 */
@MicronautTest
class GracefulShutdownTest {

    @Inject
    ApplicationContext context;

    @Inject
    GracefulShutdownManager manager;

    @Test
    void theRunTimeIsShutDownGracefullyWithTheApplication() throws Exception {
        JsRuntime runtime = context.getBean(JsRuntime.class);
        assertTrue(context.getBeansOfType(GracefulShutdownCapable.class).contains(runtime));

        // nothing is in flight: the event loops answer once they have run what was queued for them
        runtime.shutdownGracefully().toCompletableFuture().get(20, TimeUnit.SECONDS);
        assertEquals(0, runtime.reportActiveTasks().orElseThrow());
        assertTrue(manager.reportActiveTasks().isPresent());
    }
}
