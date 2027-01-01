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
package io.micronaut.http.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A client built from a copy of the application's configuration uses the copy's settings, and the
 * application's clients keep theirs.
 */
class HttpClientConfigurationCopyRedirectTest {
    private static final String SPEC = "HttpClientConfigurationCopyRedirectTest";

    @Test
    void aClientBuiltFromACopyWithoutRedirectsDoesNotFollowThem() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            HttpClientConfiguration defaults = server.getApplicationContext().getBean(HttpClientConfiguration.class);
            HttpClientConfiguration copy = defaults.copy();
            copy.setFollowRedirects(false);
            copy.getConnectionPoolConfiguration().setEnabled(false);

            try (HttpClient withoutRedirects = HttpClient.create(server.getURL(), copy);
                 HttpClient withDefaults = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
                HttpResponse<String> response = withoutRedirects.toBlocking()
                    .exchange(HttpRequest.GET("/copy-redirect/from"), String.class);
                assertEquals(HttpStatus.SEE_OTHER, response.getStatus());
                assertEquals("target", withDefaults.toBlocking().retrieve("/copy-redirect/from"));
            }
            assertTrue(defaults.isFollowRedirects());
            assertTrue(defaults.getConnectionPoolConfiguration().isEnabled());
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Controller("/copy-redirect")
    static class RedirectController {
        @Get("/from")
        HttpResponse<?> from() {
            return HttpResponse.seeOther(URI.create("/copy-redirect/to"));
        }

        @Get("/to")
        String to() {
            return "target";
        }
    }
}
