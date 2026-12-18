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
package io.micronaut.docs.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.LoadBalancer;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CopyClientConfigurationTest {
    private static final String SPEC = "CopyClientConfigurationTest";

    @Test
    void overridesRedirectsPoolingAndProxiesForOneClient() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC))) {
            BeanContext beanContext = server.getApplicationContext();
            HttpClientConfiguration defaults = beanContext.getBean(HttpClientConfiguration.class);
            URL url = server.getURL();

            // tag::copy[]
            HttpClientConfiguration configuration = defaults.copy(); // defaults: the injected HttpClientConfiguration
            configuration.setFollowRedirects(false);
            configuration.getConnectionPoolConfiguration().setEnabled(false);
            configuration.setProxyType(Proxy.Type.DIRECT);
            configuration.setProxyAddress(null);
            configuration.setProxySelector(null);
            // create the client once and reuse it; beanContext: the injected BeanContext
            try (HttpClient client = beanContext.createBean(HttpClient.class, LoadBalancer.fixed(url), configuration)) {
                HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("/copy/redirect"), String.class);
                assertEquals(HttpStatus.SEE_OTHER, response.getStatus());
            }
            // end::copy[]

            assertTrue(defaults.isFollowRedirects());
            assertTrue(defaults.getConnectionPoolConfiguration().isEnabled());
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Controller("/copy")
    static class RedirectController {
        @Get("/redirect")
        HttpResponse<?> redirect() {
            return HttpResponse.seeOther(URI.create("/copy/target"));
        }
    }
}
