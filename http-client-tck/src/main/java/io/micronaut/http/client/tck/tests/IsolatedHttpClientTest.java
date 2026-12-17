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
package io.micronaut.http.client.tck.tests;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.security.cert.CertificateException;
import java.util.Map;

@SuppressWarnings("java:S5960")
class IsolatedHttpClientTest {
    private static final String SPEC = "IsolatedHttpClientTest";
    private static final String PATH = "/isolated/headers";

    @Test
    void isolatedClientsBypassFiltersProxiesAndRedirects() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC);
             ApplicationContext context = ApplicationContext.run(Map.of("spec.name", SPEC + "-client"))) {
            HttpClientRegistry<?> registry = context.getBean(HttpClientRegistry.class);
            String base = server.getURL().orElseThrow().toString();
            HttpClient regular = registry.getDefaultClient();
            Assertions.assertEquals("filtered", regular.toBlocking().retrieve(base + PATH));

            var settings = new DefaultHttpClientConfiguration();
            settings.setProxyType(Proxy.Type.HTTP);
            settings.setProxyAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1));
            settings.setFollowRedirects(true);
            ClientSslConfiguration ssl = new ClientSslConfiguration();
            ssl.setInsecureTrustAllCertificates(true);
            settings.setSslConfiguration(ssl);
            try (HttpClient isolated = registry.createIsolatedClient(settings)) {
                Assertions.assertEquals("clean", isolated.toBlocking().retrieve(base + PATH));
                Assertions.assertEquals(HttpStatus.SEE_OTHER, isolated.toBlocking().exchange(base + "/isolated/redirect").status());
            }
            Assertions.assertTrue(settings.isFollowRedirects());
            Assertions.assertTrue(ssl.isInsecureTrustAllCertificates());
            Assertions.assertEquals("filtered", regular.toBlocking().retrieve(base + PATH));
        }
    }

    @Test
    void isolatedClientsRejectUntrustedCertificatesEvenWhenTheApplicationTrustsThem() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC, Map.of(
                 "micronaut.server.ssl.enabled", true,
                 "micronaut.server.ssl.build-self-signed", true));
             ApplicationContext context = ApplicationContext.run(Map.of(
                 "micronaut.http.client.ssl.insecure-trust-all-certificates", true))) {
            HttpClientRegistry<?> registry = context.getBean(HttpClientRegistry.class);
            String url = server.getURL().orElseThrow() + PATH;
            Assertions.assertEquals("clean", registry.getDefaultClient().toBlocking().retrieve(url));
            try (HttpClient isolated = registry.createIsolatedClient(context.getBean(DefaultHttpClientConfiguration.class))) {
                Throwable failure = Assertions.assertThrows(HttpClientException.class, () -> isolated.toBlocking().retrieve(url));
                while (!(failure instanceof CertificateException) && failure.getCause() != null) {
                    failure = failure.getCause();
                }
                Assertions.assertInstanceOf(CertificateException.class, failure);
            }
        }
    }

    @ClientFilter("/**")
    @Requires(property = "spec.name", value = SPEC + "-client")
    static class PropagationFilter {
        @RequestFilter
        void addHeaders(MutableHttpRequest<?> request) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer test");
            request.header(HttpHeaders.COOKIE, "session=test");
        }
    }

    @Controller
    @Requires(property = "spec.name", value = SPEC)
    static class Destination {
        @Get(value = PATH, produces = MediaType.TEXT_PLAIN)
        String headers(HttpRequest<?> request) {
            var headers = request.getHeaders();
            return headers.contains(HttpHeaders.AUTHORIZATION) || headers.contains(HttpHeaders.COOKIE) ? "filtered" : "clean";
        }

        @Get("/isolated/redirect")
        HttpResponse<?> redirect() {
            return HttpResponse.seeOther(URI.create(PATH));
        }
    }
}
