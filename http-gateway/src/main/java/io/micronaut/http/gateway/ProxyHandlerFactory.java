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
package io.micronaut.http.gateway;

import io.micronaut.context.BeanLocator;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.discovery.exceptions.NoAvailableServiceException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.AsyncRawHttpClient;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.LoadBalancer;
import io.micronaut.http.client.LoadBalancerResolver;
import io.micronaut.http.client.RawHttpClientRegistry;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.http.client.loadbalance.LoadBalancerKey;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.util.ForwardedHeaders;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.retry.CircuitBreakerRegistry;
import io.micronaut.retry.RetryOperationsFactory;
import io.micronaut.web.router.RouteConditionContext;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Creates the {@link ProxyHandler} of a {@link GatewayRoute}, e.g. to route to it with the
 * functional routes API:
 *
 * <pre>{@code
 * @Singleton
 * class Routes implements HttpRoutes {
 *     private final ProxyHandlerFactory proxies;
 *
 *     Routes(ProxyHandlerFactory proxies) {
 *         this.proxies = proxies;
 *     }
 *
 *     public void routes(HttpRouteBuilder routes) {
 *         routes.any("/api/orders/{+path}").consumesAll().handleAsync(proxies.create(GatewayRoute.builder("orders")
 *             .uri("lb://orders")
 *             .filters(GatewayFilters.stripPrefix(2))
 *             .build()));
 *     }
 * }
 * }</pre>
 *
 * The {@link GatewayRoutes gateway routes} do both at once.
 *
 * @author Denis Stepanov
 * @since 5.4.0
 */
@Experimental
@Singleton
@Requires(beans = RawHttpClientRegistry.class)
public final class ProxyHandlerFactory {

    private final RawHttpClientRegistry clientRegistry;
    private final LoadBalancerResolver loadBalancerResolver;
    private final BeanLocator beanLocator;
    private @Nullable RouteConditionContext routeConditions;
    private final Map<UriClientKey, Integer> uriClientUsers = new HashMap<>();
    private final ForwardedHeaders forwardedHeaders;
    private final boolean xForwarded;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final RetryOperationsFactory retryOperationsFactory;
    private final Map<String, LoadBalancer> loadBalancers = new ConcurrentHashMap<>();
    @Nullable
    private Boolean corsEnabled;
    @Nullable
    private volatile List<GatewayObserver> observers;
    private final Map<String, Optional<ServiceHttpClientConfiguration>> serviceConfigurations = new ConcurrentHashMap<>();
    @Nullable
    private final String contextPath;

    /**
     * @return The observers of the exchanges, looked up on first use
     */
    List<GatewayObserver> observers() {
        List<GatewayObserver> o = observers;
        if (o == null) {
            o = List.copyOf(beanLocator.getBeansOfType(GatewayObserver.class));
            observers = o;
        }
        return o;
    }

    ProxyHandlerFactory(RawHttpClientRegistry clientRegistry,
                        LoadBalancerResolver loadBalancerResolver,
                        BeanLocator beanLocator,
                        GatewayConfiguration configuration,
                        CircuitBreakerRegistry circuitBreakerRegistry,
                        RetryOperationsFactory retryOperationsFactory,
                        @Nullable @Property(name = "micronaut.server.context-path") String contextPath) {
        this.clientRegistry = clientRegistry;
        this.loadBalancerResolver = loadBalancerResolver;
        this.beanLocator = beanLocator;
        this.forwardedHeaders = configuration.getForwarded().toForwardedHeaders();
        this.xForwarded = configuration.getForwarded().isXForwardedHeaders();
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.retryOperationsFactory = retryOperationsFactory;
        this.contextPath = contextPath;
    }

    /**
     * @return The context path of the server, which the routes are declared under, or
     * {@code null} if it has none
     */
    @Nullable String contextPath() {
        return contextPath;
    }

    /**
     * @param route The route
     * @return The handler that relays the requests of the route to its upstream
     */
    public ProxyHandler create(GatewayRoute route) {
        Objects.requireNonNull(route, "route");
        String client = route.getClient();
        if (client != null && beanLocator.findBean(ServiceHttpClientConfiguration.class, Qualifiers.byName(client)).isEmpty()) {
            // at startup or at the refresh, not at the first request
            throw new io.micronaut.context.exceptions.ConfigurationException("The gateway route " + route.getId()
                + " uses the client " + client + ", which has no configuration under micronaut.http.services." + client);
        }
        return new DefaultProxyHandler(route, this);
    }

    /**
     * @param uri The URI of the upstream, see {@link GatewayRoute}
     * @return A handler that relays every request to the upstream, as a route whose id is the
     * URI without its user info
     */
    public ProxyHandler to(String uri) {
        URI target = URI.create(Objects.requireNonNull(uri, "uri").strip());
        // the id is in the errors, the logs and the observations: never the credentials of the URI
        return create(GatewayRoute.builder(RelayHeaders.withoutUserInfo(target)).uri(target).build());
    }

    /**
     * @return Whether the CORS filter of the server is enabled: it answers the preflight
     * requests of the origins it allows, so that a preflight that reaches a gateway route is of
     * an origin it does not allow
     */
    boolean isCorsEnabled() {
        Boolean enabled = corsEnabled;
        if (enabled == null) {
            enabled = beanLocator.findBean(HttpServerConfiguration.class).map(c -> c.getCors().isEnabled()).orElse(false);
            corsEnabled = enabled;
        }
        return enabled;
    }

    ForwardedHeaders forwardedHeaders() {
        return forwardedHeaders;
    }

    /**
     * @return What the server resolves for the conditions of the routes, e.g. the host and the
     * client address, looked up on first use
     */
    RouteConditionContext routeConditions() {
        RouteConditionContext c = routeConditions;
        if (c == null) {
            c = beanLocator.findBean(RouteConditionContext.class).orElseGet(RouteConditionContext::fallback);
            routeConditions = c;
        }
        return c;
    }

    boolean isXForwarded() {
        return xForwarded;
    }

    CircuitBreakerRegistry circuitBreakerRegistry() {
        return circuitBreakerRegistry;
    }

    RetryOperationsFactory retryOperationsFactory() {
        return retryOperationsFactory;
    }

    /**
     * @param route A load balanced route
     * @return The load balancer of its service: the one the client of the service reports the
     * outcomes of its exchanges to
     */
    LoadBalancer loadBalancer(GatewayRoute route) {
        String serviceId = route.getServiceId();
        return loadBalancers.computeIfAbsent(serviceId, id -> loadBalancerResolver.resolve(id)
            .orElseThrow(() -> new NoAvailableServiceException(id)));
    }

    /**
     * The discriminator a load balanced route selects the instance of a request with, as the
     * client of the service does: the request, whose load balancer key is read from the key
     * header of the service, if it configures one, see
     * {@link ServiceHttpClientConfiguration#getLoadBalancerKeyHeader()}.
     *
     * @param route   A load balanced route
     * @param request The inbound request
     * @return The discriminator
     */
    Object loadBalancerDiscriminator(GatewayRoute route, HttpRequest<?> request) {
        Optional<ServiceHttpClientConfiguration> configuration = serviceConfigurations.computeIfAbsent(route.getServiceId(),
            id -> beanLocator.findBean(ServiceHttpClientConfiguration.class, Qualifiers.byName(id)));
        return configuration.<Object>map(c -> LoadBalancerKey.discriminator(request, c)).orElse(request);
    }

    /**
     * Use a load balancer for a service id instead of the one the {@link LoadBalancerResolver}
     * resolves, e.g. in a test.
     *
     * @param serviceId    The service id
     * @param loadBalancer The load balancer
     */
    void loadBalancer(String serviceId, LoadBalancer loadBalancer) {
        loadBalancers.put(serviceId, loadBalancer);
    }

    /**
     * @param route A route
     * @return The HTTP version of the route, or of the client configuration of its service, or
     * of the default client configuration
     */
    HttpVersionSelection httpVersion(GatewayRoute route) {
        HttpVersionSelection version = route.getHttpVersion();
        if (version != null) {
            return version;
        }
        String named = route.isLoadBalanced() ? route.getServiceId() : route.getClient();
        HttpClientConfiguration configuration = named != null
            ? beanLocator.findBean(HttpClientConfiguration.class, Qualifiers.byName(named))
                .orElseGet(() -> beanLocator.getBean(DefaultHttpClientConfiguration.class))
            : beanLocator.getBean(DefaultHttpClientConfiguration.class);
        return HttpVersionSelection.forClientConfiguration(configuration);
    }

    /**
     * @param route   A route
     * @param version The HTTP version
     * @return The raw client of the upstream of the route: of its service, with the client
     * configuration of the service, or of its URI
     */
    AsyncRawHttpClient rawClient(GatewayRoute route, HttpVersionSelection version) {
        String clientId = clientId(route);
        if (isSharedClient(route)) {
            return clientRegistry.getAsyncRawClient(version, clientId, null);
        }
        // the client of a URI is the gateway's: counted, so that it is closed with its last user.
        // The count and the lookup are one step, like the release and the disposal, so that a
        // new user never gets a client that is being closed
        synchronized (uriClientUsers) {
            // counted once the lookup succeeded: a failed lookup has no user to release it
            AsyncRawHttpClient client = clientRegistry.getAsyncRawClient(version, clientId, null);
            uriClientUsers.merge(new UriClientKey(version, clientId), 1, Integer::sum);
            return client;
        }
    }

    /**
     * Count one more user of the client of the URI of a route, e.g. an exchange in flight that
     * outlives the handler of its route: see {@link #releaseRawClient}.
     *
     * @param route   The route
     * @param version The HTTP version
     */
    void retainRawClient(GatewayRoute route, HttpVersionSelection version) {
        if (isSharedClient(route)) {
            return;
        }
        synchronized (uriClientUsers) {
            uriClientUsers.merge(new UriClientKey(version, clientId(route)), 1, Integer::sum);
        }
    }

    /**
     * Give back the client of the URI of a route that {@link #rawClient} gave: the client of a URI
     * no route uses any more is closed. The client of a service is the one of the service, kept.
     *
     * @param route   The route
     * @param version The HTTP version
     */
    void releaseRawClient(GatewayRoute route, HttpVersionSelection version) {
        if (isSharedClient(route)) {
            return;
        }
        String clientId = clientId(route);
        UriClientKey key = new UriClientKey(version, clientId);
        synchronized (uriClientUsers) {
            Integer users = uriClientUsers.get(key);
            if (users != null && users <= 1) {
                uriClientUsers.remove(key);
                // in the same step as the count: no user can get the client meanwhile
                clientRegistry.disposeRawClient(version, clientId, null);
            } else if (users != null) {
                uriClientUsers.put(key, users - 1);
            }
        }
    }

    /**
     * @param route A route
     * @return Whether the route uses a client of a service configuration, which the registry
     * keeps, rather than a client of its URI, which the gateway counts and closes
     */
    private static boolean isSharedClient(GatewayRoute route) {
        return route.isLoadBalanced() || route.getClient() != null;
    }

    private static String clientId(GatewayRoute route) {
        String clientId;
        if (route.isLoadBalanced()) {
            clientId = route.getServiceId();
        } else if (route.getClient() != null) {
            // the client of the configuration; the requests carry the absolute URI of the route
            clientId = route.getClient();
        } else {
            URI uri = route.getUri();
            String path = uri.getRawPath();
            if (path != null && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            // a WebSocket is an upgrade of HTTP
            scheme = switch (scheme) {
                case "ws" -> "http";
                case "wss" -> "https";
                default -> scheme;
            };
            clientId = scheme + "://" + uri.getRawAuthority() + (path == null ? "" : path);
        }
        return clientId;
    }

    /**
     * The client of a URI.
     *
     * @param version  The HTTP version
     * @param clientId The client id, the URI
     */
    private record UriClientKey(HttpVersionSelection version, String clientId) {
    }
}
