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
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@SuppressWarnings("java:S5960")
class HttpClientAddressPolicyTest {
    private static final String SPEC = "HttpClientAddressPolicyTest";

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.NETTY)
    @SuppressWarnings("resource") // creating the client fails
    void rejectsUnsupportedTransport() {
        var settings = new DefaultHttpClientConfiguration();
        settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.create(null, settings));
        Assertions.assertThrows(ConfigurationException.class, () -> HttpClient.createIsolated(settings));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void thePublicPresetRefusesALoopbackLiteral() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC)) {
            String url = "http://127.0.0.1:" + server.getPort().orElseThrow() + "/address-policy";
            Destination destination = server.getApplicationContext().getBean(Destination.class);
            var settings = new DefaultHttpClientConfiguration();
            settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
            try (HttpClient client = HttpClient.create(null, settings)) {
                Assertions.assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve(url));
                Assertions.assertEquals(0, destination.calls.get(), "the refused request must not reach the server");
            }
        }
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void isolatedClientsApplyThePolicy() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC);
             ApplicationContext context = ApplicationContext.run()) {
            String path = ":" + server.getPort().orElseThrow() + "/address-policy";
            Destination destination = server.getApplicationContext().getBean(Destination.class);
            List<String> checked = new CopyOnWriteArrayList<>();
            var settings = new DefaultHttpClientConfiguration();
            settings.setAddressPolicy((host, targetPort, addresses) -> {
                checked.add(host);
                if (!"127.0.0.1".equals(host)) {
                    throw new HttpClientException("Destination refused");
                }
            });
            try (HttpClient inApplication = context.getBean(HttpClientRegistry.class).createIsolatedClient(settings);
                 HttpClient standalone = HttpClient.createIsolated(settings)) {
                for (HttpClient client : List.of(inApplication, standalone)) {
                    checked.clear();
                    destination.calls.set(0);
                    Assertions.assertEquals("allowed", client.toBlocking().retrieve("http://127.0.0.1" + path), "the policy allows the literal");
                    Assertions.assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve("http://localhost" + path));
                    Assertions.assertTrue(checked.contains("localhost"), "the policy checks the name: " + checked);
                    Assertions.assertEquals(1, destination.calls.get(), "the refused request must not reach the server");
                }
            }
        }
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void aRedirectToAnotherHostIsCheckedAgain() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC)) {
            int port = server.getPort().orElseThrow();
            String url = "http://127.0.0.1:" + port + "/address-policy";
            Destination destination = server.getApplicationContext().getBean(Destination.class);
            List<String> checked = new CopyOnWriteArrayList<>();
            var settings = new DefaultHttpClientConfiguration();
            settings.setAddressPolicy((host, targetPort, addresses) -> {
                checked.add(host);
                if (port != targetPort || !"127.0.0.1".equals(host) || !addresses.equals(List.of(InetAddress.ofLiteral(host)))) {
                    throw new HttpClientException("Destination refused");
                }
            });
            try (HttpClient client = HttpClient.create(null, settings)) {
                Assertions.assertEquals("allowed", client.toBlocking().retrieve(url), "the policy allows the literal");
                Assertions.assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve(url + "/redirect"));
                Assertions.assertTrue(checked.contains("localhost"), "the redirect target is checked: " + checked);
                Assertions.assertEquals(1, destination.calls.get(), "the refused redirect must not reach the server");
            }
        }
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesDisabledResolution() {
        assertRefused(settings -> settings.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesHttp3() {
        assertRefused(settings -> settings.setAlpnModes(List.of(HttpVersionSelection.ALPN_HTTP_3)));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesAltSvc() {
        assertRefused(settings -> settings.setFollowAltSvc(true));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesAProxyAddress() {
        assertRefused(settings -> settings.setProxyAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1234)));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesAProxyType() {
        assertRefused(settings -> settings.setProxyType(Proxy.Type.SOCKS));
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void refusesAProxySelector() {
        assertRefused(settings -> settings.setProxySelector(ProxySelector.getDefault()));
    }

    @SuppressWarnings("resource") // creating the client fails
    private static void assertRefused(Consumer<DefaultHttpClientConfiguration> unsupported) {
        var settings = new DefaultHttpClientConfiguration();
        settings.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
        unsupported.accept(settings);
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
