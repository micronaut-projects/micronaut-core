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
     * Create a new client for requests to untrusted absolute URLs, such as URLs a user supplied,
     * that application client filters, customizers, credentials and proxies do not touch.
     *
     * <p><b>Experimental:</b> this API may change in a future minor release.</p>
     *
     * <p>The client verifies TLS certificates and hostnames with the JVM's default trust store,
     * presents no client certificate and does not follow redirects: a 3xx response is returned
     * as is. Headers the caller puts on a request are still sent. Bodies are written and read by
     * the built-in handlers for strings, bytes, buffers and {@code Writable}, and for JSON when
     * the application has a JSON mapper, not by application message body handler or codec beans.
     * Its settings cannot be changed after creation.</p>
     *
     * <p>The caller must validate destinations and close the client, or its blocking view, after
     * use. A destination validated before the request is resolved again when the client
     * connects: with the Netty client, set an
     * {@link HttpClientConfiguration#setAddressPolicy(HttpClientAddressPolicy) address policy} to
     * check the addresses it connects to. Create a client once and reuse it, for example in a bean's constructor: a new
     * client has no pooled connections or TLS sessions. Outside an application, use
     * {@link HttpClient#createIsolated(HttpClientConfiguration)}.</p>
     *
     * <p>Implementation notes: the Netty registry keeps a reference to each isolated client until
     * it is closed and closes the open ones when the registry closes, and it uses the configured
     * address resolver group, whose bean can check the resolved addresses. Without one, it looks
     * names up on a few threads that its isolated clients share, not on the event loops. Without
     * a pool idle timeout, its isolated clients close idle connections after 30 seconds. The JDK
     * registry does not track isolated clients and has no per-client resolver, and each JDK
     * isolated client owns a selector thread.</p>
     *
     * @param configuration Source of timeout, response size, decompression, pool and logger name
     *                      settings, of the limit of concurrent requests, for which each
     *                      isolated client counts its own requests, of the address policy, which
     *                      the JDK client rejects, and of the Netty event loop group and address
     *                      resolution settings. All other settings, including SSL, proxy and
     *                      redirect settings, are ignored: use
     *                      {@code -Djavax.net.ssl.trustStore} to change the trust store.
     * @return A new client with its own connections
     * @throws UnsupportedOperationException If this implementation does not support isolated clients
     * @since 5.3.4
     */
    @Experimental
    default T createIsolatedClient(HttpClientConfiguration configuration) {
        throw new UnsupportedOperationException(getClass().getName() + " does not support isolated clients. "
            + "Use the Netty (micronaut-http-client) or the JDK (micronaut-http-client-jdk) client.");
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
