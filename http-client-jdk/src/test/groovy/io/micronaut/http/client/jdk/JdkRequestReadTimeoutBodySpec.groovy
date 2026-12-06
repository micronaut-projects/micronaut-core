package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.ClientAttributes
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.RequestTimeouts
import io.micronaut.http.client.exceptions.ReadTimeoutException
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * The read timeout of a request replaces the read timeout of the client for the response body
 * too, not only until the response headers arrive.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class JdkRequestReadTimeoutBodySpec extends Specification {

    void "a shorter read timeout of the request fails a stalled buffered body"() {
        given:
        RawSocketUpstream upstream = new RawSocketUpstream()
        ApplicationContext ctx = ApplicationContext.run(['micronaut.http.client.read-timeout': '30s'])
        HttpClient client = ctx.createBean(HttpClient, upstream.uri('/').toURL())

        when:
        def pending = Mono.from(client.exchange(withReadTimeout(HttpRequest.GET('/stalled'), Duration.ofSeconds(1)), String)).toFuture()
        RawSocketUpstream.Connection connection = upstream.nextConnection(10)
        connection.awaitRequest(10)
        connection.write('HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n\r\nab')
        pending.get(8, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof ReadTimeoutException

        cleanup:
        client.close()
        ctx.close()
        upstream.close()
    }

    void "a longer read timeout of the request waits for a slow buffered body"() {
        given:
        RawSocketUpstream upstream = new RawSocketUpstream()
        ApplicationContext ctx = ApplicationContext.run(['micronaut.http.client.read-timeout': '1s'])
        HttpClient client = ctx.createBean(HttpClient, upstream.uri('/').toURL())

        when:
        def pending = Mono.from(client.exchange(withReadTimeout(HttpRequest.GET('/slow'), Duration.ofSeconds(10)), String)).toFuture()
        RawSocketUpstream.Connection connection = upstream.nextConnection(10)
        connection.awaitRequest(10)
        connection.write('HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 4\r\n\r\nab')
        // longer than the read timeout of the client, shorter than the one of the request
        Thread.sleep(2500)
        connection.write('cd')
        HttpResponse<String> response = pending.get(8, TimeUnit.SECONDS)

        then:
        response.body() == 'abcd'

        cleanup:
        client.close()
        ctx.close()
        upstream.close()
    }

    void "a shorter read timeout of the request fails a stalled body of a followed redirect"() {
        given:
        RawSocketUpstream upstream = new RawSocketUpstream()
        ApplicationContext ctx = ApplicationContext.run(['micronaut.http.client.read-timeout': '30s'])
        HttpClient client = ctx.createBean(HttpClient, upstream.uri('/').toURL())

        when:
        def pending = Mono.from(client.exchange(withReadTimeout(HttpRequest.GET('/redirect'), Duration.ofSeconds(1)), String)).toFuture()
        RawSocketUpstream.Connection connection = upstream.nextConnection(10)
        connection.awaitRequest(10)
        connection.write('HTTP/1.1 302 Found\r\nLocation: /target\r\nContent-Length: 10\r\n\r\nab')
        pending.get(8, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof ReadTimeoutException

        cleanup:
        client.close()
        ctx.close()
        upstream.close()
    }

    private static <T> MutableHttpRequest<T> withReadTimeout(MutableHttpRequest<T> request, Duration readTimeout) {
        ClientAttributes.setTimeouts(request, RequestTimeouts.builder().readTimeout(readTimeout).build())
        return request
    }
}
