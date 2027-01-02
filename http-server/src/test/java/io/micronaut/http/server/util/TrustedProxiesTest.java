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
package io.micronaut.http.server.util;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.server.HttpServerConfiguration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TrustedProxiesTest {

    private static final String PROXY = "10.0.0.2";
    private static final String X_FORWARDED_FOR = "X-Forwarded-For";
    private static final String FORWARDED = "Forwarded";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "203.0.113.7                            | 203.0.113.7",
        // the client sent an entry of its own, and the proxy appended the address of the client
        "198.51.100.9, 203.0.113.7              | 203.0.113.7",
        "10.0.0.9, 203.0.113.7                  | 203.0.113.7",
        "198.51.100.9, 203.0.113.7, 10.0.0.3    | 203.0.113.7",
        // all entries are trusted proxies
        "10.0.0.4, 10.0.0.3                     | 10.0.0.4",
        // ports, brackets and spellings
        "203.0.113.7:4711                       | 203.0.113.7",
        "[2001:db8::1]:4711                     | 2001:db8:0:0:0:0:0:1",
        "2001:DB8::1                            | 2001:db8:0:0:0:0:0:1",
        "::ffff:203.0.113.7                     | 203.0.113.7",
        "203.0.113.7, ::ffff:10.0.0.3           | 203.0.113.7",
        "203.0.113.7, fd00::3                   | 203.0.113.7",
        // nothing vouches for what is before an entry that is not an address
        "198.51.100.9, unknown                  | 10.0.0.2",
        "198.51.100.9, _hidden, 10.0.0.3        | 10.0.0.3",
        "198.51.100.9, proxy.example, 10.0.0.3  | 10.0.0.3",
        "198.51.100.9 10.0.0.3                  | 10.0.0.2",
        "198.51.100.9, 10.0.0.3:http            | 10.0.0.2",
        "198.51.100.9, 10.0.0.3:                | 10.0.0.2",
        "198.51.100.9, 10.0.0.3:65536           | 10.0.0.2",
        "198.51.100.9, 10.0.0.3:99999           | 10.0.0.2",
        "198.51.100.9, 10.0.0.3:080             | 10.0.0.2",
        "198.51.100.9, [fd00::3]:65536          | 10.0.0.2",
        "198.51.100.9, [10.0.0.3]               | 10.0.0.2",
        "198.51.100.9, [fd00::3]x               | 10.0.0.2",
        "198.51.100.9, [fd00::3                 | 10.0.0.2",
        "198.51.100.9, fd00::3]                 | 10.0.0.2",
        // some parsers read a part with a leading zero as octal
        "198.51.100.9, 010.0.0.3                | 10.0.0.2",
        "198.51.100.9, ::ffff:010.0.0.3         | 10.0.0.2",
        // accepted
        "203.0.113.7, 10.0.0.3:80               | 203.0.113.7",
        "203.0.113.7, 10.0.0.3:0                | 203.0.113.7",
        "203.0.113.7, 10.0.0.3:59999            | 203.0.113.7",
        "203.0.113.7, 10.0.0.3:65535            | 203.0.113.7",
        "203.0.113.7, [fd00::3]:80              | 203.0.113.7",
        "203.0.113.7, [::ffff:10.0.0.3]         | 203.0.113.7",
        "203.0.113.7, fd00:0:0:0:0:0:0:3        | 203.0.113.7",
        // empty list elements
        "'203.0.113.7, , '                      | 203.0.113.7",
        ",                                      | 10.0.0.2",
    })
    void xForwardedForIsReadBackToTheFirstAddressThatIsNotATrustedProxy(String header, String expected) {
        assertEquals(expected, resolve(null, request(PROXY, X_FORWARDED_FOR, header)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
        "for=198.51.100.9, for=203.0.113.7                               | 203.0.113.7",
        "for=203.0.113.7;proto=https;by=10.0.0.3, For=\"10.0.0.3:80\"    | 203.0.113.7",
        "proto=https;for=\"[2001:db8::1]:4711\"                          | 2001:db8:0:0:0:0:0:1",
        "for=198.51.100.9, for=unknown                                   | 10.0.0.2",
        "for=198.51.100.9, for=\"_hidden\"                               | 10.0.0.2",
        // the last proxy did not say who its peer was
        "for=198.51.100.9, proto=https                                   | 10.0.0.2",
        "for=203.0.113.7, ,                                              | 203.0.113.7",
        // the first for of an element counts
        "for=203.0.113.7;for=198.51.100.9                                | 203.0.113.7",
        // delimiters in a host that the proxy copied from the client
        "for=203.0.113.7;host=\"a,for=198.51.100.9;b\"                   | 203.0.113.7",
        "for=203.0.113.7;host=\"a\\\",for=198.51.100.9;b\"               | 203.0.113.7",
        // quotes of the client that reach into the element of the proxy
        "for=\"a, for=203.0.113.7;host=\"b,for=198.51.100.9;c\"          | 10.0.0.2",
        "for=\"a, for=203.0.113.7                                        | 10.0.0.2",
        "for=\"a\\, for=203.0.113.7                                      | 10.0.0.2",
        "for=198.51.100.9\"                                              | 10.0.0.2",
        "\"for=198.51.100.9\"                                            | 10.0.0.2",
    })
    void forwardedIsReadWhenItIsTheConfiguredHeader(String header, String expected) {
        assertEquals(expected, resolve("forwarded", request(PROXY, FORWARDED, header)));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"-", "X-Forwarded-For", "Forwarded", "X-Real-IP"})
    void headersOfAPeerThatIsNotATrustedProxyAreIgnored(@Nullable String configuredHeader) {
        HttpRequest<?> request = request("203.0.113.7",
            X_FORWARDED_FOR, "198.51.100.9", FORWARDED, "for=198.51.100.9", "X-Real-IP", "198.51.100.9");

        assertEquals("203.0.113.7", resolve(configuredHeader, request));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        "-,               203.0.113.1",
        "X-Forwarded-For, 203.0.113.1",
        "Forwarded,       203.0.113.2",
        "X-Real-IP,       203.0.113.3",
        "X-Absent,        10.0.0.2",
    })
    void onlyOneHeaderIsRead(@Nullable String configuredHeader, String expected) {
        HttpRequest<?> request = request(PROXY,
            X_FORWARDED_FOR, "203.0.113.1", FORWARDED, "for=203.0.113.2", "X-Real-IP", "203.0.113.3");

        assertEquals(expected, resolve(configuredHeader, request));
    }

    @Test
    void headerLinesAreReadAsOneList() {
        assertEquals("203.0.113.7", resolve(null, request(PROXY,
            X_FORWARDED_FOR, "198.51.100.9", X_FORWARDED_FOR, "203.0.113.7", X_FORWARDED_FOR, "10.0.0.3")));
        assertEquals("203.0.113.7", resolve(FORWARDED, request(PROXY,
            FORWARDED, "for=198.51.100.9", FORWARDED, "for=203.0.113.7", FORWARDED, "for=10.0.0.3")));
    }

    @Test
    void aPeerWithoutAnAddressIsNotATrustedProxy() {
        assertNull(resolve(null, request((InetSocketAddress) null, X_FORWARDED_FOR, "198.51.100.9")));
        assertEquals("localhost", resolve(null,
            request(InetSocketAddress.createUnresolved("localhost", 80), X_FORWARDED_FOR, "198.51.100.9")));
    }

    @Test
    void theAddressOfAPeerWithAHostNameIsUsed() throws UnknownHostException {
        InetSocketAddress client = new InetSocketAddress(InetAddress.getByAddress("client.example", new byte[] {(byte) 203, 0, 113, 7}), 50000);
        InetSocketAddress proxy = new InetSocketAddress(InetAddress.getByAddress("proxy.example", new byte[] {10, 0, 0, 2}), 50000);

        assertEquals("203.0.113.7", resolve(null, request(client, X_FORWARDED_FOR, "198.51.100.9")));
        assertEquals("203.0.113.7", resolve(null, request(proxy, X_FORWARDED_FOR, "203.0.113.7")));
        assertEquals("10.0.0.2", resolve(null, request(proxy)));
    }

    @Test
    void aScopedAddressIsWrittenWithoutItsZone() throws UnknownHostException {
        byte[] address = InetAddress.getByName("fe80::1").getAddress();
        InetSocketAddress client = new InetSocketAddress(Inet6Address.getByAddress(null, address, 1), 50000);

        assertEquals("fe80:0:0:0:0:0:0:1", resolve(null, request(client)));
        assertEquals("fe80:0:0:0:0:0:0:1", resolve(null, request(PROXY, X_FORWARDED_FOR, "fe80::1%eth0")));
    }

    @Test
    void theClientOfTheProxyProtocolIsThePeer() {
        HttpRequest<?> direct = request(PROXY, X_FORWARDED_FOR, "198.51.100.9");
        direct.setAttribute(HttpClientAddressResolver.PROXY_PROTOCOL_CLIENT_ADDRESS, new InetSocketAddress("203.0.113.7", 51000));
        assertEquals("203.0.113.7", resolve(X_FORWARDED_FOR, direct));

        HttpRequest<?> proxied = request(PROXY, X_FORWARDED_FOR, "203.0.113.7");
        proxied.setAttribute(HttpClientAddressResolver.PROXY_PROTOCOL_CLIENT_ADDRESS, new InetSocketAddress("10.0.0.5", 51000));
        assertEquals("203.0.113.7", resolve(null, proxied));
    }

    @Test
    void theFirstEntryIsUsedWithoutTrustedProxies() {
        HttpRequest<?> request = request("203.0.113.7", X_FORWARDED_FOR, "198.51.100.9, 203.0.113.8", X_FORWARDED_FOR, "10.0.0.3");

        assertEquals("198.51.100.9", new DefaultHttpClientAddressResolver(new HttpServerConfiguration()).resolve(request));
        assertEquals(List.of("198.51.100.9", "203.0.113.8", "10.0.0.3"), new ProxyHeaderParser(request).getFor());
    }

    @Test
    void rangesAreBoundAndValidated() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.server.trusted-proxies", "10.0.0.0/8,::1"))) {
            assertEquals(List.of("10.0.0.0/8", "::1"), context.getBean(HttpServerConfiguration.class).getTrustedProxies());
            assertEquals("203.0.113.7",
                context.getBean(HttpClientAddressResolver.class).resolve(request("::1", X_FORWARDED_FOR, "198.51.100.9, 203.0.113.7")));
        }
        HttpServerConfiguration configuration = new HttpServerConfiguration();
        for (String invalid : List.of("10.0.0.0/33", "proxy.example", "")) {
            assertThrows(IllegalArgumentException.class, () -> configuration.setTrustedProxies(List.of(invalid)), invalid);
        }
    }

    @Nullable
    private static String resolve(@Nullable String configuredHeader, HttpRequest<?> request) {
        HttpServerConfiguration configuration = new HttpServerConfiguration();
        configuration.setTrustedProxies(List.of("10.0.0.0/8", "fd00::/8"));
        if (configuredHeader != null) {
            configuration.setClientAddressHeader(configuredHeader);
        }
        return new DefaultHttpClientAddressResolver(configuration).resolve(request);
    }

    private static HttpRequest<?> request(String peer, String... headers) {
        return request(new InetSocketAddress(peer, 50000), headers);
    }

    private static HttpRequest<?> request(@Nullable InetSocketAddress peer, String... headers) {
        MutableHttpRequest<Object> request = HttpRequest.GET("/");
        for (int i = 0; i < headers.length; i += 2) {
            request.getHeaders().add(headers[i], headers[i + 1]);
        }
        return new HttpRequestWrapper<>(request) {
            @Override
            public @Nullable InetSocketAddress getRemoteAddress() {
                return peer;
            }
        };
    }
}
