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
package io.micronaut.http.server.cors;

import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * An origin, such as the value of an {@code Origin} header, or the host of a request as a server resolves it: a scheme,
 * a host in lower case and a port, the one the scheme implies if none is written.
 *
 * <p>Two origins are {@link #equals(Object) equal} when their scheme, host and port are. Whether an origin is the
 * request's own is answered by {@link #isHostOf(HttpOrigin)}, which compares the host and the port, and the scheme only
 * where the request is known to be over https.</p>
 *
 * @since 5.3.0
 */
final class HttpOrigin {

    private static final int HTTP_PORT = 80;
    private static final int HTTPS_PORT = 443;
    private static final String HTTP = "http";
    private static final String HTTPS = "https";
    private static final int MAX_PORT = 65535;

    private final String scheme;
    private final String host;
    @Nullable
    private final Integer port;
    private final boolean explicitPort;

    private HttpOrigin(String scheme, String host, @Nullable Integer port, boolean explicitPort) {
        this.scheme = scheme;
        this.host = host;
        this.port = port;
        this.explicitPort = explicitPort;
    }

    /**
     * Parses an origin, {@code scheme://host[:port]}.
     *
     * @param value The value, such as an {@code Origin} header
     * @return The origin, or {@code null} if the value has no scheme or host, has user information, or is
     * {@code null} or the opaque origin {@code null}
     */
    static @Nullable HttpOrigin parse(@Nullable String value) {
        if (value == null) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null || uri.getRawUserInfo() != null) {
            return null;
        }
        String host = uri.getHost();
        int explicitPort = uri.getPort();
        if (host == null) {
            // a registry-based name, such as my_service, which the host resolution accepts: URI has no host for it
            String authority = uri.getRawAuthority();
            if (authority == null || authority.indexOf('@') >= 0 || authority.startsWith("[")) {
                return null;
            }
            int separator = authority.indexOf(':');
            if (separator >= 0) {
                explicitPort = parsePort(authority.substring(separator + 1));
                if (explicitPort < 0) {
                    return null;
                }
                authority = authority.substring(0, separator);
            }
            if (authority.isEmpty()) {
                return null;
            }
            host = authority;
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        Integer port;
        if (explicitPort >= 0) {
            port = explicitPort;
        } else if (scheme.equals(HTTPS)) {
            port = HTTPS_PORT;
        } else if (scheme.equals("http")) {
            port = HTTP_PORT;
        } else {
            port = null;
        }
        return new HttpOrigin(scheme, host.toLowerCase(Locale.ROOT), port, explicitPort >= 0);
    }

    /**
     * @return The port, or -1 if the value is not a number from 0 to 65535
     */
    private static int parsePort(String value) {
        if (value.isEmpty() || value.length() > 5) {
            return -1;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        int port = Integer.parseInt(value);
        return port <= MAX_PORT ? port : -1;
    }

    /**
     * Parses the host of a request as a server resolves it, {@code scheme://host[:port]} or {@code host[:port]}.
     *
     * @param host The host
     * @return The origin of the host, or {@code null} if it cannot be parsed
     */
    static @Nullable HttpOrigin ofHost(@Nullable String host) {
        if (host == null) {
            return null;
        }
        return parse(host.contains("://") ? host : "http://" + host);
    }

    /**
     * The origin of a request: its only {@code Origin} header, parsed.
     *
     * @param request The request
     * @return The origin, or {@code null} if the request has more than one {@code Origin} header or its origin
     * cannot be parsed. Check {@link HttpHeaders#ORIGIN} first to tell a request without an origin
     */
    static @Nullable HttpOrigin of(HttpRequest<?> request) {
        List<String> values = request.getHeaders().getAll(HttpHeaders.ORIGIN);
        return values.size() == 1 ? parse(values.get(0)) : null;
    }

    /**
     * Whether this origin, which must be on http or https, names the host and the port of a request. The scheme is
     * compared only where the request is over https: then an origin on http is not the request's own, and a host
     * without a written port is on 443. A request the server sees over http may have been sent over https to a proxy
     * that terminates TLS, unless the server reads a protocol header, so an origin on either scheme is accepted then,
     * and a host without a written port is taken to be on the port 80 or 443, since a resolved host leaves out either.
     *
     * @param target The host of the request, see {@link #ofHost(String)}
     * @return Whether this origin is the request's own
     */
    boolean isHostOf(HttpOrigin target) {
        if (port == null || !host.equals(target.host) || !(HTTP.equals(scheme) || HTTPS.equals(scheme))) {
            // a page of another scheme, such as a browser extension, is no origin of an HTTP server
            return false;
        }
        boolean targetHttps = HTTPS.equals(target.scheme);
        if (targetHttps && !HTTPS.equals(scheme)) {
            // the server knows it is reached over https, from its TLS or a protocol header: a page on http is not its own
            return false;
        }
        if (target.explicitPort) {
            return port.equals(target.port);
        }
        // a target over https without a written port is on 443. Over http it may be a proxy that terminates TLS
        return targetHttps ? port == HTTPS_PORT : port == HTTP_PORT || port == HTTPS_PORT;
    }

    /**
     * Whether this origin names the host and the port of a request, see {@link #isHostOf(HttpOrigin)}.
     *
     * @param host The host of the request, see {@link #ofHost(String)}
     * @return Whether this origin is the request's own
     */
    boolean isHostOf(@Nullable String host) {
        HttpOrigin target = ofHost(host);
        return target != null && isHostOf(target);
    }

    /**
     * @return The scheme, in lower case
     */
    String scheme() {
        return scheme;
    }

    /**
     * @return The host, in lower case, an IPv6 literal in brackets
     */
    String host() {
        return host;
    }

    /**
     * @return The port, or {@code null} for a scheme other than http and https without a written port
     */
    @Nullable Integer port() {
        return port;
    }

    @Override
    public boolean equals(Object o) {
        // compared by scheme, host and port, a default port written or left out
        return o instanceof HttpOrigin other && scheme.equals(other.scheme) && host.equals(other.host)
            && Objects.equals(port, other.port);
    }

    @Override
    public int hashCode() {
        return Objects.hash(scheme, host, port);
    }

    @Override
    public String toString() {
        return port == null ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }
}
