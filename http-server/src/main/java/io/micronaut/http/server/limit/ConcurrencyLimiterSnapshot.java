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

/**
 * The state of a {@link ConcurrencyLimiter} at one point in time.
 *
 * @param inUse The number of requests holding a permit, over all request keys
 * @param waiting The number of requests waiting for a permit, always {@code 0} unless a maximum
 *                wait time is configured
 * @param rejected The number of requests rejected since the limiter was created
 * @param limit The maximum number of requests in flight per request key
 * @since 5.4.0
 */
@Experimental
public record ConcurrencyLimiterSnapshot(int inUse, int waiting, long rejected, int limit) {
}
