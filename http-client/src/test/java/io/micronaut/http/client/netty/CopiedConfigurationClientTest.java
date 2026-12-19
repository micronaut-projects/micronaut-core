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
package io.micronaut.http.client.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.LoadBalancer;
import io.micronaut.runtime.server.EmbeddedServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The two ways the guide gives to create a client from a copied configuration.
 */
class CopiedConfigurationClientTest {
    private static final String SPEC = "CopiedConfigurationClientTest";

    @Test
    void aClientTheContextCreatesWithALoadBalancerUsesTheCopyAndTheSharedEventLoopGroup() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            ApplicationContext context = server.getApplicationContext();
            HttpClientConfiguration copy = context.getBean(HttpClientConfiguration.class).copy();
            copy.setFollowRedirects(false);
            var defaultClient = assertInstanceOf(DefaultHttpClient.class, context.getBean(HttpClient.class));

            try (var client = assertInstanceOf(DefaultHttpClient.class,
                     context.createBean(HttpClient.class, LoadBalancer.fixed(server.getURL()), copy));
                 var standalone = assertInstanceOf(DefaultHttpClient.class, HttpClient.create(server.getURL(), copy))) {
                HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("/copied/redirect"), String.class);
                assertEquals(HttpStatus.SEE_OTHER, response.getStatus());
                assertSame(defaultClient.connectionManager().eventLoopGroup(), client.connectionManager().eventLoopGroup());
                assertNotSame(defaultClient.connectionManager().eventLoopGroup(), standalone.connectionManager().eventLoopGroup());
            }
            // closing the client leaves the shared event loop group running
            assertEquals("target", defaultClient.toBlocking().retrieve(server.getURL() + "/copied/target"));
        }
    }

    @Test
    void theContextNeedsALoadBalancerToCreateAClientFromACopy() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", SPEC))) {
            HttpClientConfiguration copy = context.getBean(HttpClientConfiguration.class).copy();

            assertThrows(BeanInstantiationException.class, () -> context.createBean(HttpClient.class, copy));
        }
    }

    @Test
    void onlyAClientTheContextCreatesRunsTheApplicationFilters() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            ApplicationContext context = server.getApplicationContext();
            HttpClientConfiguration copy = context.getBean(HttpClientConfiguration.class).copy();

            try (HttpClient fromContext = context.createBean(HttpClient.class, LoadBalancer.fixed(server.getURL()), copy);
                 HttpClient standalone = HttpClient.create(server.getURL(), copy)) {
                assertEquals("app-secret", fromContext.toBlocking().retrieve("/copied/credential"));
                assertEquals("none", standalone.toBlocking().retrieve("/copied/credential"));
            }
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @ClientFilter("/copied/**")
    static class CredentialFilter {
        @RequestFilter
        void addCredential(MutableHttpRequest<?> request) {
            request.header("X-App-Credential", "app-secret");
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Controller("/copied")
    static class RedirectController {
        @Get("/redirect")
        HttpResponse<?> redirect() {
            return HttpResponse.seeOther(URI.create("/copied/target"));
        }

        @Get("/target")
        String target() {
            return "target";
        }

        @Get("/credential")
        String credential(@Header("X-App-Credential") @Nullable String credential) {
            return credential == null ? "none" : credential;
        }
    }
}
