/*
 * Copyright 2017-2020 original authors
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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpHeaders;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.web.router.builder.Cidr;
import jakarta.inject.Singleton;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Default implementation of {@link HttpClientAddressResolver}.
 *
 * @author James Kleeh
 * @since 1.2.0
 */
@Singleton
@Experimental
public class DefaultHttpClientAddressResolver implements HttpClientAddressResolver {

    private static final String FOR = "for=";
    private static final String IPV4 = "(?:(?:0|[1-9][0-9]{0,2})\\.){3}(?:0|[1-9][0-9]{0,2})";
    private static final String IPV6 = "(?:[0-9A-Fa-f]{0,4}:){2,8}(?:[0-9A-Fa-f]{0,4}|" + IPV4 + ")(?:%[0-9A-Za-z._~-]+)?";
    private static final String PORT = "(?:0|[1-9][0-9]{0,3}|[1-5][0-9]{4}|6[0-4][0-9]{3}|65[0-4][0-9]{2}|655[0-2][0-9]|6553[0-5])";
    /**
     * The syntax of an entry that is an address: an IPv4 address or an IPv6 address in brackets, both with an
     * optional port, or an IPv6 address alone. {@link Cidr#address(String)} ignores what follows the address,
     * and reads a part of an IPv4 address with a leading zero as decimal, which others read as octal.
     */
    private static final Pattern ENTRY = Pattern.compile("(?:" + IPV4 + "|\\[" + IPV6 + "])(?::" + PORT + ")?|" + IPV6);

    private final HttpServerConfiguration serverConfiguration;
    private final List<Cidr> trustedProxies;

    /**
     * @param serverConfiguration The server configuration
     */
    public DefaultHttpClientAddressResolver(HttpServerConfiguration serverConfiguration) {
        this.serverConfiguration = serverConfiguration;
        this.trustedProxies = serverConfiguration.getTrustedProxies().stream().map(Cidr::parse).toList();
    }

    @Override
    @Nullable
    public String resolve(HttpRequest request) {
        String configuredHeader = serverConfiguration.getClientAddressHeader();
        if (!trustedProxies.isEmpty()) {
            return resolveBehindTrustedProxies(request, configuredHeader == null ? ForwardedHeaders.X_FORWARDED_FOR : configuredHeader);
        }
        if (configuredHeader != null) {
            return request.getHeaders().get(configuredHeader);
        }

        // Behind a TCP load balancer that sends the PROXY protocol, the client it reports. The
        // balancer passes the HTTP request through unchanged, so any forwarding header was
        // written by the client and must not override it.
        InetSocketAddress proxyProtocolClient = HttpClientAddressResolver.proxyProtocolClientAddress(request);
        if (proxyProtocolClient != null) {
            return proxyProtocolClient.getHostString();
        }

        ProxyHeaderParser proxyHeaderParser = new ProxyHeaderParser(request);
        List<String> addresses = proxyHeaderParser.getFor();
        if (addresses.isEmpty()) {
            InetSocketAddress address = request.getRemoteAddress();
            if (address != null) {
                return address.getHostString();
            } else {
                return null;
            }
        } else {
            return addresses.get(0);
        }
    }

    /**
     * Resolve the client address from a header only as far as trusted proxies vouch for it. Each proxy
     * appends the address of its own peer, so the last entry is vouched for by the peer of this server, and
     * an entry before it only if the address after it is a trusted proxy too.
     *
     * @param request    The request
     * @param headerName The header the trusted proxies write
     * @return The client address: the last one that is not a trusted proxy, or the first one if all are
     */
    @Nullable
    private String resolveBehindTrustedProxies(HttpRequest<?> request, String headerName) {
        // the client a PROXY protocol header reports is the HTTP peer: the balancer passes HTTP through unchanged
        InetSocketAddress peer = HttpClientAddressResolver.proxyProtocolClientAddress(request);
        if (peer == null) {
            peer = request.getRemoteAddress();
        }
        if (peer == null) {
            return null;
        }
        InetAddress peerAddress = peer.getAddress();
        if (peerAddress == null) {
            return peer.getHostString();
        }
        byte[] peerBytes = Cidr.address(peerAddress);
        String client = format(peerBytes);
        if (!isTrustedProxy(peerBytes)) {
            return client;
        }
        List<String> entries = new ArrayList<>();
        for (String value : request.getHeaders().getAll(headerName)) {
            if (!headerName.equalsIgnoreCase(HttpHeaders.FORWARDED)) {
                entries.addAll(Arrays.asList(value.split(",")));
            } else if (!addForwardedFor(value, entries)) {
                return client;
            }
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            String entry = entries.get(i).strip();
            if (entry.isEmpty()) {
                // an empty list element has no meaning (RFC 9110 section 5.6.1)
                continue;
            }
            byte[] address = ENTRY.matcher(entry).matches() ? Cidr.address(entry) : null;
            if (address == null) {
                // e.g. "unknown": nothing vouches for the entries before it
                return client;
            }
            client = format(address);
            if (!isTrustedProxy(address)) {
                return client;
            }
        }
        return client;
    }

    private boolean isTrustedProxy(byte[] address) {
        for (Cidr trustedProxy : trustedProxies) {
            if (trustedProxy.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param address The bytes of an address
     * @return The address without a port, brackets or a zone, so that a client has one spelling as a peer and in a header
     */
    private static String format(byte[] address) {
        try {
            return InetAddress.getByAddress(address).getHostAddress();
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("An address has 4 or 16 bytes", e);
        }
    }

    /**
     * Add the {@code for} value of each element of a {@code Forwarded} header (RFC 7239 section 4). Delimiters
     * in a quoted string do not separate anything, e.g. those a client put in the {@code Host} that a proxy
     * copied. A quote that is not closed, or that is not around a whole value, could make what the client sent
     * absorb what the proxy appended, so a header with one is not used at all.
     *
     * @param header  The value of the header
     * @param entries The entries to add to, {@code unknown} for an element without a {@code for} value
     * @return Whether the quotes of the header are well-formed
     */
    private static boolean addForwardedFor(String header, List<String> entries) {
        int start = 0;
        boolean blank = true;
        String node = null;
        for (int i = 0; i <= header.length(); i++) {
            char c = i == header.length() ? ',' : header.charAt(i);
            if (c == '"') {
                if (i == start || header.charAt(i - 1) != '=') {
                    return false;
                }
                for (i++; i < header.length() && header.charAt(i) != '"'; i++) {
                    if (header.charAt(i) == '\\') {
                        i++;
                    }
                }
                int next = i + 1;
                while (next < header.length() && (header.charAt(next) == ' ' || header.charAt(next) == '\t')) {
                    next++;
                }
                if (i >= header.length() || next < header.length() && header.charAt(next) != ';' && header.charAt(next) != ',') {
                    return false;
                }
            } else if (c == ';' || c == ',') {
                String pair = header.substring(start, i).trim();
                start = i + 1;
                blank &= pair.isEmpty();
                if (node == null && pair.regionMatches(true, 0, FOR, 0, FOR.length())) {
                    node = StringUtils.trimToNull(pair.substring(FOR.length()).replace("\"", ""));
                }
                if (c == ',') {
                    if (!blank) {
                        entries.add(node == null ? "unknown" : node);
                    }
                    blank = true;
                    node = null;
                }
            }
        }
        return true;
    }

}
