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

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.List;

/**
 * Conservative exclusions based on the IANA special-purpose registries.
 *
 * @see <a href="https://www.iana.org/assignments/iana-ipv4-special-registry/">IPv4 special-purpose addresses</a>
 * @see <a href="https://www.iana.org/assignments/iana-ipv6-special-registry/">IPv6 special-purpose addresses</a>
 * @see <a href="https://learn.microsoft.com/azure/virtual-network/what-is-ip-address-168-63-129-16">Azure platform address</a>
 */
enum PublicAddressPolicy implements HttpClientAddressPolicy {
    INSTANCE;

    @Override
    public void validate(String host, int port, List<InetAddress> addresses) {
        for (InetAddress address : addresses) {
            byte[] bytes = address.getAddress();
            if (address instanceof Inet4Address ? isForbiddenIpv4(bytes) : isForbiddenIpv6(bytes)) {
                throw new HttpClientException("The HTTP client address policy rejected the destination " + host + ":" + port);
            }
        }
    }

    private static boolean isForbiddenIpv4(byte[] bytes) {
        int first = unsigned(bytes, 0);
        int second = unsigned(bytes, 1);
        int third = unsigned(bytes, 2);
        int fourth = unsigned(bytes, 3);
        return switch (first) {
            case 0, 10, 127 -> true; // this network, private, loopback
            case 100 -> second >= 64 && second <= 127; // shared address space
            case 168 -> second == 63 && third == 129 && fourth == 16; // a public address, internal to Azure
            case 169 -> second == 254; // link-local
            case 172 -> second >= 16 && second <= 31; // private
            case 192 -> second == 168 // private
                || second == 0 && (third == 0 || third == 2) // IETF protocol assignments, documentation
                || second == 88 && third == 99; // 6to4 relay anycast
            case 198 -> second == 18 || second == 19 // benchmarking
                || second == 51 && third == 100; // documentation
            case 203 -> second == 0 && third == 113; // documentation
            default -> first >= 224; // multicast, reserved, broadcast
        };
    }

    private static boolean isForbiddenIpv6(byte[] bytes) {
        int first = group(bytes, 0);
        int second = group(bytes, 1);
        return (first & 0xE000) != 0x2000 // not global unicast
            || first == 0x2001 && (second < 0x200 || second == 0xDB8) // IETF protocol assignments, documentation
            || first == 0x2002 // 6to4
            || first == 0x3FFF && second < 0x1000; // documentation
    }

    private static int group(byte[] bytes, int index) {
        return unsigned(bytes, index * 2) << 8 | unsigned(bytes, index * 2 + 1);
    }

    private static int unsigned(byte[] bytes, int index) {
        return bytes[index] & 0xFF;
    }
}
