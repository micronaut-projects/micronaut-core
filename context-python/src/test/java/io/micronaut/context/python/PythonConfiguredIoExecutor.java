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

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.executor.ExecutorFactory;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;

/**
 * An {@code io} executor that replaces the default one and is built from the primary GraalPy context.
 */
@Factory
@Requires(property = PythonConfiguredIoExecutor.ENABLED, value = "true")
class PythonConfiguredIoExecutor {

    static final String ENABLED = "test.python-configured-io.enabled";
    static final String VIRTUAL = "test.python-configured-io.virtual";
    static final String THREAD_NAME = "python-configured-io";

    @Singleton
    @Named(TaskExecutors.IO)
    @Replaces(value = ExecutorService.class, factory = ExecutorFactory.class, named = TaskExecutors.IO)
    ExecutorService io(@Named(PYTHON) Context python, @io.micronaut.context.annotation.Value("${" + VIRTUAL + ":false}") boolean virtual) {
        int threads = python.eval(PYTHON, "1").asInt();
        return Executors.newFixedThreadPool(threads, virtual
            ? Thread.ofVirtual().name(THREAD_NAME).factory()
            : Thread.ofPlatform().daemon().name(THREAD_NAME).factory());
    }
}
