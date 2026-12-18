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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.netty.util.concurrent.EventExecutor;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Runs JavaScript on the event loops that serve requests: those of the group the server's workers are configured
 * with, {@code micronaut.server.netty.worker.event-loop-group}, which is the default Netty group unless the
 * application says otherwise. How many there are is the group's to say:
 * {@code micronaut.netty.event-loops.<group>.num-threads}.
 */
@Singleton
@Requires(classes = EventLoopGroupRegistry.class)
@Requires(beans = EventLoopGroupRegistry.class)
@Internal
final class NettyJsEventLoopExecutors implements JsEventLoopExecutors {

    private final EventLoopGroupRegistry registry;
    private final String workerGroup;

    /**
     * @param registry The event loop groups of the application
     * @param workerGroup The name of the group the server serves requests on, which is the default group unless the
     *     server is configured with one of its own
     */
    NettyJsEventLoopExecutors(EventLoopGroupRegistry registry, @Value("${micronaut.server.netty.worker.event-loop-group:default}") String workerGroup) {
        this.registry = registry;
        this.workerGroup = workerGroup;
    }

    @Override
    @SuppressWarnings("resource") // the group is the registry's, which shuts it down
    public List<? extends ScheduledExecutorService> executors() {
        List<EventExecutor> executors = new ArrayList<>();
        registry.getEventLoopGroup(workerGroup).orElseGet(registry::getDefaultEventLoopGroup).forEach(executors::add);
        return executors;
    }
}
