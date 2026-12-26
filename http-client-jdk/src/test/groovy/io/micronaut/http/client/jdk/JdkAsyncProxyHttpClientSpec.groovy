package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.http.HttpHeaders
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.ByteBodyHttpResponseWrapper
import io.micronaut.http.MediaType
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Produces
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.AsyncProxyHttpClient
import io.micronaut.http.client.ProxyHttpClient
import io.micronaut.http.client.ProxyRequestOptions
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.server.EmbeddedServer
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.ExecutionException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class JdkAsyncProxyHttpClientSpec extends Specification {

    private static String text(MutableHttpResponse<?> response) {
        try (CloseableByteBody body = ((ByteBodyHttpResponse<?>) response).byteBody().move()) {
            return body.buffer().get(10, TimeUnit.SECONDS).toString(StandardCharsets.UTF_8)
        }
    }
    static final String SPEC_NAME = 'JdkAsyncProxyHttpClientSpec'
    static final String LOGGER_NAME = 'io.micronaut.http.client.jdk.JdkAsyncProxyHttpClientSpec.client'

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
        'spec.name'                       : SPEC_NAME,
        'micronaut.http.client.alpn-modes': 'http/1.1',
        // the logger of the client, which discard logs its failures with
        'micronaut.http.client.logger-name': LOGGER_NAME,
    ])

    private static MutableHttpResponse<?> await(AsyncProxyHttpClient client, HttpRequest<?> request) {
        return client.proxy(request).toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    void "the injected async proxy client is the JDK one and proxies a request"() {
        given:
        AsyncProxyHttpClient client = server.applicationContext.getBean(AsyncProxyHttpClient)

        when:
        MutableHttpResponse<?> response = await(client, HttpRequest.GET(server.URI.toString() + '/async-proxy/hello'))

        then:
        client instanceof JdkAsyncProxyHttpClient
        response.status() == HttpStatus.OK
        text(response) == 'hello'
    }

    void "a created async proxy client proxies a request with a body"() {
        given:
        AsyncProxyHttpClient client = AsyncProxyHttpClient.create(server.URI)

        when:
        MutableHttpResponse<?> response = client.proxy(HttpRequest.POST(server.URI.toString() + '/async-proxy/echo', 'body'), ProxyRequestOptions.getDefault())
            .toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        text(response) == 'body'

        cleanup:
        client?.close()
    }

    void "a request that retains the Host header is refused without the system property"() {
        given:
        AsyncProxyHttpClient client = AsyncProxyHttpClient.create(server.URI)

        when:
        client.proxy(HttpRequest.GET(server.URI.toString() + '/async-proxy/hello').header(HttpHeaders.HOST, 'example.com'),
            ProxyRequestOptions.builder().retainHostHeader(true).build()).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof HttpClientException

        cleanup:
        client?.close()
    }

    void "a request that cannot be copied fails the stage"() {
        given:
        AsyncProxyHttpClient client = AsyncProxyHttpClient.create(server.URI)

        when:
        client.proxy(HttpRequest.GET('/async-proxy/hello'), null)

        then:
        thrown(NullPointerException)

        cleanup:
        client?.close()
    }

    void "a discarded proxied response releases its bytes (#description)"() {
        given:
        AsyncProxyHttpClient client = server.applicationContext.getBean(AsyncProxyHttpClient)
        MutableHttpResponse<?> response = await(client, HttpRequest.GET(server.URI.toString() + '/async-proxy/hello'))

        when:
        discard(server.applicationContext, response)
        ((ByteBodyHttpResponse<?>) response).byteBody().buffer()

        then:
        thrown(IllegalStateException)

        where:
        description | discard
        'async'     | { ApplicationContext ctx, HttpResponse<?> r -> ctx.getBean(AsyncProxyHttpClient).discard(r) }
        'reactive'  | { ApplicationContext ctx, HttpResponse<?> r -> ctx.getBean(ProxyHttpClient).discard(r) }
    }

    void "a discarded proxied response cancels the upstream stream (#description)"() {
        given:
        AsyncProxyHttpClient client = server.applicationContext.getBean(AsyncProxyHttpClient)
        AsyncProxyController controller = server.applicationContext.getBean(AsyncProxyController)
        controller.endlessCancelled = new CountDownLatch(1)
        MutableHttpResponse<?> response = await(client, HttpRequest.GET(server.URI.toString() + '/async-proxy/endless'))

        when:
        discard(server.applicationContext, response)

        then: 'the connection is released: the server sees the stream, which would last minutes, cancelled'
        controller.endlessCancelled.await(10, TimeUnit.SECONDS)

        where:
        description | discard
        'async'     | { ApplicationContext ctx, HttpResponse<?> r -> ctx.getBean(AsyncProxyHttpClient).discard(r) }
        'reactive'  | { ApplicationContext ctx, HttpResponse<?> r -> ctx.getBean(ProxyHttpClient).discard(r) }
    }

    void "a failure to discard is logged with the logger of the client"() {
        given:
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        Logger logger = (Logger) LoggerFactory.getLogger(LOGGER_NAME)
        Level previous = logger.level
        logger.level = Level.DEBUG
        logger.addAppender(appender)
        CloseableByteBody body = Mock()
        body.close() >> { throw new IllegalStateException('already closed') }

        when:
        server.applicationContext.getBean(ProxyHttpClient).discard(ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(), body))

        then:
        noExceptionThrown()
        appender.list*.message == ['Failed to discard the proxied response (status {}): {}']

        cleanup:
        logger.detachAppender(appender)
        logger.level = previous
    }

    @Controller('/async-proxy')
    @Requires(property = 'spec.name', value = SPEC_NAME)
    static class AsyncProxyController {
        @Get('/hello')
        String hello() {
            return 'hello'
        }

        @Post('/echo')
        String echo(@Body String body) {
            return body
        }

        volatile CountDownLatch endlessCancelled = new CountDownLatch(1)

        @Get('/endless')
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        Flux<byte[]> endless() {
            byte[] chunk = new byte[64 * 1024]
            CountDownLatch cancelled = endlessCancelled
            // about ten minutes: only a cancel ends it within the test
            return Flux.range(0, 100_000).map { chunk }.delayElements(Duration.ofMillis(5)).doOnCancel { cancelled.countDown() }
        }
    }
}
