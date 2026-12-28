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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Context;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.concurrent.ExecutorService;

/**
 * Applies configured asyncio settings to generated static bridge methods.
 */
@Context
@Singleton
final class PythonAsyncioRuntimeConfigurer {

    private final PythonApplicationRuntime runtime;

    @Inject
    PythonAsyncioRuntimeConfigurer(PythonAsyncioConfiguration configuration,
                                   PythonPoolConfiguration poolConfiguration,
                                   PythonApplicationRuntime runtime,
                                   Collection<PythonEventLoopProvider> eventLoopProviders,
                                   @Nullable @Named(TaskExecutors.IO) BeanProvider<ExecutorService> executorServiceProvider) {
        PythonAsyncioRuntime.install(this, configuration.enabled(), poolConfiguration.maxEventLoopContexts(), eventLoopProviders, executorServiceProvider);
        this.runtime = runtime;
        runtime.pooledExecutorServiceProvider(executorServiceProvider);
    }

    /**
     * Remove the asyncio settings of the owning application context when it closes. A nested
     * application (one a test runs from Python) removes only its own: the enclosing application
     * keeps its event loops and blocking executor.
     */
    @PreDestroy
    void reset() {
        PythonAsyncioRuntime.uninstall(this);
        runtime.pooledExecutorServiceProvider(null);
    }
}
