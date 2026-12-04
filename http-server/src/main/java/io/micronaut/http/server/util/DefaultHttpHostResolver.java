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

import io.micronaut.context.BeanProvider;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.HttpServerConfiguration.HostResolutionConfiguration;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Default implementation of {@link HttpHostResolver}.
 *
 * @author James Kleeh
 * @since 1.2.0
 */
@Singleton
public class DefaultHttpHostResolver implements HttpHostResolver {

    private static final String DEFAULT_HOST = "http://localhost";
    private static final HostResolutionConfiguration DEFAULT_HOST_RESOLUTION = new HostResolutionConfiguration();
    // URI accepts these sub-delimiters in a registry-based name, but no host name or address contains them.
    // A comma or a semicolon would mean a list of hosts or parameters rather than one host.
    private static final String SUB_DELIMITERS = "!$&'()*+,;=";
    private static final int MAX_PORT = 65535;
    @Nullable
    private final BeanProvider<EmbeddedServer> embeddedServer;
    private final HttpServerConfiguration serverConfiguration;

    /**
     * @param serverConfiguration The server configuration
     * @param embeddedServer The embedded server provider
     */
    @Inject
    public DefaultHttpHostResolver(HttpServerConfiguration serverConfiguration,
                                   @Nullable BeanProvider<EmbeddedServer> embeddedServer) {
        this.serverConfiguration = serverConfiguration;
        this.embeddedServer = embeddedServer;
    }

    @Override
    public String resolve(@Nullable HttpRequest request) {
        String host;
        if (request != null) {
            HostResolutionConfiguration configuration = serverConfiguration.getHostResolution();
            if (configuration != null && configuration.headersConfigured()) {
                host = getConfiguredHost(request, configuration);
            } else {
                host = getDefaultHost(request);
            }
        } else {
            host = getEmbeddedHost();
        }
        return validateHost(host);
    }

    /**
     * {@inheritDoc}
     *
     * <p>For a subclass, the answer of {@link #resolve(HttpRequest)} is followed, unless it is the {@code http://localhost}
     * that {@link #validateHost(String)} answers for a host {@code allowed-hosts} rejects. Where the request tells its
     * host and the subclass answers as this class does, the answer of this class is used. A subclass that does not
     * change how this class resolves a request falls back to the host of the embedded server for a request without
     * the configured host header, like {@link #resolve(HttpRequest)} does; to refuse such a request in the origin check,
     * it overrides this method.</p>
     */
    @Override
    public @Nullable String resolveRequested(HttpRequest<?> request) {
        String requested = requestedHost(request);
        if (getClass() == DefaultHttpHostResolver.class) {
            return requested;
        }
        // a subclass may resolve the host otherwise, and its answer is followed. Where it answers as this class does
        // and the request tells its host, the host is that of this class, with the scheme of the connection. Only
        // DEFAULT_HOST, which validateHost answers for a host allowed-hosts rejects, is known to be no answer
        String resolved = resolve(request);
        if (requested != null && resolved.equals(defaultResolve(request))) {
            return requested;
        }
        return resolved.equals(DEFAULT_HOST) ? null : resolved;
    }

    /**
     * The host of {@link #resolveRequested(HttpRequest)} as this class resolves it.
     */
    private @Nullable String requestedHost(HttpRequest<?> request) {
        HostResolutionConfiguration configuration = serverConfiguration.getHostResolution();
        String host;
        if (configuration != null && configuration.headersConfigured()) {
            String hostHeader = configuration.getHostHeader();
            boolean portInHost = configuration.isPortInHost();
            if (hostHeader == null) {
                // no host header is configured, only the protocol or the port: the host is the one the client sent,
                // and a configured port header wins over the port in it, which may be the port of the backend
                hostHeader = HttpHeaders.HOST;
                portInHost = configuration.getPortHeader() == null;
            }
            host = configuredHost(request, configuration.getProtocolHeader(), hostHeader, configuration.getPortHeader(), portInHost, false);
        } else {
            host = defaultHost(request, true);
        }
        // allowed-hosts applies to every host here, also to the DEFAULT_HOST that validateHost lets through
        return host != null && isAllowedHost(host) ? host : null;
    }

    /**
     * What {@link #resolve(HttpRequest)} answers with the methods of this class, whichever a subclass overrides.
     */
    private String defaultResolve(HttpRequest<?> request) {
        HostResolutionConfiguration configuration = serverConfiguration.getHostResolution();
        String host;
        if (configuration != null && configuration.headersConfigured()) {
            host = Objects.requireNonNull(configuredHost(request, configuration.getProtocolHeader(), configuration.getHostHeader(),
                configuration.getPortHeader(), configuration.isPortInHost(), true));
        } else {
            String requested = defaultHost(request, false);
            host = requested != null ? requested : embeddedHost();
        }
        return host.equals(DEFAULT_HOST) || isAllowedHost(host) ? host : DEFAULT_HOST;
    }

    private boolean isAllowedHost(String host) {
        HostResolutionConfiguration configuration = serverConfiguration.getHostResolution();
        if (configuration == null) {
            return true;
        }
        List<Pattern> allowedHosts = configuration.getAllowedHosts();
        return allowedHosts.isEmpty() || allowedHosts.stream()
            .map(pattern -> pattern.matcher(host))
            .anyMatch(Matcher::matches);
    }

    /**
     * Validates the host transforming the host value if necessary.
     * @param host The host
     * @return The transformed host
     */
    protected String validateHost(String host) {
        if (!host.equals(DEFAULT_HOST) && !isAllowedHost(host)) {
            return DEFAULT_HOST;
        }
        return host;
    }

    /**
     * @return The host resolved from the embedded server
     */
    protected String getEmbeddedHost() {
        return embeddedHost();
    }

    private String embeddedHost() {
        if (embeddedServer != null) {
            EmbeddedServer server = embeddedServer.get();
            return createHost(server.getScheme(), server.getHost(), server.getPort());
        } else {
            return DEFAULT_HOST;
        }
    }

    /**
     * Resolves the host when no host, protocol or port header is configured. The {@code Forwarded} header
     * is read only while {@link HostResolutionConfiguration#isAllowForwarded()} is true, and the
     * {@code X-Forwarded-*} headers only while {@link HostResolutionConfiguration#isAllowXforwarded()} is true.
     * A subclass that overrides this method without calling {@code super} does not honour these settings.
     *
     * @param request The current request
     * @return The default host
     */
    protected String getDefaultHost(HttpRequest request) {
        String host = defaultHost(request, false);
        return host != null ? host : getEmbeddedHost();
    }

    /**
     * The host of {@link #getDefaultHost(HttpRequest)}, or {@code null} where it falls back to the embedded server.
     * With {@code requested}, the scheme of a {@code Host} header is that of the connection, see
     * {@link #configuredHost}.
     */
    private @Nullable String defaultHost(HttpRequest<?> request, boolean requested) {
        HostResolutionConfiguration configuration = serverConfiguration.getHostResolution();
        if (configuration == null) {
            // no host-resolution property is set: use the defaults of the configuration class
            configuration = DEFAULT_HOST_RESOLUTION;
        }
        boolean allowForwarded = configuration.isAllowForwarded();
        boolean allowXForwarded = configuration.isAllowXforwarded();
        if (allowForwarded || allowXForwarded) {
            ProxyHeaderParser proxyHeaderParser = new ProxyHeaderParser(request, allowForwarded, allowXForwarded);
            String proxyHost = proxyHeaderParser.getHost();
            String proxyScheme = proxyHeaderParser.getHostScheme();
            Integer proxyPort = proxyHeaderParser.getPort();
            // the parser has already split off the port and dropped one outside 1 to 65535
            boolean usable = isValidAuthority(proxyHost, false)
                && (proxyScheme == null || ForwardedHeaders.isScheme(proxyScheme));
            if (usable) {
                return createHost(proxyScheme, proxyHost, proxyPort);
            }
        }

        String hostHeader = request.getHeaders().get(HttpHeaders.HOST);
        if (isValidAuthority(hostHeader, true)) {
            return requested
                ? configuredHost(request, null, HttpHeaders.HOST, null, true, false)
                : getConfiguredHost(request, null, HttpHeaders.HOST, null, true);
        }

        URI uri = request.getUri();
        if (uri.getHost() != null) {
            Integer port = uri.getPort();
            if (port < 0) {
                port = null;
            }
            return createHost(uri.getScheme(), uri.getHost(), port);
        }

        return null;
    }

    /**
     * @param request The current request
     * @param configuration The configuration
     * @return The configured host
     */
    protected String getConfiguredHost(HttpRequest request, HostResolutionConfiguration configuration) {
        return getConfiguredHost(request, configuration.getProtocolHeader(), configuration.getHostHeader(), configuration.getPortHeader(), configuration.isPortInHost());
    }

    /**
     * @param request The current request
     * @param schemeHeader The scheme or protocol header name
     * @param hostHeader The host header name
     * @param portHeader The port header name
     * @param isPortInHost If the port can be part of the host value
     * @return The configured host
     */
    protected String getConfiguredHost(HttpRequest request, @Nullable String schemeHeader, @Nullable String hostHeader, @Nullable String portHeader, boolean isPortInHost) {
        return Objects.requireNonNull(configuredHost(request, schemeHeader, hostHeader, portHeader, isPortInHost, true));
    }

    /**
     * The host of {@link #getConfiguredHost(HttpRequest, String, String, String, boolean)}. Without {@code fallback},
     * it is {@code null} where that falls back to the host of the embedded server, and a scheme that no header or URI
     * gives is that of the connection the request came over rather than the server's: a server with an http and an
     * https listener reports https.
     */
    private @Nullable String configuredHost(HttpRequest<?> request, @Nullable String schemeHeader, @Nullable String hostHeader, @Nullable String portHeader, boolean isPortInHost, boolean fallback) {
        HttpHeaders headers = request.getHeaders();
        String scheme = null;
        if (schemeHeader != null) {
            scheme = headers.get(schemeHeader);
            if (scheme != null && !ForwardedHeaders.isScheme(scheme)) {
                scheme = null;
            }
        }
        if (scheme == null) {
            scheme = request.getUri().getScheme();
        }
        if (scheme == null && !fallback) {
            scheme = request.isSecure() ? HttpRequest.SCHEME_HTTPS : HttpRequest.SCHEME_HTTP;
        }
        if (scheme == null && embeddedServer != null) {
            scheme = embeddedServer.get().getScheme();
        }

        String host = null;
        Integer hostPort = null;
        if (hostHeader != null) {
            host = headers.get(hostHeader);
            if (host != null && !isValidAuthority(host, isPortInHost)) {
                host = null;
            }
            if (host != null && !isPortInHost) {
                // without port-in-host the port of the value is split off as well, so that a port header or the
                // default-port omission of createHost applies to it; isValidAuthority checked it is from 1 to 65535
                int hostSeparatorIndex = portSeparatorIndex(host);
                if (hostSeparatorIndex != -1) {
                    hostPort = Integer.valueOf(host.substring(hostSeparatorIndex + 1));
                    host = host.substring(0, hostSeparatorIndex);
                }
            }
        }
        if (host == null) {
            host = request.getUri().getHost();
        }
        if (host == null && !fallback) {
            return null;
        }
        if (host == null && embeddedServer != null) {
            host = embeddedServer.get().getHost();
        }

        Integer port;
        int separatorIndex = host != null ? portSeparatorIndex(host) : -1;
        if (isPortInHost && separatorIndex != -1) {
            try {
                port = Integer.valueOf(host.substring(separatorIndex + 1).trim());
            } catch (NumberFormatException e) {
                port = null;
            }
            host = host.substring(0, separatorIndex).trim();
        } else if (portHeader != null) {
            // the port header wins over a port in the configured host header
            port = headers.get(portHeader, Integer.class).orElse(hostPort);
        } else if (hostPort != null) {
            port = hostPort;
        } else {
            port = request.getUri().getPort();
            if (port < 0) {
                port = null;
            }
        }

        return createHost(scheme, host, port);
    }

    /**
     * @param authority A host, optionally followed by {@code :} and a port
     * @return The index of the port separator, or -1. The separator of a bracketed IPv6 literal follows the
     * closing bracket
     */
    private static int portSeparatorIndex(String authority) {
        int ipv6End = authority.startsWith("[") ? authority.indexOf(']') : -1;
        return authority.indexOf(':', ipv6End + 1);
    }

    /**
     * @param authority A host, optionally followed by {@code :} and a port. It is not trimmed: the value is
     *                  checked as it is used
     * @param portInHost Whether anything after the port separator is removed before the host is used
     * @return Whether the value is a URI authority without user information, whitespace, or list or parameter
     * separators, with a non-empty host, and whose port, if it stays part of the host, is a number from 1 to 65535
     */
    private static boolean isValidAuthority(@Nullable String authority, boolean portInHost) {
        if (authority == null || !(isPlainAuthority(authority) || isUriAuthority(authority))) {
            return false;
        }
        int hostEnd = authority.startsWith("[") ? authority.indexOf(']') + 1 : authority.indexOf(':');
        if (hostEnd < 0) {
            hostEnd = authority.length();
        }
        if (hostEnd == 0) {
            return false;
        }
        if (portInHost || hostEnd == authority.length()) {
            return true;
        }
        String port = authority.substring(hostEnd + 1);
        if (port.isEmpty() || port.length() > 5 || !port.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return false;
        }
        int number = Integer.parseInt(port);
        return number >= 1 && number <= MAX_PORT;
    }

    /**
     * A fast path for {@link #isUriAuthority(String)}: a non-empty value made only of letters, digits and
     * {@code -._~:} always parses as a URI authority equal to itself, without user information.
     *
     * @param authority A host, optionally followed by {@code :} and a port
     * @return Whether the value is made only of those characters
     */
    static boolean isPlainAuthority(String authority) {
        if (authority.isEmpty()) {
            return false;
        }
        for (int i = 0; i < authority.length(); i++) {
            char c = authority.charAt(i);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '-' || c == '.' || c == '_' || c == '~' || c == ':';
            if (!plain) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param authority A host, optionally followed by {@code :} and a port
     * @return Whether the value has no sub-delimiter and parses as a URI authority equal to itself, without
     * user information
     */
    static boolean isUriAuthority(String authority) {
        if (authority.chars().anyMatch(c -> SUB_DELIMITERS.indexOf(c) >= 0)) {
            return false;
        }
        URI uri;
        try {
            uri = new URI("http://" + authority + '/');
        } catch (URISyntaxException e) {
            return false;
        }
        // An authority ends at the first '/', '?' or '#', so a value equal to the parsed authority contains none
        // of them: it adds no path, query or fragment. getHost() is not checked: it is null for a registry-based
        // name such as my_service
        return authority.equals(uri.getRawAuthority()) && uri.getRawUserInfo() == null;
    }

    private String createHost(@Nullable String scheme, @Nullable String host, @Nullable Integer port) {
        scheme = scheme == null ? "http" : scheme;
        host = host == null ? "localhost" : host;
        // a port outside 1 to 65535, from a port header or after the host with port-in-host, is dropped
        // like a port that is not a number
        if (port != null && port >= 1 && port <= MAX_PORT && port != 80 && port != 443) {
            return scheme + "://" + host + ":" + port;
        } else {
            return scheme + "://" + host;
        }
    }

}
