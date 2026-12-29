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
package io.micronaut.web.router;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.filter.GenericHttpFilter;
import io.micronaut.web.router.exceptions.DuplicateRouteException;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * <p>Core Router interface that allows discovery of a route given an HTTP method and URI.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings("MethodName")
public interface Router {

    /**
     * Find any {@link RouteMatch} regardless of HTTP method.
     *
     * @param uri     The URI
     * @param context The optional {@link HttpRequest} context information to apply {@link io.micronaut.web.router.filter.RouteMatchFilter}.
     * @param <T>     The target type
     * @param <R>     The return type
     * @return A stream of route matches
     */
    <T, R> Stream<UriRouteMatch<T, R>> findAny(CharSequence uri, @Nullable HttpRequest<?> context);

    /**
     * Find any {@link RouteMatch} regardless of HTTP method.
     *
     * @param request The request
     * @param <T>     The target type
     * @param <R>     The return type
     * @return A stream of route matches
     * @since 4.0.0
     */
    <T, R> List<UriRouteMatch<T, R>> findAny(HttpRequest<?> request);

    /**
     * Find any {@link RouteMatch} regardless of HTTP method, among the candidates a filter
     * accepts: the filter applies before a route selector selects among the matches of a method,
     * so that a route that the filter rejects, e.g. a route of another version, does not hide a
     * route that it accepts. A {@link io.micronaut.web.router.filter.FilteredRouter} passes its
     * {@link io.micronaut.web.router.filter.RouteMatchFilter} here, so that the routes of a
     * located target are filtered first too.
     *
     * @param request The request
     * @param filter  The filter of the candidate matches
     * @param <T>     The target type
     * @param <R>     The return type
     * @return The matches that the filter accepts
     * @since 5.3.0
     */
    default <T, R> List<UriRouteMatch<T, R>> findAny(HttpRequest<?> request, Predicate<UriRouteMatch<T, R>> filter) {
        return this.<T, R>findAny(request).stream().filter(filter).toList();
    }

    /**
     * @return The exposed ports.
     */
    Set<Integer> getExposedPorts();

    /**
     * Sets the ports the application will listen to by default.
     *
     * @param ports The default ports
     */
    void applyDefaultPorts(List<Integer> ports);

    /**
     * Whether routes that do not declare a port, static resources and WebSocket endpoints are
     * served for the given request, according to the ports set by {@link #applyDefaultPorts(List)}.
     *
     * @param request The request
     * @return true if the default routes are exposed on the port the request arrived on
     * @since 5.2.21
     */
    default boolean exposesDefaultRoutes(HttpRequest<?> request) {
        return true;
    }

    /**
     * Finds all possible routes for the given HTTP method and URI.
     *
     * @param httpMethod The HTTP method
     * @param uri        The URI route match
     * @param context    The optional {@link HttpRequest} context information to apply {@link io.micronaut.web.router.filter.RouteMatchFilter}.
     * @param <T>        The target type
     * @param <R>        The type
     * @return A {@link Stream} of possible {@link Route} instances.
     */
    <T, R> Stream<UriRouteMatch<T, R>> find(HttpMethod httpMethod, CharSequence uri, @Nullable HttpRequest<?> context);

    /**
     * Finds all possible routes for the given HTTP method and URI.
     *
     * @param httpMethod The HTTP method
     * @param uri        The URI
     * @param context    The optional {@link HttpRequest} context
     * @param <T>        The target type
     * @param <R>        The URI route match
     * @return A {@link Stream} of possible {@link Route} instances.
     */
    default <T, R> Stream<UriRouteMatch<T, R>> find(HttpMethod httpMethod, URI uri, @Nullable HttpRequest<?> context) {
        return find(httpMethod, uri.toString(), context);
    }

    /**
     * Finds all possible routes for the given HTTP request.
     *
     * @param request The HTTP request
     * @param <T>     The target type
     * @param <R>     The URI route match
     * @return A {@link Stream} of possible {@link Route} instances.
     */
    default <T, R> Stream<UriRouteMatch<T, R>> find(HttpRequest<?> request) {
        return find(request, request.getPath());
    }

    /**
     * Find method, that should be used for non-standard http methods. For standards, it should act
     * the same as {@link #find(HttpMethod, CharSequence, HttpRequest)}
     * @param request The request, that can have overridden {@link HttpRequest#getMethodName()}
     * @param uri     The URI route match.
     * @param <T>     The target type.
     * @param <R>     The type of what
     * @return A {@link Stream} of possible {@link Route} instances.
     */
    default <T, R> Stream<UriRouteMatch<T, R>> find(HttpRequest<?> request, CharSequence uri) {
        return find(HttpMethod.valueOf(request.getMethodName()), uri, request);
    }

    /**
     * Finds the closest match for the given request.
     *
     * @param request The request
     * @param <T>     The target type
     * @param <R>     The type
     * @return A {@link List} of possible {@link Route} instances.
     * @since 1.2.1
     */
    <T, R> List<UriRouteMatch<T, R>> findAllClosest(HttpRequest<?> request);

    /**
     * Finds the closest matches for the given request among the routes the given filter accepts.
     * The filter applies to every candidate before the ambiguity between them is resolved, so a
     * more specific route that the filter rejects, e.g. a route of another version, does not hide
     * a less specific route that it accepts. A {@link io.micronaut.web.router.filter.FilteredRouter}
     * passes its {@link io.micronaut.web.router.filter.RouteMatchFilter} here, so that the routes
     * of a located target are filtered before their ambiguity is resolved too.
     *
     * @param request The request
     * @param filter  The filter of the candidate matches
     * @param <T>     The target type
     * @param <R>     The type
     * @return The closest matches that the filter accepts
     * @since 5.3.0
     */
    default <T, R> List<UriRouteMatch<T, R>> findAllClosest(HttpRequest<?> request, Predicate<UriRouteMatch<T, R>> filter) {
        List<UriRouteMatch<T, R>> matches = this.<T, R>find(request).filter(filter).collect(Collectors.toList());
        if (matches.size() < 2) {
            return matches;
        }
        return DefaultRouter.resolveAmbiguity(request, matches);
    }

    /**
     * Finds the closest match for the given request or null if none is found.
     *
     * @param request The request
     * @param <T>     The target type
     * @param <R>     The type
     * @return A match or null, throws {@link DuplicateRouteException} on multiple routes.
     * @since 4.0.0
     */
    @Nullable
    default <T, R> UriRouteMatch<T, R> findClosest(HttpRequest<?> request) throws DuplicateRouteException {
        List<UriRouteMatch<T, R>> uriRoutes = findAllClosest(request);
        if (uriRoutes.size() > 1) {
            uriRoutes = AnyMethodRoutes.preferSpecificMethod(uriRoutes);
        }
        if (uriRoutes.size() > 1) {
            uriRoutes = ImplicitHeadRoutes.preferExplicit(uriRoutes);
        }
        if (uriRoutes.size() > 1) {
            uriRoutes = RouteOrders.preferLowest(uriRoutes);
        }
        if (uriRoutes.size() > 1) {
            throw new DuplicateRouteException(request.getPath(), (List) uriRoutes);
        } else if (uriRoutes.size() == 1) {
            return uriRoutes.get(0);
        }
        return null;
    }

    /**
     * Whether a route of the router has conditions on the body, see
     * {@link UriRouteInfo#getBodyConditions()}: then the route of a request may depend on its
     * body, see {@link #resolve(HttpRequest)}.
     *
     * @return Whether a route has conditions on the body
     * @since 5.3.0
     */
    @Internal
    default boolean hasBodyConditions() {
        return false;
    }

    /**
     * Resolves the route of the given request, like {@link #findClosest(HttpRequest)}, or the
     * matches that depend on its body: when the closest routes of the request without its body
     * have {@link UriRouteInfo#getBodyConditions() body conditions}, the resolution is
     * {@link RouteResolution.Pending pending} with the ranked matches of the request. The server
     * reads the body and chooses the match, see {@link PendingRouteMatch}.
     *
     * @param request The request
     * @param <T>     The target type
     * @param <R>     The type
     * @return The resolution: the closest match, none, or the matches that depend on the body
     * @throws DuplicateRouteException if several routes match equally closely
     * @since 5.3.0
     */
    @Internal
    default <T, R> RouteResolution<T, R> resolve(HttpRequest<?> request) throws DuplicateRouteException {
        return resolve(request, null);
    }

    /**
     * Resolves the route of the given request among the candidates a filter accepts, see
     * {@link #resolve(HttpRequest)} and {@link #findAllClosest(HttpRequest, Predicate)}. A
     * {@link io.micronaut.web.router.filter.FilteredRouter} passes its
     * {@link io.micronaut.web.router.filter.RouteMatchFilter} here.
     *
     * <p>The default implementation finds the routes with {@link #find(HttpRequest, CharSequence)},
     * resolves a chosen route with a dynamic target, e.g. of a route locator, and otherwise
     * resolves the routes with {@link #findAllClosest(HttpRequest, Predicate)}.</p>
     *
     * @param request The request
     * @param filter  The filter of the candidate matches, or {@code null}
     * @param <T>     The target type
     * @param <R>     The type
     * @return The resolution: the closest match, none, or the matches that depend on the body
     * @throws DuplicateRouteException if several routes match equally closely
     * @since 5.3.0
     */
    @Internal
    default <T, R> RouteResolution<T, R> resolve(HttpRequest<?> request,
                                                 @Nullable Predicate<UriRouteMatch<T, R>> filter) throws DuplicateRouteException {
        String path = request.getPath();
        if (!hasBodyConditions()) {
            return RouteResolution.of(filter == null ? findClosest(request) : UriRouteSet.closest(path, findAllClosest(request, filter)));
        }
        // a route with a dynamic target is no candidate itself: the filter applies to the routes of its target
        Stream<UriRouteMatch<T, R>> found = this.<T, R>find(request, path);
        List<UriRouteMatch<T, R>> matches = (filter == null ? found
            : found.filter(match -> DynamicRouteTarget.of(match.getRouteInfo()) != null || filter.test(match))).toList();
        if (PendingRouteMatch.anyHasBodyConditions(matches)) {
            return UriRouteSet.pendingOrClosest(path, request, matches, (chosenRequest, chosen) -> {
                DynamicRouteTarget target = DynamicRouteTarget.of(chosen.getRouteInfo());
                return target == null ? new RouteResolution.Matched<>(chosen) : target.resolve(chosenRequest, chosen, filter);
            });
        }
        // the targets of the dynamic routes resolve their routes, which may depend on the body
        List<UriRouteMatch<T, R>> resolved = filter == null ? findAllClosest(request) : findAllClosest(request, filter);
        if (!PendingRouteMatch.anyHasBodyConditions(resolved)) {
            return RouteResolution.of(UriRouteSet.closest(path, resolved));
        }
        // the body decides: all the candidates, with the less specific routes it falls through to
        return UriRouteSet.pendingOrClosest(path, request, UriRouteSet.resolveAll(request, matches, filter), null);
    }

    /**
     * Returns all UriRoutes.
     *
     * @return A {@link Stream} of all registered {@link UriRoute} instances.
     */
    Stream<UriRouteInfo<?, ?>> uriRoutes();

    /**
     * Finds the first possible route for the given HTTP method and URI.
     *
     * @param httpMethod The HTTP method
     * @param uri        The URI
     * @param <T>        The target type
     * @param <R>        The URI route match
     * @return The route match
     */
    <T, R> Optional<UriRouteMatch<T, R>> route(HttpMethod httpMethod, CharSequence uri);

    /**
     * Found a {@link RouteMatch} for the given {@link io.micronaut.http.HttpStatus} code.
     *
     * @param status The HTTP status
     * @param <R>    The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> route(HttpStatus status);

    /**
     * Found a {@link RouteMatch} for the given {@link io.micronaut.http.HttpStatus} code.
     *
     * @param originatingClass The class the error originates from
     * @param status           The HTTP status
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> route(Class<?> originatingClass, HttpStatus status);

    /**
     * Match a route to an error.
     *
     * @param error The error
     * @param <R>   The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> route(Throwable error);

    /**
     * Match a route to an error.
     *
     * @param originatingClass The class the error originates from
     * @param error            The error
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> route(Class<?> originatingClass, Throwable error);

    /**
     * Match a route to an error.
     *
     * @param originatingClass The class the error originates from
     * @param error            The error
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> findErrorRoute(
        Class<?> originatingClass,
        Throwable error,
        HttpRequest<?> request);

    /**
     * Match a route to an error.
     *
     * @param error            The error
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> findErrorRoute(
        Throwable error,
        HttpRequest<?> request);

    /**
     * Found a {@link RouteMatch} for the given {@link io.micronaut.http.HttpStatus} code.
     *
     * @param originatingClass The class the error originates from
     * @param status           The HTTP status
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> findStatusRoute(
        Class<?> originatingClass,
        HttpStatus status,
        HttpRequest<?> request);

    /**
     * Found a {@link RouteMatch} for the given status code.
     *
     * @param originatingClass The class the error originates from
     * @param statusCode       The HTTP status
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    default <R> Optional<RouteMatch<R>> findStatusRoute(
        Class<?> originatingClass,
        int statusCode,
        HttpRequest<?> request) {
        HttpStatus status;
        try {
            status = HttpStatus.valueOf(statusCode);
        } catch (IllegalArgumentException iae) {
            // custom status code
            return Optional.empty();
        }
        return findStatusRoute(originatingClass, status, request);
    }

    /**
     * Found a {@link RouteMatch} for the given {@link io.micronaut.http.HttpStatus} code.
     *
     * @param status           The HTTP status
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    <R> Optional<RouteMatch<R>> findStatusRoute(
        HttpStatus status,
        HttpRequest<?> request);

    /**
     * Found a {@link RouteMatch} for the given status code.
     *
     * @param statusCode       The HTTP status code
     * @param request          The request
     * @param <R>              The matched route
     * @return The {@link RouteMatch}
     */
    default <R> Optional<RouteMatch<R>> findStatusRoute(
            int statusCode,
            HttpRequest<?> request) {
        HttpStatus status;
        try {
            status = HttpStatus.valueOf(statusCode);
        } catch (IllegalArgumentException iae) {
            // custom status code
            return Optional.empty();
        }
        return findStatusRoute(status, request);
    }

    /**
     * Find filters for the request.
     *
     * @param request The request
     * @return filters
     */
    List<GenericHttpFilter> findFilters(HttpRequest<?> request);

    /**
     * Find filters for the request and a route match.
     *
     * @param request    The request
     * @param routeMatch The route match
     * @return filters
     * @since 4.6
     */
    default List<GenericHttpFilter> findFilters(HttpRequest<?> request, @Nullable RouteMatch<?> routeMatch) {
        return findFilters(request);
    }

    /**
     * Find pre-matching filters for the request.
     *
     * @param request The request
     * @return filters
     * @since 4.6
     */
    default List<GenericHttpFilter> findPreMatchingFilters(HttpRequest<?> request) {
        return List.of();
    }

    /**
     * Whether a filter that matches the path of the request declares, with
     * {@link io.micronaut.http.annotation.HandlesMethods}, that it answers the given method without a route.
     *
     * @param request The request, whose own method is not considered
     * @param method  The method
     * @return Whether a filter handles the method
     * @since 5.4.0
     */
    default boolean isHandledByFilter(HttpRequest<?> request, HttpMethod method) {
        return false;
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#GET} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> GET(CharSequence uri) {
        return route(HttpMethod.GET, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#POST} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> POST(CharSequence uri) {
        return route(HttpMethod.POST, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#PUT} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The URI route match
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> PUT(CharSequence uri) {
        return route(HttpMethod.PUT, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#PATCH} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> PATCH(CharSequence uri) {
        return route(HttpMethod.PATCH, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#QUERY} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     * @since 5.2.0
     */
    default <T, R> Optional<UriRouteMatch<T, R>> QUERY(CharSequence uri) {
        return route(HttpMethod.QUERY, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#DELETE} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> DELETE(CharSequence uri) {
        return route(HttpMethod.DELETE, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#OPTIONS} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> OPTIONS(CharSequence uri) {
        return route(HttpMethod.OPTIONS, uri);
    }

    /**
     * Find the first {@link RouteMatch} route for an {@link HttpMethod#HEAD} method and the given URI.
     *
     * @param uri The URI
     * @param <T> The target type
     * @param <R> The return type
     * @return An {@link Optional} of {@link RouteMatch}
     */
    default <T, R> Optional<UriRouteMatch<T, R>> HEAD(CharSequence uri) {
        return route(HttpMethod.HEAD, uri);
    }

}
