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
package io.micronaut.docs.client.addresspolicy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.LoadBalancer;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.exceptions.HttpStatusException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddressPolicySpec {
    private static final String LOOPBACK = "http://127.0.0.1:1/";

    @Test
    void aProgrammaticClientRefusesALoopbackAddress() throws MalformedURLException {
        try (HttpClient client = client(URI.create(LOOPBACK).toURL())) {
            HttpClientException e = assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve("/"));
            assertTrue(e.getMessage().endsWith("The HTTP client address policy rejected the destination 127.0.0.1:1"), e.getMessage());
        }
    }

    @Test
    void anInjectedClientKeepsTheDefaultSettingsAndRefusesALoopbackAddress() throws IOException {
        // a local server that would answer: only the policy can make the fetch fail
        var requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "AddressPolicySpec",
            "micronaut.http.client.read-timeout", "42s"))) {
            ExternalHttpClientConfiguration configuration = context.getBean(ExternalHttpClientConfiguration.class);
            assertEquals(Duration.ofSeconds(42), configuration.getReadTimeout().orElseThrow());
            ExternalFetcher fetcher = context.getBean(ExternalFetcher.class);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            HttpStatusException e = assertThrows(HttpStatusException.class, () -> fetcher.fetch(url));
            assertEquals(HttpStatus.BAD_GATEWAY, e.getStatus());
            assertEquals("The URL could not be fetched", e.getMessage());
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theWarningOfAFailedFetchNamesOnlyTheHostAndTheTypeOfTheFailure() {
        var logger = (Logger) LoggerFactory.getLogger(ExternalFetcher.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "AddressPolicySpec"))) {
            ExternalFetcher fetcher = context.getBean(ExternalFetcher.class);
            assertThrows(HttpStatusException.class, () -> fetcher.fetch("http://user:secret@127.0.0.1:1/private?token=secret"));
            List<String> warnings = events.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
            assertEquals(List.of("Fetching a URL from 127.0.0.1 failed with UnprocessedRequestException"), warnings);
        } finally {
            logger.detachAppender(events);
        }
    }

    @Test
    void aProxyCopiedFromTheDefaultsFailsWhenTheRestrictedClientIsCreated() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "AddressPolicySpec",
            "micronaut.http.client.proxy-type", "http",
            "micronaut.http.client.proxy-address", "127.0.0.1:3128"))) {
            BeanInstantiationException e = assertThrows(BeanInstantiationException.class, () -> context.getBean(ExternalFetcher.class));
            Throwable cause = e;
            while (cause != null && !(cause instanceof ConfigurationException)) {
                cause = cause.getCause();
            }
            assertTrue(cause != null && cause.getMessage().contains("cannot be used with a proxy"), e::toString);
        }
    }

    @Test
    void aClientWithTheNonBlockingResolverRefusesLocalhost() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "AddressPolicySpec"))) {
            DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
            configuration.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
            configuration.setAddressResolverGroupName("external-dns");
            try (HttpClient client = context.createBean(HttpClient.class, LoadBalancer.empty(), configuration)) {
                HttpClientException e = assertThrows(HttpClientException.class, () -> client.toBlocking().retrieve("http://localhost:1/"));
                assertTrue(e.getMessage().endsWith("The HTTP client address policy rejected the destination localhost:1"), e.getMessage());
            }
        }
    }

    @Test
    void aPolicyCanAddRestrictionsToThePublicPreset() {
        // tag::combined[]
        HttpClientAddressPolicy port443Only = (host, port, addresses) -> {
            if (port != 443) {
                throw new HttpClientException("Only port 443 is allowed"); // <1>
            }
            HttpClientAddressPolicy.publicAddresses().validate(host, port, addresses); // <2>
        };
        // end::combined[]
        List<InetAddress> publicAddress = List.of(InetAddress.ofLiteral("8.8.8.8"));
        port443Only.validate("example.com", 443, publicAddress);
        assertThrows(HttpClientException.class, () -> port443Only.validate("example.com", 80, publicAddress));
        assertThrows(HttpClientException.class, () -> port443Only.validate("example.com", 443, List.of(InetAddress.ofLiteral("10.0.0.1"))));
    }

    private static HttpClient client(URL url) {
        // tag::programmatic[]
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        configuration.setAddressPolicy(HttpClientAddressPolicy.publicAddresses()); // <1>
        HttpClient client = HttpClient.create(url, configuration);
        // end::programmatic[]
        return client;
    }
}
