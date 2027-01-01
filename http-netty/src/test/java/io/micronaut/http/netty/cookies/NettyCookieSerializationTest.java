/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.http.netty.cookies;

import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.SameSite;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NettyCookieSerializationTest {

    @Test
    void everyAttributeSurvivesSerialization() throws Exception {
        Cookie cookie = new NettyCookie("SID", "31d4d96e407aad42")
                .maxAge(42)
                .httpOnly()
                .secure()
                .sameSite(SameSite.Strict)
                .path("/foo")
                .domain("micronaut.io");

        Cookie copy = serializeAndDeserialize(cookie);

        assertEquals("SID", copy.getName());
        assertEquals("31d4d96e407aad42", copy.getValue());
        assertEquals(42, copy.getMaxAge());
        assertEquals("/foo", copy.getPath());
        assertEquals("micronaut.io", copy.getDomain());
        assertTrue(copy.isHttpOnly());
        assertTrue(copy.isSecure());
        assertEquals(Optional.of(SameSite.Strict), copy.getSameSite());
    }

    @Test
    void unsetAttributesStayUnsetAfterSerialization() throws Exception {
        Cookie copy = serializeAndDeserialize(new NettyCookie("SID", "31d4d96e407aad42"));

        assertEquals("SID", copy.getName());
        assertEquals("31d4d96e407aad42", copy.getValue());
        assertEquals(Cookie.UNDEFINED_MAX_AGE, copy.getMaxAge());
        assertNull(copy.getPath());
        assertNull(copy.getDomain());
        assertFalse(copy.isHttpOnly());
        assertFalse(copy.isSecure());
        assertEquals(Optional.empty(), copy.getSameSite());
    }

    private static Cookie serializeAndDeserialize(Cookie cookie) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(cookie);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (Cookie) in.readObject();
        }
    }
}
