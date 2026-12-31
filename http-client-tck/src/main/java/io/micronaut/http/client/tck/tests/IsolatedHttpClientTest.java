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

import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.Writable;
import io.micronaut.core.type.Headers;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.Map;

// the registry closes its default client
@SuppressWarnings({"java:S5960", "resource"})
class IsolatedHttpClientTest {
    private static final String SPEC = "IsolatedHttpClientTest";
    private static final String PATH = "/isolated/headers";
    private static final String SIGNATURE = "X-Isolated-Signature";
    private static final String PAYLOAD_TYPE = "application/x-isolated-payload";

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
    void isolatedClientsUseBuiltInBodyHandlersOnly() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC);
             ApplicationContext context = ApplicationContext.run(Map.of("spec.name", SPEC + "-client"))) {
            HttpClientRegistry<?> registry = context.getBean(HttpClientRegistry.class);
            String url = server.getURL().orElseThrow() + "/isolated/body";
            // A new request per call: a writer may add headers to the request it is given.
            Assertions.assertEquals("signed", registry.getDefaultClient().toBlocking().retrieve(payloadRequest(url)));
            try (HttpClient isolated = registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                Assertions.assertEquals("unsigned built-in doc", isolated.toBlocking().retrieve(payloadRequest(url)));
                Assertions.assertEquals(Map.of("name", "doc"), isolated.toBlocking().retrieve(
                    HttpRequest.GET(server.getURL().orElseThrow() + "/isolated/json"), Argument.mapOf(String.class, String.class)));
            }
        }
    }

    @Test
    void isolatedClientsSkipTheApplicationBodyReaders() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC);
             ApplicationContext context = ApplicationContext.run(Map.of("spec.name", SPEC + "-client"))) {
            HttpClientRegistry<?> registry = context.getBean(HttpClientRegistry.class);
            String url = server.getURL().orElseThrow() + "/isolated/payload";
            Assertions.assertEquals(new Payload("read doc"), registry.getDefaultClient().toBlocking().retrieve(url, Payload.class));
            try (HttpClient isolated = registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
                var e = Assertions.assertThrows(HttpClientResponseException.class, () -> isolated.toBlocking().retrieve(url, Payload.class));
                Assertions.assertTrue(String.valueOf(e.getMessage()).contains(PAYLOAD_TYPE), e::getMessage);
                Assertions.assertEquals("doc", isolated.toBlocking().retrieve(url), "the body is readable as text");
            }
        }
    }

    private static HttpRequest<Payload> payloadRequest(String url) {
        return HttpRequest.POST(url, new Payload("doc")).contentType(PAYLOAD_TYPE);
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

    @Test
    void isolatedClientsCanBeCreatedOutsideAnApplication() throws Exception {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC)) {
            String base = server.getURL().orElseThrow().toString();
            var settings = new DefaultHttpClientConfiguration();
            settings.setFollowRedirects(true);
            try (HttpClient isolated = HttpClient.createIsolated(settings)) {
                Assertions.assertEquals("clean", isolated.toBlocking().retrieve(base + PATH));
                HttpResponse<String> redirect = isolated.toBlocking().exchange(HttpRequest.GET(base + "/isolated/redirect"), String.class);
                Assertions.assertEquals(HttpStatus.SEE_OTHER, redirect.getStatus(), "the redirect setting is ignored");
                Assertions.assertEquals(Map.of("name", "doc"), isolated.toBlocking().retrieve(HttpRequest.GET(base + "/isolated/json"), Argument.mapOf(String.class, String.class)),
                    "the built-in JSON handlers");
            }
        }
    }

    @Test
    void isolatedClientsBoundTheTimeOfASlowResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                exchange.sendResponseHeaders(200, 40);
                // one byte at a time, each well within the read timeout
                for (int i = 0; i < 40; i++) {
                    out.write('x');
                    out.flush();
                    Thread.sleep(250);
                }
            } catch (IOException e) {
                // the client gave up
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (ApplicationContext context = ApplicationContext.run()) {
            var settings = new DefaultHttpClientConfiguration();
            settings.setRequestTimeout(Duration.ofSeconds(1));
            // beyond the assertion window, so that only the request timeout can end the request in time
            settings.setReadTimeout(Duration.ofSeconds(30));
            String url = urlOf(server);
            try (HttpClient isolated = context.getBean(HttpClientRegistry.class).createIsolatedClient(settings)) {
                long start = System.nanoTime();
                ReadTimeoutException timeout = Assertions.assertThrows(ReadTimeoutException.class, () -> isolated.toBlocking().retrieve(url, byte[].class));
                Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
                Assertions.assertTrue(timeout.isHeadersReceived(), "the request timed out while the body was still arriving");
                Assertions.assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "the request timeout ends the request, not the end of the body: " + elapsed);
            }
        } finally {
            server.stop(0);
        }
    }

    /**
     * @param server A server bound to the loopback address
     * @return Its root URL, with an IPv6 address in brackets when the JVM prefers IPv6
     */
    private static String urlOf(HttpServer server) {
        InetSocketAddress address = server.getAddress();
        try {
            return new URI("http", null, address.getAddress().getHostAddress(), address.getPort(), "/", null, null).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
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

    record Payload(String name) implements Writable {
        @Override
        public void writeTo(Writer out) throws IOException {
            out.write("built-in " + name);
        }
    }

    @Singleton
    @Produces(PAYLOAD_TYPE)
    @Requires(property = "spec.name", value = SPEC + "-client")
    static class SigningPayloadWriter implements MessageBodyWriter<Payload> {
        @Override
        public void writeTo(Argument<Payload> type, MediaType mediaType, Payload object, MutableHeaders outgoingHeaders, OutputStream outputStream) {
            outgoingHeaders.set(SIGNATURE, "test");
            try {
                outputStream.write(object.name().getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Singleton
    @Consumes(PAYLOAD_TYPE)
    @Requires(property = "spec.name", value = SPEC + "-client")
    static class PayloadReader implements MessageBodyReader<Payload> {
        @Override
        public Payload read(Argument<Payload> type, MediaType mediaType, Headers httpHeaders, InputStream inputStream) {
            try {
                return new Payload("read " + new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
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

        @Post(value = "/isolated/body", produces = MediaType.TEXT_PLAIN)
        @Consumes(PAYLOAD_TYPE)
        String body(HttpRequest<?> request, @Body String body) {
            return request.getHeaders().contains(SIGNATURE) ? "signed" : "unsigned " + body;
        }

        @Get(value = "/isolated/payload", produces = PAYLOAD_TYPE)
        String payload() {
            return "doc";
        }

        @Get("/isolated/json")
        Map<String, String> json() {
            return Map.of("name", "doc");
        }

        @Get("/isolated/redirect")
        HttpResponse<?> redirect() {
            return HttpResponse.seeOther(URI.create(PATH));
        }
    }
}
