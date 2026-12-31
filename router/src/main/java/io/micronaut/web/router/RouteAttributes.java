/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.web.router;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.RouteMetadataHolder;

import java.util.Optional;

/**
 * Accessors for various route- and server-related attributes.
 *
 * @author Jonas Konrad
 * @since 4.8.0
 */
@SuppressWarnings("removal")
public final class RouteAttributes {
    /**
     * Request attribute holding whether the listener that received the request exposes the default
     * routes. Read through {@link #getListenerExposesDefaultRoutes}.
     */
    @Internal
    public static final String LISTENER_EXPOSES_DEFAULT_ROUTES = "micronaut.router.listener-exposes-default-routes";
    /**
     * Request attribute holding the port of the listener that received the request. Read through
     * {@link #getListenerPort}.
     */
    @Internal
    public static final String LISTENER_PORT = "micronaut.router.listener-port";
    /**
     * Request attribute holding the port of the routes that the listener that received the request
     * was opened for, when that is a random port ({@code -1} or {@code 0}). Read through
     * {@link #getListenerRandomPort}.
     */
    @Internal
    public static final String LISTENER_RANDOM_PORT = "micronaut.router.listener-random-port";

    private RouteAttributes() {
    }

    /**
     * Whether the server listener that received the request exposes the default routes, i.e. the
     * routes that do not declare a port, static resources and WebSocket endpoints.
     *
     * @param request The request
     * @return The setting of the listener, if the server tells it
     * @since 5.2.21
     */
    @Internal
    public static Optional<Boolean> getListenerExposesDefaultRoutes(HttpRequest<?> request) {
        return request.getAttribute(LISTENER_EXPOSES_DEFAULT_ROUTES, Boolean.class);
    }

    /**
     * Set whether the server listener that received the request exposes the default routes.
     *
     * @param request The request
     * @param exposes The setting of the listener
     * @since 5.2.21
     */
    @Internal
    public static void setListenerExposesDefaultRoutes(HttpRequest<?> request, boolean exposes) {
        request.setAttribute(LISTENER_EXPOSES_DEFAULT_ROUTES, exposes);
    }

    /**
     * The port of the server listener that received the request, which the routes with an
     * explicit port match.
     *
     * @param request The request
     * @return The port of the listener, {@code -1} for a listener without a port (e.g. a UNIX
     * domain socket), if the server tells it
     * @since 5.2.21
     */
    @Internal
    public static Optional<Integer> getListenerPort(HttpRequest<?> request) {
        return request.getAttribute(LISTENER_PORT, Integer.class);
    }

    /**
     * Set the port of the server listener that received the request.
     *
     * @param request The request
     * @param port    The port of the listener, {@code -1} for a listener without a port
     * @since 5.2.21
     */
    @Internal
    public static void setListenerPort(HttpRequest<?> request, int port) {
        request.setAttribute(LISTENER_PORT, port);
    }

    /**
     * The random port, {@code -1} or {@code 0}, of the routes that the server listener that
     * received the request was opened for. Those routes match this value, as {@link #getListenerPort}
     * is the port the listener was bound to.
     *
     * @param request The request
     * @return The port as the routes declare it, empty if the listener was not opened for the
     * routes of a random port
     * @since 5.3.4
     */
    @Internal
    public static Optional<Integer> getListenerRandomPort(HttpRequest<?> request) {
        return request.getAttribute(LISTENER_RANDOM_PORT, Integer.class);
    }

    /**
     * Get the route match.
     *
     * @param request The request
     * @return The route match, if present
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Optional<RouteMatch<?>> getRouteMatch(HttpRequest<?> request) {
        if (request instanceof RouteMetadataHolder holder) {
            return routeMatch(holder);
        }
        return (Optional) request.getAttribute(HttpAttributes.ROUTE_MATCH, RouteMatch.class);
    }

    /**
     * Set the route match.
     *
     * @param request    The request
     * @param routeMatch The route match
     */
    public static void setRouteMatch(HttpRequest<?> request, RouteMatch<?> routeMatch) {
        if (request instanceof RouteMetadataHolder holder) {
            holder.setRouteMatchMetadata(routeMatch);
        } else {
            request.setAttribute(HttpAttributes.ROUTE_MATCH, routeMatch);
        }
    }

    /**
     * Get the route match.
     *
     * @param response The response
     * @return The route match, if present
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Optional<RouteMatch<?>> getRouteMatch(HttpResponse<?> response) {
        if (response instanceof RouteMetadataHolder holder) {
            return routeMatch(holder);
        }
        return (Optional) response.getAttribute(HttpAttributes.ROUTE_MATCH, RouteMatch.class);
    }

    /**
     * Set the route match.
     *
     * @param response   The response
     * @param routeMatch The route match
     */
    public static void setRouteMatch(HttpResponse<?> response, RouteMatch<?> routeMatch) {
        if (response instanceof RouteMetadataHolder holder) {
            holder.setRouteMatchMetadata(routeMatch);
        } else {
            response.setAttribute(HttpAttributes.ROUTE_MATCH, routeMatch);
        }
    }

    /**
     * Get the route info.
     *
     * @param request The request
     * @return The route info, if present
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Optional<RouteInfo<?>> getRouteInfo(HttpRequest<?> request) {
        if (request instanceof RouteMetadataHolder holder) {
            return routeInfo(holder);
        }
        return (Optional) request.getAttribute(HttpAttributes.ROUTE_INFO, RouteInfo.class);
    }

    /**
     * Set the route info.
     *
     * @param request   The request
     * @param routeInfo The route info
     */
    public static void setRouteInfo(HttpRequest<?> request, RouteInfo<?> routeInfo) {
        if (request instanceof RouteMetadataHolder holder) {
            holder.setRouteInfoMetadata(routeInfo);
        } else {
            request.setAttribute(HttpAttributes.ROUTE_INFO, routeInfo);
        }
    }

    /**
     * Get the route info.
     *
     * @param response The response
     * @return The route info, if present
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Optional<RouteInfo<?>> getRouteInfo(HttpResponse<?> response) {
        if (response instanceof RouteMetadataHolder holder) {
            return routeInfo(holder);
        }
        // don't convert to RouteInfo to avoid type pollution
        return (Optional) response.getAttribute(HttpAttributes.ROUTE_INFO);
    }

    /**
     * Set the route info.
     *
     * @param response  The response
     * @param routeInfo The route info
     */
    public static void setRouteInfo(HttpResponse<?> response, RouteInfo<?> routeInfo) {
        if (response instanceof RouteMetadataHolder holder) {
            holder.setRouteInfoMetadata(routeInfo);
        } else {
            response.setAttribute(HttpAttributes.ROUTE_INFO, routeInfo);
        }
    }

    private static Optional<RouteMatch<?>> routeMatch(RouteMetadataHolder holder) {
        return holder.getRouteMatchMetadata() instanceof RouteMatch<?> routeMatch ? Optional.of(routeMatch) : Optional.empty();
    }

    private static Optional<RouteInfo<?>> routeInfo(RouteMetadataHolder holder) {
        return holder.getRouteInfoMetadata() instanceof RouteInfo<?> routeInfo ? Optional.of(routeInfo) : Optional.empty();
    }

    /**
     * Get the exception that triggered this response.
     *
     * @param response The response
     * @return The exception, if present
     */
    public static Optional<Throwable> getException(HttpResponse<?> response) {
        return response.getAttribute(HttpAttributes.EXCEPTION, Throwable.class);
    }

    /**
     * Set the exception that triggered this response.
     *
     * @param response  The response
     * @param throwable The exception
     */
    public static void setException(HttpResponse<?> response, Throwable throwable) {
        response.setAttribute(HttpAttributes.EXCEPTION, throwable);
    }

    /**
     * Get the body that was discarded because this is a response to a HEAD request.
     *
     * @param response The response
     * @return The discarded body, if present
     */
    public static Optional<Object> getHeadBody(HttpResponse<?> response) {
        return response.getAttribute(HttpAttributes.HEAD_BODY);
    }

    /**
     * Set the body that was discarded because this is a response to a HEAD request.
     *
     * @param response The response
     * @param body     The body
     */
    public static void setHeadBody(HttpResponse<?> response, Object body) {
        response.setAttribute(HttpAttributes.HEAD_BODY, body);
    }

    /**
     * Whether the request was received on the port of a route. A route with a random port
     * ({@code -1} or {@code 0}) is only served by the listener the server opened for it, not by
     * another listener without a known port, such as a UNIX domain socket.
     *
     * @param request   The request
     * @param routePort The port of the route
     * @return Whether the route is exposed on the listener that received the request
     */
    static boolean isReceivedOnPort(HttpRequest<?> request, int routePort) {
        if (routePort == -1 || routePort == 0) {
            // getAttribute(name) without a type: the typed lookup allocates a conversion context
            return request.getAttribute(LISTENER_RANDOM_PORT).orElse(null) instanceof Integer port && port == routePort;
        }
        return getServerPort(request) == routePort;
    }

    /**
     * The port of the listener that received the request, as the server tells it, else the port
     * of the address the request was received on, or {@code -1} when the address has no
     * port, e.g. a UNIX domain socket or a QUIC stream, whose address is not an
     * {@link java.net.InetSocketAddress}.
     *
     * @param request The request
     * @return The port, or {@code -1}
     */
    static int getServerPort(HttpRequest<?> request) {
        // getAttribute(name) without a type: the typed lookup allocates a conversion context
        if (request.getAttribute(LISTENER_PORT).orElse(null) instanceof Integer port) {
            return port;
        }
        try {
            return request.getServerAddress().getPort();
        } catch (ClassCastException e) {
            return -1;
        }
    }
}
