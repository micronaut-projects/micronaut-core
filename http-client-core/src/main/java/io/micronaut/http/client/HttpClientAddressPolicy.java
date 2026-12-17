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
package io.micronaut.http.client;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.http.client.exceptions.HttpClientException;

import java.net.InetAddress;
import java.util.List;

/**
 * Checks the destination of each new connection, including connections to IP literals and
 * redirect targets. The client connects only to a checked address and keeps the original host
 * for TLS and the HTTP authority. Reusing an open connection does not trigger a new check.
 *
 * <p>Set the policy before creating the client. The Netty client supports direct TCP connections.
 * The JDK client cannot control the address used by its transport and rejects this setting.</p>
 *
 * @since 5.3.3
 */
@Experimental
@FunctionalInterface
public interface HttpClientAddressPolicy {

    /**
     * Check all candidate addresses together. Implementations must be thread-safe and nonblocking.
     *
     * @param host The requested host
     * @param port The requested port
     * @param addresses An immutable, nonempty list of addresses from one lookup
     * @throws HttpClientException To refuse the connection
     */
    void validate(String host, int port, List<InetAddress> addresses);

    /**
     * Reject the entire destination for private, shared, loopback, link-local, multicast,
     * reserved, benchmarking and documentation ranges. IPv6 is restricted to global unicast
     * and excludes transition and IETF protocol assignment prefixes. Also excludes the Azure
     * platform address 168.63.129.16. Some globally reachable special-purpose addresses such
     * as AS112 remain allowed.
     * This cannot account for site-specific routing of public addresses.
     *
     * @return A conservative policy for fetching public resources
     */
    static HttpClientAddressPolicy publicAddresses() {
        return PublicAddressPolicy.INSTANCE;
    }
}
