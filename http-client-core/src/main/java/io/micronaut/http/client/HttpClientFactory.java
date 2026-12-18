/*
 * Copyright 2017-2021 original authors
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

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.net.URL;

/**
 * A factory to create HTTP clients.
 *
 * @author James Kleeh
 * @author Sergio del Amo
 * @since 3.0.0
 */
public interface HttpClientFactory {

    /**
     * Create a new {@link HttpClient}. Note that this method should only be used outside the context of an application. Within Micronaut use
     * {@link jakarta.inject.Inject} to inject a client instead
     *
     * @param url The base URL
     * @return The client
     */
    HttpClient createClient(@Nullable URL url);

    /**
     * Create a new {@link HttpClient} with the specified configuration. Note that this method should only be used
     * outside the context of an application. Within Micronaut use {@link jakarta.inject.Inject} to inject a client instead
     *
     * @param url The base URL
     * @param configuration the client configuration
     * @return The client
     * @since 2.2.0
     */
    HttpClient createClient(@Nullable URL url, HttpClientConfiguration configuration);

    /**
     * Create a new client for requests to untrusted absolute URLs, outside the context of an
     * application. It is the client that
     * {@link HttpClientRegistry#createIsolatedClient(HttpClientConfiguration)} creates, without
     * the beans that the registry can use.
     *
     * <p><b>Experimental:</b> this API may change in a future minor release.</p>
     *
     * @param configuration Source of the settings an isolated client copies, see
     *                      {@link HttpClientRegistry#createIsolatedClient(HttpClientConfiguration)}
     * @return A new client with its own connections, which the caller closes
     * @throws UnsupportedOperationException If this implementation does not support isolated clients
     * @since 5.3.3
     */
    @Experimental
    default HttpClient createIsolatedClient(HttpClientConfiguration configuration) {
        throw new UnsupportedOperationException(getClass().getName() + " does not support isolated clients. "
            + "Use the Netty (micronaut-http-client) or the JDK (micronaut-http-client-jdk) client.");
    }
}
