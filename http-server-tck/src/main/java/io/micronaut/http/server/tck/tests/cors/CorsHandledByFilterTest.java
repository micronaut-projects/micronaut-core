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
package io.micronaut.http.server.tck.tests.cors;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.HandlesMethods;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.server.annotation.PreMatching;
import io.micronaut.http.server.cors.CrossOrigin;
import io.micronaut.http.tck.AssertionUtils;
import io.micronaut.http.tck.HttpResponseAssertion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.io.IOException;
import java.util.Map;

import static io.micronaut.http.tck.TestScenario.asserts;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
public class CorsHandledByFilterTest {
    private static final String SPEC_NAME = "CorsHandledByFilterTest";
    private static final String ORIGIN = "https://some.domain.com";
    private static final Map<String, Object> CONFIG = Map.of(
        "micronaut.server.cors.enabled", StringUtils.TRUE,
        "micronaut.server.cors.configurations.default.allowed-origins", ORIGIN,
        "micronaut.server.cors.configurations.default.allowed-methods", "GET,HEAD,POST,DELETE",
        // so that only the CORS configuration decides, and not the protection of a server on localhost
        "micronaut.server.cors.localhost-pass-through", StringUtils.TRUE);

    @ParameterizedTest
    @ValueSource(strings = {"/legacy/x", "/method/x", "/on-method/x", "/pre-matching/x", "/mixed", "/response/handled", "/both/handled"})
    void preflightOfADeclaredMethodIsAnswered(String path) throws IOException {
        asserts(SPEC_NAME, CONFIG, preflight(path, "POST", ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpStatus.OK, null, Map.of(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ORIGIN,
                HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "POST")));
    }

    /**
     * A filter for {@code GET} runs for a {@code HEAD} request without a route too.
     */
    @Test
    void preflightOfADeclaredHeadIsAnsweredForAFilterOfGet() throws IOException {
        asserts(SPEC_NAME, CONFIG, preflight("/restricted/x", "HEAD", ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpStatus.OK, null, Map.of(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ORIGIN,
                HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "HEAD")));
    }

    @ParameterizedTest
    @CsvSource({
        // allowed by the CORS configuration, not declared by the filter
        "/legacy/x,DELETE",
        "/method/x,DELETE",
        "/on-method/x,DELETE",
        // declared, not allowed by the CORS configuration
        "/method/x,PUT",
        // declared, but the filter does not run for it
        "/restricted/x,DELETE",
        // the filter does not declare anything
        "/undeclared/x,POST",
        // only a response filter of the class or method that declares it matches the path
        "/response/x,POST",
        "/both/x,POST",
        // no filter matches the path
        "/other,POST"
    })
    void preflightOfAnotherMethodIsRefused(String path, String method) throws IOException {
        assertStatus(CONFIG, preflight(path, method, ORIGIN), HttpStatus.FORBIDDEN);
    }

    @Test
    void preflightOfAnotherOriginIsNotGranted() throws IOException {
        asserts(SPEC_NAME, CONFIG, preflight("/method/x", "POST", "https://other.domain.com"),
            (server, request) -> AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.NOT_FOUND)
                .assertResponse(CorsHandledByFilterTest::assertNotGranted)
                .build()));
    }

    /**
     * The request itself has no route, so the {@link CrossOrigin} of a route for another method does not apply to it.
     */
    @Test
    void crossOriginOfARouteForAnotherMethodIsNotUsed() throws IOException {
        asserts(SPEC_NAME, Map.of("micronaut.server.cors.localhost-pass-through", StringUtils.TRUE), preflight("/mixed", "POST", ORIGIN),
            (server, request) -> AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.METHOD_NOT_ALLOWED)
                .assertResponse(CorsHandledByFilterTest::assertNotGranted)
                .build()));
    }

    @Test
    void requestAfterThePreflightIsAnsweredWithCorsHeaders() throws IOException {
        asserts(SPEC_NAME, CONFIG, HttpRequest.POST("/method/x", "{}").header(HttpHeaders.ORIGIN, ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpStatus.OK, "handled", Map.of(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ORIGIN)));
    }

    private static void assertStatus(Map<String, Object> config, HttpRequest<?> preflight, HttpStatus status) throws IOException {
        asserts(SPEC_NAME, config, preflight,
            (server, request) -> AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(status)
                .assertResponse(CorsHandledByFilterTest::assertNotGranted)
                .build()));
    }

    private static void assertNotGranted(HttpResponse<?> response) {
        assertFalse(response.getHeaders().contains(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        assertFalse(response.getHeaders().contains(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS));
    }

    private static HttpRequest<?> preflight(String path, String method, String origin) {
        return HttpRequest.OPTIONS(path)
            .header(HttpHeaders.ORIGIN, origin)
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method);
    }

    private static @Nullable HttpResponse<?> answer(HttpRequest<?> request) {
        return request.getMethod() == HttpMethod.OPTIONS ? null : HttpResponse.ok("handled");
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Filter("/legacy/**")
    @HandlesMethods({HttpMethod.GET, HttpMethod.POST})
    static class LegacyFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return request.getMethod() == HttpMethod.OPTIONS ? chain.proceed(request) : Publishers.just(HttpResponse.ok("handled"));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter({"/method/**", "/mixed"})
    @HandlesMethods({HttpMethod.POST, HttpMethod.PUT})
    @Order(59000)
    static class MethodFilter {
        @RequestFilter
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/on-method/**")
    static class OnMethodFilter {
        @RequestFilter
        @HandlesMethods(HttpMethod.POST)
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/pre-matching/**")
    @HandlesMethods(HttpMethod.POST)
    static class PreMatchingFilter {
        @RequestFilter
        @PreMatching
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter(value = "/restricted/**", methods = HttpMethod.GET)
    @HandlesMethods({HttpMethod.GET, HttpMethod.HEAD, HttpMethod.DELETE})
    static class RestrictedFilter {
        @RequestFilter
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter
    @HandlesMethods(HttpMethod.POST)
    static class ResponseFilterOfAWiderPath {
        @RequestFilter("/response/handled")
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }

        @ResponseFilter("/response/**")
        void response(MutableHttpResponse<?> response) {
            response.header("X-Filtered", "true");
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter
    static class RequestAndResponseFilterMethod {
        @RequestFilter("/both/handled")
        @ResponseFilter("/both/**")
        @HandlesMethods(HttpMethod.POST)
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/undeclared/**")
    static class UndeclaredFilter {
        @RequestFilter
        @Nullable HttpResponse<?> filter(HttpRequest<?> request) {
            return answer(request);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/mixed")
    static class MixedController {
        @Get
        @CrossOrigin(ORIGIN)
        String get() {
            return "route";
        }
    }
}
