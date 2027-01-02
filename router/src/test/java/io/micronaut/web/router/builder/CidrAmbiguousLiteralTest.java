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
package io.micronaut.web.router.builder;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A part of an IPv4 address with a leading zero is the octal form to inet_aton, so it is read as
 * one address here and as another one hop away: it is not an address.
 */
class CidrAmbiguousLiteralTest {

    @Test
    void aPartWithALeadingZeroIsNotAnAddress() {
        for (String value : List.of("010.0.0.1", "0177.0.0.1", "1.1.1.01", "00.0.0.0", "10.0.0.010")) {
            assertNull(Cidr.address(value), value);
        }
    }

    @Test
    void anEmbeddedIpv4WithALeadingZeroIsNotAnAddress() {
        assertNull(Cidr.address("::ffff:010.0.0.1"), "::ffff:010.0.0.1");
        assertNull(Cidr.address("[::ffff:010.0.0.1]:4711"), "[::ffff:010.0.0.1]:4711");
    }

    @Test
    void anAmbiguousRangeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("010.0.0.0/8"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("::ffff:010.0.0.0/104"));
    }

    @Test
    void theCanonicalFormIsStillAnAddress() {
        assertArrayEquals(new byte[]{10, 0, 0, 1}, Cidr.address("10.0.0.1"));
        assertArrayEquals(new byte[]{0, 0, 0, 0}, Cidr.address("0.0.0.0"));
        assertArrayEquals(new byte[]{10, 0, 0, 1}, Cidr.address("10.0.0.1:4711"));
        assertArrayEquals(new byte[]{10, 0, 0, 1}, Cidr.address("::ffff:10.0.0.1"));
        assertArrayEquals(new byte[]{(byte) 192, (byte) 168, 1, 7}, Cidr.address("192.168.1.7"));
    }
}
