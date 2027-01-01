package io.micronaut.http.client.aop;

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.bind.AnnotatedClientArgumentRequestBinder;
import io.micronaut.http.client.bind.ClientRequestUriContext;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client never sees a request whose arguments fail to bind, so the declarative client must
 * release the body.
 */
class UnboundArgumentBodyReleaseTest {
    private static final String SPEC_NAME = "UnboundArgumentBodyReleaseTest";

    private static EmbeddedServer server;
    private static UploadClient client;

    private final ByteBuf body = Unpooled.copiedBuffer("a", StandardCharsets.UTF_8);

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
        client = server.getApplicationContext().getBean(UploadClient.class);
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @Test
    void nullArgumentBeforeTheBody() {
        assertNullArgument(assertThrows(IllegalArgumentException.class, () -> client.tokenFirst(null, body)));
        assertEquals(0, body.refCnt());
    }

    @Test
    void nullArgumentAfterTheBody() {
        assertNullArgument(assertThrows(IllegalArgumentException.class, () -> client.tokenLast(body, null)));
        assertEquals(0, body.refCnt());
    }

    @Test
    void nullArgumentWithOptionalBody() {
        assertNullArgument(assertThrows(IllegalArgumentException.class, () -> client.optionalBody(null, Optional.of(body))));
        assertEquals(0, body.refCnt());
    }

    @Test
    void nullArgumentOfReactiveMethod() {
        Mono<String> mono = client.mono(null, NettyByteBufferFactory.DEFAULT.wrap(body));
        // block() adds a suppressed exception of its own
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, mono::block);
        assertTrue(e.getMessage().contains("Argument [token] is null"), e.getMessage());
        assertEquals(0, body.refCnt());
    }

    @Test
    void retryReportsTheNullArgumentAgain() {
        Mono<String> mono = client.mono(null, NettyByteBufferFactory.DEFAULT.wrap(body)).retry(1);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, mono::block);
        assertTrue(e.getMessage().contains("Argument [token] is null"), e.getMessage());
        assertEquals(0, body.refCnt());
    }

    /**
     * Every attempt consumes one reference, whether it fails to bind or is sent.
     */
    @Test
    void everyAttemptReleasesOneReference() {
        body.retain();
        Mono<String> unbound = client.mono(null, NettyByteBufferFactory.DEFAULT.wrap(body)).retry(1);
        assertThrows(IllegalArgumentException.class, unbound::block);
        assertEquals(0, body.refCnt());

        ByteBuf sentBody = Unpooled.copiedBuffer("a", StandardCharsets.UTF_8).retain();
        Mono<String> sent = client.error("t", NettyByteBufferFactory.DEFAULT.wrap(sentBody)).retry(1);
        assertThrows(HttpClientResponseException.class, sent::block);
        assertEquals(0, sentBody.refCnt());
    }

    @Test
    void nullArgumentOfAsyncMethod() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> client.future(null, body).get());
        assertNullArgument(assertInstanceOf(IllegalArgumentException.class, e.getCause()));
        assertEquals(0, body.refCnt());
    }

    @Test
    void conversionError() {
        assertThrows(ConversionErrorException.class, () -> client.conversionError(body, "x"));
        assertEquals(0, body.refCnt());
    }

    @Test
    void conversionErrorOfAsyncMethod() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> client.conversionErrorFuture(body, "x").get());
        assertInstanceOf(ConversionErrorException.class, e.getCause());
        assertEquals(0, body.refCnt());
    }

    @Test
    void boundCallSendsTheBody() {
        assertEquals("a", client.tokenFirst("t", body));
        assertEquals(0, body.refCnt());
    }

    private static void assertNullArgument(IllegalArgumentException e) {
        assertTrue(e.getMessage().contains("Argument [token] is null"), e.getMessage());
        assertEquals(0, e.getSuppressed().length);
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Bindable
    @interface Rejected {
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    static class RejectingBinder implements AnnotatedClientArgumentRequestBinder<Rejected> {
        @Override
        public Class<Rejected> getAnnotationType() {
            return Rejected.class;
        }

        @Override
        public void bind(ArgumentConversionContext<Object> context, ClientRequestUriContext uriContext, Object value, MutableHttpRequest<?> request) {
            context.reject(value, new IllegalStateException("rejected"));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Client("/unbound-argument")
    interface UploadClient {
        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        String tokenFirst(@Header String token, @Body ByteBuf body);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        String tokenLast(@Body ByteBuf body, @Header String token);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        String optionalBody(@Header String token, @Body Optional<ByteBuf> body);

        @Post(uri = "/error", processes = MediaType.TEXT_PLAIN)
        Mono<String> error(@Header String token, @Body ByteBuffer<?> body);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        Mono<String> mono(@Header String token, @Body ByteBuffer<?> body);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        CompletableFuture<String> future(@Header String token, @Body ByteBuf body);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        String conversionError(@Body ByteBuf body, @Rejected String value);

        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        CompletableFuture<String> conversionErrorFuture(@Body ByteBuf body, @Rejected String value);
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/unbound-argument")
    static class UploadController {
        @Post(uri = "/upload", processes = MediaType.TEXT_PLAIN)
        String upload(@Body String body) {
            return body;
        }

        @Post(uri = "/error", processes = MediaType.TEXT_PLAIN)
        HttpResponse<String> error(@Body String body) {
            return HttpResponse.badRequest(body);
        }
    }
}
