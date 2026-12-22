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
package io.micronaut.http.gateway;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawRequestOptions;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The response cache and an HTTP/2 GET with a body: the stream carries the body without a
 * {@code Content-Length} or a {@code Transfer-Encoding}.
 */
class CacheHttp2Test extends GatewayTestBase {

    static final String SPEC = "CacheHttp2Test";
    static final ByteBodyFactory FACTORY = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);

    private final AtomicInteger calls = new AtomicInteger();

    @Override
    String specName() {
        return SPEC;
    }

    @Override
    Map<String, Object> gatewayProperties() {
        return Map.of("micronaut.server.http-version", "2.0");
    }

    private RawHttpClient h2cClient() {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        configuration.setPlaintextMode(HttpVersionSelection.PlaintextMode.H2C_PRIOR_KNOWLEDGE);
        configuration.setAlpnModes(List.of(HttpVersionSelection.ALPN_HTTP_2));
        return RawHttpClient.create(URI.create("http://localhost:" + gateway.getPort()), configuration);
    }

    private String exchange(RawHttpClient client, CloseableByteBody body) throws Exception {
        return exchange(client, "/cached/h2", body);
    }

    private String exchange(RawHttpClient client, String path, CloseableByteBody body) throws Exception {
        HttpRequest<?> request = HttpRequest.create(HttpMethod.GET, "http://localhost:" + gateway.getPort() + path);
        HttpResponse<?> response = Mono.from(client.exchange(request, body, null, RawRequestOptions.getDefault())).block(Duration.ofSeconds(10));
        try (ByteBodyHttpResponse<?> bytes = (ByteBodyHttpResponse<?>) response) {
            assertEquals(200, bytes.code());
            return new String(bytes.byteBody().buffer().get(10, TimeUnit.SECONDS).toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static CloseableByteBody streamed(String text) {
        // no length: the HTTP/2 request has DATA frames, no Content-Length and no Transfer-Encoding
        return io.micronaut.http.body.ByteBufferBodyAdapter.adapt(
            Flux.just(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8))), OptionalLong.empty());
    }

    @Test
    void anHttp2GetWithABodyOfUnknownLengthBypassesTheCache() throws Exception {
        scripted.on("/h2", (request, in, out, socket) -> {
            request.readBody(in);
            String body = "call " + calls.incrementAndGet();
            ScriptedUpstream.write(out, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nCache-Control: max-age=60\r\nContent-Length: "
                + body.length() + "\r\n\r\n" + body);
            return true;
        });
        try (RawHttpClient client = h2cClient()) {
            assertEquals("call 1", exchange(client, streamed("a")));
            assertEquals("call 2", exchange(client, streamed("b")), "not answered from the cache");
            assertEquals("call 3", exchange(client, FACTORY.createEmpty()), "the response of a GET with a body is not stored");
            assertEquals("call 3", exchange(client, FACTORY.createEmpty()), "a GET without a body is cached");
            assertEquals("call 4", exchange(client, streamed("a")), "a stored response does not answer a GET with a body");
        }
    }

    @Test
    void aGetWithABodyThatAServerFilterWrapsBypassesTheCache() throws Exception {
        AtomicInteger wrappedCalls = new AtomicInteger();
        scripted.on("/h2-wrapped", (request, in, out, socket) -> {
            request.readBody(in);
            String body = "call " + wrappedCalls.incrementAndGet();
            ScriptedUpstream.write(out, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nCache-Control: max-age=60\r\nContent-Length: "
                + body.length() + "\r\n\r\n" + body);
            return true;
        });
        try (RawHttpClient client = h2cClient()) {
            // the filter wraps the server request, its body unchanged: the relay still sends the body
            assertEquals("call 1", exchange(client, "/wrapped/h2-wrapped", streamed("a")));
            assertEquals("call 2", exchange(client, "/wrapped/h2-wrapped", streamed("b")), "not answered from the cache");
            assertEquals("call 3", exchange(client, "/wrapped/h2-wrapped", FACTORY.createEmpty()));
            assertEquals("call 3", exchange(client, "/wrapped/h2-wrapped", FACTORY.createEmpty()), "a wrapped GET without a body is cached");
        }
    }

    /**
     * Wraps the request of the wrapped route, keeping its body, as a server filter may.
     */
    @Filter("/wrapped/**")
    @Requires(property = "spec.name", value = SPEC)
    static class WrappingFilter implements HttpServerFilter {
        @Override
        public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return chain.proceed(new HttpRequestWrapper<>(request));
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Routes implements GatewayRoutes {
        private final String scripted;

        Routes(@Value("${test.scripted}") String scripted) {
            this.scripted = scripted;
        }

        @Override
        public void routes(GatewayRouteBuilder gateway) {
            gateway.route("cached").path("/cached/**").filters(GatewayFilters.stripPrefix(1),
                GatewayFilters.localResponseCache(Duration.ofMinutes(1), 100_000)).uri(scripted);
            gateway.route("wrapped").path("/wrapped/**").filters(GatewayFilters.stripPrefix(1),
                GatewayFilters.localResponseCache(Duration.ofMinutes(1), 100_000)).uri(scripted);
        }
    }
}
