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
     * Returns the local socket address of every listener of this server, or an empty set if any
     * listener is not bound or its address cannot be determined. Addresses are reported as
     * bound: wildcard addresses, assigned ephemeral ports and non-IP sockets (Unix domain
     * sockets, QUIC) included. The elements are typically {@link java.net.InetSocketAddress}
     * for TCP and QUIC listeners, and a Unix domain address for Unix listeners, such as
     * {@link java.net.UnixDomainSocketAddress} or Netty's {@code DomainSocketAddress},
     * depending on the transport.
     *
     * <p>The set includes every listener, also a management port and listeners that do not
     * expose the default routes: it does not say which routes an address serves. Multiple
     * listeners can share an address, so the size of the set is not the number of listeners. Other servers of the same application, such as ones built with a server
     * factory, are not included. The set is complete by the time a
     * {@link io.micronaut.runtime.server.event.ServerStartupEvent} is published. The set is a
     * point-in-time snapshot: call this method again rather than keeping the result, since it
     * changes when the server stops or restarts on a random port.</p>
     *
     * <p>An address in the set says where this server listens, not that every connection to
     * that address reaches this server. An {@link java.net.InetSocketAddress} does not say
     * whether the listener is TCP or UDP: a QUIC listener reports the address of its UDP
     * socket, so do not take an address as proof that the same TCP port belongs to this server.
     * A wildcard address covers the loopback address of its own address family only, except
     * that an IPv6 wildcard socket in dual-stack mode also accepts IPv4 connections. On some
     * operating systems another process bound to a more specific address, or sharing the port,
     * receives the connections instead. A listener that serves a connection given by
     * an accepted file descriptor makes the whole set empty, since the socket that accepted
     * the connection is not known.</p>
     *
     * <p>The default implementation returns an empty set. The Netty HTTP server implements this
     * method. Treat an empty set as unknown: a check that relies on these addresses should deny
     * rather than allow.</p>
     *
     * <p>This method is {@link Experimental experimental}: its contract or return type may
     * change in a future release.</p>
     *
     * @return An immutable snapshot, empty before the listeners are bound, while they are being
     * bound or closed, after the server stops, or when any address is unknown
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
