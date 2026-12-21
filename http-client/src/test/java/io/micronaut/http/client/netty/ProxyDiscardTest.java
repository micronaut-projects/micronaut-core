package io.micronaut.http.client.netty;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.buffer.netty.NettyByteBufferFactory;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * {@link ProxyHttpClient#discard}: a proxied response that is not relayed releases what it holds,
 * on the real proxy path and for responses built from Netty objects, and never throws.
 */
class ProxyDiscardTest {
    private static final int CHUNKS = 64;
    private static final int CHUNK_SIZE = 64 * 1024;

    private static final String PORT_HEADER = "X-Client-Port";
    private static final String LOGGER_NAME = "io.micronaut.http.client.netty.ProxyDiscardTest.client";

    private static EmbeddedServer server;
    private static HttpClient httpClient;
    private static ProxyHttpClient proxyClient;
    private static ListAppender<ILoggingEvent> clientLog;

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", "ProxyDiscardTest",
            "micronaut.http.client.pool.enabled", true,
            // one connection: a discarded response that is not released keeps it busy
            "micronaut.http.client.pool.max-concurrent-http1-connections", 1,
            "micronaut.http.client.pool.acquire-timeout", "3s",
            // longer than the acquire timeout, so that a leaked connection is not replaced
            "micronaut.http.client.read-timeout", "30s",
            // the logger of the client, which discard logs its failures with
            "micronaut.http.client.logger-name", LOGGER_NAME
        ));
        clientLog = new ListAppender<>();
        clientLog.start();
        Logger logger = (Logger) LoggerFactory.getLogger(LOGGER_NAME);
        logger.setLevel(Level.DEBUG);
        logger.addAppender(clientLog);
        httpClient = server.getApplicationContext().createBean(HttpClient.class, server.getURI());
        proxyClient = (ProxyHttpClient) httpClient;
    }

    @AfterAll
    static void stop() {
        Logger logger = (Logger) LoggerFactory.getLogger(LOGGER_NAME);
        logger.detachAppender(clientLog);
        logger.setLevel(null);
        httpClient.close();
        server.close();
    }

    private static List<String> discardFailures() {
        return clientLog.list.stream()
            .map(ILoggingEvent::getMessage)
            .filter(message -> message.startsWith("Failed to discard the proxied response"))
            .toList();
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
    void aDiscardedSmallResponseKeepsTheConnectionForTheNextRequest() {
        MutableHttpResponse<?> response = proxy("/proxy-discard/small");
        Assertions.assertEquals(HttpStatus.NOT_FOUND.getCode(), response.code());
        String port = response.getHeaders().get(PORT_HEADER);

        proxyClient.discard(response);

        // the single pooled connection was reused, not replaced
        Assertions.assertEquals(port, httpClient.toBlocking().retrieve("/proxy-discard/port"));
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

        // the proxied bytes were already closed by body(..), which replaced them
        Assertions.assertEquals(0, body.refCnt());
    }

    @Test
    void aBufferBodyIsReleasedExactlyOnce() {
        MutableHttpResponse<?> response = proxy("/proxy-discard/ok");
        ByteBuf body = Unpooled.copiedBuffer("retained", StandardCharsets.UTF_8).retain();
        response.body(body);

        proxyClient.discard(response);

        Assertions.assertEquals(1, body.refCnt());
        body.release();
    }

    @Test
    void aProxiedResponseDiscardedTwiceReleasesItsBufferOnce() {
        MutableHttpResponse<?> response = proxy("/proxy-discard/ok");
        ByteBuf body = Unpooled.copiedBuffer("retained", StandardCharsets.UTF_8).retain();
        response.body(body);

        // e.g. from a catch block and from a doOnDiscard hook
        proxyClient.discard(response);
        proxyClient.discard(response);

        Assertions.assertEquals(1, body.refCnt());
        body.release();
    }

    @Test
    void overlappingDiscardsReleaseTheBufferOnce() throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 5_000; i++) {
                ByteBuf body = Unpooled.copiedBuffer("retained", StandardCharsets.UTF_8).retain();
                HttpResponse<?> response = fullResponse(body);
                Callable<Void> discard = () -> {
                    start.await(10, TimeUnit.SECONDS);
                    proxyClient.discard(response);
                    return null;
                };

                for (Future<Void> done : executor.invokeAll(List.of(discard, discard))) {
                    done.get();
                }

                Assertions.assertEquals(1, body.refCnt(), "the reference of the other owner, in round " + i);
                body.release();
            }
        }
    }

    @Test
    void aMicronautBufferBodyIsReleased() {
        ByteBuf buffer = Unpooled.copiedBuffer("micronaut", StandardCharsets.UTF_8);

        proxyClient.discard(fullResponse(NettyByteBufferFactory.DEFAULT.wrap(buffer)));

        Assertions.assertEquals(0, buffer.refCnt());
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
    void aFailureToReleaseIsLoggedWithTheLoggerOfTheClient() {
        ByteBuf released = Unpooled.copiedBuffer("gone", StandardCharsets.UTF_8);
        released.release();
        clientLog.list.clear();

        Assertions.assertDoesNotThrow(() -> proxyClient.discard(fullResponse(released)));

        Assertions.assertEquals(List.of("Failed to discard the proxied response (status {}): {}"), discardFailures());
    }

    static Stream<HttpResponse<?>> responsesWithoutResources() {
        return Stream.<HttpResponse<?>>of(HttpResponse.ok("text"), HttpResponse.noContent(), fullResponse("not a buffer"));
    }

    @ParameterizedTest
    @MethodSource("responsesWithoutResources")
    void aResponseWithoutResourcesIsLeftAlone(HttpResponse<?> response) {
        clientLog.list.clear();

        Assertions.assertDoesNotThrow(() -> proxyClient.discard(response));

        Assertions.assertEquals(List.of(), discardFailures());
    }

    @Requires(property = "spec.name", value = "ProxyDiscardTest")
    @Controller("/proxy-discard")
    static class DiscardController {
        @Get("/ok")
        String ok() {
            return "ok";
        }

        @Get("/small")
        HttpResponse<String> small(HttpRequest<?> request) {
            // an error page that is small enough to be drained
            return HttpResponse.<String>notFound("x".repeat(1024))
                .header(PORT_HEADER, String.valueOf(request.getRemoteAddress().getPort()));
        }

        @Get("/port")
        String port(HttpRequest<?> request) {
            return String.valueOf(request.getRemoteAddress().getPort());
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
            // slower than the discard, so that the stream is still in flight when it is discarded
            return Flux.range(0, CHUNKS).map(i -> chunk).delayElements(Duration.ofMillis(5));
        }
    }
}
