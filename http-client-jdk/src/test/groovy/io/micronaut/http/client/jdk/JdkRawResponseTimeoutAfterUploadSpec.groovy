package io.micronaut.http.client.jdk

import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.core.io.buffer.ReadBuffer
import io.micronaut.core.io.buffer.ReadBufferFactory
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.body.ByteBodyFactory
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.AsyncRawHttpClient
import io.micronaut.http.client.RawRequestOptions
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The response timeout of a raw exchange of the JDK client starts once the body of the request
 * is sent: the time of a slow upload does not count.
 */
class JdkRawResponseTimeoutAfterUploadSpec extends Specification {
    // more than the socket buffers hold, so that the upload waits for the server to read it
    private static final int LARGE_BODY = 32 * 1024 * 1024

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                    : 'JdkRawResponseTimeoutAfterUploadSpec',
            'micronaut.server.idle-timeout': '5s',
    ])

    private static ByteBodyFactory factory = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)

    private static slowBody(int parts) {
        factory.adapt(Flux.range(0, parts)
                .delayElements(Duration.ofMillis(100))
                .map(i -> (ReadBuffer) ReadBufferFactory.getJdkFactory().copyOf("x", StandardCharsets.UTF_8)))
    }

    private exchange(long delay, int parts) {
        AsyncRawHttpClient client = server.applicationContext.getBean(AsyncRawHttpClient)
        def request = HttpRequest.create(HttpMethod.POST, server.URI.toString() + "/jdk-after-upload/count?delay=" + delay)
                .contentType(MediaType.TEXT_PLAIN_TYPE)
        client.exchange(request, slowBody(parts), RawRequestOptions.builder().responseTimeout(Duration.ofMillis(500)).build())
                .toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    void "a slow upload does not count towards the response timeout"() {
        when:
        ByteBodyHttpResponse<?> response = (ByteBodyHttpResponse<?>) exchange(0, 10)

        then:
        response.code() == 200
        response.byteBody().buffer().get().toString(StandardCharsets.UTF_8) == "10"

        cleanup:
        response?.close()
    }

    void "a slow response after the upload still times out"() {
        when:
        exchange(3000, 2)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof ReadTimeoutException
    }

    void "a slow upload to the target of a redirect does not count towards the response timeout"() {
        given:
        RedirectUpstream upstream = new RedirectUpstream(2500, 0)

        when:
        ByteBodyHttpResponse<?> response = (ByteBodyHttpResponse<?>) redirected(upstream)

        then:
        response.code() == 200
        response.byteBody().buffer().get().toString(StandardCharsets.UTF_8) == String.valueOf(LARGE_BODY)

        cleanup:
        response?.close()
        upstream.close()
    }

    void "a slow response after the upload to the target of a redirect still times out"() {
        given:
        RedirectUpstream upstream = new RedirectUpstream(0, 5000)

        when:
        redirected(upstream)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof ReadTimeoutException

        cleanup:
        upstream.close()
    }

    private redirected(RedirectUpstream upstream) {
        AsyncRawHttpClient client = server.applicationContext.getBean(AsyncRawHttpClient)
        CloseableByteBody body = factory.adapt(new byte[LARGE_BODY])
        client.exchange(HttpRequest.POST(upstream.uri, null).contentType(MediaType.TEXT_PLAIN_TYPE), body,
                RawRequestOptions.builder().responseTimeout(Duration.ofSeconds(1)).build())
                .toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    /**
     * Redirects a request with a 307 to a target that waits before it reads the body, and again
     * before it responds.
     */
    static class RedirectUpstream implements Closeable {
        private final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        private final ExecutorService executor = Executors.newCachedThreadPool()

        RedirectUpstream(long readDelay, long responseDelay) {
            server.executor = executor
            server.createContext("/redirect", { exchange ->
                exchange.requestBody.transferTo(OutputStream.nullOutputStream())
                exchange.responseHeaders.add(HttpHeaders.LOCATION, "/target")
                exchange.sendResponseHeaders(307, -1)
                exchange.close()
            } as HttpHandler)
            server.createContext("/target", { exchange ->
                Thread.sleep(readDelay)
                byte[] length = String.valueOf(exchange.requestBody.transferTo(OutputStream.nullOutputStream())).bytes
                Thread.sleep(responseDelay)
                exchange.sendResponseHeaders(200, length.length)
                exchange.responseBody.write(length)
                exchange.close()
            } as HttpHandler)
            server.start()
        }

        URI getUri() {
            URI.create("http://${server.address.address.hostAddress}:${server.address.port}/redirect")
        }

        @Override
        void close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Controller("/jdk-after-upload")
    @Requires(property = "spec.name", value = "JdkRawResponseTimeoutAfterUploadSpec")
    static class CountController {
        @Post(value = "/count", consumes = MediaType.TEXT_PLAIN, produces = MediaType.TEXT_PLAIN)
        Mono<String> count(@QueryValue long delay, @Body String body) {
            Mono.delay(Duration.ofMillis(delay)).thenReturn(String.valueOf(body.length()))
        }
    }
}
