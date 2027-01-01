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

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.SameOrigin;
import io.micronaut.http.server.cors.CrossOrigin;
import io.micronaut.http.server.tck.CorsUtils;
import io.micronaut.http.server.util.HttpHostResolver;
import io.micronaut.http.tck.AssertionUtils;
import io.micronaut.http.tck.HttpResponseAssertion;
import io.micronaut.http.tck.ServerUnderTest;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import static io.micronaut.http.tck.TestScenario.asserts;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code micronaut.server.cors.origin-check}: a checked request from an origin that is neither the host of the request
 * nor allowed by name by a CORS configuration is answered with 403. The server has a host that is not local here, so
 * that the drive-by localhost protection and the {@code localhost} level stay out of the way.
 */
@SuppressWarnings({
    "java:S2259", // The tests will show if it's null
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
public class CorsOriginCheckTest {

    private static final String SPECNAME = "CorsOriginCheckTest";
    private static final String SERVER_HOST = "micronautexample.com";
    private static final String SERVER_ORIGIN = "https://" + SERVER_HOST;
    private static final String ALLOWED_ORIGIN = "https://foo.com";
    private static final String DISALLOWED_ORIGIN = "https://bar.com";
    private static final String ORIGIN_CHECK = "micronaut.server.cors.origin-check";
    private static final String ANY_ORIGIN = "micronaut.server.cors.configurations.any.allowed-origins";
    private static final Map<String, Object> ALL = Map.of(ORIGIN_CHECK, "all");
    private static final Map<String, Object> GLOBAL_CONFIG = Map.of(
        "micronaut.server.cors.enabled", StringUtils.TRUE,
        "micronaut.server.cors.configurations.foo.allowed-origins", List.of(ALLOWED_ORIGIN),
        ORIGIN_CHECK, "all"
    );

    @Test
    void requestFromDisallowedOriginIsRejected() throws IOException {
        asserts(SPECNAME, GLOBAL_CONFIG, post("/check-plain", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void requestFromDisallowedOriginIsRejectedWhenCorsIsDisabled() throws IOException {
        asserts(SPECNAME, ALL, post("/check-plain", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void opaqueOriginIsRejected() throws IOException {
        asserts(SPECNAME, ALL, post("/check-plain", "null"), forbidden());
    }

    @Test
    void originOnAnotherPortIsRejected() throws IOException {
        asserts(SPECNAME, ALL, post("/check-plain", SERVER_ORIGIN + ":8443"), forbidden());
    }

    @Test
    void requestWithoutOriginIsServed() throws IOException {
        asserts(SPECNAME, ALL, HttpRequest.POST("/check-plain", ""), ok("plain"));
    }

    @Test
    void requestFromAllowedOriginIsServed() throws IOException {
        asserts(SPECNAME, GLOBAL_CONFIG,
            post("/check-plain", ALLOWED_ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.OK)
                .body("plain")
                .assertResponse(response -> assertEquals(ALLOWED_ORIGIN, response.getHeaders().get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)))
                .build()));
    }

    @Test
    void anyOriginConfigurationDoesNotAllowCheckedRequests() throws IOException {
        asserts(SPECNAME, Map.of("micronaut.server.cors.enabled", StringUtils.TRUE, ANY_ORIGIN, "*", ORIGIN_CHECK, "all"),
            post("/check-plain", DISALLOWED_ORIGIN),
            forbidden());
    }

    @Test
    void sameOriginRequestIsServed() throws IOException {
        asserts(SPECNAME, ALL, post("/check-plain", SERVER_ORIGIN), ok("plain"));
    }

    @Test
    void sameOriginRequestWithExplicitDefaultPortIsServed() throws IOException {
        asserts(SPECNAME, ALL, post("/check-plain", "https://MicronautExample.com:443"), ok("plain"));
    }

    @Test
    void sameHostOverPlainHttpIsRejectedForHttpsHost() throws IOException {
        // the host is resolved as https, so a page served over plain http is another origin
        asserts(SPECNAME, ALL, post("/check-plain", "http://micronautexample.com"), forbidden());
    }

    @Test
    void crossOriginAnnotationAllowsItsOrigin() throws IOException {
        asserts(SPECNAME, ALL, get("/check-cross-origin", ALLOWED_ORIGIN), ok("cross-origin"));
    }

    @Test
    void crossOriginAnnotationRejectsOtherOrigins() throws IOException {
        asserts(SPECNAME, ALL, get("/check-cross-origin", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void sameOriginRouteIsCheckedByDefault() throws IOException {
        asserts(SPECNAME, Map.of(), post("/check-same-origin", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void sameOriginRouteIsCheckedWhenAnnotated() throws IOException {
        asserts(SPECNAME, Map.of(ORIGIN_CHECK, "annotated"), post("/check-same-origin", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void sameOriginRouteAcceptsAnOriginAllowedByName() throws IOException {
        asserts(SPECNAME, Map.of(
                "micronaut.server.cors.enabled", StringUtils.TRUE,
                "micronaut.server.cors.configurations.foo.allowed-origins", List.of(ALLOWED_ORIGIN)),
            post("/check-same-origin", ALLOWED_ORIGIN),
            ok("same-origin"));
    }

    @Test
    void sameOriginRouteIsServedWhenTheCheckIsOff() throws IOException {
        asserts(SPECNAME, Map.of(ORIGIN_CHECK, "none"), post("/check-same-origin", DISALLOWED_ORIGIN), ok("same-origin"));
    }

    @Test
    void plainRouteOfAnotherHostIsServedByDefault() throws IOException {
        asserts(SPECNAME, Map.of(), post("/check-plain", DISALLOWED_ORIGIN), ok("plain"));
    }

    @Test
    void plainRouteIsServedWhenAnnotatedRoutesAreChecked() throws IOException {
        asserts(SPECNAME, Map.of(ORIGIN_CHECK, "annotated"), post("/check-plain", DISALLOWED_ORIGIN), ok("plain"));
    }

    @Test
    void sameOriginOnAnInterfaceMethodIsInherited() throws IOException {
        asserts(SPECNAME, Map.of(), post("/check-inherited", DISALLOWED_ORIGIN), forbidden());
    }

    @Test
    void opaqueOriginMarkedSameOriginIsServed() throws IOException {
        // a page with Referrer-Policy: no-referrer sends the origin null with its own requests
        asserts(SPECNAME, Map.of(),
            post("/check-same-origin", "null").header("Sec-Fetch-Site", "same-origin"),
            ok("same-origin"));
    }

    @Test
    void opaqueOriginMarkedCrossSiteIsRejected() throws IOException {
        asserts(SPECNAME, Map.of(),
            post("/check-same-origin", "null").header("Sec-Fetch-Site", "cross-site"),
            forbidden());
    }

    @Test
    void anyOriginConfigurationDoesNotGrantThePreflightOfACheckedRoute() throws IOException {
        // otherwise a page could send a header the host resolution reads, such as X-Forwarded-Host, naming its own host
        asserts(SPECNAME, Map.of("micronaut.server.cors.enabled", StringUtils.TRUE, ANY_ORIGIN, "*"),
            preflight("/check-same-origin", DISALLOWED_ORIGIN),
            (server, request) -> AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.FORBIDDEN)
                .assertResponse(CorsUtils::assertCorsHeadersNotPresent)
                .build()));
    }

    @Test
    void anyOriginConfigurationGrantsThePreflightOfAnUncheckedRoute() throws IOException {
        asserts(SPECNAME, Map.of("micronaut.server.cors.enabled", StringUtils.TRUE, ANY_ORIGIN, "*"),
            preflight("/check-plain", DISALLOWED_ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.OK)
                .build()));
    }

    @Test
    void preflightOfACheckedRouteIsGrantedToAnOriginAllowedByName() throws IOException {
        asserts(SPECNAME, Map.of(
                "micronaut.server.cors.enabled", StringUtils.TRUE,
                "micronaut.server.cors.configurations.foo.allowed-origins", List.of(ALLOWED_ORIGIN)),
            preflight("/check-same-origin", ALLOWED_ORIGIN),
            (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.OK)
                .assertResponse(response -> assertEquals(ALLOWED_ORIGIN, response.getHeaders().get(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)))
                .build()));
    }

    private static HttpRequest<?> preflight(String path, String origin) {
        return HttpRequest.OPTIONS(path)
            // a preflight to localhost that asks for this header would be denied
            .header(HttpHeaders.HOST, SERVER_HOST)
            .header(HttpHeaders.ORIGIN, origin)
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-forwarded-host");
    }

    private static HttpRequest<?> get(String path, String origin) {
        return HttpRequest.GET(path).header(HttpHeaders.ORIGIN, origin);
    }

    private static MutableHttpRequest<?> post(String path, String origin) {
        return HttpRequest.POST(path, "").header(HttpHeaders.ORIGIN, origin);
    }

    private static BiConsumer<ServerUnderTest, HttpRequest<?>> ok(String body) {
        return (server, request) -> AssertionUtils.assertDoesNotThrow(server, request, HttpResponseAssertion.builder()
            .status(HttpStatus.OK)
            .body(body)
            .build());
    }

    private static BiConsumer<ServerUnderTest, HttpRequest<?>> forbidden() {
        return (server, request) -> {
            AssertionUtils.assertThrows(server, request, HttpResponseAssertion.builder()
                .status(HttpStatus.FORBIDDEN)
                .assertResponse(CorsUtils::assertCorsHeadersNotPresent)
                .build());
            assertEquals(0, server.getApplicationContext().getBean(Invocations.class).count.get(), "the route is not invoked");
        };
    }

    @Requires(property = "spec.name", value = SPECNAME)
    @Controller
    static class CheckController {
        private final Invocations invocations;

        CheckController(Invocations invocations) {
            this.invocations = invocations;
        }

        @Post("/check-plain")
        String plain() {
            invocations.count.incrementAndGet();
            return "plain";
        }

        @SameOrigin
        @Post("/check-same-origin")
        String sameOrigin() {
            invocations.count.incrementAndGet();
            return "same-origin";
        }

        @CrossOrigin(ALLOWED_ORIGIN)
        @Get("/check-cross-origin")
        String crossOrigin() {
            invocations.count.incrementAndGet();
            return "cross-origin";
        }
    }

    interface InheritedApi {
        @SameOrigin
        @Post("/check-inherited")
        String inherited();
    }

    @Requires(property = "spec.name", value = SPECNAME)
    @Controller
    static class InheritedController implements InheritedApi {
        private final Invocations invocations;

        InheritedController(Invocations invocations) {
            this.invocations = invocations;
        }

        @Override
        public String inherited() {
            invocations.count.incrementAndGet();
            return "inherited";
        }
    }

    @Requires(property = "spec.name", value = SPECNAME)
    @Singleton
    static class Invocations {
        private final AtomicInteger count = new AtomicInteger();
    }

    /**
     * Gives the server a non-local host, so the drive-by-localhost protection stays out of the way
     * and same-origin requests can be expressed.
     */
    @Requires(property = "spec.name", value = SPECNAME)
    @Replaces(HttpHostResolver.class)
    @Singleton
    static class HttpHostResolverReplacement implements HttpHostResolver {
        @Override
        public String resolve(@Nullable HttpRequest request) {
            return SERVER_ORIGIN;
        }
    }
}
