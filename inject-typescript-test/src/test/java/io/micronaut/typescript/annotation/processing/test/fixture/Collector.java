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
package io.micronaut.typescript.annotation.processing.test.fixture;

import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * A Java object whose method takes a publisher, as a WebSocket session takes the messages to send.
 */
public final class Collector {

    /**
     * @param items A publisher
     * @return What it publishes, once it has completed
     */
    public CompletionStage<List<Object>> collect(Publisher<?> items) {
        return Flux.from(items).map(item -> (Object) item).collectList().toFuture();
    }
}
