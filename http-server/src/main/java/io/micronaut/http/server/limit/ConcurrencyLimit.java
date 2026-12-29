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
import io.micronaut.http.annotation.FilterMatcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Caps the number of requests to the annotated routes that are in flight at the same time.
 *
 * <p>Unlike a rate limit, which limits the number of requests per time window, a concurrency
 * limit bounds how many requests are processed concurrently, e.g. to keep the requests that wait
 * on a slow downstream service from piling up on the heap. The limit is registered in the
 * configuration under {@code micronaut.server.concurrency-limits.<name>} and applied to a
 * controller, a controller method, or a route or group of the route builder with
 * {@code annotate(ConcurrencyLimit.class, limit -> limit.value("<name>"))}. Routes without the
 * annotation, e.g. health checks, are never limited.
 *
 * <pre>{@code
 * micronaut.server.concurrency-limits.ingest.max-concurrent=64
 *
 * @Controller("/webhook")
 * @ConcurrencyLimit("ingest")
 * class WebhookController { ... }
 * }</pre>
 *
 * <p>When the limit is full, the request is rejected right away, unless a
 * {@link ConcurrencyLimitConfiguration#getMaxWaitTime() maximum wait time} is configured, with a
 * {@link ConcurrencyLimitExceededException}, which is answered with
 * {@code 503 Service Unavailable} and a {@code Retry-After} header. Answer it differently with an
 * {@link io.micronaut.http.annotation.Error} route or by replacing
 * {@link ConcurrencyLimitExceededHandler}.
 *
 * <p>A request holds its permit until both the route is done and its response is done: the
 * final write of the response completed or failed, including a streamed body, or the client went
 * away. The permit is released when the route fails as well. Since the server does not stop a
 * route when the client goes away, the request holds the permit until the route returns, so that
 * routes left behind by impatient clients still count against the limit, also when a filter
 * before the limit answers the request first, e.g. one that times out. Work that the route
 * starts and does not wait for is not counted. A WebSocket upgrade request releases its permit
 * once the handshake is answered: the session holds none. A request waiting for a permit whose
 * client goes away leaves the queue. The permit is taken before the body of the request is read.
 *
 * <p>The limit runs before the security filters, unless it is configured to run after them, see
 * {@link ConcurrencyLimitConfiguration#getPosition()}.
 *
 * <p>A method annotation overrides the one of its class: a route is subject to one limit, and to
 * the global limit, {@code micronaut.server.concurrency-limits.global}, which applies to every
 * request, including the ones of the health checks.
 *
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@FilterMatcher
@Experimental
public @interface ConcurrencyLimit {

    /**
     * The name of the limit used when the annotation names none.
     */
    String DEFAULT = "default";

    /**
     * The name of the global limit, which applies to every request and cannot be applied to a route.
     */
    String GLOBAL = "global";

    /**
     * @return The name of a limit configured under {@code micronaut.server.concurrency-limits}
     */
    String value() default DEFAULT;
}
