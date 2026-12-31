package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.exceptions.UnprocessedRequestException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies that proxied requests use the connection pool of the client and its limits.
 */
@Issue('https://github.com/micronaut-projects/micronaut-core/issues/7028')
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ProxyConnectionPoolLimitSpec extends Specification {

    private static final int MAX_CONNECTIONS = 2

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ProxyConnectionPoolLimitSpec'])

    void "concurrent proxied requests share at most the configured number of connections"() {
        given:
        def client = createClient(null)
        def controller = server.applicationContext.getBean(LimitController)

        when:
        def statuses = Flux.range(0, 12)
            .flatMap({ client.proxy(HttpRequest.GET("$server.URL/proxy-pool-limit/slow")) }, 12)
            .map { response ->
                ((ByteBodyHttpResponse<?>) response).close()
                response.code()
            }
            .collectList()
            .block()

        then:
        statuses == [200] * 12
        controller.maxConcurrent.get() == MAX_CONNECTIONS
        controller.clientPorts.size() == MAX_CONNECTIONS

        cleanup:
        client.close()
    }

    void "a proxied response holds its connection until its body is released"() {
        given: 'as many unread responses as there may be connections'
        def client = createClient(Duration.ofSeconds(3))
        def held = (1..MAX_CONNECTIONS).collect { proxyLarge(client) }

        when:
        proxyLarge(client)

        then: 'another request gets no connection'
        def e = thrown(UnprocessedRequestException)
        e.reason == UnprocessedRequestException.Reason.POOL_ACQUIRE

        when:
        held[0].close()
        def next = proxyLarge(client)

        then: 'a request is sent once a response is released'
        next.code() == 200

        cleanup:
        next?.close()
        held*.close()
        client.close()
    }

    private ProxyHttpClient createClient(Duration poolAcquireTimeout) {
        return ProxyHttpClient.create(server.URL, new DefaultHttpClientConfiguration().tap {
            readTimeout = Duration.ofSeconds(30)
            connectionPoolConfiguration.maxConcurrentHttp1Connections = MAX_CONNECTIONS
            connectionPoolConfiguration.acquireTimeout = poolAcquireTimeout
        })
    }

    private ByteBodyHttpResponse<?> proxyLarge(ProxyHttpClient client) {
        return (ByteBodyHttpResponse) Mono.from(client.proxy(HttpRequest.GET("$server.URL/proxy-pool-limit/large"))).block()
    }

    @Requires(property = 'spec.name', value = 'ProxyConnectionPoolLimitSpec')
    @Controller('/proxy-pool-limit')
    static class LimitController {
        final AtomicInteger concurrent = new AtomicInteger()
        final AtomicInteger maxConcurrent = new AtomicInteger()
        final Set<Integer> clientPorts = ConcurrentHashMap.newKeySet()
        private final CountDownLatch arrivals = new CountDownLatch(MAX_CONNECTIONS)
        private final CompletableFuture<Void> limitReached = new CompletableFuture<>()

        @Get(uri = '/slow', produces = MediaType.TEXT_PLAIN)
        Mono<String> slow(HttpRequest<?> request) {
            clientPorts.add(request.remoteAddress.port)
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max)
            arrivals.countDown()
            if (arrivals.count == 0) {
                limitReached.complete(null)
            }
            // no request completes before as many requests run as there may be connections
            return Mono.fromFuture(limitReached, true)
                .timeout(Duration.ofSeconds(20))
                .then(Mono.delay(Duration.ofMillis(100))).map {
                concurrent.decrementAndGet()
                'ok'
            }
        }

        /**
         * The body is larger than the socket buffers, so that it can't be received completely
         * while the response is not read.
         */
        @Get(uri = '/large', produces = MediaType.APPLICATION_OCTET_STREAM)
        Flux<byte[]> large() {
            return Flux.range(0, 4096).map { new byte[8192] }
        }
    }
}
