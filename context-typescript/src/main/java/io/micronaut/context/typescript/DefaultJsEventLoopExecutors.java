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

import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Event loops of their own for an application that has no server to share them with: as many threads as
 * {@code micronaut.typescript.event-loops} says.
 */
@Singleton
@BootstrapContextCompatible
@Requires(missingBeans = JsEventLoopExecutors.class)
@Internal
final class DefaultJsEventLoopExecutors implements JsEventLoopExecutors, AutoCloseable {

    private final List<ScheduledExecutorService> executors = new ArrayList<>();

    DefaultJsEventLoopExecutors(JsConfiguration configuration) {
        for (int i = 0; i < configuration.getEventLoops(); i++) {
            executors.add(eventLoop(i));
        }
    }

    static ScheduledExecutorService eventLoop(int index) {
        String name = "typescript-loop-" + index;
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public List<? extends ScheduledExecutorService> executors() {
        return executors;
    }

    /**
     * Stops the threads at once. The run time is destroyed before this bean, which it is injected with, and has
     * closed the contexts by then: what is still queued for a thread would run JavaScript in a context that is
     * closed. What a graceful shutdown waits for is the calls in flight, which {@link JsRuntime} knows, whoever
     * supplies the threads; see {@link JsRuntime#shutdownGracefully()}.
     */
    @Override
    @PreDestroy
    public void close() {
        executors.forEach(ScheduledExecutorService::shutdownNow);
    }
}
