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
package io.micronaut.runtime.server;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.runtime.EmbeddedApplication;

import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.util.Set;

/**
 * <p>An EmbeddedServer is a general abstraction to manage the lifecycle of any server implementation within
 * a running Micronaut application.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public interface EmbeddedServer extends EmbeddedApplication<EmbeddedServer> {

    /**
     * @return The port exposed by the server
     */
    int getPort();

    /**
     * The local socket addresses of all bound listeners of this server, including wildcard
     * addresses, assigned ephemeral ports and non-IP sockets. Multiple listeners can share an
     * address, so the size of the set is not the number of listeners. Other servers of the same
     * application, such as ones built with a server factory, are not included.
     * Implementations that cannot report the complete set return an empty set.
     *
     * @return An immutable snapshot, empty when the server is unbound or the addresses are unknown
     * @since 5.3.3
     */
    @Experimental
    default Set<SocketAddress> getBoundAddresses() {
        return Set.of();
    }

    /**
     * @return The host of the server
     */
    String getHost();

    /**
     * @return The scheme of the server (http/https)
     */
    String getScheme();

    /**
     * @return The full URL to the server
     */
    URL getURL();

    /**
     * @return The full URI to the server
     */
    URI getURI();

    /**
     * @return The full URI to the server with the context path
     * @since 3.9.1
     */
    default URI getContextURI() {
        return getURI();
    }

    @Override
    default boolean isServer() {
        return true;
    }

    /**
     * Most servers provide a way to block such that the server doesn't exit, however some require the creation of a keep alive thread.
     *
     * @return True if the server should be kept alive.
     */
    default boolean isKeepAlive() {
        return true;
    }
}
