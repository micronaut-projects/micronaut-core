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

import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicAddressPolicyTest {
    private final HttpClientAddressPolicy policy = HttpClientAddressPolicy.publicAddresses();

    @Test
    void oneForbiddenAnswerRejectsTheEntireDestination() {
        for (String literal : List.of(
            "0.0.0.0", "10.0.0.1", "100.64.0.0", "100.127.255.255", "127.0.0.1", "168.63.129.16", "169.254.169.254",
            "172.16.0.0", "172.31.255.255", "192.0.0.9", "192.0.2.1", "192.88.99.1", "192.168.1.1", "198.18.0.0",
            "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1", "240.0.0.0", "255.255.255.255",
            "::", "::1", "::ffff:127.0.0.1", "::10.0.0.1", "fc00::1", "fe80::1", "ff00::1", "64:ff9b::a00:1",
            "64:ff9b:1::1", "2001:1ff::1", "2001:db8::1", "2002::1", "3fff:fff::1"
        )) {
            var answers = List.of(InetAddress.ofLiteral("8.8.8.8"), InetAddress.ofLiteral(literal));
            assertThrows(HttpClientException.class, () -> policy.validate("example.com", 443, answers), literal);
        }
    }

    @Test
    void acceptsPublicAddresses() {
        for (String literal : List.of(
            "8.8.8.8", "100.63.255.255", "100.128.0.0", "172.15.255.255", "172.32.0.0", "198.20.0.0",
            "2001:200::1", "2001:4860:4860::8888", "3fff:1000::1"
        )) {
            policy.validate("example.com", 443, List.of(InetAddress.ofLiteral(literal)));
        }
    }
}
