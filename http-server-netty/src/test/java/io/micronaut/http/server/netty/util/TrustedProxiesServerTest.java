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
package io.micronaut.http.server.netty.util;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.server.util.HttpClientAddressResolver;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrustedProxiesServerTest {

    private static final String SPEC_NAME = "TrustedProxiesServerTest";

    @ParameterizedTest
    @CsvSource({
        // the peer, this test, is a trusted proxy: the address it appended is used
        "127.0.0.0/8, 203.0.113.7",
        // it is not one: its header is ignored
        "10.0.0.0/8,  127.0.0.1",
    })
    void theClientCannotChooseItsAddress(String trustedProxies, String expected) throws IOException, InterruptedException {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "spec.name", SPEC_NAME,
                "micronaut.server.host", "127.0.0.1",
                "micronaut.server.trusted-proxies", trustedProxies));
             HttpClient client = HttpClient.newHttpClient()) {
            var request = java.net.http.HttpRequest.newBuilder(server.getURI().resolve("/trusted-proxies"))
                .header("X-Forwarded-For", "198.51.100.9")
                .header("X-Forwarded-For", "203.0.113.7")
                .build();

            assertEquals(expected, client.send(request, HttpResponse.BodyHandlers.ofString()).body());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/trusted-proxies")
    static class AddressController {

        private final HttpClientAddressResolver resolver;

        AddressController(HttpClientAddressResolver resolver) {
            this.resolver = resolver;
        }

        @Get
        String address(HttpRequest<?> request) {
            return resolver.resolve(request);
        }
    }
}
