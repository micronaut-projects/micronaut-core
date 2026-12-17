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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

@SuppressWarnings("java:S5960")
class HttpClientAddressPolicyTest {
    private static final String SPEC = "HttpClientAddressPolicyTest";

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.NETTY)
    void rejectsUnsupportedTransport() {
        var settings = new DefaultHttpClientConfiguration();
        settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void checksLiteralsAndNewConnectionsAfterRedirects() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC)) {
            int port = server.getPort().orElseThrow();
            String url = "http://127.0.0.1:" + port + "/address-policy";
            Destination destination = server.getApplicationContext().getBean(Destination.class);
            var settings = new DefaultHttpClientConfiguration();
            settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
            try (HttpClient client = HttpClient.create(null, settings)) {
                Assertions.assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve(url));
                Assertions.assertEquals(0, destination.calls.get());
            }

            List<String> checked = new CopyOnWriteArrayList<>();
            settings.setAddressPolicy((host, targetPort, addresses) -> {
                checked.add(host);
                if (port != targetPort || !"127.0.0.1".equals(host) || !addresses.equals(List.of(InetAddress.ofLiteral(host)))) {
                    throw new HttpClientException("Destination refused");
                }
            });
            try (HttpClient client = HttpClient.create(null, settings)) {
                Assertions.assertEquals("allowed", client.toBlocking().retrieve(url));
                Assertions.assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve(url + "/redirect"));
                Assertions.assertTrue(checked.contains("localhost"));
                Assertions.assertEquals(1, destination.calls.get());
            }
        }
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesIndirectConnections() {
        var settings = new DefaultHttpClientConfiguration();
        settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
        settings.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP);
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
        settings.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.DEFAULT);
        settings.setAlpnModes(List.of(HttpVersionSelection.ALPN_HTTP_3));
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
        settings.setAlpnModes(List.of(HttpVersionSelection.ALPN_HTTP_1));
        settings.setFollowAltSvc(true);
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
        settings.setFollowAltSvc(false);
        settings.setProxyType(Proxy.Type.HTTP);
        settings.setProxyAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1234));
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
    }

    @Controller("/address-policy")
    @Requires(property = "spec.name", value = SPEC)
    static class Destination {
        final AtomicInteger calls = new AtomicInteger();

        @Get(produces = MediaType.TEXT_PLAIN)
        String allowed() {
            calls.incrementAndGet();
            return "allowed";
        }

        @Get("/redirect")
        HttpResponse<?> redirect(HttpRequest<?> request) {
            return HttpResponse.redirect(URI.create("http://localhost:" + request.getServerAddress().getPort() + "/address-policy"));
        }
    }
}
