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
 * The JDK client cannot control the address used by its transport and rejects this setting.
 * Any other client implementation must also reject a policy that it cannot enforce.
 * The policy cannot be set through configuration properties: a value for
 * {@code micronaut.http.client.address-policy} is ignored.</p>
 *
 * <p>To add restrictions to the public preset, delegate to it. The following policy only allows
 * port 443:</p>
 * <pre>{@code
 * HttpClientAddressPolicy policy = (host, port, addresses) -> {
 *     if (port != 443) {
 *         throw new HttpClientException("Only port 443 is allowed");
 *     }
 *     HttpClientAddressPolicy.publicAddresses().validate(host, port, addresses);
 * };
 * }</pre>
 *
 * <p>The policy receives the port but not the URI scheme, so a port restriction does not require
 * TLS: a plain HTTP URL can name port 443. To require HTTPS, check the scheme of the URL, and of
 * any redirect target, before the request.</p>
 *
 * @since 5.3.3
 */
@Experimental
@FunctionalInterface
public interface HttpClientAddressPolicy {

    /**
     * Check all candidate addresses together. Implementations must be thread-safe and must not
     * block: the Netty client calls this method on the event loop of the connection, so a slow
     * check, such as a database query or a reverse DNS lookup, delays every connection of that
     * event loop. Any exception refuses the connection and fails the request with it.
     *
     * <p>Do not return that failure to the party that supplied the URL. A refused, an unknown and
     * an unreachable host fail differently, so the difference reveals which internal host names
     * exist. Return one generic error for every failed fetch and log the cause.</p>
     *
     * @param host The requested host as it appears in the URI, so an IPv6 literal keeps its
     *             brackets, for example {@code [2001:db8::1]}
     * @param port The requested port
     * @param addresses An immutable, nonempty list of addresses from one lookup
     * @throws HttpClientException To refuse the connection
     */
    void validate(String host, int port, List<InetAddress> addresses);

    /**
     * Refuses a destination if any of its resolved addresses is private, shared, loopback,
     * link-local, multicast, reserved, benchmarking or documentation space: a host with one
     * public and one private address is refused entirely. IPv6 is restricted to global unicast
     * and excludes transition and IETF protocol assignment prefixes. Also excludes the Azure
     * platform address 168.63.129.16. Some globally reachable special-purpose addresses such
     * as AS112 remain allowed.
     * The well-known NAT64 prefixes 64:ff9b::/96 and 64:ff9b:1::/48 are refused too, so on an
     * IPv6-only network that uses DNS64 every destination that only has an IPv4 address is refused.
     * This cannot account for site-specific routing of public addresses: refuse a NAT64 or SIIT
     * prefix of your own network, or the public ranges of internal cloud services, in a policy
     * that delegates to this one.
     *
     * @return A conservative policy for fetching public resources
     */
    static HttpClientAddressPolicy publicAddresses() {
        return PublicAddressPolicy.INSTANCE;
    }
}
