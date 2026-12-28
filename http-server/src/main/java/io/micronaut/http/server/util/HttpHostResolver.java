/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.http.server.util;

import io.micronaut.context.annotation.DefaultImplementation;
import io.micronaut.http.HttpRequest;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the host name of the current server.
 *
 * @author Sergio del Amo
 * @since 1.2.0
 */
@DefaultImplementation(DefaultHttpHostResolver.class)
public interface HttpHostResolver {

    /**
     * Returns the host of the current server with
     * protocol, host name, and an optional port.
     *
     * @param request The current request
     * @return The host information
     */
    String resolve(@Nullable HttpRequest request);

    /**
     * Returns the host the request was sent to, as {@link #resolve(HttpRequest)} does, or {@code null} when it cannot
     * be told from the request: when {@code micronaut.server.host-resolution.allowed-hosts} rejects it, or when the
     * request does not carry the configured header and {@link #resolve(HttpRequest)} falls back to the host of the
     * server. A check that compares the host with what a client sent, such as the origin check of the
     * {@link io.micronaut.http.server.cors.CorsFilter}, refuses the request then.
     *
     * @param request The current request
     * @return The host information, or {@code null}
     * @since 5.3.0
     */
    default @Nullable String resolveRequested(HttpRequest<?> request) {
        return resolve(request);
    }
}
