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

import io.micronaut.core.annotation.Experimental;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Supplies the threads the JavaScript event loops of an application run on: one JavaScript context is created for
 * each. With the Netty server they are the event loops that serve requests, so that a request is answered by the
 * JavaScript of the loop it arrived on without changing threads. Without it they are threads of their own.
 *
 * @since 5.4.0
 */
@Experimental
@FunctionalInterface
public interface JsEventLoopExecutors {

    /**
     * @return Schedulers that each run every task on one thread, in an order that does not change
     */
    List<? extends ScheduledExecutorService> executors();
}
