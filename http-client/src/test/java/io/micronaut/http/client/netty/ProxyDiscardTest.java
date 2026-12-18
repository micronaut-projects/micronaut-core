package io.micronaut.http.client.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.ProxyHttpClient;
import io.micronaut.http.netty.NettyMutableHttpResponse;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * {@link ProxyHttpClient#discard}: a proxied response that is not relayed releases what it holds,
 * on the real proxy path and for responses built from Netty objects, and never throws.
 */
class ProxyDiscardTest {
    private static final int CHUNKS = 64;
    private static final int CHUNK_SIZE = 64 * 1024;

    private static EmbeddedServer server;
    private static HttpClient httpClient;
    private static ProxyHttpClient proxyClient;

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "ProxyDiscardTest",
            "micronaut.http.client.pool.enabled", true,
            // one connection: a discarded response that is not released keeps it busy
            "micronaut.http.client.pool.max-concurrent-http1-connections", 1,
            "micronaut.http.client.pool.acquire-timeout", "3s",
            // longer than the acquire timeout, so that a leaked connection is not replaced
            "micronaut.http.client.read-timeout", "30s"
        ));
        httpClient = server.getApplicationContext().createBean(HttpClient.class, server.getURI());
        proxyClient = (ProxyHttpClient) httpClient;
    }

    @AfterAll
    static void stop() {
        httpClient.close();
        server.close();
    }

    private static MutableHttpResponse<?> proxy(String path) {
        return Mono.from(proxyClient.proxy(HttpRequest.GET(server.getURI().resolve(path)))).block(Duration.ofSeconds(10));
    }

    private static <B> NettyMutableHttpResponse<B> fullResponse(B body) {
        return new NettyMutableHttpResponse<>(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, body, ConversionService.SHARED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/proxy-discard/full", "/proxy-discard/stream"})
    void aDiscardedProxiedResponseReleasesItsBytesAndTheConnection(String path) {
        MutableHttpResponse<?> response = proxy(path);
        Assertions.assertEquals(HttpStatus.OK, response.status());
        Assertions.assertInstanceOf(ByteBodyHttpResponse.class, response);

        proxyClient.discard(response);

        // the bytes are closed: nothing can be read from them anymore
        Assertions.assertThrows(IllegalStateException.class, () -> ((ByteBodyHttpResponse<?>) response).byteBody().buffer());
        // the single pooled connection is free again
        Assertions.assertEquals("ok", httpClient.toBlocking().retrieve("/proxy-discard/ok"));
    }

    @Test
    void aDiscardedProxiedResponseIsReleasedThroughTheAsyncView() throws Exception {
        MutableHttpResponse<?> response = proxyClient.toAsyncProxy()
            .proxy(HttpRequest.GET(server.getURI().resolve("/proxy-discard/stream")))
            .toCompletableFuture().get(10, TimeUnit.SECONDS);

        proxyClient.toAsyncProxy().discard(response);

        Assertions.assertThrows(IllegalStateException.class, () -> ((ByteBodyHttpResponse<?>) response).byteBody().buffer());
        Assertions.assertEquals("ok", httpClient.toBlocking().retrieve("/proxy-discard/ok"));
    }

    @Test
    void aProxiedResponseWhoseBytesWereReplacedByABufferReleasesTheBuffer() {
        MutableHttpResponse<?> response = proxy("/proxy-discard/ok");
        ByteBuf body = Unpooled.copiedBuffer("replaced", StandardCharsets.UTF_8);
        response.body(body);

        proxyClient.discard(response);

        Assertions.assertEquals(0, body.refCnt());
    }

    @Test
    void aFullNettyResponseReleasesItsBuffer() {
        ByteBuf body = Unpooled.copiedBuffer("full", StandardCharsets.UTF_8);
        NettyMutableHttpResponse<ByteBuf> response = fullResponse(body);

        proxyClient.discard(response);

        Assertions.assertEquals(0, body.refCnt());
    }

    @Test
    void aWrappedFullNettyResponseReleasesItsBuffer() {
        ByteBuf body = Unpooled.copiedBuffer("full", StandardCharsets.UTF_8);
        HttpResponse<?> response = new HttpResponseWrapper<>(fullResponse(body));

        proxyClient.discard(response);

        Assertions.assertEquals(0, body.refCnt());
    }

    @Test
    void aReleasedOrForeignResponseDoesNotThrow() {
        ByteBuf released = Unpooled.copiedBuffer("gone", StandardCharsets.UTF_8);
        released.release();
        NettyMutableHttpResponse<ByteBuf> releasedResponse = fullResponse(released);

        Assertions.assertDoesNotThrow(() -> proxyClient.discard(releasedResponse));
        Assertions.assertDoesNotThrow(() -> proxyClient.discard(HttpResponse.ok("text")));
        Assertions.assertDoesNotThrow(() -> proxyClient.discard(HttpResponse.noContent()));
        Assertions.assertDoesNotThrow(() -> proxyClient.discard(fullResponse("not a buffer")));
    }

    @Requires(property = "spec.name", value = "ProxyDiscardTest")
    @Controller("/proxy-discard")
    static class DiscardController {
        @Get("/ok")
        String ok() {
            return "ok";
        }

        @Get("/full")
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        byte[] full() {
            // larger than the socket buffers, so that it is still in flight when it is discarded
            return new byte[CHUNKS * CHUNK_SIZE];
        }

        @Get("/stream")
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        Flux<byte[]> stream() {
            byte[] chunk = new byte[CHUNK_SIZE];
            return Flux.range(0, CHUNKS).map(i -> chunk);
        }
    }
}
