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
package io.micronaut.http.server.cors;

/**
 * Which requests the {@link CorsFilter} accepts only from their own origin, see
 * {@code micronaut.server.cors.origin-check}. A checked request that carries an {@code Origin} header is answered with
 * 403 unless the origin names the host and port of the request, or a CORS configuration that applies to the request
 * allows the origin by name or pattern; a configuration that allows any origin does not count. Each value checks the
 * requests of the values before it.
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
public enum OriginCheck {

    /**
     * No request is checked. The drive-by localhost protection still applies unless
     * {@code micronaut.server.cors.localhost-pass-through} is set.
     */
    NONE,

    /**
     * The requests to routes marked with {@link io.micronaut.http.annotation.SameOrigin}, such as the management
     * endpoints.
     */
    ANNOTATED,

    /**
     * The requests to marked routes, and every request to a listener bound to a loopback address, as the development
     * mode binds the server, unless {@code micronaut.server.cors.localhost-pass-through} is set. A listener on every
     * interface, such as {@code 0.0.0.0}, is not checked, nor is one the server does not report the address of, see
     * {@link io.micronaut.http.ServerHttpRequest#getListenerAddress()}.
     */
    LOCALHOST,

    /**
     * Every request.
     */
    ALL
}
