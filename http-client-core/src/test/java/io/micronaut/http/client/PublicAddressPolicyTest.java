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

import io.micronaut.http.client.exceptions.HttpClientException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicAddressPolicyTest {
    private static final InetAddress PUBLIC = InetAddress.ofLiteral("8.8.8.8");

    private final HttpClientAddressPolicy policy = HttpClientAddressPolicy.publicAddresses();

    @ParameterizedTest
    @ValueSource(strings = {
        // IPv4: this network, private, shared, loopback, link-local
        "0.0.0.0", "0.1.2.3", "10.0.0.1", "10.255.255.255", "100.64.0.0", "100.127.255.255", "127.0.0.1",
        "127.255.255.254", "169.254.169.254", "172.16.0.0", "172.31.255.255", "192.168.1.1",
        // IPv4: Azure platform, IETF protocol assignments, documentation, 6to4 relay, benchmarking
        "168.63.129.16", "192.0.0.9", "192.0.2.1", "192.88.99.1", "198.18.0.0", "198.19.255.255",
        "198.51.100.1", "203.0.113.1",
        // IPv4: multicast, reserved, broadcast
        "224.0.0.1", "240.0.0.0", "255.255.255.255",
        // IPv4-mapped and IPv4-compatible IPv6
        "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::10.0.0.1",
        // IPv6 outside global unicast: unspecified, loopback, unique local, link-local, site-local, multicast
        "::", "::1", "fc00::1", "fe80::1", "fec0::1", "ff00::1",
        // NAT64, refused even for a public IPv4 address, as the Javadoc of publicAddresses() documents
        "64:ff9b::a00:1", "64:ff9b::808:808", "64:ff9b:1::1",
        // IETF protocol assignments, documentation, 6to4
        "2001::", "2001:1ff::1", "2001:db8::1", "2002::1", "3fff:fff::1"
    })
    void aForbiddenAddressRefusesTheDestinationWhereverItIsInTheAnswer(String literal) {
        InetAddress forbidden = InetAddress.ofLiteral(literal);
        for (List<InetAddress> answers : List.of(List.of(forbidden), List.of(PUBLIC, forbidden), List.of(forbidden, PUBLIC))) {
            assertThrows(HttpClientException.class, () -> policy.validate("example.com", 443, answers), answers::toString);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "1.1.1.1", "8.8.8.8", "100.63.255.255", "100.128.0.0", "168.63.129.15", "168.63.129.17", "169.253.0.1",
        "169.255.0.1", "172.15.255.255", "172.32.0.0", "192.0.1.1", "192.0.3.1", "192.88.98.1", "192.88.100.1",
        "198.17.255.255", "198.20.0.0", "198.51.99.1", "198.51.101.1", "203.0.112.1", "203.0.114.1",
        "223.255.255.255", "::ffff:8.8.8.8",
        "2001:200::1", "2001:2000::1", "2001:4860:4860::8888", "2a00::1", "3fff:1000::1"
    })
    void acceptsAPublicAddress(String literal) {
        assertDoesNotThrow(() -> policy.validate("example.com", 443, List.of(InetAddress.ofLiteral(literal))));
    }

    @Test
    void theRefusalNamesTheDestinationButNotTheAddress() {
        var e = assertThrows(HttpClientException.class,
            () -> policy.validate("example.com", 443, List.of(InetAddress.ofLiteral("10.0.0.1"))));

        assertEquals("The HTTP client address policy rejected the destination example.com:443", e.getMessage());
    }
}
