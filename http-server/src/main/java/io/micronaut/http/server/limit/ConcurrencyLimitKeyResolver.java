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
package io.micronaut.http.server.limit;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.http.HttpRequest;

/**
 * Resolves the key of a request for a limit of {@link ConcurrencyLimit}: requests with different
 * keys have independent limits of {@link ConcurrencyLimitConfiguration#getMaxConcurrent()} each.
 * Register it as a bean named after the limit, e.g. {@code @Named("ingest")}. Without one, all
 * requests of a limit share it.
 *
 * <p>It runs on the thread of the filters, usually the event loop, so it must not block. Keys need
 * proper {@code equals} and {@code hashCode} implementations.
 *
 * <p>A limit runs before the security filters by default, so the resolver cannot see the
 * authenticated user: to key by it, configure the limit to run
 * {@link ConcurrencyLimitConfiguration.Position#AFTER_SECURITY after security}. Do not key by a
 * value the client chooses freely, e.g. a header: a client sending a new value with each request
 * gets a new limit each time.
 *
 * @since 5.4.0
 */
@FunctionalInterface
@Experimental
public interface ConcurrencyLimitKeyResolver {

    /**
     * @param request The request
     * @return The key of the request
     */
    Object resolveKey(HttpRequest<?> request);
}
