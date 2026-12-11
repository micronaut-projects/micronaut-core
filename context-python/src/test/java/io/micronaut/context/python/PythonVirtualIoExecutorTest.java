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
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Python routes and calls run on the {@code io} executor, which therefore must not use virtual threads.
 */
final class PythonVirtualIoExecutorTest {

    @Test
    void anApplicationWhoseIoExecutorIsVirtualFailsToStart() {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> ApplicationContext.run(Map.of(
            "micronaut.executors.io.virtual", true
        )).close());

        Throwable cause = failure;
        while (cause != null && !(cause instanceof ConfigurationException)) {
            cause = cause.getCause();
        }
        assertNotNull(cause, () -> "the startup failure must come from the configuration: " + failure);
        String message = cause.getMessage();
        assertTrue(message.contains("micronaut.executors.io.virtual to false"), message);
        assertTrue(message.contains("MICRONAUT_EXECUTORS_IO_VIRTUAL=false"), message);
    }

    @Test
    void anApplicationWhoseIoExecutorUsesPlatformThreadsStarts() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.io.type", "cached",
            "micronaut.executors.io.virtual", false
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }

    @Test
    void aVirtualBlockingExecutorDoesNotStopTheApplication() {
        // a Python call started on a virtual thread of the blocking executor moves to the io executor
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.blocking.type", "thread_per_task",
            "micronaut.executors.blocking.virtual", true
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }

    @Test
    void anApplicationWithoutPythonMayUseAVirtualIoExecutor() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonConfiguration.ENABLED_PROPERTY, false,
            "micronaut.executors.io.virtual", true
        ))) {
            assertFalse(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }
}
