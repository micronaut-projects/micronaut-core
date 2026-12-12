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
package io.micronaut.inject.lifecycle.noreactivestreams;

import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * A bean whose {@code @PostConstruct} methods complete asynchronously, one of them private and so invoked by
 * reflection, created in {@link NoReactiveStreamsScenario} without Reactive Streams on the classpath.
 */
@Singleton
@Requires(property = "spec.name", value = "NoReactiveStreamsSpec")
public class AsyncInitBean {

    final List<String> events = new CopyOnWriteArrayList<>();

    @PostConstruct
    CompletionStage<Void> first() {
        events.add("first started");
        return later("first completed");
    }

    @PostConstruct
    private CompletionStage<Void> second() {
        events.add("second started");
        return later("second completed");
    }

    private CompletableFuture<Void> later(String event) {
        return CompletableFuture.runAsync(
            () -> events.add(event),
            CompletableFuture.delayedExecutor(50, TimeUnit.MILLISECONDS)
        );
    }
}
