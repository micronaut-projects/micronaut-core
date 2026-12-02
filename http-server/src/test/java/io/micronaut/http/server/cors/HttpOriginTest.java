package io.micronaut.http.server.cors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpOriginTest {

    @Test
    void parsesOrigins() {
        HttpOrigin origin = HttpOrigin.parse("HTTPS://Example.COM");
        assertNotNull(origin);
        assertEquals("https", origin.scheme());
        assertEquals("example.com", origin.host());
        assertEquals(443, origin.port());
        assertEquals(80, HttpOrigin.parse("http://example.com").port());
        assertEquals(8080, HttpOrigin.parse("http://[::1]:8080").port());
        assertEquals("[::1]", HttpOrigin.parse("http://[::1]:8080").host());
        assertNull(HttpOrigin.parse("foo://example.com").port());
    }

    @Test
    void parsesRegistryBasedNames() {
        // URI has no host for a name with an underscore, such as a Docker Compose service
        HttpOrigin origin = HttpOrigin.parse("http://My_App:8080");
        assertNotNull(origin);
        assertEquals("my_app", origin.host());
        assertEquals(8080, origin.port());
        assertTrue(origin.isHostOf("my_app:8080"));
        assertFalse(origin.isHostOf("my_app:8081"));
        assertEquals(80, HttpOrigin.parse("http://my_app").port());
        assertNull(HttpOrigin.parse("http://my_app:port"));
        assertNull(HttpOrigin.parse("http://my_app:99999"));
    }

    @Test
    void rejectsValuesThatAreNoOrigin() {
        assertNull(HttpOrigin.parse(null));
        assertNull(HttpOrigin.parse("null"));
        assertNull(HttpOrigin.parse("example.com"));
        assertNull(HttpOrigin.parse("file://"));
        assertNull(HttpOrigin.parse("not an origin"));
        assertNull(HttpOrigin.parse("https://user@example.com"));
    }

    @Test
    void comparesSchemeHostAndPort() {
        assertEquals(HttpOrigin.parse("https://example.com"), HttpOrigin.parse("https://EXAMPLE.com:443"));
        assertEquals(HttpOrigin.parse("https://example.com").hashCode(), HttpOrigin.parse("https://example.com:443").hashCode());
        assertNotEquals(HttpOrigin.parse("https://example.com"), HttpOrigin.parse("http://example.com"));
        assertNotEquals(HttpOrigin.parse("https://example.com"), HttpOrigin.parse("https://example.com:8443"));
    }

    @Test
    void isHostOfComparesHostAndPort() {
        HttpOrigin origin = HttpOrigin.parse("https://example.com");
        assertTrue(origin.isHostOf("https://example.com"));
        assertTrue(origin.isHostOf("http://example.com"), "the resolver leaves out 443 whatever the scheme");
        assertTrue(origin.isHostOf("example.com"));
        assertTrue(origin.isHostOf("example.com:443"));
        assertFalse(origin.isHostOf("example.com:80"));
        assertFalse(origin.isHostOf("example.com:8443"));
        assertFalse(origin.isHostOf("other.com"));
        assertFalse(HttpOrigin.parse("http://example.com").isHostOf("https://example.com"), "a request over https is not from a page on http");
        assertTrue(HttpOrigin.parse("http://example.com").isHostOf("http://example.com"));
        assertFalse(HttpOrigin.parse("https://example.com:80").isHostOf("https://example.com"), "a request over https without a written port is on 443");
        assertTrue(HttpOrigin.parse("https://example.com:80").isHostOf("http://example.com"));
        assertFalse(HttpOrigin.parse("ws://example.com:443").isHostOf("http://example.com"), "only an origin on http or https");
        assertFalse(HttpOrigin.parse("ftp://example.com:21").isHostOf("http://example.com:21"));
        assertFalse(origin.isHostOf((String) null));
        assertTrue(HttpOrigin.parse("http://localhost:8080").isHostOf("http://localhost:8080"));
        assertTrue(HttpOrigin.parse("https://localhost:8080").isHostOf("localhost:8080"));
        assertFalse(HttpOrigin.parse("http://localhost:8080").isHostOf("http://localhost"));
        assertFalse(HttpOrigin.parse("foo://example.com").isHostOf("example.com"));
    }
}
