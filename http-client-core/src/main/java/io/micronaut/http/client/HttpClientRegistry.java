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
package io.micronaut.http.client;

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpVersion;
import io.micronaut.inject.InjectionPoint;

/**
 * Interface for managing the construction and lifecycle of instances of {@link HttpClient} clients.
 *
 * @author Sergio del Amo
 * @since 3.0.0
 * @param <T> Reactive HTTP Client
 */
public interface HttpClientRegistry<T extends HttpClient> {

    /**
     * Create a new client for absolute request URIs without application client filters, request
     * customizers, inherited credentials or proxies. The client verifies TLS certificates and
     * hostnames using the platform trust store, presents no client certificate and does not
     * follow redirects. Headers explicitly supplied by the caller are still sent. Bodies are
     * written and read by the built-in handlers for strings, bytes, buffers and
     * {@code Writable}, and for JSON when the application has a JSON mapper,
     * not by application message body handler or codec beans. Its connection settings cannot be
     * changed after creation.
     *
     * <p>The caller must validate destinations and close the client, or its blocking view, after
     * use. The Netty registry keeps a reference to each isolated client until it is closed and
     * closes the open ones when the registry closes; the JDK registry does not track them. A
     * destination validated before the request is resolved again when the client connects; the
     * Netty client copies the address resolver group, whose bean can check the resolved
     * addresses, while the JDK client has no such per-client hook.</p>
     *
     * @param configuration Source of timeout, response size, decompression, pool and (Netty)
     *                      address resolution settings. All other settings, including SSL and
     *                      proxy settings, are ignored.
     * @return A new client with its own connections
     * @throws UnsupportedOperationException If this implementation does not support isolated clients
     * @since 5.3.3
     */
    @Experimental
    default T createIsolatedClient(HttpClientConfiguration configuration) {
        throw new UnsupportedOperationException("This HTTP client does not support isolated clients");
    }

    /**
     * Return the client for the given annotation metadata.
     *
     * @param annotationMetadata The annotation metadata.
     * @return The client
     */
    T getClient(AnnotationMetadata annotationMetadata);

    /**
     * Return the client for the client ID and path.
     *
     * @param httpVersion The HTTP version
     * @param clientId    The client ID
     * @param path        The path (Optional)
     * @return The client
     * @deprecated Use {@link #getClient(HttpVersionSelection, String, String)} instead
     */
    @Deprecated
    default T getClient(HttpVersion httpVersion, String clientId, @Nullable String path) {
        return getClient(HttpVersionSelection.forLegacyVersion(httpVersion), clientId, path);
    }

    /**
     * Return the client for the client ID and path.
     *
     * @param httpVersion The HTTP version
     * @param clientId    The client ID
     * @param path        The path (Optional)
     * @return The client
     * @since 4.0.0
     */
    T getClient(HttpVersionSelection httpVersion, String clientId, @Nullable String path);

    /**
     * Resolves a {@link HttpClient} for the given injection point.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The HTTP Client
     */
    T resolveClient(@Nullable InjectionPoint<?> injectionPoint,
                    @Nullable LoadBalancer loadBalancer,
                    @Nullable HttpClientConfiguration configuration,
                    BeanContext beanContext);

    /**
     * Dispose of the client defined by the given metadata.
     *
     * @param annotationMetadata The annotation metadata
     */
    void disposeClient(AnnotationMetadata annotationMetadata);

    /**
     * @return Return the default HTTP client.
     */
    default T getDefaultClient() {
        return getClient(AnnotationMetadata.EMPTY_METADATA);
    }
}
