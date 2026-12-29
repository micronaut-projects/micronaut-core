/*
 * Copyright 2017-2023 original authors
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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ImmutableArgumentConversionContext;
import io.micronaut.core.execution.CompletableFutureExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.socket.SocketUtils;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.SameOrigin;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.ConditionalFilter;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.annotation.PreMatching;
import io.micronaut.http.server.util.HttpHostResolver;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.RouteConditionContext;
import io.micronaut.web.router.RouteInfo;
import io.micronaut.web.router.RouteLocator;
import io.micronaut.web.router.RouteMatch;
import io.micronaut.web.router.Router;
import io.micronaut.web.router.UriRouteMatch;
import io.micronaut.web.router.resource.StaticResourceResolver;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_ALLOW_PRIVATE_NETWORK;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_MAX_AGE;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD;
import static io.micronaut.http.HttpHeaders.ACCESS_CONTROL_REQUEST_PRIVATE_NETWORK;
import static io.micronaut.http.HttpHeaders.ORIGIN;
import static io.micronaut.http.HttpHeaders.VARY;
import static io.micronaut.http.annotation.Filter.MATCH_ALL_PATTERN;

/**
 * Responsible for handling CORS requests and responses.
 *
 * @author James Kleeh
 * @author Graeme Rocher
 * @since 1.0
 */
@ServerFilter(MATCH_ALL_PATTERN)
public class CorsFilter implements Ordered, ConditionalFilter {
    public static final int CORS_FILTER_ORDER = ServerFilterPhase.METRICS.after();

    private static final Logger LOG = LoggerFactory.getLogger(CorsFilter.class);
    /**
     * The headers a proxy tells the host of a request with, whether or not the host resolution reads them: a replaced
     * {@link HttpHostResolver} may read any of them.
     */
    private static final Set<String> FORWARDING_HEADERS = Set.of("forwarded", "x-forwarded-host", "x-forwarded-proto", "x-forwarded-port");
    private static final String SEC_FETCH_SITE = "Sec-Fetch-Site";
    private static final String SAME_ORIGIN = "same-origin";
    private static final String NULL_ORIGIN = "null";
    private static final String CROSS_SITE = "cross-site";
    private static final String SAME_SITE = "same-site";
    private static final ArgumentConversionContext<HttpMethod> CONVERSION_CONTEXT_HTTP_METHOD = ImmutableArgumentConversionContext.of(HttpMethod.class);

    protected final HttpServerConfiguration.CorsConfiguration corsConfiguration;

    @Nullable
    private final HttpHostResolver httpHostResolver;

    private final HttpServerConfiguration.@Nullable HostResolutionConfiguration hostResolution;

    private final Router router;

    @Nullable
    private final StaticResourceResolver staticResourceResolver;

    /**
     * The {@link CrossOrigin} configuration per route, with the annotations it was built from.
     * Only the routes registered with the router are cached, so this stays bounded: a route locator builds new
     * routes for every located target, and those are not kept.
     */
    private final Map<RouteInfo<?>, RouteCorsConfiguration> routeConfigurations = new ConcurrentHashMap<>();

    private final Supplier<Set<RouteInfo<?>>> registeredRoutes = SupplierUtil.memoized(this::collectRegisteredRoutes);

    /**
     * Whether a request the origin check refused was logged at WARN level, which only the first one is.
     */
    private final AtomicBoolean refusalLogged = new AtomicBoolean();

    /**
     * @param corsConfiguration The {@link CorsOriginConfiguration} instance
     * @param staticResourceResolver Static Resource Resolver
     * @param router  Router
     * @param httpHostResolver  HTTP Host resolver
     */
    public CorsFilter(HttpServerConfiguration.CorsConfiguration corsConfiguration,
                      @Nullable
                      StaticResourceResolver staticResourceResolver,
                      Router router,
                      @Nullable HttpHostResolver httpHostResolver) {
        this(corsConfiguration, staticResourceResolver, router, httpHostResolver, null);
    }

    /**
     * @param corsConfiguration The {@link CorsOriginConfiguration} instance
     * @param staticResourceResolver Static Resource Resolver
     * @param router  Router
     * @param httpHostResolver  HTTP Host resolver
     * @param hostResolution The host resolution configuration
     */
    @Inject
    CorsFilter(HttpServerConfiguration.CorsConfiguration corsConfiguration,
                      @Nullable
                      StaticResourceResolver staticResourceResolver,
                      Router router,
                      @Nullable HttpHostResolver httpHostResolver,
                      HttpServerConfiguration.@Nullable HostResolutionConfiguration hostResolution) {
        this.corsConfiguration = corsConfiguration;
        this.httpHostResolver = httpHostResolver;
        this.router = router;
        this.staticResourceResolver = staticResourceResolver;
        this.hostResolution = hostResolution;
        warnIfNoOriginIsAllowed(corsConfiguration);
    }

    /**
     * Logs a warning for each CORS setting that has no effect because it names no origin, such as a configuration whose
     * {@code allowed-origins} is missing or misspelled.
     */
    private static void warnIfNoOriginIsAllowed(HttpServerConfiguration.CorsConfiguration corsConfiguration) {
        if (!corsConfiguration.isEnabled()) {
            return;
        }
        Map<String, CorsOriginConfiguration> configurations = corsConfiguration.getConfigurations();
        if (configurations.isEmpty()) {
            LOG.warn("CORS is enabled, but there are no micronaut.server.cors.configurations, so only the responses of routes with @CrossOrigin are shared with other origins");
        }
        configurations.forEach((name, configuration) -> {
            if (configuration.getAllowedOrigins().isEmpty() && configuration.getAllowedOriginsRegex().isEmpty()) {
                LOG.warn("The CORS configuration '{}' allows no origin. Set micronaut.server.cors.configurations.{}.allowed-origins "
                    + "to the origins to allow, or to '*' to allow any origin", name, name);
            }
        });
    }

    @Override
    public boolean isEnabled(HttpRequest<?> request) {
        if (request.getOrigin().isPresent()) {
            return true;
        }
        LOG.trace("Http Header {} not present. Proceeding with the request.", ORIGIN);
        return false;
    }

    @PreMatching
    @RequestFilter
    @Internal
    public final @Nullable ExecutionFlow<@Nullable HttpResponse<?>> filterPreFlightRequest(HttpRequest<?> request) {
        if (isEnabled(request) && CorsUtil.isPreflightRequest(request)) {
            return preflight(request);
        }
        return null; // proceed
    }

    /**
     * Answer a preflight request with the routes of its path. The routes under the prefix of an
     * asynchronous route locator are known once the locator located its target: the preflight
     * request waits for it here, where the filters see it like any other preflight request.
     *
     * @param request The preflight request
     * @return The response, or {@code null} to proceed
     */
    private @Nullable ExecutionFlow<@Nullable HttpResponse<?>> preflight(HttpRequest<?> request) {
        // finding the routes of the path starts the asynchronous route locators of the path
        List<UriRouteMatch<Object, Object>> routeMatches = router != null ? router.findAny(request) : Collections.emptyList();
        CompletionStage<?> located = RouteLocator.whenLocated(request);
        if (located != null) {
            // find the routes again once the targets are located, which may locate again
            PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
            return CompletableFutureExecutionFlow.just(located.toCompletableFuture()).flatMap(done -> propagatedContext.propagate(() -> {
                ExecutionFlow<@Nullable HttpResponse<?>> next = preflight(request);
                return next == null ? ExecutionFlow.empty() : next;
            }));
        }
        CorsOriginConfiguration corsOriginConfiguration;
        if (requestsHostHeaderOfLocalTarget(request)) {
            corsOriginConfiguration = getNamedConfiguration(request, routeMatches);
            if (corsOriginConfiguration == null) {
                // also when CORS is not configured here: another filter may answer the preflight
                return ExecutionFlow.just(crossOriginForbidden());
            }
        } else {
            corsOriginConfiguration = getAnyConfiguration(request, routeMatches).orElse(null);
        }
        if (corsOriginConfiguration != null) {
            if (isAnyOrigin(corsOriginConfiguration) && shouldRejectCrossOriginPreflight(request, routeMatches)) {
                return ExecutionFlow.just(crossOriginForbidden());
            }
            return ExecutionFlow.just(handlePreflightRequest(request, corsOriginConfiguration, routeMatches));
        }
        return null; // proceed
    }

    @RequestFilter
    @Nullable
    @Internal
    public final HttpResponse<?> filterRequest(HttpRequest<?> request) {
        String origin = request.getOrigin().orElse(null);
        if (origin == null) {
            LOG.trace("Http Header {} not present. Proceeding with the request.", HttpHeaders.ORIGIN);
            return null; // proceed
        }
        // a same-origin request of a page that sends no referrer has the opaque origin null. It is no cross-origin
        // request, so the guards against those leave it alone; Sec-Fetch-Site is set by the browser, a page cannot send it.
        // A request the origin check does not cover meets the drive-by localhost protection as before
        boolean sameOriginNull = NULL_ORIGIN.equals(origin) && SAME_ORIGIN.equalsIgnoreCase(request.getHeaders().get(SEC_FETCH_SITE))
            && corsConfiguration.getOriginCheck() != OriginCheck.NONE && isOriginChecked(request, routesOf(request));
        CorsOriginConfiguration corsOriginConfiguration = getConfiguration(request).orElse(null);
        if (corsOriginConfiguration != null) {
            // These validation might be configured on the actual route
            if (validateMethodToMatch(request, corsOriginConfiguration).isEmpty()) {
                return forbidden();
            }
            if (sameOriginNull) {
                return null; // proceed
            }
            if (shouldDenyToPreventDriveByLocalhostAttack(corsOriginConfiguration, request)) {
                LOG.trace("The resolved configuration allows any origin. To prevent drive-by-localhost attacks the request is forbidden");
                return forbidden();
            }
            if (isAnyOrigin(corsOriginConfiguration) && shouldRejectCrossOrigin(request, origin)) {
                return crossOriginForbidden();
            }
            return null; // proceed
        } else if (sameOriginNull) {
            return null; // proceed
        } else if (shouldDenyToPreventDriveByLocalhostAttack(origin, request)) {
            LOG.trace("The request specifies an origin different than localhost. To prevent drive-by-localhost attacks the request is forbidden");
            return forbidden();
        } else if (shouldRejectCrossOrigin(request, origin)) {
            return crossOriginForbidden();
        }
        LOG.trace("CORS configuration not found for {} origin", origin);
        return null; // proceed
    }

    @ResponseFilter
    @Internal
    public final void filterResponse(HttpRequest<?> request, MutableHttpResponse<?> response) {
        CorsOriginConfiguration corsOriginConfiguration = getConfiguration(request).orElse(null);
        if (corsOriginConfiguration != null) {
            if (CorsUtil.isPreflightRequest(request)) {
                decorateResponseWithHeadersForPreflightRequest(request, response, corsOriginConfiguration);
            }
            decorateResponseWithHeaders(request, response, corsOriginConfiguration);
        }
    }

    /**
     * @param corsOriginConfiguration CORS Origin configuration for request's HTTP Header origin.
     * @param request                 HTTP Request
     * @return {@literal true} if the resolved host is localhost or 127.0.0.1 address and the CORS configuration has any for allowed origins.
     */
    protected boolean shouldDenyToPreventDriveByLocalhostAttack(CorsOriginConfiguration corsOriginConfiguration,
                                                                HttpRequest<?> request) {
        if (corsConfiguration.isLocalhostPassThrough()) {
            return false;
        }
        if (httpHostResolver == null) {
            return false;
        }
        String origin = request.getOrigin().orElse(null);
        if (origin == null) {
            return false;
        }
        if (isOriginLocal(origin)) {
            return false;
        }
        return (
            corsOriginConfiguration.getAllowedOriginsRegex().isEmpty() && isAny(corsOriginConfiguration.getAllowedOrigins())
        ) && isTargetLocal(httpHostResolver, request);
    }

    /**
     * @param origin  HTTP Header {@link HttpHeaders#ORIGIN} value.
     * @param request HTTP Request
     * @return {@literal true} if the resolved host is localhost or 127.0.0.1 and origin is not one of these then deny it.
     */
    protected boolean shouldDenyToPreventDriveByLocalhostAttack(String origin,
                                                                HttpRequest<?> request) {
        if (corsConfiguration.isLocalhostPassThrough()) {
            return false;
        }
        if (httpHostResolver == null) {
            return false;
        }
        return !isOriginLocal(origin) && isTargetLocal(httpHostResolver, request);
    }

    /**
     * Whether a request from an origin that no CORS configuration allows by name or pattern is rejected, see
     * {@link OriginCheck}: when the request is checked and its origin does not name the host and the port of the
     * request. The host is resolved by the {@link HttpHostResolver#resolveRequested(HttpRequest)}, which reads a
     * forwarded host only as {@code micronaut.server.host-resolution} configures it, and a request whose host it cannot
     * tell is rejected. A browser sends such a header to another origin only
     * after a preflight, which {@link #shouldRejectCrossOriginPreflight} refuses when the request would be rejected
     * here. The opaque origin {@code null} and a request with two origins are rejected.
     *
     * @param request The request, with an {@code Origin} header
     * @param origin The origin
     * @return Whether to answer with 403
     */
    private boolean shouldRejectCrossOrigin(HttpRequest<?> request, String origin) {
        if (corsConfiguration.getOriginCheck() == OriginCheck.NONE) {
            return false;
        }
        return isOriginChecked(request, routesOf(request)) && !isOriginAccepted(request, origin);
    }

    /**
     * Whether a preflight request whose origin only a configuration of any origin allows is rejected: when the request
     * it asks for would be checked and rejected, see {@link #shouldRejectCrossOrigin(HttpRequest, String)}. Without
     * this, such a configuration would grant a page of another origin a header that the host resolution reads the host
     * from, such as {@code X-Forwarded-Host}, and the page could make the request name its own origin as the host. The
     * routes are those that serve the requested method, the routes the preflight is answered for; the request is
     * taken to be checked if any of them is. Same-origin requests are never preflighted, so this rejects only
     * cross-origin requests that the check would reject anyway.
     *
     * @param request The preflight request
     * @param routeMatches The routes of the path of the request
     * @return Whether to answer with 403
     */
    private boolean shouldRejectCrossOriginPreflight(HttpRequest<?> request, List<UriRouteMatch<Object, Object>> routeMatches) {
        String origin = request.getOrigin().orElse(null);
        if (origin == null || corsConfiguration.getOriginCheck() == OriginCheck.NONE) {
            return false;
        }
        List<RouteMatch<?>> requested = requestedRoutes(request, routeMatches);
        return isOriginChecked(request, requested) && !isOriginAccepted(request, origin);
    }

    /**
     * Whether a preflight request to this machine, from an origin that is not local, asks to send a header that the
     * host resolution may read. Only the proxy in front of the server sends those. The drive-by localhost protection
     * trusts them, so a page must not get to send one and name another host with it, unless a configuration allows its
     * origin by name or pattern.
     *
     * @param request The preflight request
     * @return Whether only a configuration that names the origin can grant the preflight
     */
    private boolean requestsHostHeaderOfLocalTarget(HttpRequest<?> request) {
        if (corsConfiguration.isLocalhostPassThrough() || httpHostResolver == null) {
            return false;
        }
        String origin = request.getOrigin().orElse(null);
        if (origin == null || isOriginLocal(origin) || !isSentToLocalHost(request)) {
            return false;
        }
        for (String header : request.getHeaders().get(ACCESS_CONTROL_REQUEST_HEADERS, ConversionContext.LIST_OF_STRING).orElse(List.of())) {
            if (isHostResolutionHeader(header.trim())) {
                LOG.debug("The preflight from the origin {} asks to send {}, which the host is resolved from. Only a configuration that names the origin can allow it", origin, header);
                return true;
            }
        }
        return false;
    }

    private boolean isHostResolutionHeader(String header) {
        return FORWARDING_HEADERS.contains(header.toLowerCase(Locale.ROOT))
            || (hostResolution != null && (header.equalsIgnoreCase(hostResolution.getHostHeader())
                || header.equalsIgnoreCase(hostResolution.getProtocolHeader())
                || header.equalsIgnoreCase(hostResolution.getPortHeader())));
    }

    /**
     * Whether a checked request is accepted from its origin: the origin names the host and the port of the request. A
     * CORS configuration that allows the origin by name or pattern is chosen over one of any origin for a checked
     * request, see {@link #preferNamed}, and is not checked here. The host match does not tell a scheme the server does
     * not know, so a request that the browser marks as cross-site or same-site with {@code Sec-Fetch-Site}, such as one
     * from a page on {@code http://} to the same host on {@code https://}, is not accepted by it.
     */
    private boolean isOriginAccepted(HttpRequest<?> request, String origin) {
        HttpOrigin parsed = HttpOrigin.of(request);
        String host = hostOf(request);
        if (parsed != null && parsed.isHostOf(host) && !isMarkedCrossOrigin(request)) {
            return true;
        }
        if (refusalLogged.compareAndSet(false, true)) {
            // the first refusal is logged so that a 403 a legitimate page gets is easy to explain
            LOG.warn("Refused a request to {} from the origin {}, which is not the host {} of the request. Allow the origin by "
                    + "name in a CORS configuration (micronaut.server.cors.configurations.*.allowed-origins), or change "
                    + "micronaut.server.cors.origin-check (currently {}). Further refusals are logged at DEBUG level.",
                request.getPath(), origin, host, corsConfiguration.getOriginCheck());
        } else {
            LOG.debug("The origin {} is not the host {} of the request, and no CORS configuration allows it by name. The request is forbidden", origin, host);
        }
        return false;
    }

    /**
     * Whether the browser marks the request as sent from another origin. Browsers send {@code Sec-Fetch-Site} with
     * every request, and compare the scheme and the port, which the host resolution may not tell.
     */
    private static boolean isMarkedCrossOrigin(HttpRequest<?> request) {
        String site = request.getHeaders().get(SEC_FETCH_SITE);
        return CROSS_SITE.equalsIgnoreCase(site) || SAME_SITE.equalsIgnoreCase(site);
    }

    /**
     * The host the origin of a checked request is compared with: the host the request was sent to, as
     * {@link HttpHostResolver#resolveRequested(HttpRequest)} resolves it. When that cannot be told, because
     * {@code micronaut.server.host-resolution.allowed-hosts} rejects the host or the request lacks the configured host
     * header, there is none, and the request is refused unless a CORS configuration allows its origin by name.
     *
     * @param request The request
     * @return The host, or {@code null} if it cannot be told
     */
    private @Nullable String hostOf(HttpRequest<?> request) {
        return httpHostResolver != null ? httpHostResolver.resolveRequested(request) : RouteConditionContext.fallback().host(request);
    }

    private boolean isOriginChecked(HttpRequest<?> request, List<RouteMatch<?>> routeMatches) {
        return switch (corsConfiguration.getOriginCheck()) {
            case NONE -> false;
            case ANNOTATED -> isSameOriginRoute(routeMatches);
            case LOCALHOST -> isSameOriginRoute(routeMatches) || (!corsConfiguration.isLocalhostPassThrough()
                && isLoopbackListener(request));
            case ALL -> true;
        };
    }

    /**
     * Whether the listener that accepted the connection of the request is bound to a loopback address, as the
     * development mode binds the server: the server is then not reachable from other machines through it, and any
     * request with an origin comes from a page in a browser on the same machine. This is the bind address the server
     * reports, not the {@code Host} the request names, which a page of another site controls, for example with DNS
     * rebinding. A listener on the wildcard address, or one the server does not report, is not a loopback listener.
     */
    private static boolean isLoopbackListener(HttpRequest<?> request) {
        // a filter may continue with a wrapper of the request the server created
        HttpRequest<?> current = request;
        while (!(current instanceof ServerHttpRequest<?>) && current instanceof HttpRequestWrapper<?> wrapper) {
            current = wrapper.getDelegate();
        }
        return current instanceof ServerHttpRequest<?> serverRequest
            && serverRequest.getListenerAddress() instanceof InetSocketAddress address
            && address.getAddress() != null
            && address.getAddress().isLoopbackAddress();
    }

    /**
     * Whether one of the routes is marked with {@link SameOrigin}, such as the management endpoints.
     */
    private static boolean isSameOriginRoute(List<RouteMatch<?>> routeMatches) {
        for (RouteMatch<?> routeMatch : routeMatches) {
            if (routeMatch.getAnnotationMetadata().hasStereotype(SameOrigin.class)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The first of the configurations, all of a route's or all global ones, that allows the origin. For a checked
     * request, one that allows the origin by name or pattern comes before one of any origin: a configuration of any
     * origin does not open a checked route, so the configuration that names the origin decides the methods, headers
     * and credentials of the request, its preflight and its response. A route's own configurations come before the
     * global ones, so a global configuration is not used for a route whose own configuration allows the origin.
     * Requests that are not checked are handled with the first configuration that allows the origin, as before.
     *
     * @param request The request
     * @param origin The origin
     * @param configurations The configurations, in order
     * @param routeMatches The routes of the request
     * @return The configuration to handle the request with, or {@code null} if none allows the origin
     */
    private @Nullable CorsOriginConfiguration preferNamed(HttpRequest<?> request, String origin,
                                                          Collection<CorsOriginConfiguration> configurations,
                                                          List<RouteMatch<?>> routeMatches) {
        CorsOriginConfiguration first = null;
        for (CorsOriginConfiguration configuration : configurations) {
            if (matchesOrigin(configuration, origin)) {
                first = configuration;
                break;
            }
        }
        if (first == null || !isAnyOrigin(first) || corsConfiguration.getOriginCheck() == OriginCheck.NONE
            || !isOriginChecked(request, routeMatches)) {
            return first;
        }
        for (CorsOriginConfiguration configuration : configurations) {
            if (!isAnyOrigin(configuration) && matchesOrigin(configuration, origin)) {
                return configuration;
            }
        }
        return first;
    }

    private static boolean isAnyOrigin(CorsOriginConfiguration configuration) {
        return configuration.getAllowedOriginsRegex().isEmpty() && isAny(configuration.getAllowedOrigins());
    }

    /*
     * The resolved host comes from a forwarding header only when the host resolution is configured to read it. Such a
     * header is trusted: a proxy on this machine may send a loopback Host with it. A page can only send it after a
     * preflight, which requestsHostHeaderOfLocalTarget refuses when the Host is local.
     */
    static boolean isTargetLocal(HttpHostResolver hostResolver, HttpRequest<?> request) {
        // a host that cannot be told is taken to be local, as the fallback of host resolution is
        String requested = hostResolver.resolveRequested(request);
        return requested == null || isHostLocal(requested);
    }

    /*
     * Whether the Host the request was sent with, or the host of its URI if there is none, is this machine.
     */
    private static boolean isSentToLocalHost(HttpRequest<?> request) {
        String hostHeader = request.getHeaders().get(HttpHeaders.HOST);
        if (hostHeader != null) {
            return isHostNameLocal(extractHostName(hostHeader));
        }
        // URI.getHost() keeps the brackets of an IPv6 literal, like a Host header
        String uriHost = request.getUri().getHost();
        return uriHost != null && isHostNameLocal(extractHostName(uriHost));
    }

    /*
     * Checks the host of a resolved "scheme://host[:port]" string.
     *
     * This is fine for host, as the request had to get here.
     */
    private static boolean isHostLocal(String hostString) {
        int schemeEnd = hostString.indexOf("://");
        String authority = schemeEnd == -1 ? hostString : hostString.substring(schemeEnd + 3);
        return isHostNameLocal(extractHostName(authority));
    }

    /*
     * Returns the host name of a "host[:port]" authority, keeping a bracketed IPv6 literal whole.
     */
    private static String extractHostName(String authority) {
        String value = authority.trim();
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            return end == -1 ? value.substring(1) : value.substring(1, end);
        }
        int end = value.length();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ':' || c == '/') {
                end = i;
                break;
            }
        }
        return value.substring(0, end);
    }

    /*
     * Every name or literal a browser sends to the loopback interface: localhost and its subdomains, 127.0.0.0/8
     * (checked by prefix as there are multiple loopback addresses on linux), the unspecified address and the IPv6
     * loopback, unspecified and IPv4-mapped loopback literals.
     */
    private static boolean isHostNameLocal(String hostName) {
        String host = hostName.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.equals(SocketUtils.LOCALHOST) || host.endsWith("." + SocketUtils.LOCALHOST)
            || host.startsWith("127.") || host.equals("0.0.0.0")) {
            return true;
        }
        if (host.indexOf(':') != -1) {
            // an IPv6 literal. The brackets make InetAddress parse a literal only: anything else
            // fails without a name lookup, which would block the event loop on a client-chosen name
            try {
                InetAddress address = InetAddress.getByName("[" + host + "]");
                return address.isLoopbackAddress() || address.isAnyLocalAddress();
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return false;
    }

    /*
     * For Origin, we need to be more strict as otherwise an address like 127.malicious.com would be allowed.
     */
    private boolean isOriginLocal(String hostString) {
        try {
            URI uri = URI.create(hostString);
            String host = uri.getHost();
            return SocketUtils.LOCALHOST.equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public int getOrder() {
        return CORS_FILTER_ORDER;
    }

    private Optional<HttpMethod> validateMethodToMatch(HttpRequest<?> request,
                                                       CorsOriginConfiguration config) {
        HttpMethod methodToMatch = methodToMatch(request);
        if (!methodAllowed(config, methodToMatch)) {
            return Optional.empty();
        }
        return Optional.of(methodToMatch);
    }

    /**
     * @param config   The {@link CorsOriginConfiguration} instance
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setAllowCredentials(CorsOriginConfiguration config, MutableHttpResponse<?> response) {
        if (config.isAllowCredentials()) {
            response.header(ACCESS_CONTROL_ALLOW_CREDENTIALS, StringUtils.TRUE);
        }
    }

    /**
     * Sets the HTTP Header {@value HttpHeaders#ACCESS_CONTROL_ALLOW_PRIVATE_NETWORK} in the response to {@code true}, if the {@link CorsOriginConfiguration#isAllowPrivateNetwork()} is {@code true}.
     *
     * @param config   The {@link CorsOriginConfiguration} instance
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setAllowPrivateNetwork(CorsOriginConfiguration config, MutableHttpResponse<?> response) {
        if (config.isAllowPrivateNetwork()) {
            response.header(ACCESS_CONTROL_ALLOW_PRIVATE_NETWORK, StringUtils.TRUE);
        }
    }

    /**
     * @param exposedHeaders A list of the exposed headers
     * @param response       The {@link MutableHttpResponse} object
     */
    protected void setExposeHeaders(List<String> exposedHeaders, MutableHttpResponse<?> response) {
        if (corsConfiguration.isSingleHeader()) {
            String headerValue = String.join(",", exposedHeaders);
            if (StringUtils.isNotEmpty(headerValue)) {
                response.header(ACCESS_CONTROL_EXPOSE_HEADERS, headerValue);
            }
        } else {
            exposedHeaders.forEach(header -> response.header(ACCESS_CONTROL_EXPOSE_HEADERS, header));
        }
    }

    /**
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setVary(MutableHttpResponse<?> response) {
        response.header(VARY, ORIGIN);
    }

    /**
     * @param origin   The origin
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setOrigin(@Nullable String origin, MutableHttpResponse<?> response) {
        if (origin != null) {
            response.header(ACCESS_CONTROL_ALLOW_ORIGIN, origin);
        }
    }

    /**
     * @param method   The {@link HttpMethod} object
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setAllowMethods(HttpMethod method, MutableHttpResponse<?> response) {
        response.header(ACCESS_CONTROL_ALLOW_METHODS, method);
    }

    /**
     * @param optionalAllowHeaders A list with optional allow headers
     * @param response             The {@link MutableHttpResponse} object
     */
    protected void setAllowHeaders(List<?> optionalAllowHeaders, MutableHttpResponse<?> response) {
        List<String> allowHeaders = optionalAllowHeaders.stream().map(Object::toString).collect(Collectors.toList());
        if (corsConfiguration.isSingleHeader()) {
            String headerValue = String.join(",", allowHeaders);
            if (StringUtils.isNotEmpty(headerValue)) {
                response.header(ACCESS_CONTROL_ALLOW_HEADERS, headerValue);
            }
        } else {
            allowHeaders
                .stream()
                .map(StringUtils::trimLeadingWhitespace)
                .forEach(header -> response.header(ACCESS_CONTROL_ALLOW_HEADERS, header));
        }
    }

    /**
     * @param maxAge   The max age
     * @param response The {@link MutableHttpResponse} object
     */
    protected void setMaxAge(long maxAge, MutableHttpResponse<?> response) {
        if (maxAge > -1) {
            response.header(ACCESS_CONTROL_MAX_AGE, Long.toString(maxAge));
        }
    }

    private Optional<CorsOriginConfiguration> getConfiguration(HttpRequest<?> request) {
        String requestOrigin = request.getOrigin().orElse(null);
        if (requestOrigin == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectConfiguration(request, requestOrigin, routesOf(request)));
    }

    /**
     * The route of a matched request, as a list.
     */
    private static List<RouteMatch<?>> routesOf(HttpRequest<?> request) {
        return RouteAttributes.getRouteMatch(request)
            .<List<RouteMatch<?>>>map(List::of)
            .orElse(List.of());
    }

    /**
     * The configuration a request is handled with: that of the first route that allows the origin, or else the first
     * global configuration that does, see {@link #preferNamed}.
     */
    private @Nullable CorsOriginConfiguration selectConfiguration(HttpRequest<?> request, String requestOrigin, List<RouteMatch<?>> routeMatches) {
        List<CorsOriginConfiguration> routeConfigurations = new ArrayList<>(routeMatches.size());
        for (RouteMatch<?> routeMatch : routeMatches) {
            getCorsOriginConfiguration(routeMatch).ifPresent(routeConfigurations::add);
        }
        CorsOriginConfiguration selected = preferNamed(request, requestOrigin, routeConfigurations, routeMatches);
        if (selected != null || !corsConfiguration.isEnabled()) {
            return selected;
        }
        return preferNamed(request, requestOrigin, corsConfiguration.getConfigurations().values(), routeMatches);
    }

    private Optional<CorsOriginConfiguration> getAnyConfiguration(HttpRequest<?> request,
                                                                  List<UriRouteMatch<Object, Object>> routeMatches) {
        String requestOrigin = request.getOrigin().orElse(null);
        if (requestOrigin == null) {
            return Optional.empty();
        }
        List<RouteMatch<?>> requested = requestedRoutes(request, routeMatches);
        return Optional.ofNullable(selectConfiguration(request, requestOrigin, requested));
    }

    /**
     * The first configuration that allows the origin of a preflight request by name or pattern. As for other requests,
     * the global configurations apply only if no configuration of the routes allows the origin.
     */
    private @Nullable CorsOriginConfiguration getNamedConfiguration(HttpRequest<?> request,
                                                                    List<UriRouteMatch<Object, Object>> routeMatches) {
        String origin = request.getOrigin().orElse(null);
        if (origin == null) {
            return null;
        }
        List<CorsOriginConfiguration> matching = requestedRoutes(request, routeMatches).stream()
            .flatMap(routeMatch -> getCorsOriginConfiguration(routeMatch).stream())
            .filter(configuration -> matchesOrigin(configuration, origin))
            .toList();
        if (matching.isEmpty() && corsConfiguration.isEnabled()) {
            matching = corsConfiguration.getConfigurations().values().stream()
                .filter(configuration -> matchesOrigin(configuration, origin))
                .toList();
        }
        for (CorsOriginConfiguration configuration : matching) {
            if (!isAnyOrigin(configuration)) {
                return configuration;
            }
        }
        return null;
    }

    /**
     * The routes that decide a preflight request: those that serve the requested method, or all of them if none does.
     */
    private List<RouteMatch<?>> requestedRoutes(HttpRequest<?> request, List<UriRouteMatch<Object, Object>> routeMatches) {
        HttpMethod methodToMatch = methodToMatch(request);
        boolean anyRouteServesMethod = routeMatches.stream().anyMatch(routeMatch -> methodToMatch.equals(routeMatch.getHttpMethod()));
        return routeMatches.stream()
            .filter(routeMatch -> !anyRouteServesMethod || methodToMatch.equals(routeMatch.getHttpMethod()))
            .<RouteMatch<?>>map(routeMatch -> routeMatch)
            .toList();
    }

    /**
     * The {@link CrossOrigin} configuration of a route match, built once per route from the annotations of its matches.
     * A match of a route reached through a route locator may also carry the annotations of the groups of the locator
     * routes, which differ by location for the same route: such a match has annotations other than the ones the
     * cached configuration was built from, and its configuration is built from its own annotations instead.
     */
    private Optional<CorsOriginConfiguration> getCorsOriginConfiguration(RouteMatch<?> routeMatch) {
        AnnotationMetadata annotationMetadata = routeMatch.getAnnotationMetadata();
        RouteInfo<?> routeInfo = routeMatch.getRouteInfo();
        if (!isRegisteredRoute(routeInfo)) {
            return CrossOriginUtil.getCorsOriginConfiguration(annotationMetadata);
        }
        RouteCorsConfiguration cached = routeConfigurations.computeIfAbsent(routeInfo,
            ignored -> new RouteCorsConfiguration(annotationMetadata, CrossOriginUtil.getCorsOriginConfiguration(annotationMetadata)));
        if (cached.annotationMetadata() == annotationMetadata) {
            return cached.configuration();
        }
        return CrossOriginUtil.getCorsOriginConfiguration(annotationMetadata);
    }

    private boolean isRegisteredRoute(RouteInfo<?> routeInfo) {
        return registeredRoutes.get().contains(routeInfo);
    }

    private Set<RouteInfo<?>> collectRegisteredRoutes() {
        Set<RouteInfo<?>> routes = Collections.newSetFromMap(new IdentityHashMap<>());
        router.uriRoutes().forEach(routes::add);
        return routes;
    }

    private static boolean matchesOrigin(CorsOriginConfiguration config, String requestOrigin) {
        if (config.getAllowedOriginsRegex().map(regex -> config.getAllowedOriginsPattern(regex).matcher(requestOrigin).matches()).orElse(false)) {
            return true;
        }
        List<String> allowedOrigins = config.getAllowedOrigins();
        return !allowedOrigins.isEmpty() && (
            (config.getAllowedOriginsRegex().isEmpty() && isAny(allowedOrigins)) ||
                allowedOrigins.stream().anyMatch(origin -> origin.equals(requestOrigin))
        );
    }

    private static boolean isAny(List<String> values) {
        return Objects.equals(values, CorsOriginConfiguration.ANY);
    }

    private static boolean isAnyMethod(List<HttpMethod> allowedMethods) {
        return Objects.equals(allowedMethods, CorsOriginConfiguration.ANY_METHOD);
    }

    private boolean methodAllowed(CorsOriginConfiguration config,
                                  HttpMethod methodToMatch) {
        List<HttpMethod> allowedMethods = config.getAllowedMethods();
        return isAnyMethod(allowedMethods) || allowedMethods.stream().anyMatch(method -> method.equals(methodToMatch));
    }

    private HttpMethod methodToMatch(HttpRequest<?> request) {
        HttpMethod requestMethod = request.getMethod();
        return CorsUtil.isPreflightRequest(request) ? request.getHeaders().getFirst(ACCESS_CONTROL_REQUEST_METHOD, CONVERSION_CONTEXT_HTTP_METHOD).orElse(requestMethod) : requestMethod;
    }

    private boolean hasAllowedHeaders(HttpRequest<?> request, CorsOriginConfiguration config) {
        Optional<List<String>> accessControlHeaders = request.getHeaders().get(ACCESS_CONTROL_REQUEST_HEADERS, ConversionContext.LIST_OF_STRING);
        List<String> allowedHeaders = config.getAllowedHeaders();
        return isAny(allowedHeaders) || (
            accessControlHeaders.isPresent() &&
                accessControlHeaders.get().stream().allMatch(header -> allowedHeaders.stream().anyMatch(allowedHeader -> allowedHeader.equalsIgnoreCase(header.trim())))
        );
    }

    private static MutableHttpResponse<Object> forbidden() {
        return HttpResponse.status(HttpStatus.FORBIDDEN);
    }

    /**
     * The answer to a request the origin check rejects. It depends on the {@code Origin} of the request, so a cache that
     * keys on the URL alone must not serve it to other requests.
     */
    private static MutableHttpResponse<Object> crossOriginForbidden() {
        return forbidden().header(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    private void decorateResponseWithHeadersForPreflightRequest(HttpRequest<?> request,
                                                                MutableHttpResponse<?> response,
                                                                CorsOriginConfiguration config) {
        HttpHeaders headers = request.getHeaders();
        headers.getFirst(ACCESS_CONTROL_REQUEST_METHOD, CONVERSION_CONTEXT_HTTP_METHOD)
            .ifPresent(methods -> setAllowMethods(methods, response));
        headers.get(ACCESS_CONTROL_REQUEST_HEADERS, ConversionContext.LIST_OF_STRING)
            .ifPresent(val -> setAllowHeaders(val, response));
        headers.getFirst(ACCESS_CONTROL_REQUEST_PRIVATE_NETWORK, ConversionContext.BOOLEAN)
            .ifPresent(value -> setAllowPrivateNetwork(config, response));
        setMaxAge(config.getMaxAge(), response);
    }

    private void decorateResponseWithHeaders(HttpRequest<?> request,
                                             MutableHttpResponse<?> response,
                                             CorsOriginConfiguration config) {
        setOrigin(request.getOrigin().orElse(null), response);
        setVary(response);
        setExposeHeaders(config.getExposedHeaders(), response);
        setAllowCredentials(config, response);
    }

    private MutableHttpResponse<?> handlePreflightRequest(HttpRequest<?> request,
                                                          CorsOriginConfiguration corsOriginConfiguration,
                                                          List<UriRouteMatch<Object, Object>> routeMatches) {
        boolean isValid = validatePreflightRequest(request, corsOriginConfiguration, routeMatches);
        if (!isValid) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        MutableHttpResponse<?> resp = HttpResponse.status(HttpStatus.OK);
        decorateResponseWithHeadersForPreflightRequest(request, resp, corsOriginConfiguration);
        decorateResponseWithHeaders(request, resp, corsOriginConfiguration);
        return resp;
    }

    private boolean validatePreflightRequest(HttpRequest<?> request,
                                             CorsOriginConfiguration config,
                                             List<UriRouteMatch<Object, Object>> routeMatches) {
        Optional<HttpMethod> methodToMatchOptional = validateMethodToMatch(request, config);
        if (methodToMatchOptional.isEmpty()) {
            return false;
        }
        HttpMethod methodToMatch = methodToMatchOptional.get();

        if (!CorsUtil.isPreflightRequest(request)) {
            return false;
        }
        List<HttpMethod> availableHttpMethods = availableHttpMethods(request, routeMatches);
        if (availableHttpMethods.stream().noneMatch(method -> method.equals(methodToMatch))) {
            return false;
        }

        if (!hasAllowedHeaders(request, config)) {
            return false;
        }

        if (request.getHeaders().contains(ACCESS_CONTROL_REQUEST_PRIVATE_NETWORK)) {
            boolean accessControlRequestPrivateNetwork = request.getHeaders().get(ACCESS_CONTROL_REQUEST_PRIVATE_NETWORK, Boolean.class, Boolean.FALSE);
            if (accessControlRequestPrivateNetwork && !config.isAllowPrivateNetwork()) {
                return false;
            }
        }
        return true;
    }

    private List<HttpMethod> availableHttpMethods(HttpRequest<?> request,
                                                  List<UriRouteMatch<Object, Object>> routeMatches) {
        List<HttpMethod> methods = new ArrayList<>(routeMatches.size());
        for (UriRouteMatch<Object, Object> routeMatch : routeMatches) {
            methods.add(routeMatch.getHttpMethod());
        }
        if (CollectionUtils.isEmpty(methods) &&
            staticResourceResolver != null &&
            staticResourceResolver.resolveRequest(request.getUri().getRawPath(), request.getUri().getPath()).isPresent()) {
            methods.add(HttpMethod.GET);
        }
        return methods;
    }

    /**
     * The {@link CrossOrigin} configuration of a route.
     *
     * @param annotationMetadata The annotations the configuration was built from
     * @param configuration      The configuration
     */
    private record RouteCorsConfiguration(AnnotationMetadata annotationMetadata,
                                          Optional<CorsOriginConfiguration> configuration) {
    }
}
