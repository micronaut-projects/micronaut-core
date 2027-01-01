package io.micronaut.http.cookie;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.HttpCookie;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CookieHttpCookieAdapterTest {

    @Test
    void testAdapter() {
        Cookie cookie = new CookieHttpCookieAdapter(new HttpCookie("SID", "31d4d96e407aad42"));
        assertEquals("SID", cookie.getName());
        assertEquals("31d4d96e407aad42", cookie.getValue());
        assertNull(cookie.getPath());
        assertNull(cookie.getDomain());
        assertFalse(cookie.isHttpOnly());
        assertFalse(cookie.isSecure());
        assertTrue(cookie.getSameSite().isEmpty());
        assertEquals(Cookie.UNDEFINED_MAX_AGE, cookie.getMaxAge());

        cookie = cookie.value("bar")
                .httpOnly()
                .secure()
                .sameSite(SameSite.Strict)
                .path("/foo")
                .domain("micronaut.io");
        assertEquals("bar", cookie.getValue());
        assertEquals("/foo", cookie.getPath());
        assertEquals("micronaut.io", cookie.getDomain());
        assertTrue(cookie.isHttpOnly());
        assertTrue(cookie.isSecure());
        assertFalse(cookie.getSameSite().isEmpty());
        assertEquals(SameSite.Strict, cookie.getSameSite().get());
    }

    @Test
    void everyAttributeSurvivesSerialization() throws Exception {
        Cookie cookie = new CookieHttpCookieAdapter(new HttpCookie("SID", "31d4d96e407aad42"))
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
        Cookie copy = serializeAndDeserialize(new CookieHttpCookieAdapter(new HttpCookie("SID", "31d4d96e407aad42")));

        assertEquals("SID", copy.getName());
        assertEquals("31d4d96e407aad42", copy.getValue());
        assertEquals(Cookie.UNDEFINED_MAX_AGE, copy.getMaxAge());
        assertNull(copy.getPath());
        assertNull(copy.getDomain());
        assertFalse(copy.isHttpOnly());
        assertFalse(copy.isSecure());
        assertEquals(Optional.empty(), copy.getSameSite());
    }

    @Test
    void setOfAdaptersKeepsItsEntriesAfterSerialization() throws Exception {
        Set<Cookie> cookies = new HashSet<>();
        cookies.add(new CookieHttpCookieAdapter(new HttpCookie("SID", "one")));
        cookies.add(new CookieHttpCookieAdapter(new HttpCookie("SID", "two")));

        Set<Cookie> copy = serializeAndDeserialize(cookies);

        assertEquals(Set.of("one", "two"), copy.stream().map(Cookie::getValue).collect(Collectors.toSet()));
    }

    @SuppressWarnings("unchecked")
    private static <T> T serializeAndDeserialize(T cookie) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(cookie);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (T) in.readObject();
        }
    }
}
