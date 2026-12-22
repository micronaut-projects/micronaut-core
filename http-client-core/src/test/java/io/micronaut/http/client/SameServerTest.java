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

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AbstractHttpClient#sameServer(URI, URI)}: also for a host that {@link URI#getHost()}
 * does not parse, e.g. one with an underscore.
 */
class SameServerTest {

    private static boolean same(String a, String b) {
        return AbstractHttpClient.sameServer(URI.create(a), URI.create(b));
    }

    @Test
    void aHostIsComparedWithItsPort() {
        assertTrue(same("http://orders:8080/x?y=1", "http://ORDERS:8080"));
        assertTrue(same("http://orders/x", "http://orders:80"));
        assertTrue(same("https://orders/x", "https://orders:443"));
        assertTrue(same("http://[::1]:8080/x", "http://[::1]:8080"));
        assertFalse(same("http://orders:8080/x", "http://orders:8081"));
        assertFalse(same("http://orders:8080/x", "https://orders:8080"));
        assertFalse(same("http://orders:8080/x", "http://other:8080"));
        assertFalse(same("/x", "http://orders:8080"));
    }

    @Test
    void aHostWithAnUnderscoreIsAServer() {
        assertTrue(same("http://order_service:8080/x?y=1", "http://order_service:8080"));
        assertTrue(same("http://Order_Service:8080/x", "http://order_service:8080"));
        assertTrue(same("http://order_service/x", "http://order_service:80"));
        assertTrue(same("http://user:secret@order_service:8080/x", "http://order_service:8080"));
        assertFalse(same("http://order_service:8080/x", "http://order_service:8081"));
        assertFalse(same("http://order_service:8080/x", "http://other_service:8080"));
        assertFalse(same("http://order_service:8080/x", "http://order_service.evil:8080"));
    }
}
